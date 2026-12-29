package io.github.pr0zak.avinoxsync.integrations

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import io.github.pr0zak.avinoxsync.Address
import io.github.pr0zak.avinoxsync.AppLog
import io.github.pr0zak.avinoxsync.ConnectionTest.Outcome
import io.github.pr0zak.avinoxsync.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Signs in to Home Assistant on its own page in the browser, then connects.
 *
 * Home Assistant sends the browser back to a page on this phone (127.0.0.1)
 * with a code, which is swapped for a short-lived token. The token adds the
 * device and is revoked straight after, so no sign-in is left on the phone or
 * in Home Assistant. The password is typed on Home Assistant's page only.
 *
 * Runs outside the settings page: the browser covers the app meanwhile, and
 * turning the phone rebuilds the page.
 */
object HomeAssistantSignIn {
    sealed interface State {
        data object Idle : State
        data object Waiting : State
        data class Done(val outcome: Outcome) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    private const val TIMEOUT_MS = 5 * 60_000L
    private const val NOT_OPENED = "No browser to open the sign-in page."

    fun start(activity: Context, address: String) {
        cancel()
        _state.value = State.Waiting
        job = scope.launch {
            val outcome = try {
                signIn(activity, address)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IOException) {
                Outcome(false, HomeAssistant.UNREACHABLE)
            } catch (e: Exception) {
                AppLog.w("ZevoSync", "Home Assistant sign-in: ${e.javaClass.simpleName}")
                Outcome(false, "Failed (${e.javaClass.simpleName}).")
            }
            _state.value = State.Done(outcome)
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.value = State.Idle
    }

    /** The result was shown; the next visit to the page starts without it. */
    fun clear() { if (_state.value is State.Done) _state.value = State.Idle }

    private suspend fun signIn(activity: Context, address: String): Outcome {
        val context = activity.applicationContext
        val base = Address.resolve(address)?.takeIf { it.isNotEmpty() } ?: return HomeAssistant.BAD_ADDRESS
        HomeAssistant.reachable(base)?.let { return Outcome(false, it) }
        val state = random()
        val verifier = random()
        return withContext(Dispatchers.IO) { ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) }.use { server ->
            val clientId = "http://127.0.0.1:${server.localPort}/"
            val page = authorizeUrl(base, clientId, state, challenge(verifier))
            // The header of a custom tab: the page opens over the app and closes back to it.
            val open = Intent(Intent.ACTION_VIEW, Uri.parse(page))
                .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            try { activity.startActivity(open) } catch (e: ActivityNotFoundException) { return Outcome(false, NOT_OPENED) }
            val code = withTimeoutOrNull(TIMEOUT_MS) { waitForCode(server, state) } ?: return Outcome(false, "Sign-in timed out.")
            // Closes the browser page. Android can refuse this; the page then says to go back.
            runCatching {
                activity.startActivity(
                    Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
            HomeAssistant.connectWithCode(context, base, clientId, code, verifier)
        }
    }

    internal fun authorizeUrl(base: String, clientId: String, state: String, challenge: String): String {
        fun e(v: String) = URLEncoder.encode(v, "UTF-8")
        return "$base/auth/authorize?response_type=code&client_id=${e(clientId)}&redirect_uri=${e(clientId + CALLBACK)}" +
            "&state=${e(state)}&code_challenge=${e(challenge)}&code_challenge_method=S256"
    }

    private const val CALLBACK = "home-assistant"

    /** Answers the browser until a request brings the code with our [state]. Others get 404. */
    internal suspend fun waitForCode(server: ServerSocket, state: String): String {
        server.soTimeout = 500 // so a cancelled sign-in stops waiting
        while (true) {
            val socket = try {
                runInterruptible(Dispatchers.IO) { server.accept() }
            } catch (e: java.net.SocketTimeoutException) {
                kotlinx.coroutines.currentCoroutineContext().let { if (!it.isActive) throw kotlinx.coroutines.CancellationException() }
                continue
            }
            val code = try {
                withContext(Dispatchers.IO) { socket.use { answer(it, state) } }
            } catch (e: IOException) {
                null // the browser closed a connection it opened ahead of time
            }
            if (code != null) return code
        }
    }

    private fun answer(socket: Socket, state: String): String? {
        socket.soTimeout = 2_000
        // For the whole request: another app that sends it slowly must not keep the browser waiting.
        val until = System.nanoTime() + 3_000_000_000
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val first = readLine(input, until) ?: return null
        // The rest of the request is read too: closing with unread bytes can drop the answer.
        var headers = 0
        while (headers++ < 100 && !readLine(input, until).isNullOrEmpty()) { /* not needed */ }
        val code = codeFrom(first, state)
        val body = if (code != null) PAGE else "Not found"
        val bytes = body.toByteArray()
        socket.getOutputStream().apply {
            write(
                ("HTTP/1.1 ${if (code != null) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            write(bytes)
            flush()
        }
        return code
    }

    /** One line of at most 8 kB, read before [until] (System.nanoTime). */
    private fun readLine(r: java.io.Reader, until: Long): String? {
        val s = StringBuilder()
        while (s.length < 8192) {
            if (System.nanoTime() > until) throw IOException("too slow")
            val c = r.read()
            if (c < 0) return if (s.isEmpty()) null else s.toString()
            if (c == '\n'.code) return s.toString().trimEnd('\r')
            s.append(c.toChar())
        }
        return s.toString()
    }

    /** The code in a request line like "GET /home-assistant?code=…&state=… HTTP/1.1", when [state] is ours. */
    internal fun codeFrom(requestLine: String, state: String): String? {
        val parts = requestLine.split(" ")
        if (parts.size < 2 || parts[0] != "GET" || parts[1].substringBefore('?') != "/$CALLBACK") return null
        val query = parts[1].substringAfter('?', "").split("&").associate {
            it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
        }
        return query["code"]?.takeIf { it.isNotEmpty() && query["state"] == state }
    }

    internal fun challenge(verifier: String): String = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    private fun random(): String = base64(ByteArray(32).also { SecureRandom().nextBytes(it) })

    private fun base64(b: ByteArray): String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    private const val PAGE = "<!doctype html><meta name=viewport content=\"width=device-width\"><title>ZevoSync</title>" +
        "<body style=\"font:18px sans-serif;background:#0f1413;color:#e8edeb;padding:2em\">Signed in. You can go back to ZevoSync."
}

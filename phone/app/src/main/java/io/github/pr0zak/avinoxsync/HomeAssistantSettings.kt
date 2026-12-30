package io.github.pr0zak.avinoxsync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.pr0zak.avinoxsync.integrations.HomeAssistant
import io.github.pr0zak.avinoxsync.integrations.HomeAssistantFinder
import io.github.pr0zak.avinoxsync.integrations.HomeAssistantSignIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long Settings looks for Home Assistant on the Wi-Fi. */
private const val SEARCH_MS = 15_000L

/** Settings → Integrations → Home Assistant: sign in once (or use a token), then test, send or disconnect. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeAssistantSettings(prefs: Prefs, shown: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(HomeAssistant.connected(context)) }
    var address by remember { mutableStateOf(prefs.haUrl) }
    var token by remember { mutableStateOf("") }
    var useToken by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(emptyList<HomeAssistantFinder.Found>()) }
    val signIn by HomeAssistantSignIn.state.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<ConnectionTest.Outcome?>(null) }

    fun start(what: String, block: suspend () -> ConnectionTest.Outcome?) {
        busy = what
        result = null
        scope.launch {
            try {
                result = block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("ZevoSync", "Home Assistant: ${e.javaClass.simpleName}")
                result = ConnectionTest.Outcome(false, "Failed (${e.javaClass.simpleName}).")
            } finally {
                busy = null
            }
        }
    }
    suspend fun send() = HomeAssistant.run(context).let { ConnectionTest.Outcome(it == null, it ?: "Sent.") }
    suspend fun connectedNow(): ConnectionTest.Outcome {
        token = ""
        connected = true
        address = prefs.haUrl
        return send().let { if (it.ok) ConnectionTest.Outcome(true, "Connected and sent.") else it }
    }

    // The pager also builds this page while the tab next to it is open; no search then.
    LaunchedEffect(connected, shown) {
        if (connected || !shown) return@LaunchedEffect
        withTimeoutOrNull(SEARCH_MS) {
            HomeAssistantFinder.find(context).collect { f ->
                if (found.none { it.url == f.url }) found = found + f
                if (address.isBlank()) address = f.url
            }
        }
    }
    LaunchedEffect(signIn) {
        val done = signIn as? HomeAssistantSignIn.State.Done ?: return@LaunchedEffect
        HomeAssistantSignIn.clear()
        if (done.outcome.ok) start("connect") { connectedNow() } else result = done.outcome
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Home, null, Modifier.size(20.dp), tint = Avx.c.accent)
        Spacer(Modifier.width(8.dp))
        Text("Home Assistant", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(if (connected) "On" else "Off", style = MaterialTheme.typography.labelLarge, color = if (connected) Avx.c.good else Avx.c.ink2)
    }
    Spacer(Modifier.height(8.dp))
    if (connected) {
        Text("${prefs.haUrl}, ${if (prefs.haPlugin) "Avinox plugin" else "Mobile App"}", style = MaterialTheme.typography.bodyMedium, color = Avx.c.ink2)
    } else {
        OutlinedTextField(
            value = address, onValueChange = { address = it; result = null },
            label = { Text("Address") }, placeholder = { Text("homeassistant.local:8123") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
        )
        // Named when there is a choice, or when another address was typed.
        found.filter { it.url != address.trim().trimEnd('/') }.forEach { f ->
            TextButton(onClick = { address = f.url; result = null }) { Text("${f.name}: ${f.url}") }
        }
        if (useToken) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = token, onValueChange = { token = it; result = null },
                label = { Text("Long-lived access token") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                // A password field: the keyboard does not suggest or learn the token.
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val waiting = signIn is HomeAssistantSignIn.State.Waiting
        val idle = busy == null && !waiting
        if (connected) {
            OutlinedButton(shape = AvxButtonShape, enabled = idle, onClick = { start("send") { send() } }) {
                Text(if (busy == "send") "Sending…" else "Send now")
            }
        } else {
            OutlinedButton(shape = AvxButtonShape, enabled = idle && address.isNotBlank() && (!useToken || token.isNotBlank()), onClick = {
                result = null
                if (!useToken) HomeAssistantSignIn.start(context, address)
                else start("connect") {
                    HomeAssistant.connect(context, address, token.trim()).let { if (it.ok) connectedNow() else it }
                }
            }) { Text(if (busy == "connect" || waiting) "Connecting…" else "Connect") }
        }
        if (waiting) TextButton(onClick = { HomeAssistantSignIn.cancel() }) { Text("Cancel") }
        TextButton(enabled = idle && (connected || address.isNotBlank()), onClick = {
            start("test") { HomeAssistant.test(context, address, if (useToken) token.trim() else "") }
        }) { Text(if (busy == "test") "Testing…" else "Test") }
        if (connected) TextButton(enabled = idle, onClick = {
            start("disconnect") {
                HomeAssistant.disconnect(context)
                connected = false
                ConnectionTest.Outcome(true, "Disconnected. Home Assistant keeps the device until it is deleted there.")
            }
        }) { Text("Disconnect") }
        else TextButton(enabled = idle, onClick = { useToken = !useToken; token = ""; result = null }) {
            Text(if (useToken) "Use sign-in" else "Use a token")
        }
    }
    result?.let { TestResult(it) }
        ?: prefs.haError.takeIf { connected && it.isNotEmpty() }?.let { TestResult(ConnectionTest.Outcome(false, "Last sync: $it")) }
    Hint(
        if (connected) "Sent after each sync." + (prefs.haSentAt.takeIf { it > 0 }?.let { " Last sent ${Units.dateTime(it)}." } ?: "")
        else if (useToken) "Create the token in Home Assistant, in your profile under Security. It is used once and not saved."
        else "Connect opens Home Assistant's sign-in page. The sign-in is used once and not saved.",
    )
}

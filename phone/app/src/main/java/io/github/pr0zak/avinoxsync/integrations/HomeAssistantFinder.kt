package io.github.pr0zak.avinoxsync.integrations

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Finds Home Assistant on the Wi-Fi: it announces itself there (mDNS, `_home-assistant._tcp`). */
object HomeAssistantFinder {
    data class Found(val name: String, val url: String)

    private const val TYPE = "_home-assistant._tcp"

    /** Every Home Assistant found, for as long as the flow is collected. */
    fun find(context: Context): Flow<Found> = callbackFlow {
        val nsd = context.getSystemService(NsdManager::class.java) ?: run { close(); return@callbackFlow }
        val waiting = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var closed = false
        // Android resolves one service at a time.
        fun next() {
            synchronized(waiting) {
                while (!resolving && !closed) {
                    val s = waiting.removeFirstOrNull() ?: return
                    resolving = true
                    @Suppress("DEPRECATION") // its replacement needs Android 14
                    val asked = runCatching { nsd.resolveService(s, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(i: NsdServiceInfo) {
                            val txt = i.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8).orEmpty() }
                            @Suppress("DEPRECATION")
                            found(txt, i.host?.hostAddress, i.port, i.serviceName)?.let { trySend(it) }
                            done()
                        }
                        override fun onResolveFailed(i: NsdServiceInfo, e: Int) = done()
                        private fun done() { synchronized(waiting) { resolving = false }; next() }
                    }) }
                    if (asked.isFailure) resolving = false // on to the next one
                }
            }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) { synchronized(waiting) { waiting.addLast(s) }; next() }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { close() }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        // Refused, for example when the phone already runs too many searches: nothing is found.
        if (runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) close()
        awaitClose {
            synchronized(waiting) { closed = true }
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    /**
     * The address to use: the one Home Assistant gives for the home network, else where
     * it answered. Null when neither is usable.
     */
    internal fun found(txt: Map<String, String>, host: String?, port: Int, service: String): Found? {
        val own = txt["internal_url"].orEmpty().trim().trimEnd('/')
            .takeIf { it.startsWith("http://") || it.startsWith("https://") }
        // An IPv6 address of the local link only works with the name of this phone's interface.
        val ip = host?.takeIf { it.isNotEmpty() && ':' !in it && port > 0 }?.let { "http://$it:$port" }
        val url = own ?: ip ?: return null
        return Found(txt["location_name"].orEmpty().ifBlank { service }, url)
    }
}

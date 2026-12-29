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
import kotlinx.coroutines.launch

/** Settings → Integrations → Home Assistant: connect once with a token, then test, send or disconnect. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeAssistantSettings(prefs: Prefs) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(HomeAssistant.connected(context)) }
    var address by remember { mutableStateOf(prefs.haUrl) }
    var token by remember { mutableStateOf("") }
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

    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Home, null, Modifier.size(20.dp), tint = Avx.c.accent)
        Spacer(Modifier.width(8.dp))
        Text("Home Assistant", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(if (connected) "On" else "Off", style = MaterialTheme.typography.labelLarge, color = if (connected) Avx.c.good else Avx.c.ink2)
    }
    Spacer(Modifier.height(8.dp))
    if (connected) {
        Text(prefs.haUrl, style = MaterialTheme.typography.bodyMedium, color = Avx.c.ink2)
    } else {
        OutlinedTextField(
            value = address, onValueChange = { address = it; result = null },
            label = { Text("Address") }, placeholder = { Text("homeassistant.local:8123") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = token, onValueChange = { token = it; result = null },
            label = { Text("Long-lived access token") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            // A password field: the keyboard does not suggest or learn the token.
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
        )
    }
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val idle = busy == null
        if (connected) {
            OutlinedButton(shape = AvxButtonShape, enabled = idle, onClick = { start("send") { send() } }) {
                Text(if (busy == "send") "Sending…" else "Send now")
            }
        } else {
            OutlinedButton(shape = AvxButtonShape, enabled = idle && address.isNotBlank() && token.isNotBlank(), onClick = {
                start("connect") {
                    val o = HomeAssistant.connect(context, address, token.trim())
                    if (!o.ok) return@start o
                    token = ""
                    connected = true
                    address = prefs.haUrl
                    send().let { if (it.ok) ConnectionTest.Outcome(true, "Connected and sent.") else it }
                }
            }) { Text(if (busy == "connect") "Connecting…" else "Connect") }
        }
        TextButton(enabled = idle && (connected || (address.isNotBlank() && token.isNotBlank())), onClick = {
            start("test") { HomeAssistant.test(context, address, token.trim()) }
        }) { Text(if (busy == "test") "Testing…" else "Test") }
        if (connected) TextButton(enabled = idle, onClick = {
            start("disconnect") {
                HomeAssistant.disconnect(context)
                connected = false
                ConnectionTest.Outcome(true, "Disconnected. The device is still in Home Assistant.")
            }
        }) { Text("Disconnect") }
    }
    result?.let { TestResult(it) }
        ?: prefs.haError.takeIf { connected && it.isNotEmpty() }?.let { TestResult(ConnectionTest.Outcome(false, "Last sync: $it")) }
    Hint(
        if (connected) "Sent after each sync." + (prefs.haSentAt.takeIf { it > 0 }?.let { " Last sent ${Units.dateTime(it)}." } ?: "")
        else "The token is made in Home Assistant under your profile, Security. It is used once and not saved.",
    )
}

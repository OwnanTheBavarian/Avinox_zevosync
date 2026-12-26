package io.github.pr0zak.avinoxsync

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the bike sends, by Bluetooth message; see [BikeData]. */
@Composable
fun BikeDataScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val prefs = remember { Prefs(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            // What was collected stays while another app is in front, for example the share sheet.
            if (e == Lifecycle.Event.ON_RESUME) { Unknowns.start(); LiveRide.start(context) }
            if (e == Lifecycle.Event.ON_PAUSE) LiveRide.stopSoon(context)
        }
        lifecycle.addObserver(obs)
        view.keepScreenOn = true
        onDispose {
            lifecycle.removeObserver(obs)
            view.keepScreenOn = false
            if ((context as? Activity)?.isChangingConfigurations == true) LiveRide.stopSoon(context) else { LiveRide.stop(); Unknowns.stop() }
        }
    }
    val st by LiveRide.state.collectAsState()
    var snap by remember { mutableStateOf(Unknowns.snapshot()) }
    LaunchedEffect(Unit) { while (true) { snap = Unknowns.snapshot(); delay(500) } }
    // A bike without live ride data still sends its other messages.
    // Read from the flow, not from [st]: nothing recomposes once the app has left the screen, and the
    // connection has to end when LiveRide.stop() resets the state.
    LaunchedEffect(Unit) {
        LiveRide.state.map { it.link == LiveRide.Link.UNSUPPORTED }.distinctUntilChanged().collectLatest { noRideData ->
            if (noRideData) try { BikeBle.watch(context) { } } finally { BikeBle.disconnect() }
        }
    }
    var sharing by rememberSaveable { mutableStateOf(false) }
    val items = remember(snap) { BikeData.items(snap.rows) }
    val c = Avx.c
    Column(Modifier.fillMaxSize().background(c.app).systemBarsPadding()) {
        Bar("Debug data", onBack = onBack) {
            Button(onClick = { sharing = true }, enabled = items.isNotEmpty(), shape = AvxButtonShape, modifier = Modifier.padding(end = 12.dp)) { Text("Share report") }
        }
        val link = when (st.link) {
            LiveRide.Link.CONNECTING -> "Connecting"
            LiveRide.Link.ON -> "Connected"
            LiveRide.Link.OFF -> "Bike off"
            LiveRide.Link.AWAY -> "Not nearby"
            LiveRide.Link.BUSY -> "Bike busy"
            LiveRide.Link.NO_BLUETOOTH -> "No Bluetooth"
            LiveRide.Link.UNSUPPORTED -> "This bike sends no live ride data"
        }
        Text("$link, ${snap.messages} messages", fontSize = 13.sp, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            for (g in BikeData.GROUPS) group(g, items.filter { it.group == g })
            item(key = "end") { Spacer(Modifier.height(24.dp)) }
        }
    }
    if (sharing) ReportDialog(prefs, items, snap.messages) { sharing = false }
}

private fun androidx.compose.foundation.lazy.LazyListScope.group(title: String, rows: List<BikeData.Item>) {
    item(key = "head $title") {
        Text(title, style = AvxType.num(19, FontWeight.Bold), color = Avx.c.ink, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
    }
    if (rows.isEmpty()) item(key = "none $title") { Text("No messages received", fontSize = 14.sp, color = Avx.c.ink2) }
    items(rows, key = { "$title ${it.name} ${it.detail}" }) { r ->
        val c = Avx.c
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(r.name, fontSize = 14.sp, color = c.ink)
                if (r.detail.isNotEmpty()) Text(r.detail, fontSize = 12.sp, color = c.ink2)
            }
            Text(r.value, style = AvxType.num(16), color = c.ink, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 190.dp))
        }
    }
}

/** The report, to save as a file, copy or share. */
@Composable
private fun ReportDialog(prefs: Prefs, now: List<BikeData.Item>, messages: Int, onClose: () -> Unit) {
    var model by remember { mutableStateOf(prefs.bikeDataModel) }
    // As it was when the dialog opened, so what is read is what is shared.
    val items = remember { now }
    val count = remember { messages }
    val text = BikeData.report(items, count, model, BuildConfig.VERSION_NAME, Build.VERSION.RELEASE)
    ShareTextDialog("Share report", "This is the full report. It has no position, serial number or raw data.", text, "zevosync-debug", onClose = onClose) {
        OutlinedTextField(model, { model = it.take(60); prefs.bikeDataModel = model }, singleLine = true, label = { Text("Bike model (optional)") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
    }
}

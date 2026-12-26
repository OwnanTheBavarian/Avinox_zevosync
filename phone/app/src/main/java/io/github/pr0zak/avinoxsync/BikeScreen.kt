package io.github.pr0zak.avinoxsync

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Bike: a drawing of the bike with its battery level in the frame, the odometer and battery health, live ride and power, range by mode, and the setup. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BikeScreen(m: BikeModel, onLive: () -> Unit, onSuspension: () -> Unit, onBikeData: () -> Unit) {
    val c = Avx.c
    val context = LocalContext.current
    val side = Modifier.padding(horizontal = 16.dp)
    PullToRefreshBox(isRefreshing = m.refreshing, onRefresh = { m.refresh() }, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            Box(Modifier.padding(horizontal = 16.dp)) {
                AppHead("Bike") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        DisplayToggles()
                        BikeStatus(m)
                    }
                }
            }
            // Until the first new reading, the one from before the screen left.
            val live = m.live ?: m.held
            BikeFigure(m.battery(), live, updating = m.held != null)

            val latest = m.latest
            // From the bike while it is on; from the last ride otherwise.
            val odo = live?.odometerM?.let { it / 1000.0 } ?: latest?.doubleOrNull("odometer_km")
            Row(side.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Fact(odo?.let { "%,.1f".format(Units.dist(it)) } ?: "—", Units.distUnit, "Odometer", 42)
                live?.batteryHealth?.let { Fact("$it", "%", "Battery health", 30) }
                live?.chargeCycles?.let { Fact("$it", null, "Charge cycles", 30) }
            }

            Row(side.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiveRideButton(on = m.busy == null && (m.reach == BikeBle.Reach.ON || (BuildConfig.DEBUG && LiveRide.demo)), onLive, Modifier.weight(1f))
                HoldPower(m, Modifier.weight(1f))
            }

            if (live != null && live.ranges.isNotEmpty()) RangeByMode(live.ranges, side.padding(top = 20.dp))

            Column(side.padding(top = 18.dp)) {
                if (BikeData.shown(context)) {
                    val on = (m.reach == BikeBle.Reach.ON || (BuildConfig.DEBUG && LiveRide.demo)) && m.busy == null
                    InfoRow("Debug data", if (on) "" else "Not connected", onClick = if (on) onBikeData else null)
                }
                val s = m.suspension
                InfoRow("Suspension setup", when {
                    s == null -> "Not set up"
                    s.profile == null -> "Custom"
                    s.changes == 0 -> s.profile
                    else -> "${s.profile}, ${s.changes} changed"
                }, onClick = onSuspension)
                if (s != null) {
                    InfoRow("Rider and wheels", "${Units.weight(s.weightLbs)} ${Units.weightUnit}, ${s.wheel}")
                }
                live?.heartRateMonitor?.let { InfoRow("Heart rate monitor", if (it) "Connected" else "Not connected") }
                live?.chargeLimit?.let { InfoRow("Max charge", "$it%") }
                m.rides?.let { InfoRow("Rides stored", "${it.size}") }
                InfoRow("Paired as", runCatching { BikeBle.bondedBike(context)?.name }.getOrNull() ?: "No paired bike")
                latest?.optString("serial")?.takeIf { it.isNotBlank() }?.let { InfoRow("Serial", it) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** A large number with its name under it. */
@Composable
private fun Fact(value: String, unit: String?, name: String, size: Int) {
    Column {
        Num(value, size, unit = unit, weight = FontWeight.Bold, onBaseline = true)
        Text(name, fontSize = 13.sp, color = Avx.c.ink2, modifier = Modifier.padding(top = 3.dp))
    }
}

/** One line of the list: name left, value right, over a hairline. */
@Composable
private fun InfoRow(name: String, value: String, onClick: (() -> Unit)? = null) {
    val c = Avx.c
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClickLabel = "Open $name", role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = if (onClick != null) 14.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, fontSize = 14.sp, color = c.ink2)
        Text(value, style = AvxType.num(17), color = c.ink, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 12.dp))
        if (onClick != null) Text("Open", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.accent, modifier = Modifier.padding(start = 12.dp))
    }
}

/** The bike's own range estimate in each assist mode, with the charge it has now and with a full battery. */
@Composable
private fun RangeByMode(ranges: List<BikeBle.Range>, modifier: Modifier) {
    val c = Avx.c
    Column(modifier.fillMaxWidth()) {
        Text("Range left, the bike's estimate", fontSize = 13.sp, color = c.ink2)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            ranges.forEach { r ->
                Column(Modifier.weight(1f)) {
                    Text(r.mode, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AssistColors.of(r.mode))
                    Num("%.0f".format(Units.dist(r.nowKm.toDouble())), 26, unit = Units.distUnit, onBaseline = true)
                    Text("%.0f when full".format(Units.dist(r.fullKm.toDouble())), fontSize = 11.5.sp, color = c.ink2, maxLines = 1)
                }
            }
        }
    }
}

/** Opens the live ride view; gray and off unless the bike is on and not used by a sync or command. */
@Composable
private fun LiveRideButton(on: Boolean, onOpen: () -> Unit, modifier: Modifier) {
    val c = Avx.c
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(14.dp)).background(if (on) c.accent else c.panel2)
            .clickable(enabled = on, onClickLabel = "Open live ride", role = Role.Button, onClick = onOpen),
        contentAlignment = Alignment.Center,
    ) { Text("Live ride", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (on) c.accentInk else c.mute) }
}

/**
 * Power behind a press-and-hold (1.2 s), so it can't happen by accident: the
 * outline fills while held and the command goes out when it is full.
 */
@Composable
private fun HoldPower(m: BikeModel, modifier: Modifier = Modifier) {
    val c = Avx.c
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    // The debug demo shows the bike as on.
    val reach = if (BuildConfig.DEBUG && DemoFlags.discharging) BikeBle.Reach.ON else m.reach
    val powering = m.busy?.startsWith("Powering") == true
    val on = reach == BikeBle.Reach.ON
    val ready = m.busy == null && (reach == BikeBle.Reach.ON || reach == BikeBle.Reach.OFF)
    val text = when {
        powering -> m.busy!!
        m.busy != null -> "Busy · ${m.busy}"
        reach == null -> "Checking the bike…"
        reach == BikeBle.Reach.AWAY -> "Bike not nearby"
        on -> "Hold to turn off"
        else -> "Hold to turn on"
    }
    val col = if (on) c.warn else c.accent
    val fire = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        m.power(on = !on)
    }
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(14.dp))
            .semantics { if (ready) onLongClick(label = text) { fire(); true } }
            .pointerInput(ready, on) {
                if (!ready) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    val job = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(1200, easing = LinearEasing))
                        fire()
                    }
                    waitForUpOrCancellation()
                    if (progress.value < 1f) {
                        job.cancel()
                        scope.launch { progress.animateTo(0f, tween(200)) }
                    } else {
                        scope.launch { progress.snapTo(0f) }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx())
            if (progress.value > 0f) drawRoundRect(col.copy(alpha = 0.22f), size = Size(size.width * progress.value, size.height), cornerRadius = r)
            drawRoundRect(
                if (ready) col.copy(alpha = 0.6f) else c.line, cornerRadius = r,
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.PowerSettingsNew, null, tint = if (ready) col else c.mute, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (ready) c.ink else c.mute, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

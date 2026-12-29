package io.github.pr0zak.avinoxsync

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pr0zak.avinoxsync.store.LocalStore
import io.github.pr0zak.avinoxsync.store.MergeSuggestion
import io.github.pr0zak.avinoxsync.store.Merges
import io.github.pr0zak.avinoxsync.store.ShownRide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The ride numbers of a merged ride, in order; empty for a ride of its own. */
internal fun mergedNumbers(r: JSONObject): List<Int> =
    r.optJSONArray("merged")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optInt("ride_id") } } ?: emptyList()

/** "45 s", "14 min" or "3 h 5 min". */
internal fun gapText(s: Long): String = when {
    s < 60 -> "$s s"
    s < 3600 -> "${s / 60} min"
    else -> "${s / 3600} h" + if (s % 3600 >= 60) " ${s % 3600 / 60} min" else ""
}

private suspend fun <T> stored(what: String, block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    AppLog.w("ZevoSync", "$what failed", e)
    null
}

@Composable
private fun RideLine(s: ShownRide) {
    val at = s.row.start * 1000
    Text("${Units.weekdayDate(at)}, ${Units.time(at)} · %.1f %s".format(Units.dist(s.row.distanceKm), Units.distUnit), fontSize = 13.sp, color = Avx.c.ink2)
}

/** Above the ride list: rides that look like one outing, one group at a time. Nothing is merged without a tap. */
@Composable
internal fun MergeCard(rides: List<JSONObject>?, onChange: suspend () -> Unit) {
    val context = LocalContext.current
    val merges = remember { Merges(LocalStore(context)) }
    val scope = rememberCoroutineScope()
    val c = Avx.c
    var found by remember { mutableStateOf<List<MergeSuggestion>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(rides) { stored("looking for rides to merge") { merges.suggestions() }?.let { found = it } }
    val m = found.firstOrNull() ?: return
    fun act(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            stored("merging") { block() }
            stored("looking for rides to merge") { merges.suggestions() }?.let { found = it }
            onChange()
            busy = false
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.panel).border(1.dp, c.line, RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Merge ${m.rides.size} rides into one?" + if (found.size > 1) " (1 of ${found.size})" else "", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
        m.rides.forEach { RideLine(it) }
        Text(
            "The next ride started ${if (m.rides.size > 2) "at most " else ""}${gapText(m.gapS)} later, near where the last one ended.",
            fontSize = 12.sp, color = c.mute,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(shape = AvxButtonShape, enabled = !busy, onClick = { act { merges.merge(m.rides.map { it.row.id }) } }) { Text("Merge") }
            TextButton(enabled = !busy, onClick = { act { merges.skip(m) } }) { Text("Keep separate") }
        }
    }
}

/** Ride page buttons: merge with the ride before or after, and split a merged ride. */
@Composable
internal fun MergeButtons(id: Int, r: JSONObject, onChange: () -> Unit) {
    val context = LocalContext.current
    val merges = remember { Merges(LocalStore(context)) }
    val scope = rememberCoroutineScope()
    val numbers = mergedNumbers(r)
    var near by remember { mutableStateOf<List<ShownRide>>(emptyList()) }
    var ask by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(r) { near = stored("reading the rides around it") { merges.neighbors(id.toLong()) }.orEmpty() }
    fun act(block: suspend () -> Unit) {
        ask = null
        scope.launch { stored("merging") { block() }; onChange() }
    }
    if (near.isNotEmpty()) OutlinedButton(shape = AvxButtonShape, onClick = { ask = "merge" }) { Text("Merge") }
    if (numbers.size > 1) OutlinedButton(shape = AvxButtonShape, onClick = { ask = "split" }) { Text("Split") }
    when (ask) {
        "merge" -> AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("Merge with") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    near.forEach { s ->
                        OutlinedButton(shape = AvxButtonShape, modifier = Modifier.fillMaxWidth(), onClick = { act { merges.merge(listOf(id.toLong(), s.row.id)) } }) { RideLine(s) }
                    }
                    Text("The rides are shown as one. Split brings them back.", fontSize = 13.sp)
                }
            },
            confirmButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
        "split" -> SplitDialog(numbers.size, onDismiss = { ask = null }) { act { merges.split(id.toLong()) } }
    }
}

@Composable
private fun SplitDialog(parts: Int, onDismiss: () -> Unit, onSplit: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Split ride?") },
    text = { Text("The $parts original rides are shown separately again.") },
    confirmButton = { TextButton(onClick = onSplit) { Text("Split") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

/** For a merged ride that cannot be opened because one of its files is missing or damaged: the others open again once it is split. */
@Composable
internal fun SplitUnreadable(id: Int, onChange: () -> Unit) {
    val context = LocalContext.current
    val merges = remember { Merges(LocalStore(context)) }
    val scope = rememberCoroutineScope()
    var parts by remember(id) { mutableStateOf(0) }
    var ask by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) { parts = stored("reading the merged rides") { merges.shown(id.toLong())?.parts?.size } ?: 0 }
    if (parts > 1) OutlinedButton(shape = AvxButtonShape, onClick = { ask = true }) { Text("Split") }
    if (ask) SplitDialog(parts, onDismiss = { ask = false }) {
        ask = false
        parts = 0
        scope.launch { stored("splitting") { merges.split(id.toLong()) }; onChange() }
    }
}

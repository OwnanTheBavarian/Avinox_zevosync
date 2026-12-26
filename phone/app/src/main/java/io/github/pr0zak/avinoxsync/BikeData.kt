package io.github.pr0zak.avinoxsync

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The "Debug data" page: what the bike sends, by Bluetooth message, and a report a rider can share.
 * Raw bytes are never shown or reported, because on another bike they could hold a position or a serial number.
 */
object BikeData {
    private var state by mutableStateOf<Boolean?>(null)
    fun shown(context: Context): Boolean = state ?: Prefs(context).bikeData
    fun show(context: Context, on: Boolean) { Prefs(context).bikeData = on; state = on }

    /** [detail]: where the value is in its message, and "unconfirmed" when only the Avinox Ride app's code gives its meaning. */
    data class Item(val group: String, val name: String, val value: String, val detail: String = "")

    const val STATUS = "Status (57/09)"
    const val RIDE = "Ride data (57/84)"
    const val OTHER = "Other messages"
    val GROUPS = listOf(STATUS, RIDE, OTHER)

    private val MODES = mapOf(31 to "Eco", 35 to "Trail", 39 to "Turbo", 43 to "Auto")
    private val KNOWN = mapOf(
        "57/09.25.byte 25 bit 4" to "Heart rate monitor",
        "57/09.55.byte 55" to "Battery health",
        "57/09.64.bytes 64–65" to "Charge cycles",
        "57/84.14" to "Speed, cadence, gear",
        "57/84.15" to "Motor, rider power",
    )
    private val NOT_READ = setOf("unknown", "always 0 so far")

    /** The page's rows. */
    fun items(rows: List<Unknowns.Row>): List<Item> = rows.mapNotNull { r ->
        val f = r.field
        val changes = if (r.changes == 1) "1 change" else "${r.changes} changes"
        val mode = if (f.key.startsWith("57/09.")) MODES[f.key.split(".")[1].toInt()] else null
        val group = when (f.group) { Unknowns.PUSHED -> STATUS; Unknowns.RIDE -> RIDE; else -> OTHER }
        when {
            f.key == "57/84.1" -> null                                 // a clock
            mode != null -> Item(group, "Range in $mode, now of full", f.value + " km", f.name)
            f.key in KNOWN -> Item(group, KNOWN.getValue(f.key), when (f.key) {
                "57/09.25.byte 25 bit 4" -> if (f.value == "on") "Connected" else "Not connected"
                "57/09.55.byte 55" -> f.value + "%"
                else -> f.value
            }, when (f.key) { "57/84.14" -> "bytes 30–34"; "57/84.15" -> "bytes 14–17"; else -> f.name })
            f.key.startsWith("57/03.") -> Item(group, f.name.removePrefix("57/03 ").replaceFirstChar { it.uppercase() }, f.value, "57/03, unconfirmed")
            group == OTHER -> if ("/" in f.key.drop(5)) Item(group, f.name, changes) else null      // else: single bytes of a listed message
            f.guess in NOT_READ -> Item(group, f.name.replaceFirstChar { it.uppercase() }, changes)
            else -> Item(group, if (f.key.startsWith("57/09.63.")) "Lock allowed and display mode" else f.title, f.value, "${f.name}, unconfirmed")
        }
    }

    /** Everything a shared report holds. */
    fun report(items: List<Item>, messages: Int, model: String, version: String, android: String): String = buildString {
        appendLine("ZevoSync $version, Android $android")
        appendLine("Bike: ${model.trim().ifEmpty { "not given" }}")
        appendLine("Messages: $messages")
        for (title in GROUPS) {
            val list = items.filter { it.group == title }
            if (list.isEmpty()) continue
            appendLine()
            appendLine(title)
            list.forEach { appendLine("- ${it.name}: ${it.value}" + if (it.detail.isEmpty()) "" else " (${it.detail})") }
        }
    }.trimEnd()
}

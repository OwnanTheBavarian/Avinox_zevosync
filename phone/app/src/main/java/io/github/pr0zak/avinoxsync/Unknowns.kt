package io.github.pr0zak.avinoxsync

/**
 * Every message from the bike, split into its values, for the "Debug data" page ([BikeData]).
 * Collects only while that page is open, and keeps nothing afterwards.
 */
object Unknowns {
    /** One value on the screen. [guess] is what the Avinox Ride app's code suggests it is. */
    data class Field(val key: String, val group: String, val name: String, val value: String, val guess: String = "", val noisy: Boolean = false) {
        /** The likely meaning first, where there is one. */
        val title get() = if (guess.isEmpty() || guess == "unknown") name else guess.replaceFirstChar { it.uppercase() }
    }

    data class Row(val field: Field, val changes: Int)
    data class Snapshot(val rows: List<Row>, val messages: Int)

    const val PUSHED = "Status message 57/09"
    const val RIDE = "Ride data 57/84"
    const val OTHER = "Other messages"
    val GROUPS = listOf(PUSHED, RIDE, OTHER)

    // ---- decoding (no Android here: unit tested)

    private fun u8(p: ByteArray, i: Int) = p[i].toInt() and 0xFF
    private fun u16(p: ByteArray, i: Int) = u8(p, i) or (u8(p, i + 1) shl 8)
    private fun u32(p: ByteArray, i: Int) = u16(p, i).toLong() or (u16(p, i + 2).toLong() shl 16)
    private fun f32(p: ByteArray, i: Int) = Float.fromBits(u32(p, i).toInt())
    private fun num(f: Float) = "%.2f".format(java.util.Locale.US, f)
    fun hex(p: ByteArray) = p.joinToString(" ") { "%02x".format(it) }

    // A bike with another message layout could have its position or serial number where these values
    // are expected. So a message is split into values only when it has the known length and every
    // larger number is one a bike can have; any other message is listed by its length only.
    private fun isStatus(p: ByteArray) = p.size == 66 && (31..45 step 2).all { u16(p, it) < 1_000 } && u16(p, 64) < 10_000
    private fun isRide(p: ByteArray) = p.size == 35 && listOf(10, 12, 14, 16).all { u16(p, it) < 5_000 } &&
        (18..32 step 2).all { u16(p, it) < 500 }
    private fun isCycling(p: ByteArray) = p.size == 37 && (1..17 step 4).all { f32(p, it) in 0f..5_000f } &&
        listOf(21, 25, 29).all { u32(p, it) < 200_000_000 } && u32(p, 33) < 100

    fun fields(set: Int, id: Int, p: ByteArray): List<Field> = when {
        set == 0x57 && id == 0x09 && isStatus(p) -> status(p)
        set == 0x57 && id == 0x84 && isRide(p) -> ride(p)
        set == 0x57 && id == 0x03 && isCycling(p) -> cycling(p)
        else -> {
            val key = "%02x/%02x".format(set, id)
            val known = when (key) {
                "57/0b" -> "charging"
                "57/23" -> "accessories, maybe the derailleur"
                "57/01" -> "Bluetooth part"
                "21/06" -> "counter"
                else -> ""
            }
            buildList {
                add(Field("$key/${p.size}", OTHER, "$key, ${p.size} bytes", hex(p), known))
                if (key == "57/0b" && p.size >= 7) {
                    for (i in listOf(0, 3, 4, 5, 6)) add(Field("$key.$i", OTHER, "57/0b byte $i", "${u8(p, i)}"))
                    add(Field("$key.1", OTHER, "57/0b bytes 1–2", "${u16(p, 1)}", "falls while charging"))
                }
                if (key == "57/23" && p.size > 4) add(Field("$key.4", OTHER, "57/23 byte 4", "${u8(p, 4)}"))
            }
        }
    }

    private fun status(p: ByteArray): List<Field> {
        fun f(i: Int, name: String, value: Any, guess: String) = Field("57/09.$i.$name", PUSHED, name, "$value", guess)
        val flags = u32(p, 25)
        fun bit(n: Int) = if (flags shr n and 1L == 1L) "on" else "off"
        val rest = (0..31).filter { it > 4 && flags shr it and 1L == 1L }
        return buildList {
            add(f(25, "byte 25 bit 4", bit(4), "heart rate monitor connected"))
            add(f(25, "byte 25 bit 0", bit(0), "wireless shifter 1 connected"))
            add(f(25, "byte 25 bit 1", bit(1), "wireless shifter 2 connected"))
            add(f(25, "byte 25 bit 2", bit(2), "front tire sensor connected"))
            add(f(25, "byte 25 bit 3", bit(3), "rear tire sensor connected"))
            add(f(25, "bytes 25–28 other bits on", rest.joinToString().ifEmpty { "none" }, "unknown"))
            add(f(56, "byte 56", u8(p, 56), "GPS strength"))
            add(f(60, "byte 60", u8(p, 60), "lock state"))
            add(f(61, "byte 61", u8(p, 61), "recording state"))
            add(f(63, "byte 63", "%d (bits %s)".format(u8(p, 63), u8(p, 63).toString(2).padStart(8, '0')), "bit 0 lock allowed, bit 1 display mode"))
            add(f(62, "byte 62", u8(p, 62), "SIM card"))
            add(f(24, "byte 24", u8(p, 24), "alarm level"))
            add(f(22, "bytes 22, 23", "${u8(p, 22)}, ${u8(p, 23)}", "mobile network signal and state"))
            add(f(18, "bytes 18–21", hex(p.copyOfRange(18, 22)), "unknown"))
            add(f(29, "bytes 29, 30", "${u8(p, 29)}, ${u8(p, 30)}", "tire pressures"))
            for ((n, mode) in listOf("Eco", "Trail", "Turbo", "Auto").withIndex()) {
                val i = 31 + n * 4
                add(f(i, "bytes $i–${i + 3}", "${u16(p, i + 2)} of ${u16(p, i)}", "range now of full, maybe $mode"))
            }
            add(f(55, "byte 55", u8(p, 55), "battery health %"))
            add(f(64, "bytes 64–65", u16(p, 64), "charge cycles"))
        }
    }

    private fun ride(p: ByteArray): List<Field> {
        fun f(i: Int, name: String, value: Any, guess: String) = Field("57/84.$i", RIDE, name, "$value", guess)
        return buildList {
            add(f(0, "byte 0", u8(p, 0), "always 0 so far"))
            add(f(1, "bytes 1–8", "%.1f s".format(java.util.Locale.US, (u32(p, 1) + (u32(p, 5) shl 32)) / 1000.0), "clock"))
            add(f(10, "bytes 10–13", "${u16(p, 10)} W, ${u16(p, 12)} W", "highest motor, rider power"))
            add(f(18, "bytes 18–21", "${u16(p, 18)} Nm, ${u16(p, 20)} Nm", "highest motor, rider torque"))
            add(f(26, "bytes 26–29", "${u16(p, 26)} km/h, ${u16(p, 28)} rpm", "highest speed, cadence"))
            add(f(14, "speed, cadence, gear", "${u16(p, 30)} km/h, ${u16(p, 32)} rpm, ${u8(p, 34)}", "known, for comparison"))
            add(f(15, "motor, rider power", "${u16(p, 14)} W, ${u16(p, 16)} W", "known, for comparison"))
        }
    }

    /** Never seen from a bike yet; the order is the Avinox Ride app's. */
    private fun cycling(p: ByteArray): List<Field> {
        fun f(i: Int, name: String, value: Any) = Field("57/03.$i", OTHER, "57/03 $name", "$value", "from the app's code")
        return listOf(
            f(0, "assist", p[0].toInt()),
            f(1, "speed", num(f32(p, 1))), f(5, "motor power", num(f32(p, 5))), f(9, "pedal power", num(f32(p, 9))),
            f(13, "pedal speed", num(f32(p, 13))), f(17, "pedal torque", num(f32(p, 17))),
            f(21, "ride time", u32(p, 21)), f(25, "ride distance", u32(p, 25)),
            f(29, "total distance", u32(p, 29)), f(33, "shift level", u32(p, 33)),
        )
    }

    // ---- collecting

    @Volatile var on = false
        private set
    private val rows = LinkedHashMap<String, Row>()
    private var messages = 0

    @Synchronized fun start() {
        if (on) return
        rows.clear(); messages = 0
        on = true
    }

    @Synchronized fun stop() {
        on = false
        rows.clear()
    }

    /** Every message from the bike, on the Bluetooth thread. */
    @Synchronized fun onFrame(f: BikeBle.Frame) {
        if (!on) return
        messages++
        // The position is never kept.
        val p = if (f.set == 0x57 && f.id == 0x09 && f.payload.size >= 18) f.payload.copyOf().also { it.fill(0, 2, 18) } else f.payload
        // The answers to the connection's own questions, and downloads, are known.
        if (f.set == 0x57 && f.id in listOf(0x06, 0x07, 0x12, 0x13, 0x14) || f.set == 0 && f.id == 0x2a) return
        update(fields(f.set, f.id, p))
    }

    private fun update(fields: List<Field>) {
        for (f in fields) {
            val old = rows[f.key]
            val changed = old != null && old.field.value != f.value
            rows[f.key] = Row(f, (old?.changes ?: 0) + if (changed) 1 else 0)
        }
    }

    @Synchronized fun snapshot() = Snapshot(rows.values.toList(), messages)
}

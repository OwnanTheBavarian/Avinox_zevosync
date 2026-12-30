package io.github.pr0zak.avinoxsync.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Builds small synthetic ride files, so CI needs no private ride data. */
class RideParserTest {

    private class Msg {
        val out = ByteArrayOutputStream()
        private fun varint(v: Long) {
            var x = v
            while (true) {
                if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }
                out.write(((x and 0x7F) or 0x80).toInt())
                x = x ushr 7
            }
        }
        fun v(field: Int, value: Long) = apply { varint((field.toLong() shl 3) or 0); varint(value) }
        fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
        fun i32(field: Int, value: Int) = apply {
            varint((field.toLong() shl 3) or 5)
            for (i in 0 until 4) out.write((value ushr (8 * i)) and 0xFF)
        }
        fun len(field: Int, payload: ByteArray) = apply {
            varint((field.toLong() shl 3) or 2); varint(payload.size.toLong()); out.write(payload)
        }
        fun d(field: Int, value: Double) = apply {
            varint((field.toLong() shl 3) or 1)
            val bits = value.toRawBits()
            for (i in 0 until 8) out.write(((bits ushr (8 * i)) and 0xFF).toInt())
        }
        fun bytes() = out.toByteArray()
    }

    private fun le32(b: ByteArray, p: Int, v: Long) { for (i in 0 until 4) b[p + i] = ((v ushr (8 * i)) and 0xFF).toByte() }

    private fun header(rideId: Long = 1234, start: Long = 1_700_000_000, end: Long = 1_700_003_600, serial: String = "TESTSERIAL01"): ByteArray {
        val h = ByteArray(RideParser.HEADER_SIZE)
        le32(h, 0, 0xA5A5A5A5L); h[4] = 8
        le32(h, 6, rideId); le32(h, 10, start); le32(h, 14, end)
        le32(h, 22, 123.5f.toRawBits().toLong()); le32(h, 26, 98.25f.toRawBits().toLong())
        serial.toByteArray().copyInto(h, 110)
        return h
    }

    private fun frame(payload: ByteArray): ByteArray {
        val f = ByteArray(payload.size + 6)
        f[0] = 0xEB.toByte(); f[1] = 0x02
        f[2] = (payload.size and 0xFF).toByte(); f[3] = (payload.size shr 8).toByte()
        payload.copyInto(f, 4)
        return f
    }

    private fun file(vararg frames: ByteArray) = frames.fold(header()) { acc, f -> acc + frame(f) }

    @Test fun header_fields() {
        val r = RideParser.parse(file())
        assertEquals(1234L, r.rideId)
        assertEquals(3600L, r.durationS)
        assertEquals(123.5, r.ascentM, 0.0)
        assertEquals(98.25, r.descentM, 0.0)
        assertEquals("TESTSERIAL01", r.serial)
        assertEquals(0, r.samples.size)
        assertEquals(0.0, r.distanceKm, 0.0)
    }

    @Test fun unsigned_header_ints() {
        val h = header(rideId = 0xFFFF_FFF0L, start = 0xF000_0000L, end = 0xF000_0010L)
        val r = RideParser.parse(h)
        assertEquals(0xFFFF_FFF0L, r.rideId)
        assertEquals(16L, r.durationS)
    }

    @Test fun sample_scaling_and_missing_values() {
        val s = Msg().v(72, 1_700_000_001).v(7, 2534).v(8, 3).v(9, 8550).v(13, 21050).v(22, 7)
            .v(23, 1234).d(31, 37.85).d(32, -122.505).v(39, -1250L).v(40, -350L)
            .v(41, 2150).v(42, 9876).v(51, 142).v(52, 45000).v(71, 88).v(73, 2_345_678).bytes()
        val x = RideParser.parse(file(s)).samples.single()
        assertEquals(1_700_000_001L, x.timestamp)
        assertEquals(25.34, x.speed, 0.0)
        assertEquals(3, x.assist)
        assertEquals(85.5, x.cadence, 0.0)
        assertEquals(210.5, x.riderPower, 0.0)
        assertEquals(0.0, x.motorPower, 0.0) // absent = 0
        assertEquals(7, x.gear)
        assertEquals(1.234, x.distanceKm, 0.0)
        assertEquals(37.85, x.latitude!!, 0.0)
        assertEquals(-122.505, x.longitude!!, 0.0)
        assertEquals(-12.5, x.altitudeM!!, 0.0) // signed 64-bit varint
        assertEquals(-3.5, x.gradientPct, 0.0)
        assertEquals(21.5, x.temperatureC!!, 0.0)
        assertEquals(98.76, x.pressureKpa!!, 0.0)
        assertEquals(142, x.heartRate)
        assertEquals(45.0, x.riderEnergyKj, 0.0)
        assertEquals(88, x.batteryPct)
        assertEquals(2345.678, x.odometerKm!!, 0.0)
    }

    @Test fun sentinels_and_zero_as_missing() {
        val a = Msg().v(41, -99900L).v(51, 0).v(71, 0).v(73, 0).bytes()
        val b = Msg().v(71, 91).v(73, 1500).bytes()
        val c = Msg().v(71, 90).v(73, 1510).bytes()
        val d = Msg().v(71, 0).bytes()
        val r = RideParser.parse(file(a, b, c, d))
        val x = r.samples[0]
        assertNull(x.temperatureC)
        assertNull(x.heartRate)
        assertNull(x.latitude)
        assertNull(x.altitudeM)
        assertEquals(91, r.batteryStart)
        assertEquals(90, r.batteryEnd)
        assertEquals(1.51, r.odometerEndKm!!, 0.0)
    }

    @Test fun bad_files() {
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(ByteArray(10)) }
        val wrongMagic = header().also { it[0] = 0 }
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(wrongMagic) }
        val badType = file(Msg().v(7, 1).bytes()).also { it[RideParser.HEADER_SIZE] = 0x01 }
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(badType) }
        val truncatedHeader = header() + byteArrayOf(0xEB.toByte(), 0x02)
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(truncatedHeader) }
    }

    /** A file with a header of [size] bytes, version [version], and frames of type [type]. */
    private fun other(version: Int, size: Int, type: Int = 0x02EB, vararg frames: ByteArray): ByteArray {
        val h = header().copyOf(size).also { it[4] = version.toByte() }
        return frames.fold(h) { acc, f -> acc + frame(f).also { it[1] = (type shr 8).toByte() } }
    }

    @Test fun version_6_has_a_shorter_header() {
        val r = RideParser.parse(other(6, 163, frames = arrayOf(Msg().v(7, 1850).bytes(), Msg().v(7, 2000).bytes())))
        assertEquals(listOf(18.5, 20.0), r.samples.map { it.speed })
        assertEquals("TESTSERIAL01", r.serial); assertEquals(1234L, r.rideId)
    }

    @Test fun both_frame_types_are_read() {
        val r = RideParser.parse(other(8, 251, 0x00EB, Msg().v(7, 1850).bytes()) + frame(Msg().v(7, 2000).bytes()))
        assertEquals(listOf(18.5, 20.0), r.samples.map { it.speed })
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(other(8, 251, 0x01EB, Msg().v(7, 1).bytes())) }
    }

    @Test fun an_unknown_version_is_read_when_whole_samples_reach_the_end() {
        val f = other(10, 300, frames = arrayOf(Msg().v(7, 1850).bytes(), Msg().v(7, 2000).bytes()))
        assertEquals(2, RideParser.parse(f).samples.size)
        val e = assertThrows(RideParser.FormatException::class.java) { RideParser.parse(f + byteArrayOf(1)) }
        assertEquals(true, e.message!!.endsWith("file version 10"))
    }

    private fun speed(kmh100: Long) = Msg().v(7, kmh100).bytes()

    @Test fun a_sample_that_happens_to_start_at_the_usual_place_does_not_hide_the_ones_before() {
        // 163 + 4 + 82 + 2 = 251: the second sample starts where a longer header would end.
        val first = Msg().v(7, 1850).len(99, ByteArray(76)).bytes()
        assertEquals(82, first.size)
        assertEquals(2, RideParser.parse(other(7, 163, frames = arrayOf(first, speed(2000)))).samples.size)
        // A longer header with a sample marker inside it.
        val f = other(10, 300, frames = arrayOf(speed(1850), speed(2000)))
        f[251] = 0xEB.toByte(); f[252] = 0x02
        assertEquals(2, RideParser.parse(f).samples.size)
    }

    @Test fun a_damaged_first_sample_is_refused_not_skipped() {
        for (v in listOf(6 to 163, 8 to 251, 9 to 251)) {
            val f = other(v.first, v.second, frames = arrayOf(speed(1850), speed(2000)))
            f[v.second] = 0x01
            assertThrows(RideParser.FormatException::class.java) { RideParser.parse(f) }
        }
        val cut = header().copyOf(200).also { it[194] = 0xEB.toByte() }
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(cut) }
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(other(10, 251)) }
    }

    @Test fun version_6_keeps_a_last_sample_that_is_cut_short() {
        val f = other(6, 163, frames = arrayOf(speed(1850), speed(2000)))
        assertEquals(2, RideParser.parse(f.copyOf(f.size - 2)).samples.size)
    }

    @Test(timeout = 20_000) fun many_starts_leading_to_the_same_frames_are_walked_once() {
        val f = ByteArray(32_000_001)
        header().copyInto(f); f[4] = 10
        for (p in 1028..f.size - 7 step 6) f[p] = 0xEB.toByte()
        for (p in 128..1020 step 4) {
            f[p] = 0xEB.toByte(); f[p + 1] = 0
            val n = 1028 - p - 6
            f[p + 2] = (n and 0xFF).toByte(); f[p + 3] = (n shr 8).toByte()
        }
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(f) }
    }

    @Test fun last_frame_cut_short_keeps_what_is_there() {
        val full = file(Msg().v(7, 1000).v(8, 2).bytes())
        // Drop the trailer and the last byte of the payload: the frame's
        // length now runs past the end; the assist value is cut, so the
        // varint is truncated and parsing fails, as in proto.py.
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(full.copyOf(full.size - 3)) }
        // Dropping only the trailer keeps the whole sample.
        assertEquals(10.0, RideParser.parse(full.copyOf(full.size - 2)).samples.single().speed, 0.0)
    }

    private fun fails(m: Msg) =
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(file(m.bytes())) }

    private fun one(m: Msg) = RideParser.parse(file(m.bytes())).samples.single()

    @Test fun unknown_fields_of_every_wire_type_are_skipped() {
        val x = one(Msg().i32(99, 5).len(98, byteArrayOf(1, 2, 3)).d(97, 1.0).v(96, 4).v(7, 500))
        assertEquals(5.0, x.speed, 0.0)
    }

    @Test fun unsupported_wire_types() {
        for (wire in listOf(3, 4, 6, 7)) fails(Msg().raw((7 shl 3) or wire, 0))
    }

    @Test fun truncated_values() {
        fails(Msg().raw((7 shl 3) or 5, 1, 2))           // fixed32 with 2 bytes
        fails(Msg().raw((31 shl 3) or 1, 1, 2, 3, 4))    // fixed64 with 4 bytes
        fails(Msg().raw((7 shl 3) or 0, 0x80))           // varint without its last byte
        fails(Msg().raw(0x80))                           // tag without its last byte
    }

    @Test fun length_past_the_end_ends_the_message() {
        // Field 98 claims 100 bytes; the speed field after it is inside them.
        val x = one(Msg().raw((98 shl 3) or 2, 100).v(7, 500))
        assertEquals(0.0, x.speed, 0.0)
    }

    @Test fun varint_over_64_bits_is_refused() {
        fails(Msg().raw(7 shl 3, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x02)) // 2^64
        fails(Msg().raw(7 shl 3, *IntArray(11) { 0x81 }, 0x01))                            // 12 bytes
        // 2^64 - 1 is the largest 64-bit value and is accepted (as unsigned).
        val x = one(Msg().raw(7 shl 3, *IntArray(9) { 0xFF }, 0x01))
        assertEquals(1.8446744073709552E17, x.speed, 0.0)
    }

    @Test fun wrong_wire_type_on_a_known_field_is_refused() {
        fails(Msg().len(7, "2500".toByteArray()))
        fails(Msg().len(31, ByteArray(8)))
    }

    @Test fun field_number_past_32_bits_is_not_a_known_field() {
        // Tag ((2^32 + 7) << 3): field 4294967303, not field 7.
        val x = one(Msg().raw(0xB8, 0x80, 0x80, 0x80, 0x80, 0x01, 0xE8, 0x07))
        assertEquals(0.0, x.speed, 0.0)
    }

    @Test fun integer_fields_out_of_range_are_refused() {
        fails(Msg().v(8, 1L shl 31))          // assist
        fails(Msg().v(22, 1L shl 31))         // gear
        fails(Msg().v(51, 1L shl 32))         // heart rate
        fails(Msg().v(71, 1L shl 32))         // battery
        fails(Msg().v(72, Long.MIN_VALUE))    // timestamp 2^63
        fails(Msg().v(72, RideParser.MAX_TIMESTAMP + 1)) // past year 9999
        fails(Msg().v(75, -1L))               // event 2^64 - 1
        assertEquals(RideParser.MAX_TIMESTAMP, one(Msg().v(72, RideParser.MAX_TIMESTAMP)).timestamp)
    }

    @Test fun large_values_divide_with_one_rounding() {
        // Python: 9007199254740993 / 100 == 90071992547409.9375 (a plain
        // Long-to-Double conversion first would give ...921875).
        assertEquals(90071992547409.9375, one(Msg().v(7, (1L shl 53) + 1)).speed, 0.0)
        assertEquals(-90071992547409.9375, one(Msg().v(39, -((1L shl 53) + 1))).altitudeM!!, 0.0)
        assertEquals(9007199254740.995, one(Msg().v(23, (1L shl 53) + 3)).distanceKm, 0.0)
    }

    @Test fun later_duplicate_field_wins() {
        assertEquals(2.0, one(Msg().v(7, 100).v(7, 200)).speed, 0.0)
    }

    @Test fun all_power_and_torque_fields() {
        val x = one(Msg().v(10, 1000).v(11, 2000).v(12, 3000).v(14, 40000).v(15, 50000).v(75, 9))
        assertEquals(10.0, x.motorTorque, 0.0)
        assertEquals(20.0, x.riderTorque, 0.0)
        assertEquals(30.0, x.totalTorque, 0.0)
        assertEquals(400.0, x.motorPower, 0.0)
        assertEquals(500.0, x.totalPower, 0.0)
        assertEquals(9L, x.event)
    }

    @Test fun empty_frame_is_an_empty_sample() {
        val r = RideParser.parse(file(ByteArray(0), Msg().v(23, 2500).bytes(), ByteArray(0)))
        assertEquals(3, r.samples.size)
        assertEquals(Sample(), r.samples[0])
        assertEquals(2.5, r.distanceKm, 0.0)
        assertNull(r.batteryStart)
        assertNull(r.odometerEndKm)
    }

    @Test fun serial_edge_cases() {
        val h = header(serial = "")
        "AB".toByteArray().copyInto(h, 110); h[112] = 0xC3.toByte(); h[113] = 0; h[114] = 'Z'.code.toByte()
        assertEquals("AB\uFFFD", RideParser.parse(h).serial)
        val full = header(serial = "")
        ByteArray(18) { 'S'.code.toByte() }.copyInto(full, 110)
        assertEquals("S".repeat(18), RideParser.parse(full).serial)
    }

    @Test fun non_finite_coordinates_are_missing() {
        val x = one(Msg().d(31, Double.NaN).d(32, Double.POSITIVE_INFINITY))
        assertNull(x.latitude)
        assertNull(x.longitude)
    }

    @Test fun non_finite_climb_is_refused() {
        for (offset in listOf(22, 26)) {
            val h = header().also { le32(it, offset, java.lang.Float.floatToRawIntBits(Float.NaN).toLong()) }
            assertThrows(RideParser.FormatException::class.java) { RideParser.parse(h) }
        }
    }

    @Test fun too_many_samples() {
        val empty = frame(ByteArray(0))
        val out = java.io.ByteArrayOutputStream()
        out.write(header())
        repeat(RideParser.MAX_SAMPLES) { out.write(empty) }
        assertEquals(RideParser.MAX_SAMPLES, RideParser.parse(out.toByteArray()).samples.size)
        out.write(empty)
        assertThrows(RideParser.FormatException::class.java) { RideParser.parse(out.toByteArray()) }
    }

    @Test fun gaps_and_another_number() {
        val n = 100
        val samples = Array(n) { Msg().v(72, 1_700_000_000L + it).bytes() }
        fun whole(end: Long) = samples.fold(header(end = 1_700_000_000 + end)) { acc, f -> acc + frame(f) }
        assertEquals(false, RideParser.hasGaps(whole(100)))
        assertEquals(false, RideParser.hasGaps(whole(109)))
        assertEquals(true, RideParser.hasGaps(whole(110)))
        assertThrows(RideParser.FormatException::class.java) { RideParser.hasGaps(ByteArray(300)) }

        val other = RideParser.withRideId(whole(100), 0xFEDC_BA98L)
        assertEquals(RideParser.Header(0xFEDC_BA98L, 1_700_000_000, 1_700_000_100, "TESTSERIAL01"), RideParser.header(other))
        assertEquals(RideParser.parse(whole(100)).samples, RideParser.parse(other).samples)
    }
}

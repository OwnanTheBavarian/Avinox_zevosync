package io.github.pr0zak.avinoxsync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UnknownsTest {
    private fun b(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val status = ByteArray(66).also {
        it[25] = 0x32; it[27] = 0x02
        it[31] = 100; it[33] = 60; it[43] = 90; it[45] = 54
        it[55] = 97; it[56] = 40; it[64] = 12
    }

    private fun value(l: List<Unknowns.Field>, name: String) = l.single { it.name == name }.value

    @Test fun statusMessage() {
        val f = Unknowns.fields(0x57, 0x09, status)
        assertEquals("on", value(f, "byte 25 bit 4"))
        assertEquals("off", value(f, "byte 25 bit 0"))
        assertEquals("on", value(f, "byte 25 bit 1"))
        assertEquals("5, 17", value(f, "bytes 25–28 other bits on"))
        assertEquals("40", value(f, "byte 56"))
        assertEquals("97", value(f, "byte 55"))
        assertEquals("12", value(f, "bytes 64–65"))
        assertEquals("60 of 100", value(f, "bytes 31–34"))
        assertEquals("54 of 90", value(f, "bytes 43–46"))
    }

    @Test fun keysAreUnique() {
        val all = Unknowns.fields(0x57, 0x09, status) + Unknowns.fields(0x57, 0x84, ByteArray(35)) +
            Unknowns.fields(0x57, 0x03, ByteArray(37)) + Unknowns.fields(0x57, 0x0b, ByteArray(7)) + Unknowns.fields(0x57, 0x23, ByteArray(11))
        assertEquals(all.size, all.map { it.key }.toSet().size)
    }

    @Test fun cyclingMessage() {
        val p = ByteBuffer.allocate(37).order(ByteOrder.LITTLE_ENDIAN).put(2).putFloat(25.5f).putFloat(200f).putFloat(100f).putFloat(80f).putFloat(20f)
            .putInt(60).putInt(1500).putInt(9000).putInt(7).array()
        val f = Unknowns.fields(0x57, 0x03, p)
        assertEquals("25.50", value(f, "57/03 speed"))
        assertEquals("1500", value(f, "57/03 ride distance"))
        assertEquals("7", value(f, "57/03 shift level"))
    }

    @Test fun shortAndUnknownMessagesAreShownRaw() {
        for ((id, size) in listOf(0x09 to 67, 0x84 to 36, 0x03 to 38)) assertEquals(1, Unknowns.fields(0x57, id, ByteArray(size)).size)
        assertEquals("01 02", Unknowns.fields(0x57, 0x09, b("0102")).single().value)
        assertEquals("", Unknowns.fields(0x42, 0x01, ByteArray(0)).single().value)
    }
}

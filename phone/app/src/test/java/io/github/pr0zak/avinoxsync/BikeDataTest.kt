package io.github.pr0zak.avinoxsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BikeDataTest {
    private fun rows(set: Int, id: Int, p: ByteArray) = Unknowns.fields(set, id, p).map { Unknowns.Row(it, 2) }
    private fun report(rows: List<Unknowns.Row>) = BikeData.report(BikeData.items(rows), 5, "", "1", "17")

    /** Every byte is 0xAB: if a raw byte got through, "ab ab" would be in the text. */
    @Test fun noRawBytesFromAnyMessage() {
        val all = listOf(rows(0x57, 0x09, ByteArray(80) { 0xAB.toByte() }), rows(0x57, 0x09, ByteArray(40) { 0xAB.toByte() }),
            rows(0x57, 0x84, ByteArray(50) { 0xAB.toByte() }), rows(0x57, 0x0b, ByteArray(9) { 0xAB.toByte() }), rows(0x31, 0x07, ByteArray(9) { 0xAB.toByte() })).flatten()
        assertFalse(report(all).contains("ab ab"))
    }

    /** Another layout of the same length: a serial number or a position in place of the values. */
    @Test fun aMessageOfTheSameLengthWithOtherContentIsListedByLengthOnly() {
        val pos = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putDouble(-12.345678).array()
        for ((id, size) in listOf(0x09 to 66, 0x84 to 35, 0x03 to 37)) {
            for (at in listOf(ByteArray(size) { 'A'.code.toByte() }, ByteArray(size) { pos[it % 8] })) {
                val items = BikeData.items(rows(0x57, id, at))
                assertEquals(listOf(BikeData.Item(BikeData.OTHER, "57/%02x, %d bytes".format(id, size), "2 changes")), items)
            }
        }
    }

    @Test fun aStatusMessageOfAnotherLengthIsListedByLengthOnly() {
        val items = BikeData.items(rows(0x57, 0x09, ByteArray(40)))
        assertEquals(listOf(BikeData.Item(BikeData.OTHER, "57/09, 40 bytes", "2 changes")), items)
    }

    @Test fun onlyUncheckedValuesAreMarkedUnconfirmed() {
        val p = ByteArray(66).also { it[55] = 98; it[60] = 1 }
        val items = BikeData.items(rows(0x57, 0x09, p))
        assertTrue(BikeData.Item(BikeData.STATUS, "Battery health", "98%", "byte 55") in items)
        assertTrue(BikeData.Item(BikeData.STATUS, "Lock state", "1", "byte 60, unconfirmed") in items)
    }
}

package io.github.pr0zak.avinoxsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AckPacerTest {
    @Test fun confirms_the_first_block_at_once_then_paces() {
        val a = AckPacer(30)
        assertNull(a.waitMs(0, -1)) // nothing yet
        a.onBlock()
        assertTrue(a.due(1_000, 0)); a.sent(1_000, 0)
        a.onBlock()
        assertFalse(a.due(1_010, 1))
        assertEquals(20L, a.waitMs(1_010, 1))
        assertTrue(a.due(1_030, 1))
    }

    @Test fun nothing_to_wait_for_once_confirmed() {
        val a = AckPacer(30)
        a.onBlock(); a.sent(0, 4)
        assertNull(a.waitMs(500, 4))
        assertFalse(a.due(500, 4))
    }

    @Test fun a_repeated_block_is_confirmed_again() {
        val a = AckPacer(30)
        a.onBlock(); a.sent(0, 4)
        a.onBlock() // the bike sent block 4 again: it missed the confirmation
        assertTrue(a.due(40, 4))
    }

    @Test fun a_failed_write_is_tried_again() {
        val a = AckPacer(30)
        a.onBlock(); a.notSent(100)
        assertFalse(a.due(110, 2))
        assertTrue(a.due(130, 2))
    }

    @Test fun a_block_out_of_order_waits_for_the_first_one() {
        val a = AckPacer(30)
        a.onBlock() // block 1 before block 0
        assertFalse(a.due(0, -1))
        a.onBlock()
        assertTrue(a.due(5, 1))
    }
}

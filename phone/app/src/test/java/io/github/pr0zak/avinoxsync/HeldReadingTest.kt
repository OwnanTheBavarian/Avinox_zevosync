package io.github.pr0zak.avinoxsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeldReadingTest {
    private val now = 1_000_000_000L
    private fun live(at: Long) = BikeBle.Live(80, false, "Trail", 31f, 38f, null, null, at = at)
    private val recent = live(now - 60_000)

    @Test fun shownWhileCheckingAndUntilTheFirstReading() {
        assertEquals(recent, heldReading(recent, null, now))
        assertEquals(recent, heldReading(recent, BikeBle.State(BikeBle.Reach.ON, null), now))
    }

    @Test fun droppedWhenTheBikeIsOffAwayOrLiveAgain() {
        assertNull(heldReading(recent, BikeBle.State(BikeBle.Reach.OFF, null), now))
        assertNull(heldReading(recent, BikeBle.State(BikeBle.Reach.AWAY, null), now))
        assertNull(heldReading(recent, BikeBle.State(BikeBle.Reach.ON, live(now)), now))
    }

    @Test fun droppedWhenOldOrFromTheFuture() {
        assertNull(heldReading(live(now - 10 * 60_000 - 1), null, now))
        assertNull(heldReading(live(now + 1), null, now))
        assertNull(heldReading(null, null, now))
    }
}

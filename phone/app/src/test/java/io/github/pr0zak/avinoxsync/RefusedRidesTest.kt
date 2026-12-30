package io.github.pr0zak.avinoxsync

import org.junit.Assert.assertEquals
import org.junit.Test

class RefusedRidesTest {
    @Test fun only_rides_that_failed_often_enough_are_tried_again() {
        val stored = mapOf("bike_fail_7" to 3, "bike_fail_8" to 2, "bike_fail_9" to 5, "bike_fail_x" to 4, "bike_gave_up" to setOf("7", "9", "11"))
        assertEquals(setOf(7L, 9L), Prefs.refusedRides(stored, 3))
        assertEquals(emptySet<Long>(), Prefs.refusedRides(emptyMap<String, Any>(), 3))
    }
}

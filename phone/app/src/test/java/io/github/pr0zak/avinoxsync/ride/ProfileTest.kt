package io.github.pr0zak.avinoxsync.ride

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileTest {
    @Test fun steps_are_equal_in_distance_not_time() {
        // Half of the samples are a stop at the start; the climb is over the distance.
        val p = Profile(alt = listOf(100f, 100f, 100f, 100f, 200f, 300f), assist = listOf(1, 1, 1, 1, 2, 3),
            dist = listOf(0f, 0f, 0f, 0f, 1f, 2f), bins = 2)
        assertEquals(listOf(100f, 250f), p.alt)
        assertEquals(1, p.assist[0])
        assertEquals(0f, p.at(3)); assertEquals(0.5f, p.at(4)); assertEquals(1f, p.at(5))
    }

    @Test fun a_position_gives_the_nearest_sample() {
        val p = Profile(List(5) { 1f }, List(5) { 1 }, listOf(0f, 1f, 1f, 1f, 4f))
        assertEquals(0, p.sampleAt(0f)); assertEquals(1, p.sampleAt(0.3f)); assertEquals(4, p.sampleAt(0.9f)); assertEquals(4, p.sampleAt(1f))
    }

    @Test fun steps_without_samples_are_filled_but_missing_elevation_is_not() {
        assertEquals(listOf(0f, 10f, 20f, 30f), Profile(listOf(0f, 30f), listOf(1, 1), listOf(0f, 3f), 4).alt)
        assertEquals(listOf(5f, null, 7f), Profile(listOf(5f, null, 7f), listOf(1, 1, 1), listOf(0f, 1.5f, 3f), 3).alt)
    }

    @Test fun without_distance_samples_are_spread_evenly() {
        val p = Profile(listOf(1f, 2f, 3f), emptyList(), emptyList(), 3)
        assertEquals(0.5f, p.at(1)); assertEquals(listOf(1f, 2f, 3f), p.alt)
    }
}

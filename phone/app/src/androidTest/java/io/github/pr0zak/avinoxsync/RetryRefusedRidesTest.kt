package io.github.pr0zak.avinoxsync

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Rides given up on are tried again once after an update. Uses its own settings file, not the app's. */
@RunWith(AndroidJUnit4::class)
class RetryRefusedRidesTest {
    private val file = "retry_refused_rides_test"
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val context = object : ContextWrapper(app) {
        override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(file, mode)
    }

    @Before fun empty() { app.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear().commit() }

    @After fun delete() { app.deleteSharedPreferences(file) }

    @Test fun refused_rides_come_back_once_and_absent_ones_stay_skipped() {
        val p = Prefs(context)
        repeat(3) { p.bumpBikeFailure(7) }
        p.bumpBikeFailure(8)
        p.bikeGaveUp = setOf(7, 8, 9) // 8 failed once, then the bike no longer stored it; 9 was never stored
        p.retryRefusedRides(2)
        assertEquals(setOf(8L, 9L), Prefs(context).bikeGaveUp)
        assertEquals("the count starts again", 1, p.bumpBikeFailure(7))

        // Given up on again: the same version does not bring it back.
        repeat(2) { p.bumpBikeFailure(7) }
        p.bikeGaveUp = p.bikeGaveUp + 7
        p.retryRefusedRides(2)
        assertEquals(setOf(7L, 8L, 9L), p.bikeGaveUp)
    }

    @Test fun an_absent_ride_is_not_counted_as_failed() {
        val p = Prefs(context)
        repeat(3) { p.bumpBikeFailure(7) }
        p.bikeGaveUp = setOf(7)
        p.clearBikeFailures(listOf(7))
        p.retryRefusedRides(2)
        assertEquals(setOf(7L), p.bikeGaveUp)
    }
}

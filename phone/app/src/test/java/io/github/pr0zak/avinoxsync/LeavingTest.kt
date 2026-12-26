package io.github.pr0zak.avinoxsync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LeavingTest {
    private var now = 5_000L

    private fun leave(limit: Long, sleptFor: (Long) -> Long = { it }, wanted: () -> Boolean = { false }): Long = runBlocking {
        val start = now
        awaitLeave(limit, clock = { now }, sleep = { now += sleptFor(it) }) { wanted() }
        now - start
    }

    @Test fun endsAtTheLimit() = assertEquals(60_000L, leave(LEAVE_MS))

    @Test fun endsAsSoonAsTheBikeIsWantedElsewhere() = assertEquals(3_000L, leave(LEAVE_MS) { now >= 8_000L })

    @Test fun countsTheTimeThePhoneSlept() = assertEquals(70_000L, leave(LEAVE_MS, sleptFor = { 70_000L }))
}

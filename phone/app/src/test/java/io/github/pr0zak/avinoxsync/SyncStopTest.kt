package io.github.pr0zak.avinoxsync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncStopTest {
    @Test fun a_step_that_is_not_cancelled_returns_its_result() = runBlocking {
        assertEquals("ok", SyncStop().run { "ok" })
    }

    @Test fun cancelling_ends_the_step_and_not_the_caller() = runBlocking {
        val stop = SyncStop()
        val started = CompletableDeferred<Unit>()
        var cleaned = false
        launch { started.await(); stop.request() }
        assertNull(stop.run<String> { try { started.complete(Unit); awaitCancellation() } finally { cleaned = true } })
        assertTrue(cleaned)
        var ran = false
        assertNull(stop.run { ran = true; "later step" }) // the rest of this sync is skipped
        assertFalse(ran)
        stop.reset()
        assertEquals("next sync", stop.run { "next sync" })
    }

    @Test fun an_error_of_the_step_is_thrown() = runBlocking {
        val e = runCatching { SyncStop().run<String> { throw IllegalStateException("x") } }.exceptionOrNull()
        assertTrue(e is IllegalStateException)
    }

    @Test fun a_cancelled_caller_stays_cancelled() = runBlocking {
        val stop = SyncStop()
        val started = CompletableDeferred<Unit>()
        var after = false
        val job = launch { stop.run<String> { started.complete(Unit); awaitCancellation() }; after = true }
        started.await(); job.cancel(); job.join()
        assertTrue(job.isCancelled)
        assertFalse(after)
    }

    @Test fun a_cancelled_sync_does_not_cancel_the_next_one() = runBlocking {
        SyncState.enqueue(); SyncState.cancel()
        SyncState.start(fromEnqueue = true)
        assertNull(SyncState.stop.run { "download" })
        SyncState.finish("bike: canceled")
        SyncState.cancel() // too late: nothing runs
        SyncState.enqueue(); SyncState.start(fromEnqueue = true)
        assertEquals("download", SyncState.stop.run { "download" })
        SyncState.finish()
        // Cancelled, then the background job could not be started at all.
        SyncState.enqueue(); SyncState.cancel(); SyncState.cancelEnqueue()
        assertFalse(SyncState.stop.requested)
    }

    @Test fun a_step_that_times_out_is_not_a_user_cancel() = runBlocking {
        val e = runCatching { SyncStop().run<String> { kotlinx.coroutines.withTimeout(5) { awaitCancellation() } } }.exceptionOrNull()
        assertTrue(e is kotlinx.coroutines.TimeoutCancellationException)
    }
}

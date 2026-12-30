package io.github.pr0zak.avinoxsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Cancels the steps of a running sync on the user's request. Only the step is cancelled, not the
 * background job around it: the job still saves the result, and the 15-minute schedule stays.
 */
class SyncStop {
    private val lock = Any()
    private var step: Job? = null

    /** True from the user's request until the next [reset]. */
    @Volatile var requested = false
        private set

    fun reset() = synchronized(lock) { requested = false }

    fun request() {
        synchronized(lock) { requested = true; step }?.cancel()
    }

    /** Runs [block]; null when the user cancelled before or during it. Its other errors, and the caller's own cancellation, are thrown. */
    suspend fun <T : Any> run(block: suspend () -> T): T? = coroutineScope {
        val job = async(start = kotlinx.coroutines.CoroutineStart.LAZY) { block() }
        val go = synchronized(lock) { if (requested) false else { step = job; true } }
        try {
            if (!go) { job.cancel(); null } else job.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!requested) throw e
            null
        } finally {
            synchronized(lock) { if (step === job) step = null }
        }
    }
}

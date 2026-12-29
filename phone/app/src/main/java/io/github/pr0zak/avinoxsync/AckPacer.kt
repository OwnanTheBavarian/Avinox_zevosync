package io.github.pr0zak.avinoxsync

/**
 * When to confirm the blocks of a ride download. The bike sends a few blocks and then waits for
 * the phone to confirm them, so a late confirmation is time in which nothing is sent. One is due
 * [everyMs] after the last, also when no further block comes in. Times are in milliseconds.
 */
class AckPacer(private val everyMs: Long) {
    private var lastAt: Long? = null
    private var lastIndex = -1L
    private var heard = false

    /** A block came in (also one the phone already had: the bike may have missed a confirmation). */
    fun onBlock() { heard = true }

    /** True when the blocks up to [index] are to be confirmed now. */
    fun due(now: Long, index: Long): Boolean = pending(index) && waitMs(now) == 0L

    /** How long to wait for the next block before confirming anyway; null when there is nothing to confirm. */
    fun waitMs(now: Long, index: Long): Long? = if (pending(index)) waitMs(now) else null

    fun sent(now: Long, index: Long) { lastAt = now; lastIndex = index; heard = false }

    /** The confirmation could not be written: try again after the usual time. */
    fun notSent(now: Long) { lastAt = now }

    private fun pending(index: Long) = index >= 0 && (heard || index > lastIndex)

    private fun waitMs(now: Long) = lastAt?.let { (everyMs - (now - it)).coerceIn(0, everyMs) } ?: 0L
}

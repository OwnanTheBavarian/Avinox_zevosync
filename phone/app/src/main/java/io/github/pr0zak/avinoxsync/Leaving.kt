package io.github.pr0zak.avinoxsync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long the connection to the bike stays up after the app leaves the screen. */
internal const val LEAVE_MS = 60_000L

/** Waits until [limitMs] have passed or [wanted] says that the bike is needed elsewhere. */
internal suspend fun awaitLeave(
    limitMs: Long,
    clock: () -> Long = { SystemClock.elapsedRealtime() },
    sleep: suspend (Long) -> Unit = { delay(it) },
    wanted: suspend () -> Boolean,
) {
    val end = clock() + limitMs
    // Short steps: a single long delay does not count the time the phone sleeps.
    while (true) {
        val left = end - clock()
        if (left <= 0 || wanted()) return
        sleep(minOf(left, 1_000L))
    }
}

/**
 * Keeps the connection to the bike for a moment after the app has left the screen, because
 * connecting again takes seconds. It ends after [LEAVE_MS], or at once when Avinox Ride is opened
 * (seen only with "Usage access" and while the app is not frozen). Used on the main thread only.
 *
 * Android may freeze the app within seconds of leaving. The connection then stays up but no timer
 * runs, so an alarm wakes the app to let go. The alarm is not exact and can come up to a minute late.
 */
object Leaving {
    private class Pending(val job: Job, val letGo: () -> Unit)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pending = LinkedHashMap<String, Pending>()
    private var app: Context? = null

    /** Runs [letGo] when the time is up; replaces an earlier wait for the same [key]. */
    fun later(context: Context, key: String, letGo: () -> Unit) {
        val ctx = context.applicationContext
        app = ctx
        pending.remove(key)?.job?.cancel()
        ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + LEAVE_MS, alarm(ctx),
        )
        val since = System.currentTimeMillis()
        val job = scope.launch {
            awaitLeave(LEAVE_MS) {
                withContext(Dispatchers.IO) { runCatching { AvinoxActivity.lastSeenAfter(ctx, since) }.getOrNull() != null }
            }
            finish(key)
        }
        pending[key] = Pending(job, letGo)
    }

    /** The app is back, or the connection was let go another way. */
    fun cancel(key: String) {
        pending.remove(key)?.job?.cancel()
        stopIfDone()
    }

    /** The alarm: the time is up. */
    internal fun endAll() = pending.keys.toList().forEach { finish(it) }

    private fun finish(key: String) {
        val p = pending.remove(key) ?: return
        if (BuildConfig.DEBUG) Log.d("AvinoxLeave", "let go: $key")
        p.letGo()
        p.job.cancel()
        stopIfDone()
    }

    private fun stopIfDone() {
        if (pending.isNotEmpty()) return
        app?.let { it.getSystemService(AlarmManager::class.java).cancel(alarm(it)) }
    }

    private fun alarm(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, LeaveReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** Lets go of the bike when the app was frozen before its own timer ran out. See [Leaving]. */
class LeaveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Kept awake until the bike has its own setting back; a receiver has about 10 s.
        val result = goAsync()
        Leaving.endAll()
        CoroutineScope(Dispatchers.Default).launch {
            try { withTimeoutOrNull(9_000) { LiveRide.awaitStopped() } } finally { result.finish() }
        }
    }
}

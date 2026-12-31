package com.ltots.app.recs

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * When Home's rows are looked up again. It takes a few dozen requests, so:
 *  - a page that's only passed through on the way to another asks for nothing: it has to stay for
 *    [settleMs] first;
 *  - once it has begun it's finished and saved even if the page goes, rather than thrown away half-way
 *    and begun again at the next visit; there's only ever one at a time;
 *  - after one that brought nothing (offline, usually) the next is [backoffMs] later. Asked for by
 *    hand it's done at once, whatever came before.
 */
internal class Refresh(
    name: String,
    private val settleMs: Long = SETTLE_MS,
    private val backoffMs: Long = BACKOFF_MS,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ltots.app.CrashReport.guard(name)),
) {
    private var running: Job? = null
    private var failedAt: Long? = null

    private val backingOff: Boolean get() = synchronized(this) { failedAt?.let { clock() - it < backoffMs } == true }

    /**
     * Runs [work] unless it's too early to ([force]: never), and waits for it. Cancelled while waiting for
     * the page to settle, nothing happens; later on, only the waiting ends. [work] answers whether it
     * brought anything. False if one that had begun before was waited for instead.
     */
    suspend fun run(force: Boolean, work: suspend () -> Boolean): Boolean {
        if (!force) {
            if (backingOff) return true
            if (synchronized(this) { running?.isActive != true }) delay(settleMs)
        }
        var mine = false
        val job = synchronized(this) {
            running?.takeIf { it.isActive } ?: run {
                if (!force && failedAt?.let { clock() - it < backoffMs } == true) return true
                mine = true
                scope.launch {
                    val ok = work()
                    synchronized(this@Refresh) { failedAt = if (ok) null else clock() }
                }.also { running = it }
            }
        }
        job.join()
        return mine
    }

    /** Things changed (another account, another country): what went wrong before says nothing any more. */
    fun forgetFailure() = synchronized(this) { failedAt = null }

    companion object {
        const val SETTLE_MS = 2_500L
        const val BACKOFF_MS = 3600_000L
    }
}

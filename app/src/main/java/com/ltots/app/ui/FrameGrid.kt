package com.ltots.app.ui

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.ContinuationInterceptor

/**
 * One clock for everything that moves by itself: the visualizer, the drifting background, the seek
 * bar. Each has a rate of its own, and with a timer of its own each would have the screen drawn at
 * moments of its own: three things at 30, 30 and 5 times a second are up to 65 pictures a second on
 * a 120 Hz screen, every one of them with all the glass on the page. Here they all wait for the same
 * moments, so what's due together is drawn together: 30 pictures.
 */
internal object FrameGrid {
    private const val SECOND = 1_000_000_000L

    /**
     * The next moment (System.nanoTime) after [nowNs] for something that runs [fps] times a second.
     * Moments are counted from zero, not from when it began: 15 and 30 share every one of the 15's,
     * 30 and 60 every one of the 30's.
     */
    fun next(nowNs: Long, fps: Int): Long {
        val f = fps.coerceIn(1, 240).toLong()
        return (Math.floorMod(nowNs, SECOND) * f / SECOND + 1).let { k -> Math.floorDiv(nowNs, SECOND) * SECOND + ceilDiv(k * SECOND, f) }
    }

    /** As [next], for something slower that moves every [stepMs]: on every so many-th moment of the 30 a second. */
    fun nextStep(nowNs: Long, stepMs: Long): Long {
        val every = (stepMs * BASE_FPS / 1000).coerceIn(1L, BASE_FPS.toLong())
        // (Only steps that fit a whole second, so that each second begins alike.)
        val fitting = (every downTo 1L).first { BASE_FPS % it == 0L }
        val due = next(nowNs, (BASE_FPS / fitting).toInt())
        // (The first time it may be there already: never two steps right after each other.)
        val whole = fitting * SECOND / BASE_FPS
        return if (due - nowNs < whole / 2) next(due, (BASE_FPS / fitting).toInt()) else due
    }

    private const val BASE_FPS = 30

    private fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b

    /** Waits until [dueNs]. Main thread. */
    suspend fun await(dueNs: Long) {
        val left = dueNs - System.nanoTime()
        if (left > 0) pause((left + 999_999L) / 1_000_000L)
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * delay(), without a second thread. Compose's own dispatcher has no timer, so there delay() is
     * kept by a thread of its own (kotlinx's DefaultExecutor), which wakes up for each one only to
     * wake the main thread: for a visualizer that's twice the wake-ups, all the time. The main
     * thread's own queue can wait just as well. (Where the dispatcher does keep time, as in tests,
     * it's left to it.)
     */
    @OptIn(InternalCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    suspend fun pause(ms: Long) {
        val on = currentCoroutineContext()[ContinuationInterceptor]
        if (ms <= 0 || on !is CoroutineDispatcher || on is Delay || Looper.myLooper() != Looper.getMainLooper()) { delay(ms); return }
        suspendCancellableCoroutine { c ->
            val wake = Runnable { with(c) { on.resumeUndispatched(Unit) } }
            main.postDelayed(wake, ms)
            c.invokeOnCancellation { main.removeCallbacks(wake) }
        }
    }
}

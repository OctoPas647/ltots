package com.ltots.app.crash

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * Watches the main thread (the one that draws the screen and runs the player). When it stops
 * answering for [FREEZE_MS], it writes down exactly where it is stuck — before Android decides
 * the app "isn't responding" and closes it. If it comes back, the report says for how long it
 * froze; if Android closes it instead, the next start finds Android's own record too.
 *
 * It only watches while someone could notice a freeze: LToTS in front with the screen on. Out of
 * sight Android may suspend the whole process (the cgroup freezer, on HyperOS within seconds), and a
 * suspended main thread is no freeze. Then it waits, with no time limit, for [onActivityChanged]:
 * asking every second would wake the processor all through the night's listening.
 *
 * Uses uptime, which stops while the phone sleeps, so deep sleep never counts as a freeze. It does
 * not stop while only this process is suspended: a second's sleep that took far longer gives that
 * away ([FreezeClock.Verdict.SUSPENDED]).
 */
object Watchdog {
    const val FREEZE_MS = 4_000L
    internal const val TICK_MS = 1_000L

    /**
     * Whether the main thread owes an answer, and since when. Asked by the watchdog's thread,
     * answered by the main one. (No Android in it: tests drive it with made-up times.)
     */
    internal class FreezeClock(now: Long) {
        enum class Verdict {
            /** Nothing is owed: the main thread runs. */
            ANSWERED,
            /** Asked, not answered yet, not long enough to be a freeze. */
            WAITING,
            FROZEN,
            /** This whole process stood still meanwhile, so the silence says nothing. */
            SUSPENDED,
        }

        @Volatile var lastAnswer = now
            private set
        /** A question is on its way to the main thread. Without one, silence means nothing. */
        @Volatile var pingPending = false
            private set
        /** When the oldest unanswered question was sent. */
        @Volatile var pingSentAt = now
            private set

        /** Asks (again): the time that counts is that of the first question not answered. */
        fun asking(now: Long) {
            if (pingPending) return
            pingSentAt = now
            pingPending = true
        }

        /** On the main thread. */
        fun answered(now: Long) {
            lastAnswer = now
            pingPending = false
        }

        /** Whatever was asked before doesn't count any more. */
        fun startAfresh(now: Long) = answered(now)

        fun silentFor(now: Long): Long = if (pingPending) now - pingSentAt else 0L

        /** After a sleep of [TICK_MS] that began at [sleptFrom] and ended at [now]. */
        fun check(sleptFrom: Long, now: Long): Verdict = when {
            now - sleptFrom > TICK_MS * 2L -> Verdict.SUSPENDED
            !pingPending -> Verdict.ANSWERED
            silentFor(now) >= FREEZE_MS -> Verdict.FROZEN
            else -> Verdict.WAITING
        }
    }

    @Volatile private var started = false

    private val gate = Object()
    /** How many times it has looked at the main thread (tests). */
    @Volatile internal var asked = 0
        private set
    internal const val THREAD = "LToTS-watchdog"

    /** In front with the screen on: never while Android may suspend this process. */
    internal fun watching() = com.ltots.app.CrashReport.inFront && com.ltots.app.playback.ScreenState.screenOn.value

    /** LToTS came to the front or the screen turned on: watch again (if it was waiting). */
    fun onActivityChanged() = synchronized(gate) { gate.notifyAll() }

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        val clock = FreezeClock(SystemClock.uptimeMillis())
        val answer = Runnable { clock.answered(SystemClock.uptimeMillis()) }
        fun ask() {
            clock.asking(SystemClock.uptimeMillis())
            main.post(answer)
        }
        Thread({
            var reported: File? = null
            var stuckSince = 0L
            // Time this process stood still during a reported freeze: not the freeze's.
            var suspended = 0L
            while (true) {
                var sleptFrom = SystemClock.uptimeMillis()
                try {
                    // A freeze already written down is followed to its end first.
                    if (reported == null && !watching()) {
                        synchronized(gate) { while (!watching()) gate.wait() }
                        // Not asked meanwhile, so no answer is no sign of a freeze: start afresh.
                        clock.startAfresh(SystemClock.uptimeMillis())
                        ask()
                    }
                    sleptFrom = SystemClock.uptimeMillis()
                    Thread.sleep(TICK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                asked++
                val now = SystemClock.uptimeMillis()
                val verdict = clock.check(sleptFrom, now)
                if (verdict == FreezeClock.Verdict.SUSPENDED) {
                    suspended += now - sleptFrom - TICK_MS
                    clock.startAfresh(now)
                    ask()
                    continue
                }
                // LToTS left the screen during that second: its silence may be Android's doing.
                if (reported == null && !watching()) continue
                when (verdict) {
                    FreezeClock.Verdict.ANSWERED -> {
                        // If it had frozen, finish that report with how long it lasted.
                        reported?.let { recovered(it, (clock.lastAnswer - stuckSince - suspended).coerceAtLeast(FREEZE_MS)) }
                        reported = null
                    }
                    FreezeClock.Verdict.FROZEN -> if (reported == null) {
                        stuckSince = clock.pingSentAt
                        suspended = 0L
                        val silent = clock.silentFor(now)
                        val stack = Looper.getMainLooper().thread.stackTrace
                        // It answered while its stack was read: that shows where it is now, not where it was stuck.
                        if (clock.pingPending) reported = runCatching { CrashLog.save(app, CrashLog.Kind.FREEZE_RECOVERED, freezeReport(app, stack, silent)) }.getOrNull()
                    }
                    else -> {}
                }
                // Every tick, frozen or not, so that coming back is noticed on the next one.
                ask()
            }
        }, THREAD).apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
    }

    private fun recovered(report: File, froze: Long) {
        val seconds = "%.1f".format(java.util.Locale.ROOT, froze / 1000.0)
        runCatching {
            report.writeText(
                report.readText().replaceFirst("What: Froze", "What: Froze for $seconds s")
                    .replaceFirst("Still frozen when written.", "It recovered after $seconds s."),
            )
        }
        com.ltots.app.CrashReport.step("froze $froze ms (report saved)")
    }

    internal fun freezeReport(context: Context, stack: Array<StackTraceElement>, silentMs: Long): String {
        val top = stack.firstOrNull { it.className.startsWith("com.ltots") } ?: stack.firstOrNull()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
        return buildString {
            appendLine("LToTS $version — the screen froze")
            appendLine("What: Froze at ${top ?: "?"}")
            appendLine("When: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())}")
            appendLine("Phone: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            appendLine("Main thread not answering for ${silentMs} ms. Still frozen when written.")
            appendLine("Found by: LToTS's own freeze watch")
            appendLine()
            appendLine("Main thread:")
            stack.forEach { appendLine("    at $it") }
            appendLine()
            // Who holds what the main thread waits for: every LToTS thread that's busy or blocked
            // (but this one, which is only writing the report).
            val others = runCatching { Thread.getAllStackTraces() }.getOrNull().orEmpty()
                .filter { (t, s) -> t !== Looper.getMainLooper().thread && t !== Thread.currentThread() && s.any { it.className.startsWith("com.ltots") } }
                .entries.sortedBy { it.key.name }
            for ((t, s) in others.take(25)) {
                appendLine("\"${t.name}\" ${t.state}")
                s.take(25).forEach { appendLine("    at $it") }
                appendLine()
            }
            append(runCatching { com.ltots.app.CrashReport.uiSection() }.getOrDefault(""))
        }
    }
}

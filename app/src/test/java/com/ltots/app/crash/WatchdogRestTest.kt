package com.ltots.app.crash

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.CrashReport
import com.ltots.app.playback.ScreenState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The freeze watch only watches LToTS in front with the screen on; else it asks nothing at all. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class WatchdogRestTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()

    @After fun tearDown() {
        CrashReport.inFront = false
        ScreenState.setScreenOnForTest(true)
    }

    private fun resting(name: String) = Thread.getAllStackTraces().keys.first { it.name == name }.state == Thread.State.WAITING

    private fun waitFor(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            assertTrue("timed out: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    /** Waiting with no time limit: WAITING, where a sleep or a timed wait would be TIMED_WAITING. */
    private fun waitUntilResting(name: String) = waitFor("$name rests") { resting(name) }

    @Test fun theFreezeWatchRestsWithTheScreenOff() {
        CrashReport.inFront = false
        ScreenState.setScreenOnForTest(false)
        Watchdog.start(ctx)
        waitUntilResting(Watchdog.THREAD)
        val before = Watchdog.asked
        Thread.sleep(1_500)
        assertEquals("doesn't ask every second", before, Watchdog.asked)

        // The screen lights up on another app: Android may suspend LToTS, so still nothing.
        ScreenState.setScreenOnForTest(true)
        Thread.sleep(1_500)
        assertEquals("not in the background", before, Watchdog.asked)
        waitUntilResting(Watchdog.THREAD)

        // LToTS comes to the front.
        CrashReport.inFront = true
        Watchdog.onActivityChanged()
        waitFor("watching with LToTS in front") { Watchdog.asked > before }

        // In front, but the screen goes dark.
        ScreenState.setScreenOnForTest(false)
        waitUntilResting(Watchdog.THREAD)
        val again = Watchdog.asked
        ScreenState.setScreenOnForTest(true)
        waitFor("watching with the screen back on") { Watchdog.asked > again }
        assertTrue("resting was never taken for a freeze", CrashLog.list(ctx).none { it.kind == CrashLog.Kind.FREEZE_RECOVERED })
    }

    /** The report says who else was busy, not that the watchdog was writing it. */
    @Test fun theReportLeavesOutTheWatchdogItself() {
        var report = ""
        Thread({ report = Watchdog.freezeReport(ctx, emptyArray(), 4_200) }, Watchdog.THREAD).apply { start(); join() }
        assertTrue(report, "Main thread not answering for 4200 ms" in report)
        assertTrue(report, "\"${Watchdog.THREAD}\" RUNNABLE" !in report)
    }
}

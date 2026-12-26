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

/** The freeze watch rests while the phone lies in a pocket: it asks nothing with the screen off. */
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

        // The screen lights up: it watches again.
        ScreenState.setScreenOnForTest(true)
        waitFor("watching with the screen on") { Watchdog.asked > before }
        ScreenState.setScreenOnForTest(false)
        waitUntilResting(Watchdog.THREAD)

        // LToTS comes to the front.
        val again = Watchdog.asked
        CrashReport.inFront = true
        Watchdog.onActivityChanged()
        waitFor("watching with LToTS in front") { Watchdog.asked > again }
        assertTrue("resting was never taken for a freeze", CrashLog.list(ctx).none { it.kind == CrashLog.Kind.FREEZE_RECOVERED })
    }
}

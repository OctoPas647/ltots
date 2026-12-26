package com.ltots.app.crash

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.CrashReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The crash trail is saved when it changes and never "just in case". (The only test of its class:
 * every test starts the simulated app anew, and an earlier one's saver would answer too.)
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CrashTrailTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()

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

    @Test fun theTrailIsSavedOnlyWhenItChanges() {
        waitUntilResting(CrashReport.SAVER_THREAD)
        val before = CrashReport.saves
        Thread.sleep(2_500) // the old one woke every 2 s
        assertEquals("no wake-ups while nothing changes", before, CrashReport.saves)
        assertTrue(resting(CrashReport.SAVER_THREAD))

        repeat(20) { CrashReport.step("quick step $it") }
        CrashReport.note("tab", "LIBRARY")
        waitFor("the change is saved") { CrashReport.saves > before }
        val trail = File(CrashLog.dir(ctx), "trail.log").readText()
        assertTrue(trail, "quick step 19" in trail && "tab: LIBRARY" in trail)
        waitUntilResting(CrashReport.SAVER_THREAD)
        assertEquals("a burst is one save", before + 1, CrashReport.saves)
        // The same value again is no change.
        CrashReport.note("tab", "LIBRARY")
        Thread.sleep(200)
        assertTrue(resting(CrashReport.SAVER_THREAD))
    }
}

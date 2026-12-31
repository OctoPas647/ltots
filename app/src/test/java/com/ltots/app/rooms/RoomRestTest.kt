package com.ltots.app.rooms

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A phone that only waits for a room, or for its music to go on, lets the processor rest. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class RoomRestTest {
    @Test fun lookingForARoomSlowsDownWhenNobodyIsAbout() {
        assertEquals("the screen is on", 1_000, Rooms.waitMs(3_600_000, screenOn = true))
        assertEquals("the room was only just lost", 1_000, Rooms.waitMs(30_000, screenOn = false))
        assertEquals("in a pocket for an hour", 5_000, Rooms.waitMs(3_600_000, screenOn = false))
    }

    /** Counts how often an output's thread looks round (it asks what's queued each time). */
    @Test fun anOutputWithNothingToPlaySleepsUntilThereIs() {
        val r = RoomRenderer("test")
        r.start()
        r.setTargets(listOf(RoomRenderer.Target("a", "speaker", null, 0L)))
        try {
            val t = Thread.getAllStackTraces().keys.first { it.name == "LToTS-test-speaker" }
            val until = System.nanoTime() + 3_000_000_000L
            while (t.state != Thread.State.TIMED_WAITING && System.nanoTime() < until) Thread.sleep(2)
            // It waits where news reaches it, not in a plain sleep.
            assertTrue(t.stackTrace.joinToString("\n"), t.stackTrace.any { it.methodName == "rest" })
            // News: it's up at once, looks, and rests again.
            val lock = RoomRenderer::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(r)
            val before = synchronized(lock) { count(r) }
            r.wantPlay = true
            assertEquals(before + 1, synchronized(lock) { count(r) })
            r.wantPlay = true
            assertEquals("the same again is no news", before + 1, synchronized(lock) { count(r) })
            r.chirpAt(SystemClock.elapsedRealtimeNanos())
            assertEquals(before + 2, synchronized(lock) { count(r) })
        } finally {
            r.stop()
        }
        val until = System.nanoTime() + 3_000_000_000L
        while (Thread.getAllStackTraces().keys.any { it.name == "LToTS-test-speaker" } && System.nanoTime() < until) Thread.sleep(5)
        assertTrue("gone when stopped", Thread.getAllStackTraces().keys.none { it.name == "LToTS-test-speaker" })
    }

    private fun count(r: RoomRenderer) = RoomRenderer::class.java.getDeclaredField("newsCount").apply { isAccessible = true }.getInt(r)
}

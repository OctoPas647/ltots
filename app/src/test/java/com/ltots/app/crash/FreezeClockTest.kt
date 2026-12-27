package com.ltots.app.crash

import com.ltots.app.crash.Watchdog.FreezeClock
import com.ltots.app.crash.Watchdog.FreezeClock.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as a freeze, in made-up milliseconds. */
class FreezeClockTest {
    private val tick = Watchdog.TICK_MS

    @Test fun silenceWithoutAQuestionIsNoFreeze() {
        val c = FreezeClock(0)
        assertFalse(c.pingPending)
        assertEquals(Verdict.ANSWERED, c.check(99_000, 100_000))
        assertEquals(0L, c.silentFor(100_000))
    }

    @Test fun anUnansweredQuestionBecomesAFreeze() {
        val c = FreezeClock(0)
        c.asking(1_000)
        var now = 1_000L
        repeat(3) {
            assertEquals(Verdict.WAITING, c.check(now, now + tick))
            now += tick
            c.asking(now) // asked again every tick: still the first question's age that counts
        }
        assertEquals(Verdict.FROZEN, c.check(now, now + tick))
        assertEquals(1_000L, c.pingSentAt)
        // It's back: known on the very next tick.
        c.answered(now + tick + 10)
        assertEquals(Verdict.ANSWERED, c.check(now + tick, now + 2 * tick))
        assertEquals(now + tick + 10, c.lastAnswer)
    }

    /** Android's freezer stops every thread of a process while the clock runs on. */
    @Test fun aSuspendedProcessIsNoFreeze() {
        val c = FreezeClock(0)
        c.asking(1_000)
        assertEquals(Verdict.SUSPENDED, c.check(1_000, 61_000))
        c.startAfresh(61_000)
        assertFalse(c.pingPending)
        c.asking(61_000)
        assertEquals("the minute away doesn't count", Verdict.WAITING, c.check(61_000, 62_000))
        assertEquals(1_000L, c.silentFor(62_000))
        // A sleep that's merely late still counts.
        assertEquals(Verdict.WAITING, c.check(62_000, 62_000 + 2 * tick))
        assertTrue(c.pingPending)
    }
}

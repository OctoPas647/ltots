package com.ltots.app.rooms

import com.ltots.app.platform.monotonicNanos
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** This phone's view of the room's time, leading and following. */
class GroupClockTest {
    @AfterTest fun leadAgain() = GroupClock.lead()

    @Test fun theMainIsItsOwnClock() {
        GroupClock.lead()
        assertTrue(GroupClock.ready)
        val before = monotonicNanos()
        val now = GroupClock.now()
        assertTrue(now in before..monotonicNanos())
        assertEquals(5L, GroupClock.toGroup(5L))
    }

    @Test fun aFollowerGoesByItsPings() {
        val e = ClockEstimator()
        GroupClock.follow(e)
        assertFalse(GroupClock.ready)
        for (i in 0 until 10) { val t = i * 100_000_000L; e.add(ClockSample(t, t + 7_000_000L, t + 7_000_000L, t + 2_000_000L)) }
        assertTrue(GroupClock.ready)
        assertEquals(10, e.count)
        assertEquals(6_000_000L, GroupClock.toGroup(0L))
        assertEquals(0L, GroupClock.toLocal(6_000_000L))
        // Taking over as main keeps the room's time as it was.
        GroupClock.lead(GroupClock.map)
        e.reset()
        assertTrue(GroupClock.ready)
        assertEquals(6_000_000L, GroupClock.toGroup(0L))
    }

    @Test fun impossiblePingsAreIgnored() {
        val e = ClockEstimator()
        e.add(ClockSample(100, 0, 500, 200)) // the main took longer than the whole trip
        e.add(ClockSample(100, 0, 0, 50)) // back before it left
        assertEquals(0, e.count)
        assertFalse(e.ready)
    }

    @Test fun clockRunsForward() {
        var last = monotonicNanos()
        repeat(1000) { val n = monotonicNanos(); assertTrue(n >= last); last = n }
        assertTrue(abs(monotonicNanos() - last) < 5_000_000_000L)
    }
}

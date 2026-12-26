package com.ltots.app.rooms

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which phone has the earbuds: simulated walks round the apartment. */
class HandoffPolicyTest {
    private fun r(id: String, at: Long, connected: Boolean = true, rssi: Int? = null, stall: Double = 0.0) =
        LinkReport(id, connected, rssi, stall, at)

    @Test fun startsOnTheConnectedPhone() {
        val p = HandoffPolicy()
        assertEquals("b", p.decide(0, null, listOf(r("a", 0, connected = false), r("b", 0))))
    }

    @Test fun switchesWhenTheMusicStallsForAMoment_notOnABlip() {
        val p = HandoffPolicy()
        var t = 0L
        var active: String? = p.decide(t, null, listOf(r("a", t, rssi = -60), r("b", t, rssi = -70)))
        assertEquals("a", active)
        t = 20_000
        // A short stall (0.5 s) is ignored.
        for (k in 0..5) { active = p.decide(t, active, listOf(r("a", t, stall = 0.8), r("b", t))); t += 100 }
        active = p.decide(t, active, listOf(r("a", t), r("b", t)))
        assertEquals("a", active)
        // A lasting one switches.
        for (k in 0..20) { active = p.decide(t, active, listOf(r("a", t, stall = 0.8), r("b", t))); t += 100 }
        assertEquals("b", active)
        assertTrue(p.lastReason.contains("stall"))
    }

    @Test fun walkingToTheOtherRoomHandsOverOnce() {
        val p = HandoffPolicy()
        var active: String? = null
        val seen = ArrayList<String>()
        // Walk from A's end to B's end over 20 s: A fades from −50 to −90, B rises from −90 to −50.
        var t = 0L
        while (t <= 40_000) {
            val x = (t / 20_000.0).coerceAtMost(1.0)
            val ra = (-50 - 40 * x).toInt()
            val rb = (-90 + 40 * x).toInt()
            active = p.decide(t, active, listOf(r("a", t, rssi = ra), r("b", t, rssi = rb)))
            if (seen.lastOrNull() != active) seen += active!!
            t += 250
        }
        assertEquals(listOf("a", "b"), seen)
    }

    @Test fun noisySignalAtSimilarDistanceDoesNotPingPong() {
        val p = HandoffPolicy()
        val rnd = Random(7)
        var active: String? = null
        var switches = -1
        var t = 0L
        var at = 0L
        var ra = -70; var rb = -72
        while (t <= 120_000) {
            // A new reading each second, ±6 dB of noise around nearly the same strength.
            if (t - at >= 1_000) { at = t; ra = -70 + rnd.nextInt(13) - 6; rb = -72 + rnd.nextInt(13) - 6 }
            val next = p.decide(t, active, listOf(r("a", at, rssi = ra), r("b", at, rssi = rb)))
            if (next != active) switches++
            active = next
            t += 250
        }
        assertTrue(switches <= 1, "switched $switches times")
    }

    @Test fun lostLinkSwitchesAtOnce() {
        val p = HandoffPolicy()
        var active = p.decide(0, null, listOf(r("a", 0), r("b", 0)))!!
        val other = if (active == "a") "b" else "a"
        active = p.decide(1000, active, listOf(r(active, 1000, connected = false), r(other, 1000)))!!
        assertEquals(other, active)
    }
}

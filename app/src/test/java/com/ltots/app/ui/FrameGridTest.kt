package com.ltots.app.ui

import androidx.compose.ui.unit.IntSize
import com.ltots.app.data.Effects
import com.ltots.app.ui.glass.driftFps
import com.ltots.app.ui.glass.glassPart
import com.ltots.app.ui.glass.nearScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What moves by itself is drawn together, and only as often as there's something to see. */
class FrameGridTest {
    private val start = 987_654_321_012_345L

    /** Every moment within [seconds] that something running at [fps] asks for, late by a little each time. */
    private fun moments(seconds: Int, next: (Long) -> Long): List<Long> {
        val out = ArrayList<Long>()
        var now = start
        while (true) {
            val due = next(now)
            assertTrue("always ahead", due > now)
            if (due >= start + seconds * 1_000_000_000L) return out
            out += due
            now = due + 700_000L
        }
    }

    @Test fun eachKeepsItsRate() {
        for (fps in listOf(10, 15, 30, 45, 60, 120)) assertEquals("$fps", fps * 20, moments(20) { FrameGrid.next(it, fps) }.size)
    }

    @Test fun slowerOnesNeverAskForAPictureOfTheirOwn() {
        val thirty = moments(20) { FrameGrid.next(it, 30) }.toSet()
        for (fps in listOf(10, 15)) assertTrue("$fps", thirty.containsAll(moments(20) { FrameGrid.next(it, fps) }))
        assertTrue(moments(20) { FrameGrid.next(it, 60) }.containsAll(thirty))
        // The seek bar, for a short song, a usual one and a very long one.
        for (step in listOf(83L, 120L, 233L, 250L)) {
            val bar = moments(20) { FrameGrid.nextStep(it, step) }
            assertTrue("every $step ms", thirty.containsAll(bar))
            assertTrue("every $step ms: ${bar.size}", bar.size in 20 * 1000 / 250..20 * 1000 / 66)
        }
    }

    @Test fun theBackgroundMovesNoOftenerThanCanBeSeen() {
        assertEquals("the usual speed", 15, driftFps(30, Effects.BALANCED, 0.5f))
        assertEquals("fast: as chosen", 30, driftFps(30, Effects.FULL, 3f))
        assertEquals(60, driftFps(60, Effects.FULL, 3f))
        assertEquals("a slower choice stays", 10, driftFps(10, Effects.FULL, 0.5f))
        assertEquals("every frame was asked for", 0, driftFps(0, Effects.FULL, 0.5f))
        assertEquals(60, driftFps(0, Effects.BALANCED, 0.5f))
        assertEquals(30, driftFps(0, Effects.LIGHT, 3f))
    }

    @Test fun aLongPanelIsGlassOnlyWhereItCanBeSeen() {
        val screen = 2400
        assertEquals("an ordinary one is whole", null, glassPart(300f, 2900, screen))
        var changes = 0
        var last: IntRange? = null
        for (y in 2300 downTo -8900) {
            val part = glassPart(y.toFloat(), 9000, screen)!!
            // What's on the screen, and a good bit more (or up to the panel's own end).
            assertTrue("$y: $part", part.first <= maxOf(0, -y - 300) && part.last >= minOf(9000, screen - y + 300))
            assertTrue("$y: $part", part.first in 0..part.last && part.last <= 9000 && part.last - part.first <= screen + 4 * 600)
            if (part != last) changes++
            last = part
        }
        assertTrue("$changes changes along the whole page", changes < 45)
    }

    @Test fun glassOutOfSightIsLeftOut() {
        val phone = IntSize(1080, 2400)
        val panel = IntSize(1000, 600)
        assertTrue(nearScreen(40f, 900f, panel, phone))
        assertTrue("ready before it scrolls in", nearScreen(40f, 2650f, panel, phone))
        assertTrue(nearScreen(40f, -800f, panel, phone))
        assertFalse("further down a long page", nearScreen(40f, 3700f, panel, phone))
        assertFalse("scrolled away", nearScreen(40f, -1900f, panel, phone))
        assertFalse("the tab next door", nearScreen(1080f + 136f, 900f, panel, phone))
        assertTrue("a long one that's partly there", nearScreen(40f, -4000f, IntSize(1000, 5000), phone))
        assertFalse(nearScreen(40f, 3000f, panel, phone))
        assertTrue("not known yet", nearScreen(0f, 9000f, panel, IntSize.Zero))
    }
}

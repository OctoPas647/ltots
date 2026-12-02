package com.ltots.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Profile › Performance: how frames are counted and filed. */
class PerfStatsTest {
    private val f = 8_333_333L // 120 Hz
    private val ms = 1_000_000L

    private fun PerfRecorder.feed(day: PerfDay, start: Long, n: Int, total: Long = f / 2, scrolling: Boolean = false): Long {
        var t = start
        repeat(n) { frame(t, total, f, scrolling, 0L, day); t += f }
        return t
    }

    @Test fun smoothFramesAreFullRateWithNoStutters() {
        val r = PerfRow("Library", PerfKind.OTHER, "Full", "1")
        repeat(120) { r.add(f / 2, f) }
        assertEquals(120.0, r.avgFps, 0.5)
        assertEquals(120.0, r.hz, 0.5)
        assertEquals(0L, r.stutters)
        assertEquals(0L, r.dropped)
    }

    @Test fun lateFramesLowerFpsAndBigOnesCountAsStutters() {
        val r = PerfRow("Library", PerfKind.OTHER, "Full", "1")
        repeat(10) { r.add(f / 2, f) }
        r.add(f + 1, f) // one refresh late
        r.add(f * 4, f) // a visible hitch
        assertEquals(2L, r.dropped)
        assertEquals(1L, r.stutters)
        assertTrue(r.avgFps < 120.0)
        assertEquals(33, r.worstMs)
    }

    @Test fun switchFramesAreFiledUnderFromAndTo() {
        val rec = PerfRecorder().apply { smooth = "Full"; version = "0.1.9" }
        val day = PerfDay("2026-12-02")
        var t = rec.feed(day, 0L, 30) // on Home
        rec.enter("Library", t)
        t = rec.feed(day, t, 40) // the slide (≈ 330 ms)
        t = rec.feed(day, t + PerfRecorder.SWITCH_NS, 10) // settled on Library
        val sw = day.rows.values.single { it.kind == PerfKind.SWITCH }
        assertEquals("Home → Library", sw.area)
        assertEquals(40L, sw.frames)
        assertEquals(1L, sw.events)
        assertEquals(30L, day.rows.values.single { it.area == "Home" }.frames)
        assertEquals(10L, day.rows.values.single { it.area == "Library" }.frames)
    }

    @Test fun aSwipeIsOneSwitchEvenWhileTheFingerHolds() {
        val rec = PerfRecorder()
        val day = PerfDay("d")
        rec.moving(true, 0L)
        var t = rec.feed(day, 0L, 200) // 1.6 s of swiping, longer than the switch window
        rec.enter("Library", t)
        rec.moving(false, t)
        t = rec.feed(day, t, 20)
        rec.feed(day, t + PerfRecorder.SWITCH_NS, 1)
        val sw = day.rows.values.single { it.kind == PerfKind.SWITCH }
        assertEquals("Home → Library", sw.area)
        assertEquals(220L, sw.frames)
    }

    @Test fun scrollingFramesAreTheirOwnRow() {
        val rec = PerfRecorder()
        val day = PerfDay("d")
        rec.feed(day, 0L, 50, scrolling = true)
        assertEquals(PerfKind.SCROLL, day.rows.values.single().kind)
        assertEquals("Home · scrolling", day.rows.values.single().title)
    }

    @Test fun verySlowFramesAreKeptAsMoments() {
        val rec = PerfRecorder()
        val day = PerfDay("d")
        rec.frame(0L, 250 * ms, f, false, 1234L, day)
        assertEquals(PerfMoment(1234L, "Home", PerfKind.OTHER, 250), day.moments.single())
    }

    @Test fun aDayFileReadsBackTheSame() {
        val rec = PerfRecorder().apply { smooth = "Balanced (Automatic)"; version = "0.1.9" }
        val day = PerfDay("2026-12-02")
        rec.feed(day, 0L, 100, total = f * 2)
        rec.frame(0L, 180 * ms, f, true, 99L, day)
        val back = PerfDay.parse(day.day, day.toText())
        assertEquals(day.toText(), back.toText())
        val row = back.rows.values.first { it.kind == PerfKind.OTHER }
        assertEquals("Balanced (Automatic)", row.smooth)
        assertEquals(100L, row.frames)
    }

    @Test fun summaryPutsTheWorstAreaFirstAndCanFilterByVersion() {
        val day = PerfDay("d")
        day.row("Home", PerfKind.OTHER, "Full", "1").apply { repeat(100) { add(f / 2, f) } }
        day.row("Library", PerfKind.SCROLL, "Full", "1").apply { repeat(100) { add(f / 2, f) }; repeat(5) { add(f * 5, f) } }
        day.row("Library", PerfKind.SCROLL, "Full", "2").apply { repeat(100) { add(f / 2, f) } }
        val all = perfSummary(listOf(day))
        assertEquals("Library", all.first().area)
        assertEquals(205L, all.first().frames)
        val v2 = perfSummary(listOf(day), "2")
        assertEquals(1, v2.size)
        assertEquals(0L, v2.single().stutters)
    }
}

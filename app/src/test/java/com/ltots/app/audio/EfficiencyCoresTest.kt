package com.ltots.app.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The audio thread's cores and its ADPF session: reported now and then, gone when there's nothing to do. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class EfficiencyCoresTest {
    private class FakeHint : EfficiencyCores.Hint {
        var prefers = false; var closed = false
        val reports = ArrayList<Long>(); val targets = ArrayList<Long>()
        override fun preferEfficiency() { prefers = true }
        override fun target(ns: Long) { targets += ns }
        override fun report(ns: Long) { check(!closed); reports += ns }
        override fun close() { closed = true }
    }

    private val hints = ArrayList<FakeHint>()
    private val pins = ArrayList<Boolean>()
    private var dry = 0

    @Before fun setUp() {
        EfficiencyCores.resetForTest()
        EfficiencyCores.openHint = { _, _ -> FakeHint().also { hints += it } }
        EfficiencyCores.pin = { on -> pins += on; if (on) 4 else 8 }
        EfficiencyCores.underruns = { dry }
    }

    @After fun tearDown() = EfficiencyCores.resetForTest()

    private val ms = 1_000_000L

    /** Blocks of 20 ms of music that take 2 ms (and 1 ms more in the pitch engine). */
    private fun blocks(n: Int) = repeat(n) {
        EfficiencyCores.onAudioThread()
        if (!EfficiencyCores.measuring) return@repeat
        EfficiencyCores.onBlockDone(2 * ms, 20 * ms)
        EfficiencyCores.addWork(1 * ms)
    }

    private fun playInBackground() { EfficiencyCores.setEfficient(true); EfficiencyCores.setWorking(true) }

    @Test fun workIsReportedOnceEvery24Blocks() {
        playInBackground()
        blocks(EfficiencyCores.REPORT_BLOCKS)
        val h = hints.single()
        assertTrue(h.prefers)
        assertTrue(h.reports.isEmpty())
        blocks(1)
        assertEquals("the whole stretch, every stage of it", listOf(24 * 3 * ms), h.reports)
        assertEquals("a quarter of the music's time", 24 * 20 * ms / 4, h.targets.last())
        blocks(EfficiencyCores.REPORT_BLOCKS * 9)
        assertEquals(10, h.reports.size)
        assertTrue(h.reports.all { it == 24 * 3 * ms })
        assertEquals("the target is only set when it changes", 1, h.targets.size)
        assertEquals("one session, one move", 1, hints.size)
        assertEquals(listOf(true), pins)
    }

    @Test fun theSessionGoesWhenThereIsNothingToProcess() {
        playInBackground()
        blocks(30)
        val first = hints.single()
        EfficiencyCores.setWorking(false) // paused, or the audio chip took over
        assertTrue("closed at once, without waiting for the audio thread", first.closed)
        // The buffer may still be topped up while paused: no new session, nothing measured.
        blocks(60)
        assertEquals(1, hints.size)
        assertEquals(1, first.reports.size)

        EfficiencyCores.setWorking(true)
        blocks(30)
        assertEquals(2, hints.size)
        assertEquals(1, hints[1].reports.size)
        // LToTS on screen: its own cores back, and no hint.
        EfficiencyCores.setEfficient(false)
        blocks(30)
        assertTrue(hints[1].closed)
        assertEquals(1, hints[1].reports.size)
        assertFalse(EfficiencyCores.audioThreadEfficient)
        assertEquals(false, pins.last())
    }

    @Test fun repeatedUnderrunsGiveTheThreadAllItsCoresForThatSong() {
        playInBackground()
        val n = EfficiencyCores.REPORT_BLOCKS
        blocks(n + 1) // takes note of the count so far
        dry = 1
        blocks(n)
        assertFalse("once can happen (a seek)", EfficiencyCores.isWidened)
        assertTrue(EfficiencyCores.audioThreadEfficient)
        blocks(3 * n)
        assertFalse(EfficiencyCores.isWidened)
        dry = 4
        blocks(n)
        assertTrue("again: too slow", EfficiencyCores.isWidened)
        assertEquals(false, pins.last())
        assertFalse(EfficiencyCores.audioThreadEfficient)
        assertTrue("and no asking for low clocks", hints.last().closed)
        // For the rest of the song, also after a pause.
        EfficiencyCores.setWorking(false); EfficiencyCores.setWorking(true)
        blocks(2 * n)
        assertFalse(EfficiencyCores.audioThreadEfficient)
        // The next song gets a fresh try.
        EfficiencyCores.onNewSong()
        blocks(1)
        assertTrue(EfficiencyCores.audioThreadEfficient)
        assertEquals(true, pins.last())
    }

    @Test fun aNewOutputStartsCountingAfresh() {
        playInBackground()
        val n = EfficiencyCores.REPORT_BLOCKS
        dry = 9
        blocks(n + 1)
        for (d in listOf(0, 0, 0)) { dry = d; blocks(n) }
        assertFalse(EfficiencyCores.isWidened)
    }

    @Test fun theEqReportsItsRealWork() {
        playInBackground()
        val rock = com.ltots.app.data.Store.builtInPresets.first { it.name == "Rock" }.eq
        fun run(drives: Boolean) {
            val eq = EqProcessor(AnalyzerTap(), StaticSoundSource(eq = rock)).also { it.drivesCores = drives }
            eq.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            eq.flush(AudioProcessor.StreamMetadata.DEFAULT)
            repeat(EfficiencyCores.REPORT_BLOCKS * 2 + 1) {
                eq.queueInput(ByteBuffer.allocateDirect(960 * 4).order(ByteOrder.nativeOrder()))
                eq.output
            }
        }
        run(drives = false) // pre-rendering, the second player: not the player's audio thread
        assertTrue(hints.isEmpty())
        run(drives = true)
        val h = hints.single()
        assertEquals(2, h.reports.size)
        assertTrue(h.reports.all { it > 0 })
        assertEquals(24 * 20 * ms / 4, h.targets.single())
    }

    // ---- which cores ---------------------------------------------------------------------------

    /** Snapdragon 8 Elite: six cores and two faster ones. Out of sight, Android leaves an app the six. */
    @Test fun aThreadAndroidKeepsOffTheFastCoresIsWhereItShouldBe() {
        val elite = longArrayOf(700, 700, 700, 700, 700, 700, 1024, 1024)
        val all = 0b1111_1111L; val six = 0b0011_1111L
        fun already(cap: LongArray, allowed: Long, online: Long = all) = NativeDsp.alreadyEfficient(cap, allowed, online)
        assertEquals("nothing to pick among six alike", 0L, NativeDsp.pickEfficiencyCores(elite, six))
        assertTrue("because they're the slow ones", already(elite, six))
        assertFalse("all of them allowed", already(elite, all))
        assertEquals("then there is something to pick", six, NativeDsp.pickEfficiencyCores(elite, all))
        assertFalse("kept on the fast ones", already(elite, 0b1100_0000L))
        assertFalse("one of them among the rest", already(elite, 0b0111_1111L))
        assertFalse("the fast ones are switched off: nobody keeps it from anything", already(elite, six, online = six))
        val silent = LongArray(8) { -1 }
        assertTrue("speeds that can't be read: fewer than are on", already(silent, six))
        assertFalse(already(silent, all))
        assertFalse("one kind of core, and not all of them", already(LongArray(8) { 5 }, 0b1111L))
        assertFalse(already(elite, 0L))
    }

    @Test fun beingKeptThereCountsAsBeingThere() {
        EfficiencyCores.pin = { on -> if (on) 6 else 0 }
        EfficiencyCores.restricted = { true }
        playInBackground()
        blocks(1)
        assertTrue(EfficiencyCores.audioThreadEfficient)
        assertTrue(EfficiencyCores.alreadyRestricted)
        assertEquals(6, EfficiencyCores.lastResult)
        assertTrue(EfficiencyCores.summary, "kept there by Android" in EfficiencyCores.summary)
        assertEquals("the power hint goes with it", 1, hints.size)
        EfficiencyCores.setEfficient(false)
        blocks(1)
        assertFalse(EfficiencyCores.audioThreadEfficient)
        assertFalse(EfficiencyCores.alreadyRestricted)
    }

    /** Nothing comes through LToTS while the audio chip plays: the thread is told, not waited for. */
    @Test fun everyChangeHasTheThreadLook() {
        var pokes = 0
        EfficiencyCores.poke = { pokes++; EfficiencyCores.onAudioThread() }
        EfficiencyCores.setEfficient(true)
        assertEquals(1, pokes)
        assertEquals(listOf(true), pins)
        assertTrue(EfficiencyCores.audioThreadEfficient)
        EfficiencyCores.setEfficient(true)
        assertEquals("nothing changed", 1, pokes)
        EfficiencyCores.setWorking(true)
        assertEquals("the hint without a block of sound", 1, hints.size)
        EfficiencyCores.setEfficient(false)
        assertTrue(hints.single().closed)
        assertFalse(EfficiencyCores.audioThreadEfficient)
    }

    private fun pick(vararg cap: Long, allowed: Long = -1L) = NativeDsp.pickEfficiencyCores(cap, allowed)

    @Test fun efficiencyCoresAreAtLeastTwoOfTheAllowedOnes() {
        val phone = longArrayOf(200, 200, 200, 200, 700, 700, 700, 1024)
        assertEquals("the small cluster", 0b0000_1111L, pick(*phone))
        assertEquals("only what Android allows", 0b0000_1100L, pick(*phone, allowed = 0b1111_1100L))
        assertEquals("one small core left: the next kind joins", 0b0111_1000L, pick(*phone, allowed = 0b1111_1000L))
        assertEquals("no small core left: the middle ones", 0b0111_0000L, pick(*phone, allowed = 0b1111_0000L))
        assertEquals("1+3+4", 0b0000_1111L, pick(300, 600, 600, 600, 900, 900, 900, 900))
        assertEquals("a core that doesn't say is never picked", 0b0000_1110L, pick(-1, 200, 200, 200, 700, 700, 700, 1024))
        assertEquals("all alike", 0L, pick(5, 5, 5, 5))
        assertEquals("nothing readable", 0L, pick(-1, -1, -1, -1))
        assertEquals("that would be all of them", 0L, pick(200, 700, 700, 700))
        assertEquals(0L, pick(*phone, allowed = 0L))
    }
}

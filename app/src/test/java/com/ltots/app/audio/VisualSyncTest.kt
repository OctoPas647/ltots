package com.ltots.app.audio

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** What's drawn is what's heard: through long buffers, Bluetooth delays, high sample rates and from song to song. */
class VisualSyncTest {
    private fun tap(sr: Int) = AnalyzerTap().apply { onFormat(sr, 2, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT); onFlush(0) }

    private fun AnalyzerTap.tone(hz: Double, seconds: Double) {
        val n = (seconds * sampleRate).toInt()
        prepareWrite()
        for (i in 0 until n) { val v = (0.5 * sin(2 * PI * hz * i / sampleRate)).toFloat(); write(v, v) }
        commit(n)
    }

    private fun loudest(a: Analyzer, posUs: Long, wave: Boolean): Double {
        var f = a.update(posUs, true, pre = false, wave = wave)
        repeat(40) { f = a.update(posUs, true, pre = false, wave = wave) }
        return SpectrumFrame.bandFreq(f.post.indices.maxBy { f.post[it] }, f.bands)
    }

    /** The audio thread is 1.2 s ahead of the ear: 200 Hz is heard while 3 kHz is already in the ring. */
    @Test fun looksBackAsFarAsTheSoundIsBehind() {
        for (sr in listOf(44_100, 48_000, 96_000)) for (wave in listOf(false, true)) {
            val t = tap(sr)
            t.tone(200.0, 2.0); t.tone(3000.0, 1.2)
            var clock = 1L
            val a = Analyzer(t, 96).also { an -> an.clock = { clock += 20_000_000L; clock } }
            val hz = loudest(a, 1_900_000L, wave)
            assertTrue("$sr Hz, wave=$wave: $hz", hz in 150.0..260.0)
        }
    }

    /** Used to throw above 48 kHz: there was no room left behind the waveform. */
    @Test fun highSampleRatesWork() {
        for (sr in listOf(88_200, 96_000, 176_400, 192_000)) {
            val t = tap(sr)
            t.tone(1000.0, 1.0)
            var clock = 1L
            val a = Analyzer(t, 96).also { an -> an.clock = { clock += 20_000_000L; clock } }
            val hz = loudest(a, 700_000L, wave = true)
            assertTrue("$sr Hz: $hz", hz in 850.0..1180.0)
        }
    }

    /** Song B's first samples are in the ring while the end of song A is still being heard. */
    @Test fun nothingJumpsFromOneSongToTheNext() {
        val sr = 48_000
        val t = tap(sr)
        t.onFlush(10_000_000L)
        t.tone(200.0, 1.0)
        t.onFlush(0L) // B follows without a gap
        t.tone(3000.0, 0.5)
        // Heard: A at 10.8 s, 0.2 s before its end.
        assertEquals((0.7 * sr).toLong(), t.framesBehind(10_800_000L))
        // A little past A's end (the player notices a moment late): still counted in A.
        assertEquals((0.45 * sr).toLong(), t.framesBehind(11_050_000L))
        // Now B.
        assertEquals((0.4 * sr).toLong(), t.framesBehind(100_000L))
        // B has only just begun, and the Bluetooth delay reaches back into A.
        assertEquals((0.6 * sr).toLong(), t.framesBehind(-100_000L))
        // A seek: only the new place counts.
        t.onFlush(60_000_000L)
        t.tone(500.0, 0.3)
        assertEquals((0.1 * sr).toLong(), t.framesBehind(60_200_000L))
    }

    @Test fun onlyTheDelayThePlayerDoesNotKnowOfIsAdded() {
        val bt = OutputDevice("Buds", OutputDevice.Kind.BLUETOOTH_CLASSIC)
        assertEquals("nothing known", 200, OutputMonitor.remainingDelayMs(bt, null))
        assertEquals("Android counts the earbuds in", 0, OutputMonitor.remainingDelayMs(bt, 230))
        assertEquals(170, OutputMonitor.remainingDelayMs(bt, 30))
        assertEquals(30, OutputMonitor.remainingDelayMs(OutputDevice(), null))
    }

    /** A beat found in the sound and the sound's own frame at that beat are the same moment. */
    @Test fun beatStrengthsAreReadAtTheBeat() {
        for (frame in listOf(0, 7, 500)) assertEquals(frame, BeatTracker.frameAt(frame / BeatTracker.FPS.toFloat() + 512f / BeatTracker.RATE))
        assertEquals("the cover doesn't run ahead of the bars", 0.0, BeatMap.LEAD_S, 0.0)
    }
}

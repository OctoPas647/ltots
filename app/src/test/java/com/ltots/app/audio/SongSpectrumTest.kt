package com.ltots.app.audio

import androidx.media3.common.C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The song's own spectrum, for the visualizer while the audio chip plays by itself. */
class SongSpectrumTest {
    private fun build(sr: Int, seconds: Double, v: (Double) -> Double): SongSpectrum {
        val b = SongSpectrumBuilder(sr)
        for (i in 0 until (seconds * sr).toInt()) b.add(v(i / sr.toDouble()).toFloat())
        return b.finish()
    }

    private fun loudest(f: FloatArray) = SpectrumFrame.bandFreq(f.indices.maxBy { f[it] }, f.size)

    @Test fun showsTheRightNotesAtTheRightMoment() {
        for (sr in listOf(22_050, 32_000, 44_100, 48_000, 96_000, 192_000)) {
            // 100 Hz for a second, then 2 kHz.
            val s = build(sr, 2.0) { t -> 0.5 * sin(2 * PI * (if (t < 1) 100.0 else 2000.0) * t) }
            assertEquals("$sr Hz", 2.0 * SongSpectrum.FPS, s.frames.toDouble(), 2.0)
            val out = FloatArray(96)
            assertTrue(s.sample(500, out)); assertTrue("$sr Hz: ${loudest(out)}", loudest(out) in 70.0..140.0)
            assertTrue(s.bass(500) > 0.3f)
            assertTrue(s.sample(1500, out)); assertTrue("$sr Hz: ${loudest(out)}", loudest(out) in 1500.0..2700.0)
            assertFalse("past what there is", s.sample(60_000, out))
        }
    }

    /** As high as the live view draws the same sound, give or take. */
    @Test fun looksLikeTheLiveView() {
        val sr = 48_000
        val music = Signals.music(3.0)
        val b = SongSpectrumBuilder(sr)
        val tap = AnalyzerTap()
        tap.onFormat(sr, 2, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT); tap.onFlush(0)
        for (i in 0 until music.size / 2) {
            val v = (music[2 * i] + music[2 * i + 1]) / 65536f
            b.add(v); tap.write(v, v)
        }
        tap.commit(music.size / 2)
        val spec = b.finish()
        val live = FloatArray(96); val own = FloatArray(96); val once = FloatArray(96)
        // Over a second: single moments differ, one is smoothed in time and the other isn't.
        var n = 0
        for (ms in 1000L until 2000L step 40) {
            var clock = 1L
            val a = Analyzer(tap, 96).also { it.clock = { clock += 50_000_000L; clock } }
            var f = a.update(ms * 1000, true, pre = false, wave = false)
            repeat(6) { f = a.update(ms * 1000, true, pre = false, wave = false) }
            for (i in live.indices) live[i] += f.post[i]
            assertTrue(spec.sample(ms, once))
            for (i in own.indices) own[i] += once[i]
            n++
        }
        val off = live.indices.map { abs(live[it] - own[it]) / n }
        println("SPEC average difference ${off.average()}, most ${off.max()}")
        assertTrue("on average ${off.average()}", off.average() < 0.12)
    }

    @Test fun canBeReadWhileItIsMade() {
        val b = SongSpectrumBuilder(44_100)
        val out = FloatArray(48)
        assertFalse(b.result.sample(0, out))
        for (i in 0 until 44_100) b.add((0.5 * sin(2 * PI * 440 * i / 44_100)).toFloat())
        assertTrue(b.result.sample(500, out))
        assertFalse(b.result.sample(1500, out))
    }

    @Test fun savedAndReadBackSmall() {
        val s = build(44_100, 20.0) { t -> 0.4 * sin(2 * PI * 220 * t) * (1 + sin(2 * PI * 2 * t)) / 2 }
        val raw = ByteArrayOutputStream(); SpectrumIndex.write(DataOutputStream(raw), s)
        val back = SpectrumIndex.read(DataInputStream(ByteArrayInputStream(raw.toByteArray())))
        assertEquals(s.frames, back.frames)
        val a = FloatArray(96); val c = FloatArray(96)
        s.sample(7_310, a); back.sample(7_310, c)
        assertArrayEquals(a, c, 0f)
        val zip = ByteArrayOutputStream(); GZIPOutputStream(zip).use { it.write(raw.toByteArray()) }
        println("SPEC 3 min: ${raw.size() * 9 / 1024} KB in memory, ${zip.size() * 9 / 1024} KB on disk")
        assertTrue(raw.size() * 9 < 120 * 1024)
    }

    @Test fun theCacheKeepsWhatWasUsedLast() {
        val dir = File.createTempFile("spec", "").apply { delete(); mkdirs() }
        try {
            for (i in 1..5) File(dir, "$i.spec").apply { writeBytes(ByteArray(100)); setLastModified(1_000_000L * i) }
            SpectrumIndex.trim(dir, 250)
            assertEquals(listOf("4.spec", "5.spec"), dir.list()!!.sorted())
        } finally { dir.deleteRecursively() }
    }

    @Test fun barsFadeFromTheFallbackIntoTheSong() {
        val s = build(44_100, 3.0) { t -> 0.5 * sin(2 * PI * 1000 * t) }
        val bars = IndexedBars(48)
        val post = FloatArray(48); val pre = FloatArray(48)
        val flat = EqState(enabled = false)
        // A stream: something moves, quietly, and never as high as music.
        assertFalse(bars.fill(null, 500, flat, true, 0f, 0.022f, post, pre))
        val first = post.copyOf()
        assertTrue(first.max() in 0.05f..0.5f)
        bars.fill(null, 900, flat, true, 0f, 0.022f, post, pre)
        assertFalse(first.contentEquals(post))
        // The song's own comes in without a jump.
        var last = post.copyOf()
        repeat(30) {
            assertTrue(bars.fill(s, 1000, flat, true, 0f, 0.022f, post, pre))
            for (i in post.indices) assertTrue(abs(post[i] - last[i]) < 0.12f)
            last = post.copyOf()
        }
        assertTrue(loudest(post) in 750.0..1350.0)
        // The EQ shows on top.
        val eq = EqState(bands = listOf(EqBand(1, FilterType.PEAK, 1000f, 9f, 1f)), autoHeadroom = false)
        bars.fill(s, 1000, eq, false, 0f, 0.022f, post, pre)
        val at = post.indices.maxBy { post[it] }
        assertTrue(post[at] > pre[at] || post[at] == 1f)
    }
}

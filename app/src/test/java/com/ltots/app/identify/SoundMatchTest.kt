package com.ltots.app.identify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** The same recording is told from another one, also under talking, in a room, and sped up or slowed. */
class SoundMatchTest {
    private val rate = ClipAudio.RATE

    /** A made-up song: chords, a melody and drums, different for every [seed]. */
    private fun song(seed: Int, seconds: Int = 40): FloatArray {
        val r = java.util.Random(seed.toLong()); val out = FloatArray(seconds * rate)
        fun note(at: Double, length: Double, hz: Double, level: Double) {
            val a = (at * rate).toInt(); val n = (length * rate).toInt()
            for (i in 0 until n) { if (a + i >= out.size) break
                val t = i / rate.toDouble(); var v = 0.0
                for (h in 1..5) v += sin(2 * PI * hz * h * t) / h
                out[a + i] += (level * v * exp(-2.5 * t / length)).toFloat() }
        }
        val beat = 0.38 + r.nextDouble() * 0.25; var t = 0.0
        while (t < seconds) {
            if (r.nextDouble() < 0.8) note(t, beat * 1.5, 220.0 * 2.0.pow(r.nextInt(25) / 12.0), 0.12)
            if (r.nextInt(4) == 0) for (k in intArrayOf(0, 4, 7)) note(t, beat * 4, 110.0 * 2.0.pow((r.nextInt(12) + k) / 12.0), 0.07)
            val a = (t * rate).toInt(); for (i in 0 until 1200) if (a + i < out.size) out[a + i] += (0.15 * r.nextGaussian() * exp(-i / 250.0)).toFloat()
            t += beat / 2
        }
        return out
    }

    private fun cut(x: FloatArray, from: Int, seconds: Int) = x.copyOfRange(from * rate, (from + seconds) * rate)
    private fun score(clip: FloatArray, song: FloatArray) = SoundMatch.compare(SoundMatch.print(ClipLoader.normalize(clip)), SoundMatch.Song(SoundMatch.print(song)))

    @Test fun aPieceOfTheSongIsFoundWhereItIs() {
        val m = score(cut(song(1), 12, 12), song(1))
        assertTrue("$m ${m.sure}", m.same)
        assertEquals(12.0, m.atSec, 0.3)
        assertEquals(1.0, m.speed, 0.001)
    }

    @Test fun anotherSongIsnt() {
        for (s in 2..5) { val m = score(cut(song(1), 12, 12), song(s)); assertFalse("song $s: ${m.sure}", m.same) }
    }

    @Test fun talkingOverItDoesntHideIt() {
        val r = java.util.Random(9); val clip = cut(song(3), 10, 14)
        for (i in clip.indices) clip[i] = clip[i] * 0.5f + (if ((i / 3200) % 3 != 0) 0.06 * r.nextGaussian() else 0.0).toFloat()
        assertTrue(score(clip, song(3)).same)
    }

    @Test fun editsAreFoundAtTheirSpeed() {
        for (speed in listOf(1.26, 0.83)) {
            val m = score(Dsp.resample(cut(song(4), 8, 16), 1 / speed), song(4))
            assertTrue("$speed: ${m.sure}", m.same)
            assertEquals(speed, m.speed, 0.02)
        }
    }

    @Test fun silenceIsNothing() = assertFalse(score(FloatArray(12 * rate), song(1)).same)

    /** Real songs, when they're there (D:\ltsim\tmp\snd): how far right and wrong are apart. */
    @Test fun realSongs() {
        val dir = java.io.File("D:/ltsim/tmp/snd").takeIf { it.isDirectory } ?: return
        fun raw(n: String): FloatArray? = java.io.File(dir, "$n.raw").takeIf { it.isFile }?.readBytes()?.let { b ->
            val s = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(); FloatArray(s.remaining()) { s.get(it) / 32768f } }
        val t0 = System.nanoTime()
        val songs = (0..15).toList().parallelStream().map { i -> i to raw("song$i")?.let { SoundMatch.Song(SoundMatch.print(it)) } }.toList().filter { it.second != null }
        val lines = songs.flatMap { (i, _) -> listOf("plain", "talk", "room", "fast", "slow").map { i to it } }.parallelStream().map { (i, kind) ->
            val p = SoundMatch.print(ClipLoader.normalize(raw("$kind$i")!!))
            val own = SoundMatch.compare(p, songs.first { it.first == i }.second!!)
            val wrong = songs.filter { it.first != i }.filterIndexed { k, _ -> k % 3 == i % 3 }.map { SoundMatch.compare(p, it.second!!) }.maxBy { it.sure }
            Triple(kind, own, "%-6s %2d own %6.1f (%3d/%3d at %.2fx)  wrong %5.1f (%d, %.2fx)".format(kind, i, own.sure, own.hits, own.points, own.speed, wrong.sure, wrong.hits, wrong.speed))
        }.toList()
        java.io.File(dir, "result.txt").writeText(lines.joinToString("\n") { it.third } + "\n${(System.nanoTime() - t0) / 1_000_000} ms\n")
    }
}

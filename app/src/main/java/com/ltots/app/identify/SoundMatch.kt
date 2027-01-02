package com.ltots.app.identify

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Whether a clip plays a certain recording: the song a video names is only believed once its sound has
 * been compared with the video's. Done on the phone.
 *
 * The loudest points of both sounds (when, and at which pitch) are paired up with the ones just after
 * them. The same recording has the same pairs, all shifted by the same time; talking over it, a phone's
 * microphone or an EQ take some away but don't move the others. An edit that's sped up or slowed moves
 * them in step, so that's tried too.
 */
internal object SoundMatch {
    enum class Verdict { SAME, DIFFERENT, UNSURE }

    /** The points of a sound: when (seconds) and at which frequency (Hz), in the order they come. */
    class Print(val t: FloatArray, val f: FloatArray, val seconds: Double)

    /** [hits] of the clip's points fall in step with the song; by chance it would be [chance]. */
    class Match(val hits: Int, val points: Int, val chance: Double, val speed: Double, val atSec: Double) {
        val sure: Double get() = (hits - chance) / sqrt(chance + 1.0)
        val same: Boolean get() = sure >= (if (speed == 1.0) SURE else SURE_EDIT) && hits >= LEAST_HITS
    }

    private const val N = 2048
    private const val HOP = 512
    private const val HZ = ClipAudio.RATE / N.toFloat()
    private const val LOW = 26 // 200 Hz
    private const val HIGH = 640 // 5 kHz
    private const val NEAR_BINS = 12
    private const val NEAR_FRAMES = 7

    /** What a match has to reach. (Of 14 real songs in five kinds of clips the wrong ones got to 12, the right ones mostly to 20 and more.) */
    const val SURE = 14.0
    /** At the speeds of edits, where so many are tried that chance gets further: to 19; the right ones to 25 and more. */
    const val SURE_EDIT = 22.0
    const val LEAST_HITS = 20

    fun print(pcm: FloatArray): Print {
        val frames = ((pcm.size - N) / HOP + 1).coerceAtLeast(0)
        val width = HIGH - LOW
        if (frames < 2 * NEAR_FRAMES) return Print(FloatArray(0), FloatArray(0), pcm.size / ClipAudio.RATE.toDouble())
        val fft = MixedFft(N)
        val window = FloatArray(N) { (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * it / N)).toFloat() }
        val re = DoubleArray(N); val im = DoubleArray(N)
        val level = Array(frames) { FloatArray(width) }
        // Two frames per transform: one as the real part, one as the imaginary.
        var k = 0
        while (k < frames) {
            val two = k + 1 < frames
            for (i in 0 until N) { re[i] = (pcm[k * HOP + i] * window[i]).toDouble(); im[i] = if (two) (pcm[(k + 1) * HOP + i] * window[i]).toDouble() else 0.0 }
            fft.forward(re, im)
            for (b in 0 until width) {
                val p = LOW + b; val q = N - p
                level[k][b] = ln(hypot(re[p] + re[q], im[p] - im[q]) / 2 + 1e-7).toFloat()
                if (two) level[k + 1][b] = ln(hypot(im[p] + im[q], re[q] - re[p]) / 2 + 1e-7).toFloat()
            }
            k += 2
        }
        val loudest = Array(frames) { k2 -> around(level[k2], NEAR_BINS) }
        var top = Float.NEGATIVE_INFINITY
        for (l in loudest) for (v in l) if (v > top) top = v
        val ts = ArrayList<Float>(); val fs = ArrayList<Float>()
        for (i in 0 until frames) {
            val l = level[i]
            bins@ for (b in 1 until width - 1) {
                val v = l[b]
                if (v < top - 7f || v < loudest[i][b]) continue
                for (j in max(0, i - NEAR_FRAMES)..minOf(frames - 1, i + NEAR_FRAMES)) if (j != i && (loudest[j][b] > v || (j < i && loudest[j][b] == v))) continue@bins
                // Between two bins: where the top of the curve through the three is.
                val a = l[b - 1]; val c = l[b + 1]
                val d = a - 2 * v + c
                val off = if (d < 0) (0.5f * (a - c) / d).coerceIn(-0.5f, 0.5f) else 0f
                ts += i * HOP / ClipAudio.RATE.toFloat(); fs += (LOW + b + off) * HZ
            }
        }
        return Print(ts.toFloatArray(), fs.toFloatArray(), pcm.size / ClipAudio.RATE.toDouble())
    }

    /** The largest of the values up to [r] either side, for each. */
    private fun around(x: FloatArray, r: Int): FloatArray {
        val out = FloatArray(x.size); val line = IntArray(x.size); var from = 0; var to = 0
        for (i in 0 until x.size + r) {
            if (i < x.size) { while (to > from && x[line[to - 1]] <= x[i]) to--; line[to++] = i }
            val at = i - r
            if (at >= 0 && at < x.size) { while (line[from] < at - r) from++; out[at] = x[line[from]] }
        }
        return out
    }

    private const val STEP = 0.015f // in pitch: 1.5 %
    private const val DT = 0.048f
    private const val FIRST = 0.09f
    private const val LAST = 1.7f
    private const val BIN = 0.1

    private fun key(pitch: Int, up: Int, dt: Int): Int = (pitch shl 14) or ((up + 64) shl 7) or dt

    private inline fun pairs(t: FloatArray, f: FloatArray, from: Int, to: Int, speed: Float, fan: Int, each: (Int, Int, Int, Int) -> Unit) {
        for (i in from until to) {
            var n = 0; var j = i + 1
            val pitch = ln(f[i] / speed / 100f) / STEP
            while (j < t.size && n < fan) {
                val dt = (t[j] - t[i]) * speed
                if (dt > LAST) break
                val up = ln(f[j] / f[i]) / STEP
                if (dt >= FIRST && abs(up) < 46f) { n++; each(i, pitch.roundToInt(), up.roundToInt(), (dt / DT).roundToInt()) }
                j++
            }
        }
    }

    /** A song's points, paired up and sorted, to look clips up in. */
    class Song(print: Print) {
        internal val keys: IntArray
        internal val at: FloatArray
        val seconds = print.seconds
        init {
            var n = 0
            pairs(print.t, print.f, 0, print.t.size, 1f, 14) { _, _, _, _ -> n++ }
            val both = LongArray(n); n = 0
            pairs(print.t, print.f, 0, print.t.size, 1f, 14) { i, p, u, d -> both[n++] = (key(p, u, d).toLong() shl 32) or i.toLong() }
            both.sort()
            keys = IntArray(n) { (both[it] ushr 32).toInt() }
            at = FloatArray(n) { print.t[(both[it] and 0xffffffffL).toInt()] }
        }
    }

    /** The clip's points [from] until [to], played at [speed], against the whole song. */
    private fun line(clip: Print, from: Int, to: Int, song: Song, speed: Double): Match {
        val s = speed.toFloat()
        val zero = (clip.t[from] * s / BIN).toInt() + ((clip.t[to - 1] - clip.t[from]) * s / BIN).toInt() + 20
        val bins = zero + (song.seconds / BIN).toInt() + 20
        val votes = IntArray(bins); val last = IntArray(bins) { -1 }
        val keys = song.keys
        var all = 0
        pairs(clip.t, clip.f, from, to, s, 8) { i, pitch, up, dt ->
            for (dp in -1..1) for (du in -1..1) {
                // (The three times next to each other are next to each other in the list as well.)
                val lo = key(pitch + dp, up + du, max(0, dt - 1)); val hi = key(pitch + dp, up + du, dt + 1)
                var a = 0; var b = keys.size
                while (a < b) { val m = (a + b) ushr 1; if (keys[m] < lo) a = m + 1 else b = m }
                while (a < keys.size && keys[a] <= hi) {
                    val bin = ((song.at[a] - clip.t[i] * s) / BIN).roundToInt() + zero
                    if (bin in 0 until bins && last[bin] != i) { last[bin] = i; votes[bin]++; all++ }
                    a++
                }
            }
        }
        var best = 0; var bestBin = 0
        for (b in 0 until bins - 1) { val v = votes[b] + votes[b + 1]; if (v > best) { best = v; bestBin = b } }
        // What a stretch of this length gets by chance: spread over every place the clip could be.
        val places = (song.seconds + (clip.t[to - 1] - clip.t[from]) * s) / BIN
        return Match(best, to - from, 2.0 * all / max(1.0, places), speed, (bestBin - zero) * BIN)
    }

    /** The best place for [clip] in [song]; stops at the first that's certainly it. */
    fun compare(clip: Print, song: Song): Match {
        var best = Match(0, 0, 0.0, 1.0, 0.0)
        if (clip.t.isEmpty() || song.keys.isEmpty()) return best
        fun take(m: Match) { if (m.sure > best.sure) best = m }
        // In pieces: a video may play the song for only a part of it.
        val pieces = ArrayList<IntRange>()
        var a = 0
        while (a < clip.t.size) {
            var b = a
            while (b < clip.t.size && clip.t[b] - clip.t[a] < PIECE) b++
            if (b - a >= LEAST_HITS) pieces += a until b
            a = b
        }
        for (p in pieces) { take(line(clip, p.first, p.last + 1, song, 1.0)); if (best.same) return best }
        // The busiest ones at the speeds edits have.
        for (p in pieces.sortedByDescending { it.last - it.first }.take(2)) {
            var v = 0.68
            while (v < 1.56) {
                if (abs(v - 1.0) > 0.004) {
                    val m = line(clip, p.first, p.last + 1, song, v)
                    // (Close to the right speed it's found already, a step or two on even better.)
                    if (best.same && m.sure < best.sure) return best
                    take(m)
                }
                v *= 1.01
            }
            if (best.same) return best
        }
        return best
    }

    private const val PIECE = 15f
}

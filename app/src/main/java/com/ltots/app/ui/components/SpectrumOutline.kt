package com.ltots.app.ui.components

import androidx.compose.ui.graphics.Path
import com.ltots.app.data.RingLayout
import kotlin.math.max
import kotlin.math.min

/**
 * Points along one or more closed outlines that the live spectrum grows from: round the cover
 * ([CoverRing]) or along the dark parts of an icon ([IconRing]). Each point has the direction
 * pointing straight out of the shape. Everything here is worked out once; drawing a frame only
 * reads these arrays.
 */
abstract class SpectrumOutline(
    /** Number of points along all outlines together. */
    val count: Int,
) {
    val x = FloatArray(count)
    val y = FloatArray(count)
    /** Unit direction out of the shape, into the background. */
    val nx = FloatArray(count)
    val ny = FloatArray(count)

    /** Index of the first point of each closed outline; each runs to the next start (or [count]). */
    open val contourStarts: IntArray get() = SINGLE

    /** How far a full-level bar reaches out of the shape from point [k]. */
    abstract fun reachOut(k: Int): Float

    /** How far a full-level bar reaches into the shape from point [k] (0 = never inwards). */
    open fun reachIn(k: Int): Float = 0f

    /** The spectrum level at point [k], following [layout] along the whole outline. */
    abstract fun levelAt(k: Int, levels: FloatArray, layout: RingLayout = RingLayout.LOOP): Float

    /** Where the closed outline [c] ends (exclusive). */
    fun contourEnd(c: Int): Int = if (c + 1 < contourStarts.size) contourStarts[c + 1] else count

    companion object {
        private val SINGLE = intArrayOf(0)

        /**
         * The level for position [u] (0..1 along the outline): one loop runs the spectrum once from
         * start to end; mirrored puts the bass at both ends' middle (or, flipped, at the start).
         */
        fun levelAlong(u: Float, levels: FloatArray, layout: RingLayout): Float {
            val n = levels.size
            if (n == 0) return 0f
            val d = if (u <= 0.5f) u * 2 else (1 - u) * 2 // 0 at the start, 1 halfway
            val f = when (layout) {
                RingLayout.LOOP -> u * (n - 1)
                RingLayout.MIRRORED -> (1 - d) * (n - 1)
                RingLayout.MIRRORED_FLIPPED -> d * (n - 1)
            }
            val i = f.toInt().coerceIn(0, n - 1)
            val j = min(i + 1, n - 1)
            val w = f - i
            return levels[i] * (1 - w) + levels[j] * w
        }
    }
}

/**
 * A spectrum in few enough bands for a ring: neighbours averaged down to at most [MAX]. More than
 * that can't be told apart round a cover, and each one costs. Kept between frames.
 */
class RingLevels {
    private var out = FloatArray(0)

    /** [levels] as they are when there are few, else averaged into this object's own array. */
    fun of(levels: FloatArray): FloatArray {
        val n = levels.size
        if (n <= MAX) return levels
        if (out.size != MAX) out = FloatArray(MAX)
        for (b in 0 until MAX) {
            val from = b * n / MAX
            val to = max(from + 1, (b + 1) * n / MAX)
            var sum = 0f
            for (i in from until to) sum += levels[i]
            out[b] = sum / (to - from)
        }
        return out
    }

    companion object {
        const val MAX = 64
        /** Points round the cover for a spectrum of [bands]. */
        fun points(bands: Int): Int = (min(bands, MAX) * 2).coerceIn(48, 96)
    }
}

/**
 * Adds one closed line per outline, "level × reach" away from each point: outwards, or into the shape
 * when [inward]. Straight from point to point: they're close enough together to look like a curve, and
 * real curves are several times the work for the graphics chip. Allocation-free.
 */
fun Path.addOutlineCurve(o: SpectrumOutline, levels: FloatArray, layout: RingLayout, inward: Boolean = false) {
    val starts = o.contourStarts
    for (c in starts.indices) {
        val s = starts[c]
        val e = o.contourEnd(c)
        if (e - s < 3) continue
        for (k in s until e) {
            val out = o.levelAt(k, levels, layout) * if (inward) -o.reachIn(k) else o.reachOut(k)
            val px = o.x[k] + o.nx[k] * out
            val py = o.y[k] + o.ny[k] * out
            if (k == s) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }
}

/** Adds each outline itself as a closed polygon (used to fill the band between it and a curve). */
fun Path.addOutline(o: SpectrumOutline) {
    val starts = o.contourStarts
    for (c in starts.indices) {
        val s = starts[c]
        val e = o.contourEnd(c)
        if (e - s < 3) continue
        moveTo(o.x[s], o.y[s])
        for (k in s + 1 until e) lineTo(o.x[k], o.y[k])
        close()
    }
}

/**
 * Adds one straight line per point, out of the shape (to be stroked). [mirror]: centred halfway
 * along the reach, so they pulse both ways.
 */
fun Path.addOutlineStrokes(o: SpectrumOutline, levels: FloatArray, layout: RingLayout, mirror: Boolean) {
    for (k in 0 until o.count) {
        val reach = o.reachOut(k)
        val len = max(o.levelAt(k, levels, layout) * reach, 1f)
        val from = if (mirror) reach / 2 - len / 2 else 0f
        val x0 = o.x[k] + o.nx[k] * from
        val y0 = o.y[k] + o.ny[k] * from
        moveTo(x0, y0)
        lineTo(x0 + o.nx[k] * len, y0 + o.ny[k] * len)
    }
}

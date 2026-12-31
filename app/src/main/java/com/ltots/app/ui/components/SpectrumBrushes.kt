package com.ltots.app.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.ceil

/**
 * The gradients a visualizer draws with, kept from frame to frame. A gradient is a shader on the
 * graphics chip: making one for each bar of each frame was thousands a second. Here a new one is
 * only made when its size or colour changes. One per visualizer, used while drawing.
 */
class SpectrumBrushes {
    /** One gradient, and what it was made for. */
    private class Kept {
        private var color = Color.Unspecified
        private var a = Float.NaN
        private var b = Float.NaN
        private var c = Float.NaN
        private var brush: Brush? = null

        inline fun get(color: Color, a: Float = 0f, b: Float = 0f, c: Float = 0f, make: () -> Brush): Brush {
            brush?.let { if (color == this.color && a == this.a && b == this.b && c == this.c) return it }
            this.color = color; this.a = a; this.b = b; this.c = c
            return make().also { brush = it }
        }
    }

    private val strokes = arrayOfNulls<Stroke>(4)
    private var nextStroke = 0

    /** A line this wide: the few widths a visualizer uses are kept. */
    fun stroke(width: Float, cap: StrokeCap = StrokeCap.Butt): Stroke {
        for (s in strokes) if (s != null && s.width == width && s.cap == cap) return s
        return Stroke(width = width, cap = cap).also { strokes[nextStroke] = it; nextStroke = (nextStroke + 1) % strokes.size }
    }

    private val bars = arrayOfNulls<Brush>(STEPS + 1)
    private var barsColor = Color.Unspecified
    private var barsHeight = Float.NaN

    /**
     * For a bar standing [bar] high on the floor of an area [height] high: [color] at its top, a
     * quarter of it at its foot. Bars of nearly the same height share one.
     */
    fun bar(color: Color, height: Float, bar: Float): Brush {
        if (color != barsColor || height != barsHeight) {
            bars.fill(null)
            barsColor = color; barsHeight = height
        }
        val k = ceil(bar / height.coerceAtLeast(1f) * STEPS).toInt().coerceIn(1, STEPS)
        return bars[k] ?: Brush.verticalGradient(
            listOf(color, color.copy(alpha = color.alpha * 0.25f)), height - height * k / STEPS, height,
        ).also { bars[k] = it }
    }

    private val fill = Kept()
    /** Under a curve: [color] at the top of the area ([height] high) to nothing at its bottom. */
    fun fill(color: Color, height: Float): Brush = fill.get(color, height) {
        Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), 0f, height)
    }

    private val wave = Kept()
    /** The waveform: older (left) fainter. */
    fun wave(color: Color, from: Float, to: Float): Brush = wave.get(color, from, to) {
        Brush.horizontalGradient(0f to color.copy(alpha = color.alpha * 0.25f), 1f to color, startX = from, endX = to)
    }

    private val ring = Kept()
    /** Round the cover, brightest at it: [color] up to the share [inner] of [radius], a quarter of it at the edge. */
    fun ring(color: Color, centre: Offset, inner: Float, radius: Float): Brush = ring.get(color, centre.x + centre.y * 7f, inner, radius) {
        Brush.radialGradient(0f to color, inner to color, 1f to color.copy(alpha = color.alpha * 0.25f), center = centre, radius = radius)
    }

    private companion object {
        const val STEPS = 64
    }
}

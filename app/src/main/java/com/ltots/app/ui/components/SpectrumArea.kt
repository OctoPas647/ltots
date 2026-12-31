package com.ltots.app.ui.components

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

/**
 * The coloured area of a curve as a strip of triangles with a colour at each corner, which the
 * graphics chip draws as it is. As a path the same shape (large, and full of dents) had to be worked
 * out into triangles again for every frame. Its edges aren't smoothed: a curve's own line runs along
 * them. Kept between frames; it only allocates when it has to grow.
 */
class SpectrumArea {
    private var points = FloatArray(0)
    private var colors = IntArray(0)
    var count = 0
        private set
    private val paint = Paint().apply { color = android.graphics.Color.WHITE }

    /** Begins a new one, of at most [corners]. */
    fun start(corners: Int) {
        if (colors.size < corners) { points = FloatArray(2 * corners); colors = IntArray(corners) }
        count = 0
    }

    /** The next corner, in [strength] (0..1) of [color]. */
    fun add(x: Float, y: Float, color: Color, strength: Float) {
        points[2 * count] = x
        points[2 * count + 1] = y
        colors[count] = color.copy(alpha = (color.alpha * strength).coerceIn(0f, 1f)).toArgb()
        count++
    }

    /** Each corner makes a triangle with the two before it. */
    fun drawStrip(scope: DrawScope) = draw(scope, Canvas.VertexMode.TRIANGLE_STRIP)

    /** Each corner makes a triangle with the one before it and the very first. */
    fun drawFan(scope: DrawScope) = draw(scope, Canvas.VertexMode.TRIANGLE_FAN)

    /** An upright box, as two triangles of its own: for [drawEach]. */
    fun addBox(left: Float, top: Float, right: Float, bottom: Float, color: Color, strength: Float) {
        add(left, top, color, strength); add(right, top, color, strength); add(left, bottom, color, strength)
        add(right, top, color, strength); add(right, bottom, color, strength); add(left, bottom, color, strength)
    }

    /** Every three corners make a triangle. */
    fun drawEach(scope: DrawScope) = draw(scope, Canvas.VertexMode.TRIANGLES)

    private fun draw(scope: DrawScope, mode: Canvas.VertexMode) {
        if (count < 3) return
        scope.drawContext.canvas.nativeCanvas.drawVertices(mode, 2 * count, points, 0, null, 0, colors, 0, null, 0, 0, paint)
    }
}

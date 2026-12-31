package com.ltots.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ltots.app.data.RingLayout
import com.ltots.app.data.SpectrumStyle
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.LocalThemeConfig
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Points all the way around a rounded square (the cover's shape, pushed out by a small gap), each
 * with the direction pointing straight out of the shape. Worked out once per size; the live
 * spectrum is then just "how far out from each point".
 *
 * The spectrum runs once round the cover, or mirrored left/right (see [RingLayout]).
 */
class CoverRing(
    /** Size of the drawing area (square). */
    val size: Float,
    /** Side of the cover, centred in the area. */
    val coverSide: Float,
    val cornerRadius: Float,
    val gap: Float,
    /** Number of points around the ring. */
    count: Int,
) : SpectrumOutline(count) {
    /** Spacing between neighbouring points along the ring. */
    val spacing: Float
    /** Where the ring goes round a corner: the points spread out there, the further away from the cover the more. */
    internal val turns = BooleanArray(count)
    /** The longest a bar can be before it leaves the drawing area. */
    val maxLength: Float

    init {
        val c = size / 2
        val a = coverSide / 2 + gap // half side of the ring's square
        val r = (cornerRadius + gap).coerceAtMost(a)
        val s = 2 * a - 2 * r // straight part of each side
        val arc = (PI * r / 2).toFloat()
        val perimeter = 4 * s + 4 * arc
        spacing = perimeter / count
        maxLength = max(0f, c - a - size * 0.02f)
        for (k in 0 until count) {
            // Start at the top centre and go clockwise.
            var t = (k + 0.5f) * spacing
            val seg = floatArrayOf(s / 2, arc, s, arc, s, arc, s, arc, s / 2)
            var i = 0
            while (i < seg.size - 1 && t > seg[i]) { t -= seg[i]; i++ }
            var px: Float; var py: Float; var ox: Float; var oy: Float
            when (i) {
                0 -> { px = c + t; py = c - a; ox = 0f; oy = -1f }
                2 -> { px = c + a; py = c - a + r + t; ox = 1f; oy = 0f }
                4 -> { px = c + a - r - t; py = c + a; ox = 0f; oy = 1f }
                6 -> { px = c - a; py = c + a - r - t; ox = -1f; oy = 0f }
                8 -> { px = c - s / 2 + t; py = c - a; ox = 0f; oy = -1f }
                else -> {
                    // Corner arcs: top-right, bottom-right, bottom-left, top-left.
                    val corner = (i - 1) / 2
                    val (cx, cy) = when (corner) {
                        0 -> (c + a - r) to (c - a + r)
                        1 -> (c + a - r) to (c + a - r)
                        2 -> (c - a + r) to (c + a - r)
                        else -> (c - a + r) to (c - a + r)
                    }
                    val start = (-PI / 2 + corner * PI / 2).toFloat()
                    val ang = start + if (r > 0f) t / r else 0f
                    ox = cos(ang); oy = sin(ang)
                    px = cx + r * ox; py = cy + r * oy
                }
            }
            x[k] = px; y[k] = py; nx[k] = ox; ny[k] = oy
        }
        for (k in 0 until count) {
            fun straight(j: Int) = nx[k] * nx[j] + ny[k] * ny[j] > 0.999f
            turns[k] = !straight((k + 1) % count) || !straight((k + count - 1) % count)
        }
    }

    /**
     * The spectrum level for ring point [k]. [layout]: one loop (bass at the top, clockwise to
     * the treble), or mirrored left/right with the bass at the bottom (or, flipped, at the top).
     */
    override fun levelAt(k: Int, levels: FloatArray, layout: RingLayout): Float =
        levelAlong((k + 0.5f) / count, levels, layout) // 0 at the top centre, going clockwise

    override fun reachOut(k: Int): Float = maxLength

    fun matches(size: Float, coverSide: Float, cornerRadius: Float, gap: Float, count: Int) =
        this.size == size && this.coverSide == coverSide && this.cornerRadius == cornerRadius && this.gap == gap && this.count == count
}

/**
 * The live spectrum wrapped around the song's cover. Same visualizer as before (same analysis,
 * frame rate, style, strength and "before EQ" outline from the Look tab), drawn as a ring.
 *
 * @param coverFraction the cover's side as a share of this area's width.
 */
@Composable
fun CoverSpectrum(
    visual: LiveVisual,
    coverFraction: Float,
    coverCorner: Dp,
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
) {
    val cfg = LocalThemeConfig.current
    val pal = LocalPalette.current
    if (visual.fps <= 0) return
    Canvas(modifier.seenBy(visual).graphicsLayer()) {
        @Suppress("UNUSED_VARIABLE") val t = visual.tick // redraw on every new frame
        val f = visual.frame
        val side = min(size.width, size.height)
        val coverSide = size.width * coverFraction
        val corner = coverCorner.toPx()
        val gap = 8.dp.toPx()
        // At most 96 points: as many as can be told apart round a cover, and no more to draw.
        val count = RingLevels.points(f.post.size)
        val ring = visual.ring?.takeIf { it.matches(side, coverSide, corner, gap, count) }
            ?: CoverRing(side, coverSide, corner, gap, count).also { visual.ring = it }
        val alpha = cfg.spectrumOpacity * intensity
        val layout = cfg.ringLayout
        // The colour under the curve reaches in under the cover only where it can be seen through it.
        val through = cfg.coverOpacity < 0.995f || (cfg.coverBarsOpacity ?: 1f) < 0.995f
        if (cfg.showPreEqGhost && !visual.preMirrorsPost) {
            drawRing(
                ring, visual.ringLevels.of(f.pre), SpectrumStyle.CURVE, pal.text.copy(alpha = 0.25f * alpha), ghost = true,
                visual.ghostCurve, layout, visual.brushes, visual.area, through,
            )
        }
        drawRing(
            ring, visual.ringLevels.of(f.post), cfg.spectrumStyle, pal.accent.copy(alpha = alpha), ghost = false,
            visual.curve, layout, visual.brushes, visual.area, through,
        )
    }
}

/** Pieces each stretch of the line is drawn in where it goes round a corner. */
private const val CORNER_STEPS = 4

/**
 * Draws one spectrum around [ring] in the chosen style. [path], [brushes] and [area] are the caller's,
 * kept from frame to frame. [inside]: the curve's colour also fills the middle, under the cover.
 */
fun DrawScope.drawRing(
    ring: CoverRing,
    levels: FloatArray,
    style: SpectrumStyle,
    color: Color,
    ghost: Boolean,
    path: Path,
    layout: RingLayout,
    brushes: SpectrumBrushes,
    area: SpectrumArea,
    inside: Boolean = false,
) {
    if (levels.isEmpty() || levels.all { it < 0.01f }) return
    val c = Offset(size.width / 2, size.height / 2)
    val inner = ring.coverSide / 2 + ring.gap
    val outer = inner + ring.maxLength
    // Brightest at the cover, fading outwards.
    val edge = (inner / outer).coerceIn(0f, 1f)
    val radius = outer * 1.42f
    path.reset()
    if (ghost || style == SpectrumStyle.CURVE) {
        // A closed line, "level" away from the cover all the way round, over a band of colour that's
        // brightest at the cover (from just under its edge) and fades outwards.
        val n = ring.count
        val under = ring.gap + 2.dp.toPx()
        fun far(k: Int) = ring.levelAt(k, levels, layout) * ring.maxLength
        if (!ghost) area.start(2 * (n * CORNER_STEPS + 1))
        var startX = 0f; var startY = 0f; var startInX = 0f; var startInY = 0f; var startFar = 0f
        fun strength(far: Float) = 0.32f * (1f - far / (radius - inner)).coerceIn(0f, 1f)
        for (k in 0 until n) {
            val p = if (k == 0) n - 1 else k - 1
            val q = if (k == n - 1) 0 else k + 1
            val fp = far(p); val fk = far(k); val fq = far(q)
            // From halfway between neighbours to halfway: straight along the sides, bent round the corners.
            val steps = if (ring.turns[k]) CORNER_STEPS else 1
            for (s in 1..steps) {
                val t = s / steps.toFloat()
                val wp = (1 - t) * (1 - t) / 2; val wq = t * t / 2; val wk = 1f - wp - wq
                fun px(out: Float, op: Float, oq: Float) =
                    wp * (ring.x[p] + ring.nx[p] * op) + wk * (ring.x[k] + ring.nx[k] * out) + wq * (ring.x[q] + ring.nx[q] * oq)
                fun py(out: Float, op: Float, oq: Float) =
                    wp * (ring.y[p] + ring.ny[p] * op) + wk * (ring.y[k] + ring.ny[k] * out) + wq * (ring.y[q] + ring.ny[q] * oq)
                val x = px(fk, fp, fq); val y = py(fk, fp, fq)
                if (k == 0 && s == 1) path.moveTo(x, y) else path.lineTo(x, y)
                if (ghost) continue
                val ix = px(-under, -under, -under); val iy = py(-under, -under, -under)
                val f = wp * fp + wk * fk + wq * fq
                if (k == 0 && s == 1) { startX = x; startY = y; startInX = ix; startInY = iy; startFar = f }
                area.add(ix, iy, color, 0.32f)
                area.add(x, y, color, strength(f))
            }
        }
        path.close()
        if (!ghost) {
            area.add(startInX, startInY, color, 0.32f)
            area.add(startX, startY, color, strength(startFar))
            area.drawStrip(this)
            if (inside) {
                area.start(n + 2)
                area.add(c.x, c.y, color, 0.4f)
                for (i in 0..n) {
                    val k = if (i == n) 0 else i
                    area.add(ring.x[k] - ring.nx[k] * under, ring.y[k] - ring.ny[k] * under, color, 0.32f)
                }
                area.drawFan(this)
            }
        }
        drawPath(path, color, style = brushes.stroke(1.5.dp.toPx()))
        return
    }
    // Bars: one stroke per point, straight out from the cover. Mirror: centred on a ring halfway
    // out, so they pulse both ways.
    path.addOutlineStrokes(ring, levels, layout, mirror = style == SpectrumStyle.MIRROR)
    val width = (ring.spacing * 0.55f).coerceIn(1.5f, 6.dp.toPx())
    drawPath(path, brushes.ring(color, c, edge, radius), style = brushes.stroke(width, StrokeCap.Round))
}

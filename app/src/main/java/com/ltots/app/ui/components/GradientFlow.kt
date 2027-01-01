package com.ltots.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.ltots.app.data.ThemeConfig
import com.ltots.app.ui.TopFade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Gradient flow: light round the cover in the colours of its edges, like a TV's backlight on the
 * wall behind it. Every spot along each edge takes the average colour of the cover's outermost
 * [GradientFlow.DEPTH_PX] pixels there (going inwards), and shines outwards from that spot. On
 * AMOLED it melts into your own colour further out; on the other themes it fades into the
 * background.
 */
object GradientFlow {
    /** Spots along each side of the cover. */
    const val ZONES = 16
    /** How deep into the cover each spot's colour is measured, in the cover's own pixels. */
    const val DEPTH_PX = 10
    /** How far the light reaches beyond the cover, as a share of the cover's side. */
    const val REACH = 0.6f
    /** Size of the light map (it's drawn scaled up, smoothly). */
    private const val MAP = 96

    /** Average colours along the four edges, clockwise from the top-left corner. */
    class Edges(val top: IntArray, val right: IntArray, val bottom: IntArray, val left: IntArray)

    private fun toLinear(c: Int): Float { val v = c / 255f; return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f) }
    private fun toSrgb(l: Float): Int {
        val v = if (l <= 0.0031308f) l * 12.92f else 1.055f * l.pow(1f / 2.4f) - 0.055f
        return (v * 255f).roundToInt().coerceIn(0, 255)
    }

    /**
     * The edges' colours of [bmp]: for each of [ZONES] spots per side, the average (in linear
     * light, as the eye mixes colours) of the strip [DEPTH_PX] pixels deep under that spot.
     */
    fun edges(bmp: Bitmap): Edges {
        val src = if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp
        val w = src.width; val h = src.height
        val depth = DEPTH_PX.coerceAtMost(maxOf(1, minOf(w, h) / 8))
        val rows = IntArray(w * depth)
        val cols = IntArray(h * depth)
        fun zoneAvg(px: IntArray, stride: Int, lines: Int, from: Int, to: Int): Int {
            var r = 0f; var g = 0f; var b = 0f; var n = 0
            for (l in 0 until lines) for (i in from until to) {
                val p = px[l * stride + i]
                if ((p ushr 24) < 16) continue
                r += toLinear((p shr 16) and 0xFF); g += toLinear((p shr 8) and 0xFF); b += toLinear(p and 0xFF); n++
            }
            if (n == 0) return 0
            return (0xFF shl 24) or (toSrgb(r / n) shl 16) or (toSrgb(g / n) shl 8) or toSrgb(b / n)
        }
        fun side(px: IntArray, stride: Int) = IntArray(ZONES) { z ->
            val from = stride * z / ZONES
            val to = maxOf(from + 1, stride * (z + 1) / ZONES)
            zoneAvg(px, stride, depth, from, to)
        }
        // Top and bottom: rows straight from the bitmap. Left and right: columns, laid out as rows.
        src.getPixels(rows, 0, w, 0, 0, w, depth)
        val top = side(rows, w)
        src.getPixels(rows, 0, w, 0, h - depth, w, depth)
        val bottom = side(rows, w)
        val colBuf = IntArray(depth * h)
        fun columns(x0: Int): IntArray {
            src.getPixels(colBuf, 0, depth, x0, 0, depth, h)
            // colBuf is h rows of [depth]; transpose to [depth] rows of h.
            for (y in 0 until h) for (d in 0 until depth) cols[d * h + y] = colBuf[y * depth + d]
            return side(cols, h)
        }
        val left = columns(0)
        val right = columns(w - depth)
        if (src !== bmp) src.recycle()
        return Edges(top, right, bottom, left)
    }

    /**
     * The light round the cover as a small picture: the cover sits in the middle third-ish
     * (its side is 1 / (1 + 2·[REACH]) of the map), the light spreads out from its edges.
     * [into]: your colour to melt into (AMOLED), or null to fade out into the background.
     */
    fun lightMap(e: Edges, into: Int?): Bitmap {
        val n = MAP
        val a = n * REACH / (1 + 2 * REACH) // cover's top-left, in map pixels
        val b = n - a                         // cover's bottom-right
        val side = b - a
        val reach = a
        // Each side's spots, softened a little into their neighbours along the outline.
        val ring = (e.top.toList() + e.right.toList() + e.bottom.reversed() + e.left.reversed()).toIntArray()
        val soft = IntArray(ring.size) { i ->
            val p = ring[(i - 1 + ring.size) % ring.size]; val c = ring[i]; val q = ring[(i + 1) % ring.size]
            mix(mix(p, q, 0.5f), c, 0.5f)
        }
        // Colour at distance [u] (0..4·side) along the outline, clockwise from the top-left corner.
        fun along(u: Float): Int {
            val per = side / ZONES
            val f = (u / per - 0.5f).let { ((it % ring.size) + ring.size) % ring.size }
            val i = f.toInt() % ring.size
            return mix(soft[i], soft[(i + 1) % ring.size], f - f.toInt())
        }
        val out = IntArray(n * n)
        val accent = into
        for (y in 0 until n) for (x in 0 until n) {
            val px = x + 0.5f; val py = y + 0.5f
            var cx = px.coerceIn(a, b); var cy = py.coerceIn(a, b)
            val dx = px - cx; val dy = py - cy
            val t = (sqrt(dx * dx + dy * dy) / reach).coerceIn(0f, 1f)
            if (cx == px && cy == py) {
                // Under the cover: the nearest edge's light, so the map has no seam at the edge.
                val m = minOf(py - a, b - py, px - a, b - px)
                when (m) {
                    py - a -> cy = a
                    b - px -> cx = b
                    b - py -> cy = b
                    else -> cx = a
                }
            }
            // Where on the outline this light comes from.
            val u = when {
                cy <= a && cx < b -> cx - a                       // top, going right
                cx >= b && cy < b -> side + (cy - a)              // right, going down
                cy >= b && cx > a -> 2 * side + (b - cx)          // bottom, going left
                else -> 3 * side + (b - cy)                       // left, going up
            }
            val edge = along(u)
            val color: Int; val alpha: Float
            if (accent != null) {
                // AMOLED: the edge's colour near the cover, your colour further out, then black.
                color = mix(edge, accent, smoothstep(0.1f, 0.85f, t))
                alpha = 0.8f * (1f - smoothstep(0.45f, 1f, t))
            } else {
                color = edge
                alpha = 0.85f * (1f - t).pow(1.6f)
            }
            out[y * n + x] = (((alpha * 255f).roundToInt().coerceIn(0, 255)) shl 24) or (color and 0xFFFFFF)
        }
        return Bitmap.createBitmap(out, n, n, Bitmap.Config.ARGB_8888)
    }

    /**
     * The edges' colours as light. Dark doesn't shine: under a cover with black (or nearly black)
     * borders there was nothing to see at all. Those spots take the cover's own strongest colour
     * instead, and every spot is at least [MIN_LIGHT] bright; the rest stay as they are.
     */
    fun lit(e: Edges, strongest: Int, darkTheme: Boolean = true): Edges {
        val s = bright(strongest)
        fun spot(c: Int): Int {
            val v = maxOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF) / 255f
            return if (v >= MIN_LIGHT) c else mix(s, bright(c), smoothstep(0.1f, MIN_LIGHT, v))
        }
        fun side(a: IntArray) = IntArray(a.size) { spot(a[it]) }
        val bottom = side(e.bottom); val left = side(e.left); val right = side(e.right)
        // The song's title is written on the light under the cover: white on white couldn't be read.
        if (darkTheme) {
            for (i in bottom.indices) bottom[i] = readable(bottom[i])
            for (s2 in listOf(left, right)) for (i in s2.indices) s2[i] = mix(s2[i], readable(s2[i]), smoothstep(0.45f, 1f, (i + 1f) / s2.size))
        }
        return Edges(side(e.top), right, bottom, left)
    }

    /** How bright the eye takes a colour to be, 0..1. */
    internal fun luma(c: Int): Float = (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f

    /** The same colour, no brighter than white text can be read on. */
    private fun readable(c: Int): Int {
        val l = luma(c)
        if (l <= MAX_UNDER_TEXT) return c
        val k = MAX_UNDER_TEXT / l
        fun ch(s: Int) = (((c shr s) and 0xFF) * k).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** (The light is at most 85 % opaque over the page, so what's seen is darker still.) */
    internal const val MAX_UNDER_TEXT = 0.5f

    /** The same colour, at least [MIN_LIGHT] bright (black: a soft grey). */
    private fun bright(c: Int): Int {
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        val v = maxOf(r, g, b)
        val want = (MIN_LIGHT * 255f).roundToInt()
        if (v >= want) return c or (0xFF shl 24)
        if (v < 8) return (0xFF shl 24) or (want shl 16) or (want shl 8) or want
        val k = want.toFloat() / v
        fun ch(x: Int) = (x * k).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /** The cover's strongest colour: the average of all of it, where colourful and bright parts count most. */
    fun strongest(bmp: Bitmap): Int {
        val n = 32
        val small = Bitmap.createScaledBitmap(if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp, n, n, true)
        val px = IntArray(n * n)
        small.getPixels(px, 0, n, 0, 0, n, n)
        var r = 0f; var g = 0f; var b = 0f; var w = 0f
        for (p in px) {
            val pr = (p shr 16) and 0xFF; val pg = (p shr 8) and 0xFF; val pb = p and 0xFF
            val hi = maxOf(pr, pg, pb); val lo = minOf(pr, pg, pb)
            val k = 0.02f + (hi - lo) / 255f * (hi / 255f)
            r += toLinear(pr) * k; g += toLinear(pg) * k; b += toLinear(pb) * k; w += k
        }
        return (0xFF shl 24) or (toSrgb(r / w) shl 16) or (toSrgb(g / w) shl 8) or toSrgb(b / w)
    }

    /** How bright the light is at least, of 1. */
    private const val MIN_LIGHT = 0.45f

    /**
     * Where the light ends below a cover that ends at [coverBottom], on a page [page] high: with
     * [reachDown] 1 as far as on its other sides ([reach]), with [MAX_DOWN] past the bottom of the
     * page, so that there's still light to see at the very bottom.
     */
    fun lightBottom(coverBottom: Float, reach: Float, page: Float, reachDown: Float): Float {
        val k = ((reachDown - 1f) / (MAX_DOWN - 1f)).coerceIn(0f, 1f)
        val far = maxOf(reach, (page - coverBottom) * 1.5f)
        return coverBottom + reach + (far - reach) * k
    }

    /** "Light reaches down" at its furthest. */
    const val MAX_DOWN = 4f

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun mix(c0: Int, c1: Int, t: Float): Int {
        fun ch(s: Int) = (((c0 shr s) and 0xFF) * (1 - t) + ((c1 shr s) and 0xFF) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/**
 * Draws the Gradient flow light for [artwork] round its cover, over the whole page (this fills it).
 * [into]: your colour on AMOLED, else null.
 *
 * The light stays where it is on the screen while the page scrolls over it: [cover] says where the cover
 * is on the page when that isn't scrolled (null: not known yet), read while drawing. [reachDown]: how
 * far it reaches below the cover (see [GradientFlow.lightBottom]). [scale]: the cover's size right now (it
 * moves with the beat), read while drawing too. On the Playing tab the light also fades into black
 * at the top of the screen ([TopFade]).
 *
 * Fading it while drawing would take a layer of its own as big as the light, for the graphics chip to
 * fill and blend again in every frame. So light and fade are painted into one small picture, once
 * per cover, and only that is drawn: moving with the beat, it's drawn a little bigger or smaller. Scrolling
 * paints nothing again. The fade over the whole page (TopFadeOverlay) is the one that stays exactly still.
 */
@Composable
fun GradientFlowLight(
    artwork: Bitmap?,
    cover: () -> Rect?,
    into: Int?,
    modifier: Modifier = Modifier,
    reachDown: Float = 1f,
    topFade: Boolean = true,
    scale: () -> Float = { 1f },
) {
    val dark = com.ltots.app.ui.theme.LocalPalette.current.dark
    val map by produceState<Bitmap?>(null, artwork, into, dark) {
        value = if (artwork == null) null else withContext(Dispatchers.Default) {
            runCatching {
                GradientFlow.lightMap(GradientFlow.lit(GradientFlow.edges(artwork), GradientFlow.strongest(artwork), dark), into)
            }.getOrNull()
        }
    }
    val img = androidx.compose.runtime.remember(map) { map?.asImageBitmap() } ?: return
    val cfg = com.ltots.app.ui.theme.LocalThemeConfig.current
    val fade = cfg.takeIf { topFade && TopFade.on(it) }
    // The map row at the cover's bottom edge: everything below it is stretched to reach down.
    val n = img.height
    val splitRow = (n * (1 + GradientFlow.REACH) / (1 + 2 * GradientFlow.REACH)).roundToInt().coerceIn(1, n - 1)
    val art = androidx.compose.runtime.remember(img) { GlowArt(img) }
    // Its own layer: the beat redraws this, never the page around it.
    Canvas(modifier.graphicsLayer()) {
        val at = cover() ?: return@Canvas
        val reach = at.width * GradientFlow.REACH
        val light = Rect(
            at.left - reach, at.top - reach, at.right + reach,
            GradientFlow.lightBottom(at.bottom, reach, size.height, reachDown),
        )
        val pic = art.painted(splitRow, light, at.bottom, fade, size.height)
        // Bigger and smaller round the middle of the cover.
        val s = scale()
        drawImage(
            pic, srcOffset = IntOffset.Zero, srcSize = IntSize(pic.width, pic.height),
            dstOffset = IntOffset((at.center.x + (light.left - at.center.x) * s).roundToInt(), (at.center.y + (light.top - at.center.y) * s).roundToInt()),
            dstSize = IntSize((pic.width / GlowArt.SCALE * s).roundToInt(), (pic.height / GlowArt.SCALE * s).roundToInt()),
            filterQuality = FilterQuality.Low,
        )
    }
}

/**
 * The light in [img] over the area [light] (its rows from [splitRow] down start at [coverBottom] and
 * are stretched to the area's end), [k] times as big and seen from the area's corner.
 */
private fun DrawScope.glow(img: ImageBitmap, splitRow: Int, light: Rect, coverBottom: Float, k: Float) {
    val y1 = ((coverBottom - light.top) * k).roundToInt()
    val y2 = (light.height * k).roundToInt()
    val w = (light.width * k).roundToInt()
    // Above and beside the cover, and under it, as is.
    drawImage(
        img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, splitRow),
        dstOffset = IntOffset.Zero, dstSize = IntSize(w, y1), filterQuality = FilterQuality.High,
    )
    // Below the cover, stretched to reach further down.
    drawImage(
        img, srcOffset = IntOffset(0, splitRow), srcSize = IntSize(img.width, img.height - splitRow),
        dstOffset = IntOffset(0, y1), dstSize = IntSize(w, y2 - y1), filterQuality = FilterQuality.High,
    )
}

/** One song's light, kept between frames. */
internal class GlowArt(private val img: ImageBitmap) {
    private var light = Rect.Zero
    private var screenHeight = 0f
    private var fade: Triple<Float, Float, Float>? = null
    private var picture: ImageBitmap? = null
    /** How many times it was painted (tests). */
    internal var paintings = 0
        private set

    /** The light with the fade (if any) already in it, at [SCALE] of its size (it's all soft: that's plenty). */
    fun painted(splitRow: Int, light: Rect, coverBottom: Float, cfg: ThemeConfig?, screenHeight: Float): ImageBitmap {
        val fade = cfg?.let { Triple(it.topFadeStart, it.topFadeLength, it.topFadeDarkness) }
        picture?.let { if (light == this.light && screenHeight == this.screenHeight && fade == this.fade) return it }
        val w = (light.width * SCALE).roundToInt().coerceAtLeast(1)
        val h = (light.height * SCALE).roundToInt().coerceAtLeast(1)
        val out = ImageBitmap(w, h)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(out), Size(w.toFloat(), h.toFloat())) {
            glow(img, splitRow, light, coverBottom, SCALE)
            if (cfg != null) drawRect(TopFade.mask(cfg, -light.top * SCALE, screenHeight * SCALE), blendMode = BlendMode.DstIn)
        }
        this.light = light; this.screenHeight = screenHeight; this.fade = fade
        picture = out
        paintings++
        return out
    }

    companion object {
        const val SCALE = 1f / 6f
    }
}

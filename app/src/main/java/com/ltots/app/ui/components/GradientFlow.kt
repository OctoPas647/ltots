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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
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
 * Draws the Gradient flow light for [artwork] round a cover of side [coverFraction] of this
 * area's width, centred in it (the light reaches past the area's edges). [into]: your colour on
 * AMOLED, else null.
 *
 * [reachDown]: how far the light reaches below the cover compared with its other sides (the part
 * of the light under the cover is stretched downwards). [scale]: the cover's size right now (it
 * moves with the beat), read while drawing. On the Playing tab the light also fades into black
 * at the top of the screen ([TopFade]).
 *
 * Fading it while drawing would take a layer of its own as big as the light, for the graphics chip to
 * fill and blend again in every frame. So light and fade are painted into one small picture, once
 * per cover (and again where the page comes to rest after scrolling), and only that is drawn: moving
 * with the beat, it's drawn a little bigger or smaller. The fade over the whole page
 * (TopFadeOverlay) is the one that stays exactly still.
 */
@Composable
fun GradientFlowLight(
    artwork: Bitmap?,
    coverFraction: Float,
    into: Int?,
    modifier: Modifier = Modifier,
    reachDown: Float = 1f,
    scale: () -> Float = { 1f },
) {
    val map by produceState<Bitmap?>(null, artwork, into) {
        value = if (artwork == null) null else withContext(Dispatchers.Default) {
            runCatching { GradientFlow.lightMap(GradientFlow.edges(artwork), into) }.getOrNull()
        }
    }
    val img = androidx.compose.runtime.remember(map) { map?.asImageBitmap() } ?: return
    val cfg = com.ltots.app.ui.theme.LocalThemeConfig.current
    val fade = com.ltots.app.ui.TopFade.on(cfg)
    val screenHeight = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toFloat()
    // The map row at the cover's bottom edge: everything below it is stretched by [reachDown].
    val n = img.height
    val art = androidx.compose.runtime.remember(img) { GlowArt(img) }
    // Where this area is on the screen (it scrolls with the page), and where it was when the page last
    // stood still: that's what the fade is painted for. Only the second is read while drawing.
    val windowY = androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }
    val restY = androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }
    if (fade) androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { windowY.floatValue }.collectLatest { y -> delay(STILL_AFTER_MS); restY.floatValue = y }
    }
    val splitRow = (n * (1 + GradientFlow.REACH) / (1 + 2 * GradientFlow.REACH)).roundToInt().coerceIn(1, n - 1)
    Canvas(
        modifier
            .then(
                if (fade) Modifier.onGloballyPositioned {
                    val y = it.positionInWindow().y
                    windowY.floatValue = y
                    if (restY.floatValue.isNaN()) restY.floatValue = y
                } else Modifier
            )
            // Its own layer: the beat redraws this, never the page around it.
            .graphicsLayer(),
    ) {
        val s = scale()
        fun lightFor(cover: Float): Rect {
            val reach = cover * GradientFlow.REACH
            return Rect(
                center.x - cover / 2 - reach, center.y - cover / 2 - reach,
                center.x + cover / 2 + reach, center.y + cover / 2 + reach * reachDown.coerceAtLeast(1f),
            )
        }
        val cover = size.width * coverFraction
        if (!fade) { glow(img, splitRow, lightFor(cover * s), center.y + cover * s / 2, 1f, Offset.Zero); return@Canvas }
        val screen = if (screenHeight > 0f) screenHeight else size.height * 2f
        val top = restY.floatValue.let { if (it.isNaN()) 0f else -it }
        val pic = art.faded(splitRow, lightFor(cover), center.y + cover / 2, cfg, top, screen)
        val now = lightFor(cover * s)
        drawImage(
            pic, srcOffset = IntOffset.Zero, srcSize = IntSize(pic.width, pic.height),
            dstOffset = IntOffset(now.left.roundToInt(), now.top.roundToInt()),
            dstSize = IntSize((pic.width / GlowArt.SCALE * s).roundToInt(), (pic.height / GlowArt.SCALE * s).roundToInt()),
            filterQuality = FilterQuality.Low,
        )
    }
}

/** The page counts as standing still after this long without moving. */
private const val STILL_AFTER_MS = 150L

/**
 * The light in [img] over the area [light] (its rows from [splitRow] down start at [coverBottom] and
 * are stretched to the area's end), [k] times as big and seen from [origin].
 */
private fun DrawScope.glow(img: ImageBitmap, splitRow: Int, light: Rect, coverBottom: Float, k: Float, origin: Offset) {
    val x = ((light.left - origin.x) * k).roundToInt()
    val y0 = ((light.top - origin.y) * k).roundToInt()
    val y1 = ((coverBottom - origin.y) * k).roundToInt()
    val y2 = ((light.bottom - origin.y) * k).roundToInt()
    val w = (light.width * k).roundToInt()
    // Above and beside the cover, and under it, as is.
    drawImage(
        img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, splitRow),
        dstOffset = IntOffset(x, y0), dstSize = IntSize(w, y1 - y0), filterQuality = FilterQuality.High,
    )
    // Below the cover, stretched to reach further down.
    drawImage(
        img, srcOffset = IntOffset(0, splitRow), srcSize = IntSize(img.width, img.height - splitRow),
        dstOffset = IntOffset(x, y1), dstSize = IntSize(w, y2 - y1), filterQuality = FilterQuality.High,
    )
}

/** One song's light, kept between frames. */
private class GlowArt(private val img: ImageBitmap) {
    private var light = Rect.Zero
    private var screenTop = 0f
    private var screenHeight = 0f
    private var start = 0f
    private var length = 0f
    private var darkness = 0f
    private var picture: ImageBitmap? = null

    /** The light with the fade already in it, at [SCALE] of its size (it's all soft: that's plenty). */
    fun faded(splitRow: Int, light: Rect, coverBottom: Float, cfg: ThemeConfig, screenTop: Float, screenHeight: Float): ImageBitmap {
        picture?.let {
            if (light == this.light && screenTop == this.screenTop && screenHeight == this.screenHeight &&
                cfg.topFadeStart == start && cfg.topFadeLength == length && cfg.topFadeDarkness == darkness) return it
        }
        val w = (light.width * SCALE).roundToInt().coerceAtLeast(1)
        val h = (light.height * SCALE).roundToInt().coerceAtLeast(1)
        val out = ImageBitmap(w, h)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(out), Size(w.toFloat(), h.toFloat())) {
            glow(img, splitRow, light, coverBottom, SCALE, light.topLeft)
            drawRect(TopFade.mask(cfg, (screenTop - light.top) * SCALE, screenHeight * SCALE), blendMode = BlendMode.DstIn)
        }
        this.light = light; this.screenTop = screenTop; this.screenHeight = screenHeight
        start = cfg.topFadeStart; length = cfg.topFadeLength; darkness = cfg.topFadeDarkness
        picture = out
        return out
    }

    companion object {
        const val SCALE = 1f / 6f
    }
}

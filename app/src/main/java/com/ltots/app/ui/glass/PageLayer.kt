package com.ltots.app.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.ltots.app.data.Effects
import com.ltots.app.ui.LocalEffects
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.LocalThemeConfig

/**
 * A page kept as a layer, for glass over it to blur and bend. The page is drawn into the layer once and the
 * layer is what's shown. (The glass library's own one draws everything twice, once for the screen and once for
 * the glass: with a list scrolling under it, that's the whole list twice a frame.)
 */
@Stable
class PageLayer internal constructor(internal val layer: GraphicsLayer) : Backdrop {
    internal var place: LayoutCoordinates? = null
    override val isCoordinatesDependent: Boolean get() = true

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        val from = place?.takeIf { it.isAttached } ?: return
        val to = coordinates?.takeIf { it.isAttached } ?: return
        val at = runCatching { from.localPositionOf(to, Offset.Zero) }.getOrElse { to.positionInWindow() - from.positionInWindow() }
        translate(-at.x, -at.y) { drawLayer(layer) }
    }
}

@Composable
fun rememberPageLayer(): PageLayer { val l = rememberGraphicsLayer(); return remember(l) { PageLayer(l) } }

/** Draws the content into [page], and shows it from there. */
fun Modifier.pageLayer(page: PageLayer): Modifier = this
    .onGloballyPositioned { page.place = it }
    .drawWithContent {
        page.layer.record { this@drawWithContent.drawContent() }
        drawLayer(page.layer)
    }

/** How far below [TopBlur]'s full blur the page is sharp again. */
val TOP_BLUR_FADE = 44.dp

/** Where the full blur ends for a top that ends at [end], a page scrolled down by [scrolled] px: at rest the page's first things are as sharp as the others. */
fun Density.blurEdge(end: Float, scrolled: Float): Float = end - 12.dp.toPx() - (TOP_BLUR_FADE.toPx() - 12.dp.toPx() - scrolled).coerceAtLeast(0f)

/** Whether what's under the top of a page is blurred: as strongly as Look › Glass › Blur says, and only with Smoothness on Full. */
@Composable
fun topBlurs(): Boolean = LocalEffects.current == Effects.FULL && LocalThemeConfig.current.blurDp >= 1f

/**
 * The top of a page as frosted glass without an edge: [page] blurs more and more towards [edge] (px from the top; read
 * while drawing), with the Blur and Frost the user set for the glass. [height]: the furthest down [edge] goes.
 *
 * It's laid over the page as it is, background and all, and is see-through only where it ends: so the page under it is drawn
 * once, whatever it's made of.
 * Without blur (Smoothness, or Blur at 0) the page fades into its background there instead; so it does with [page] null,
 * for pages made of glass panels: to blur those, each would have to be made again for every frame (Look scrolled half as fast).
 */
@Composable
fun TopBlur(page: PageLayer?, height: Dp, edge: Density.() -> Float) {
    val cfg = LocalThemeConfig.current
    val tint = LocalPalette.current.glassTint.copy(alpha = cfg.glassTint.coerceIn(0f, 0.9f))
    if (page == null || !topBlurs()) { Background(height, edge); return }
    // A light blur first, and the full one over it from a little further up.
    Strip(page, height, cfg.blurDp * 0.28f, null, 0.4f, 1f, edge)
    Strip(page, height, cfg.blurDp, tint, 0f, 0.65f, edge)
}

/** The app's background laid over the top of the page: what scrolls up there goes into it. */
@Composable
private fun Background(height: Dp, edge: Density.() -> Float) {
    val cfg = LocalThemeConfig.current
    val base = pageBase(cfg.pureBlack, LocalPalette.current.dark)
    val behind = LocalBackdrop.current.takeIf { !cfg.pureBlack }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val size = Modifier.fillMaxWidth().height(height + TOP_BLUR_FADE)
    fun DrawScope.ends() = (edge() + TOP_BLUR_FADE.toPx() * 0.3f).let { it to it + TOP_BLUR_FADE.toPx() * 0.7f }
    // On black it's just black, with nothing to blend.
    if (behind == null) Box(size.drawBehind { val (a, b) = ends(); drawRect(Brush.verticalGradient(listOf(base, base.copy(alpha = 0f)), startY = a, endY = b)) })
    else Box(
        size.onGloballyPositioned { place[0] = it }.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen; clip = true }.drawBehind {
            drawRect(base)
            with(behind) { drawBackdrop(this@drawBehind, place[0], null) }
            val (a, b) = ends()
            drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = a, endY = b), blendMode = BlendMode.DstIn)
        },
    )
}

/** [page] under a blur of [blurDp]: all of it [from] (a share of [TOP_BLUR_FADE] below [edge]) upwards, none of it below [to]. */
@Composable
private fun Strip(page: PageLayer, height: Dp, blurDp: Float, tint: Color?, from: Float, to: Float, edge: Density.() -> Float) {
    val cfg = LocalThemeConfig.current
    val base = pageBase(cfg.pureBlack, LocalPalette.current.dark)
    val behind = LocalBackdrop.current.takeIf { !cfg.pureBlack }
    val source: Backdrop = if (behind != null) rememberCombinedBackdrop(behind, page) else page
    Box(
        Modifier.fillMaxWidth().height(height + TOP_BLUR_FADE)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val full = edge(); val fade = TOP_BLUR_FADE.toPx()
                drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = full + fade * from, endY = full + fade * to), blendMode = BlendMode.DstIn)
            }
            .drawPlainBackdrop(
                backdrop = source, shape = { RectangleShape },
                // (No stronger colours, as the bars have: the background would change colour where the strip ends.)
                effects = { blur(blurDp.dp.toPx()) },
                onDrawBackdrop = { draw -> drawRect(base); draw() },
                onDrawSurface = { if (tint != null) drawRect(tint) },
            ),
    )
}

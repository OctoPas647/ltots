package com.ltots.app.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The very top of the screen, for a page that draws there with the status bar hidden: where the
 * camera is, and how round the screen's top corners are. All in dp, in the page's own coordinates
 * (LToTS always lays out behind the camera, from the screen's top-left corner; on a screen with curved sides
 * from where its flat part begins).
 */
@Immutable
data class TopArea(
    /** The camera cutout at the top (punch hole or notch); null when there's none. */
    val cutoutLeft: Dp = 0.dp,
    val cutoutRight: Dp = 0.dp,
    val cutoutBottom: Dp = 0.dp,
    val hasCutout: Boolean = false,
    /** Radius of the screen's rounded top corners (0 for square ones). */
    val cornerRadius: Dp = 0.dp,
) {
    /** How far down the middle of the camera is: a hole is as high as it's wide; a notch hangs from the edge. */
    val cutoutMiddle: Dp get() = cutoutBottom - minOf(cutoutRight - cutoutLeft, cutoutBottom) / 2f

    /**
     * Where a row of four buttons, [height] tall, goes at the very top of a screen [screen] wide, as level with the
     * camera as the screen's corners allow:
     *  - camera in the middle (most phones): two on each side,
     *  - in the left or right corner: all four beside it,
     *  - somewhere in between: one and three,
     *  - a wide notch, or no room: all four right below it,
     *  - no camera: right at the top.
     * [pad]: how far in from the sides. None is narrower than [least].
     */
    fun buttonRow(screen: Dp, height: Dp, pad: Dp = 18.dp, gap: Dp = 6.dp, clear: Dp = 10.dp, least: Dp = 58.dp): ButtonRow {
        fun room(n: Int) = if (n == 0) 0.dp else least * n + gap * (n - 1)
        val left = cutoutLeft - clear - pad
        val right = screen - pad - cutoutRight - clear
        val split = if (!hasCutout) null else listOf(2 to 2, 0 to 4, 4 to 0, 1 to 3, 3 to 1).firstOrNull { (l, r) -> (l == 0 || left >= room(l)) && (r == 0 || right >= room(r)) }
        // (As far down as the screen's round corner asks for, for something this far in from the side; the camera is seen to here.)
        fun corners(x: Dp) = copy(hasCutout = false).minTop(x, least, height / 2)
        if (split == null) return ButtonRow(if (hasCutout) maxOf(corners(pad), cutoutBottom + 4.dp) else corners(pad), listOf(ButtonRow.Part(pad, screen - pad * 2, 4)))
        val parts = listOfNotNull(
            ButtonRow.Part(pad, left, split.first).takeIf { split.first > 0 },
            ButtonRow.Part(cutoutRight + clear, right, split.second).takeIf { split.second > 0 },
        )
        val side = minOf(parts.first().x, screen - parts.last().x - parts.last().width)
        return ButtonRow(maxOf(corners(side), cutoutMiddle - height / 2), parts)
    }

    /** True when the camera lies over the horizontal span [from]..[to]. */
    fun cutoutOver(from: Dp, to: Dp): Boolean = hasCutout && cutoutLeft < to && cutoutRight > from

    /**
     * The highest an element can sit: [x] from the nearer side edge, [width] wide, with corners
     * of [corner] radius. It stays [gap] clear of the top, inside the screen's rounded corner,
     * and below the camera if the camera is right above it.
     */
    fun minTop(x: Dp, width: Dp, corner: Dp, gap: Dp = 6.dp, fromRight: Boolean = false, screenWidth: Dp = 0.dp): Dp {
        var y = gap.value
        val r = cornerRadius.value
        if (r > 0f) {
            // The element's own corner, as a circle: it has to fit inside the screen's corner
            // circle, with a little margin.
            val c = corner.value.coerceAtMost(width.value / 2f)
            val cx = x.value + c
            val allowed = r - c - 2f
            if (cx < r) {
                val dx = r - cx
                y = if (allowed > dx) max(y, r - sqrt(allowed * allowed - dx * dx) - c) else max(y, r)
            }
        }
        val left = if (fromRight) screenWidth - x - width else x
        if (cutoutOver(left, left + width)) y = max(y, cutoutBottom.value + 4f)
        return y.dp
    }
}

/** A row of buttons at [top], in parts beside the camera: each [Part.count] buttons from [Part.x] on, [Part.width] wide together. */
@Immutable
data class ButtonRow(val top: Dp, val parts: List<Part>) {
    @Immutable
    data class Part(val x: Dp, val width: Dp, val count: Int)
}

/** The camera and the screen's corners, read from the window (updates when they change). */
@Composable
fun rememberTopArea(): TopArea {
    val view = LocalView.current
    val density = LocalDensity.current
    // Read so the area is worked out again whenever the cutout changes (rotation, folding).
    val cutTop = WindowInsets.displayCutout.getTop(density)
    val side = WindowInsets.displayCutout.getLeft(density, androidx.compose.ui.platform.LocalLayoutDirection.current)
    val conf = LocalConfiguration.current
    return remember(view, cutTop, side, conf.orientation, conf.screenWidthDp, density) {
        val insets = runCatching { view.rootWindowInsets }.getOrNull() ?: return@remember TopArea()
        fun dp(px: Int) = (px / density.density).dp
        // The cutout touching the top edge (a notch or punch hole), not one on a side.
        val cut = insets.displayCutout?.boundingRects.orEmpty()
            .filter { it.top < view.height / 8 && it.width() < view.width * 0.6f && it.height() > 0 }
            .minByOrNull { it.top }
        val corner = runCatching {
            insets.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius
        }.getOrNull() ?: 0
        TopArea(
            cutoutLeft = dp((cut?.left ?: side) - side), cutoutRight = dp((cut?.right ?: side) - side), cutoutBottom = dp(cut?.bottom ?: 0),
            hasCutout = cut != null, cornerRadius = dp(corner),
        )
    }
}

package com.ltots.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.ltots.app.ui.glass.pageBase
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.LocalThemeConfig

/** What a button that floats over a page is made of: clearly lighter than the page (on light themes: white), whatever passes under it. */
@Composable
fun floatingFill(glass: Boolean = true): Color {
    val cfg = LocalThemeConfig.current
    val pal = LocalPalette.current
    val page = pageBase(cfg.pureBlack, pal.dark)
    return (if (pal.dark) lerp(page, pal.text, 0.31f) else lerp(page, Color.White, 0.9f)).copy(alpha = if (glass) 0.82f else 1f)
}

/** The edge of such a button; Look › Glass › Rim light makes it brighter. */
@Composable
fun floatingEdge(): Color = LocalPalette.current.text.copy(alpha = 0.20f + 0.22f * LocalThemeConfig.current.rimLight.coerceIn(0f, 1f))

/**
 * One thing floating over a page by itself. The page under it is blurred already (TopBlur), so it's only a
 * see-through surface with an edge: a blur of its own for each button cost as much as the whole list.
 */
@Composable
fun Floating(glass: Boolean, shape: Shape, modifier: Modifier = Modifier, fill: Color? = null, content: @Composable () -> Unit) {
    Box(
        modifier.clip(shape).background(fill ?: floatingFill(glass))
            .border(1.dp, if (fill != null) LocalPalette.current.text.copy(alpha = 0.28f) else floatingEdge(), shape),
    ) { content() }
}

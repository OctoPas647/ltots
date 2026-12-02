package com.ltots.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Profile › Performance › FPS counter on screen: a small label at the top showing the frames per
 * second LToTS delivers right now, against the screen's refresh rate ("118 / 120 fps"), or
 * "idle" while nothing moves. It updates twice a second and only redraws when the number
 * changes, so it barely adds frames of its own. Shown only when switched on.
 */
@Composable
fun PerfOverlay(modifier: Modifier = Modifier) {
    val on by PerfLog.overlay.collectAsState()
    if (!on) return
    var text by remember { mutableStateOf("idle") }
    var warn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            val live = PerfLog.liveNow()
            text = if (live == null) "idle" else "${live.first} / ${live.second} fps"
            warn = live != null && live.second > 0 && live.first < live.second * 0.85
            delay(500)
        }
    }
    Text(
        text,
        modifier
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(top = 4.dp)
            .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        color = if (warn) Color(0xFFFFB74D) else Color.White,
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
    )
}

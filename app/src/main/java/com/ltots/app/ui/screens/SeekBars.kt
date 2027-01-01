package com.ltots.app.ui.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.SpectrumIndex
import com.ltots.app.audio.Wave
import com.ltots.app.audio.WaveIndex
import com.ltots.app.ui.FrameGrid
import com.ltots.app.ui.PlayerUi
import com.ltots.app.ui.ScreenRest
import com.ltots.app.ui.WhileOnScreen
import com.ltots.app.ui.components.formatTime
import com.ltots.app.ui.theme.LocalPalette
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs

// The seek bars of the Playing page's other styles (Look › Playing page): Bold and Wave.

/**
 * Where a song is, for a bar that's drawn: [at] is only read while drawing, so as the song plays nothing is
 * built again, and it moves a pixel at a time ([glideStepMs]). It stands still while nothing plays, while
 * LToTS rests, and off screen, like the usual bar ([GlidingSeekBar]).
 */
internal class SeekState {
    internal val glide = mutableFloatStateOf(-1f)
    internal val px = mutableIntStateOf(0)
    /** Under a finger: where that is. */
    internal var held by mutableStateOf<Float?>(null)
    internal var polled: () -> Float = { 0f }
    fun at(): Float = held ?: glide.floatValue.takeIf { it >= 0f } ?: polled()
}

@Composable
private fun rememberSeek(player: PlayerUi, active: Boolean): SeekState {
    val resting by ScreenRest.resting.collectAsStateWithLifecycle()
    val dur = player.durationMs.coerceAtLeast(1)
    val s = remember { SeekState() }
    s.polled = { (player.positionMs.toFloat() / player.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f) }
    val gliding = player.isPlaying && !resting && active
    WhileOnScreen(gliding, dur) {
        if (!gliding) return@WhileOnScreen
        try {
            while (true) {
                val pixels = s.px.intValue.coerceAtLeast(1)
                player.controller?.currentPosition?.let { s.glide.floatValue = glideFraction(it, dur, pixels) }
                FrameGrid.await(FrameGrid.nextStep(System.nanoTime(), glideStepMs(dur, pixels)))
            }
        } finally {
            s.glide.floatValue = -1f
        }
    }
    return s
}

/** Tap anywhere on the bar, or drag along it; the song jumps when the finger lifts. */
@Composable
private fun Modifier.seekable(player: PlayerUi, s: SeekState): Modifier {
    val dur by rememberUpdatedState(player.durationMs)
    fun go(f: Float) {
        val ms = (f * dur).toLong()
        if (s.glide.floatValue >= 0f) s.glide.floatValue = f
        player.positionMs = ms
        player.controller?.seekTo(ms)
    }
    return this
        .onSizeChanged { s.px.intValue = it.width }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                fun at(x: Float) = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                // (Up or down: the page scrolls, the song stays where it is.)
                val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume(); s.held = at(c.position.x) }
                if (drag == null) {
                    val last = currentEvent.changes.firstOrNull { it.id == down.id }
                    if (last != null && !last.isConsumed && !last.pressed && abs(last.position.y - down.position.y) < viewConfiguration.touchSlop) go(at(last.position.x))
                    return@awaitEachGesture
                }
                val done = horizontalDrag(drag.id) { c -> s.held = at(c.position.x); c.consume() }
                s.held?.let { if (done) go(it) }
                s.held = null
            }
        }
        .semantics {
            contentDescription = "Position in the song"
            progressBarRangeInfo = ProgressBarRangeInfo((player.positionMs / 1000 * 1000f / dur.coerceAtLeast(1)).coerceIn(0f, 1f), 0f..1f)
            setProgress { f -> go(f.coerceIn(0f, 1f)); true }
        }
}

/** The seconds played, as they change (or under the finger). */
@Composable
private fun played(player: PlayerUi, s: SeekState): String {
    val t by remember(player) { derivedStateOf { (s.held?.let { (it * player.durationMs).toLong() } ?: player.positionMs) / 1000 } }
    return formatTime(t * 1000)
}

/**
 * Bold: one tall bar that fills up, with the times inside. They're written twice, in the colour that reads
 * on the bar and in the one that reads on the fill, and the fill's edge decides which is seen.
 */
@Composable
internal fun BoldSeekBar(player: PlayerUi, active: Boolean) {
    val pal = LocalPalette.current
    val s = rememberSeek(player, active)
    val now = played(player, s)
    val end = formatTime(player.durationMs)
    Box(
        Modifier.fillMaxWidth().padding(top = 14.dp).height(48.dp).seekable(player, s), contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(20.dp)).drawBehind { drawRect(pal.text.copy(alpha = 0.14f)) }) {
            Times(now, end, pal.text)
            val fill = pal.accent
            Box(
                Modifier.fillMaxSize().graphicsLayer().drawWithContent {
                    clipRect(right = size.width * s.at()) { drawRect(fill); this@drawWithContent.drawContent() }
                },
            ) { Times(now, end, pal.onAccent) }
        }
    }
}

@Composable
private fun Times(now: String, end: String, color: Color) = Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(now, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    Spacer(Modifier.weight(1f))
    Text(end, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
}

internal const val WAVE_BARS = 56

/** How loud each of [n] equal parts of the song is, 0..1, the loudest 1. */
internal fun waveBars(w: Wave, n: Int = WAVE_BARS): FloatArray {
    val out = FloatArray(n)
    if (w.columns == 0) return out
    for (i in 0 until n) {
        val from = (i.toLong() * w.columns / n).toInt()
        val to = maxOf(from + 1, ((i + 1).toLong() * w.columns / n).toInt()).coerceAtMost(w.columns)
        var sum = 0f
        for (c in from until to) sum += (w.hi[c] - w.lo[c]) / 2f
        out[i] = if (to > from) sum / (to - from) else 0f
    }
    val top = out.max()
    if (top > 0f) for (i in out.indices) out[i] /= top
    return out
}

/**
 * Wave: the song's own shape is the bar. It's worked out once per song (and kept), only while this is on
 * screen; until then, and for songs that aren't on the phone, the bars are all the same.
 */
@Composable
internal fun WaveSeekBar(player: PlayerUi, active: Boolean) {
    val pal = LocalPalette.current
    val context = LocalContext.current
    val s = rememberSeek(player, active)
    val uri by AudioEngine.songUri.collectAsStateWithLifecycle()
    val ready by WaveIndex.ready.collectAsStateWithLifecycle()
    WhileOnScreen(active, uri) {
        val u = uri?.takeIf { active && SpectrumIndex.canIndex(it) } ?: return@WhileOnScreen
        // (Asked for again when LToTS comes back: leaving it dropped what wasn't done.)
        com.ltots.app.data.AppVisibility.foreground.collect { seen -> if (seen) WaveIndex.request(context, listOf(u)) }
    }
    val bars by produceState<FloatArray?>(null, uri, ready) {
        value = uri?.let { u -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { WaveIndex.peek(u)?.let { waveBars(it) } } }
    }
    Box(
        Modifier.fillMaxWidth().padding(top = 12.dp).height(56.dp).seekable(player, s).graphicsLayer().drawWithCache {
            val b = bars
            val step = size.width / WAVE_BARS
            val w = step * 0.62f
            val round = CornerRadius(w / 2f)
            val least = 5.dp.toPx()
            val played = pal.accent
            val rest = pal.text.copy(alpha = 0.26f)
            onDrawBehind {
                val x = size.width * s.at()
                for (i in 0 until WAVE_BARS) {
                    val h = (least + (size.height - least) * (b?.get(i) ?: 0.25f)).coerceAtMost(size.height)
                    val at = Offset(i * step + (step - w) / 2f, (size.height - h) / 2f)
                    drawRoundRect(if (at.x + w <= x) played else rest, at, Size(w, h), round)
                    // The bar it's passing through right now is part one, part the other.
                    if (x > at.x && x < at.x + w) clipRect(right = x) { drawRoundRect(played, at, Size(w, h), round) }
                }
            }
        },
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
        Text(played(player, s), color = pal.textDim, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        Text(formatTime(player.durationMs), color = pal.textDim, style = MaterialTheme.typography.bodySmall)
    }
}

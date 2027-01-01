package com.ltots.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.media3.common.util.UnstableApi
import com.ltots.app.audio.Analyzer
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqMath
import com.ltots.app.audio.Spectrum
import com.ltots.app.audio.SpectrumFrame
import com.ltots.app.data.BehindLayout
import com.ltots.app.data.SpectrumStyle
import com.ltots.app.ui.WhileOnScreen
import com.ltots.app.ui.rememberBatterySaver
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.LocalThemeConfig
import kotlinx.coroutines.flow.first

/** Holds the analyzer and a frame counter that triggers redraws (not recompositions). */
class LiveVisual(val analyzer: Spectrum) {
    var tick by mutableLongStateOf(0L)
    /** Whether the place it's drawn in can be seen: on a page that's scrolled past it, it stops. */
    var inView by androidx.compose.runtime.mutableStateOf(true)
    var frame: SpectrumFrame = SpectrumFrame(analyzer.bands)
    /** Frames per second the visual is running at (0 = off). */
    var fps = 30
    /** Reused drawing objects, so drawing a frame allocates nothing. */
    internal val curve = Path()
    internal val ghostCurve = Path()
    /** The coloured area under a curve. */
    internal val area = SpectrumArea()
    /** The spectrum in the ring's own number of bands. */
    internal val ringLevels = RingLevels()
    /** Icon mode: the band between the icon's outline and the curve. */
    internal val band = Path()
    /** The gradients it's drawn with, kept between frames. */
    internal val brushes = SpectrumBrushes()
    /** The bars while the sound doesn't pass through LToTS. */
    internal val indexed = com.ltots.app.audio.IndexedBars(analyzer.bands)
    /** Points around the cover for the wrapped visualizer, kept between frames. */
    internal var ring: CoverRing? = null
    /** True while the EQ leaves the sound unchanged: the "before" equals the "after". */
    var preMirrorsPost = false

    /** Look > Move with the beat: 0..1, jumps on a hit in the chosen part of the sound (most on a drop), then falls away with the bars. */
    var beat = 0f
    internal val beats = com.ltots.app.audio.BeatDetector()
    private var beatNanos = 0L

    /** Whether the cover is following beats worked out ahead of time (else listening live). */
    var beatFromMap = false
        private set

    /**
     * The cover's pulse for this frame. With the song's beats worked out ahead of time
     * ([com.ltots.app.audio.BeatIndex]) it's taken from the playback position, so it lands
     * exactly on each beat; otherwise it listens to the spectrum as before.
     */
    internal fun updateBeat(nowNanos: Long, posMs: Long, playing: Boolean) {
        val dt = if (beatNanos == 0L) 1f / 60f else ((nowNanos - beatNanos) / 1e9f).coerceIn(0.001f, 0.1f)
        beatNanos = nowNanos
        val map = AudioEngine.songUri.value?.let { com.ltots.app.audio.BeatIndex.peek(it) }
        if (map != null) {
            beatFromMap = true
            val speed = AudioEngine.playingSpeed
            val target = if (playing) map.pulse(posMs / 1000.0, beats.source, speed) else 0f
            // Paused: let it settle instead of freezing mid-pulse.
            beat = if (playing) target else beat * kotlin.math.exp(-dt / 0.12f)
            if (beat < 0.002f) beat = 0f
        } else {
            beatFromMap = false
            beat = beats.update(frame.post, dt)
        }
    }

    internal fun stopBeat() { beats.reset(); beat = 0f; beatNanos = 0L; beatFromMap = false }

    /** Something is on screen right now (bars that haven't fallen to rest, or a frozen picture). */
    val showsSomething: Boolean get() = !frame.isAtRest()
}

/**
 * The last picture the visualizer showed while music played. With Look > Freeze when music stops
 * on, a visualizer that opens while the music is stopped (another tab, the app coming back) starts
 * from it, so the frozen picture stays put instead of vanishing.
 */
internal object FrozenFrame {
    @Volatile var last: SpectrumFrame? = null
}

/**
 * Drives the live spectrum. Battery-conscious by design:
 *  - runs at the chosen rate (30 fps by default: every fourth picture of a 120 Hz screen), and
 *    wakes the main thread once per frame;
 *  - sleeps completely while nothing is playing (once the bars have fallen to rest);
 *  - never takes the music away from the phone's audio chip: while that plays by itself there's no
 *    signal to look at, so the bars come from the song's own spectrum, worked out once
 *    ([com.ltots.app.audio.SpectrumIndex]). Any other song is being decoded already: its samples
 *    are looked at as they go by, and it's never decoded again just for the picture;
 *  - doesn't look for beats unless something moves with them ([wantsBeat]);
 *  - only analyses what is drawn: no waveform where none is shown, and no separate pre-EQ
 *    "ghost" analysis while the EQ leaves the sound unchanged;
 *  - is cancelled completely when the app is in the background or the screen is off;
 *  - does nothing at all while its page is only built, not shown ([active]: the pager builds the
 *    next page ahead), or is scrolled down past it ([LiveVisual.inView]);
 *  - drops to 30 fps when the phone's Battery Saver is on, and follows Smoothness (Balanced:
 *    up to 60 fps, Light: up to 30).
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun rememberLiveVisual(wave: Boolean = true, wantsBeat: Boolean = false, active: Boolean = true): LiveVisual {
    val pageShown = active
    val settings by AudioEngine.settings.collectAsStateWithLifecycle()
    val cfg = LocalThemeConfig.current
    val saver by rememberBatterySaver()
    val resting by com.ltots.app.ui.ScreenRest.resting.collectAsStateWithLifecycle()
    val fps = visualizerFps(cfg.visualizerFps, saver, com.ltots.app.ui.LocalEffects.current, if (resting) settings.restVisualizerFps else 0)
    // Resting with everything stopped: the bars and the beat settle, then nothing is drawn until a touch.
    val still = resting && settings.restStopsAll
    val freeze = cfg.freezeVisualizer
    val lv = remember(cfg.analyzerBands) {
        // The sound is in the other process: so is the analysis, only while this is on screen.
        val source = if (AudioEngine.remote) com.ltots.app.playback.RemoteSpectrum(cfg.analyzerBands) else Analyzer(AudioEngine.tap, cfg.analyzerBands)
        LiveVisual(source).also { v ->
            val last = FrozenFrame.last
            if (freeze && !AudioEngine.isPlaying.value && last != null) v.frame = v.analyzer.seed(last)
        }
    }
    lv.fps = fps
    @Suppress("NAME_SHADOWING") val active = pageShown && lv.inView
    val ghost = cfg.showPreEqGhost
    // Everything below runs only while the app is visible. Screen off (or app in the
    // background): the loop is cancelled and the audio thread stops copying audio for it, so
    // nothing to do with the visualizer runs at all — like YouTube Music.
    // The song's own spectrum and waveform are worked out (by decoding all of it, once) only while
    // the audio chip plays it: then there's no signal to look at. Only the song that's playing, and
    // the spectrum is dropped half-way if this screen goes.
    val context = androidx.compose.ui.platform.LocalContext.current
    val songUri by AudioEngine.songUri.collectAsStateWithLifecycle()
    val direct by AudioEngine.direct.collectAsStateWithLifecycle()
    val playing by AudioEngine.isPlaying.collectAsStateWithLifecycle()
    WhileOnScreen(wave && active && direct, songUri) {
        // (Asked for again when the screen comes back: turning it off drops the ones not done yet.)
        if (wave && active && direct && songUri != null) com.ltots.app.data.AppVisibility.foreground.collect { seen ->
            if (seen) songUri?.let { com.ltots.app.audio.WaveIndex.request(context, listOf(it)) }
        }
    }
    val indexUri = songUri.takeIf { needsSongSpectrum(direct, playing, fps, active && !still) }
    WhileOnScreen(indexUri) {
        val uri = indexUri ?: return@WhileOnScreen
        try {
            com.ltots.app.data.AppVisibility.foreground.collect { seen ->
                if (seen) com.ltots.app.audio.SpectrumIndex.request(context, uri) else com.ltots.app.audio.SpectrumIndex.cancel(uri)
            }
        } finally {
            com.ltots.app.audio.SpectrumIndex.cancel(uri)
        }
    }
    WhileOnScreen(lv, fps, ghost, wave, freeze, wantsBeat, active, still) {
        if (!active) return@WhileOnScreen
        if (fps <= 0) {
            lv.frame = SpectrumFrame(lv.analyzer.bands); lv.tick++
            return@WhileOnScreen
        }
        val release = lv.analyzer.watch(fps)
        try {
            runVisual(lv, fps, ghost, wave, freeze, wantsBeat, still)
        } finally {
            release()
        }
    }
    return lv
}

/**
 * Whether the playing song has to be decoded on its own for the visualizer: only when the audio chip
 * plays it ([direct]). Otherwise the player decodes it already, and the live view looks at that.
 */
internal fun needsSongSpectrum(direct: Boolean, playing: Boolean, fps: Int, active: Boolean): Boolean = direct && playing && fps > 0 && active

/** The visualizer's frame rate: the chosen one, capped by Battery Saver and by Smoothness. */
fun visualizerFps(chosen: Int, batterySaver: Boolean, effects: com.ltots.app.data.Effects, restCap: Int = 0): Int {
    val cap = when {
        batterySaver || effects == com.ltots.app.data.Effects.LIGHT -> 30
        effects == com.ltots.app.data.Effects.BALANCED -> 60
        else -> Int.MAX_VALUE
    }
    // Resting (screen on, untouched for a while): at most [restCap] frames a second; 0 = no cap.
    return minOf(chosen, cap, if (restCap > 0) restCap else Int.MAX_VALUE)
}

@androidx.annotation.OptIn(UnstableApi::class)
private suspend fun runVisual(lv: LiveVisual, fps: Int, ghost: Boolean, wave: Boolean, freeze: Boolean, wantsBeat: Boolean, still: Boolean) {
        if (!wantsBeat) lv.stopBeat()
        var last = 0L
        var due = 0L
        var lastEq: com.ltots.app.audio.EqState? = null
        var eqNeutral = false
        var wasIndexed = false
        while (true) {
            // Resting: once the bars have settled (or at once, if they freeze when music stops) this is over.
            if (still && (freeze || (lv.frame.isAtRest() && lv.beat == 0f))) {
                lv.stopBeat(); lv.tick++
                return
            }
            if (!AudioEngine.isPlaying.value && (freeze || (lv.frame.isAtRest() && lv.beat == 0f))) {
                // Nothing moves any more, or it's frozen (Look > Freeze when music stops: the picture
                // stays exactly as it was): nothing is worked out or drawn until the music plays again.
                if (freeze) { lv.stopBeat(); lv.tick++ }
                AudioEngine.isPlaying.first { it }
                last = 0L; due = 0L
                continue
            }
            // One wake-up a frame: the slot is waited out, the frame worked out, and the change of
            // [LiveVisual.tick] has the screen draw it with its next picture. Asking for a display
            // frame here as well would wake the main thread twice for each, and asking for all of
            // them would keep the screen at its full rate. The slots are the ones the background and
            // the seek bar use too ([FrameGrid]): one picture shows them all.
            if (due != 0L) com.ltots.app.ui.FrameGrid.await(due)
            val now = System.nanoTime()
            val dt = if (last == 0L) 1f / fps else ((now - last) / 1e9f).coerceIn(0.001f, 0.1f)
            last = now
            due = com.ltots.app.ui.FrameGrid.next(now, fps)
            val eq = AudioEngine.effectiveEq.value
            if (eq !== lastEq) { lastEq = eq; eqNeutral = EqMath.isNeutral(eq) }
            lv.preMirrorsPost = eqNeutral
            val playing = AudioEngine.isPlaying.value && !still
            // No sound to look at: the audio chip plays by itself (or a view's news hasn't got to the player yet).
            val noSignal = playing && (AudioEngine.direct.value || AudioEngine.passedBy.value)
            val uri = AudioEngine.songUri.value
            val posMs = AudioEngine.visualPositionMs
            // The pre-made wave of the playing song, if it's ready.
            val w = if (!wave || uri == null) null else com.ltots.app.audio.WaveIndex.peek(uri)
            lv.frame = lv.analyzer.update(
                posMs * 1000L,
                playing && !noSignal,
                pre = ghost && !eqNeutral,
                // Only measure the wave live while there's no pre-made one of the song.
                wave = wave && w == null,
            )
            // (Nor for the sound that was in the phone's buffer already when this view opened.)
            val indexed = noSignal || (playing && !lv.frame.live)
            if (indexed) {
                val f = lv.frame
                val spec = uri?.let { com.ltots.app.audio.SpectrumIndex.peek(it) }
                lv.indexed.fill(spec, posMs, eq, eqNeutral, if (lv.beatFromMap) lv.beat else 0f, dt, f.post, f.pre)
                f.peak = spec?.bass(posMs) ?: 0f
                // The live signal carries on from what's shown, once it's here.
                lv.analyzer.seed(f)
            } else if (wasIndexed) lv.indexed.reset()
            wasIndexed = indexed
            if (w != null) {
                val f = lv.frame
                w.fill(posMs, (lv.analyzer.waveSeconds * 1000).toLong(), f.waveMin, f.waveMax)
                var peak = 0f
                for (i in f.waveMax.size - 8 until f.waveMax.size) peak = maxOf(peak, -f.waveMin[i], f.waveMax[i])
                f.peak = peak
            }
            if (playing) FrozenFrame.last = lv.frame
            if (wantsBeat) lv.updateBeat(now, posMs, playing)
            lv.tick++
        }
}

internal fun SpectrumFrame.isAtRest(): Boolean {
    for (v in post) if (v > 0.004f) return false
    for (v in pre) if (v > 0.004f) return false
    return true
}

/** Keeps [LiveVisual.inView] up to date with where this is on the screen. */
@Composable
internal fun Modifier.seenBy(visual: LiveVisual): Modifier {
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    androidx.compose.runtime.DisposableEffect(visual) { onDispose { visual.inView = true } }
    return onGloballyPositioned {
        val at = it.positionInWindow()
        visual.inView = com.ltots.app.ui.glass.nearScreen(at.x, at.y, it.size, window.containerSize)
    }
}

/** Live spectrum (after EQ), optional pre-EQ ghost, and a scrolling waveform underneath. */
@Composable
fun LiveSpectrum(
    visual: LiveVisual,
    modifier: Modifier = Modifier,
    showWave: Boolean = true,
    intensity: Float = 1f,
    /** Rising from the bottom (the EQ tab, and the original Playing tab), or hanging from the top. */
    from: com.ltots.app.data.BehindLayout = com.ltots.app.data.BehindLayout.BELOW,
) {
    val cfg = LocalThemeConfig.current
    val pal = LocalPalette.current
    if (visual.fps <= 0) return
    // Own render layer: redrawing the spectrum never forces the rest of the screen (and the
    // glass panels on it) to be redrawn. No frame-rate hint: a low one held the whole window
    // (scrolling, animations) at the visualizer's rate.
    Canvas(modifier.seenBy(visual).graphicsLayer()) {
        @Suppress("UNUSED_VARIABLE") val t = visual.tick // read to redraw on every new frame
        val f = visual.frame
        val alpha = cfg.spectrumOpacity * intensity
        drawFrom(from) { drawLayers(visual, f, cfg, pal, alpha, showWave) }
    }
}

/**
 * Runs [draw] (a spectrum rising from the bottom, bass on the left) where [from] puts it. From
 * above: the same drawing turned upside down (flipped: mirrored left/right too). Top & bottom:
 * drawn twice, each in its half: the bottom half as usual, the top half hanging down, either
 * a mirror image of the bottom or the bottom turned round (bass on the right).
 */
inline fun DrawScope.drawFrom(from: BehindLayout, crossinline draw: DrawScope.() -> Unit) {
    when (from) {
        BehindLayout.BELOW -> draw()
        BehindLayout.ABOVE -> scale(1f, -1f) { draw() }
        BehindLayout.ABOVE_FLIPPED -> scale(-1f, -1f) { draw() }
        BehindLayout.BOTH_MIRRORED, BehindLayout.BOTH -> {
            val half = size.height / 2
            inset(0f, half, 0f, 0f) { draw() }
            inset(0f, 0f, 0f, half) { scale(if (from == BehindLayout.BOTH) -1f else 1f, -1f) { draw() } }
        }
    }
}

private fun DrawScope.drawLayers(
    visual: LiveVisual,
    f: SpectrumFrame,
    cfg: com.ltots.app.data.ThemeConfig,
    pal: com.ltots.app.ui.theme.Palette,
    alpha: Float,
    showWave: Boolean,
) {
    run {
        if (showWave) drawWave(f, pal.text.copy(alpha = 0.10f * alpha / 0.85f), visual.area)
        // The ghost is only worth drawing when the EQ changes something (otherwise it would sit
        // exactly under the main curve).
        if (cfg.showPreEqGhost && !visual.preMirrorsPost) {
            drawSpectrum(f.pre, cfg.spectrumStyle, pal.text.copy(alpha = 0.22f * alpha), ghost = true, visual.ghostCurve, visual.area, visual.brushes)
        }
        drawSpectrum(f.post, cfg.spectrumStyle, pal.accent.copy(alpha = alpha), ghost = false, visual.curve, visual.area, visual.brushes)
    }
}

/**
 * The scrolling waveform: every column is one short upright box. As strokes of a path, with 240 of them
 * changing in every frame, the picture of it was worked out by the processor (on two more threads) and sent
 * to the graphics chip each time; as plain boxes, on whole pixels so that they're all alike, the chip simply
 * draws them.
 */
fun DrawScope.drawWave(f: SpectrumFrame, color: Color, area: SpectrumArea = SpectrumArea()) {
    val n = SpectrumFrame.WAVE_COLUMNS
    val colW = size.width / n
    val boxW = kotlin.math.round(colW * 0.7f).coerceAtLeast(1f)
    val mid = size.height * 0.62f
    val amp = size.height * 0.28f
    area.start(6 * n)
    for (i in 0 until n) {
        val x = kotlin.math.round(i * colW + (colW - boxW) / 2)
        val y0 = mid - f.waveMax[i] * amp
        val y1 = mid - f.waveMin[i] * amp
        // Older columns fade out to the left.
        area.addBox(x, y0, x + boxW, maxOf(y1, y0 + 1f), color, 0.25f + 0.75f * i / (n - 1))
    }
    area.drawEach(this)
}

fun DrawScope.drawSpectrum(
    levels: FloatArray,
    style: SpectrumStyle,
    color: Color,
    ghost: Boolean,
    path: Path = Path(),
    area: SpectrumArea = SpectrumArea(),
    brushes: SpectrumBrushes = SpectrumBrushes(),
) {
    val n = levels.size
    if (n == 0) return
    // Nothing playing: draw nothing (instead of a flat line along the bottom).
    if (levels.all { it < 0.01f }) return
    val w = size.width
    val h = size.height
    when (style) {
        SpectrumStyle.CURVE -> {
            // One line through the bands (they're a few pixels apart), and the area under it as plain
            // triangles: as a filled path with a wide outline it cost several times as much to draw.
            if (n < 2) return
            path.reset()
            if (!ghost) area.start(2 * n)
            val top = color.copy(alpha = color.alpha * 0.55f)
            for (i in 0 until n) {
                val x = w * i / (n - 1f)
                val y = h - levels[i] * h * 0.92f
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                if (!ghost) {
                    // Fading from the top of the whole area to nothing at its bottom.
                    area.add(x, y, top, 1f - y / h)
                    area.add(x, h, top, 0f)
                }
            }
            if (ghost) drawPath(path, color, style = brushes.stroke(1.5f))
            else {
                area.drawStrip(this)
                drawPath(path, color, style = brushes.stroke(1.5.dp.toPx()))
            }
        }
        SpectrumStyle.BARS -> {
            val bw = w / n
            for (i in 0 until n) {
                val bh = levels[i] * h * 0.92f
                if (ghost) {
                    drawLine(color, Offset(i * bw, h - bh), Offset((i + 1) * bw, h - bh), strokeWidth = 2f)
                } else {
                    drawRoundRect(
                        brushes.bar(color, h, bh),
                        topLeft = Offset(i * bw + bw * 0.15f, h - bh),
                        size = Size(bw * 0.7f, bh),
                        cornerRadius = CornerRadius(bw * 0.35f),
                    )
                }
            }
        }
        SpectrumStyle.MIRROR -> {
            val bw = w / n
            val mid = h / 2
            for (i in 0 until n) {
                val bh = levels[i] * mid * 0.95f
                if (ghost) {
                    drawLine(color, Offset(i * bw, mid - bh), Offset((i + 1) * bw, mid - bh), strokeWidth = 1.5f)
                    drawLine(color, Offset(i * bw, mid + bh), Offset((i + 1) * bw, mid + bh), strokeWidth = 1.5f)
                } else {
                    drawRoundRect(
                        color,
                        topLeft = Offset(i * bw + bw * 0.15f, mid - bh),
                        size = Size(bw * 0.7f, bh * 2),
                        cornerRadius = CornerRadius(bw * 0.35f),
                    )
                }
            }
        }
    }
}

/**
 * Cover opacity with bars: the cover changes opacity only where the behind-the-cover visualizer
 * is actually drawn, and as strongly as it's drawn there: fully along the bars and the curve's
 * line, fading away where the visualizer itself fades out (the curve's fill, the bars' lower
 * ends). Everything else keeps the cover's own opacity. Placed exactly as [drawFrom] places the
 * spectrum, in an area given explicitly (the spectrum's area seen from the cover).
 */
object SpectrumMask {
    private val path = Path()
    private val line = Path()
    private val black = Color.Black
    private val out = androidx.compose.ui.graphics.BlendMode.DstOut
    private val over = androidx.compose.ui.graphics.BlendMode.SrcOver
    private val dstIn = androidx.compose.ui.graphics.BlendMode.DstIn
    private val brushes = SpectrumBrushes()
    private val layerPaint = Paint().apply { blendMode = androidx.compose.ui.graphics.BlendMode.DstIn }
    private var layerBounds = Rect.Zero

    /**
     * Gives what's already drawn the opacity [cover] everywhere, and [underBars] where the
     * visualizer is drawn behind it (in between where it's drawn faintly). Needs a layer of its
     * own (offscreen).
     */
    fun DrawScope.drawOpacity(
        levels: FloatArray, style: SpectrumStyle, from: BehindLayout,
        left: Float, top: Float, w: Float, h: Float, cover: Float, underBars: Float,
    ) {
        val c0 = cover.coerceIn(0f, 1f); val c1 = underBars.coerceIn(0f, 1f)
        // Lower under the bars: cut part of the opacity away there. Higher: add some.
        val lower = c1 < c0
        val k = if (lower) (if (c0 > 0f) 1f - c1 / c0 else 0f) else (if (c0 < 1f) (c1 - c0) / (1f - c0) else 0f)
        if (lower || k <= 0f) {
            // The usual way round needs no second layer: everything down to the cover's opacity, and
            // the bars cut down further from there.
            if (c0 < 1f) drawRect(black.copy(alpha = c0), blendMode = dstIn)
            if (k > 0f) placed(levels, style, from, left, top, w, h, k, out)
            return
        }
        drawIntoCanvas { c ->
            if (layerBounds.width != size.width || layerBounds.height != size.height) layerBounds = Rect(Offset.Zero, size)
            c.saveLayer(layerBounds, layerPaint)
            drawRect(black.copy(alpha = c0))
            placed(levels, style, from, left, top, w, h, k, over)
            c.restore()
        }
    }

    private fun DrawScope.placed(
        levels: FloatArray, style: SpectrumStyle, from: BehindLayout,
        left: Float, top: Float, w: Float, h: Float, k: Float, blend: androidx.compose.ui.graphics.BlendMode,
    ) {
        if (levels.isEmpty() || h <= 0f) return
        fun part(t: Float, ph: Float, sx: Float, sy: Float) {
            translate(left, t) {
                scale(sx, sy, pivot = Offset(w / 2, ph / 2)) { shape(levels, style, w, ph, k, blend) }
            }
        }
        when (from) {
            BehindLayout.BELOW -> part(top, h, 1f, 1f)
            BehindLayout.ABOVE -> part(top, h, 1f, -1f)
            BehindLayout.ABOVE_FLIPPED -> part(top, h, -1f, -1f)
            BehindLayout.BOTH_MIRRORED, BehindLayout.BOTH -> {
                part(top + h / 2, h / 2, 1f, 1f)
                part(top, h / 2, if (from == BehindLayout.BOTH) -1f else 1f, -1f)
            }
        }
    }

    /** The visualizer as [drawSpectrum] draws it, with [k] standing for where it's fully drawn. */
    private fun DrawScope.shape(levels: FloatArray, style: SpectrumStyle, w: Float, h: Float, k: Float, blend: androidx.compose.ui.graphics.BlendMode) {
        val n = levels.size
        if (levels.all { it < 0.01f }) return
        when (style) {
            SpectrumStyle.CURVE -> {
                if (n < 2) return
                fun px(i: Int) = w * i / (n - 1f)
                fun py(i: Int) = h - levels[i] * h * 0.92f
                line.reset()
                line.moveTo(px(0), py(0))
                for (i in 1 until n) line.lineTo(px(i), py(i))
                path.reset()
                path.addPath(line); path.lineTo(w, h); path.lineTo(0f, h); path.close()
                // The fill fades from the top of the area to nothing at the bottom, like the curve's own.
                drawPath(path, brushes.fill(black.copy(alpha = k * 0.75f), h), blendMode = blend)
                // The line itself, fully (a little wider than drawn, so it reads through the cover).
                drawPath(line, black.copy(alpha = k), style = brushes.stroke(3.dp.toPx()), blendMode = blend)
            }
            SpectrumStyle.BARS -> {
                val bw = w / n
                for (i in 0 until n) {
                    val bh = levels[i] * h * 0.92f
                    if (bh < 0.5f) continue
                    // Each bar fully at its top, fading to a quarter at its foot, as drawn.
                    drawRoundRect(
                        brushes.bar(black.copy(alpha = k), h, bh),
                        Offset(i * bw + bw * 0.15f, h - bh), Size(bw * 0.7f, bh), CornerRadius(bw * 0.35f), blendMode = blend,
                    )
                }
            }
            SpectrumStyle.MIRROR -> {
                val bw = w / n
                val mid = h / 2
                for (i in 0 until n) {
                    val bh = levels[i] * mid * 0.95f
                    if (bh < 0.5f) continue
                    drawRoundRect(black.copy(alpha = k), Offset(i * bw + bw * 0.15f, mid - bh), Size(bw * 0.7f, bh * 2), CornerRadius(bw * 0.35f), blendMode = blend)
                }
            }
        }
    }
}

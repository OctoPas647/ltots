package com.ltots.app.ui

import android.app.Activity
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.ltots.app.data.Effects
import com.ltots.app.data.EffectsMode
import com.ltots.app.data.Store
import com.ltots.app.ui.theme.LocalThemeConfig
import com.ltots.app.ui.theme.ThemeState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The effects level in use right now (see [Effects]); provided by the app root. */
val LocalEffects = staticCompositionLocalOf { Effects.FULL }

/**
 * Smoothness, Automatic: watches how long each frame really takes on this phone. When frames
 * keep missing their deadline (the app visibly stutters), the effects step down one level and
 * stay there; the result is remembered for this phone. The same glass costs some phones much
 * more than others (screen resolution, graphics drivers), so this adapts to whichever it runs on.
 *
 * Having every frame timed isn't free, so it's only done while someone needs it: Automatic until it
 * has seen enough ([JankMeter.settled]), Profile › Performance and the FPS counter while they're on.
 */
object Smoothness {
    private val _auto = MutableStateFlow(Effects.FULL)
    /** What Automatic settled on for this phone. */
    val auto: StateFlow<Effects> = _auto

    private var loaded = false

    fun init() {
        if (loaded) return
        loaded = true
        Store.loadSmoothness()?.let { a -> _auto.value = runCatching { Effects.valueOf(a) }.getOrDefault(Effects.FULL) }
        // Samsung's phones struggle with the full glass (the page re-rendered under the bars every
        // frame) long before Automatic's measuring notices, so Automatic starts them a step down,
        // once. "Measure again from Full" and picking Full by hand still work.
        runCatching {
            val marker = java.io.File(Store.rootDir, "smoothness_samsung")
            if (android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true) && !marker.exists()) {
                marker.createNewFile()
                if (_auto.value == Effects.FULL) { _auto.value = Effects.BALANCED; Store.saveSmoothness(Effects.BALANCED.name) }
            }
        }
    }

    fun effective(mode: EffectsMode, auto: Effects = _auto.value): Effects = when (mode) {
        EffectsMode.AUTO -> auto
        EffectsMode.FULL -> Effects.FULL
        EffectsMode.BALANCED -> Effects.BALANCED
        EffectsMode.LIGHT -> Effects.LIGHT
    }

    /** Automatic starts again from Full and measures afresh. */
    fun recheck() {
        _auto.value = Effects.FULL
        meter.reset()
        settled.value = false
        Store.saveSmoothness(Effects.FULL.name)
    }

    /** Frames keep running late: one level lighter (only while Smoothness is Automatic). */
    internal fun tooSlow() {
        if (ThemeState.config.value.effects != EffectsMode.AUTO) return
        val next = if (_auto.value == Effects.FULL) Effects.BALANCED else Effects.LIGHT
        if (next != _auto.value) {
            _auto.value = next
            Store.saveSmoothness(next.name)
        }
        // Nothing lighter to go to: there's nothing left to find out.
        if (next == Effects.LIGHT) settled.value = true
    }

    private val meter = JankMeter()
    /** Automatic has seen enough since the app started. */
    private val settled = MutableStateFlow(false)

    /**
     * Times the frames of [activity]'s window whenever someone needs to know (see above), until the
     * returned function is called. With nobody asking there's no listener and no thread.
     */
    fun watch(activity: Activity): () -> Unit {
        val scope = MainScope()
        var stop: (() -> Unit)? = null
        scope.launch {
            combine(PerfLog.enabled, PerfLog.overlay, ThemeState.config, settled) { log, counter, cfg, done ->
                log || counter || (cfg.effects == EffectsMode.AUTO && !done)
            }.distinctUntilChanged().collect { wanted ->
                stop?.invoke()
                stop = if (wanted) listen(activity) else null
            }
        }
        return {
            scope.cancel()
            stop?.invoke()
            stop = null
        }
    }

    private fun listen(activity: Activity): () -> Unit {
        val window: Window = activity.window
        val t = HandlerThread("ltots-frame-metrics").also { it.start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = m.getMetric(FrameMetrics.DEADLINE)
            // Profile › Performance files the same timing under the page on screen.
            PerfLog.frame(total, deadline)
            val slow = meter.add(System.nanoTime(), total, deadline)
            if (slow) activity.runOnUiThread { tooSlow() }
            else if (meter.settled) settled.value = true
        }
        meter.resume()
        runCatching { window.addOnFrameMetricsAvailableListener(listener, Handler(t.looper)) }
        return {
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            t.quitSafely()
        }
    }
}

/** The effects level to use: the Smoothness setting of the look, or what Automatic measured. */
@Composable
fun rememberEffects(): Effects {
    val auto by Smoothness.auto.collectAsStateWithLifecycle()
    return Smoothness.effective(LocalThemeConfig.current.effects, auto)
}

/**
 * Decides "this is visibly stuttering" from frame timings. Only sustained trouble counts: two
 * windows of 120 frames in a row in which at least 30% of the frames took more than 1.5× their
 * deadline. A single slow tab switch, or the app starting up, doesn't. After deciding, it waits a
 * few seconds so the lighter level can take effect before judging again.
 */
class JankMeter(
    private val window: Int = 120,
    private val ratio: Float = 0.30f,
    private val windowsNeeded: Int = 2,
    private val settleNs: Long = 3_000_000_000L,
) {
    private var frames = 0
    private var late = 0
    private var badWindows = 0
    private var quietUntil = 0L
    private var goodWindows = 0

    /** Smooth for long enough (some minutes of moving pictures) that measuring on tells nothing new. */
    val settled: Boolean @Synchronized get() = goodWindows >= SETTLED_WINDOWS

    @Synchronized
    fun reset() { frames = 0; late = 0; badWindows = 0; quietUntil = 0L; goodWindows = 0 }

    /** The app comes back to the screen: its first moments don't count, what was seen before does. */
    @Synchronized
    fun resume() { frames = 0; late = 0; badWindows = 0; quietUntil = 0L }

    /** Adds one frame; returns true when the app should get lighter. */
    @Synchronized
    fun add(nowNs: Long, totalNs: Long, deadlineNs: Long): Boolean {
        if (quietUntil == 0L) quietUntil = nowNs + settleNs // ignore the first moments (startup)
        if (nowNs < quietUntil || deadlineNs <= 0) return false
        frames++
        if (totalNs > deadlineNs * 3 / 2) late++
        if (frames < window) return false
        val bad = late >= window * ratio
        frames = 0; late = 0
        badWindows = if (bad) badWindows + 1 else 0
        // (Trouble now and then: keep looking.)
        goodWindows = if (bad) 0 else goodWindows + 1
        if (badWindows >= windowsNeeded) {
            badWindows = 0
            quietUntil = nowNs + settleNs
            return true
        }
        return false
    }

    private companion object {
        /** 60 windows of 120 frames: about two minutes at 60 fps. */
        const val SETTLED_WINDOWS = 60
    }
}

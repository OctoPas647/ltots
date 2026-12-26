package com.ltots.app.playback

import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.ltots.app.audio.Analyzer
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.Spectrum
import com.ltots.app.audio.SpectrumFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The live spectrum for visualizers on LToTS's screen, worked out in `:playback` where the sound
 * is, and pushed to the screen's process as small arrays, one per frame.
 *
 * It only exists while someone looks: a visualizer that opens subscribes with a binder of its
 * own, and closing it, leaving LToTS or Android ending the screen's process (the binder's
 * [IBinder.DeathRecipient]) unsubscribes it. The audio thread then stops copying samples and no
 * FFT runs. In between, nothing runs while the music is paused, the audio chip plays by itself
 * (there's no signal to show) or the screen is off.
 *
 * Main thread (the player's position is read there), except [Watcher.binderDied].
 */
@UnstableApi
internal class SpectrumStream {
    /** What a visualizer wants: [bands] bars, [fps] times a second, with the sound before the EQ ([pre]) and the waveform ([wave]) too. */
    data class Params(val bands: Int, val fps: Int, val pre: Boolean = false, val wave: Boolean = false) {
        fun into(b: Bundle) {
            b.putInt("bands", bands); b.putInt("fps", fps); b.putBoolean("pre", pre); b.putBoolean("wave", wave)
        }

        companion object {
            fun from(b: Bundle) = Params(b.getInt("bands", 96).coerceIn(1, 512), b.getInt("fps", 30).coerceIn(1, 240), b.getBoolean("pre"), b.getBoolean("wave"))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val watchers = LinkedHashMap<IBinder, Watcher>()
    private var follow: Job? = null
    private var running = false

    val watching: Int get() = watchers.size
    /** Frames worked out so far (tests: none without a watcher). */
    var frames = 0L
        private set

    private inner class Watcher(val sink: IBinder, var params: Params) : IBinder.DeathRecipient, Runnable {
        private var analyzer = Analyzer(AudioEngine.tap, params.bands)
        private val release = AudioEngine.tap.watch()
        private var dueMs = 0.0

        fun change(p: Params) {
            if (p.bands != params.bands) analyzer = Analyzer(AudioEngine.tap, p.bands)
            params = p
        }

        fun start() {
            main.removeCallbacks(this)
            dueMs = SystemClock.uptimeMillis().toDouble()
            main.post(this)
        }

        fun stop() = main.removeCallbacks(this)

        override fun run() {
            if (!running || watchers[sink] !== this) return
            val p = params
            val f = analyzer.update(AudioEngine.positionMs * 1000L, true, pre = p.pre, wave = p.wave)
            frames++
            val data = Parcel.obtain()
            try {
                write(data, f, p.pre, p.wave)
                // One way: a screen that's busy (or stuck) never holds up the player's thread.
                sink.transact(FRAME, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: RemoteException) {
                unsubscribe(sink)
                return
            } finally {
                data.recycle()
            }
            val now = SystemClock.uptimeMillis()
            dueMs = maxOf(dueMs + 1000.0 / p.fps, now.toDouble())
            main.postAtTime(this, dueMs.toLong().coerceAtLeast(now + 1))
        }

        /** The screen's process ended. The audio thread stops copying right here, on the binder's thread. */
        override fun binderDied() {
            release()
            main.post { if (watchers[sink] === this) unsubscribe(sink) }
        }

        fun close() {
            stop()
            release()
            runCatching { sink.unlinkToDeath(this, 0) }
        }
    }

    /** [sink] gets frames from now on (or, already subscribed, other ones). */
    fun subscribe(sink: IBinder, params: Params) {
        watchers[sink]?.let { it.change(params); return }
        val w = Watcher(sink, params)
        try {
            sink.linkToDeath(w, 0)
        } catch (_: RemoteException) {
            w.close() // gone already
            return
        }
        watchers[sink] = w
        if (running) w.start()
        if (follow == null) follow = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            combine(AudioEngine.isPlaying, AudioEngine.direct, ScreenState.screenOn) { playing, direct, on -> playing && !direct && on }
                .distinctUntilChanged().collect { setRunning(it) }
        }
    }

    fun unsubscribe(sink: IBinder) {
        watchers.remove(sink)?.close() ?: return
        if (watchers.isEmpty()) {
            follow?.cancel(); follow = null
            running = false
        }
    }

    fun clear() { for (s in watchers.keys.toList()) unsubscribe(s) }

    private fun setRunning(on: Boolean) {
        running = on
        for (w in watchers.values) if (on) w.start() else w.stop()
    }

    companion object {
        const val FRAME = IBinder.FIRST_CALL_TRANSACTION

        fun write(p: Parcel, f: SpectrumFrame, pre: Boolean, wave: Boolean) {
            p.writeInt((if (pre) 1 else 0) or (if (wave) 2 else 0))
            p.writeFloat(f.peak)
            p.writeFloatArray(f.post)
            if (pre) p.writeFloatArray(f.pre)
            if (wave) { p.writeFloatArray(f.waveMin); p.writeFloatArray(f.waveMax) }
        }

        /** Reads into [f]; throws if it's for another number of bands. */
        fun read(p: Parcel, f: SpectrumFrame) {
            val what = p.readInt()
            f.peak = p.readFloat()
            p.readFloatArray(f.post)
            if (what and 1 != 0) p.readFloatArray(f.pre) else f.post.copyInto(f.pre)
            if (what and 2 != 0) { p.readFloatArray(f.waveMin); p.readFloatArray(f.waveMax) }
        }
    }
}

/**
 * A visualizer's frames in the screen's process: the newest one [SpectrumStream] pushed. While
 * none come (paused, or `:playback` has gone) the bars fall to rest here.
 */
@UnstableApi
internal class RemoteSpectrum(override val bands: Int) : Spectrum {
    override val waveSeconds = 2.5f
    private val frame = SpectrumFrame(bands)
    /** Written on a binder thread, under its own lock. */
    private val newest = SpectrumFrame(bands)
    private var arrivedNs = 0L
    private var lastNs = 0L
    private var params: SpectrumStream.Params? = null

    val sink: IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != SpectrumStream.FRAME) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != Process.myUid()) return false
            // One for another number of bands (just changed) doesn't fit: the next one will.
            synchronized(newest) { runCatching { SpectrumStream.read(data, newest); arrivedNs = System.nanoTime() } }
            return true
        }
    }

    override fun watch(fps: Int): () -> Unit {
        ask(SpectrumStream.Params(bands, fps, params?.pre ?: false, params?.wave ?: false))
        open += this
        return {
            open -= this
            params = null
            PlaybackBridge.spectrumOff(sink)
        }
    }

    private fun ask(p: SpectrumStream.Params) {
        params = p
        PlaybackBridge.spectrumOn(sink, p)
    }

    override fun update(positionUs: Long, playing: Boolean, pre: Boolean, wave: Boolean): SpectrumFrame {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 1f / 60f else ((now - lastNs) / 1e9f).coerceIn(0.001f, 0.1f)
        lastNs = now
        params?.let { if (it.pre != pre || it.wave != wave) ask(it.copy(pre = pre, wave = wave)) }
        synchronized(newest) {
            if (playing && arrivedNs != 0L && now - arrivedNs < STALE_NS) {
                newest.post.copyInto(frame.post)
                newest.pre.copyInto(frame.pre)
                if (wave) { newest.waveMin.copyInto(frame.waveMin); newest.waveMax.copyInto(frame.waveMax) }
                frame.peak = newest.peak
                return frame
            }
        }
        frame.decay(kotlin.math.exp(-dt / 0.09f))
        return frame
    }

    override fun seed(f: SpectrumFrame): SpectrumFrame {
        if (f.bands == bands) { f.post.copyInto(frame.post); f.pre.copyInto(frame.pre) }
        f.waveMin.copyInto(frame.waveMin); f.waveMax.copyInto(frame.waveMax)
        frame.peak = f.peak
        return frame
    }

    companion object {
        /** Frames older than this don't count as sound any more. */
        private const val STALE_NS = 250_000_000L

        /** The ones on screen. Main thread. */
        private val open = LinkedHashSet<RemoteSpectrum>()

        /** A new connection knows nothing of them yet. */
        fun reconnected() { for (s in open) s.params?.let { PlaybackBridge.spectrumOn(s.sink, it) } }
    }
}

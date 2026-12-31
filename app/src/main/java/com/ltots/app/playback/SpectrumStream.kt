package com.ltots.app.playback

import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.ltots.app.audio.Analyzer
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.NativeDsp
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
 * FFT runs. In between, nothing runs while the music is paused, the sound doesn't pass through
 * LToTS (the audio chip plays by itself, or there's nothing to do to it) or the screen is off.
 *
 * The frames are worked out on a thread of their own, on the efficiency cores, so the player's
 * (main) thread is never held up by them. It never asks the player anything either: where the
 * song is comes from [AudioEngine.visualClockMs]. Everything else here is on the main thread,
 * except [Watcher.binderDied].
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
    @Volatile private var running = false
    /** Where the frames are made; there only while someone watches. */
    private var worker: HandlerThread? = null
    private var workHandler: Handler? = null

    val watching: Int get() = watchers.size
    /** Frames worked out so far (tests: none without a watcher). */
    @Volatile var frames = 0L
        private set

    private inner class Watcher(val sink: IBinder, @Volatile var params: Params, private val work: Handler) : IBinder.DeathRecipient, Runnable {
        // Only touched on the worker thread, from its first frame on.
        private var analyzer = Analyzer(AudioEngine.tap, params.bands)
        private val release = AudioEngine.tap.watch()
        private var dueMs = 0.0
        @Volatile private var closed = false

        fun change(p: Params) { params = p }

        fun start() {
            work.removeCallbacks(this)
            work.post(this)
        }

        fun stop() = work.removeCallbacks(this)

        override fun run() {
            if (!running || closed) return
            val p = params
            if (p.bands != analyzer.bands) analyzer = Analyzer(AudioEngine.tap, p.bands)
            val f = analyzer.update(AudioEngine.visualClockMs() * 1000L, true, pre = p.pre, wave = p.wave)
            synchronized(this@SpectrumStream) { frames++ }
            val data = Parcel.obtain()
            try {
                write(data, f, p.pre, p.wave)
                // One way: a screen that's busy (or stuck) never holds up the player's thread.
                sink.transact(FRAME, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: RemoteException) {
                main.post { if (watchers[sink] === this) unsubscribe(sink) }
                return
            } finally {
                data.recycle()
            }
            val now = SystemClock.uptimeMillis()
            dueMs = maxOf(dueMs + 1000.0 / p.fps, now.toDouble())
            if (closed || !running) return
            work.postAtTime(this, dueMs.toLong().coerceAtLeast(now + 1))
        }

        /** The screen's process ended. The audio thread stops copying right here, on the binder's thread. */
        override fun binderDied() {
            release()
            main.post { if (watchers[sink] === this) unsubscribe(sink) }
        }

        fun close() {
            closed = true
            stop()
            release()
            runCatching { sink.unlinkToDeath(this, 0) }
        }
    }

    /** [sink] gets frames from now on (or, already subscribed, other ones). */
    fun subscribe(sink: IBinder, params: Params) {
        watchers[sink]?.let { it.change(params); return }
        val w = Watcher(sink, params, workHandler ?: startWorker())
        try {
            sink.linkToDeath(w, 0)
        } catch (_: RemoteException) {
            w.close() // gone already
            if (watchers.isEmpty()) stopWorker()
            return
        }
        watchers[sink] = w
        if (running) w.start()
        if (follow == null) follow = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            combine(AudioEngine.isPlaying, AudioEngine.direct, AudioEngine.passedBy, ScreenState.screenOn) { _, _, _, _ ->
                // (As they are now, all together: one that just changed may not have come through here yet.)
                AudioEngine.isPlaying.value && !AudioEngine.direct.value && !AudioEngine.passedBy.value && ScreenState.screenOn.value
            }
                .distinctUntilChanged().collect { setRunning(it) }
        }
    }

    fun unsubscribe(sink: IBinder) {
        watchers.remove(sink)?.close() ?: return
        if (watchers.isEmpty()) {
            follow?.cancel(); follow = null
            running = false
            main.removeCallbacks(clockTick)
            stopWorker()
        }
    }

    private fun startWorker(): Handler {
        val t = object : HandlerThread("ltots-spectrum") {
            // Not a hurry, but it has to keep up: an ordinary priority, on the small cores.
            override fun onLooperPrepared() = NativeDsp.markCurrentThread(NativeDsp.THREAD_BACKGROUND)
        }
        t.start()
        worker = t
        return Handler(t.looper).also { workHandler = it }
    }

    private fun stopWorker() {
        worker?.quitSafely()
        worker = null
        workHandler = null
    }

    /** The player's own clock and the phone's may drift apart by a hair: now and then they're put side by side. */
    private val clockTick = object : Runnable {
        override fun run() {
            AudioEngine.syncClock()
            main.postDelayed(this, CLOCK_MS)
        }
    }

    fun clear() { for (s in watchers.keys.toList()) unsubscribe(s) }

    private fun setRunning(on: Boolean) {
        running = on
        main.removeCallbacks(clockTick)
        if (on) clockTick.run()
        for (w in watchers.values) if (on) w.start() else w.stop()
    }

    companion object {
        const val FRAME = IBinder.FIRST_CALL_TRANSACTION
        private const val CLOCK_MS = 1_000L

        fun write(p: Parcel, f: SpectrumFrame, pre: Boolean, wave: Boolean) {
            p.writeInt((if (pre) 1 else 0) or (if (wave) 2 else 0) or (if (f.live) 0 else 4))
            p.writeFloat(f.peak)
            p.writeFloatArray(f.post)
            if (pre) p.writeFloatArray(f.pre)
            if (wave) { p.writeFloatArray(f.waveMin); p.writeFloatArray(f.waveMax) }
        }

        /** Reads into [f]; throws if it's for another number of bands. */
        fun read(p: Parcel, f: SpectrumFrame) {
            val what = p.readInt()
            f.live = what and 4 == 0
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
                frame.live = newest.live
                return frame
            }
        }
        frame.decay(kotlin.math.exp(-dt / 0.09f))
        frame.live = !playing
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

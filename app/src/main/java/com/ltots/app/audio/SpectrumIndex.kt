package com.ltots.app.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import android.util.LruCache
import com.ltots.app.data.AppVisibility
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A song's spectrum over time, small: [BANDS] log-spaced bands (20 Hz – 20 kHz), [FPS] times a
 * second, one byte each, as high as [Analyzer] would draw them. Before the EQ.
 *
 * It can be read while it's still being made: [frames] says how far it has got.
 */
class SongSpectrum internal constructor(data: ByteArray, frames: Int) {
    @Volatile internal var data: ByteArray = data
        private set
    @Volatile var frames: Int = frames
        private set

    /** One more frame ([levels]: 0..1 per band). Only by the thread that makes it. */
    internal fun add(levels: FloatArray) {
        val at = frames * BANDS
        if (at + BANDS > data.size) data = data.copyOf(max(data.size * 2, at + BANDS))
        for (b in 0 until BANDS) data[at + b] = (levels[b] * 255f).roundToInt().coerceIn(0, 255).toByte()
        frames++ // last: whoever sees the new count sees the frame too
    }

    /** Room for the song and no more. */
    internal fun trimmed() = SongSpectrum(data.copyOf(frames * BANDS), frames)

    /**
     * The song's moment [posMs] into [out], stretched to its number of bands and glided between
     * frames. False (and [out] untouched) when that moment isn't there (yet).
     */
    fun sample(posMs: Long, out: FloatArray): Boolean {
        val n = frames
        val d = data
        val f = max(0L, posMs) * FPS / 1000f
        val i = f.toInt()
        if (i >= n) return false
        val t = f - i
        val a = i * BANDS
        val z = if (i + 1 < n) a + BANDS else a
        fun level(b: Int): Float = (d[a + b].toInt() and 0xFF) * (1 - t) + (d[z + b].toInt() and 0xFF) * t
        for (o in out.indices) {
            val x = ((o + 0.5f) / out.size * BANDS - 0.5f).coerceIn(0f, BANDS - 1f)
            val k = x.toInt().coerceAtMost(BANDS - 2)
            val w = x - k
            out[o] = (level(k) * (1 - w) + level(k + 1) * w) / 255f
        }
        return true
    }

    /** How strong the lows (below about 150 Hz) are at [posMs], 0..1; 0 when that moment isn't there. */
    fun bass(posMs: Long): Float {
        val i = (max(0L, posMs) * FPS / 1000).toInt()
        if (i >= frames) return 0f
        val d = data
        var sum = 0
        for (b in 0 until BASS_BANDS) sum += d[i * BANDS + b].toInt() and 0xFF
        return sum / (255f * BASS_BANDS)
    }

    companion object {
        const val BANDS = 24
        const val FPS = 25
        /** Bands that end below about 150 Hz. */
        private const val BASS_BANDS = 7
    }
}

/**
 * Makes a [SongSpectrum] from a song's samples (mono, at the song's own [sampleRate]) as they come.
 *
 * The samples are halved down to 16–25 kHz first, so a 1024-point FFT covers what the live view's
 * does. That leaves the top octave out; how loud it is comes from the difference between
 * neighbouring samples at the last halving, which is just that octave.
 */
internal class SongSpectrumBuilder(sampleRate: Int, val result: SongSpectrum = SongSpectrum(ByteArray(SongSpectrum.BANDS * SongSpectrum.FPS * 240), 0)) {
    private val factor = generateSequence(1) { it * 2 }.first { sampleRate / it <= 25_000 }
    private val rate = sampleRate / factor
    private val bands = SongSpectrum.BANDS

    private val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1))).toFloat() }
    private val fft = Fft(SIZE)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val levels = FloatArray(bands)

    // Per band: the FFT bins it covers, or that it's above what the FFT sees.
    private val from = IntArray(bands)
    private val to = IntArray(bands)
    private val between = FloatArray(bands)
    private val above = BooleanArray(bands)
    private val tilt = FloatArray(bands)

    private val ring = FloatArray(SIZE)
    private val detail = FloatArray(SIZE)
    private var written = 0L
    private var frame = 0L

    // The halving under way.
    private var held = 0
    private var firstHalf = 0f
    private var secondHalf = 0f

    init {
        val binHz = rate.toDouble() / SIZE
        val ratio = SpectrumFrame.MAX_FREQ / SpectrumFrame.MIN_FREQ
        for (b in 0 until bands) {
            val f0 = SpectrumFrame.MIN_FREQ * ratio.pow(b.toDouble() / bands)
            val f1 = SpectrumFrame.MIN_FREQ * ratio.pow((b + 1.0) / bands)
            val centre = sqrt(f0 * f1)
            tilt[b] = Analyzer.tilt(centre)
            above[b] = centre >= rate / 2.0
            from[b] = (f0 / binHz).toInt().coerceIn(1, SIZE / 2 - 1)
            to[b] = (f1 / binHz).toInt().coerceIn(from[b], SIZE / 2 - 1)
            // Narrower than a bin: read between the two nearest ones.
            if (from[b] == to[b]) {
                val c = (f0 + f1) / 2 / binHz
                from[b] = c.toInt().coerceIn(0, SIZE / 2 - 2)
                between[b] = (c - from[b]).toFloat().coerceIn(0f, 1f)
                to[b] = -1
            }
        }
    }

    fun add(v: Float) {
        if (factor == 1) { push(v, 0f); return }
        if (held < factor / 2) firstHalf += v else secondHalf += v
        if (++held < factor) return
        val a = firstHalf * 2 / factor
        val b = secondHalf * 2 / factor
        held = 0; firstHalf = 0f; secondHalf = 0f
        push((a + b) / 2, (a - b) / 2)
    }

    private fun push(v: Float, d: Float) {
        val at = (written % SIZE).toInt()
        ring[at] = v; detail[at] = d
        written++
        // Frame n shows the moment n / FPS, in the middle of its window.
        while (written >= frame * rate / SongSpectrum.FPS + SIZE / 2) { measure(frame * rate / SongSpectrum.FPS); frame++ }
    }

    private fun measure(centre: Long) {
        val start = centre - SIZE / 2
        var top = 0f
        for (i in 0 until SIZE) {
            val s = start + i
            // Before the song's first sample there's silence.
            val at = if (s < 0) -1 else (s % SIZE).toInt()
            re[i] = if (at < 0) 0f else ring[at] * window[i]
            im[i] = 0f
            if (at >= 0) top += detail[at] * detail[at]
        }
        fft.transform(re, im)
        val norm = 4f / SIZE // Hann coherent gain, as in Analyzer
        fun mag(k: Int) = sqrt(re[k] * re[k] + im[k] * im[k]) * norm
        // The top octave's loudness as the loudest of its bins would have it (noise-like sound).
        val high = sqrt(top / SIZE) * HIGH_BIN
        for (b in 0 until bands) {
            val level = when {
                above[b] -> high
                to[b] < 0 -> mag(from[b]) * (1 - between[b]) + mag(from[b] + 1) * between[b]
                else -> { var m = 0f; for (k in from[b]..to[b]) m = max(m, mag(k)); m }
            }
            levels[b] = Analyzer.shown(level, tilt[b])
        }
        result.add(levels)
    }

    /** The end of the song: the last frames, with silence after it. */
    fun finish(): SongSpectrum {
        repeat(SIZE / 2) { push(0f, 0f) }
        return result.trimmed()
    }

    private companion object {
        const val SIZE = 1024
        /** Loudest bin of noise compared with the noise as a whole, for [SIZE] and a Hann window. */
        const val HIGH_BIN = 0.2f
    }
}

/**
 * The spectrum of songs the audio chip plays by itself.
 *
 * There's no signal to look at then, and taking the song away from the chip just to have one would
 * cost far more than the picture is worth. So the song that's playing is decoded once, in a second or
 * so, on the efficiency cores, into a [SongSpectrum] of a few dozen kilobytes; from then on the
 * visualizer only looks up the moment that's playing.
 *
 * Only ever the playing song, and only while a visualizer is on screen: whoever shows one asks
 * ([request]) and says when it's gone ([cancel]). Nothing is prepared ahead. The files are kept in
 * the cache, at most [MAX_CACHE_BYTES], the ones not used for longest going first.
 */
object SpectrumIndex {
    private const val MAGIC = 0x4C545350 // "LTSP"
    private const val VERSION = 1
    internal const val MAX_CACHE_BYTES = 50L * 1024 * 1024
    /** An hours-long mix isn't worked through to its end. */
    private const val MAX_SECONDS = 3 * 3600

    private lateinit var root: File
    private val memory = LruCache<String, SongSpectrum>(4)
    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            NativeDsp.markCurrentThread(NativeDsp.THREAD_BACKGROUND)
            r.run()
        }, "ltots-spec-index").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread + com.ltots.app.CrashReport.guard("song spectrum"))

    /** The song being worked on, and how much of it there is. */
    private class Making(val key: String, val job: Job) { @Volatile var part: SongSpectrum? = null }
    @Volatile private var making: Making? = null

    private val _ready = MutableStateFlow(0)
    /** Goes up whenever a song's spectrum is finished. */
    val ready: StateFlow<Int> = _ready

    fun init(context: Context) {
        root = File(context.cacheDir, "ltots/spec")
    }

    /** Whether a song's file can be read twice: one on the phone, not a stream. */
    fun canIndex(uri: Uri): Boolean = uri.scheme == "content" || uri.scheme == "file"

    /** The song's spectrum if it's in memory, as far as it has got (cheap, for every frame). */
    fun peek(uri: Uri): SongSpectrum? {
        val key = uri.toString()
        return memory.get(key) ?: making?.takeIf { it.key == key }?.part
    }

    /** For a visualizer on screen: makes [uri]'s spectrum, unless it's there. Whatever else was being made is dropped. */
    @Synchronized
    fun request(context: Context, uri: Uri) {
        if (!canIndex(uri) || !::root.isInitialized) return
        val key = uri.toString()
        if (memory.get(key) != null || making?.let { it.key == key && it.job.isActive } == true) return
        making?.job?.cancel()
        val app = context.applicationContext
        val job = Job()
        val m = Making(key, job)
        making = m
        scope.launch(job) {
            try {
                val goOn = { job.isActive && AppVisibility.foreground.value }
                val s = load(uri) ?: decode(app, uri, goOn) { m.part = it }?.also { runCatching { save(uri, it) } }
                if (s != null) { memory.put(key, s); _ready.value++ }
            } finally {
                done(m)
            }
        }
    }

    @Synchronized
    private fun done(m: Making) {
        m.job.cancel()
        if (making === m) making = null
    }

    /** No visualizer shows [uri] any more: what isn't finished is dropped at once. */
    @Synchronized
    fun cancel(uri: Uri) {
        making?.takeIf { it.key == uri.toString() }?.let { done(it) }
    }

    // ---- files ---------------------------------------------------------------------------------

    private fun file(uri: Uri) = File(
        root, MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray()).joinToString("") { "%02x".format(it) } + ".spec",
    )

    private fun load(uri: Uri): SongSpectrum? {
        val f = file(uri)
        if (!f.exists()) return null
        val s = runCatching {
            DataInputStream(GZIPInputStream(f.inputStream()).buffered()).use { read(it) }
        }.getOrNull()
        if (s == null) f.delete() else f.setLastModified(System.currentTimeMillis()) // used just now
        return s
    }

    internal fun read(s: DataInputStream): SongSpectrum {
        require(s.readInt() == MAGIC && s.readInt() == VERSION && s.readInt() == SongSpectrum.BANDS && s.readInt() == SongSpectrum.FPS)
        val n = s.readInt()
        require(n in 1..MAX_SECONDS * SongSpectrum.FPS)
        return SongSpectrum(ByteArray(n * SongSpectrum.BANDS).also { s.readFully(it) }, n)
    }

    internal fun write(s: DataOutputStream, spec: SongSpectrum) {
        s.writeInt(MAGIC); s.writeInt(VERSION); s.writeInt(SongSpectrum.BANDS); s.writeInt(SongSpectrum.FPS)
        s.writeInt(spec.frames)
        s.write(spec.data, 0, spec.frames * SongSpectrum.BANDS)
    }

    private fun save(uri: Uri, spec: SongSpectrum) {
        if (spec.frames == 0) return
        root.mkdirs()
        val f = file(uri)
        val tmp = File(root, f.name + ".tmp")
        DataOutputStream(GZIPOutputStream(tmp.outputStream()).buffered()).use { write(it, spec) }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        trim(root, MAX_CACHE_BYTES)
    }

    /** Deletes the files in [dir] not used for longest until the rest fit in [max] bytes. */
    internal fun trim(dir: File, max: Long) {
        val files = dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var sum = 0L
        for (f in files) {
            sum += f.length()
            if (sum > max) f.delete()
        }
    }

    // ---- decoding ------------------------------------------------------------------------------

    /** Decodes the song, handing [onStart] the spectrum as soon as there is one to look into. Null if given up or unreadable. */
    private fun decode(context: Context, uri: Uri, goOn: () -> Boolean, onStart: (SongSpectrum) -> Unit): SongSpectrum? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            // Not a real-time job: whatever plays comes first.
            runCatching { fmt.setInteger(MediaFormat.KEY_PRIORITY, 1) }
            codec.configure(fmt, null, null, 0)
            codec.start()

            var channels = max(1, fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var builder: SongSpectrumBuilder? = null
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                if (!goOn()) return null
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    channels = max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else if (o >= 0) {
                    idle = 0
                    val b = builder ?: SongSpectrumBuilder(rate).also { builder = it; onStart(it.result) }
                    val buf = codec.getOutputBuffer(o)!!
                    buf.position(info.offset).limit(info.offset + info.size)
                    feed(b, buf.order(ByteOrder.nativeOrder()), channels, encoding)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    if (b.result.frames >= MAX_SECONDS * SongSpectrum.FPS) break
                } else if (inputDone && ++idle > MAX_IDLE) break // a broken file that never says it's over
            }
            return builder?.finish()?.takeIf { it.frames > 0 }
        } catch (_: Exception) {
            return null // unreadable, or a format this phone can't decode here: the soft fallback stays
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    private const val TIMEOUT_US = 10_000L
    private const val MAX_IDLE = 300

    private fun feed(b: SongSpectrumBuilder, buf: ByteBuffer, channels: Int, encoding: Int) {
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val fb = buf.asFloatBuffer()
            repeat(fb.remaining() / channels) {
                var m = 0f
                repeat(channels) { m += fb.get() }
                b.add(m / channels)
            }
        } else {
            val sb = buf.asShortBuffer()
            val k = 1f / (32768f * channels)
            repeat(sb.remaining() / channels) {
                var m = 0
                repeat(channels) { m += sb.get() }
                b.add(m * k)
            }
        }
    }
}

/**
 * The bars while there's no live signal: from the song's [SongSpectrum] with the EQ's curve on top,
 * or, while that isn't there (the first moment of a song, a stream), a quiet movement on the beat.
 * Going from one to the other is a short fade. One per visualizer; draws nothing itself.
 */
internal class IndexedBars(private val bands: Int) {
    private val song = FloatArray(bands)
    private val shape = FloatArray(bands) { i ->
        // Highest in the low mids, falling off to the treble.
        val x = (i + 0.5f) / bands
        0.34f * (1f - x).pow(0.8f) * (0.55f + 0.45f * minOf(1f, x * 5f))
    }
    private val lift = FloatArray(bands)
    private var liftFor: EqState? = null
    /** 0: all fallback, 1: all from the song. */
    private var blend = 0f

    /** Forget where the fade was (the live signal took over). */
    fun reset() { blend = 0f }

    /**
     * Fills [post] (and [pre], before the EQ) for the song's moment [posMs]. [pulse]: the beat, 0..1,
     * when it's known. [dt]: seconds since the last frame. Returns whether the song's own is shown.
     */
    fun fill(spec: SongSpectrum?, posMs: Long, eq: EqState, eqNeutral: Boolean, pulse: Float, dt: Float, post: FloatArray, pre: FloatArray): Boolean {
        val have = spec != null && spec.sample(posMs, song)
        blend = (if (have) blend + dt / FADE_S else blend - dt / FADE_S).coerceIn(0f, 1f)
        if (eq !== liftFor) measure(eq, eqNeutral)
        val s = posMs / 1000f
        for (b in 0 until bands) {
            // Without the song's own: slow waves through the shape, up a little on each beat.
            val soft = if (blend >= 1f) 0f else
                shape[b] * (0.72f + 0.16f * kotlin.math.sin(s * 2.1f + b * 9f / bands) + 0.12f * kotlin.math.sin(s * 3.7f - b * 17f / bands)) * (1f + 0.5f * pulse)
            val own = if (have) song[b] else soft
            val v = soft + (own - soft) * blend
            pre[b] = v
            // (Silence stays silence, however much the EQ lifts it.)
            post[b] = if (v <= 0.004f) v else (v + lift[b]).coerceIn(0f, 1f)
        }
        return have
    }

    /** How far the EQ moves each bar. */
    private fun measure(eq: EqState, neutral: Boolean) {
        liftFor = eq
        if (neutral) { lift.fill(0f); return }
        val fs = 48_000.0
        val filters = EqSmooth.filters(eq).map { BiquadCoefs.design(it, fs) }
        val gain = EqMath.inputGainDb(eq, fs)
        for (b in 0 until bands) lift[b] = ((EqMath.responseDb(filters, SpectrumFrame.bandFreq(b, bands), fs) + gain) / Analyzer.RANGE_DB).toFloat()
    }

    private companion object {
        const val FADE_S = 0.35f
    }
}

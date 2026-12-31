package com.ltots.app.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * First stage of LToTS' sound path:
 *  - reads any PCM the decoder gives (16/24/32-bit or float) and outputs 32-bit float;
 *  - runs every EQ band as a double-precision biquad;
 *  - applies preamp + automatic headroom;
 *  - when the EQ changes mid-song, crossfades from the old settings to the new ones over
 *    ~20 ms so dragging a band never clicks;
 *  - knows which song it is processing (from Media3's stream metadata) and uses that song's
 *    own EQ from its first sample;
 *  - copies the signal before and after the EQ to the analyzer for the live view;
 *  - with nothing to change it only converts the samples (no trip through 64-bit), or, where every
 *    stage has nothing to do ([LToTSProcessorChain]), hands the decoder's own bytes on as they are.
 *    A live view that opens then only has the samples copied to it: the output isn't set up again,
 *    so nothing is heard, and the song isn't decoded a second time to have something to show.
 */
@UnstableApi
class EqProcessor(
    private val analyzerTap: AnalyzerTap,
    @Volatile var source: SoundSource = StaticSoundSource(),
) : BaseAudioProcessor() {

    private class Plan(val sections: Array<Section>, val gain: Double, val state: EqState) {
        /** For the native cascade: every section's coefficients, and room for their memory. */
        val coefs = DoubleArray(sections.size * 5).also { k ->
            sections.forEachIndexed { i, s ->
                val c = s.coefs
                k[i * 5] = c.b0; k[i * 5 + 1] = c.b1; k[i * 5 + 2] = c.b2; k[i * 5 + 3] = c.a1; k[i * 5 + 4] = c.a2
            }
        }
        val memory = DoubleArray(sections.sumOf { it.channels * 2 })
    }

    private var plan: Plan? = null
    /** Previous plan while a crossfade is running. */
    private var fadingFrom: Plan? = null
    private var fadePos = 0
    private val fadeLen get() = (sampleRate / 50).coerceAtLeast(64) // 20 ms

    private var seenVersion = -1
    private var mediaId: String? = null
    private var channels = 2
    private var sampleRate = 48000
    private var inEncoding = C.ENCODING_PCM_16BIT
    private var scratch = DoubleArray(0)
    private var fadeScratch = DoubleArray(0)
    private var outScratch = FloatArray(0)
    private var shorts = ShortArray(0)
    private var floats = FloatArray(0)
    private var ints = IntArray(0)

    /** The song currently flowing through (for tests and diagnostics). */
    val currentMediaId: String? get() = mediaId

    /**
     * True for the player's own EQ (set by AudioEngine): it's the first stage on the audio
     * thread, so it keeps that thread on the right cores (see [EfficiencyCores]).
     */
    var drivesCores = false

    /** Whether the sound may go through untouched, in the decoder's format (set by [LToTSProcessorChain]; null: never). */
    internal var mayBypass: (() -> Boolean)? = null
    /** What [mayBypass] said for the format set up last, and what holds for the sound coming through now. */
    private var nextUntouched = false
    @Volatile internal var untouched = false; private set

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT &&
            enc != C.ENCODING_PCM_24BIT && enc != C.ENCODING_PCM_32BIT
        ) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        nextUntouched = mayBypass?.invoke() == true
        if (nextUntouched) return inputAudioFormat
        return AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, C.ENCODING_PCM_FLOAT)
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val fmt = inputAudioFormat
        val formatChanged = fmt.sampleRate != sampleRate || fmt.channelCount != channels
        sampleRate = fmt.sampleRate
        channels = fmt.channelCount
        inEncoding = fmt.encoding
        val newId = StreamIds.mediaIdOf(streamMetadata) ?: mediaId
        // A new song starting right after the previous one (gapless): keep the filters'
        // memory so the join stays seamless. A seek or format change starts clean.
        val gapless = newId != mediaId && streamMetadata.positionOffsetUs == 0L && !formatChanged
        mediaId = newId
        untouched = nextUntouched
        if (untouched) {
            // The bytes go on as they are. Only what the Sound page, the USB routing and a live view
            // go by is noted, and the player's thread is put on its cores.
            plan = null
            fadingFrom = null
            seenVersion = -1
            if (fmt != AudioFormat.NOT_SET) {
                analyzerTap.onFormat(sampleRate, channels, inEncoding, inEncoding)
                analyzerTap.onFlush(streamMetadata.positionOffsetUs)
            }
            if (drivesCores) EfficiencyCores.onAudioThread()
            return
        }
        val newPlan = buildPlan(source.eqFor(mediaId), previous = if (gapless) plan else null)
        if (!gapless) newPlan.sections.forEach { it.reset() }
        plan = newPlan
        fadingFrom = null
        seenVersion = source.version
        analyzerTap.onFormat(sampleRate, channels, inEncoding, C.ENCODING_PCM_FLOAT)
        analyzerTap.onFlush(streamMetadata.positionOffsetUs)
    }

    override fun onReset() {
        nextUntouched = false
        untouched = false
        plan = null
        fadingFrom = null
        mediaId = null
        seenVersion = -1
    }

    /** Settings changed while playing: switch with a short crossfade. */
    private fun maybeUpdate() {
        val v = source.version
        if (v == seenVersion) return
        seenVersion = v
        val want = source.eqFor(mediaId)
        val cur = plan
        if (cur != null && cur.state == want) return
        val next = buildPlan(want, previous = cur)
        if (cur != null) {
            fadingFrom = cur
            fadePos = 0
        }
        plan = next
    }

    private fun buildPlan(state: EqState, previous: Plan?): Plan {
        val fs = sampleRate.toDouble()
        val old = previous?.sections?.associateBy { it.id }
        // The filters that play the smooth curve (see EqSmooth): overlapping knobs blend.
        val active = if (state.enabled) EqSmooth.filters(state) else emptyList()
        val sections = active.mapNotNull { band ->
            val coefs = BiquadCoefs.design(band, fs)
            if (coefs === BiquadCoefs.IDENTITY) return@mapNotNull null
            // New filter objects, but starting from the old ones' memory, so the faded-in
            // path is already "warmed up" and doesn't ring.
            Section(band.id, channels).also { s ->
                s.coefs = coefs
                old?.get(band.id)?.let { o -> if (o.channels == channels) s.copyStateFrom(o) }
            }
        }.toTypedArray()
        val gain = 10.0.pow(EqMath.inputGainDb(state, fs) / 20.0)
        return Plan(sections, gain, state)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val timed = drivesCores && run { EfficiencyCores.onAudioThread(); EfficiencyCores.measuring }
        val started = if (timed) System.nanoTime() else 0L
        val ch = channels
        val inBytes = when (inEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4
        }
        val frames = inputBuffer.remaining() / (inBytes * ch)
        val n = frames * ch
        if (untouched) {
            handOn(inputBuffer, n, frames)
            if (timed) EfficiencyCores.onBlockDone(System.nanoTime() - started, frames * 1_000_000_000L / sampleRate)
            return
        }
        if (plan == null) plan = buildPlan(source.eqFor(mediaId), null)
        maybeUpdate()

        if (outScratch.size < n) outScratch = FloatArray(n)
        if (fadingFrom == null && plan!!.let { it.sections.isEmpty() && it.gain == 1.0 }) {
            passOn(inputBuffer, n, frames)
            if (timed) EfficiencyCores.onBlockDone(System.nanoTime() - started, frames * 1_000_000_000L / sampleRate)
            return
        }
        if (scratch.size < n) scratch = DoubleArray(n)
        val x = scratch
        readAll(inputBuffer, x, n)
        // Skip any stray partial frame so the buffer is fully consumed.
        inputBuffer.position(inputBuffer.limit())

        // The live view only needs the signal while it's on screen; with the screen off the
        // audio thread does no work for it at all (the tap is suspended by the power governor
        // the moment the screen goes dark, even if a view is still attached).
        val tap = analyzerTap
        val watching = tap.watching
        if (watching) tap.prepareWrite()
        if (watching) {
            for (f in 0 until frames) {
                var m = 0.0
                val base = f * ch
                for (c in 0 until ch) m += x[base + c]
                tap.writePre((m / ch).toFloat())
            }
        }

        val p = plan!!
        val from = fadingFrom
        // Crossfade from the previous settings (only for the frames still inside the fade).
        var fadeFrames = 0
        if (from != null) {
            fadeFrames = minOf(frames, fadeLen - fadePos)
            val m = fadeFrames * ch
            if (fadeScratch.size < m) fadeScratch = DoubleArray(m)
            System.arraycopy(x, 0, fadeScratch, 0, m)
            runPlan(from, fadeScratch, fadeFrames)
        }
        runPlan(p, x, frames)
        if (from != null) {
            val old = fadeScratch
            val fl = fadeLen.toDouble()
            for (f in 0 until fadeFrames) {
                val t = (fadePos + f + 1) / fl
                val base = f * ch
                for (c in 0 until ch) {
                    val i = base + c
                    x[i] = old[i] + (x[i] - old[i]) * t
                }
            }
            fadePos += fadeFrames
            if (fadePos >= fadeLen) fadingFrom = null
        }

        val o = outScratch
        for (i in 0 until n) o[i] = x[i].toFloat()
        if (watching) {
            for (f in 0 until frames) {
                var m = 0.0
                val base = f * ch
                for (c in 0 until ch) m += x[base + c]
                tap.writePost((m / ch).toFloat())
            }
        }
        tap.commit(frames)

        val out = replaceOutputBuffer(n * 4).order(ByteOrder.nativeOrder())
        out.asFloatBuffer().put(o, 0, n)
        out.position(0).limit(n * 4)
        guardStability(p)
        if (timed) EfficiencyCores.onBlockDone(System.nanoTime() - started, frames * 1_000_000_000L / sampleRate)
    }

    /**
     * No stage has anything to do: the bytes, in one copy (they can't be handed on without it: the
     * decoder takes its buffer back before the phone has played it). The samples are only looked at
     * while a live view is open, and then only to copy them there.
     */
    private fun handOn(input: ByteBuffer, n: Int, frames: Int) {
        val tap = analyzerTap
        if (tap.watching) {
            if (outScratch.size < n) outScratch = FloatArray(n)
            val at = input.position()
            readFloats(input, outScratch, n)
            input.position(at)
            show(outScratch, frames)
        }
        tap.commit(frames)
        replaceOutputBuffer(input.remaining()).put(input).flip()
    }

    /** The samples in [o], mixed down, to the live view: the same before the EQ as after it. */
    private fun show(o: FloatArray, frames: Int) {
        val tap = analyzerTap
        tap.prepareWrite()
        val ch = channels
        var i = 0
        for (f in 0 until frames) {
            var m = 0f
            for (c in 0 until ch) m += o[i++]
            m /= ch
            tap.write(m, m)
        }
    }

    /** Nothing to change: the samples as they are, only as 32-bit float (which holds them exactly). */
    private fun passOn(input: ByteBuffer, n: Int, frames: Int) {
        val o = outScratch
        readFloats(input, o, n)
        input.position(input.limit())
        val tap = analyzerTap
        if (tap.watching) show(o, frames)
        tap.commit(frames)
        val out = replaceOutputBuffer(n * 4).order(ByteOrder.nativeOrder())
        out.asFloatBuffer().put(o, 0, n)
        out.position(0).limit(n * 4)
    }

    /**
     * Gain, then every filter section in turn, sample by sample. (Running all the sections
     * on one sample before moving on lets the processor overlap their work; it measured faster
     * than filtering the block one section at a time.)
     */
    private fun runPlan(p: Plan, x: DoubleArray, frames: Int) {
        val n = frames * channels
        val g = p.gain
        val secs = p.sections
        if (secs.isEmpty()) {
            if (g != 1.0) for (i in 0 until n) x[i] *= g
            return
        }
        val ch = channels
        if (NativeDsp.available) {
            // Native: the whole cascade without a call per sample (and on ARM, left and right
            // together). The sections' memory goes in and comes back out around it.
            val mem = p.memory
            var o = 0
            for (s in secs) { s.saveTo(mem, o); o += 2 * s.channels }
            NativeDsp.cascade(x, frames, ch, g, p.coefs, mem, secs.size)
            o = 0
            for (s in secs) { s.loadFrom(mem, o); o += 2 * s.channels }
            return
        }
        var i = 0
        for (f in 0 until frames) {
            for (c in 0 until ch) {
                var y = x[i] * g
                for (s in secs.indices) y = secs[s].process(y, c)
                x[i] = y
                i++
            }
        }
    }

    /** Like [readAll], straight to 32-bit float. */
    private fun readFloats(b: ByteBuffer, x: FloatArray, n: Int) {
        b.order(ByteOrder.LITTLE_ENDIAN)
        when (inEncoding) {
            C.ENCODING_PCM_16BIT -> {
                if (shorts.size < n) shorts = ShortArray(n)
                b.asShortBuffer().get(shorts, 0, n)
                val s = shorts
                for (i in 0 until n) x[i] = s[i] / 32768f
            }
            C.ENCODING_PCM_FLOAT -> {
                b.asFloatBuffer().get(x, 0, n)
                for (i in 0 until n) if (!x[i].isFinite()) x[i] = 0f
            }
            C.ENCODING_PCM_24BIT -> {
                var pos = b.position()
                for (i in 0 until n) {
                    val lo = b.get(pos).toInt() and 0xFF
                    val mid = b.get(pos + 1).toInt() and 0xFF
                    val hi = b.get(pos + 2).toInt()
                    x[i] = ((hi shl 16) or (mid shl 8) or lo) / 8388608f
                    pos += 3
                }
            }
            else -> {
                if (ints.size < n) ints = IntArray(n)
                b.asIntBuffer().get(ints, 0, n)
                val s = ints
                for (i in 0 until n) x[i] = s[i] / 2147483648f
            }
        }
    }

    private fun readAll(b: ByteBuffer, x: DoubleArray, n: Int) {
        b.order(ByteOrder.LITTLE_ENDIAN)
        when (inEncoding) {
            C.ENCODING_PCM_16BIT -> {
                if (shorts.size < n) shorts = ShortArray(n)
                b.asShortBuffer().get(shorts, 0, n)
                val s = shorts
                for (i in 0 until n) x[i] = s[i] / 32768.0
            }
            C.ENCODING_PCM_FLOAT -> {
                if (floats.size < n) floats = FloatArray(n)
                b.asFloatBuffer().get(floats, 0, n)
                val s = floats
                for (i in 0 until n) { val v = s[i].toDouble(); x[i] = if (v.isFinite()) v else 0.0 }
            }
            C.ENCODING_PCM_24BIT -> {
                var pos = b.position()
                for (i in 0 until n) {
                    val lo = b.get(pos).toInt() and 0xFF
                    val mid = b.get(pos + 1).toInt() and 0xFF
                    val hi = b.get(pos + 2).toInt()
                    x[i] = ((hi shl 16) or (mid shl 8) or lo) / 8388608.0
                    pos += 3
                }
            }
            else -> {
                if (ints.size < n) ints = IntArray(n)
                b.asIntBuffer().get(ints, 0, n)
                val s = ints
                for (i in 0 until n) x[i] = s[i] / 2147483648.0
            }
        }
    }

    /** A filter must never get stuck on NaN/infinity (that would silence the song for good). */
    private fun guardStability(p: Plan) {
        for (s in p.sections) if (!s.isFinite()) s.reset()
    }

    internal class Section(val id: Long, val channels: Int) {
        var coefs: BiquadCoefs = BiquadCoefs.IDENTITY
        private val z1 = DoubleArray(channels)
        private val z2 = DoubleArray(channels)

        fun process(x: Double, c: Int): Double {
            val k = coefs
            val y = k.b0 * x + z1[c]
            z1[c] = k.b1 * x - k.a1 * y + z2[c]
            z2[c] = k.b2 * x - k.a2 * y
            return y
        }

        /** Memory as z1 per channel then z2 per channel, at [at] (the native cascade's layout). */
        fun saveTo(m: DoubleArray, at: Int) {
            z1.copyInto(m, at); z2.copyInto(m, at + channels)
        }

        fun loadFrom(m: DoubleArray, at: Int) {
            m.copyInto(z1, 0, at, at + channels); m.copyInto(z2, 0, at + channels, at + 2 * channels)
        }

        fun copyStateFrom(o: Section) {
            o.z1.copyInto(z1); o.z2.copyInto(z2)
        }

        fun isFinite(): Boolean {
            for (c in 0 until channels) if (!z1[c].isFinite() || !z2[c].isFinite()) return false
            return true
        }

        fun reset() {
            z1.fill(0.0); z2.fill(0.0)
        }
    }
}

package com.ltots.app.audio

import android.content.Context
import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.lang.ref.WeakReference

/**
 * The audio output, with buffers that grow while the screen is off — in Kotlin (the phone's
 * audio buffer) and in the native processors (the block they work in).
 *
 * When LToTS has to process the sound itself (your EQ, pitch or speed), the processor wakes up
 * each time the phone's audio buffer runs low. With the screen on that buffer holds about half
 * a second, so EQ and pitch changes are heard right away. With the screen off nobody moves a
 * slider, so it's let out to [LONG_MS]: Media3's dynamic scheduling then sleeps for a second
 * between wake-ups instead of ≈0.25 s, and each wake-up fills the buffer in one go. (A second is
 * the longest Media3 ever sleeps. Making it longer was tried: it saves next to nothing, and a pause
 * then shows a place in the song that's seconds off, because Media3 says where it last woke up.) Pausing, skipping and seeking still act at once (they clear the buffer), and
 * the volume and headphone unplugging aren't affected at all.
 *
 * At the same time the native side moves from [NativeDsp.SHORT_BLOCK_FRAMES] to
 * [NativeDsp.LONG_BLOCK_FRAMES]: Rubber Band gets 8× bigger blocks per call and the tape
 * resampler compacts its input 8× less often, so each wake-up is a few long, cache-friendly
 * runs rather than many short ones.
 *
 * The phone's buffer is made big once, when the output is created, and only the part that's
 * used changes, so switching never interrupts the music. Direct playback (the audio chip playing
 * by itself) has its own, much larger buffer and is left alone.
 */
@UnstableApi
object ScreenOffBuffer {
    /** What the buffer holds with the screen on (Media3's usual size). */
    const val SHORT_MS = 500
    /** What it holds with the screen off (or LToTS in the background). */
    const val LONG_MS = 8000

    /** One player's audio output. */
    private class Slot {
        /** The output, while LToTS can size its buffer (not during direct playback). */
        @Volatile var track = WeakReference<AudioTrack>(null)
        /** The output, whichever way it plays. */
        @Volatile var any = WeakReference<AudioTrack>(null)
        @Volatile var sampleRate = 48000

        fun apply() {
            val t = track.get() ?: return
            runCatching {
                val frames = (sampleRate.toLong() * (if (long) LONG_MS else SHORT_MS) / 1000).toInt()
                t.setBufferSizeInFrames(frames.coerceAtMost(t.bufferCapacityInFrames))
            }
        }
    }

    /** The player's, and the second one's that plays a song out under the next (Crossfade). */
    private val main = Slot()
    private val fading = Slot()
    @Volatile private var long = false

    /** Whether the long buffers are in use now. */
    val isLong: Boolean get() = long

    /** Media3's audio output, with room for the long buffer. [crossfade]: for the second player. */
    fun provider(context: Context, crossfade: Boolean = false): AudioOutputProvider {
        val slot = if (crossfade) fading else main
        val sizes = DefaultAudioTrackBufferSizeProvider.Builder()
            .setTargetPcmBufferDurationUs(LONG_MS * 1000)
            .build()
        val inner = AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackBufferSizeProvider(sizes)
            .build()
        return object : ForwardingAudioOutputProvider(inner) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val out = super.getAudioOutput(config)
                if (out is AudioTrackAudioOutput && !out.isOffloadedPlayback) {
                    slot.sampleRate = out.sampleRate.takeIf { it > 0 } ?: 48000
                    slot.track = WeakReference(out.audioTrack)
                    slot.apply()
                } else slot.track = WeakReference(null)
                slot.any = WeakReference((out as? AudioTrackAudioOutput)?.audioTrack)
                return out
            }
        }
    }

    /** Screen on: the short buffers; screen off: the long ones. */
    fun setLong(on: Boolean) {
        long = on
        NativeDsp.preferBlockFrames(if (on) NativeDsp.LONG_BLOCK_FRAMES else NativeDsp.SHORT_BLOCK_FRAMES)
        main.apply()
        fading.apply()
    }

    /** About how much audio the phone's buffer holds now, in ms (0 during direct playback). */
    fun queuedMs(): Long {
        val t = main.track.get() ?: return 0
        return runCatching { t.bufferSizeInFrames * 1000L / main.sampleRate }.getOrDefault(0)
    }

    /**
     * The delay behind the player's output that Android knows of, in ms: from where its mixer reads
     * to what the timestamps of the output itself say is being heard. Null when it can't tell (just
     * started, paused, or a phone without timestamps). Media3's position already allows for it.
     */
    fun knownDelayMs(): Int? {
        val t = main.any.get() ?: return null
        return runCatching {
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) return null
            val ts = AudioTimestamp()
            if (!t.getTimestamp(ts) || ts.framePosition <= 0) return null
            val rate = t.sampleRate
            val heard = ts.framePosition + (System.nanoTime() - ts.nanoTime) * rate / 1_000_000_000L
            val read = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            // (The read position is a 32-bit counter; the timestamp's isn't.)
            val ms = ((read - (heard and 0xFFFFFFFFL)) * 1000L / rate)
            ms.toInt().takeIf { it in 0..1000 }
        }.getOrNull()
    }

    /** How often the player's audio output has run dry since it was made (Android's own count). */
    fun underruns(): Int {
        val t = main.track.get() ?: return 0
        return runCatching { t.underrunCount }.getOrDefault(0)
    }
}

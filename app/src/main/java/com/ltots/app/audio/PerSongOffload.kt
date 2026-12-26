package com.ltots.app.audio

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelectorResult
import androidx.media3.exoplayer.upstream.BandwidthMeter

/**
 * Direct playback (offload), decided song by song.
 *
 * Media3 has one switch for the whole player, and queues the next song on the audio chip well
 * before the playing one ends. So a next song that needs LToTS's processing used to mean leaving
 * direct playback for the whole song before it, or hearing the start of it unprocessed. Here the
 * next song is set up for LToTS's own processing from its first sample while this one stays on
 * the chip: when two songs in a row are set up differently, Media3 plays the first one out to its
 * very end and only then changes over.
 *
 * Everything else is Media3's usual selector, and its switch still has the last word: with it
 * off, no song is played directly.
 *
 * [mayOffload] is asked on the player's playback thread, when a song is set up.
 */
@UnstableApi
internal class PerSongOffload(context: Context, private val mayOffload: (MediaItem) -> Boolean) : TrackSelector() {
    private val inner = DefaultTrackSelector(context)

    /** What the songs set up last were given, of those the chip was an option for (the latest few). */
    private val given = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 16
    }

    override fun selectTracks(
        rendererCapabilities: Array<out RendererCapabilities>,
        trackGroups: TrackGroupArray,
        periodId: MediaSource.MediaPeriodId,
        timeline: Timeline,
    ): TrackSelectorResult {
        val r = inner.selectTracks(rendererCapabilities, trackGroups, periodId, timeline)
        // (Media3's switch, as the playback thread knows it by now, and the chip itself are in here.)
        val offered = r.rendererConfigurations.any { it != null && it.offloadModePreferred != AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED }
        val window = timeline.getPeriodByUid(periodId.periodUid, Timeline.Period()).windowIndex
        val item = timeline.getWindow(window, Timeline.Window()).mediaItem
        if (!offered) { synchronized(given) { given.remove(key(item)) }; return r }
        val may = mayOffload(item)
        synchronized(given) { given[key(item)] = may }
        return if (may) r else withoutOffload(r)
    }

    private fun key(item: MediaItem) = "${item.mediaId}|${item.localConfiguration?.uri}"

    /**
     * Has these songs set up again if one of them was given something else than it would get now
     * (its sound was edited since). Songs for which nothing changed are left alone.
     */
    fun recheck(items: List<MediaItem>) {
        // Off: they're all set up again when it's switched on.
        if (inner.parameters.audioOffloadPreferences.audioOffloadMode == AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED) return
        val stale = items.any { item -> synchronized(given) { given[key(item)] }?.let { it != mayOffload(item) } == true }
        if (stale) invalidate(inner.parameters)
    }

    override fun init(listener: InvalidationListener, bandwidthMeter: BandwidthMeter) {
        super.init(listener, bandwidthMeter)
        inner.init(listener, bandwidthMeter)
    }

    override fun release() {
        inner.release()
        super.release()
    }

    override fun onSelectionActivated(info: Any?) = inner.onSelectionActivated(info)
    override fun onParametersActivated(parameters: TrackSelectionParameters?) = inner.onParametersActivated(parameters)
    override fun getParameters(): TrackSelectionParameters = inner.parameters
    override fun setParameters(parameters: TrackSelectionParameters) = inner.setParameters(parameters)
    override fun isSetParametersSupported(): Boolean = inner.isSetParametersSupported
    override fun setAudioAttributes(audioAttributes: AudioAttributes) = inner.setAudioAttributes(audioAttributes)
    override fun getRendererCapabilitiesListener(): RendererCapabilities.Listener? = inner.rendererCapabilitiesListener

    companion object {
        /** The same tracks, played through LToTS's processing. */
        internal fun withoutOffload(r: TrackSelectorResult): TrackSelectorResult {
            val configs = Array(r.length) { i ->
                r.rendererConfigurations[i]?.let { RendererConfiguration(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED, it.tunneling) }
            }
            return TrackSelectorResult(configs, r.selections, r.tracks, r.info)
        }
    }
}

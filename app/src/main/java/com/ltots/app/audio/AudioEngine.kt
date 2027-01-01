package com.ltots.app.audio

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.ltots.app.AppProcess
import com.ltots.app.data.AppSettings
import com.ltots.app.data.PlayLog
import com.ltots.app.data.ScreenOffEq
import com.ltots.app.data.ScreenOffPitch
import com.ltots.app.playback.ScreenState
import com.ltots.app.data.SongProfile
import com.ltots.app.data.StatsThread
import com.ltots.app.data.Store
import com.ltots.app.playback.PlaybackBridge
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * App-wide sound engine. Owns the processing chain, per-song profiles, pitch/speed, output
 * monitoring and bit-perfect routing.
 *
 * The audio thread reads settings through [SoundSource] (by song id), so each song gets its own
 * EQ and pitch from its first sample. The UI edits through the functions below; pitch changes
 * reach the audio instantly, speed changes are applied when a slider is released.
 *
 * It lives in two processes (see [com.ltots.app.AppProcess]). In `:playback` it is all of the
 * above. In the screen's process it's a mirror ([remote]): no player, no audio output, no
 * effects. The same functions change what the screen shows at once, save it, and pass it on to
 * `:playback`, whose state comes back into the same flows ([com.ltots.app.playback.PlaybackBridge]).
 */
@UnstableApi
object AudioEngine : SoundSource {
    /** This process only shows and passes on: the player is in `:playback`. Set once, by [init]. */
    @Volatile var remote = false
        internal set // (tests play both parts in turn)

    // Made on first use: never in a process that doesn't play.
    val tap by lazy { AnalyzerTap() }
    val eqProcessor by lazy { EqProcessor(tap, this) }
    val timePitch by lazy { TimePitchProcessor(this) }
    val outputStage by lazy { OutputStage() }
    /** The phone's own EQ, used instead of LToTS's when Battery EQ is on. */
    val phoneEq = PhoneEq()
    private val scope = MainScope()
    private val versionCounter = AtomicInteger(0)

    private lateinit var appContext: Context
    lateinit var output: OutputMonitor
        private set

    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val player: StateFlow<ExoPlayer?> = _player

    /**
     * True while the phone's audio chip is decoding and playing the music itself (offload):
     * nothing to process, so the main processor sleeps between big chunks of audio.
     */
    private val _direct = MutableStateFlow(false)
    val direct: StateFlow<Boolean> = _direct

    /**
     * True while the processor plays the song but LToTS has nothing to do with it, so the decoded
     * sound goes on untouched ([LToTSProcessorChain]) and nobody looks at it either. Once a live view
     * opens it's false: the samples are copied for it on their way, the song isn't decoded again.
     */
    private val _passedBy = MutableStateFlow(false)
    val passedBy: StateFlow<Boolean> = _passedBy

    /** Whether sound is actually coming out (the visualizer sleeps when it isn't). */
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    lateinit var settings: MutableStateFlow<AppSettings>
        private set
    lateinit var defaultEq: MutableStateFlow<EqState>
        private set

    /** Profile key (media id) of the song the UI shows as playing. */
    private val _songKey = MutableStateFlow<String?>(null)
    val songKey: StateFlow<String?> = _songKey

    /** File of the song that's playing (for its pre-made waveform and lyrics). */
    private val _songUri = MutableStateFlow<android.net.Uri?>(null)
    val songUri: StateFlow<android.net.Uri?> = _songUri

    private val _songProfile = MutableStateFlow<SongProfile?>(null)
    val songProfile: StateFlow<SongProfile?> = _songProfile

    lateinit var effectiveEq: StateFlow<EqState>
        private set

    private val _pitchCents = MutableStateFlow(0)
    val pitchCents: StateFlow<Int> = _pitchCents
    private val _speed = MutableStateFlow(1f)
    val speed: StateFlow<Float> = _speed
    private val _tape = MutableStateFlow(false)
    val tape: StateFlow<Boolean> = _tape

    private val _remoteInfo = MutableStateFlow(StreamInfo())
    /** What the audio path is doing right now (the Sound page). */
    val streamInfo: StateFlow<StreamInfo> get() = if (remote) _remoteInfo else tap.info

    /** Called when music starts playing, in the process with the screen. */
    @Volatile var onPlayingStarted: (() -> Unit)? = null
    /** Called when LToTS comes to the screen or leaves it, in the process that plays. */
    @Volatile var onFrontChanged: ((Boolean) -> Unit)? = null

    private var initialized = false

    /** [remote]: the player is in the other process, this one mirrors it. */
    fun init(context: Context, remote: Boolean = false) {
        if (initialized) return
        initialized = true
        this.remote = remote
        appContext = context.applicationContext
        settings = MutableStateFlow(Store.loadSettings())
        defaultEq = MutableStateFlow(Store.loadDefaultEq())
        output = OutputMonitor(appContext, mirror = remote)
        effectiveEq = combine(defaultEq, _songProfile) { def, prof -> prof?.eq ?: def }
            .stateIn(scope, SharingStarted.Eagerly, defaultEq.value)
        if (!settings.value.perSongPitchSpeed) loadGlobalPitchSpeed()
        if (remote) return
        outputStage.int16Output = settings.value.bitPerfectUsb
        output.onDeviceChanged = { reapplyBitPerfect(); measureDelay(); if (!_direct.value) latchFades() }
        scope.launch { tap.info.collect { reapplyBitPerfect() } }
        // Battery EQ follows every EQ change (edits, presets, a new song's own EQ) as it happens.
        scope.launch { effectiveEq.collect { syncPhoneEq() } }
        runCatching { PreRender.init(appContext) }
        EfficiencyCores.init(appContext)
        eqProcessor.drivesCores = true
        timePitch.drivesCores = true
        // Nothing may be coming through the EQ stage to notice a change by itself (the audio chip plays).
        EfficiencyCores.poke = ::pokeAudioThread
        tap.onWatched = { visualsFollow() }
        // The power governor, straight from the screen-off broadcast (before any coroutine runs):
        // non-essential DSP stops, the buffers grow, the audio thread moves to the efficiency cores.
        ScreenState.init(appContext)
        ScreenState.addListener(powerListener)
        // Screen on/off: the screen-off sound modes, pre-rendering (these can wait a moment).
        scope.launch { ScreenState.screenOn.collect { on -> runCatching { onScreen(on) } } }
        scope.launch { ScreenState.charging.collect { runCatching { onCharging() } } }
    }

    private fun changed() { versionCounter.incrementAndGet() }

    /**
     * The sound was changed by hand (EQ, pitch, speed, a setting, another user): heard at once,
     * so pre-rendered songs that no longer match go back to their own files.
     */
    private fun edited() {
        changed()
        refreshRendered(includeCurrent = true)
        recheckOffload()
        recheckChain()
    }

    /**
     * Another user became the one in use: their settings, default EQ and each song's own EQ,
     * pitch and speed take over at once (the playing song too).
     */
    fun reloadForUser() {
        if (!initialized) return
        if (remote) {
            settings.value = Store.loadSettings()
            defaultEq.value = Store.loadDefaultEq()
            _songProfile.value = _songKey.value?.let { Store.loadProfile(it) }
            showPitchSpeed()
            PlaybackBridge.reloadForUser()
            return
        }
        takeSettings(Store.loadSettings())
        defaultEq.value = Store.loadDefaultEq()
        syncPhoneEq()
        val item = _player.value?.currentMediaItem
        if (item != null) onSongChanged(item) else _songProfile.value = _songKey.value?.let { Store.loadProfile(it) }
        if (!settings.value.perSongPitchSpeed) {
            loadGlobalPitchSpeed()
            applySpeedToPlayer()
        }
        _player.value?.let { preloadAround(it) }
        edited()
        updateDirect()
        syncPhoneEq()
    }

    // ---- SoundSource (called on the audio thread) ------------------------------------------

    override val version: Int get() = versionCounter.get()

    override fun eqFor(mediaId: String?): EqState {
        if (!initialized) return EqState(enabled = false)
        // A pre-rendered file already has its EQ in it.
        if (mediaId != null && mediaId.endsWith(PreRender.ID_SUFFIX)) return EqState(enabled = false)
        // Battery EQ: the phone's own EQ shapes the sound, so LToTS's stays out of the way.
        // (Not in a room: the music leaves this phone before the phone's EQ could touch it.)
        if (phoneEqHandles && !com.ltots.app.rooms.RoomStream.active) return EqState(enabled = false)
        // Screen off with the EQ set to Off.
        if (leanEq == ScreenOffEq.OFF) return EqState(enabled = false)
        return mediaId?.let { profileNow(it) }?.eq ?: defaultEq.value
    }

    override fun pitchScaleFor(mediaId: String?): Double {
        if (!initialized) return 1.0
        if (mediaId != null && mediaId.endsWith(PreRender.ID_SUFFIX)) return 1.0
        if (leanPitch == ScreenOffPitch.OFF) return 1.0
        val s = settings.value
        if (!s.perSongPitchSpeed || mediaId == null) return scaleOf(_pitchCents.value, _speed.value, _tape.value)
        val p = profileNow(mediaId)
        return scaleOf(p?.pitchCents ?: 0, p?.speed ?: 1f, p?.tape ?: false)
    }

    /**
     * A song's own sound for the audio thread, which must never wait for the disk: from memory
     * only. Songs are read ahead ([preloadAround]); one that somehow wasn't plays with the
     * default sound for the moment it takes to read it in the background.
     */
    private fun profileNow(mediaId: String): SongProfile? {
        if (!Store.isProfileLoaded(mediaId)) preloadProfiles(listOf(mediaId))
        return Store.peekProfile(mediaId)
    }

    /** Reads these songs' own EQ, pitch and speed in the background; the sound follows once they're in. */
    fun preloadProfiles(mediaIds: Collection<String>) = Store.preloadProfiles(mediaIds) { changed(); scope.launch { recheckChain() } }

    /** The playing song and the ones either side of it: whichever plays next is ready. Player's thread. */
    private fun preloadAround(p: Player) {
        val around = intArrayOf(p.currentMediaItemIndex, p.nextMediaItemIndex, p.previousMediaItemIndex)
        preloadProfiles(around.filter { it in 0 until p.mediaItemCount }.map { p.getMediaItemAt(it).mediaId }.filter { it.isNotBlank() }.distinct())
    }

    override val preserveFormants: Boolean get() = initialized && settings.value.preserveFormants
    override val efficientPitch: Boolean get() = initialized &&
        (settings.value.efficientPitch || leanPitch == ScreenOffPitch.LIGHTER || leanPitch == ScreenOffPitch.LIGHTEST)
    override val lightestSpeed: Boolean get() = initialized && (settings.value.lightestSpeed || leanPitch == ScreenOffPitch.LIGHTEST)

    private fun scaleOf(cents: Int, speed: Float, tape: Boolean): Double =
        if (tape) speed.toDouble() else 2.0.pow(cents / 1200.0)

    // ---- player ----------------------------------------------------------------------------

    fun buildPlayer(context: Context): ExoPlayer {
        check(!remote) { "The player lives in ${AppProcess.PLAYBACK_SUFFIX}, not in the screen's process" }
        val chain = LToTSProcessorChain(eqProcessor, timePitch, outputStage, chainNeeds) { showPassedBy(untouched = it) }.also { playerChain = it }
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = buildSink(context, chain, com.ltots.app.rooms.RoomStream.provider(ScreenOffBuffer.provider(context)))
        }
        // Exact seeking: MP3s without a seek table (most VBR files) were seeked by an estimate, so
        // tapping a lyrics line (or the seek bar) landed a little off and the lyrics looked out
        // of step from there on. Index seeking finds the exact spot; files without a header that
        // says otherwise are treated as constant bitrate so long files still seek fast.
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory()
            .setMp3ExtractorFlags(androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
            .setConstantBitrateSeekingEnabled(true)
        // Songs lent by another phone in a room (Make this main) are read with LToTS's own client.
        val sources = com.ltots.app.rooms.RoomDataSource.Factory(
            androidx.media3.datasource.DefaultDataSource.Factory(context, com.ltots.app.playback.StreamSource.factory(context)))
        val p = ExoPlayer.Builder(context, renderers, androidx.media3.exoplayer.source.DefaultMediaSourceFactory(sources, extractors)
            .setLoadErrorHandlingPolicy(com.ltots.app.playback.StreamSource.patience))
            .setAudioAttributes(attributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Let the playback loop sleep until the audio output actually needs more data,
            // instead of waking every 10 ms.
            .experimentalSetDynamicSchedulingEnabled(true)
            .setLoadControl(com.ltots.app.playback.StreamSource.loadControl())
            // Direct playback is decided for each song on its own.
            .setTrackSelector(PerSongOffload(context, ::mayOffload).also { songOffload = it })
            .build()
        p.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = syncClock()
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                EfficiencyCores.onNewSong()
                playingItem = mediaItem
                // Between songs is when the screen-off sound modes switch (no gap mid-song).
                latchLean()
                onSongChanged(mediaItem)
                snapshotUpcoming()
                recheckChain()
                maybePreRender()
                // Read here (the player's thread), recorded on the stats thread (files and locks).
                val key = mediaItem?.mediaId?.takeIf { it.isNotBlank() }
                val md = mediaItem?.mediaMetadata
                val trackId = md?.extras?.getLong("trackId", -1L) ?: -1L
                val title = md?.title?.toString() ?: ""
                val artist = md?.artist?.toString() ?: ""
                val album = md?.albumTitle?.toString() ?: ""
                val duration = md?.durationMs ?: 0L
                val playing = p.isPlaying
                StatsThread.post { PlayLog.onSong(key, trackId, title, artist, album, duration, playing) }
                logSoon()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
                coresFollow()
                if (isPlaying) measureDelay()
                com.ltots.app.CrashReport.note("playing", isPlaying.toString())
                com.ltots.app.CrashReport.step(if (isPlaying) "playing" else "paused")
                // Nothing is heard while paused, so modes can switch right away.
                if (!isPlaying) latchLean()
                PowerStats.onPlaying(isPlaying)
                StatsThread.post { PlayLog.onPlaying(isPlaying) }
                logSoon()
                if (isPlaying) onPlayingStarted?.invoke()
            }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (p.shuffleModeEnabled) shuffleFromCurrent(p)
                playingItem = p.currentMediaItem
                updateDirect(); snapshotUpcoming(); keepRenderedFiles(); maybePreRender()
            }
            // Now the song's format is known: only from here on can it be said whether the audio chip plays it.
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = latchFades()
            override fun onRepeatModeChanged(repeatMode: Int) { snapshotUpcoming(); maybePreRender() }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                shuffledQueue = 0
                if (shuffleModeEnabled) shuffleFromCurrent(p)
                snapshotUpcoming()
                maybePreRender()
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) = syncPhoneEq()
        })
        _player.value = p
        pokeAudioThread()
        onSongChanged(p.currentMediaItem)
        applySpeedToPlayer()
        syncPhoneEq()
        if (initialized) Crossfade.attach(context, p)
        return p
    }

    private var logJob: Job? = null

    /**
     * While LToTS is on screen, the song that's playing goes into the history a moment after it
     * starts rather than at its next pause or change. Out of sight nothing is timed.
     */
    private fun logSoon() {
        logJob?.cancel()
        if (!appInFront || !_isPlaying.value) return
        logJob = scope.launch {
            delay(PlayLog.LOG_AFTER_MS + 200)
            StatsThread.post { PlayLog.tick() }
        }
    }

    /** Which queue the current shuffle order was made for (0: none). */
    private var shuffledQueue = 0

    /**
     * Shuffle starts at the song that's playing, then goes through the rest in random order. Left
     * to the player, that song lands somewhere in the middle of the order, and Back then runs
     * into songs that never played. This way Back retraces exactly what was played.
     */
    private fun shuffleFromCurrent(p: ExoPlayer) {
        val n = p.mediaItemCount
        if (n < 2) return
        // A pre-rendered copy swapped in is still the same queue.
        val queue = (0 until n).fold(n) { h, i -> 31 * h + p.getMediaItemAt(i).mediaId.substringBefore(PreRender.ID_SUFFIX).hashCode() }.let { if (it == 0) 1 else it }
        if (queue == shuffledQueue) return
        shuffledQueue = queue
        val cur = p.currentMediaItemIndex.coerceIn(0, n - 1)
        val order = intArrayOf(cur) + (0 until n).filter { it != cur }.shuffled().toIntArray()
        p.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
    }

    /** Media3's audio output with LToTS' processing chain (shared with the tests). */
    fun buildSink(
        context: Context,
        chain: LToTSProcessorChain,
        output: androidx.media3.exoplayer.audio.AudioOutputProvider? = null,
    ): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(chain)
            .setExperimentalAudioOffloadListener(object : ExoPlayer.AudioOffloadListener {
                override fun onOffloadedPlayback(offloaded: Boolean) {
                    _direct.value = offloaded
                    coresFollow()
                    PowerStats.onDirect(offloaded)
                }
            })
            .apply { if (output != null) setAudioOutputProvider(output) }
            .build()

    fun releasePlayer() {
        directJob?.cancel()
        logJob?.cancel()
        phoneEqRest?.cancel()
        phoneEq.release()
        phoneEqHandles = false
        _batteryEqActive.value = false
        _player.value?.release()
        _player.value = null
        songOffload = null
        playingItem = null
        nextItem = null
        chainJob?.cancel()
        delayJob?.cancel()
        playerChain = null
        _isPlaying.value = false
        _direct.value = false
        _passedBy.value = false
        syncClock()
        coresFollow()
    }

    /**
     * Whether the sound passes by with nobody looking: known when the output is set up ([untouched]),
     * and followed when a live view comes or goes. Any thread.
     */
    private fun showPassedBy(untouched: Boolean) {
        if (remote) return
        _passedBy.value = untouched && !tap.watching
    }

    /** A live view came or went, or the screen did. (Without a player there's nothing to say about its sound.) */
    private fun visualsFollow() {
        playerChain?.let { showPassedBy(it.eqBypassed) }
        suspendUnused()
    }

    /** Has the player's own thread look at [EfficiencyCores] now, whether any sound comes through LToTS or not. */
    private fun pokeAudioThread() {
        val looper = _player.value?.playbackLooper ?: return
        if (looper.thread.isAlive) android.os.Handler(looper).post { EfficiencyCores.onAudioThread() }
    }

    /** The audio thread's power hints are for while LToTS works on sound that's playing, and only then. */
    private fun coresFollow() = EfficiencyCores.setWorking(_isPlaying.value && !_direct.value)

    /** The song's own file (for a pre-rendered queue entry too). */
    private fun uriOf(item: MediaItem?): android.net.Uri? =
        PreRender.originalUri(item) ?: item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri

    /**
     * The upcoming songs as last seen on the main thread, for callers on any other thread
     * (ExoPlayer may only be touched on its own thread; it throws otherwise).
     */
    @Volatile private var upcomingSnapshot: List<android.net.Uri> = emptyList()

    private fun onPlayerThread(p: Player) = android.os.Looper.myLooper() == p.applicationLooper

    /** In the screen's process: its controller of the player in `:playback`. */
    private var remotePlayer: Player? = null
    private val viewed: Player? get() = _player.value ?: remotePlayer

    private val remoteListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                )
            ) lookAhead(player)
        }
    }

    private fun lookAhead(p: Player) {
        upcomingSnapshot = runCatching { readUpcoming(p, SNAPSHOT_COUNT) }.getOrDefault(emptyList())
    }

    /** Follows the queue through [p] (null: not connected). Main thread. */
    internal fun attachRemote(p: Player?) {
        if (!remote) return
        remotePlayer?.removeListener(remoteListener)
        remotePlayer = p
        p?.addListener(remoteListener)
        p?.let { lookAhead(it) }
    }

    /** Where the song is and how fast it plays. Main thread. */
    val positionMs: Long get() = viewed?.currentPosition ?: 0L
    val playingSpeed: Float get() = viewed?.playbackParameters?.speed ?: 1f

    /**
     * The moment of the song that everything drawn to the music shows now: what's being heard
     * (the player's position less the output's own delay), moved by the user's fine-tuning, and
     * [DISPLAY_LEAD_MS] ahead for the time a frame takes to reach the screen. The bars, the
     * song's spectrum worked out ahead and the cover's beat all go by it, so they move as one.
     */
    private fun visualFrom(posMs: Long, speed: Float): Long =
        posMs - ((output.delayMs.value + settings.value.visualSyncOffsetMs - DISPLAY_LEAD_MS) * speed).toLong()

    /** See [visualFrom]. Main thread. */
    val visualPositionMs: Long get() = visualFrom(positionMs, playingSpeed)

    /** Where the player was at a moment, to tell the position by on any thread. */
    private class Clock(val posMs: Long, val atMs: Long, val speed: Float, val moving: Boolean)
    @Volatile private var clock = Clock(0L, 0L, 1f, false)

    /** Notes where the player is: on each of its events, and now and then while a live view is open. Main thread. */
    internal fun syncClock() {
        val p = _player.value
        clock = if (p == null) Clock(0L, 0L, 1f, false)
        else Clock(p.currentPosition, SystemClock.elapsedRealtime(), p.playbackParameters.speed, p.isPlaying)
    }

    /** [visualPositionMs] for the thread that works out the live spectrum: it never asks the player. */
    internal fun visualClockMs(): Long {
        val c = clock
        val pos = if (c.moving) c.posMs + ((SystemClock.elapsedRealtime() - c.atMs) * c.speed).toLong() else c.posMs
        return visualFrom(pos, c.speed)
    }

    private const val DISPLAY_LEAD_MS = 16

    private var delayJob: Job? = null

    /** Works out the output's own delay once it has played for a moment (Android can't tell before). */
    private fun measureDelay() {
        if (remote) return
        delayJob?.cancel()
        delayJob = scope.launch {
            delay(1_500)
            output.measure(ScreenOffBuffer.knownDelayMs())
        }
    }

    /** Refreshes [upcomingSnapshot] and reads those songs' profiles ahead (main thread, whenever the queue or the song changes). */
    private fun snapshotUpcoming() {
        val p = _player.value ?: return
        upcomingSnapshot = runCatching { readUpcoming(p, SNAPSHOT_COUNT) }.getOrDefault(emptyList())
        nextItem = p.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { p.getMediaItemAt(it) }
        preloadAround(p)
    }

    private const val SNAPSHOT_COUNT = 3

    /**
     * The playing song and the next [count] - 1 in the queue. Safe from any thread: off the
     * player's thread it answers from the snapshot taken on the main thread.
     */
    fun upcomingUris(count: Int): List<android.net.Uri> {
        val p = viewed ?: return listOfNotNull(_songUri.value)
        if (!onPlayerThread(p)) return upcomingSnapshot.take(count).ifEmpty { listOfNotNull(_songUri.value) }
        return readUpcoming(p, count)
    }

    private fun readUpcoming(p: Player, count: Int): List<android.net.Uri> {
        val out = ArrayList<android.net.Uri>()
        uriOf(p.currentMediaItem)?.let { out += it }
        var i = p.currentMediaItemIndex
        while (out.size < count && i != C.INDEX_UNSET) {
            i = p.currentTimeline.takeIf { !it.isEmpty }?.getNextWindowIndex(i, p.repeatMode, p.shuffleModeEnabled) ?: C.INDEX_UNSET
            if (i == C.INDEX_UNSET || i == p.currentMediaItemIndex) break
            uriOf(p.getMediaItemAt(i))?.let { out += it }
        }
        return out
    }

    /** The playing song's file and the next one in the queue. Safe from any thread. */
    fun upcomingUris(): List<android.net.Uri> {
        val p = viewed ?: return listOfNotNull(_songUri.value)
        if (!onPlayerThread(p)) return upcomingSnapshot.take(2).ifEmpty { listOfNotNull(_songUri.value) }
        val next = p.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { uriOf(p.getMediaItemAt(it)) }
        return listOfNotNull(uriOf(p.currentMediaItem), next)
    }

    private fun onSongChanged(item: MediaItem?) {
        com.ltots.app.CrashReport.note("song", item?.mediaMetadata?.title?.toString()?.take(40) ?: "none")
        PowerStats.onRendered(PreRender.isRendered(item))
        val key = item?.mediaId?.takeIf { it.isNotBlank() }
        _songKey.value = key
        _songUri.value = uriOf(item)
        val prof = key?.let { Store.loadProfile(it) }
        _songProfile.value = prof
        syncPhoneEq()
        if (settings.value.perSongPitchSpeed) {
            _pitchCents.value = prof?.pitchCents ?: 0
            _speed.value = prof?.speed ?: 1f
            _tape.value = prof?.tape ?: false
            updateDirect()
            applySpeedToPlayer()
        } else updateDirect()
        recheckOffload()
    }

    // ---- EQ editing ------------------------------------------------------------------------

    val songHasOwnEq: Boolean get() = _songProfile.value?.eq != null

    private fun saveProfile(key: String, p: SongProfile?) {
        Store.saveProfile(key, p)
        if (remote) PlaybackBridge.profile(key, p)
    }

    fun updateEq(transform: (EqState) -> EqState) {
        val key = _songKey.value
        val prof = _songProfile.value
        val songEq = prof?.eq
        if (key != null && songEq != null) {
            val updated = prof.copy(eq = transform(songEq))
            _songProfile.value = updated
            saveProfile(key, updated)
        } else {
            val updated = transform(defaultEq.value)
            defaultEq.value = updated
            Store.saveDefaultEq(updated)
            if (remote) PlaybackBridge.defaultEq(updated)
        }
        syncPhoneEq()
        edited()
        updateDirect(settle = true)
    }

    fun makeEqSongSpecific() {
        val key = _songKey.value ?: return
        val prof = (_songProfile.value ?: SongProfile()).copy(eq = effectiveEq.value)
        _songProfile.value = prof
        saveProfile(key, prof)
        edited()
        updateDirect()
    }

    fun useDefaultEqForSong() {
        val key = _songKey.value ?: return
        val prof = _songProfile.value?.copy(eq = null)
        _songProfile.value = prof
        saveProfile(key, prof)
        edited()
        updateDirect()
    }

    // ---- pitch & speed ---------------------------------------------------------------------

    /** Pitch in cents (100 = one semitone). Heard immediately — safe to call while dragging. */
    fun setPitch(cents: Int) {
        val c = cents.coerceIn(-1200, 1200)
        if (_tape.value) {
            // Tape mode: pitch and speed move together; the speed part is applied by commit().
            _pitchCents.value = c
            _speed.value = 2.0.pow(c / 1200.0).toFloat().coerceIn(0.5f, 2f)
            return
        }
        if (c == _pitchCents.value) return
        _pitchCents.value = c
        persist()
        edited()
        updateDirect(settle = true)
    }

    /** Shows a new speed while the slider moves; it's applied by [commit]. */
    fun previewSpeed(s: Float) {
        val v = s.coerceIn(0.5f, 2f)
        _speed.value = v
        if (_tape.value) _pitchCents.value = (1200.0 * ln(v.toDouble()) / ln(2.0)).roundToInt()
    }

    /** Applies the previewed speed (and tape pitch) — call when a slider is released. */
    fun commit() {
        persist()
        // Leave direct playback before a new speed reaches the player (the audio chip can't
        // change speed), and only return to it once the speed is back to normal.
        updateDirect(settle = true)
        applySpeedToPlayer()
        edited()
    }

    fun setTape(on: Boolean) {
        if (on == _tape.value) return
        _tape.value = on
        if (on) _speed.value = 2.0.pow(_pitchCents.value / 1200.0).toFloat().coerceIn(0.5f, 2f)
        else _speed.value = 1f
        commit()
    }

    fun resetPitchSpeed() {
        _pitchCents.value = 0
        _speed.value = 1f
        commit()
    }

    private fun applySpeedToPlayer() {
        val p = _player.value ?: return
        // Screen off with pitch & speed set to Off: original speed.
        val s = if (leanPitch == ScreenOffPitch.OFF) 1f else _speed.value
        if (abs(p.playbackParameters.speed - s) > 1e-4f || p.playbackParameters.pitch != 1f) {
            p.playbackParameters = PlaybackParameters(s, 1f)
        }
    }

    private fun persist() {
        val c = _pitchCents.value
        val s = _speed.value
        val t = _tape.value
        if (settings.value.perSongPitchSpeed) {
            val key = _songKey.value ?: return
            val prof = (_songProfile.value ?: SongProfile()).copy(
                pitchCents = c.takeIf { it != 0 },
                speed = s.takeIf { abs(it - 1f) > 1e-4f },
                tape = t.takeIf { it },
            )
            _songProfile.value = prof
            saveProfile(key, prof)
        } else {
            updateSettingsQuiet { it.copy(globalPitchCents = c, globalSpeed = s, globalTape = t) }
        }
    }

    private fun loadGlobalPitchSpeed() {
        val s = settings.value
        _pitchCents.value = s.globalPitchCents
        _speed.value = s.globalSpeed
        _tape.value = s.globalTape
    }

    // ---- settings & bit-perfect ------------------------------------------------------------

    private fun updateSettingsQuiet(transform: (AppSettings) -> AppSettings) {
        val new = transform(settings.value)
        settings.value = new
        Store.saveSettings(new)
        if (remote) PlaybackBridge.settings(new)
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        if (remote) {
            val old = settings.value
            updateSettingsQuiet(transform)
            if (old.perSongPitchSpeed != settings.value.perSongPitchSpeed) showPitchSpeed()
            return
        }
        val new = transform(settings.value)
        Store.saveSettings(new)
        takeSettings(new)
    }

    /** Pitch and speed as saved for the song (or for all songs), for the sliders. */
    private fun showPitchSpeed() {
        if (!settings.value.perSongPitchSpeed) { loadGlobalPitchSpeed(); return }
        val prof = _songProfile.value
        _pitchCents.value = prof?.pitchCents ?: 0
        _speed.value = prof?.speed ?: 1f
        _tape.value = prof?.tape ?: false
    }

    /** Plays by [new] from now on (saving it is the caller's). */
    private fun takeSettings(new: AppSettings) {
        val old = settings.value
        settings.value = new
        if (old.perSongPitchSpeed != new.perSongPitchSpeed) {
            if (new.perSongPitchSpeed) onSongChanged(_player.value?.currentMediaItem) else {
                loadGlobalPitchSpeed()
                applySpeedToPlayer()
            }
        }
        if (old.bitPerfectUsb != new.bitPerfectUsb) {
            outputStage.int16Output = new.bitPerfectUsb
            reapplyBitPerfect(forceRebuild = true)
        }
        if (old.batteryEq != new.batteryEq) syncPhoneEq()
        // The notification's moon says the length it will start.
        if (old.sleepMinutes != new.sleepMinutes) com.ltots.app.playback.SleepTimer.onChanged?.invoke()
        // Heard at once, like any setting changed by hand.
        if (old.crossfade != new.crossfade || old.directPlayback != new.directPlayback) { checkChip(); fadesNow = fadesFit() }
        if (old.crossfade != new.crossfade || old.crossfadeSeconds != new.crossfadeSeconds) Crossfade.settingsChanged()
        edited()
        updateDirect()
    }

    // ---- edits made in the screen's process (it has saved them already) ----------------------

    internal fun settingsFromScreen(new: AppSettings) {
        val old = settings.value
        if (new == old) return
        takeSettings(new)
        if (!new.perSongPitchSpeed &&
            (new.globalPitchCents != _pitchCents.value || new.globalSpeed != _speed.value || new.globalTape != _tape.value)
        ) {
            loadGlobalPitchSpeed()
            updateDirect(settle = true)
            applySpeedToPlayer()
            edited()
        }
    }

    internal fun defaultEqFromScreen(eq: EqState) {
        defaultEq.value = eq
        syncPhoneEq()
        edited()
        updateDirect(settle = true)
    }

    internal fun profileFromScreen(key: String, p: SongProfile?) {
        Store.putProfile(key, p)
        if (key == _songKey.value) {
            _songProfile.value = p
            if (settings.value.perSongPitchSpeed) showPitchSpeed()
            syncPhoneEq()
        }
        // As in [commit]: out of direct playback before a new speed reaches the player.
        updateDirect(settle = true)
        applySpeedToPlayer()
        edited()
    }

    // ---- what `:playback` says, into the screen's flows ----------------------------------------

    internal class PlayState(
        val direct: Boolean, val playing: Boolean, val uri: android.net.Uri?, val batteryEq: Boolean,
        val screenOffModes: Boolean, val bassBlocked: Boolean, val info: StreamInfo, val passedBy: Boolean = false,
    )

    internal fun playState() = PlayState(
        _direct.value, _isPlaying.value, _songUri.value, _batteryEqActive.value, _screenOffModes.value, bassBoostBlocked, tap.info.value, _passedBy.value,
    )

    internal fun mirror(s: PlayState) {
        val started = s.playing && !_isPlaying.value
        _direct.value = s.direct
        _passedBy.value = s.passedBy
        _songUri.value = s.uri
        _batteryEqActive.value = s.batteryEq
        _screenOffModes.value = s.screenOffModes
        remoteBassBlocked = s.bassBlocked
        _remoteInfo.value = s.info
        _isPlaying.value = s.playing
        if (started) onPlayingStarted?.invoke()
    }

    /** The song that's playing and its sound. What's equal keeps its identity (an EQ band being dragged). */
    internal fun mirror(key: String?, profile: SongProfile?, eq: EqState, cents: Int, speed: Float, tape: Boolean) {
        fun EqState.keep(now: EqState?) = if (now != null && sameSound(now, this)) now else this
        _songKey.value = key
        if (!sameSound(defaultEq.value, eq)) defaultEq.value = eq
        _songProfile.value = profile?.let { p -> p.copy(eq = p.eq?.keep(_songProfile.value?.eq)) }
        _pitchCents.value = cents
        _speed.value = speed
        _tape.value = tape
    }

    /** Equal apart from the bands' ids, which only tell them apart on screen. */
    private fun sameSound(a: EqState, b: EqState): Boolean = a === b || (
        a.bands.size == b.bands.size && a.copy(bands = b.bands) == b &&
            a.bands.indices.all { a.bands[it].copy(id = b.bands[it].id) == b.bands[it] }
        )

    /** The connection to `:playback` is gone (it ended, or LToTS left the screen): nothing is known to play. */
    internal fun remoteLost() {
        if (!remote) return
        attachRemote(null)
        _isPlaying.value = false
        _direct.value = false
        _passedBy.value = false
    }

    @Volatile private var remoteBassBlocked: Boolean? = null

    // ---- Battery EQ (the phone's own EQ) ---------------------------------------------------

    /**
     * True while the EQ is the phone's to play instead of LToTS's (read on the audio thread). While
     * it's flat the phone's EQ isn't on the audio at all, but it's there for the first song or edit
     * that needs it, so the audio chip may keep playing.
     */
    @Volatile private var phoneEqHandles = false

    /** True while Battery EQ is on and the EQ is left to the phone. */
    private val _batteryEqActive = MutableStateFlow(false)
    val batteryEqActive: StateFlow<Boolean> = _batteryEqActive

    private var phoneEqRest: Job? = null

    /** A flat EQ lets go of the phone's after this long: not at every pass of a slider through the middle. */
    private const val PHONE_EQ_REST_MS = 1_500L

    /**
     * Battery EQ: hand the EQ to the phone's own EQ (fitted to its few bands), so nothing in
     * LToTS needs to touch the sound and the audio chip can keep playing by itself. If the
     * phone's EQ can't be used, LToTS's own EQ simply carries on. With a flat EQ no effect is
     * put on the audio: the mere presence of one keeps the music off the chip on some phones.
     */
    private fun syncPhoneEq() {
        if (!initialized || remote) return
        val p = _player.value
        val wanted = (settings.value.batteryEq || leanEq == ScreenOffEq.FIVE_BAND) && p != null
        // (Not [effectiveEq], which follows a moment later.)
        val eq = _songProfile.value?.eq ?: defaultEq.value
        val flat = EqMath.isNeutral(eq)
        phoneEqRest?.cancel()
        val ready = wanted && !flat && phoneEq.attach(p.audioSessionId)
        if (ready) phoneEq.layout?.let { layout ->
            val useBass = settings.value.bassBoostHelp && !bassBlocksChip && phoneEq.bassAvailable
            if (useBass) {
                val (levels, bass) = BatteryEqFit.fitWithBass(eq, layout)
                phoneEq.apply(levels)
                applyBassChecked(bass)
            } else {
                phoneEq.apply(BatteryEqFit.fit(eq, layout))
                phoneEq.applyBass(0f)
            }
        }
        if (!wanted) phoneEq.release(off = true)
        else if (flat) {
            if (phoneEq.attached) {
                // Silent at once, gone in a moment.
                phoneEq.layout?.let { phoneEq.apply(FloatArray(it.bandCount)) }
                phoneEq.applyBass(0f)
                phoneEqRest = scope.launch { delay(PHONE_EQ_REST_MS); phoneEq.rest() }
            } else phoneEq.rest()
        }
        val handles = wanted && if (flat) phoneEq.status.value !is PhoneEq.Status.Unavailable else ready && phoneEq.status.value is PhoneEq.Status.Ready
        if (handles != phoneEqHandles) {
            phoneEqHandles = handles
            _batteryEqActive.value = handles
            // The phone's EQ is set up first, then LToTS's own steps aside (or back in).
            changed()
            updateDirect()
            recheckOffload()
            recheckChain()
        }
    }

    /**
     * True once the phone's bass boost turned out to stop the audio chip playing by itself on
     * this phone: from then on 5-band mode leaves it out (it would cost more than it saves).
     */
    private val bassBlocksChip: Boolean
        get() = runCatching { appContext.getSharedPreferences("phone_audio", Context.MODE_PRIVATE).getBoolean("bassBlocksChip", false) }.getOrDefault(false)

    private var bassCheck: Job? = null

    /**
     * Switches the bass boost on (or changes it). If the chip was playing by itself and stops
     * doing so once the bass boost is on, the bass boost can't run on the chip on this phone:
     * it's switched off again and left out from then on.
     */
    private fun applyBassChecked(db: Float) {
        val wasDirect = _direct.value
        val was = (phoneEq.status.value as? PhoneEq.Status.Ready)?.bassDb ?: 0f
        phoneEq.applyBass(db)
        if (db <= 0f || was > 0f || !wasDirect) return
        bassCheck?.cancel()
        bassCheck = scope.launch {
            delay(4000)
            val p = _player.value ?: return@launch
            if (p.isPlaying && !_direct.value && wantsDirect(p)) {
                runCatching { appContext.getSharedPreferences("phone_audio", Context.MODE_PRIVATE).edit().putBoolean("bassBlocksChip", true).apply() }
                syncPhoneEq()
                updateDirect()
            }
        }
    }

    /** Whether the bass boost is in use with the 5-band EQ right now (for the settings). */
    val bassBoostActive: Boolean get() = ((phoneEq.status.value as? PhoneEq.Status.Ready)?.bassDb ?: 0f) > 0f
    /** Whether the phone's bass boost was found to stop the chip playing by itself. */
    val bassBoostBlocked: Boolean get() = initialized && (remoteBassBlocked ?: bassBlocksChip)

    /** Whether [eq] needs LToTS's processor (not when it's flat, when the phone's EQ plays it, or with the screen-off EQ Off). */
    private fun eqNeedsProcessor(eq: EqState, mode: ScreenOffEq = leanEq, onPhone: Boolean = phoneEqHandles): Boolean =
        !onPhone && mode != ScreenOffEq.OFF && !EqMath.isNeutral(eq)

    /**
     * Whether a pitch / speed needs LToTS's processor: not with screen-off pitch & speed Off,
     * and not a speed change at original pitch on a phone whose audio chip changes speed itself.
     */
    private fun pitchSpeedNeedsProcessor(cents: Int, speed: Float, mode: ScreenOffPitch = leanPitch): Boolean {
        if (mode == ScreenOffPitch.OFF) return false
        if (cents != 0) return true
        if (abs(speed - 1f) <= 1e-4f) return false
        return !chipSpeed
    }

    /**
     * Whether this phone's audio chip can change the speed itself while it plays (Android's
     * "offloadVariableRateSupported"). Then a speed change at original pitch needs no processing.
     */
    val chipSpeed: Boolean by lazy {
        runCatching {
            val am = appContext.getSystemService(android.media.AudioManager::class.java)
            am.getParameters("offloadVariableRateSupported").trim() == "offloadVariableRateSupported=1"
        }.getOrDefault(false)
    }

    // ---- screen off ----------------------------------------------------------------------------

    /**
     * The screen-off modes in effect (Same / Same while the screen is on). They're read on the
     * audio thread, and only switch between songs, while paused, or when LToTS opens, so the
     * sound doesn't change (or drop out) in the middle of a song. The one exception is Unrestricted
     * EQ: with it on, the screen going off switches at once ([downgradesNow]).
     */
    @Volatile private var leanEq = ScreenOffEq.SAME
    @Volatile private var leanPitch = ScreenOffPitch.SAME

    /** True while LToTS's own screen is in front: then everything is at full quality. */
    @Volatile private var appInFront = false

    private val _screenOffModes = MutableStateFlow(false)
    /** Whether screen-off sound modes are in effect right now. */
    val screenOffModes: StateFlow<Boolean> = _screenOffModes

    /**
     * Someone is looking at LToTS. Not once the screen has gone off, even while Android still takes
     * a moment to tell LToTS that it isn't in front any more; and at once when it's opened, even if
     * the news that the screen is on comes after that.
     */
    @Volatile private var lookedAt = false

    /** Whether the screen-off settings apply now: the screen is off. */
    private fun screenOffNow() = !ScreenState.screenOn.value && !lookedAt

    /**
     * Unrestricted EQ costs the processor for as long as a song plays, and nobody is at the screen
     * any more: the rest of the song isn't waited for. (With the phone's EQ there's nothing to gain.)
     */
    private fun downgradesNow() = screenOffNow() && !settings.value.batteryEq

    /**
     * Whether pre-rendering applies now: LToTS isn't on screen (the screen is off, or you're in
     * another app). It never changes the sound, and the sound can only be edited in LToTS.
     */
    private fun preRenderNow() = !appInFront

    private fun targetModes(): Pair<ScreenOffEq, ScreenOffPitch> {
        val s = settings.value
        return if (screenOffNow()) s.screenOffEq to s.screenOffPitch else ScreenOffEq.SAME to ScreenOffPitch.SAME
    }

    /** On battery with little left (see [PreRender.batteryAllows]); looked up between songs and on screen or charger changes. */
    @Volatile private var lowBattery = false

    private fun checkBattery() { lowBattery = !PreRender.batteryAllows(appContext) }

    /**
     * The modes [item] should be played with now: the ones picked for the screen being off or on.
     * With the battery nearly empty a song isn't pre-rendered any more, and working on it live
     * for its whole length would cost more still. So one that would have been takes the lean way
     * instead: the phone's 5-band EQ, and the lighter pitch engine. (A song that has been
     * rendered already keeps its exact sound; that costs nothing.)
     */
    private fun modesFor(item: MediaItem?): Pair<ScreenOffEq, ScreenOffPitch> {
        val picked = targetModes()
        val (e, p) = picked
        val s = settings.value
        if (!lowBattery || !screenOffNow() || !s.preRender || !s.directPlayback || s.bitPerfectUsb) return picked
        if (item == null || PreRender.isRendered(item) || renderJobFor(item, e, p) == null) return picked
        return (if (e == ScreenOffEq.SAME) ScreenOffEq.FIVE_BAND else e) to (if (p == ScreenOffPitch.SAME) ScreenOffPitch.LIGHTER else p)
    }

    /**
     * Whether one song fading into the next (when switched on) is possible right now. Two songs
     * can't overlap on the audio chip, so with the screen off fading gives way wherever the chip
     * would play the music by itself ([chipInTheWay]). Everywhere else LToTS handles the sound
     * anyway, and songs fade with the screen off just as they do with it on. Switches between
     * songs or while paused, like the modes above; opening LToTS during a song the chip plays
     * leaves that song alone.
     */
    @Volatile internal var fadesNow = true
        private set

    /** What [fadesNow] should be from the next song on. Without power-saving playback there's nothing to give way to. */
    private fun fadesFit() = !screenOffNow() || !settings.value.directPlayback || !chipInTheWay

    /**
     * Whether the audio chip would play the music by itself with the screen off. Until a song's
     * format is known it's taken to. Worked out on the main thread ([checkChip]), read on any.
     */
    @Volatile private var chipInTheWay = true

    /** For tests: what the phone says about its audio chip (null: it's asked). */
    @Volatile internal var chipTakesForTest: Boolean? = null

    private fun checkChip() {
        val p = _player.value ?: return
        val s = settings.value
        val takes = chipTakes(p) ?: return // not known yet: what the last song said
        chipInTheWay = when {
            s.bitPerfectUsb || com.ltots.app.rooms.RoomStream.active -> false
            // Files made for the chip, whatever the songs themselves are.
            s.preRender -> takes || PreRender.codecFor(appContext, 48000, attributes.platformAudioAttributes) != null
            !takes -> false
            // It could, but this song and the next both need LToTS's sound (pitch, speed, EQ).
            else -> {
                val next = p.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { p.getMediaItemAt(it) }
                listOfNotNull(p.currentMediaItem, next).any { item ->
                    val (e, pm) = modesFor(item)
                    untouched(item, e, pm, phoneEqHandles && (s.batteryEq || e == ScreenOffEq.FIVE_BAND))
                }
            }
        }
    }

    /**
     * Whether the phone's audio chip plays songs like this one by itself, on the output in use
     * (many phones don't over Bluetooth, some never); null while the song's format isn't known.
     */
    private fun chipTakes(p: ExoPlayer): Boolean? {
        chipTakesForTest?.let { return it }
        val g = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
        val f = (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } ?: return null
        val mime = f.sampleMimeType ?: return null
        val encoding = androidx.media3.common.MimeTypes.getEncoding(mime, f.codecs)
        if (encoding == C.ENCODING_INVALID) return false
        if (f.sampleRate <= 0 || f.channelCount <= 0) return null
        return runCatching {
            val format = android.media.AudioFormat.Builder().setEncoding(encoding).setSampleRate(f.sampleRate)
                .setChannelMask(androidx.media3.common.util.Util.getAudioTrackChannelConfig(f.channelCount)).build()
            android.media.AudioManager.getPlaybackOffloadSupport(format, attributes.platformAudioAttributes) !=
                android.media.AudioManager.PLAYBACK_OFFLOAD_NOT_SUPPORTED
        }.getOrDefault(false)
    }

    /**
     * A fade is over. If the chip could play the new song, songs don't fade from here on, and the next one is
     * the chip's: this one plays on as it is, as changing over now would be heard.
     */
    internal fun fadeOver() {
        if (!initialized) return
        checkChip()
        fadesNow = fadesFit()
        recheckOffload()
    }

    /** Songs fade, or don't, from here on. (Where the chip doesn't play the song anyway nothing is interrupted by it.) */
    private fun latchFades() {
        // Two songs are sounding right now: nothing changes over until they're done ([fadeOver]).
        if (!initialized || Crossfade.isRunning) return
        checkChip()
        val fades = fadesFit()
        if (fades == fadesNow) return
        fadesNow = fades
        if (settings.value.crossfade) com.ltots.app.CrashReport.step(
            if (fades) "songs fade from here on" else "songs don't fade: the audio chip can play ${_player.value?.let { p -> p.currentTracks.groups.firstOrNull { it.isSelected }?.getTrackFormat(0)?.sampleMimeType } ?: "them"}")
        Crossfade.possibleChanged()
        if (settings.value.crossfade) updateDirect()
    }

    /**
     * Takes on the modes for now. Called between songs, while paused, and when LToTS opens
     * ([opening]: the song may be in the middle).
     */
    private fun latchLean(opening: Boolean = false) {
        if (!initialized) return
        checkBattery()
        val (e, p) = modesFor(_player.value?.currentMediaItem)
        val same = e == leanEq && p == leanPitch
        if (!same) {
            leanEq = e
            leanPitch = p
            _screenOffModes.value = e != ScreenOffEq.SAME || p != ScreenOffPitch.SAME
            changed()
            syncPhoneEq()
        }
        // (After the modes: what they leave to do decides whether the chip can play it.)
        if (!(opening && _isPlaying.value && _direct.value)) latchFades()
        if (same) return
        applySpeedToPlayer()
        updateDirect()
        refreshRendered(includeCurrent = true)
        recheckChain()
    }

    internal fun onScreen(on: Boolean) {
        lookedAt = on && appInFront
        applyPowerState()
        PowerStats.onScreen(on)
        val p = _player.value
        if (p == null || !p.isPlaying || downgradesNow()) latchLean()
        // Unlocked with LToTS still in front (it never left the screen as far as Android goes).
        else if (on && appInFront) latchLean(opening = true)
        // Entries that no longer fit the modes go back; the next song gets what fits now.
        refreshRendered(includeCurrent = false)
        maybePreRender()
    }

    /** The charger was plugged in or out: with little battery left, that decides about pre-rendering. */
    internal fun onCharging() {
        checkBattery()
        if (lowBattery) PreRender.cancel() else maybePreRender()
    }

    // ---- power governor ------------------------------------------------------------------------

    private val powerListener = ScreenState.Listener { _, _ -> runCatching { applyPowerState() } }

    /** Whether the playback is in the background: LToTS isn't on screen, or the screen is off. */
    private fun backgroundPlayback() = !appInFront || !ScreenState.screenOn.value

    /**
     * Everything the screen and charging state decide about the cost of playing, in one place.
     * Called synchronously from the screen-off broadcast, when LToTS comes and goes, and when
     * the charger is plugged in or out. Cheap and idempotent (no I/O, no player calls).
     *
     *  - **Buffers** (Kotlin + native): long whenever LToTS isn't on screen (nothing can change
     *    the sound then), so the processor wakes several times less often and works in bigger
     *    blocks when it does.
     *  - **Non-essential DSP**: the live spectrum is suspended at the native level whenever no
     *    visualizer is on screen, and with the screen off beat analysis is too (it keeps going
     *    while charging: that's when library prep runs) and the audio thread stops copying audio.
     *  - **Cores**: background playback runs on the efficiency cores, whether the sound comes
     *    through LToTS's stages or not.
     */
    private fun applyPowerState() {
        val screenOn = ScreenState.screenOn.value
        val background = backgroundPlayback()
        ScreenOffBuffer.setLong(background)
        EfficiencyCores.setEfficient(background)
        tap.suspended = !screenOn
        visualsFollow()
    }

    /** The live spectrum's native half runs only while a view is on screen and lit; beat analysis also with the screen off, charging. */
    private fun suspendUnused() {
        var mask = 0
        if (!tap.watching) mask = mask or NativeDsp.SUSPEND_VISUALS
        if (!ScreenState.screenOn.value && !ScreenState.charging.value) mask = mask or NativeDsp.SUSPEND_BEATS
        NativeDsp.suspendNonEssential(mask)
    }

    /** For the battery card and tests: what the governor has in effect right now. */
    data class PowerState(val longBuffers: Boolean, val blockFrames: Int, val visualsSuspended: Boolean, val beatsSuspended: Boolean, val efficiencyCores: Boolean)

    val powerState: PowerState
        get() = PowerState(
            ScreenOffBuffer.isLong, NativeDsp.processBlockFrames, NativeDsp.visualsSuspended,
            NativeDsp.beatsSuspended, EfficiencyCores.isEfficientWanted,
        )

    /** Called by the activity: true while LToTS is on screen. In front, full quality returns at once. */
    fun setAppInFront(front: Boolean) {
        if (remote) { PlaybackBridge.front(front); return }
        val changed = appInFront != front
        appInFront = front
        lookedAt = front
        if (!initialized) return
        if (changed) onFrontChanged?.invoke(front)
        applyPowerState()
        if (front) {
            PreRender.cancel()
            latchLean(opening = true)
            refreshRendered(includeCurrent = true)
        } else {
            val p = _player.value
            if (p == null || !p.isPlaying || downgradesNow()) latchLean()
            maybePreRender()
        }
        logSoon()
    }

    // ---- pre-render ----------------------------------------------------------------------------

    /**
     * What a pre-rendered file of [item] has to contain under these modes, or null when the
     * song needs no processing (or can't be pre-rendered: a changed speed, a stream).
     */
    private fun renderJobFor(item: MediaItem, eqMode: ScreenOffEq, pitchMode: ScreenOffPitch): PreRender.Job? {
        val uri = uriOf(item) ?: return null
        if (uri.scheme != "content" && uri.scheme != "file") return null
        val s = settings.value
        val id = item.mediaId.takeIf { it.isNotBlank() }
        val prof = id?.let { Store.loadProfile(it) }
        val eq = prof?.eq ?: defaultEq.value
        val phoneTakes = (eqMode == ScreenOffEq.FIVE_BAND || s.batteryEq) && phoneEq.status.value !is PhoneEq.Status.Unavailable
        val eqUsed = eq.takeIf { eqMode != ScreenOffEq.OFF && !phoneTakes && !EqMath.isNeutral(it) }
        var cents: Int
        var speed: Float
        var tape: Boolean
        if (s.perSongPitchSpeed && id != null) {
            cents = prof?.pitchCents ?: 0; speed = prof?.speed ?: 1f; tape = prof?.tape ?: false
        } else {
            cents = s.globalPitchCents; speed = s.globalSpeed; tape = s.globalTape
        }
        if (pitchMode == ScreenOffPitch.OFF) { cents = 0; speed = 1f; tape = false }
        // A changed speed is never baked in (the seek bar, lyrics and history keep the song's own
        // timing): with the chip changing speed itself, only the pitch is; otherwise the song stays live.
        val sped = abs(speed - 1f) > 1e-4f
        if (sped && (tape || !chipSpeed)) return null
        val pitch = if (sped) 2.0.pow(cents / 1200.0) else scaleOf(cents, speed, tape)
        if (eqUsed == null && abs(pitch - 1.0) < 1e-6) return null
        return PreRender.Job(uri, eqUsed ?: EqState(enabled = false), pitch, s.preserveFormants,
            s.efficientPitch || pitchMode == ScreenOffPitch.LIGHTER || pitchMode == ScreenOffPitch.LIGHTEST)
    }

    /**
     * LToTS out of sight: the next song gets its pre-rendered file, ready before it starts, so
     * the change is heard from its first sample and nothing ever switches in the middle of one.
     * With the battery nearly empty only a file that's there already is used ([modesFor] has the
     * alternative).
     */
    private fun maybePreRender() {
        if (!initialized) return
        val p = _player.value ?: return
        val s = settings.value
        if (!s.preRender || !s.directPlayback || s.bitPerfectUsb || (s.crossfade && fadesFit()) || !preRenderNow()) return
        val idx = p.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return
        val item = p.getMediaItemAt(idx)
        if (PreRender.isRendered(item)) return
        val (e, pm) = targetModes()
        val job = renderJobFor(item, e, pm) ?: return
        checkBattery()
        if (lowBattery && PreRender.cached(job) == null) return
        PreRender.request(appContext, job, attributes.platformAudioAttributes) { file ->
            val q = _player.value ?: return@request
            // Still the next song, still screen off, and still the same sound?
            val i = q.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return@request
            val now = q.getMediaItemAt(i)
            if (now.mediaId != item.mediaId || PreRender.isRendered(now) || !preRenderNow()) return@request
            val (e2, p2) = targetModes()
            if (renderJobFor(now, e2, p2)?.key != job.key) return@request
            q.replaceMediaItem(i, PreRender.renderedItem(now, file, job.key))
        }
    }

    /**
     * Puts pre-rendered queue entries that no longer match what should be heard back on their
     * own files. The playing one only when [includeCurrent] (it picks up where it was).
     */
    private fun refreshRendered(includeCurrent: Boolean) {
        val p = _player.value ?: return
        for (i in p.mediaItemCount - 1 downTo 0) {
            val item = p.getMediaItemAt(i)
            if (!PreRender.isRendered(item)) continue
            val current = i == p.currentMediaItemIndex
            if (current && !includeCurrent) continue
            val (e, pm) = if (current) leanEq to leanPitch else targetModes()
            if (renderJobFor(item, e, pm)?.key == PreRender.keyOf(item)) continue
            if (current) {
                val pos = p.currentPosition
                p.replaceMediaItem(i, PreRender.originalItem(item))
                p.seekTo(i, pos)
            } else p.replaceMediaItem(i, PreRender.originalItem(item))
        }
        keepRenderedFiles()
    }

    /** Throws every pre-rendered file away; the songs that still need one get it made afresh. */
    fun clearPreRendered() {
        if (remote) { PlaybackBridge.clearPreRendered(); return }
        PreRender.cancel()
        _player.value?.let { p ->
            for (i in p.mediaItemCount - 1 downTo 0) {
                val item = p.getMediaItemAt(i)
                if (!PreRender.isRendered(item)) continue
                val pos = p.currentPosition
                p.replaceMediaItem(i, PreRender.originalItem(item))
                if (i == p.currentMediaItemIndex) p.seekTo(i, pos)
            }
        }
        keepRenderedFiles()
        PreRender.clear()
        maybePreRender()
    }

    private fun keepRenderedFiles() {
        val p = _player.value ?: return
        PreRender.setInUse((0 until p.mediaItemCount).mapNotNull { PreRender.keyOf(p.getMediaItemAt(it)) })
    }

    // ---- LToTS's stages out of the way -----------------------------------------------------

    private var playerChain: LToTSProcessorChain? = null

    /** The song after [playingItem], for the player's own thread. */
    @Volatile private var nextItem: MediaItem? = null

    /**
     * What the playing song needs, and the next one: when that's the same format Media3 carries
     * straight on into it, without asking again.
     */
    private val chainNeeds = object : ChainNeeds {
        override fun eq(coming: Boolean) = inUse(coming) { !EqMath.isNeutral(eqFor(it)) }
        override fun pitch(coming: Boolean) = inUse(coming) { abs(pitchScaleFor(it) - 1.0) > 1e-6 || abs(speedFor(it) - 1f) > 1e-4f }

        private inline fun inUse(coming: Boolean, needs: (String?) -> Boolean): Boolean {
            // A room gets the sound from the last stage.
            if (com.ltots.app.rooms.RoomStream.active) return true
            // What isn't known yet: setting up, be ready for anything; playing, that's no reason to
            // interrupt (it's looked at again once it is known).
            val now = playingItem ?: return coming
            return itemNeeds(now, coming, needs) || (coming && nextItem?.let { itemNeeds(it, true, needs) } == true)
        }

        private inline fun itemNeeds(item: MediaItem, unknown: Boolean, needs: (String?) -> Boolean): Boolean {
            val id = item.mediaId.takeIf { it.isNotBlank() }
            if (id != null && !Store.isProfileLoaded(id)) return unknown
            return needs(if (id != null && PreRender.isRendered(item)) id + PreRender.ID_SUFFIX else id)
        }
    }

    /** The speed [mediaId] plays at, from memory. */
    private fun speedFor(mediaId: String?): Float = when {
        leanPitch == ScreenOffPitch.OFF -> 1f
        settings.value.perSongPitchSpeed && mediaId != null -> Store.peekProfile(mediaId.removeSuffix(PreRender.ID_SUFFIX))?.speed ?: 1f
        else -> _speed.value
    }

    private var chainJob: Job? = null

    /**
     * The sound goes past LToTS, but now there's something to do (an EQ band was moved, a song with a
     * pitch of its own started): the output is set up again with the stages in it. Going from the
     * audio chip back to LToTS does that by itself, so it's given a moment first; that also makes
     * one slider movement one change. Main thread.
     */
    private fun recheckChain() {
        if (playerChain?.missing() != true || chainJob?.isActive == true) return
        chainJob = scope.launch {
            delay(CHAIN_SETTLE_MS)
            val p = _player.value ?: return@launch
            // Stopped: it's set up when it starts again.
            if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) return@launch
            if (!_direct.value && playerChain?.missing() == true) rebuildAudioTrack()
        }
    }

    private const val CHAIN_SETTLE_MS = 120L

    // ---- direct playback (audio offload) ---------------------------------------------------

    private var directJob: Job? = null

    private var songOffload: PerSongOffload? = null
    /** The queue entry that's playing, for the player's own thread. */
    @Volatile private var playingItem: MediaItem? = null

    /**
     * Whether [item] plays exactly as recorded with these modes ([onPhone]: the phone's EQ plays
     * the EQ): no EQ change, original pitch and speed (or pre-rendered).
     */
    private fun untouched(item: MediaItem?, eqMode: ScreenOffEq, pitchMode: ScreenOffPitch, onPhone: Boolean): Boolean {
        if (PreRender.isRendered(item)) return true
        val mediaId = item?.mediaId?.takeIf { it.isNotBlank() }
        val s = settings.value
        val prof = mediaId?.let { Store.loadProfile(it) }
        val eq = prof?.eq ?: defaultEq.value
        if (eqNeedsProcessor(eq, eqMode, onPhone)) return false
        val (cents, speed) = if (s.perSongPitchSpeed && mediaId != null) {
            (prof?.pitchCents ?: 0) to (prof?.speed ?: 1f)
        } else s.globalPitchCents to s.globalSpeed
        return !pitchSpeedNeedsProcessor(cents, speed, pitchMode)
    }

    /**
     * Whether [item] may be played by the audio chip, for [PerSongOffload]. Songs are set up
     * ahead of time, so for one that isn't playing yet it has to hold both now and with the modes
     * it's going to start with. For the playing one, [updateDirect] decides. Any thread: usually
     * the player's, by when the song's profile has long been read ahead ([preloadAround]).
     */
    internal fun mayOffload(item: MediaItem): Boolean {
        if (!initialized) return true
        val now = playingItem
        if (now != null && now.mediaId == item.mediaId && now.localConfiguration?.uri == item.localConfiguration?.uri) return true
        val s = settings.value
        if (s.crossfade && fadesFit()) return false
        val (e, p) = modesFor(item)
        val onPhone = phoneEqHandles && (s.batteryEq || e == ScreenOffEq.FIVE_BAND)
        return untouched(item, leanEq, leanPitch, phoneEqHandles) && untouched(item, e, p, onPhone)
    }

    /** The playing song and the next one are set up again if they should be played another way now. */
    private fun recheckOffload() {
        val p = _player.value ?: return
        val next = p.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { p.getMediaItemAt(it) }
        songOffload?.recheck(listOfNotNull(p.currentMediaItem, next))
    }

    /**
     * Whether the playing song should be on the audio chip. The next one has no say in it: when
     * that needs processing it's set up for it by itself, and takes over when this one is over
     * ([PerSongOffload]).
     */
    private fun wantsDirect(p: ExoPlayer): Boolean {
        // In a room the music goes to the other phones, through LToTS.
        if (com.ltots.app.rooms.RoomStream.active) return false
        val s = settings.value
        if (!s.directPlayback || s.bitPerfectUsb || (s.crossfade && fadesNow)) return false
        if (!PreRender.isRendered(p.currentMediaItem)) {
            // What the UI shows right now (covers a slider that is still being dragged).
            if (pitchSpeedNeedsProcessor(_pitchCents.value, _speed.value)) return false
            if (eqNeedsProcessor(_songProfile.value?.eq ?: defaultEq.value)) return false
        }
        return true
    }

    /**
     * Hands playback to the audio chip whenever the sound path has nothing to do. Leaving is
     * immediate (so an EQ or pitch change is heard right away); after an edit ([settle]),
     * coming back waits a moment so dragging a slider through zero doesn't keep switching
     * back and forth.
     */
    private fun updateDirect(settle: Boolean = false) {
        val p = _player.value ?: return
        directJob?.cancel()
        if (!wantsDirect(p)) {
            setOffload(p, false)
        } else if (!settle) {
            setOffload(p, true)
        } else {
            directJob = scope.launch {
                delay(1500)
                if (wantsDirect(p)) setOffload(p, true)
            }
        }
    }

    private fun setOffload(p: ExoPlayer, on: Boolean) {
        val mode = if (on) AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED else AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        val cur = p.trackSelectionParameters
        val speedOnChip = abs(p.playbackParameters.speed - 1f) > 1e-4f
        if (cur.audioOffloadPreferences.audioOffloadMode == mode &&
            cur.audioOffloadPreferences.isSpeedChangeSupportRequired == speedOnChip) return
        p.trackSelectionParameters = cur.buildUpon()
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(mode)
                    .setIsGaplessSupportRequired(false)
                    // A speed change on the chip itself: only when the chip says it can.
                    .setIsSpeedChangeSupportRequired(speedOnChip)
                    .build()
            )
            .build()
    }

    private fun reapplyBitPerfect(forceRebuild: Boolean = false) {
        if (!initialized) return
        val changed = output.applyBitPerfect(
            enabled = settings.value.bitPerfectUsb,
            sampleRate = tap.sampleRate.takeIf { tap.info.value.sampleRate > 0 } ?: 0,
            attrs = attributes.platformAudioAttributes,
        )
        if (changed || forceRebuild) rebuildAudioTrack()
    }

    /** Re-create the audio output (needed after switching output format or routing mode). */
    /**
     * This phone started or stopped sending its music to a room (Rooms): no direct playback,
     * no pausing when its own Bluetooth goes (the earbuds may simply have moved to another
     * phone), and a fresh output so the music goes the new way at once. Main thread.
     */
    fun roomChanged() {
        val p = _player.value ?: return
        val inRoom = com.ltots.app.rooms.RoomStream.active
        p.setHandleAudioBecomingNoisy(!inRoom)
        changed()
        updateDirect()
        rebuildAudioTrack()
    }

    private fun rebuildAudioTrack() {
        val p = _player.value ?: return
        if (p.mediaItemCount == 0) return
        val pos = p.currentPosition
        val idx = p.currentMediaItemIndex
        val wasPlaying = p.playWhenReady
        p.stop()
        p.seekTo(idx, pos)
        p.prepare()
        p.playWhenReady = wasPlaying
    }
}

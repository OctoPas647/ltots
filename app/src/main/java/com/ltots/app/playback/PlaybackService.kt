package com.ltots.app.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ltots.app.AppProcess
import com.ltots.app.CrashReport
import com.ltots.app.MainActivity
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.PowerStats
import com.ltots.app.audio.PreRender
import com.ltots.app.data.SaveAll

/**
 * Keeps music playing in the background with a media notification and lock-screen controls.
 *
 * LToTS asks Android to keep it alive only while music plays. [PAUSE_GRACE_MS] after a pause
 * (or at once when it's swiped away while paused) the queue and position are saved, the player
 * stops, the service leaves the foreground and stops itself, and Android may end LToTS whenever
 * it likes. Play on the headphones or in the notification then carries on exactly there, from
 * [PlaybackStateStore], even in a new process ([SessionCallback.onPlaybackResumption]).
 *
 * Power: the service does no scheduling of its own; the session's player decides when the
 * processor runs:
 *  - **No wake lock of LToTS's own.** The only one is ExoPlayer's managed lock
 *    ([C.WAKE_MODE_LOCAL], set in AudioEngine), which Media3 holds only while the app processor
 *    has to produce sound. It's released when paused, stopped or ended, and while the audio chip
 *    plays by itself and ExoPlayer is "sleeping for offload" — then the phone sleeps between
 *    the chip's requests for more audio. During normal (processed) playback the phone's audio
 *    server holds its own wake lock anyway, so ExoPlayer's costs nothing extra; it's kept
 *    because without it a wake-up from deep sleep (the chip asking for audio, a skip from the
 *    headphones) could doze off again before the next block is written, and the music would
 *    stop by itself.
 *  - **Dynamic scheduling** (AudioEngine): ExoPlayer sleeps until the audio output needs more,
 *    about half of what's buffered, a second at most, which it is with the screen off (see ScreenOffBuffer).
 *  - **Stall guard**: the one case where the wake lock does burn battery for nothing is a
 *    stream stuck buffering with the screen off (a tunnel, a dead network) — the phone is held
 *    awake while nothing plays. After [STALL_MS] of that the wake lock is let go: the phone
 *    can sleep, loading carries on whenever it's awake anyway, and the lock comes straight back
 *    once audio flows again or the screen turns on.
 *  - **Pause**: the [PAUSE_GRACE_MS] count only while the phone is awake, so they never wake it.
 * The sleep timer's short fade and pre-rendering hold their own small, time-limited locks.
 *
 * All of this runs in a small process of its own, `:playback`, without LToTS's screen or
 * anything it needs ([com.ltots.app.AppProcess]): while the music plays Android can end the big
 * one. The screen is one more controller of the session, with a line for the rest of the
 * engine's state and settings ([PlaybackBridge]).
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    internal var session: MediaSession? = null
        private set
    private var exo: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    /** True while the stall guard has let the wake lock go. */
    private var wakeReleasedForStall = false

    /** The line to LToTS's own screen, in the other process. */
    internal lateinit var bridge: PlaybackBridge.Publisher
        private set

    /** The player holds, or held, a queue: emptying it then means it was cleared. */
    private var hadQueue = false

    /** Let go of already ([letGo]), and not loaded again since. */
    private var released = false

    /** Started by a play button (headphones, notification): it has to reach the foreground or say it can't. */
    private var startedByButton = false

    /** Paused (or ended) for [PAUSE_GRACE_MS]: nothing to stay alive for any more. */
    private val releaseIdle = Runnable {
        val p = exo ?: return@Runnable
        if (!activelyPlaying(p)) letGo(p)
    }

    /**
     * Lets go of everything that keeps LToTS alive or the phone busy: the decoder, the audio
     * output and ExoPlayer's wake lock (stopping the player releases all three), pre-rendering's
     * own, and the foreground service. The queue stays, here (while the process lasts) and on
     * disk: pressing play picks up exactly where it stopped.
     */
    private fun letGo(p: ExoPlayer) {
        handler.removeCallbacks(releaseIdle)
        handler.removeCallbacks(stallGuard)
        PlaybackStateStore.capture(p)?.let { PlaybackStateStore.saveLater(this, it) }
        SaveAll.soon()
        PreRender.cancel()
        released = true
        val ended = p.playbackState == Player.STATE_ENDED
        // Stopped at its end or by an error, the player still "wants" to play: not any more.
        p.pause()
        p.stop()
        if (ended) p.seekToDefaultPosition()
        restoreWake()
        // The notification stays, but can be swiped away: its play button carries on.
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    /** Saves the queue and position in the background (nothing to save with an empty player). */
    private fun saveState(p: Player) {
        PlaybackStateStore.capture(p)?.let { PlaybackStateStore.saveLater(this, it) }
    }

    /**
     * Just paused: saves the place again once it's exact. Until then [ExoPlayer.getCurrentPosition]
     * says where the song was when the playback thread last woke up, which is seconds ago with
     * [com.ltots.app.audio.ScreenOffBuffer]'s long buffer. That thread works out the real place
     * as it stops the sound, and nothing announces it: the message goes through the same thread
     * after the pause, so it's back here right after the place is.
     */
    private fun saveSettledPlace(p: ExoPlayer) {
        val savedAt = p.currentPosition
        p.createMessage { _, _ ->
            if (exo === p && !p.playWhenReady && p.currentPosition != savedAt) saveState(p)
        }.setLooper(handler.looper).send()
    }

    /** Still stuck buffering with the screen off: stop holding the phone awake for it. */
    private val stallGuard = Runnable {
        val p = exo ?: return@Runnable
        if (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING && !ScreenState.screenOn.value) {
            p.setWakeMode(C.WAKE_MODE_NONE)
            wakeReleasedForStall = true
        }
    }

    /** The screen came on: a stalled stream gets its wake lock back while you're looking. */
    private val screenListener = ScreenState.Listener { screenOn, _ ->
        if (screenOn) restoreWake() else exo?.let { updateStallGuard(it) }
        // The phone is awake for this anyway: a good moment to note how far the song has got.
        exo?.let { if (activelyPlaying(it)) saveState(it) }
    }

    override fun onCreate() {
        super.onCreate()
        AudioEngine.init(this)
        PowerStats.init(this)
        bridge = PlaybackBridge.Publisher(this) { screen, extras -> session?.setSessionExtras(screen, extras) }
        AudioEngine.onFrontChanged = { front ->
            if (AppProcess.isPlayback) CrashReport.inFront = front
            // LToTS leaves the screen and may be ended: a good moment to note how far the song is.
            if (!front) exo?.let { if (activelyPlaying(it)) saveState(it) }
        }
        // Media3 would hold the service in the foreground for 10 minutes after a pause. A little
        // less than LToTS's own grace, so it has let go by the time the service stops itself.
        setForegroundServiceTimeoutMs(PAUSE_GRACE_MS - 2_000L)
        setListener(object : MediaSessionService.Listener {
            // Android 12+ can refuse to put a service in the foreground from the background. The
            // music plays on for as long as Android lets it; opening LToTS puts it right.
            override fun onForegroundServiceStartNotAllowedException() {
                CrashReport.handled("PlaybackService.startForeground", IllegalStateException("Android didn't allow it from the background"))
            }
        })
        val player = AudioEngine.buildPlayer(this)
        exo = player
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying) SleepTimer.onPaused()
                remember(player, events)
                if (!events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) return
                handler.removeCallbacks(releaseIdle)
                if (player.playbackState != Player.STATE_IDLE) released = false
                // Paused, ended, or stopped by an error.
                if (!activelyPlaying(player) && player.mediaItemCount > 0 && !released) {
                    handler.postDelayed(releaseIdle, PAUSE_GRACE_MS)
                }
                exo?.let { updateStallGuard(it) }
            }

            /** Dragging the seek bar (or a lyrics line) while it plays: from there, if LToTS is ended now. */
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && player.mediaItemCount > 0) saveState(player)
            }

            /** Keeps the saved queue and position up to date with whatever just changed. */
            private fun remember(player: Player, events: Player.Events) {
                if (player.mediaItemCount == 0) {
                    if (hadQueue && events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                        hadQueue = false
                        PlaybackStateStore.clear(this@PlaybackService)
                    }
                    return
                }
                hadQueue = true
                val paused = events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && !player.playWhenReady
                if (paused || events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) saveState(player)
                if (paused) {
                    exo?.let { saveSettledPlace(it) }
                    SaveAll.soon()
                }
            }
        })
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // In shuffle with repeat on, Back at the song the shuffle started on restarts it, rather
        // than wrapping round to the end of the order (a song you never played).
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(player) {
            private fun atShuffleStart() = player.shuffleModeEnabled && player.repeatMode == Player.REPEAT_MODE_ALL &&
                !player.currentTimeline.isEmpty && player.currentMediaItemIndex == player.currentTimeline.getFirstWindowIndex(true)
            override fun seekToPrevious() { if (atShuffleStart()) player.seekTo(0L) else super.seekToPrevious() }
            override fun seekToPreviousMediaItem() { if (atShuffleStart()) player.seekTo(0L) else super.seekToPreviousMediaItem() }
        }
        session = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(openApp)
            .setMediaButtonPreferences(sleepButtons())
            .setCallback(SessionCallback())
            .build()
        SleepTimer.init(this)
        SleepTimer.onChanged = { runCatching { session?.setMediaButtonPreferences(sleepButtons()) } }
        ScreenState.addListener(screenListener)
    }

    internal inner class SessionCallback : MediaSession.Callback {
        // Everyone gets the sleep timer's moon button (the notification, the lock screen); only
        // LToTS's own screen gets the engine's state and may change it.
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(SLEEP_COMMAND)
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (PlaybackBridge.isScreen(controller)) {
                commands.add(PlaybackBridge.COMMAND)
                result.setSessionExtras(bridge.snapshot())
            }
            return result.setAvailableSessionCommands(commands.build()).build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (!PlaybackBridge.isScreen(controller)) return
            bridge.connected(controller)
            showSavedQueue()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) = bridge.disconnected(controller)

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == SLEEP_ACTION) {
                SleepTimer.toggle(this@PlaybackService)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == PlaybackBridge.COMMAND.customAction && PlaybackBridge.isScreen(controller)) {
                bridge.handle(controller, args)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        // Controllers don't pass the playable URI across, so restore it from requestMetadata.
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { item ->
                val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                if (uri != null) item.buildUpon().setUri(uri).build() else item
            }.toMutableList()
        )

        /**
         * Play was pressed with nothing in the player (LToTS had been ended): the queue as it was
         * left, at the same song and millisecond, without the songs deleted since. Media3 then
         * prepares and plays it.
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val saved = runCatching {
                PlaybackStateStore.load(this@PlaybackService)?.let { PlaybackStateStore.playable(this@PlaybackService, it) }
            }.onFailure { CrashReport.handled("PlaybackService.resume", it) }.getOrNull()
            if (saved == null) {
                if (isForPlayback) nothingToResume()
                return Futures.immediateFailedFuture(UnsupportedOperationException("No queue to resume"))
            }
            if (isForPlayback) exo?.let {
                it.repeatMode = saved.repeatMode
                it.shuffleModeEnabled = saved.shuffleModeEnabled
            }
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(saved.items, saved.currentIndex, saved.positionMs))
        }
    }

    private var lookingForQueue = false

    /**
     * LToTS opened and the player is new (its process had been ended): the queue as it was left,
     * paused, so the last song is there to go on with instead of an empty player. The songs
     * aren't even loaded: no decoder, no wake lock, no notification, until play is pressed.
     */
    private fun showSavedQueue() {
        val p = exo ?: return
        if (p.mediaItemCount > 0 || hadQueue || lookingForQueue || !PlaybackStateStore.hasSaved(this)) return
        lookingForQueue = true
        // Reading it, and checking which songs are still there, takes a moment with a long queue.
        Thread({
            val saved = runCatching { PlaybackStateStore.load(this)?.let { PlaybackStateStore.playable(this, it) } }
                .onFailure { CrashReport.handled("PlaybackService.showSavedQueue", it) }.getOrNull()
            handler.post {
                lookingForQueue = false
                val now = exo
                // Something was played (or the play button brought the queue back) meanwhile.
                if (saved == null || now == null || now.mediaItemCount > 0 || hadQueue) return@post
                now.playWhenReady = false
                now.repeatMode = saved.repeatMode
                now.shuffleModeEnabled = saved.shuffleModeEnabled
                now.setMediaItems(saved.items, saved.currentIndex, saved.positionMs)
            }
        }, "LToTS-saved-queue").apply { isDaemon = true; start() }
    }

    /**
     * Media3 starts the service this way before it goes to the foreground, and is ready for one kind
     * of refusal only. Android (and some makers' versions of it) also refuses with a
     * SecurityException ("process is bad", auto-start switched off), which would end LToTS when it
     * comes with a late cover for the notification: told to Media3 as the kind it knows.
     */
    override fun startForegroundService(service: Intent?): ComponentName? = try {
        super.startForegroundService(service)
    } catch (e: SecurityException) {
        throw ForegroundServiceStartNotAllowedException(e.message ?: "refused").apply { initCause(e) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startedByButton = intent?.action == Intent.ACTION_MEDIA_BUTTON
        super.onStartCommand(intent, flags, startId)
        // Ended by Android: a service brought back by itself would only sit there with no music.
        return START_NOT_STICKY
    }

    /**
     * A play button started LToTS and there's nothing to play (every song of the queue is gone).
     * Android ends an app whose service was started for the foreground and never went there, so
     * it does for an instant, and stops.
     */
    private fun nothingToResume() {
        if (!startedByButton || isPlaybackOngoing) return
        startedByButton = false
        runCatching {
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID), NotificationManager.IMPORTANCE_LOW)
            )
            val note = NotificationCompat.Builder(this, channel)
                .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
                .setContentTitle(getString(com.ltots.app.R.string.app_name))
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                .build()
            ServiceCompat.startForeground(this, NOTHING_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }.onFailure { CrashReport.handled("PlaybackService.nothingToResume", it) }
        stopSelf()
    }

    /**
     * Buffering with play pressed: start the stall clock (if the lock isn't already let go).
     * Anything else (playing, paused, ended): no clock, and the lock goes back to normal.
     */
    private fun updateStallGuard(p: ExoPlayer) {
        handler.removeCallbacks(stallGuard)
        val stuck = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING
        if (!stuck) {
            restoreWake()
            return
        }
        if (!wakeReleasedForStall && !ScreenState.screenOn.value) handler.postDelayed(stallGuard, STALL_MS)
    }

    private fun restoreWake() {
        handler.removeCallbacks(stallGuard)
        if (!wakeReleasedForStall) return
        wakeReleasedForStall = false
        exo?.setWakeMode(C.WAKE_MODE_LOCAL)
    }

    /** The notification's extra buttons (none if the moon can't be made on this phone). */
    private fun sleepButtons(): List<CommandButton> = runCatching { listOf(sleepButton()) }.getOrDefault(emptyList())

    /** The moon: filled while the timer runs. Tap starts the usual length, or stops it. */
    private fun sleepButton(): CommandButton {
        val on = SleepTimer.state.value != null
        return CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(if (on) com.ltots.app.R.drawable.ic_sleep_on else com.ltots.app.R.drawable.ic_sleep)
            .setDisplayName(if (on) "Stop sleep timer" else "Sleep timer (${AudioEngine.settings.value.sleepMinutes} min)")
            .setSessionCommand(SLEEP_COMMAND)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = exo
        if (p != null) PlaybackStateStore.capture(p)?.let { PlaybackStateStore.saveNow(this, it) }
        SaveAll.now()
        if (p != null && activelyPlaying(p)) return
        // The main of a room: the other phones can press play, so the player has to stay.
        if (p != null && com.ltots.app.rooms.RoomStream.active) {
            letGo(p)
            return
        }
        // Not playing: nothing of LToTS has to stay. A connection from this process (a room's)
        // would keep the service; the screen's lets go by itself.
        handler.removeCallbacks(releaseIdle)
        PreRender.cancel()
        p?.stop()
        PlayerConnection.disconnect()
        pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        exo?.let { p -> PlaybackStateStore.capture(p)?.let { PlaybackStateStore.saveNow(this, it) } }
        PlaybackStateStore.flush(this)
        ScreenState.removeListener(screenListener)
        handler.removeCallbacks(releaseIdle)
        handler.removeCallbacks(stallGuard)
        SleepTimer.onChanged = null
        SleepTimer.onPlayerClosed()
        AudioEngine.onFrontChanged = null
        bridge.close()
        session?.run {
            release()
            session = null
        }
        exo = null
        com.ltots.app.audio.Crossfade.detach()
        AudioEngine.releasePlayer()
        SaveAll.now()
        super.onDestroy()
    }

    internal companion object {
        /** How long after a pause LToTS still asks to be kept alive (a call, a quick word). */
        const val PAUSE_GRACE_MS = 45_000L
        private const val NOTHING_ID = 1002
        /** How long a stream may sit buffering with the screen off before the wake lock is let go. */
        const val STALL_MS = 60 * 1000L
        const val SLEEP_ACTION = "com.ltots.app.SLEEP_TIMER_TOGGLE"
        val SLEEP_COMMAND = SessionCommand(SLEEP_ACTION, Bundle.EMPTY)

        /** Music is playing, or about to (loading): the only time LToTS resists being ended. */
        fun activelyPlaying(p: Player): Boolean = p.playWhenReady && p.mediaItemCount > 0 &&
            (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING)
    }
}

/**
 * The headphones' play button (or the car's) while LToTS isn't running: starts the player, which
 * carries on with the saved queue. Without one LToTS isn't started at all: a media service that
 * was started and has nothing to play would be ended by Android as misbehaving.
 */
@UnstableApi
class ResumeButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean =
        PlaybackStateStore.hasSaved(context)

    override fun onForegroundServiceStartNotAllowedException(
        context: Context,
        intent: Intent,
        e: ForegroundServiceStartNotAllowedException,
    ) = CrashReport.handled("ResumeButtonReceiver", e)
}

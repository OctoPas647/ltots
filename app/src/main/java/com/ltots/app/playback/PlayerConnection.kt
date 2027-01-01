package com.ltots.app.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.ltots.app.AppProcess
import com.ltots.app.CrashReport
import com.ltots.app.audio.AudioEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Connects the screen to the playback service, which runs in `:playback`; that process starts
 * with the first connection.
 *
 * The connection lasts as long as LToTS is on screen and [LINGER_MS] more. After that it's let
 * go: the player then sends nothing to a screen nobody sees, and with nothing playing its process
 * can end too. It's made again as LToTS comes back, or for a moment when something in the
 * background has a command for the player.
 */
@UnstableApi
object PlayerConnection {
    private const val LINGER_MS = 2_000L
    /** A connection made while LToTS isn't on screen: long enough for what it was made for. */
    private const val ERRAND_MS = 10_000L
    private const val RETRIES = 6

    private val _controller = MutableStateFlow<MediaController?>(null)
    val controller: StateFlow<MediaController?> = _controller
    private var connecting = false
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var onScreen = false
    private var failures = 0

    /** The last connection ended by itself: the process that plays has gone. */
    @Volatile var lost = false
        private set

    fun connect(context: Context) {
        if (_controller.value != null || connecting) return
        connecting = true
        app = context.applicationContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context.applicationContext, token)
            // The service tells LToTS's screen everything and takes its commands (PlaybackBridge).
            .setConnectionHints(Bundle().apply { putBoolean(PlaybackBridge.HINT_SCREEN, AppProcess.hasUi) })
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    if (AudioEngine.remote && _controller.value === controller) PlaybackBridge.received(extras)
                }

                override fun onDisconnected(controller: MediaController) = ended(controller)
            })
            .buildAsync()
        future.addListener({
            connecting = false
            val c = runCatching { future.get() }.getOrNull()
            if (!AudioEngine.remote) { _controller.value = c; return@addListener }
            if (c == null) { retry(); return@addListener }
            failures = 0
            lost = false
            _controller.value = c
            AudioEngine.attachRemote(c)
            PlaybackBridge.connected(c.sessionExtras) { args ->
                if (_controller.value === c) c.sendCustomCommand(PlaybackBridge.COMMAND, args)
            }
            if (!onScreen) letGoLater(ERRAND_MS)
        }, MoreExecutors.directExecutor())
    }

    fun disconnect() {
        val c = _controller.value ?: return
        _controller.value = null
        if (AudioEngine.remote) {
            PlaybackBridge.disconnected()
            AudioEngine.remoteLost()
        }
        c.release()
    }

    /** LToTS came to the screen, or left it. */
    fun setOnScreen(context: Context, on: Boolean) {
        onScreen = on
        main.removeCallbacks(letGo)
        if (on) { failures = 0; connect(context) } else if (AudioEngine.remote) letGoLater(LINGER_MS)
    }

    /** Somebody asked for music and the player isn't there: no waiting for the next try. */
    fun wanted() {
        failures = 0
        app?.let { connect(it) }
    }

    private val letGo = Runnable { if (!onScreen) disconnect() }

    private fun letGoLater(ms: Long) {
        main.removeCallbacks(letGo)
        main.postDelayed(letGo, ms)
    }

    /** `:playback` ended (Android took it, or it crashed) while this was connected to it. */
    private fun ended(c: MediaController) {
        if (!AudioEngine.remote || _controller.value !== c) return
        CrashReport.step("the player's process went away")
        lost = true
        _controller.value = null
        PlaybackBridge.disconnected()
        AudioEngine.remoteLost()
        retry()
    }

    /** With LToTS on screen it's wanted back (it comes with the queue as it was, paused), but not for ever. */
    private fun retry() {
        if (!onScreen || failures >= RETRIES) return
        val wait = 300L shl failures++
        main.postDelayed({ app?.let { if (onScreen) connect(it) } }, wait)
    }
}

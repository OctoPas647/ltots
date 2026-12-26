package com.ltots.app

import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.RealPlayerTest
import com.ltots.app.playback.PlaybackService
import com.ltots.app.playback.PlaybackStateStore
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The real [PlaybackService] with a few short songs, for the tests that take it through its whole life. */
internal class ServiceRig(private val ctx: Context) {
    private var controller: ServiceController<PlaybackService>? = null
    val player: ExoPlayer get() = AudioEngine.player.value!!

    fun start(): PlaybackService = Robolectric.buildService(PlaybackService::class.java).create().also { controller = it }.get()

    fun destroy() {
        controller?.destroy()
        controller = null
    }

    fun songs(n: Int = 3) = (1..n).map { i ->
        val f = File(ctx.cacheDir, "rig$i.wav")
        if (!f.exists()) RealPlayerTest.writeWav(f, 3, sr = 8000)
        // (Uri.fromFile loses a Windows path before Android 14; on a phone they all start with "/".)
        val uri = Uri.parse(f.toURI().toString())
        MediaItem.Builder().setMediaId("song:$i").setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song $i").build())
            .build()
    }

    /** Loading counts as playing: the simulated phone has no audio output that takes its time. */
    fun play(index: Int = 0, positionMs: Long = 0) {
        player.setMediaItems(songs(), index, positionMs)
        player.prepare()
        player.play()
        idle()
        assertTrue("playing", PlaybackService.activelyPlaying(player))
    }

    /** What's on disk to carry on from. */
    fun saved(): PlaybackStateStore.State? {
        PlaybackStateStore.flush(ctx)
        return PlaybackStateStore.load(ctx)
    }

    fun forgetSaved() {
        PlaybackStateStore.clear(ctx)
        PlaybackStateStore.flush(ctx)
    }
}

/** Lets the main thread run: what's due now, or everything due in the next [ms]. */
internal fun idle(ms: Long = 0) = if (ms == 0L) ShadowLooper.idleMainLooper() else ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

/** Waits (in real time) for something another thread does, letting the main thread run meanwhile. */
internal fun waitFor(what: String, ms: Long = 5_000, ok: () -> Boolean) {
    val end = System.currentTimeMillis() + ms
    while (!ok()) {
        assertTrue("timed out: $what", System.currentTimeMillis() < end)
        Thread.sleep(10)
        idle()
    }
}

internal fun setPrivate(o: Any, field: String, value: Any?, of: Class<*> = o.javaClass) =
    of.getDeclaredField(field).apply { isAccessible = true }.set(o, value)

internal fun getPrivate(o: Any, field: String, of: Class<*> = o.javaClass): Any? =
    of.getDeclaredField(field).apply { isAccessible = true }.get(o)

/** Android 12+ refusing a foreground service from the background. */
internal fun notAllowed() = ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false")

/** An app context from which no foreground service may be started, for the reason [why] gives. */
internal class RefusingContext(base: Context, private val why: () -> RuntimeException) : ContextWrapper(base) {
    var asked = 0
        private set
    override fun getApplicationContext(): Context = this
    override fun startForegroundService(service: Intent?): ComponentName? { asked++; throw why() }
}

/** Keeps every wake lock ever taken (Robolectric's own only remembers the last). */
@Implements(PowerManager.WakeLock::class)
class EveryWakeLock : ShadowPowerManager.ShadowWakeLock() {
    @RealObject private lateinit var real: PowerManager.WakeLock

    @Implementation override fun acquire() { taken.addIfAbsent(real); super.acquire() }
    @Implementation override fun acquire(timeout: Long) { taken.addIfAbsent(real); super.acquire(timeout) }

    companion object {
        val taken = CopyOnWriteArrayList<PowerManager.WakeLock>()
        val held: List<PowerManager.WakeLock> get() = taken.filter { it.isHeld }
    }
}

package com.ltots.app.playback

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.RealPlayerTest
import com.ltots.app.data.SongProfile
import com.ltots.app.data.Store
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The playback service: starts and stops cleanly, stays only while music plays (and 45 s after a
 * pause), and carries on where it was after Android ended it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PlaybackServiceTest {
    private lateinit var ctx: Context
    private var controller: ServiceController<PlaybackService>? = null

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        PlaybackStateStore.clear(ctx)
        PlaybackStateStore.flush(ctx)
    }

    @After fun tearDown() {
        controller?.destroy()
        SleepTimer.cancel()
    }

    private fun start(): PlaybackService = Robolectric.buildService(PlaybackService::class.java).create().also { controller = it }.get()

    private fun destroy() {
        controller?.destroy()
        controller = null
    }

    private val player: ExoPlayer get() = AudioEngine.player.value!!

    private fun songs(n: Int) = (1..n).map { i ->
        val f = File(ctx.cacheDir, "s$i.wav")
        if (!f.exists()) RealPlayerTest.writeWav(f, 3, sr = 8000)
        val uri = Uri.fromFile(f)
        MediaItem.Builder().setMediaId("song:$i").setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song $i").setExtras(Bundle().apply { putLong("trackId", i.toLong()) }).build())
            .build()
    }

    private fun idle(ms: Long = 0) = if (ms == 0L) ShadowLooper.idleMainLooper() else ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** Loading counts as playing; without prepare the simulated player never leaves "idle". */
    private fun playing(index: Int = 0, pos: Long = 0) {
        player.setMediaItems(songs(3), index, pos)
        player.prepare()
        player.playWhenReady = true
        idle()
        assertTrue(PlaybackService.activelyPlaying(player))
    }

    private fun saved(): PlaybackStateStore.State? {
        PlaybackStateStore.flush(ctx)
        return PlaybackStateStore.load(ctx)
    }

    private fun someone() = MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.android.systemui", 1, 1, 1, 1, true, Bundle.EMPTY, true)

    @Test fun startsAndStops() {
        val s = start()
        idle()
        SleepTimer.toggle(s)
        idle()
        SleepTimer.toggle(s)
        idle()
        destroy()
        // Opening and closing LToTS without playing anything saves no queue.
        assertNull(saved())
    }

    @Test fun pauseSavesTheExactPlace() {
        start()
        playing(index = 1, pos = 1_500)
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.pause()
        idle()
        val s = saved()!!
        assertEquals(1, s.currentIndex)
        assertEquals(player.currentPosition, s.positionMs)
        assertTrue(s.positionMs >= 1_500)
        assertTrue(s.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, s.repeatMode)
        assertEquals(2L, s.items[1].mediaMetadata.extras!!.getLong("trackId"))
    }

    /**
     * The playback thread sleeps for long stretches, and the player's position is as old as its
     * last wake-up. The exact one is known only once that thread has handled the pause.
     */
    @Test fun aPauseSavesThePlaceOnceItsExact() {
        start()
        player.repeatMode = Player.REPEAT_MODE_ONE
        playing(index = 1)
        var moved = 0
        repeat(10) { round ->
            player.play()
            // (The simulated output starts with the clock.)
            val from = player.currentPosition
            com.ltots.app.waitFor("round $round: sound") { idle(20); player.currentPosition != from }
            // The playback thread is busy: whatever plays meanwhile, the player doesn't know yet.
            val busy = java.util.concurrent.CountDownLatch(1)
            player.createMessage { _, _ -> busy.await(5, TimeUnit.SECONDS) }.send()
            idle(200)
            player.pause()
            val early = player.currentPosition
            // Through the playback thread and back, after the pause.
            var settled = false
            player.createMessage { _, _ -> settled = true }.setLooper(android.os.Looper.getMainLooper()).send()
            busy.countDown()
            com.ltots.app.waitFor("round $round: paused") { settled }
            if (player.currentPosition != early) moved++
            val s = saved()!!
            assertEquals("round $round, first said to be at $early", player.currentPosition, s.positionMs)
            assertEquals(1, s.currentIndex)
        }
        assertTrue("the first answer is never exact here", moved > 0)
    }

    @Test fun everyChangeIsSaved() {
        start()
        player.setMediaItems(songs(3))
        idle()
        assertEquals(3, saved()!!.items.size)
        player.seekTo(2, 0)
        idle()
        assertEquals("song change", 2, saved()!!.currentIndex)
        player.removeMediaItem(0)
        idle()
        assertEquals("queue", listOf("song:2", "song:3"), saved()!!.items.map { it.mediaId })
        player.repeatMode = Player.REPEAT_MODE_ONE
        idle()
        assertEquals(Player.REPEAT_MODE_ONE, saved()!!.repeatMode)
        player.shuffleModeEnabled = true
        idle()
        assertTrue(saved()!!.shuffleModeEnabled)
        player.clearMediaItems()
        idle()
        assertNull("a cleared queue doesn't come back", saved())
    }

    @Test fun letsGoFortyFiveSecondsAfterAPause() {
        val s = start()
        playing(index = 1, pos = 1_000)
        // Something still waiting to be saved goes to disk with it.
        Store.saveProfile("song:2", SongProfile(pitchCents = 300))
        player.pause()
        idle(PlaybackService.PAUSE_GRACE_MS - 1_000)
        assertFalse("a short pause changes nothing", shadowOf(s).isStoppedBySelf)
        assertTrue(player.playbackState != Player.STATE_IDLE)
        val at = player.currentPosition

        idle(2_000)
        assertTrue("stopped itself", shadowOf(s).isStoppedBySelf)
        assertEquals("the decoder, output and wake lock are released", Player.STATE_IDLE, player.playbackState)
        assertTrue("out of the foreground", shadowOf(s).isForegroundStopped)
        // The queue and place are still there, and on disk.
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(at, player.currentPosition)
        assertEquals(at, saved()!!.positionMs)
        val profiles = File(ctx.filesDir, "ltots/users/u1/profiles")
        val end = System.currentTimeMillis() + 5_000
        while (profiles.list().isNullOrEmpty() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue("the song's own sound is saved", !profiles.list().isNullOrEmpty())
    }

    @Test fun resumingWithinTheGraceKeepsIt() {
        val s = start()
        playing()
        player.pause()
        idle(30_000)
        player.setMediaItems(songs(3)) // (the simulated songs are over quickly)
        player.play()
        player.prepare()
        assertTrue(PlaybackService.activelyPlaying(player))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(shadowOf(s).isStoppedBySelf)
    }

    @Test fun swipedAwayWhilePaused() {
        val s = start()
        playing(index = 2, pos = 700)
        player.pause()
        idle()
        s.onTaskRemoved(null)
        assertTrue("at once, not after the grace", shadowOf(s).isStoppedBySelf)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(2, PlaybackStateStore.load(ctx)!!.currentIndex)
    }

    @Test fun swipedAwayWhilePlaying() {
        val s = start()
        playing(index = 1)
        s.onTaskRemoved(null)
        assertFalse("the music plays on", shadowOf(s).isStoppedBySelf)
        assertTrue(PlaybackService.activelyPlaying(player))
        // Even so the place is safe, should Android end it anyway.
        assertEquals(1, PlaybackStateStore.load(ctx)!!.currentIndex)
    }

    @Test fun resumesExactlyWhereItWas() {
        PlaybackStateStore.saveNow(
            ctx, PlaybackStateStore.State(songs(4), 2, 1_234, shuffleModeEnabled = true, repeatMode = Player.REPEAT_MODE_ONE, savedAtWallMs = 1L),
        )
        File(ctx.cacheDir, "s1.wav").delete() // deleted while LToTS was gone
        val s = start()
        val r = s.SessionCallback().onPlaybackResumption(s.session!!, someone(), true).get()
        assertEquals(listOf("song:2", "song:3", "song:4"), r.mediaItems.map { it.mediaId })
        assertEquals(1, r.startIndex)
        assertEquals(1_234L, r.startPositionMs)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
        // Setting those up doesn't lose the saved queue.
        idle()
        assertEquals(4, saved()!!.items.size)
    }

    @Test fun askingWhatWouldPlayChangesNothing() {
        PlaybackStateStore.saveNow(ctx, PlaybackStateStore.State(songs(1), 0, 5, shuffleModeEnabled = true, repeatMode = Player.REPEAT_MODE_ONE, savedAtWallMs = 1L))
        val s = start()
        assertEquals(5L, s.SessionCallback().onPlaybackResumption(s.session!!, someone(), false).get().startPositionMs)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
    }

    // ---- LToTS opens again after Android ended the player ------------------------------------------

    private fun screen() = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        ctx.packageName, 1, android.os.Process.myUid(), 1, 1, true, Bundle().apply { putBoolean(PlaybackBridge.HINT_SCREEN, true) }, true,
    )

    /** The queue is looked up in the background. */
    private fun waitForQueue(want: Int) {
        val end = System.currentTimeMillis() + 5_000
        while (player.mediaItemCount != want && System.currentTimeMillis() < end) { Thread.sleep(10); idle() }
        assertEquals(want, player.mediaItemCount)
    }

    private fun connectScreen(s: PlaybackService) {
        val cb = s.SessionCallback()
        val who = screen()
        val r = cb.onConnect(s.session!!, who)
        assertTrue("the screen may send commands", r.availableSessionCommands.contains(PlaybackBridge.COMMAND))
        cb.onPostConnect(s.session!!, who)
    }

    @Test fun openingLToTSShowsTheLastSongPaused() {
        PlaybackStateStore.saveNow(ctx, PlaybackStateStore.State(songs(4), 2, 1_234, shuffleModeEnabled = true, repeatMode = Player.REPEAT_MODE_ALL, savedAtWallMs = 1L))
        File(ctx.cacheDir, "s1.wav").delete()
        val s = start()
        connectScreen(s)
        waitForQueue(3)
        assertEquals(listOf("song:2", "song:3", "song:4"), (0 until 3).map { player.getMediaItemAt(it).mediaId })
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(1_234L, player.currentPosition)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        // Paused, and nothing that costs anything has started.
        assertFalse(player.playWhenReady)
        assertEquals("not even loaded", Player.STATE_IDLE, player.playbackState)
        idle(PlaybackService.PAUSE_GRACE_MS + 1_000)
        assertEquals("never in the foreground", 0, shadowOf(s).lastForegroundNotificationId)
        assertNull("nor started", shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedService)
        assertFalse(shadowOf(s).isStoppedBySelf)
        assertNull("no wake lock", org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()?.takeIf { it.isHeld })
        // Play carries on from there.
        player.prepare()
        player.play()
        idle()
        assertTrue(PlaybackService.activelyPlaying(player))
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test fun openingLToTSLeavesARunningPlayerAlone() {
        PlaybackStateStore.saveNow(ctx, PlaybackStateStore.State(songs(4), 3, 500, false, Player.REPEAT_MODE_OFF, 1L))
        val s = start()
        playing(index = 1)
        connectScreen(s)
        Thread.sleep(200)
        idle()
        assertEquals(3, player.mediaItemCount)
        assertTrue(player.playWhenReady)
    }

    @Test fun othersConnectingDontBringTheQueueBack() {
        PlaybackStateStore.saveNow(ctx, PlaybackStateStore.State(songs(2), 0, 0, false, Player.REPEAT_MODE_OFF, 1L))
        val s = start()
        val cb = s.SessionCallback()
        val r = cb.onConnect(s.session!!, someone())
        assertFalse("nor may they send commands", r.availableSessionCommands.contains(PlaybackBridge.COMMAND))
        assertNull("or get the state", r.sessionExtras?.getString(PlaybackBridge.Section.SOUND.name))
        cb.onPostConnect(s.session!!, someone())
        Thread.sleep(200)
        idle()
        assertEquals(0, player.mediaItemCount)
    }

    @Test fun aClearedQueueStaysCleared() {
        val s = start()
        player.setMediaItems(songs(3))
        idle()
        player.clearMediaItems()
        idle()
        connectScreen(s)
        Thread.sleep(200)
        idle()
        assertEquals(0, player.mediaItemCount)
    }

    /** Tapping the seek bar or a lyrics line, without a pause after it. */
    @Test fun seekingSavesTheNewPlace() {
        start()
        playing(index = 0, pos = 100)
        player.seekTo(2_000)
        idle()
        val s = saved()!!
        assertEquals(0, s.currentIndex)
        assertTrue("at ${s.positionMs}", s.positionMs >= 2_000)
    }

    @Test fun leavingTheScreenSavesThePlace() {
        start()
        AudioEngine.setAppInFront(true)
        playing(index = 1, pos = 400)
        PlaybackStateStore.clear(ctx)
        PlaybackStateStore.flush(ctx)
        AudioEngine.setAppInFront(false)
        assertEquals(1, saved()!!.currentIndex)
        // Paused, that has been saved already.
        player.pause()
        idle()
        AudioEngine.setAppInFront(true)
        PlaybackStateStore.clear(ctx)
        PlaybackStateStore.flush(ctx)
        AudioEngine.setAppInFront(false)
        assertNull(saved())
    }

    /** The real thing: Media3's own controller on the session, commands one way and state the other. */
    @Test fun aRealControllerCarriesTheBridge() {
        val s = start()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val binder = s.onBind(Intent(androidx.media3.session.MediaSessionService.SERVICE_INTERFACE))
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), binder)
        val extras = ArrayList<Bundle>()
        val future = androidx.media3.session.MediaController.Builder(ctx, androidx.media3.session.SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java)))
            .setConnectionHints(Bundle().apply { putBoolean(PlaybackBridge.HINT_SCREEN, true) })
            .setListener(object : androidx.media3.session.MediaController.Listener {
                override fun onExtrasChanged(controller: androidx.media3.session.MediaController, e: Bundle) { extras += e }
            }).buildAsync()
        val end = System.currentTimeMillis() + 5_000
        while (!future.isDone && System.currentTimeMillis() < end) { idle(); Thread.sleep(5) }
        val c = future.get()
        assertEquals("everything on connecting", PlaybackBridge.Section.entries.map { it.name }.toSet(), c.sessionExtras.keySet().filter { k -> PlaybackBridge.Section.entries.any { it.name == k } }.toSet())
        assertEquals(1, s.bridge.connectedScreens)

        c.sendCustomCommand(PlaybackBridge.COMMAND, Bundle().apply { putString("op", "TIMER_START"); putLong("seq", 7); putInt("v", 25) })
        idle()
        assertTrue("the command ran", SleepTimer.state.value != null)
        val told = extras.last { it.containsKey(PlaybackBridge.Section.TIMER.name) }
        assertEquals("and the state says so", 7L, told.getLong(PlaybackBridge.ACK))
        c.release()
        idle()
        assertEquals("the screen closed", 0, s.bridge.connectedScreens)
    }

    private fun playButton() = Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(ComponentName(ctx, PlaybackService::class.java))
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))

    /** The whole way: LToTS ended by Android, play pressed on the headphones. */
    @Test fun theHeadphonesPlayButtonCarriesOn() {
        start()
        playing(index = 1, pos = 900)
        player.pause()
        idle()
        val at = player.currentPosition
        destroy() // and with it the player and its queue

        val s = start()
        assertEquals(0, player.mediaItemCount)
        s.onStartCommand(playButton(), 0, 1)
        idle()
        assertEquals(3, player.mediaItemCount)
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue("from ${player.currentPosition}, paused at $at", player.currentPosition >= at)
        assertTrue(player.playWhenReady)
    }

    /** Started for the foreground with every song gone: it must go there once, or Android ends the app. */
    @Test fun nothingLeftToResumeStopsCleanly() {
        PlaybackStateStore.saveNow(ctx, PlaybackStateStore.State(songs(1), 0, 0, false, Player.REPEAT_MODE_OFF, 1L))
        File(ctx.cacheDir, "s1.wav").delete()
        val s = start()
        s.onStartCommand(playButton(), 0, 1)
        idle()
        assertTrue("went to the foreground", shadowOf(s).lastForegroundNotificationId != 0)
        assertTrue(shadowOf(s).isForegroundStopped)
        assertTrue(shadowOf(s).isStoppedBySelf)
    }

    @Test fun thePlayButtonOnlyStartsLToTSWithSomethingToPlay() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).clearStartedServices()
        ResumeButtonReceiver().onReceive(ctx, playButton())
        assertNull(shadowOf(app).nextStartedService)
        PlaybackStateStore.saveNow(ctx, PlaybackStateStore.State(songs(1), 0, 0, false, Player.REPEAT_MODE_OFF, 1L))
        ResumeButtonReceiver().onReceive(ctx, playButton())
        assertEquals(PlaybackService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
    }
}

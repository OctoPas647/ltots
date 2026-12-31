package com.ltots.app.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.AppSettings
import com.ltots.app.data.Store
import com.ltots.app.playback.ScreenState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The real engine and player with a song the audio chip can't take: LToTS stays out of the way while
 * there's nothing to do, and comes in, once and where the song was, when there is.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class EngineBypassTest {
    private lateinit var ctx: Context
    private lateinit var player: ExoPlayer

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Store.init(ctx)
        ScreenState.setScreenOnForTest(true)
        AudioEngine.init(ctx)
        AudioEngine.setAppInFront(true)
        AudioEngine.updateSettings { AppSettings(batteryEq = false) }
        AudioEngine.updateEq { EqState(enabled = false) }
        player = AudioEngine.buildPlayer(ctx)
        val f = File(ctx.cacheDir, "bypass.wav"); RealPlayerTest.writeWav(f, 60)
        player.setMediaItem(MediaItem.Builder().setMediaId("song:bypass").setUri(Uri.fromFile(f)).build(), 20_000)
    }

    @After fun tearDown() {
        AudioEngine.resetPitchSpeed()
        AudioEngine.updateEq { EqState(enabled = false) }
        AudioEngine.releasePlayer()
        AudioEngine.updateSettings { AppSettings() }
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) {
            assertTrue("timed out: $what", System.currentTimeMillis() < end)
            Thread.sleep(10)
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
        }
    }

    private fun play() {
        player.prepare(); player.play()
        until("playing") { player.isPlaying }
    }

    @Test fun anEqEditBringsLToTSInWhereTheSongIs() {
        play()
        until("past LToTS") { AudioEngine.passedBy.value }
        assertFalse(AudioEngine.direct.value)
        assertEquals("16-bit all the way", C.ENCODING_PCM_16BIT, AudioEngine.tap.info.value.outputEncoding)
        assertTrue(AudioEngine.eqProcessor.untouched)

        // (The simulated output takes sound as fast as it comes, so the clock says nothing: what counts is
        // that setting the output up again doesn't move the song.)
        val jumps = ArrayList<Long>()
        val before = player.currentPosition
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { jumps += new.positionMs - old.positionMs }
        })
        AudioEngine.updateEq { Store.builtInPresets.first { it.name == "Rock" }.eq }
        until("LToTS's EQ is in") { !AudioEngine.passedBy.value && !AudioEngine.eqProcessor.untouched && AudioEngine.eqProcessor.isActive && player.isPlaying }
        assertEquals("song:bypass", player.currentMediaItem?.mediaId)
        assertTrue("carries on where it was: $jumps", jumps.isNotEmpty() && jumps.all { kotlin.math.abs(it) < 50 })
        assertTrue("$before -> ${player.currentPosition}", player.currentPosition >= before)
        val setUps = jumps.size
        // More edits change the sound live: the output isn't set up again for each.
        AudioEngine.updateEq { Store.builtInPresets.first { it.name == "Bass boost" }.eq }
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        assertEquals(setUps, jumps.size)
    }

    @Test fun soDoPitchAndSpeed() {
        play()
        until("past LToTS") { AudioEngine.passedBy.value }
        AudioEngine.previewSpeed(1.25f); AudioEngine.commit()
        until("the speed engine is in") { !AudioEngine.passedBy.value && AudioEngine.timePitch.isActive && player.isPlaying }
        until("at the new speed") { AudioEngine.timePitch.currentSpeed == 1.25 }
        assertEquals(1.25f, player.playbackParameters.speed, 0f)
    }

    /** The Playing tab opens on a song nothing is done to: its samples are looked at as they pass, with no gap. */
    @Test fun aVisualizerLooksAtTheSamplesAsTheyPass() {
        play()
        until("past LToTS") { AudioEngine.passedBy.value }
        assertTrue("nobody looks, nothing is worked out", NativeDsp.visualsSuspended)
        var jumps = 0
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { jumps++ }
        })
        val release = AudioEngine.tap.watch()
        assertFalse("there's a signal at once", AudioEngine.passedBy.value)
        assertFalse(AudioEngine.powerState.visualsSuspended)
        assertEquals("nothing was interrupted", 0, jumps)
        // (The simulated output has taken the whole song by now: some more of it.)
        player.seekTo(5_000)
        until("samples arrive") { AudioEngine.tap.post.any { it != 0f } }
        assertEquals("16-bit all the way", C.ENCODING_PCM_16BIT, AudioEngine.tap.info.value.outputEncoding)
        assertTrue("still untouched", AudioEngine.eqProcessor.untouched)
        release()
        assertTrue(AudioEngine.passedBy.value)
        assertTrue(NativeDsp.visualsSuspended)
        assertEquals("only the seek", 1, jumps)
        // The screen goes dark with the view still there: as if nobody looked.
        val again = AudioEngine.tap.watch()
        assertFalse(AudioEngine.passedBy.value)
        ScreenState.setScreenOnForTest(false)
        assertTrue(AudioEngine.passedBy.value)
        assertTrue(NativeDsp.visualsSuspended)
        ScreenState.setScreenOnForTest(true)
        assertFalse(AudioEngine.passedBy.value)
        again()
    }

    /** Whatever the audio thread is doing (here: nothing at all), it's put on its cores from the player's looper. */
    @Test fun thePlayersThreadIsMovedWithoutAnySoundToProcess() {
        val moved = java.util.Collections.synchronizedList(ArrayList<Pair<Boolean, Thread>>())
        val real = EfficiencyCores.pin
        EfficiencyCores.pin = { on -> moved += on to Thread.currentThread(); if (on) 6 else 8 }
        try {
            AudioEngine.setAppInFront(false)
            until("moved") { moved.lastOrNull()?.first == true }
            assertEquals(player.playbackLooper.thread, moved.last().second)
            assertTrue(EfficiencyCores.audioThreadEfficient)
            AudioEngine.setAppInFront(true)
            until("back on its own cores") { moved.last().first == false }
            until("and it says so") { !EfficiencyCores.audioThreadEfficient }
        } finally {
            EfficiencyCores.pin = real
        }
    }
}

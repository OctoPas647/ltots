package com.ltots.app.audio

import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.TrackSelectorResult
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.AppSettings
import com.ltots.app.data.ScreenOffEq
import com.ltots.app.data.ScreenOffPitch
import com.ltots.app.data.SongProfile
import com.ltots.app.data.Store
import com.ltots.app.playback.ScreenState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * When the audio chip may play by itself, and when songs are pre-rendered: each song decided on
 * its own, fades giving way with the screen off, and nothing new rendered on a nearly empty battery.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class OffloadPolicyTest {
    private lateinit var ctx: Context
    private lateinit var player: ExoPlayer
    private val rock get() = Store.builtInPresets.first { it.name == "Rock" }.eq

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Store.init(ctx)
        ScreenState.setScreenOnForTest(true)
        ScreenState.setChargingForTest(false)
        AudioEngine.chipTakesForTest = true // (the simulated phone has no audio chip)
        AudioEngine.init(ctx)
        AudioEngine.setAppInFront(true)
        player = AudioEngine.buildPlayer(ctx)
        // LToTS's own EQ and pre-rendering, both off by default.
        AudioEngine.updateSettings { AppSettings(batteryEq = false, preRender = true) }
        AudioEngine.updateEq { EqState(enabled = false) }
        settle()
    }

    @After fun tearDown() {
        PreRender.cancel()
        ScreenState.setScreenOnForTest(true)
        ScreenState.setChargingForTest(false)
        AudioEngine.setAppInFront(true)
        AudioEngine.updateSettings { AppSettings() }
        AudioEngine.releasePlayer()
        AudioEngine.chipTakesForTest = null
    }

    private fun settle() = repeat(4) {
        ShadowLooper.idleMainLooper()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        Thread.sleep(20)
    }

    private fun song(id: String): MediaItem {
        val f = File(ctx.cacheDir, "$id.wav")
        if (!f.exists()) RealPlayerTest.writeWav(f, 2, sr = 8000)
        return MediaItem.Builder().setMediaId("song:$id").setUri(Uri.fromFile(f)).build()
    }

    private fun direct() = player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode ==
        AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED

    private fun screenOff() {
        AudioEngine.setAppInFront(false)
        ScreenState.setScreenOnForTest(false)
        AudioEngine.onScreen(false)
        settle()
    }

    private fun battery(percent: Int) =
        shadowOf(ctx.getSystemService(BatteryManager::class.java)).setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, percent)

    // ---- each song on its own ------------------------------------------------------------------

    @Test fun theNextSongsEqDoesNotTakeThisOneOffTheChip() {
        Store.saveProfile("song:b", SongProfile(eq = rock))
        player.setMediaItems(listOf(song("a"), song("b"), song("c")))
        settle()
        assertTrue("a plays as recorded, whatever comes next", direct())
        assertTrue(AudioEngine.mayOffload(player.getMediaItemAt(0)))
        assertFalse("b is set up for its EQ from the start", AudioEngine.mayOffload(player.getMediaItemAt(1)))
        assertTrue(AudioEngine.mayOffload(player.getMediaItemAt(2)))

        player.seekTo(1, 0)
        settle()
        assertFalse("b needs LToTS", direct())
        player.seekTo(2, 0)
        settle()
        assertTrue(direct())
    }

    @Test fun aRenderedNextSongMayStayOnTheChip() {
        AudioEngine.updateEq { rock }
        val b = song("b")
        player.setMediaItems(listOf(song("a"), PreRender.renderedItem(b, File(ctx.cacheDir, "b.ogg"), "k")))
        assertFalse(AudioEngine.mayOffload(b))
        assertTrue(AudioEngine.mayOffload(PreRender.renderedItem(b, File(ctx.cacheDir, "b.ogg"), "k")))
    }

    /** A renderer whose audio chip plays everything. */
    private val chip = object : RendererCapabilities {
        override fun getName() = "chip"
        override fun getTrackType() = C.TRACK_TYPE_AUDIO
        override fun supportsFormat(format: Format) = RendererCapabilities.create(
            C.FORMAT_HANDLED, RendererCapabilities.ADAPTIVE_NOT_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED,
            RendererCapabilities.HARDWARE_ACCELERATION_NOT_SUPPORTED, RendererCapabilities.DECODER_SUPPORT_PRIMARY,
            RendererCapabilities.AUDIO_OFFLOAD_SUPPORTED,
        )
        override fun supportsMixedMimeTypeAdaptation() = RendererCapabilities.ADAPTIVE_NOT_SEAMLESS
    }

    @Test fun songsAreSetUpForTheChipOrForLToTSOneByOne() {
        val processed = HashSet<String>()
        val sel = PerSongOffload(ctx) { it.mediaId !in processed }
        var invalidated = 0
        sel.init({ invalidated++ }, DefaultBandwidthMeter.getSingletonInstance(ctx))
        val opus = TrackGroupArray(TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).setSampleRate(48000).setChannelCount(2).build()))
        fun select(item: MediaItem): TrackSelectorResult {
            val t = SinglePeriodTimeline(2_000_000, true, false, false, null, item)
            return sel.selectTracks(arrayOf(chip), opus, MediaPeriodId(t.getUidOfPeriod(0)), t)
        }
        fun offloaded(r: TrackSelectorResult) = r.rendererConfigurations[0]!!.offloadModePreferred != AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        val a = song("a"); val b = song("b")

        // Media3's switch off: nothing goes to the chip, whatever the song.
        assertFalse(offloaded(select(a)))
        sel.parameters = sel.parameters.buildUpon().setAudioOffloadPreferences(
            AudioOffloadPreferences.Builder().setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build()).build()
        sel.onParametersActivated(sel.parameters) // what the player does on its own thread
        invalidated = 0

        processed += "song:b"
        val ra = select(a); val rb = select(b)
        assertTrue(offloaded(ra))
        assertFalse(offloaded(rb))
        assertTrue("the same track is still played", rb.isRendererEnabled(0))
        // Different set-ups are what makes Media3 play one out before the other starts.
        assertFalse(ra.rendererConfigurations[0] == rb.rendererConfigurations[0])

        sel.recheck(listOf(a, b))
        assertEquals("nothing changed: nothing is disturbed", 0, invalidated)
        processed -= "song:b"
        sel.recheck(listOf(a, b))
        assertEquals("b's EQ was switched off", 1, invalidated)
        assertTrue(offloaded(select(b)))
        sel.release()
    }

    /** In a real player: a plays to its end on the chip, then b starts over in LToTS's own processing. */
    @Test fun thePlayerChangesOverExactlyBetweenTheSongs() {
        val log = java.util.Collections.synchronizedList(ArrayList<String>())
        val renderer = object : androidx.media3.test.utils.FakeRenderer(C.TRACK_TYPE_AUDIO) {
            override fun supportsFormat(format: Format) = chip.supportsFormat(format)
            override fun onEnabled(joining: Boolean, mayRenderStartOfStream: Boolean) {
                super.onEnabled(joining, mayRenderStartOfStream)
                log += if (configuration.offloadModePreferred == AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED) "processed" else "chip"
            }
            override fun onDisabled() { log += if (isEnded) "played out" else "cut off"; super.onDisabled() }
        }
        val processed = setOf("song:b")
        val sel = PerSongOffload(ctx) { it.mediaId !in processed }
        val p = ExoPlayer.Builder(ctx, { _, _, _, _, _ -> arrayOf(renderer) }).setTrackSelector(sel)
            .setClock(androidx.media3.test.utils.FakeClock(true)).build()
        fun mode(m: Int) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setAudioOffloadPreferences(AudioOffloadPreferences.Builder().setAudioOffloadMode(m).build()).build()
        }
        mode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
        val opus = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).setSampleRate(48000).setChannelCount(2).build()
        fun source(item: MediaItem) = androidx.media3.test.utils.FakeMediaSource(
            androidx.media3.test.utils.FakeTimeline(
                androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(5_000_000).setMediaItem(item).build()), opus)
        // As AudioEngine does when a song starts that needs processing.
        p.addListener(object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem?.mediaId in processed) mode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
            }
        })
        p.setMediaSources(listOf(source(song("a")), source(song("b"))))
        p.prepare()
        p.play()
        androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance(p).untilState(androidx.media3.common.Player.STATE_ENDED)
        assertEquals("one change, between the songs; switching off for b disturbs nothing",
            listOf("chip", "played out", "processed"), log.take(3))
        assertEquals(1, log.count { it == "processed" })
        assertFalse("cut off" in log)
        p.release()
    }

    // ---- crossfade -----------------------------------------------------------------------------

    @Test fun fadesGiveWayToTheChipWithTheScreenOff() {
        player.setMediaItems(listOf(song("a"), song("b")))
        AudioEngine.updateSettings { it.copy(crossfade = true) }
        settle()
        assertFalse("songs fade while the screen is on", direct())
        assertTrue(AudioEngine.fadesNow)

        screenOff()
        assertFalse(AudioEngine.fadesNow)
        assertTrue("screen off: the chip plays by itself", direct())
        assertTrue(AudioEngine.mayOffload(player.getMediaItemAt(1)))

        AudioEngine.setAppInFront(true)
        ScreenState.setScreenOnForTest(true)
        settle()
        assertTrue(AudioEngine.fadesNow)
        assertFalse(direct())

        // Without power-saving playback there's nothing to give way to: they fade all the same.
        AudioEngine.updateSettings { it.copy(directPlayback = false) }
        screenOff()
        assertTrue(AudioEngine.fadesNow)
        assertFalse(direct())
    }

    /** The testers' phones: the chip never plays there, so giving way to it only meant no fades. */
    @Test fun fadesGoOnWithTheScreenOffWhereTheChipDoesntPlay() {
        AudioEngine.chipTakesForTest = false
        player.setMediaItems(listOf(song("a"), song("b")))
        AudioEngine.updateSettings { it.copy(crossfade = true, preRender = false) }
        settle()
        screenOff()
        assertTrue(AudioEngine.fadesNow)
        assertFalse(direct())
        // Another output (the phone's speaker) where it does play: from the next song on it gets its way.
        AudioEngine.chipTakesForTest = true
        player.seekTo(1, 0)
        settle()
        assertFalse(AudioEngine.fadesNow)
    }

    /**
     * As on a phone, asking the phone itself: a song's format is only known a moment after it starts, and
     * that's when it has to be decided. (Found on the emulator: there every song ended without a fade.)
     */
    @Test fun whetherTheChipPlaysIsAskedOnceTheFormatIsKnown() {
        AudioEngine.chipTakesForTest = null
        AudioEngine.updateSettings { it.copy(crossfade = true, preRender = false) }
        player.setMediaItems(listOf(song("a"), song("b")))
        screenOff()
        assertFalse("nothing known yet", AudioEngine.fadesNow)
        player.prepare()
        val end = System.currentTimeMillis() + 5_000
        while (!AudioEngine.fadesNow && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(10) }
        assertTrue("no chip plays this", AudioEngine.fadesNow)
    }

    /** The chip could play, but both songs are played twice as fast: LToTS has to do that, so they fade too. */
    @Test fun fadesGoOnWhenTheSongsNeedLToTSAnyway() {
        AudioEngine.updateSettings { it.copy(crossfade = true, preRender = false, screenOffPitch = ScreenOffPitch.LIGHTER) }
        Store.saveProfile("song:a", SongProfile(speed = 2f))
        Store.saveProfile("song:b", SongProfile(speed = 2f))
        player.setMediaItems(listOf(song("a"), song("b"), song("c")))
        settle()
        screenOff()
        assertTrue(AudioEngine.fadesNow)
        player.seekTo(1, 0) // c, next, is as recorded: the chip's
        settle()
        assertFalse(AudioEngine.fadesNow)
    }

    @Test fun preRenderWorksWithFadesOnWhenTheScreenIsOff() {
        AudioEngine.updateEq { rock }
        AudioEngine.updateSettings { it.copy(crossfade = true, screenOffEq = ScreenOffEq.SAME) }
        player.setMediaItems(listOf(song("a"), song("b")))
        settle()
        // Another app in front, screen on: songs fade, so a file for the chip would be for nothing.
        AudioEngine.setAppInFront(false)
        settle()
        assertNull(PreRender.runningKey)
        screenOff()
        assertNotNull("b is made ready", PreRender.runningKey)
    }

    @Test fun theSecondPlayerCanBeBuilt() {
        val g = Crossfade.buildGhost(ctx)
        assertFalse(g.isPlaying)
        g.release()
    }

    // ---- battery -------------------------------------------------------------------------------

    @Test fun batteryFloor() {
        assertTrue("unknown", PreRender.batteryAllows(ctx))
        battery(16); assertTrue(PreRender.batteryAllows(ctx))
        battery(15); assertFalse(PreRender.batteryAllows(ctx))
        battery(3); assertFalse(PreRender.batteryAllows(ctx))
        ScreenState.setChargingForTest(true)
        assertTrue("charging", PreRender.batteryAllows(ctx))
        ScreenState.setChargingForTest(false)
        battery(0); assertTrue("a phone that can't tell", PreRender.batteryAllows(ctx))
    }

    @Test fun lowBatterySkipsRenderingAndGoesLeanInstead() {
        battery(12)
        AudioEngine.updateEq { rock }
        AudioEngine.updateSettings { it.copy(screenOffEq = ScreenOffEq.SAME, screenOffPitch = ScreenOffPitch.SAME) }
        player.setMediaItems(listOf(song("a"), song("b")))
        settle()
        screenOff()
        assertNull("nothing is encoded", PreRender.runningKey)
        assertTrue("the phone's 5-band EQ takes over: ${AudioEngine.phoneEq.status.value}", AudioEngine.batteryEqActive.value)
        assertTrue("so the chip can play it", direct())

        // The charger: rendering is fine again.
        ScreenState.setChargingForTest(true)
        AudioEngine.onCharging() // what the charger listener does in the app
        settle()
        assertNotNull(PreRender.runningKey)
        // Unplugged half-way through one: it's dropped.
        ScreenState.setChargingForTest(false)
        AudioEngine.onCharging()
        settle()
        assertNull(PreRender.runningKey)
    }

    @Test fun lowBatteryStillUsesAFileThatIsThere() {
        battery(12)
        AudioEngine.updateEq { rock }
        AudioEngine.updateSettings { it.copy(screenOffEq = ScreenOffEq.SAME, screenOffPitch = ScreenOffPitch.SAME) }
        val b = song("b")
        val key = PreRender.Job(b.localConfiguration!!.uri, AudioEngine.defaultEq.value, 1.0,
            AudioEngine.settings.value.preserveFormants, AudioEngine.settings.value.efficientPitch).key
        PreRender.init(ctx) // (this test's own cache folder)
        File(ctx.cacheDir, "ltots-render").resolve("$key.ogg").writeBytes(ByteArray(8))
        player.setMediaItems(listOf(song("a"), b))
        settle()
        screenOff()
        assertNull(PreRender.runningKey)
        assertTrue("made earlier, costs nothing now", PreRender.isRendered(player.getMediaItemAt(1)))
        // When it plays, its EQ is in the file: the phone's EQ mustn't come on top.
        player.seekTo(1, 0)
        settle()
        assertTrue(PreRender.isRendered(player.currentMediaItem))
        assertFalse(AudioEngine.batteryEqActive.value)
        assertTrue(direct())
    }
}

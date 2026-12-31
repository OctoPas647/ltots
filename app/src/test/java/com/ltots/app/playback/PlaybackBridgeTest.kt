package com.ltots.app.playback

import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.AppProcess
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqDefaults
import com.ltots.app.audio.EqState
import com.ltots.app.audio.OutputDevice
import com.ltots.app.audio.PhoneEq
import com.ltots.app.audio.PhoneEqLayout
import com.ltots.app.audio.PowerStats
import com.ltots.app.audio.StreamInfo
import com.ltots.app.data.AppSettings
import com.ltots.app.data.ScreenOffEq
import com.ltots.app.data.SongProfile
import com.ltots.app.data.Store
import com.ltots.app.rooms.Rooms
import com.ltots.app.rooms.RoomsJson
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The line between the screen's process and the one that plays. Both parts are played in turn on
 * the one engine there is here ([asScreen], [asPlayer]), with every message written to a Parcel
 * and read back, as Android's Binder does on a phone.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PlaybackBridgeTest {
    private lateinit var ctx: Context
    private lateinit var host: PlaybackBridge.Publisher
    /** Extras the player's side sent to the screen. */
    private val sent = ArrayList<Bundle>()
    /** Commands the screen's side sent to the player. */
    private val commands = ArrayList<Bundle>()

    private val screen = controller(Process.myUid(), true)

    private fun controller(uid: Int, hint: Boolean) = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.ltots.app", 1, uid, 1, 1, true, Bundle().apply { putBoolean(PlaybackBridge.HINT_SCREEN, hint) }, true,
    )

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        host = PlaybackBridge.Publisher(ctx) { _, b -> sent += parcelled(b) }
    }

    @After fun tearDown() {
        asPlayer {
            host.close()
            SleepTimer.cancel()
            AudioEngine.updateSettings { AppSettings() }
            AudioEngine.setAppInFront(false)
        }
        PlaybackBridge.resetClientForTest()
        AudioEngine.mirror(AudioEngine.PlayState(false, false, null, false, false, false, StreamInfo()))
        AudioEngine.mirror(null, null, EqState(), 0, 1f, false)
        AppProcess.nameForTest = null
        idle()
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun <T> asScreen(f: () -> T): T { AudioEngine.remote = true; try { return f() } finally { AudioEngine.remote = false } }
    private fun <T> asPlayer(f: () -> T): T { AudioEngine.remote = false; return f() }

    /** Through a Parcel and back, binders included. */
    private fun parcelled(b: Bundle): Bundle {
        val p = Parcel.obtain()
        try {
            p.writeBundle(b)
            p.setDataPosition(0)
            return p.readBundle(javaClass.classLoader)!!.apply { size() }
        } finally {
            p.recycle()
        }
    }

    /** The screen connects: the state one way, the greeting the other. */
    private fun connect() {
        val state = parcelled(host.snapshot())
        host.connected(screen)
        asScreen { PlaybackBridge.connected(state) { commands += parcelled(it) } }
        deliver()
    }

    /** The commands reach the player, in order. */
    private fun deliver() {
        idle()
        val all = commands.toList()
        commands.clear()
        asPlayer { all.forEach { host.handle(screen, it) } }
        idle()
    }

    private fun eq(preamp: Float) = EqState(enabled = true, preampDb = preamp, bands = EqDefaults.tenBand().mapIndexed { i, b -> b.copy(gainDb = i / 3f) })
    private fun EqState.shape() = copy(bands = bands.map { it.copy(id = 0) })

    // ---- the state, to the screen ----------------------------------------------------------------

    @Test fun everythingTheScreenShowsComesAcross() {
        val info = StreamInfo(44_100, 2, 2, 4)
        val own = SongProfile(eq = eq(-3.3f), pitchCents = -150, speed = 1.15f, tape = true)
        val levels = floatArrayOf(1.5f, -2f, 0f, 3.25f, -0.1f)
        val phone = PhoneEq.Status.Ready(PhoneEqLayout(listOf(60f, 230f, 910f, 3600f, 14000f), listOf(30f, 120f, 460f, 1800f, 7000f), listOf(120f, 460f, 1800f, 7000f, 20000f), -15f, 15f), levels, 4.5f)
        val session = PowerStats.Session(startedAt = 123, playedMs = 60_000, directMs = 40_000, renderedMs = 5_000, processedMs = 15_000, screenOffMs = 50_000, batteryStart = 80, batteryNow = 78, usedMicroAh = 12_345, renders = 2, renderMs = 900)
        val timer = SleepTimer.State(endsAt = 987_654, finishing = true, fading = true)
        AudioEngine.mirror(AudioEngine.PlayState(true, true, Uri.parse("content://media/external/audio/media/7"), true, true, false, info))
        AudioEngine.mirror("song:7", own, eq(-6f), -150, 1.15f, true)
        AudioEngine.phoneEq.show(phone)
        PowerStats.show(session)
        SleepTimer.show(timer)
        Rooms.show(room, "Pixel" to "0420")
        val state = parcelled(host.snapshot())
        // (The path's format comes from the player's own tap, which hasn't played anything here.)
        assertTrue(state.size() == PlaybackBridge.Section.entries.size)

        // A screen that knows nothing yet.
        AudioEngine.mirror(AudioEngine.PlayState(false, false, null, false, false, false, StreamInfo()))
        AudioEngine.mirror(null, null, EqState(), 0, 1f, false)
        AudioEngine.phoneEq.show(PhoneEq.Status.Off)
        PowerStats.show(null); SleepTimer.show(null); Rooms.show(Rooms.Ui(), null)

        asScreen { PlaybackBridge.connected(state) { commands += it } }
        assertTrue(AudioEngine.direct.value)
        assertTrue(AudioEngine.isPlaying.value)
        assertTrue(AudioEngine.batteryEqActive.value)
        assertTrue(AudioEngine.screenOffModes.value)
        assertEquals("content://media/external/audio/media/7", AudioEngine.songUri.value.toString())
        assertEquals("song:7", AudioEngine.songKey.value)
        assertEquals(own.eq!!.shape(), AudioEngine.songProfile.value!!.eq!!.shape())
        assertEquals(own.copy(eq = null), AudioEngine.songProfile.value!!.copy(eq = null))
        assertEquals(eq(-6f).shape(), AudioEngine.defaultEq.value.shape())
        assertEquals(-150, AudioEngine.pitchCents.value)
        assertEquals(1.15f, AudioEngine.speed.value, 0f)
        assertTrue(AudioEngine.tape.value)
        val shown = AudioEngine.phoneEq.status.value as PhoneEq.Status.Ready
        assertEquals(phone.layout, shown.layout)
        assertArrayEquals(levels, shown.levels, 0f)
        assertEquals(4.5f, shown.bassDb, 0f)
        assertEquals(session, PowerStats.session.value)
        assertEquals(timer, SleepTimer.state.value)
        assertEquals(room, Rooms.ui.value)
        assertEquals("Pixel" to "0420", Rooms.pairing.value!!.let { it.peerName to it.code })

        AudioEngine.phoneEq.show(PhoneEq.Status.Off)
        PowerStats.show(null); SleepTimer.show(null); Rooms.show(Rooms.Ui(), null)
    }

    private val room = Rooms.Ui(
        role = Rooms.Role.MAIN, available = true, mode = Rooms.Mode.SPEAKERS, mainName = "Küche",
        members = listOf(
            Rooms.Member(
                id = "ab12", name = "Pixel", isMain = true, isMe = true, output = "Speaker + JBL", earbuds = true, rssi = -61, rssiSource = "le",
                stall = 0.25, active = true, rendering = true, syncMs = -1.75, adjustMs = 12.5, plays = true, clockReady = true, latencyMs = 180.0, marginMs = -3.0,
                tailscale = true, outputs = listOf(Rooms.OutputChoice("spk", "Speaker", "speaker")), selected = listOf("spk"),
                sinks = listOf(Rooms.OutputState("spk", "Speaker", true, 0.5, 21.0, false, "Speaker", -4.0)),
            ),
            Rooms.Member("cd34", "Old phone", false, false, "", false, null, "", 0.0, false, false, null, 0.0, false, false, null, null, false),
        ),
        nearby = listOf(Rooms.NearbyPhone("ef56", "Tablet", isMain = false, trusted = true)),
        nowTitle = "Song", nowArtist = "Artist", playing = true, earbudsName = "Buds", earbudsAddress = "00:11", earbudChoices = listOf("Buds" to "00:11"),
        status = "s", calibration = "Calibrating…", calibrating = true, lastSwitch = "why", handingOver = true, delayMs = 750,
        myAddresses = listOf("Wi-Fi" to "192.168.1.2"), port = 47_000, connectError = "no", autoAlign = false,
    )

    @Test fun aRoomSurvivesValuesJsonCannotHold() {
        val odd = room.copy(members = listOf(room.members[0].copy(stall = Double.NaN, syncMs = Double.NaN, latencyMs = Double.POSITIVE_INFINITY)))
        val back = RoomsJson.ui(JSONObject(RoomsJson.of(odd).toString())).members[0]
        assertEquals(0.0, back.stall, 0.0)
        assertNull(back.syncMs)
        assertNull(back.latencyMs)
        assertEquals(Rooms.Ui(), RoomsJson.ui(JSONObject(RoomsJson.of(Rooms.Ui()).toString())))
    }

    @Test fun phoneEqStatusRoundTrip() {
        for (s in listOf(PhoneEq.Status.Off, PhoneEq.Status.Idle, PhoneEq.Status.Unavailable("Another app has it.")))
            assertEquals(s, PlaybackBridge.phoneEqOf(JSONObject(PlaybackBridge.phoneEqJson(s).toString())))
        assertEquals(OutputDevice.Kind.USB, OutputDevice.Kind.valueOf(OutputDevice.Kind.USB.name))
    }

    /** Listening with LToTS closed costs nothing: no following, no JSON, no messages. */
    @Test fun withoutAScreenNothingIsWorkedOut() {
        AudioEngine.setPitch(100)
        idle()
        val before = PlaybackBridge.encoded
        repeat(5) { AudioEngine.setPitch(it * 100); idle() }
        assertEquals(before, PlaybackBridge.encoded)
        assertTrue(sent.isEmpty())

        connect()
        sent.clear()
        AudioEngine.setPitch(700)
        idle()
        assertTrue("passed on", sent.any { it.containsKey(PlaybackBridge.Section.SOUND.name) })
        assertFalse("only what changed", sent.any { it.containsKey(PlaybackBridge.Section.ROOMS.name) })

        host.disconnected(screen)
        sent.clear()
        val after = PlaybackBridge.encoded
        repeat(5) { AudioEngine.setPitch(it * 100); idle() }
        assertEquals("nobody looks any more", after, PlaybackBridge.encoded)
        assertTrue(sent.isEmpty())
    }

    @Test fun onlyLToTSsOwnScreenIsServed() {
        assertTrue(PlaybackBridge.isScreen(screen))
        assertFalse("another app that says it is", PlaybackBridge.isScreen(controller(Process.myUid() + 1, true)))
        assertFalse("the notification's own controller", PlaybackBridge.isScreen(controller(Process.myUid(), false)))
        connect()
        val before = AudioEngine.settings.value
        host.handle(controller(Process.myUid() + 1, true), command(PlaybackBridge.Op.TIMER_START) { putInt("v", 5) })
        assertNull("a command from nobody connected", SleepTimer.state.value)
        assertEquals(before, AudioEngine.settings.value)
    }

    private fun command(op: PlaybackBridge.Op, args: Bundle.() -> Unit = {}) = Bundle().apply { putString("op", op.name); putLong("seq", 99); args() }

    // ---- commands, to the player -----------------------------------------------------------------

    @Test fun editsReachThePlayer() {
        AudioEngine.mirror("song:1", null, EqState(), 0, 1f, false)
        connect()

        // The default EQ. The screen shows it at once; the player's own copy follows.
        asScreen { AudioEngine.updateEq { eq(-5f) }; idle() }
        assertEquals(eq(-5f).shape(), AudioEngine.effectiveEq.value.shape())
        AudioEngine.defaultEq.value = EqState()
        idle()
        deliver()
        assertEquals(eq(-5f).shape(), AudioEngine.defaultEq.value.shape())

        // The song's own EQ, pitch and speed.
        asScreen { AudioEngine.makeEqSongSpecific(); AudioEngine.setPitch(300); AudioEngine.previewSpeed(1.25f); AudioEngine.commit() }
        AudioEngine.mirror("song:1", null, eq(-5f), 0, 1f, false)
        Store.putProfile("song:1", null)
        deliver()
        assertEquals(eq(-5f).shape(), AudioEngine.songProfile.value!!.eq!!.shape())
        assertEquals(300, AudioEngine.pitchCents.value)
        assertEquals(1.25f, AudioEngine.speed.value, 0f)
        assertEquals("for the audio thread too", 300, Store.peekProfile("song:1")!!.pitchCents)

        asScreen { AudioEngine.useDefaultEqForSong(); AudioEngine.resetPitchSpeed() }
        AudioEngine.mirror("song:1", SongProfile(eq = eq(1f), pitchCents = 300), eq(-5f), 300, 1.25f, false)
        deliver()
        assertNull(AudioEngine.songProfile.value)
        assertEquals(0, AudioEngine.pitchCents.value)
        assertEquals(1f, AudioEngine.speed.value, 0f)
        assertNull(Store.peekProfile("song:1"))

        // Tape.
        asScreen { AudioEngine.setPitch(1200); AudioEngine.setTape(true) }
        AudioEngine.mirror("song:1", null, eq(-5f), 0, 1f, false)
        deliver()
        assertTrue(AudioEngine.tape.value)
        assertEquals(2f, AudioEngine.speed.value, 1e-3f)
    }

    /** An edit meant for the song that was playing never lands on the next one. */
    @Test fun anEditStaysWithItsSong() {
        AudioEngine.mirror("song:1", null, EqState(), 0, 1f, false)
        connect()
        asScreen { AudioEngine.setPitch(400) }
        AudioEngine.mirror("song:2", null, EqState(), 0, 1f, false) // meanwhile the player moved on
        deliver()
        assertEquals(0, AudioEngine.pitchCents.value)
        assertEquals(400, Store.peekProfile("song:1")!!.pitchCents)
        assertNull(Store.peekProfile("song:2"))
    }

    @Test fun settingsReachThePlayer() {
        connect()
        val was = AudioEngine.settings.value
        asScreen { AudioEngine.updateSettings { it.copy(perSongPitchSpeed = false, screenOffEq = ScreenOffEq.OFF, crossfade = true, crossfadeSeconds = 7, sleepMinutes = 45) } }
        asScreen { AudioEngine.setPitch(200) } // for every song now: part of the settings
        val want = AudioEngine.settings.value
        assertEquals(200, want.globalPitchCents)
        AudioEngine.settings.value = was
        AudioEngine.mirror(null, null, EqState(), 0, 1f, false)
        deliver()
        assertEquals(want, AudioEngine.settings.value)
        assertEquals(200, AudioEngine.pitchCents.value)
    }

    /** The screen's settings win over what a `:playback` that ran on had (the greeting carries them). */
    @Test fun theGreetingBringsTheSettingsUpToDate() {
        val state = parcelled(host.snapshot())
        host.connected(screen)
        val old = AudioEngine.settings.value
        AudioEngine.settings.value = old.copy(sleepMinutes = 77)
        asScreen { PlaybackBridge.connected(state) { commands += parcelled(it) } }
        AudioEngine.settings.value = old
        deliver()
        assertEquals(77, AudioEngine.settings.value.sleepMinutes)
    }

    /** Made before there's a connection: kept in order, the last value of a slider only, then sent. */
    @Test fun editsWaitForTheConnection() {
        AudioEngine.mirror("song:1", null, EqState(), 0, 1f, false)
        asScreen {
            for (c in 1..50) AudioEngine.setPitch(c)
            SleepTimer.start(ctx, 20)
        }
        idle()
        assertTrue(commands.isEmpty())
        AudioEngine.mirror("song:1", null, EqState(), 0, 1f, false)
        val state = parcelled(host.snapshot())
        host.connected(screen)
        asScreen { AudioEngine.mirror("song:1", SongProfile(pitchCents = 50), EqState(), 50, 1f, false); PlaybackBridge.connected(state) { commands += parcelled(it) } }
        assertEquals("the state from before those edits doesn't undo them", 50, AudioEngine.pitchCents.value)
        assertEquals(listOf("HELLO", "PROFILE", "TIMER_START"), commands.map { it.getString("op") })
        deliver()
        assertEquals(50, Store.peekProfile("song:1")!!.pitchCents)
        assertNotNull(SleepTimer.state.value)
    }

    /** While a slider moves, answers to earlier positions don't pull it back. */
    @Test fun lateEchoesDontFightTheSlider() {
        AudioEngine.mirror("song:1", null, EqState(), 0, 1f, false)
        connect()
        sent.clear()
        asScreen { AudioEngine.setPitch(100) }
        deliver()
        val echo = sent.last { it.containsKey(PlaybackBridge.Section.SOUND.name) }
        asScreen { AudioEngine.setPitch(250); PlaybackBridge.received(echo) }
        assertEquals("older than the last move", 250, AudioEngine.pitchCents.value)
        sent.clear()
        deliver()
        asScreen { sent.forEach { PlaybackBridge.received(it) } }
        assertEquals(250, AudioEngine.pitchCents.value)
        // Nothing of its own is on the way any more: what the player says goes (the next song).
        sent.clear()
        AudioEngine.mirror("song:2", null, EqState(), 0, 1f, false)
        idle()
        AudioEngine.mirror("song:1", SongProfile(pitchCents = 250), EqState(), 250, 1f, false)
        asScreen { sent.forEach { PlaybackBridge.received(it) } }
        assertEquals("song:2", AudioEngine.songKey.value)
        assertEquals(0, AudioEngine.pitchCents.value)
    }

    /** The band under the finger is still the same band after the player's answer. */
    @Test fun anEqualEqKeepsItsBands() {
        val mine = eq(-2f)
        AudioEngine.mirror("song:1", SongProfile(eq = mine), eq(0f), 0, 1f, false)
        val state = parcelled(host.snapshot())
        asScreen { PlaybackBridge.connected(state) { commands += it } }
        assertSame(mine, AudioEngine.songProfile.value!!.eq)
    }

    @Test fun theSleepTimerRunsInThePlayer() {
        connect()
        asScreen { SleepTimer.start(ctx, 30) }
        assertNull("not here", SleepTimer.state.value)
        deliver()
        val s = SleepTimer.state.value!!
        assertTrue(sent.any { JSONObject(it.getString(PlaybackBridge.Section.TIMER.name) ?: "{}").optLong("ends") == s.endsAt })
        asScreen { SleepTimer.toggle(ctx) }
        deliver()
        assertNull(SleepTimer.state.value)
        asScreen { SleepTimer.toggle(ctx) }
        deliver()
        assertNotNull(SleepTimer.state.value)
        asScreen { SleepTimer.cancel() }
        deliver()
        assertNull(SleepTimer.state.value)
    }

    @Test fun roomActionsArePassedOnWhole() {
        connect()
        asScreen {
            Rooms.setAvailable(ctx, false); Rooms.setMode(Rooms.Mode.SPEAKERS); Rooms.setOutputs("ab", listOf("x", "y"))
            Rooms.setAdjust("ab", -12.5, "x"); Rooms.connectByAddress("100.1.2.3:99"); Rooms.calibrate()
            Rooms.show(Rooms.Ui(), "Pixel" to "0420"); Rooms.answerPairing(true); Rooms.makeMeMain(); Rooms.leave()
        }
        idle()
        assertNull("answered", Rooms.pairing.value)
        val asked = commands.filter { it.getString("op") == "ROOMS" }.map { it.getString("key") to JSONObject(it.getString("v")!!) }
        assertEquals(listOf("available", "ask", "ask", "ask", "address", "calibrate", "pair", "main", "leave"), asked.map { it.first })
        assertEquals("SPEAKERS", asked[1].second.getString("mode"))
        assertEquals("""["x","y"]""", asked[2].second.getJSONArray("keys").toString())
        assertEquals(-12.5, asked[3].second.getDouble("ms"), 0.0)
        assertEquals("100.1.2.3:99", asked[4].second.getString("text"))
        assertEquals("0420", asked[6].second.getString("code"))
        commands.clear()

        // In the player's process, a yes to an old code doesn't let another phone in.
        Rooms.show(Rooms.Ui(), "Stranger" to "9999")
        val prompt = Rooms.pairing.value!!
        Rooms.init(ctx)
        Rooms.doFromScreen(ctx, "pair", asked[6].second)
        assertFalse(prompt.answer.isDone)
        Rooms.doFromScreen(ctx, "pair", JSONObject().put("code", "9999").put("ok", true))
        assertTrue(prompt.answer.get())
        Rooms.show(Rooms.Ui(), null)
    }

    // ---- on screen, and gone ------------------------------------------------------------------------

    @Test fun thePlayerKnowsWhetherLToTSIsOnScreen() {
        val seen = ArrayList<Boolean>()
        AudioEngine.onFrontChanged = { seen += it }
        connect()
        asScreen { AudioEngine.setAppInFront(true) }
        deliver()
        asScreen { AudioEngine.setAppInFront(false) }
        deliver()
        assertEquals(listOf(true, false), seen)
        AudioEngine.onFrontChanged = null
    }

    /** Android ends the screen's process: Media3 wouldn't notice until it next had something to say. */
    @Test fun theScreensProcessDies() {
        AppProcess.nameForTest = "com.ltots.app:playback"
        val seen = ArrayList<Boolean>()
        AudioEngine.onFrontChanged = { seen += it }
        val token = MortalBinder()
        val viz = MortalBinder()
        host.connected(screen)
        host.handle(screen, command(PlaybackBridge.Op.HELLO) {
            putString("v", com.ltots.app.data.Json.settings(AudioEngine.settings.value).toString()); putBoolean("front", true); putBinder("binder", token)
        })
        host.handle(screen, command(PlaybackBridge.Op.SPECTRUM_ON) { putBinder("binder", viz); SpectrumStream.Params(32, 60).into(this) })
        assertEquals(1, host.connectedScreens)
        assertTrue(AudioEngine.tap.watching)
        token.die()
        idle()
        assertEquals(0, host.connectedScreens)
        assertEquals(0, host.spectrum.watching)
        assertFalse(AudioEngine.tap.watching)
        assertEquals("not in front any more", listOf(true, false), seen)
        AudioEngine.onFrontChanged = null
    }

    // ---- the visualizer -----------------------------------------------------------------------------

    /** A binder whose process can end. */
    private class MortalBinder : Binder() {
        val deaths = ArrayList<IBinder.DeathRecipient>()
        var frames = 0
        var onFrame: ((Parcel) -> Unit)? = null
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { deaths += recipient }
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = deaths.remove(recipient)
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == SpectrumStream.FRAME) { frames++; onFrame?.invoke(data) }
            return true
        }
        fun die() = deaths.toList().forEach { it.binderDied() }
    }

    private fun playing(on: Boolean, direct: Boolean = false) =
        AudioEngine.mirror(AudioEngine.PlayState(direct, on, null, false, false, false, StreamInfo()))

    /** Time goes by, for the main thread and the one that works out the live spectrum. */
    private fun idle(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 4L)
            ShadowLooper.idleMainLooper(step, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.getAllStackTraces().keys.filterIsInstance<android.os.HandlerThread>().filter { it.name == "ltots-spectrum" && it.isAlive }
                .forEach { t -> runCatching { org.robolectric.Shadows.shadowOf(t.looper).idle() } }
            left -= step
        }
    }

    @Test fun spectrumOnlyWhileSomeoneLooks() {
        val s = host.spectrum
        playing(true)
        idle(200)
        assertEquals("nobody looks", 0, s.frames)
        assertFalse(AudioEngine.tap.watching)

        val viz = MortalBinder()
        s.subscribe(viz, SpectrumStream.Params(48, 60, pre = true, wave = true))
        assertTrue("the audio thread fills the tap", AudioEngine.tap.watching)
        idle(500)
        assertTrue("about 60 a second: ${viz.frames}", viz.frames in 25..40)

        // Nothing to show while paused, or while the audio chip plays by itself.
        playing(false)
        idle(50)
        val paused = s.frames
        idle(500)
        assertEquals(paused, s.frames)
        playing(true, direct = true)
        idle(500)
        assertEquals(paused, s.frames)
        playing(true)
        idle(100)
        assertTrue(s.frames > paused)

        s.unsubscribe(viz)
        assertFalse(AudioEngine.tap.watching)
        assertEquals("let go of the binder too", 0, viz.deaths.size)
        val done = s.frames
        idle(500)
        assertEquals(done, s.frames)
    }

    /** The song goes past LToTS untouched: like with the audio chip, there's nothing to look at. */
    @Test fun noSpectrumOfSoundThatPassesBy() {
        val s = host.spectrum
        val viz = MortalBinder()
        s.subscribe(viz, SpectrumStream.Params(48, 60))
        AudioEngine.mirror(AudioEngine.PlayState(false, true, null, false, false, false, StreamInfo(), passedBy = true))
        idle(200)
        assertEquals(0, s.frames)
        playing(true)
        idle(200)
        assertTrue(s.frames > 0)
        s.unsubscribe(viz)
    }

    /** The screen's process ends without a word: no FFT after that, and the audio thread stops copying at once. */
    @Test fun spectrumStopsWhenTheScreenDies() {
        val s = host.spectrum
        playing(true)
        val viz = MortalBinder()
        s.subscribe(viz, SpectrumStream.Params(48, 60))
        idle(100)
        assertTrue(s.frames > 0)
        viz.die()
        assertFalse("right away, before the main thread gets to it", AudioEngine.tap.watching)
        idle()
        assertEquals(0, s.watching)
        val done = s.frames
        idle(1_000)
        assertEquals(done, s.frames)
    }

    @Test fun framesArriveAsTheyWere() {
        val f = com.ltots.app.audio.SpectrumFrame(24)
        for (i in 0 until 24) { f.post[i] = i / 24f; f.pre[i] = 1f - i / 24f }
        f.waveMin[3] = -0.5f; f.waveMax[239] = 0.75f; f.peak = 0.9f
        val remote = asScreen { RemoteSpectrum(24) }
        for ((pre, wave) in listOf(true to true, false to false)) {
            val p = Parcel.obtain()
            SpectrumStream.write(p, f, pre, wave)
            assertTrue(remote.sink.transact(SpectrumStream.FRAME, p, null, IBinder.FLAG_ONEWAY))
            p.recycle()
            val got = remote.update(0, playing = true, pre = pre, wave = wave)
            assertArrayEquals(f.post, got.post, 0f)
            assertArrayEquals(if (pre) f.pre else f.post, got.pre, 0f)
            assertEquals(0.75f, got.waveMax[239], 0f)
            assertEquals(0.9f, got.peak, 0f)
        }
        // Paused: the bars fall to rest on their own.
        val top = remote.update(0, playing = false).post[23]
        repeat(100) { Thread.sleep(2); remote.update(0, playing = false) }
        assertTrue(remote.update(0, playing = false).post[23] < top / 2)
        // One meant for another number of bands is dropped.
        val p = Parcel.obtain()
        SpectrumStream.write(p, com.ltots.app.audio.SpectrumFrame(48), false, false)
        remote.sink.transact(SpectrumStream.FRAME, p, null, IBinder.FLAG_ONEWAY)
        p.recycle()
    }

    @Test fun aVisualizerSubscribesOverTheBridge() {
        connect()
        val remote = RemoteSpectrum(32)
        val stop = asScreen { remote.watch(120) }
        deliver()
        assertEquals(1, host.spectrum.watching)
        // The EQ starts to change the sound: the "before" is wanted as well.
        asScreen { remote.update(0, true, pre = true, wave = false) }
        deliver()
        assertEquals("the same one, asked again", 1, host.spectrum.watching)
        asScreen { stop() }
        deliver()
        assertEquals(0, host.spectrum.watching)
        assertFalse(AudioEngine.tap.watching)
    }
}

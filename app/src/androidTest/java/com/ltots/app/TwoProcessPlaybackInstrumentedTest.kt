package com.ltots.app

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqDefaults
import com.ltots.app.audio.EqState
import com.ltots.app.audio.NativeDsp
import com.ltots.app.crash.CrashLog
import com.ltots.app.data.AppVisibility
import com.ltots.app.playback.PlaybackBridge
import com.ltots.app.playback.PlaybackService
import com.ltots.app.playback.PlaybackStateStore
import com.ltots.app.playback.PlayerConnection
import com.ltots.app.playback.SleepTimer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * LToTS as it is on a phone: two processes with Android's Binder between them, ExoPlayer writing
 * to a real AudioTrack, Rubber Band compiled for the device. The desktop tests (Robolectric) have
 * one process and a pretend audio output, so what's here is exactly what they can't show.
 *
 * The test runs in the screen's process, which holds no player of its own ([AudioEngine.remote]).
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TwoProcessPlaybackInstrumentedTest {
    /** No permission questions on top of LToTS. */
    @get:Rule val permissions: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(android.Manifest.permission.READ_MEDIA_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS)
        else GrantPermissionRule.grant(android.Manifest.permission.READ_EXTERNAL_STORAGE)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val opened = ArrayList<MediaController>()
    private lateinit var wav: File

    @Before fun setUp() {
        wav = File(app.cacheDir, "tone.wav").also(::writeTone)
        freshPlayer()
        PlaybackStateStore.clear(app)
        PlaybackStateStore.flush(app)
    }

    @After fun tearDown() {
        onMain {
            if (PlayerConnection.controller.value != null) { AudioEngine.resetPitchSpeed(); AudioEngine.updateEq { EqState() } }
        }
        freshPlayer()
        PlaybackStateStore.clear(app)
        PlaybackStateStore.flush(app)
    }

    // ---- the phone ---------------------------------------------------------------------------------

    private fun <T> onMain(f: () -> T): T {
        var r: Result<T>? = null
        instrumentation.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    /** [state]: what to say about it when it doesn't happen. */
    private fun waitFor(what: String, ms: Long = 20_000, state: () -> String = { "" }, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!ok()) {
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("timed out: $what ${state()}\n${CrashReport.uiSection()}")
            Thread.sleep(50)
        }
    }

    /** What `adb shell` would say. */
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    /** LToTS's processes as Android lists them: name to id. */
    private fun processes(): Map<String, Int> =
        app.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().filter { it.uid == Process.myUid() }.associate { it.processName to it.pid }

    private val playbackPid: Int? get() = processes()[app.packageName + AppProcess.PLAYBACK_SUFFIX]

    /** LToTS's own wake locks (the player's included), whichever of its processes holds them. */
    private fun wakeLocks(): List<String> = shell("dumpsys power").lines()
        .filter { "WAKE_LOCK" in it && "uid=${Process.myUid()}" in it && ("'LToTS:" in it || "'ExoPlayer:" in it) }

    /** Lets go of the player and ends its process, as Android does when it wants the memory back. */
    private fun freshPlayer() {
        onMain {
            opened.forEach { it.release() }
            PlayerConnection.setOnScreen(app, false)
            PlayerConnection.disconnect()
        }
        opened.clear()
        // Its connections end a moment later; ended before that, Android would start it again for them.
        Thread.sleep(500)
        playbackPid?.let { old ->
            Process.killProcess(old)
            waitFor(":playback ended") { playbackPid != old }
        }
    }

    // ---- the music ---------------------------------------------------------------------------------

    /** [TONE_S] seconds of A4 in stereo, 16-bit at 44.1 kHz. */
    private fun writeTone(f: File) {
        val rate = 44_100
        val data = rate * TONE_S * 4
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(data)
        for (i in 0 until rate * TONE_S) {
            val v = (0.2 * sin(2 * PI * 440 * i / rate) * Short.MAX_VALUE).toInt().toShort()
            b.putShort(v).putShort(v)
        }
        f.writeBytes(b.array())
    }

    private fun tone(): MediaItem {
        val uri = Uri.fromFile(wav)
        return MediaItem.Builder().setMediaId(SONG).setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Tone").setArtist("LToTS").build())
            .build()
    }

    /** A connection to the player besides LToTS's own; [told] gets the state it sends to a screen. */
    private fun connect(screen: Boolean, told: MutableMap<String, String>? = null): MediaController {
        fun take(b: Bundle) { if (told != null) synchronized(told) { for (s in PlaybackBridge.Section.entries) b.getString(s.name)?.let { told[s.name] = it } } }
        val future = onMain {
            MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
                .setConnectionHints(Bundle().apply { putBoolean(PlaybackBridge.HINT_SCREEN, screen) })
                .setListener(object : MediaController.Listener {
                    override fun onExtrasChanged(controller: MediaController, extras: Bundle) = take(extras)
                })
                .buildAsync()
        }
        val c = future.get(20, TimeUnit.SECONDS)
        opened += c
        onMain { take(c.sessionExtras) }
        return c
    }

    private fun MediaController.playTone() = onMain {
        setMediaItem(tone())
        repeatMode = Player.REPEAT_MODE_ONE
        prepare()
        play()
    }

    /** Sound is really leaving: the position only moves as the AudioTrack takes it. */
    private fun assertAdvances(c: MediaController, what: String) {
        waitFor("$what: playing") { onMain { c.playerError?.let { throw AssertionError(what, it) }; c.isPlaying } }
        // The song repeats, so what counts is that it moves, not that it grows.
        var last = onMain { c.currentPosition }
        var moved = 0
        waitFor("$what: the position moves") {
            val now = onMain { c.currentPosition }
            if (now != last) moved++
            last = now
            moved >= 10
        }
        assertTrue("$what: still playing", onMain { c.isPlaying })
    }

    /**
     * Asks a paused player where it is. A controller doesn't know by itself: it goes by the clock
     * from the last position it was told, sound or no sound, and all it's told about a pause is
     * the position at that moment, before the playback thread has worked out the exact one. Every
     * change makes the player send its position again, so the volume is nudged (nothing is saved
     * for that). The answer takes a moment to get here: ask until it stays the same.
     */
    private fun askPosition(c: MediaController): Long {
        onMain { c.volume = if (c.volume < 1f) 1f else 0.9f }
        Thread.sleep(50)
        return onMain { c.currentPosition }
    }

    // ---- the tests ----------------------------------------------------------------------------------

    @Test fun theMusicPlaysInItsOwnProcessAndComesBackAfterItEnded() {
        assertTrue("the screen's process only mirrors", AudioEngine.remote)
        assertTrue("the native library loads on ${Build.SUPPORTED_ABIS.first()}", NativeDsp.available)

        // LToTS's own connection, as MainActivity makes it.
        onMain { PlayerConnection.setOnScreen(app, true) }
        waitFor("connected") { PlayerConnection.controller.value != null }
        val c = PlayerConnection.controller.value!!
        val pid = playbackPid
        assertNotNull("${processes()}", pid)
        assertEquals(app.packageName, processes().entries.single { it.value == Process.myPid() }.key)
        assertNotEquals("a process of its own", Process.myPid(), pid)

        c.playTone()
        assertAdvances(c, "as it is")
        assertNull("no player here", AudioEngine.player.value)
        waitFor("the screen knows the song") { AudioEngine.songKey.value == SONG && AudioEngine.isPlaying.value }

        // Edits go over and come back. The screen shows its own edits at once, so what the player
        // made of them is read from a second screen, which knows only what the player tells it.
        val told = HashMap<String, String>()
        connect(screen = true, told)
        fun section(s: PlaybackBridge.Section) = JSONObject(synchronized(told) { told[s.name] } ?: "{}")
        onMain {
            AudioEngine.setPitch(300)
            AudioEngine.updateEq { EqState(enabled = true, preampDb = -6f, bands = EqDefaults.tenBand().map { it.copy(gainDb = 3f) }) }
            SleepTimer.start(app, 30)
        }
        waitFor("pitch in :playback") { section(PlaybackBridge.Section.SOUND).optInt("cents") == 300 }
        waitFor("EQ in :playback") { section(PlaybackBridge.Section.SOUND).optJSONObject("eq")?.optDouble("preamp") == -6.0 }
        waitFor("sleep timer in :playback") { section(PlaybackBridge.Section.TIMER).has("ends") }
        waitFor("and shown here") { SleepTimer.state.value != null }
        assertEquals(300, AudioEngine.pitchCents.value)
        waitFor("the EQ shown here") { AudioEngine.effectiveEq.value.preampDb == -6f }
        // Well into the song, so that carrying on there later can't be mistaken for its beginning.
        onMain { c.seekTo(5_000) }
        // Rubber Band has no stand-in: without the native library this would have ended :playback.
        assertAdvances(c, "with Rubber Band and the EQ")
        assertEquals("the same process all along", pid, playbackPid)

        onMain { SleepTimer.cancel() }
        waitFor("timer gone") { !section(PlaybackBridge.Section.TIMER).has("ends") && SleepTimer.state.value == null }

        // Paused: on disk (this process has nothing of it in memory).
        val pausing = System.currentTimeMillis()
        onMain { c.pause() }
        waitFor("paused") { onMain { !c.playWhenReady && !c.isPlaying } }
        var at = -1L
        var agreed = 0
        waitFor("saved", state = {
            val s = PlaybackStateStore.load(app)
            "(the player is at $at ms, paused at $pausing; on disk: " +
                (s?.let { "${it.items.size} songs, at ${it.positionMs} ms, saved at ${it.savedAtWallMs}" } ?: "nothing") + ")"
        }) {
            at = askPosition(c)
            val s = PlaybackStateStore.load(app)
            val same = s != null && s.items.size == 1 && s.savedAtWallMs >= pausing && kotlin.math.abs(s.positionMs - at) < 150
            agreed = if (same) agreed + 1 else 0
            agreed >= 5
        }
        assertTrue("paused at $at ms, after going to 5000", at >= 5_000)
        assertEquals(SONG, PlaybackStateStore.load(app)!!.items[0].mediaId)
        val saved = PlaybackStateStore.load(app)!!.positionMs

        // Android ends the player's process. Whoever presses play next gets the song back, there.
        freshPlayer()
        val other = connect(screen = false)
        val newPid = playbackPid
        assertNotNull(newPid)
        assertNotEquals("a new process", pid, newPid)
        assertEquals("with nothing in it", 0, onMain { other.mediaItemCount })
        val positions = ArrayList<Long>()
        onMain {
            other.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { if (player.mediaItemCount > 0) positions += player.currentPosition }
            })
            other.play()
        }
        assertAdvances(other, "carrying on")
        assertEquals(SONG, onMain { other.currentMediaItem?.mediaId })
        assertEquals(Player.REPEAT_MODE_ONE, onMain { other.repeatMode })
        assertTrue("from $saved ms, not the beginning: $positions", onMain { positions.first() } >= saved - 150)
    }

    @Test fun theScreenComesAndGoesWhileTheMusicPlaysOn() {
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            waitFor("the screen is connected") { PlayerConnection.controller.value != null }
            waitFor("visible") { AppVisibility.foreground.value }
            PlayerConnection.controller.value!!.playTone()
            // Someone else listening in: LToTS's own connection goes with its screen.
            val c = connect(screen = false)
            assertAdvances(c, "with the screen")
            val pid = playbackPid
            assertNotNull(pid)
            waitFor("the player keeps the phone awake") { wakeLocks().isNotEmpty() }

            repeat(3) { round ->
                screen.moveToState(Lifecycle.State.CREATED) // onStop
                waitFor("out of sight") { !AppVisibility.foreground.value && !CrashReport.inFront }
                waitFor("LToTS's connection is let go") { PlayerConnection.controller.value == null }
                assertAdvances(c, "round $round, without the screen")
                assertEquals("undisturbed", pid, playbackPid)

                screen.moveToState(Lifecycle.State.RESUMED) // onStart
                waitFor("back") { AppVisibility.foreground.value && PlayerConnection.controller.value != null }
                waitFor("and up to date") { AudioEngine.isPlaying.value && AudioEngine.songKey.value == SONG }
                assertAdvances(c, "round $round, back on screen")
                assertEquals(pid, playbackPid)
            }

            screen.moveToState(Lifecycle.State.CREATED)
            onMain { c.pause() }
            waitFor("the phone may sleep once it's paused") { wakeLocks().isEmpty() }
            onMain { c.release() }
            opened -= c
        }
        // Closed and paused: after the grace the service goes too, and leaves nothing behind.
        waitFor("the service lets go of itself", PlaybackService.PAUSE_GRACE_MS + 30_000) {
            "ServiceRecord" !in shell("dumpsys activity services ${app.packageName}/${PlaybackService::class.java.name}")
        }
        assertEquals("no wake lock is left", emptyList<String>(), wakeLocks())
        // (These tests end :playback themselves now and then: LToTS may have noted that.)
        assertEquals("no crash and no freeze", emptyList<CrashLog.Kind>(), CrashLog.list(app).filterNot(::isEmulatorFrameworkStall).map { it.kind } - CrashLog.Kind.KILLED)
        assertFalse(AppVisibility.foreground.value)
    }

    /**
     * An emulator on a busy machine can keep the main thread waiting for seconds inside Android itself:
     * drawing without a GPU, or a Binder call to a system_server that is still starting up. Only that is
     * excused: a freeze that passed, on an emulator, with nothing of LToTS's on the main thread. A report
     * without a main thread stack shows nothing, so it still counts.
     */
    private fun isEmulatorFrameworkStall(report: CrashLog.Entry): Boolean {
        if (report.kind != CrashLog.Kind.FREEZE_RECOVERED || Build.HARDWARE !in setOf("ranchu", "goldfish")) return false
        val mainThread = report.file.readLines().dropWhile { it != "Main thread:" }.drop(1).takeWhile { it.isNotBlank() }
        return mainThread.isNotEmpty() && mainThread.none { "com.ltots." in it }
    }

    private companion object {
        const val SONG = "it:tone"
        /** Long enough that it doesn't start over before the pause, which would send the position back to 0. */
        const val TONE_S = 30
    }
}

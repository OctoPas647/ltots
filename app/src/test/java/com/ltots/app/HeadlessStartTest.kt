package com.ltots.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqState
import com.ltots.app.data.SongProfile
import com.ltots.app.data.Store
import com.ltots.app.download.DownloadManager
import com.ltots.app.download.DownloadService
import com.ltots.app.download.DownloadTask
import com.ltots.app.download.TaskState
import com.ltots.app.download.TrackMeta
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** LToTS started without a screen (a play button, an alarm, a background job): only what playing needs. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class HeadlessStartTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) {
            assertTrue("timed out: $what", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    /** One test, in order: a process starts without a screen, then the screen opens. */
    @Test fun queuedDownloadsWaitForTheScreen() {
        val f = File(app.filesDir, "ltots/downloads.json").apply { parentFile!!.mkdirs() }
        val task = DownloadTask("t1", TrackMeta(videoId = "abcdefghijk", title = "Song", artist = "Artist"), state = TaskState.QUEUED)
        f.writeText(JSONObject().put("tasks", JSONArray().put(task.toJson())).toString())

        // Application.onCreate has run: nothing was read, nothing started.
        assertTrue(DownloadManager.tasks.value.isEmpty())
        assertNull(shadowOf(app).nextStartedService)
        DownloadManager.flush() // nothing read yet: must not write an empty queue over it
        assertTrue("t1" in f.readText())

        // Something without a screen needs the downloads: still nothing starts.
        DownloadManager.ensureInit(app)
        assertEquals(listOf("t1"), DownloadManager.tasks.value.map { it.id })
        assertNull(shadowOf(app).nextStartedService)

        // The screen opens: they carry on.
        LToTSApp.ensureUiInitialized(app)
        assertEquals(DownloadService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        // Again (the screen turned, opened again): no second start.
        shadowOf(app).clearStartedServices()
        LToTSApp.ensureUiInitialized(app)
        assertNull(shadowOf(app).nextStartedService)
        DownloadManager.cancelAll()
        DownloadManager.flush()
        assertFalse("saved without waiting", "\"QUEUED\"" in f.readText())
    }

    /** The audio thread never reads a file: a song not read yet plays with the default sound for a moment. */
    @Test fun theAudioThreadNeverWaitsForTheDisk() {
        val eq = EqState(enabled = true, preampDb = -7f)
        Store.saveProfile("song:x", SongProfile(eq = eq, pitchCents = 1200))
        Store.flush()
        Store.init(app) // nothing in memory
        assertFalse(Store.isProfileLoaded("song:x"))
        assertNull(Store.peekProfile("song:x"))

        val version = AudioEngine.version
        AudioEngine.eqFor("song:x")
        waitFor("read in the background") { AudioEngine.version > version }
        assertEquals("then the song's own", -7f, AudioEngine.eqFor("song:x").preampDb, 0f)
        assertEquals(2.0, AudioEngine.pitchScaleFor("song:x"), 1e-9)

        // A song without its own sound: known after one look, and nothing to announce.
        val after = AudioEngine.version
        AudioEngine.preloadProfiles(listOf("song:none"))
        waitFor("looked up") { Store.isProfileLoaded("song:none") }
        Thread.sleep(50)
        assertEquals(after, AudioEngine.version)
    }
}

/** The music's own process, as Android starts it. */
class PlaybackProcessApp : LToTSApp() {
    override fun attachBaseContext(base: android.content.Context?) {
        AppProcess.nameForTest = "com.ltots.app:playback"
        super.attachBaseContext(base)
    }
}

/** The screen's process with the music in another one, as on a phone. */
class ScreenProcessApp : LToTSApp() {
    override fun attachBaseContext(base: android.content.Context?) {
        AppProcess.remoteForTest = true
        super.attachBaseContext(base)
    }
}

private fun started(o: Any, field: String): Any? = o.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(o)
private fun made(o: Any, lazy: String): Boolean = (started(o, "$lazy\$delegate") as Lazy<*>).isInitialized()

/** `:playback` starts with the player and nothing else: that's what lets it stay small. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = PlaybackProcessApp::class)
class PlaybackProcessStartTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @org.junit.After fun tearDown() { AppProcess.nameForTest = null }

    private fun nothingOfTheScreen() {
        assertNull("previews", started(com.ltots.app.recs.SongPreview, "app"))
        assertFalse("screen", started(LToTSApp.Companion, "uiReady", LToTSApp::class.java) as Boolean)
        assertFalse("songs' waveforms, beats, lyrics, AI", started(LToTSApp.Companion, "libraryReady", LToTSApp::class.java) as Boolean)
        assertNull("the preview hook", AudioEngine.onPlayingStarted)
        assertFalse("history", started(com.ltots.app.data.ListenHistory, "loaded") as Boolean)
        assertNull("statistics", started(com.ltots.app.data.ListenStats, "loadedFrom"))
        assertFalse("play counts", started(com.ltots.app.data.PlayStats, "loaded") as Boolean)
        assertTrue("downloads", DownloadManager.tasks.value.isEmpty())
        assertFalse("background jobs", androidx.work.WorkManager.isInitialized())
        assertNull(shadowOf(app).nextStartedService)
    }

    private fun started(o: Any, field: String, of: Class<*>): Any? = of.getDeclaredField(field).apply { isAccessible = true }.get(o)

    @Test fun onlyWhatPlaysStarts() {
        assertTrue(LToTSApp.isPlaybackProcess(app))
        assertFalse("it plays itself", AudioEngine.remote)
        nothingOfTheScreen()
        // Not even when asked.
        LToTSApp.ensureUiInitialized(app)
        LToTSApp.ensureLibraryInitialized(app)
        nothingOfTheScreen()

        // Its service comes up, plays, writes down what was heard and goes, all without them.
        val service = org.robolectric.Robolectric.buildService(com.ltots.app.playback.PlaybackService::class.java).create()
        val player = AudioEngine.player.value!!
        val wav = File(app.cacheDir, "h.wav").also { com.ltots.app.audio.RealPlayerTest.writeWav(it, 3, sr = 8000) }
        player.setMediaItem(androidx.media3.common.MediaItem.Builder().setMediaId("song:h").setUri(android.net.Uri.fromFile(wav)).build())
        player.prepare()
        player.play()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(4, java.util.concurrent.TimeUnit.SECONDS)
        player.pause()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        service.destroy()
        val done = java.util.concurrent.CountDownLatch(1)
        com.ltots.app.data.StatsThread.post { done.countDown() }
        done.await()
        nothingOfTheScreen()
    }
}

/** The screen's process never plays: no player, no audio output, none of the sound's machinery. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = ScreenProcessApp::class)
class ScreenProcessStartTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @org.junit.After fun tearDown() { AppProcess.remoteForTest = false }

    @Test fun itOnlyMirrorsThePlayer() {
        assertFalse(LToTSApp.isPlaybackProcess(app))
        assertTrue(AudioEngine.remote)
        // (There's no other process here to connect to.)
        shadowOf(app).declareComponentUnbindable(android.content.ComponentName(app, com.ltots.app.playback.PlaybackService::class.java))
        AudioEngine.updateEq { EqState(enabled = true, preampDb = -4f) }
        AudioEngine.updateSettings { it.copy(batteryEq = true, bitPerfectUsb = true) }
        AudioEngine.setPitch(200)
        AudioEngine.setAppInFront(true)
        com.ltots.app.playback.ScreenState.setScreenOnForTest(false)
        com.ltots.app.playback.ScreenState.setScreenOnForTest(true)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("shown at once", -4f, AudioEngine.effectiveEq.value.preampDb, 0f)

        assertNull(AudioEngine.player.value)
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { AudioEngine.buildPlayer(app) }
        for (part in listOf("tap", "eqProcessor", "timePitch", "outputStage")) assertFalse(part, made(AudioEngine, part))
        assertNull("the phone's EQ", started(AudioEngine.phoneEq, "effect"))
        assertNull("pre-rendering", started(com.ltots.app.audio.PreRender, "root"))
        // It saved the edits: it's the one that keeps those files.
        Store.flush()
        assertEquals(-4f, Store.loadDefaultEq().preampDb, 0f)
        assertTrue(Store.loadSettings().batteryEq)
    }
}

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

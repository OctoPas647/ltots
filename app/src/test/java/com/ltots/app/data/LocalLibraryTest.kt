package com.ltots.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.CrashReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Reading the phone's songs from Android's media database, which knows different columns on
 * different phones and refuses a whole query over one it doesn't.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [31, 33, 34, 35, 36])
class LocalLibraryTest {
    /** Android's media database with one song. As strict as the real one about columns. */
    class Media : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            asked += projection!!.toList()
            slowMs.takeIf { it > 0 }?.let { Thread.sleep(it) }
            failure?.let { throw it() }
            projection.firstOrNull { it in QUALITY && !hasQuality }?.let { throw IllegalArgumentException("Invalid column $it") }
            return MatrixCursor(projection).apply {
                addRow(projection.map<String, Any?> { c ->
                    when (c) {
                        MediaStore.Audio.Media.TITLE -> "Tone"
                        MediaStore.Audio.Media.DURATION -> 200_000L
                        MediaStore.Audio.Media.IS_MUSIC -> 1
                        MediaStore.Audio.Media.SAMPLERATE -> 96_000
                        MediaStore.Audio.Media.BITS_PER_SAMPLE -> 24
                        MediaStore.Audio.Media._ID -> 7L
                        else -> null
                    }
                })
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private companion object {
        val QUALITY = setOf(MediaStore.Audio.Media.SAMPLERATE, MediaStore.Audio.Media.BITS_PER_SAMPLE)
        val asked: MutableList<List<String>> = java.util.Collections.synchronizedList(ArrayList())
        var hasQuality = false
        var failure: (() -> RuntimeException)? = null
        var slowMs = 0L
    }

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        forget()
        asked.clear()
        hasQuality = false
        failure = null
        slowMs = 0L
        CrashReport.clearUi()
        Robolectric.setupContentProvider(Media::class.java, MediaStore.AUTHORITY)
    }

    @After fun tearDown() = forget()

    /** (The library is an object: what it has read is still there in the next test.) */
    private fun forget() {
        fun set(name: String, v: Any?) = LocalLibrary::class.java.getDeclaredField(name).apply { isAccessible = true }.set(LocalLibrary, v)
        set("cache", null)
        set("stale", true)
        set("watching", false)
    }

    /** What ended LToTS a moment after it opened on Android 14. */
    @Config(sdk = [31, 33, 34, 35])
    @Test fun olderAndroidIsntAskedForTheQuality() {
        val t = runBlocking { LocalLibrary.load(ctx) }.single()
        assertEquals("Tone", t.title)
        assertNull(t.sampleRate)
        assertNull(t.bitsPerSample)
        assertEquals("one question, without them", 1, asked.size)
        assertTrue(asked.single().none { it in QUALITY })
    }

    @Config(sdk = [36])
    @Test fun android16HasTheQuality() {
        hasQuality = true
        val t = runBlocking { LocalLibrary.load(ctx) }.single()
        assertEquals(96_000, t.sampleRate)
        assertEquals(24, t.bitsPerSample)
        assertEquals(1, asked.size)
    }

    @Config(sdk = [36])
    @Test fun aMediaDatabaseWithoutThemAfterAll() {
        val t = runBlocking { LocalLibrary.load(ctx) }.single()
        assertEquals("Tone", t.title)
        assertNull(t.sampleRate)
        assertEquals("asked again without them", 2, asked.size)
    }

    @Test fun aScreenOutlivesAFailingMediaDatabase() {
        hasQuality = true
        failure = { SecurityException("no permission") }
        assertEquals(emptyList<Track>(), runBlocking { LocalLibrary.loadForScreen(ctx) })
        assertEquals(emptyList<Track>(), runBlocking { LocalLibrary.loadSongsForScreen(ctx) })
        assertTrue(CrashReport.uiSection(), "handled in LocalLibrary.load: SecurityException" in CrashReport.uiSection())
        assertThrows("a background job hears of it", SecurityException::class.java) { runBlocking { LocalLibrary.load(ctx) } }

        // Asked again as soon as it's back, rather than taking "none" for the answer.
        failure = null
        assertEquals("Tone", runBlocking { LocalLibrary.loadForScreen(ctx) }.single().title)

        // Failing later on, the songs seen last stay, and are read again next time.
        val before = asked.size
        failure = { IllegalStateException("database closed") }
        LocalLibrary.invalidate()
        assertEquals("Tone", runBlocking { LocalLibrary.loadForScreen(ctx) }.single().title)
        failure = null
        runBlocking { LocalLibrary.loadForScreen(ctx) }
        assertEquals(before + 2, asked.size)
    }

    /** Home, Library, the downloads and the picks all want it as LToTS opens: one of them asks, the others wait. */
    @Config(sdk = [34])
    @Test fun everyoneAtOnceIsOneQuestion() {
        slowMs = 200
        val got = runBlocking {
            List(8) { i ->
                async(Dispatchers.Default) { if (i % 2 == 0) LocalLibrary.load(ctx) else LocalLibrary.loadSongsForScreen(ctx) }
            }.awaitAll()
        }
        assertEquals(1, asked.size)
        assertTrue(got.all { it.single().title == "Tone" })
    }

    /** Whoever asks, and however often: it's read again only once something has changed. */
    @Config(sdk = [34])
    @Test fun screensDoNotThrowOutEachOthersAnswer() {
        val first = runBlocking { LocalLibrary.loadForScreen(ctx) }
        repeat(5) {
            runBlocking { LocalLibrary.loadSongs(ctx); LocalLibrary.loadSongsForScreen(ctx) }
            org.junit.Assert.assertSame(first, runBlocking { LocalLibrary.loadForScreen(ctx) })
        }
        assertEquals(1, asked.size)
        LocalLibrary.invalidate()
        runBlocking { LocalLibrary.loadSongs(ctx); LocalLibrary.load(ctx) }
        assertEquals(2, asked.size)
    }
}

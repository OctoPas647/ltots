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
import com.ltots.app.download.DownloadManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File

/** Opening the Library again costs nothing when nothing changed, and questions to Android are asked in one go. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class LibraryWorkTest {
    private fun track(id: Long, title: String = "Song $id", folder: String = "Music/") =
        Track(id, Uri.parse("content://media/external/audio/media/$id"), title, "Artist ${id % 7}", "Album", 1L, 200_000L, 44_100, 16, "audio/mpeg",
            folder = folder, fileName = "$title.mp3", mediaFlags = Track.KIND_MUSIC)

    @Test fun whichFilesAreSongsIsWorkedOutOncePerLibrary() {
        val lib = List(50) { track(it.toLong()) } + track(99, "Recording 1", "Recordings/")
        val songs = SongKinds.songs(lib)
        assertEquals(50, songs.size)
        assertSame("the same library", songs, SongKinds.songs(lib))
        assertSame("its songs are all songs", songs, SongKinds.songs(songs))
        assertSame(songs, SongKinds.peekSongs(lib))
        assertNotSame("another one, though equal", songs, SongKinds.songs(ArrayList(lib)))
        val known = mapOf("x" to SongKinds.Verdict(true, true, ""))
        assertEquals("heard something new: looked at again", null, SongKinds.peekSongs(lib, known))
        val unheard = SongKinds.unheard(lib, known)
        assertSame(unheard, SongKinds.unheard(lib, known))
    }

    @Test fun genresAreShownOncePerLibrary() = runBlocking {
        Store.init(ApplicationProvider.getApplicationContext())
        val lib = List(20) { track(it.toLong()).copy(genre = "Rock") }
        GenreFinder.showKnown(lib)
        val n = GenreFinder.published
        val shown = GenreFinder.genres.value
        assertEquals(20, shown.size)
        repeat(5) { GenreFinder.showKnown(lib) }
        assertEquals("the tab opened again", n, GenreFinder.published)
        assertSame(shown, GenreFinder.genres.value)
        GenreFinder.showKnown(lib.take(5))
        assertEquals("another list", n + 1, GenreFinder.published)
        assertEquals(5, GenreFinder.genres.value.size)
    }

    /** A pattern made inside a function is made again for every name in the library. */
    @Test fun namesAreMatchedWithPatternsMadeOnce() {
        val root = listOf("src/main/java/com/ltots/app", "app/src/main/java/com/ltots/app").map { File(it) }.first { it.isDirectory }
        for (f in listOf("data/Duplicates.kt", "data/LocalLibrary.kt")) for ((i, line) in File(root, f).readLines().withIndex()) {
            if ("Regex(" in line) assertTrue("$f:${i + 1}: $line", Regex("""^\s*(private )?val \w+ = Regex\(""").containsMatchIn(line))
        }
        val big = List(4_000) { track(it.toLong(), "Song ${it / 2} (Official Video) - Live ${it / 2}") }
        val t0 = System.nanoTime()
        assertEquals(0, Duplicates.groups(big).count { it.size != 2 })
        println("DUPLICATES 4000 songs in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    /** Android's media database with songs 1..10, counting the questions. */
    class Media : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
            asked += uri.toString()
            if ("broken" in uri.toString()) throw IllegalStateException("no such place")
            return MatrixCursor(arrayOf(MediaStore.MediaColumns._ID)).apply { for (i in 1L..10L) addRow(arrayOf(i)) }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private companion object { val asked: MutableList<String> = java.util.Collections.synchronizedList(ArrayList()) }

    @Test fun missingDownloadsAreFoundWithOneQuestion() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Store.init(ctx)
        Robolectric.setupContentProvider(Media::class.java, MediaStore.AUTHORITY)
        DownloadManager.ensureInit(ctx)
        Thread.sleep(300) // (its own look at start-up)
        asked.clear()
        val place = "content://media/external/audio/media"
        val uris = (1..200).map { "$place/$it" }
        assertEquals((11..200).map { "$place/$it" }.toSet(), DownloadManager.missingFiles(uris))
        assertEquals("one for all two hundred", listOf(place), asked.toList())
        asked.clear()
        assertEquals("no answer: they're taken to be there", emptySet<String>(), DownloadManager.missingFiles(listOf("content://media/broken/audio/media/77")))
        assertEquals(emptySet<String>(), DownloadManager.missingFiles(emptyList()))
    }

    @Test fun openingTheGetTabStartsNoEngine() {
        val root = listOf("src/main/java/com/ltots/app", "app/src/main/java/com/ltots/app").map { File(it) }.first { it.isDirectory }
        val screen = File(root, "ui/screens/DownloadsScreen.kt").readText()
        assertTrue("ensureReady" !in screen && "autoUpdateIfDue" !in screen)
    }
}

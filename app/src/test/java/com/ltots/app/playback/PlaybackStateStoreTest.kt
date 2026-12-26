package com.ltots.app.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.rooms.RoomDataSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The queue on disk: everything comes back as it was, and a damaged file never does harm. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PlaybackStateStoreTest {
    private lateinit var ctx: Context
    private val file get() = File(ctx.filesDir, "ltots/playback_state.json")

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        PlaybackStateStore.clear(ctx)
        PlaybackStateStore.flush(ctx)
    }

    private fun song(n: Int, uri: Uri = Uri.fromFile(File(ctx.filesDir, "song$n.mp3").apply { writeText("x") })) = MediaItem.Builder()
        .setMediaId("song:$n")
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle("Title $n “ü”").setArtist("Artist $n").setAlbumTitle("Album $n")
                .setArtworkUri(Uri.parse("content://art/$n")).setDurationMs(200_000L + n)
                .setExtras(Bundle().apply {
                    putLong("trackId", 5_000_000_000L + n)
                    putInt("small", n); putString("text", "t$n"); putBoolean("flag", true); putFloat("speed", 1.25f); putDouble("gain", -3.5)
                })
                .build()
        ).build()

    private fun state(items: List<MediaItem>, index: Int = 0, pos: Long = 0) =
        PlaybackStateStore.State(items, index, pos, shuffleModeEnabled = true, repeatMode = Player.REPEAT_MODE_ALL, savedAtWallMs = 1_700_000_000_000L)

    @Test fun everythingComesBack() {
        PlaybackStateStore.saveNow(ctx, state(listOf(song(1), song(2), song(3)), index = 2, pos = 83_417))
        assertTrue(PlaybackStateStore.hasSaved(ctx))
        val s = PlaybackStateStore.load(ctx)!!
        assertEquals(listOf("song:1", "song:2", "song:3"), s.items.map { it.mediaId })
        assertEquals(2, s.currentIndex)
        assertEquals(83_417L, s.positionMs)
        assertTrue(s.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, s.repeatMode)
        assertEquals(1_700_000_000_000L, s.savedAtWallMs)
        val it = s.items[1]
        val md = it.mediaMetadata
        assertEquals(song(2).localConfiguration!!.uri, it.localConfiguration!!.uri)
        // Controllers only pass this one on.
        assertEquals(song(2).localConfiguration!!.uri, it.requestMetadata.mediaUri)
        assertEquals("Title 2 “ü”", md.title.toString())
        assertEquals("Artist 2", md.artist.toString())
        assertEquals("Album 2", md.albumTitle.toString())
        assertEquals(Uri.parse("content://art/2"), md.artworkUri)
        assertEquals(200_002L, md.durationMs)
    }

    @Test fun extrasKeepTheirTypes() {
        PlaybackStateStore.saveNow(ctx, state(listOf(song(7))))
        val x = PlaybackStateStore.load(ctx)!!.items[0].mediaMetadata.extras!!
        // getLong on an Int would quietly answer the default (-1): the song's cover would be gone.
        assertEquals(5_000_000_007L, x.getLong("trackId", -1L))
        assertEquals(7, x.getInt("small", -1))
        assertEquals("t7", x.getString("text"))
        assertTrue(x.getBoolean("flag"))
        assertEquals(1.25f, x.getFloat("speed"), 0f)
        assertEquals(-3.5, x.getDouble("gain"), 0.0)
        // A small id is a Long too.
        val small = song(1).buildUpon().setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply { putLong("trackId", 12L) }).build()).build()
        PlaybackStateStore.saveNow(ctx, state(listOf(small)))
        assertEquals(12L, PlaybackStateStore.load(ctx)!!.items[0].mediaMetadata.extras!!.getLong("trackId", -1L))
    }

    @Test fun missingDetailsStayMissing() {
        val bare = MediaItem.Builder().setMediaId("bare").setUri("https://example.com/a.mp3").build()
        PlaybackStateStore.saveNow(ctx, state(listOf(bare)))
        val md = PlaybackStateStore.load(ctx)!!.items[0].mediaMetadata
        assertNull(md.title)
        assertNull(md.artist)
        assertNull(md.durationMs)
        assertNull(md.artworkUri)
    }

    @Test fun nothingSaved() {
        assertFalse(PlaybackStateStore.hasSaved(ctx))
        assertNull(PlaybackStateStore.load(ctx))
    }

    @Test fun damagedFilesAreDropped() {
        for (bad in listOf("", "{", "[]", "null", "{\"items\":[]}", "{\"items\":[{\"id\":\"no address\"}]}", "{\"v\":1,\"items\":[{\"id\":\"a\",\"uri\":\"file:///a")) {
            file.parentFile!!.mkdirs()
            file.writeText(bad)
            assertNull("“$bad”", PlaybackStateStore.load(ctx))
            assertFalse("removed: “$bad”", file.exists())
        }
        // And saving works again afterwards.
        PlaybackStateStore.saveNow(ctx, state(listOf(song(1))))
        assertNotNull(PlaybackStateStore.load(ctx))
    }

    @Test fun oneDamagedSongDoesntCostTheQueue() {
        val o = JSONObject(PlaybackStateStore.encode(state(listOf(song(1), song(2), song(3)), index = 2, pos = 9_000)))
        o.getJSONArray("items").getJSONObject(0).remove("uri")
        val s = PlaybackStateStore.decode(o.toString())!!
        assertEquals(listOf("song:2", "song:3"), s.items.map { it.mediaId })
        assertEquals("still the same song", 1, s.currentIndex)
        assertEquals(9_000L, s.positionMs)
    }

    @Test fun aHalfWrittenSaveLeavesTheLastOne() {
        PlaybackStateStore.saveNow(ctx, state(listOf(song(1)), pos = 1_234))
        File(file.path + ".tmp").writeText("{\"items\":[{\"id\"") // killed while writing
        assertEquals(1_234L, PlaybackStateStore.load(ctx)!!.positionMs)
        PlaybackStateStore.saveNow(ctx, state(listOf(song(1)), pos = 5_678))
        assertEquals(5_678L, PlaybackStateStore.load(ctx)!!.positionMs)
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test fun theLastOfSeveralQuickSavesWins() {
        for (i in 1..50) PlaybackStateStore.saveLater(ctx, state(listOf(song(1)), pos = i * 1000L))
        PlaybackStateStore.flush(ctx)
        assertEquals(50_000L, PlaybackStateStore.load(ctx)!!.positionMs)
        PlaybackStateStore.saveLater(ctx, state(listOf(song(1)), pos = 1))
        PlaybackStateStore.clear(ctx)
        assertFalse(PlaybackStateStore.hasSaved(ctx))
        PlaybackStateStore.flush(ctx)
        assertFalse(file.exists())
        // Cleared and filled again at once: the new queue stays.
        PlaybackStateStore.clear(ctx)
        PlaybackStateStore.saveNow(ctx, state(listOf(song(2)), pos = 2))
        PlaybackStateStore.flush(ctx)
        assertEquals("song:2", PlaybackStateStore.load(ctx)!!.items.single().mediaId)
    }

    @Test fun deletedSongsAreLeftOut() {
        val s = state(listOf(song(1), song(2), song(3), song(4)), index = 2, pos = 60_000)
        File(ctx.filesDir, "song1.mp3").delete()
        val p = PlaybackStateStore.playable(ctx, s)!!
        assertEquals(listOf("song:2", "song:3", "song:4"), p.items.map { it.mediaId })
        assertEquals(1, p.currentIndex)
        assertEquals(60_000L, p.positionMs)
        // The current song is the one that's gone: the next one, from its start.
        File(ctx.filesDir, "song3.mp3").delete()
        val q = PlaybackStateStore.playable(ctx, s)!!
        assertEquals("song:4", q.items[q.currentIndex].mediaId)
        assertEquals(0L, q.positionMs)
        // Nothing after it either: from the top.
        File(ctx.filesDir, "song4.mp3").delete()
        val r = PlaybackStateStore.playable(ctx, s)!!
        assertEquals("song:2", r.items[r.currentIndex].mediaId)
        File(ctx.filesDir, "song2.mp3").delete()
        assertNull(PlaybackStateStore.playable(ctx, s))
    }

    @Test fun songsLentByAnotherPhoneAreLeftOut() {
        val lent = song(1, Uri.parse("${RoomDataSource.SCHEME}://10.0.0.2:4000/abc"))
        assertNull(PlaybackStateStore.playable(ctx, state(listOf(lent))))
        assertEquals("song:2", PlaybackStateStore.playable(ctx, state(listOf(lent, song(2))))!!.items.single().mediaId)
    }
}

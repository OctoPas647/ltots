package com.ltots.app.download

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.annotation.Config

/** "Not available on YouTube Music": the song from elsewhere, and only if it's surely that song. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class OtherSourcesTest {
    private fun same(title: String, by: String, s: Int?, wantTitle: String = "Monkeys Spinning Monkeys", artist: String = "Kevin MacLeod", want: Int? = 125) =
        OtherSources.same(wantTitle, artist, want, title, by, s)

    /** What SoundCloud really answers for this song. */
    @Test fun takesTheSameRecordingOnly() {
        assertTrue(same("Kevin MacLeod ~ Monkeys Spinning Monkeys", "JuanColino", 125))
        assertTrue(same("Kevin MacLeod - Monkeys Spinning Monkeys", "Don't make following", 125))
        assertTrue("the artist is who put it there", same("Monkeys Spinning Monkeys", "KevinMacLeod", 126))
        assertFalse("another version", same("Monkeys Spinning Monkeys - accelerating version", "KevinMacLeod", 458))
        assertFalse("another version of the right length", same("Kevin MacLeod - Monkeys Spinning Monkeys (Remix)", "x", 125))
        assertFalse(same("Kevin MacLeod, Skepta, JME - Monkeys Spinning Monkeys (Drinks On Me Dub)", "Drinks On Me", 136))
        assertFalse("somebody else's", same("Monkeys Spinning Monkeys", "JuanColino", 125))
        assertFalse("another song of theirs", same("Kevin MacLeod - Sneaky Snitch", "x", 125))
        assertFalse("a 30-second sample", same("Kevin MacLeod ~ Monkeys Spinning Monkeys", "JuanColino", 30))
        assertFalse("who knows how long", same("Kevin MacLeod ~ Monkeys Spinning Monkeys", "JuanColino", null))
    }

    @Test fun aRemixIsWhatsWantedWhenItWasAskedFor() {
        assertTrue(same("Artist - Song (Someone Remix)", "x", 200, "Song (Someone Remix)", "Artist", 200))
        assertFalse(same("Artist - Song", "x", 200, "Song (Someone Remix)", "Artist", 200))
    }

    /** Found by the song finder, not on YouTube Music: there's still something to download, always the same one. */
    @Test fun aSongThatIsntOnYouTubeMusicCanBeWanted() {
        val a = OtherSources.notOnYouTube("A Song", "Someone", null, null)
        assertEquals(a.videoId, OtherSources.notOnYouTube("a song", "SOMEONE", "Album", "x").videoId)
        assertFalse(OtherSources.onYouTube(a.videoId))
        assertTrue(OtherSources.onYouTube("dQw4w9WgXcQ"))
        assertTrue("no length known: a whole song, by name", OtherSources.same("A Song", "Someone", null, "Someone - A Song", "x", 200))
        assertFalse(OtherSources.same("A Song", "Someone", null, "Someone - A Song", "x", 3600))
    }

    /** A download that was cut off is never taken for the song, and one that isn't wanted any more goes on nowhere. */
    @Test fun onlyWholeFilesAndNothingAfterBeingStopped() {
        val d = java.io.File.createTempFile("copy", "").apply { delete(); mkdirs() }
        fun f(n: String, size: Int = 9) = java.io.File(d, n).apply { writeBytes(ByteArray(size)) }
        assertTrue(OtherSources.whole(f("song.m4a")))
        for (bad in listOf("song.m4a.part", "song.m4a.part-Frag3", "song.m4a.ytdl", "info.json")) assertFalse(bad, OtherSources.whole(f(bad)))
        assertFalse(OtherSources.whole(f("song.opus", 0)))
        d.deleteRecursively()
        assertEquals(null, OtherSources.orNull<Int> { throw java.io.IOException("no") })
        assertEquals(null, OtherSources.orNull<Int> { throw java.net.SocketTimeoutException() })
        assertTrue(runCatching { OtherSources.orNull<Int> { throw InterruptedException() } }.exceptionOrNull() is InterruptedException)
    }

    @Test fun readsSoundCloudsAnswer() {
        val a = OtherSources.soundCloud(JSONObject("""{"entries":[{"url":"https://api.soundcloud.com/tracks/1","title":"A","uploader":"B","duration":125.356},{"title":"no address"}]}"""))
        assertEquals(1, a.size); assertEquals(125, a[0].seconds); assertEquals("SoundCloud", a[0].site)
        assertTrue("no samples", OtherSources.FORMAT.split("/").all { "format_id!*=preview" in it })
    }
}

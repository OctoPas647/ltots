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

    /** What ordinary YouTube really answers for this song: uploads, tutorials, loops and a talk show. */
    @Test fun picksTheSongFromOrdinaryYouTube() {
        fun yt(id: String, title: String, by: String, s: Int) = OtherSources.Copy("https://www.youtube.com/watch?v=$id", title, by, s, OtherSources.YOUTUBE)
        val monkeys = listOf(
            yt("a", "Kevin MacLeod: Monkeys Spinning Monkeys", "Kevin MacLeod Archive", 131), yt("b", "Kevin MacLeod: Monkeys Spinning Monkeys [1 HOUR]", "Kevin MacLeod Archive", 3750),
            yt("c", "Kevin MacLeod - Monkeys Spinning Monkeys - Piano Tutorial", "Sheet Music Boss", 126), yt("d", "Monkeys Spinning Monkeys", "Kevin MacLeod", 125),
        )
        assertEquals("its own length first, a little longer after", listOf("d", "a"), OtherSources.pick(monkeys, "Monkeys Spinning Monkeys", "Kevin MacLeod", 125).map { it.url.last().toString() })
        val espresso = listOf(
            yt("e", "Sabrina Carpenter: Espresso | The Tonight Show Starring Jimmy Fallon", "The Tonight Show", 212), yt("f", "Sabrina Carpenter - Espresso (Official Audio)", "Sabrina Carpenter", 176),
            yt("g", "Sabrina Carpenter - Espresso - Live at Coachella 2026", "Sabrina Carpenter", 176),
        )
        assertEquals(listOf("f"), OtherSources.pick(espresso, "Espresso", "Sabrina Carpenter", 175).map { it.url.last().toString() })
    }

    /** Shazam's name for a TikTok sound against what it's called on YouTube: candidates to listen to, by title only. */
    @Test fun uploadsUnderAnotherNameAreCandidates() {
        fun yt(t: String, by: String, s: Int?) = OtherSources.Copy("u" + t.hashCode() + by, t, by, s, OtherSources.YOUTUBE)
        val found = listOf(yt("Paparazzi (Dubstep)", "Alximo", 165), yt("Something else", "Miki Stagger", 165), yt("PAPARAZZI [DUBSTEP] - Alximo [SLOWED]", "x", 184), yt("Paparazzi 1 hour", "y", 3600), yt("Paparazzi", "z", 170))
        assertEquals(listOf("Alximo", "x"), OtherSources.likely(found, "Paparazzi").map { it.from })
        assertTrue("not by name alone", OtherSources.pick(found, "Paparazzi", "Miki Stagger", null).isEmpty())
    }

    /** YouTube wants to see a person: its other copies aren't asked for, SoundCloud's are. */
    @Test fun goesOnToTheNextSite() {
        val asked = ArrayList<String>()
        val copies = listOf("y1" to OtherSources.YOUTUBE, "y2" to OtherSources.YOUTUBE, "s1" to "SoundCloud", "s2" to "SoundCloud").map { OtherSources.Copy(it.first, "", "", 1, it.second) }
        val got = OtherSources.firstThatWorks(copies) { c ->
            asked += c.url
            when (c.url) { "s2" -> "works"; "s1" -> throw java.io.IOException("gone"); else -> throw WarmYtDlp.Refused("Sign in to confirm you’re not a bot") }
        }
        assertEquals("works", got)
        assertEquals(listOf("y1", "s1", "s2"), asked)
        assertFalse(OtherSources.playable(JSONObject("{}")))
        assertTrue(OtherSources.playable(JSONObject("""{"url":"https://x"}""")))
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
        val a = OtherSources.results(JSONObject("""{"entries":[{"url":"https://api.soundcloud.com/tracks/1","title":"A","uploader":"B","duration":125.356},{"title":"no address"}]}"""), "SoundCloud")
        assertEquals(1, a.size); assertEquals(125, a[0].seconds); assertEquals("SoundCloud", a[0].site)
        assertTrue("no samples", OtherSources.FORMAT.split("/").all { "format_id!*=preview" in it })
    }
}

package com.ltots.app.identify

import com.ltots.app.lyrics.Candidate
import com.ltots.app.ytm.YtRef
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Collections
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The song finder's order: the untouched sound to Shazam first, in small steps, and no heavy AI unasked. */
class RawFirstTest {
    private val rate = ClipAudio.RATE
    /** Exists, so the AI models count as installed. */
    private val model = File.createTempFile("model", ".bin").apply { writeText("x"); deleteOnExit() }

    private val heard = Collections.synchronizedList(ArrayList<FloatArray>())
    private val searched = Collections.synchronizedList(ArrayList<String>())
    private var separated = 0
    private var transcribed = 0
    private var last = IdentifyProgress()

    /** Hiss, so that no tune is found in it; louder in the middle. */
    private fun clip(seconds: Int): ClipAudio {
        val r = java.util.Random(1)
        return ClipAudio(FloatArray(seconds * rate) { ((if (it / rate in 20..35) 0.3 else 0.15) * r.nextGaussian()).toFloat().coerceIn(-1f, 1f) }, null, "clip")
    }

    private fun finder(shazam: (Int) -> ShazamHit?) = Identifier(model, model) { last = it }.apply {
        this.shazam = { pcm -> shazam(synchronized(heard) { heard += pcm; heard.size }) }
        search = { q -> searched += q; emptyList() }
        catalog = { null }
        searchLyrics = { emptyList() }
        separate = { _, pcm, _ -> separated++; MusicSeparator.Stems(pcm.copyOf(), FloatArray(pcm.size)) }
        hearWords = { transcribed++; Heard("en", "never gonna give you up / we are no strangers to love my friend") }
    }

    private fun hit(title: String = "Brand New Song", skew: Double = 0.0) =
        ShazamHit("1", title, "New Artist", album = "New Album", year = "2026", coverUrl = "https://x/cover.jpg", previewUrl = "https://x/p.m4a", timeSkew = skew)

    private fun song(id: String, title: String, artist: String) = YtSong(id, title, listOf(YtRef(artist, "UC$id")))

    @Test fun aMatchStopsEverythingElse() = runBlocking {
        val rows = finder { hit() }.run(clip(60), IdentifyMode.RAW)
        assertEquals("only the first two moments", 2, heard.size)
        assertEquals("no AI unasked", 0, separated + transcribed)
        assertEquals(StepState.SKIPPED, last.steps[Step.SEPARATE])
        assertEquals(StepState.SKIPPED, last.steps[Step.SPEED])
        assertEquals(StepState.SKIPPED, last.steps[Step.LYRICS])
        assertEquals("Brand New Song", rows.first().title)
    }

    @Test fun theSoundIsSentAsItIs() = runBlocking {
        val c = clip(12)
        finder { hit() }.run(c, IdentifyMode.RAW)
        val got = heard.single()
        assertEquals(c.pcm.size, got.size)
        // The same samples, all multiplied by one number.
        val g = got[1000] / c.pcm[1000]
        for (i in got.indices step 97) if (abs(got[i]) < 0.8f) assertEquals(c.pcm[i] * g, got[i], 1e-3f)
    }

    @Test fun noMatchTriesMoreMomentsThenSpeedsButNoAi() = runBlocking {
        val rows = finder { null }.run(clip(90), IdentifyMode.RAW)
        assertTrue(rows.isEmpty())
        assertEquals(0, separated + transcribed)
        assertTrue("${heard.size} listens", heard.size <= 6 + Identifier.SPEEDS.size)
        assertEquals("No match at other speeds either", last.details[Step.SPEED])
    }

    @Test fun speedsStopAtTheFirstMatch() = runBlocking {
        // One moment at normal speed, then 1.26× and 0.86× together.
        val rows = finder { n -> if (n == 2) hit() else null }.run(clip(12), IdentifyMode.RAW)
        assertEquals(3, heard.size)
        assertEquals("Brand New Song", rows.first().title)
        assertTrue(rows.first().reasons.toString(), "speed" in rows.first().reasons.first())
    }

    @Test fun aBusyShazamIsLeftAlone() = runBlocking {
        val f = finder { throw Shazam.Busy(60_000) }
        try { f.run(clip(60), IdentifyMode.RAW); fail("says why") } catch (e: IllegalStateException) { assertTrue(e.message!!, "busy" in e.message!!) }
        assertEquals("one pair, no speeds", 2, heard.size)
        assertEquals(StepState.FAILED, last.steps[Step.MATCH])
    }

    @Test fun vocalIsolationOnRequest() = runBlocking {
        finder { hit() }.run(clip(60), IdentifyMode.VOCAL_ISOLATION)
        assertEquals(1, separated)
        assertEquals(0, transcribed)
        assertEquals(StepState.DONE, last.steps[Step.SEPARATE])
    }

    /** YouTube Music finds nothing for the words; LRCLIB has a song called like one of the lines. */
    @Test fun lyricsSearchOnRequestAsksLrclibToo() = runBlocking {
        val asked = Collections.synchronizedList(ArrayList<String>())
        val rows = finder { hit() }.apply {
            searchLyrics = { line ->
                asked += line
                listOf(
                    Candidate("Never Gonna Give You Up", "Rick Astley", "", 213.0, null, "We're no strangers to love\nWe are friends, my friend\nNever gonna give you up", false),
                    Candidate("Never Gonna", "Someone Else", "", 180.0, null, "Completely different words here", false),
                )
            }
        }.run(clip(20), IdentifyMode.LYRICS)
        assertEquals(1, transcribed)
        assertEquals("not Shazam", 0, heard.size)
        assertEquals("the short line only", listOf("never gonna give you up"), asked)
        assertEquals(listOf("Never Gonna Give You Up"), rows.map { it.title })
    }

    @Test fun aReleaseYoutubeMusicLacksIsStillShown() = runBlocking {
        val rows = finder { hit("Love Story 2") }.apply {
            // Only an older song of theirs with a similar name.
            search = { q -> searched += q; listOf(song("old", "Love Story", "New Artist")) }
        }.run(clip(12), IdentifyMode.RAW)
        val top = rows.first()
        assertNull(top.song)
        assertEquals("Love Story 2" to "New Artist", top.title to top.artist)
        assertEquals("https://x/cover.jpg", top.coverUrl)
        assertEquals("https://x/p.m4a", top.previewUrl)
        assertEquals("New Album", top.album)
        assertTrue("searched in several ways: $searched", searched.size >= 2)
        assertTrue(rows.drop(1).all { it.confidence < top.confidence })
    }

    @Test fun theCatalogueKnowsItsOtherName() = runBlocking {
        val rows = finder { hit("Yoru ni Kakeru").copy(coverUrl = null) }.apply {
            catalog = { SongCatalog.Entry("Racing into the Night", "New Artist", "Album", "https://x/c.jpg", null, "2026") }
            search = { q -> if ("racing" in q.lowercase()) listOf(song("en", "Racing into the Night", "New Artist")) else emptyList() }
        }.run(clip(12), IdentifyMode.RAW)
        assertEquals("en", rows.first().song?.videoId)
    }

    @Test fun aTapDoesNotCrushTheMusic() {
        val music = FloatArray(12 * rate) { (0.02 * sin(2 * PI * 440 * it / rate)).toFloat() }
        val tapped = music.copyOf().also { for (i in 0 until 200) it[50_000 + i] = if (i % 2 == 0) 0.95f else -0.95f }
        val out = ClipLoader.normalize(tapped)
        assertTrue("music came up to ${Dsp.rms(out, 0, 40_000)}", Dsp.rms(out, 0, 40_000) > 0.15)
        assertTrue("nothing over full scale", out.all { abs(it) <= 1f })
        // Without one: the peak to -1 dBFS, as ever.
        assertEquals(0.89f, ClipLoader.normalize(music).maxOf { abs(it) }, 0.01f)
        val silent = FloatArray(1000)
        assertTrue(ClipLoader.normalize(silent) === silent)
    }
}

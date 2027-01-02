package com.ltots.app.identify

import com.ltots.app.lyrics.Candidate
import com.ltots.app.ytm.YtRef
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        hearSong = { _, _ -> null }
        versionsOf = { emptyList() }
        namedIn = { emptyList() }
        elsewhere = { com.ltots.app.download.OtherSources.notOnYouTube(it.title, it.artist, it.album, it.coverUrl) }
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

    /** Not on YouTube Music and nowhere else: it isn't offered, nor are songs that only have a similar name. What it is is said. */
    @Test fun aSongThatCantBeDownloadedIsntShown() = runBlocking {
        val e = runCatching {
            finder { hit("Love Story 2") }.apply { search = { listOf(song("old", "Love Story", "New Artist")) }; elsewhere = { null } }.run(clip(12), IdentifyMode.RAW)
        }.exceptionOrNull()
        assertTrue("$e", e is Identifier.NothingToDownload && "Love Story 2" in e.message!! && "New Artist" in e.message!!)
        assertEquals("Nowhere to download it from", last.details[Step.YOUTUBE])
        assertTrue("no copy of it" in e!!.message!!)
        // Offline, or refused: nobody knows whether there's a copy, so that isn't claimed.
        val unsure = runCatching { finder { hit("Love Story 2") }.apply { elsewhere = { throw java.io.IOException("offline") } }.run(clip(12), IdentifyMode.RAW) }.exceptionOrNull()
        assertTrue("$unsure", "try again" in unsure!!.message!! && "no copy" !in unsure.message!!)
    }

    @Test fun aReleaseYoutubeMusicLacksComesFromElsewhere() = runBlocking {
        val wanted = ArrayList<Identity>()
        val rows = finder { hit("Love Story 2") }.apply {
            catalog = { SongCatalog.Entry("Love Story 2", "New Artist", "New Album", null, null, "2026", 187) }
            elsewhere = { id -> wanted += id; com.ltots.app.download.OtherSources.notOnYouTube(id.title, id.artist, id.album, id.coverUrl) }
            // Only an older song of theirs with a similar name.
            search = { q -> searched += q; listOf(song("old", "Love Story", "New Artist")) }
        }.run(clip(12), IdentifyMode.RAW)
        val top = rows.first()
        assertTrue("there's something to download for each", rows.all { it.song != null })
        assertEquals("looked for by its length", listOf<Int?>(187), wanted.map { it.seconds })
        assertEquals("Love Story 2" to "New Artist", top.title to top.artist)
        assertEquals("https://x/cover.jpg", top.coverUrl)
        assertEquals("https://x/p.m4a", top.previewUrl)
        assertEquals("New Album", top.album)
        assertTrue("searched in several ways: $searched", searched.size >= 2)
        assertEquals("songs with a similar name aren't it", 1, rows.size)
    }

    /** The user's TikTok: it names the song itself, and Shazam knows the recording by another name. The named one comes first. */
    @Test fun theSongTheVideoNamesComesBeforeAnotherName() = runBlocking {
        val named = ClipAudio(clip(12).pcm, ClipTag("Paparazzi (Dubstep) (Slowed)", "Alximo"), "x")
        val rows = finder { hit("Paparazzi") }.apply {
            search = { q -> if ("Alximo" in q) listOf(song("yt", "Paparazzi (Dubstep) (Slowed)", "Alximo")) else emptyList() }
        }.run(named, IdentifyMode.RAW)
        assertEquals("yt", rows.first().song?.videoId)
        assertEquals("the other name is there too", 2, rows.size)
    }

    /** Steady notes, different for each [seed]: a song that can be told from another. */
    private fun music(seed: Int, seconds: Int): FloatArray {
        val r = java.util.Random(seed.toLong()); val out = FloatArray(seconds * rate)
        var t = 0.0
        while (t < seconds) {
            val hz = 220 * Math.pow(2.0, r.nextInt(30) / 12.0); val a = (t * rate).toInt()
            for (i in 0 until rate / 2) if (a + i < out.size) for (h in 1..4) out[a + i] += (0.1 * sin(2 * PI * hz * h * i / rate) / h * Math.exp(-6.0 * i / rate)).toFloat()
            t += 0.15 + r.nextDouble() * 0.15
        }
        return out
    }

    private fun video(plays: Int, tag: ClipTag?, hints: List<ClipTag> = emptyList(), caption: String = "") =
        ClipAudio(ClipLoader.normalize(music(plays, 40).copyOfRange(10 * rate, 24 * rate)), tag, "x", hints, caption)

    /** The video is tagged with one song and plays another: what plays comes first, and it says so. */
    @Test fun whatPlaysComesBeforeWhatItSays() = runBlocking {
        val rows = finder { hit("Heard Song") }.apply { hearSong = { _, _ -> music(2, 40) } }.run(video(1, ClipTag("Named Song", "Somebody")), IdentifyMode.RAW)
        assertEquals("Heard Song", rows.first().title)
        val named = rows.single { it.title == "Named Song" }
        assertTrue("${named.confidence} vs ${rows.first().confidence}", named.confidence < 0.3)
        assertTrue(named.reasons.toString(), "another song" in named.reasons.first())
        assertTrue(last.details[Step.COMPARE]!!, "plays “Heard Song”" in last.details[Step.COMPARE]!!)
    }

    /** Shazam knows the recording by another name, and the named song sounds just like the video: the name was right. */
    @Test fun theNamedSongWithTheVideosSoundComesFirst() = runBlocking {
        val rows = finder { hit("Something Else") }.apply { hearSong = { _, _ -> music(1, 40) } }.run(video(1, ClipTag("Named Song", "Somebody")), IdentifyMode.RAW)
        assertEquals("Named Song", rows.first().title)
        assertTrue(rows.first().reasons.toString(), rows.first().reasons.any { "sound is the video's" in it })
    }

    /** The song is out as the original, slowed and sped up; the tag says slowed. What counts is which of them plays. */
    @Test fun theVersionThatPlaysIsTheOne() {
        val original = music(1, 40)
        val sounds = mapOf("Tune" to original, "Tune (Slowed)" to Dsp.resample(original, 1 / 0.84), "Tune (Sped Up)" to Dsp.resample(original, 1 / 1.2))
        fun find(plays: String, versions: Collection<String> = sounds.keys) = runBlocking {
            finder { hit("Something Else") }.apply {
                versionsOf = { versions.map { Identity(it, "Somebody", previewUrl = "x") } }
                hearSong = { id, _ -> sounds[id.title] }
                search = { q -> if ("Tune" in q) sounds.keys.mapIndexed { i, t -> song("v$i", t, "Somebody") } else emptyList() }
            }.run(ClipAudio(ClipLoader.normalize(sounds[plays]!!.copyOfRange(10 * rate, 24 * rate)), ClipTag("Tune (Slowed)", "Somebody"), "x"), IdentifyMode.RAW).first().title
        }
        for (v in sounds.keys) assertEquals(v, find(v))
        // Only the original can be heard: then it's told by the speed.
        for (v in sounds.keys) assertEquals(v, find(v, listOf("Tune")))
        // Only the sped-up one can be, and it isn't that: what the tag says stays.
        assertEquals("Tune (Slowed)", find("Tune (Slowed)", listOf("Tune (Sped Up)")))
    }

    /** Shazam doesn't know it: the title does, and its sound proves it. Without the nine speeds. */
    @Test fun aNameInTheTitleCountsOnceItSoundsTheSame() = runBlocking {
        fun find(sounds: Int) = runBlocking { finder { null }.apply { hearSong = { id, _ -> if (id.title == "Title Song") music(sounds, 40) else null } }
            .run(video(1, null, listOf(ClipTag("Title Song", "Somebody", weak = true))), IdentifyMode.RAW) }
        assertEquals("Title Song", find(1).first().title)
        assertEquals(StepState.SKIPPED, last.steps[Step.SPEED])
        assertTrue("words alone aren't a song", find(2).isEmpty())
    }

    /** Nobody knows it, and the tagged song sounds different: still shown, as the unlikely thing it is. */
    @Test fun aTagThatSoundsDifferentIsDoubted() = runBlocking {
        val rows = finder { null }.apply { hearSong = { _, _ -> music(2, 40) } }.run(video(1, ClipTag("Named Song", "Somebody")), IdentifyMode.RAW)
        assertTrue("${rows.map { it.confidence }}", rows.single().confidence < 0.3)
    }

    @Test fun songsFromTheCaptionAreHeardToo() = runBlocking {
        val rows = finder { null }.apply {
            namedIn = { words -> assertEquals("that caption song", words); listOf(Identity("Wrong", "A"), Identity("Caption Song", "B")) }
            hearSong = { id, _ -> if (id.title == "Caption Song") music(1, 40) else music(3, 40) }
        }.run(video(1, null, caption = "that caption song"), IdentifyMode.RAW)
        assertEquals(listOf("Caption Song"), rows.map { it.title })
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

package com.ltots.app.identify

import com.ltots.app.lyrics.Candidate
import com.ltots.app.lyrics.Lrc
import com.ltots.app.lyrics.Lyrics
import com.ltots.app.lyrics.LyricsDoc
import com.ltots.app.ytm.InnerTube
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.SoftReference
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max

/** The steps shown while finding a song. */
enum class Step(val label: String) {
    SOUND("Getting the sound"),
    TAG("Reading the video's music tag"),
    SEPARATE("AI: pulling the music out of voices & noise"),
    MATCH("Matching the sound"),
    COMPARE("Comparing the song it names with its sound"),
    SPEED("Trying sped-up & slowed versions"),
    MELODY("AI: matching the tune (covers, instruments, humming)"),
    LYRICS("AI: listening to the lyrics"),
    YOUTUBE("Finding it on YouTube Music"),
}

enum class StepState { WAITING, RUNNING, DONE, SKIPPED, FAILED }

data class IdentifyProgress(
    val steps: Map<Step, StepState> = Step.entries.associateWith { StepState.WAITING },
    val details: Map<Step, String> = emptyMap(),
    /** 0..1 within the running step, when known. */
    val fraction: Float? = null,
)

/** Where in the clip to listen. */
internal data class Window(val start: Int, val length: Int, val score: Double)

/** What a search may do. The AI ones only ever run because someone asked for them. */
enum class IdentifyMode {
    /** The untouched sound straight to Shazam, then the tune: every search starts like this. */
    RAW,
    /** The AI pulls the music out of voices and noise first; Shazam then hears that too. */
    VOCAL_ISOLATION,
    /** The AI writes down the sung words, and songs are searched by them. */
    LYRICS,
}

/**
 * Searching the same clip again in another way, on request. The clip itself is kept meanwhile (as
 * long as there's memory for it), so a link isn't downloaded and the microphone not listened to twice.
 */
object IdentifyRetry {
    private val wanted = ConcurrentHashMap<Long, IdentifyMode>()
    private val clips = HashMap<Long, SoftReference<ClipAudio>>()

    /** Searches song finder entry [id] again in [mode]. */
    fun start(id: Long, mode: IdentifyMode) {
        wanted[id] = mode
        SongFinder.retry(id)
    }

    /** The entry being searched right now: the song finder does one at a time. */
    private fun running(): Long? =
        SongFinder.entries.value.firstOrNull { it.state is FinderState.Working || it.state is FinderState.Listening }?.id

    /** The clip of the running search, when it's one asked for with [start]. */
    internal fun keptClip(): ClipAudio? {
        val id = running() ?: return null
        if (!wanted.containsKey(id)) return null
        return synchronized(clips) { clips[id]?.get() }
    }

    /** The running search has its sound, [clip]: how to go about it. */
    internal fun begin(clip: ClipAudio): IdentifyMode {
        val id = running() ?: return IdentifyMode.RAW
        val open = SongFinder.entries.value.map { it.id }.toSet()
        synchronized(clips) {
            clips.keys.retainAll(open)
            clips[id] = SoftReference(clip)
        }
        wanted.keys.retainAll(open)
        return wanted.remove(id) ?: IdentifyMode.RAW
    }
}

/**
 * Finds the song in a clip, Shazam-style, and ranks what it finds:
 *  1. the video's own music tag (TikTok's music label),
 *  2. Shazam fingerprints of the untouched sound: the two best moments first, a few more only
 *     while there's no match; when that isn't the song the video names, the named song's own sound is
 *     compared with the video's ([SoundMatch]). What counts is what plays, not what it says,
 *  3. if that fails, the same at the speeds TikTok edits use (sped up / slowed), most common first,
 *  4. if that fails too, the tune itself: an instrument cover or a hummed melody sounds nothing
 *     like the record, so its melody is compared with the melodies of today's most played songs,
 *     the songs on the phone and the songs the caption names, in any key and tempo,
 * then looks each candidate up on YouTube Music (original and other versions). A song Shazam knows
 * is shown even when YouTube Music doesn't have it yet.
 *
 * The heavy AI helps on request ([IdentifyMode]): separating the music from talking and noise
 * (unless what it pulls out is really an instrument playing the tune, when the untouched sound is
 * used), and listening to the lyrics for a search by words.
 */
class Identifier(
    private val separatorModel: File?,
    private val lyricsModel: File?,
    /** For hearing the songs a caption names (melody matching); null skips that part. */
    private val context: android.content.Context? = null,
    private val onProgress: (IdentifyProgress) -> Unit,
) {
    private var progress = IdentifyProgress()

    private fun set(step: Step, state: StepState, detail: String? = null, fraction: Float? = null) {
        progress = progress.copy(
            steps = progress.steps + (step to state),
            details = if (detail != null) progress.details + (step to detail) else progress.details,
            fraction = if (state == StepState.RUNNING) fraction else progress.fraction,
        )
        onProgress(progress)
    }

    fun soundRunning(detail: String) = set(Step.SOUND, StepState.RUNNING, detail)

    // Who is asked; tests answer themselves.
    internal var shazam: suspend (FloatArray) -> ShazamHit? = { Shazam.ask(ShazamSignature.from(it)) }
    internal var search: suspend (String) -> List<YtSong> = ::searchSongs
    /** A song that isn't on YouTube Music, if it can be downloaded from somewhere else. */
    internal var elsewhere: suspend (Identity) -> YtSong? = ::findElsewhere
    internal var catalog: suspend (Identity) -> SongCatalog.Entry? = SongCatalog::find
    internal var searchLyrics: suspend (String) -> List<Candidate> = { Lyrics.api.search(null, it) }
    internal var separate: (File, FloatArray, (Float) -> Unit) -> MusicSeparator.Stems = { model, pcm, onProgress ->
        MusicSeparator(model).use { it.separate(pcm, onProgress) }
    }
    internal var hearWords: (FloatArray) -> Heard? = ::listenToLyrics
    /** How a song sounds, to compare the clip with: 30 seconds of it, or ([whole]) all of it. Null when it can't be had. */
    internal var hearSong: suspend (Identity, Boolean) -> FloatArray? = ::fetchSound
    /** The versions of a song there is a preview of (the original, slowed, sped up…), each under its own title. */
    internal var versionsOf: suspend (Identity) -> List<Identity> = { id -> SongCatalog.versions(id).map { Identity(it.title, it.artist, previewUrl = it.previewUrl) } }
    /** Songs the words of a caption may mean. */
    internal var namedIn: suspend (String) -> List<Identity> = { words -> MelodyIndex.songsNamedIn(words).map { (t, a, url) -> Identity(t, a, previewUrl = url) } }

    /** One listen: [window] of [src], played at [speed]. [ai]: of the music the separator pulled out. */
    private class Listen(val src: FloatArray, val window: Window, val ai: Boolean, val speed: Double = 1.0)

    /** Hits Shazam made, with the source/speed they came from. */
    private class SoundHit(val hit: ShazamHit, val ai: Boolean, val speed: Double, val atSec: Double) {
        /** Not just something alike: Shazam found it at (nearly) the speed it was asked at. */
        val confident: Boolean get() = skewFactor(hit) >= 0.8
    }

    /** What Shazam said to a series of listens. */
    private class Answers {
        val hits = ArrayList<SoundHit>()
        var asked = 0
        var failed = 0
        var error: String? = null
        /** It's busy or can't be reached: asking on would only make it worse. */
        var gaveUp = false
    }

    /**
     * Asks Shazam about [plan], two listens at a time, and stops at the first pair with a
     * confident match — or once it's clear that Shazam isn't answering.
     */
    private suspend fun ask(plan: List<Listen>, answers: Answers, onWave: (Int, List<Listen>) -> Unit = { _, _ -> }) {
        for ((i, wave) in plan.chunked(WAVE).withIndex()) {
            currentCoroutineContext().ensureActive()
            onWave(i * WAVE, wave)
            val replies = coroutineScope {
                wave.map { l -> async(Dispatchers.Default) { attempt { listen(l) } } }.awaitAll()
            }
            answers.asked += wave.size
            for (r in replies) {
                r.getOrNull()?.let { answers.hits += it }
                r.exceptionOrNull()?.let {
                    answers.failed++
                    answers.error = it.message ?: "Couldn't reach Shazam"
                    if (it is Shazam.Busy) answers.gaveUp = true
                }
            }
            if (answers.failed == answers.asked && answers.failed >= WAVE) answers.gaveUp = true
            if (answers.gaveUp || answers.hits.any { it.confident }) return
        }
    }

    private suspend fun listen(l: Listen): SoundHit? {
        val most = SEG * ClipAudio.RATE
        val seg = l.src.copyOfRange(l.window.start, l.window.start + l.window.length)
        val audio = if (l.speed == 1.0) seg else Dsp.resample(seg, l.speed)
        val clipped = if (audio.size > most) audio.copyOf(most) else audio
        return shazam(ClipLoader.normalize(clipped))?.let { SoundHit(it, l.ai, l.speed, l.window.start / ClipAudio.RATE.toDouble()) }
    }

    /** Like runCatching, but a cancelled search ends here. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    } catch (e: Throwable) {
        Result.failure(e)
    }

    suspend fun run(clip: ClipAudio): List<Suggestion> = run(clip, IdentifyRetry.begin(clip))

    suspend fun run(clip: ClipAudio, mode: IdentifyMode): List<Suggestion> = withContext(Dispatchers.Default) {
        set(Step.SOUND, StepState.DONE, "%.0f s of sound".format(clip.seconds))
        val identities = ArrayList<Identity>()
        set(Step.COMPARE, StepState.SKIPPED)

        // 1. Tag
        if (clip.tag != null) {
            identities += Identity(
                clip.tag.title, clip.tag.artist, album = clip.tag.album,
                clues = listOf(
                    if (clip.tag.weak) Clue(Clue.Kind.TAG, 1.2, "The video's caption or title names it")
                    else Clue(Clue.Kind.TAG, 3.0, "The video's music tag says so"),
                ),
            )
            set(Step.TAG, StepState.DONE, (if (clip.tag.weak) "Hint: " else "") + "${clip.tag.title} — ${clip.tag.artist}")
        } else set(Step.TAG, StepState.SKIPPED, "No song tag on this video")

        val pcm = clip.pcm
        if (Dsp.rms(pcm) < 1e-4) throw IllegalStateException("The clip is silent")

        val answers = Answers()
        if (mode == IdentifyMode.LYRICS) {
            for (s in listOf(Step.SEPARATE, Step.MATCH, Step.SPEED, Step.MELODY)) set(s, StepState.SKIPPED, "Searching by the words instead")
            identities += byLyrics(pcm)
        } else {
            set(Step.LYRICS, StepState.SKIPPED, "Only when you ask for it")
            val stems = if (mode == IdentifyMode.VOCAL_ISOLATION) isolate(pcm) else {
                set(Step.SEPARATE, StepState.SKIPPED, "Only when you ask for it")
                null
            }
            val named = Named(clip, identities.firstOrNull())
            matchSound(pcm, stems, answers) { named.compare(emptyList()) }
            val heard = answers.hits.map { identity(it) }
            // (Again once an edit's speed has given it away: then there's something to compare the name with.)
            if (!named.found && (heard.isNotEmpty() || !named.compared)) named.compare(heard)
            identities.clear()
            identities += named.songs
            identities += heard
            if (heard.isEmpty() && !named.found) identities += byMelody(clip, stems?.tune ?: pcm)
            else set(Step.MELODY, StepState.SKIPPED, "Not needed")
        }

        // YouTube Music
        val merged = Ranking.merge(identities).take(6)
        if (merged.isEmpty()) {
            set(Step.YOUTUBE, StepState.SKIPPED)
            // "No match" would be wrong when Shazam never got to answer.
            if (answers.gaveUp) throw IllegalStateException(answers.error ?: "Couldn't reach Shazam")
            return@withContext emptyList()
        }
        set(Step.YOUTUBE, StepState.RUNNING, "Looking up ${merged.size} song(s)…")
        val looked = coroutineScope { merged.map { id -> async(Dispatchers.IO) { lookUp(id) } }.awaitAll() }
        val rows = Ranking.suggestions(looked.map { it.first }, looked.associate { it.first.key to it.second })
        val known = looked.associate { it.first.key to it.first }
        val missing = rows.filter { it.song == null }.mapNotNull { known[it.identityKey] }
        // With a likely song there to download already, uploads aren't fetched just to listen to them.
        listenToUploads = rows.none { it.song != null && it.confidence >= 0.6 && it.identityKey !in missing.map { m -> m.key } }
        if (missing.isNotEmpty()) set(Step.YOUTUBE, StepState.RUNNING, "Not on YouTube Music: looking for it elsewhere…")
        val looks = coroutineScope { missing.map { id -> async { id.key to attempt { elsewhere(id) } } }.awaitAll() }.toMap()
        val copies = looks.mapValues { it.value.getOrNull() }
        val shown = onlyDownloadable(rows, copies, known)
        set(Step.YOUTUBE, StepState.DONE, if (shown.isEmpty()) "Nowhere to download it from" else "${shown.size} ready to download")
        if (shown.isEmpty()) missing.firstOrNull { it.recognised }?.let { throw NothingToDownload(it.title, it.artist, sure = looks[it.key]?.isSuccess == true) }
        shown
    }

    /** It's known what the song is, but there's no copy of it to be had; not [sure]: that couldn't be checked now. */
    class NothingToDownload(title: String, artist: String, sure: Boolean) : IllegalStateException(
        "This sounds like “$title” by $artist, but " + if (sure) "there's no copy of it to download: not on YouTube Music, YouTube or SoundCloud. It may not be out yet."
        else "it isn't on YouTube Music, and the other sites didn't give it just now. Check your connection and try again.",
    )

    @Volatile private var listenToUploads = true

    private suspend fun findElsewhere(id: Identity): YtSong? {
        val app = context ?: return null
        if (!com.ltots.app.download.Engine.ensureReady()) throw java.io.IOException("The download engine couldn't start")
        val answer = kotlinx.coroutines.withTimeoutOrNull(ELSEWHERE_MS) {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                listOf(com.ltots.app.download.OtherSources.downloadable(
                    app, listOfNotNull(id.title to id.artist, id.otherName), id.album, id.coverUrl, id.seconds))
            }
        } ?: throw java.io.IOException("The other sites took too long")
        return answer.single() ?: if (id.recognised && listenToUploads) underAnotherName(app, id) else null
    }

    /**
     * Nothing by that name: uploads with the same title are listened to the way the clip was. One that Shazam
     * calls exactly the same is the same recording, whoever it says it's by.
     */
    private suspend fun underAnotherName(app: android.content.Context, id: Identity): YtSong? = kotlinx.coroutines.withTimeoutOrNull(ELSEWHERE_MS) {
        val sources = com.ltots.app.download.OtherSources
        val song = sources.notOnYouTube(id.title, id.artist, id.album, id.coverUrl)
        set(Step.YOUTUBE, StepState.RUNNING, "Listening to uploads with that title…")
        val likely = kotlinx.coroutines.runInterruptible(Dispatchers.IO) { sources.lookalikes(app, id.title, id.artist) }
        for (c in likely) {
            // (Kept where a streamed song looks for it: playing it afterwards needs no second fetch.)
            val file = attempt { kotlinx.coroutines.runInterruptible(Dispatchers.IO) { sources.fetch(app, c.url, File(app.cacheDir, "stream-copies/${song.videoId}")) } }.getOrNull() ?: continue
            val at = ((c.seconds ?: 60) * 0.4).coerceAtLeast(0.0)
            val pcm = attempt { ClipLoader.decode(app, android.net.Uri.fromFile(file), maxSeconds = SEG, startSec = at) }.getOrNull() ?: continue
            if (attempt { shazam(pcm) }.getOrNull()?.let { Ranking.key(it.title, it.artist) } == id.key) return@withTimeoutOrNull sources.keep(app, song, c)
        }
        null
    }

    /**
     * The songs a video names — its music tag, and what its title and caption say — and whether they're
     * what it plays. One that sounds the same comes first, also before what Shazam calls it; one that
     * doesn't steps back behind the song that was heard. Names out of a title or a caption only count once
     * their sound has been found in the video: until then they're just words.
     */
    private inner class Named(private val clip: ClipAudio, private val tag: Identity?) {
        var songs: List<Identity> = listOfNotNull(tag)
            private set
        var compared = false
            private set
        var found = false
            private set

        /** [heard]: what Shazam made of it; nothing: it didn't know it (or couldn't be asked). Returns whether one of the named songs is it. */
        suspend fun compare(heard: List<Identity>): Boolean {
            compared = true
            if (tag != null && heard.any { it.key == tag.key }) { set(Step.COMPARE, StepState.DONE, "The video names the song it plays"); return true }
            val hints = clip.hints.map { Identity(it.title, it.artist) }
            // With a song recognised the title has nothing to add; only the tag is checked against it.
            val asked = (listOfNotNull(tag) + if (heard.isEmpty()) hints else emptyList()).distinctBy { it.key }
            if (asked.isEmpty() && (heard.isNotEmpty() || clip.caption.isBlank())) return false
            set(Step.COMPARE, StepState.RUNNING, "Listening to ${(asked.firstOrNull()?.title ?: "songs with that name").take(50)}…")
            val print = SoundMatch.print(clip.pcm)
            for (id in asked.take(3)) {
                val isTag = id.key == tag?.key
                // Worth fetching the whole song for: nothing else is known, or the two may be one song under two names.
                val related = heard.any { alike(id.title, it.title) }
                when (verdict(id, print, whole = heard.isEmpty() || related)) {
                    SoundMatch.Verdict.SAME -> { isIt(id, "Its sound is the video's"); return true }
                    SoundMatch.Verdict.DIFFERENT -> if (isTag) doubt(id, if (heard.isEmpty()) "The video names it, but it sounds different" else "The video names it, but plays another song")
                    SoundMatch.Verdict.UNSURE -> if (isTag && heard.isNotEmpty() && !related) doubt(id, "The video names it, but another song was heard")
                }
            }
            if (heard.isEmpty() && clip.caption.isNotBlank()) {
                val known = asked.map { it.key }
                for (id in attempt { namedIn(clip.caption) }.getOrNull().orEmpty().filter { it.key !in known }.take(4)) {
                    if (verdict(id, print, whole = false) == SoundMatch.Verdict.SAME) { isIt(id, "The caption names it, and its sound is the video's"); return true }
                }
            }
            val other = heard.maxByOrNull { it.score }
            set(Step.COMPARE, StepState.DONE, when {
                other != null && songs.any { it.clues.any { c -> c.kind == Clue.Kind.TAG && c.weight < 1 } } -> "It names “${tag?.title}”, but plays “${other.title}”"
                songs.any { it.clues.any { c -> c.kind == Clue.Kind.TAG && c.weight < 1 } } -> "“${tag?.title}” sounds different"
                tag != null -> "Couldn't be compared"
                else -> "None of the songs it names"
            })
            return false
        }

        private fun isIt(id: Identity, why: String) {
            found = true
            songs = listOf((tag?.takeIf { it.key == id.key } ?: id).let { it.copy(previewUrl = it.previewUrl ?: id.previewUrl, title = title ?: it.title, speed = it.speed ?: speed.takeIf { v -> abs(v - 1.0) >= 0.06 }, clues = it.clues + Clue(Clue.Kind.SOUND_SAME, 2.0, why)) })
            set(Step.COMPARE, StepState.DONE, "It plays “${id.title}”")
        }

        private fun doubt(id: Identity, why: String) { songs = listOf(id.copy(clues = listOf(Clue(Clue.Kind.TAG, 0.35, why)))) }

        /** How fast the video plays the song that was found in it, as against the original. */
        private var speed = 1.0
        /** What the song is called in the version that plays, when that's another than the one it's said to be. */
        private var title: String? = null

        private suspend fun verdict(id: Identity, print: SoundMatch.Print, whole: Boolean): SoundMatch.Verdict {
            suspend fun hear(song: Identity, all: Boolean): SoundMatch.Match? = attempt { hearSong(song, all) }.getOrNull()?.takeIf { it.size > 8 * ClipAudio.RATE }
                ?.let { SoundMatch.compare(print, SoundMatch.Song(SoundMatch.print(it))) }
            // Thirty seconds of it first: that's there in a moment. They may just not be the ones the video plays.
            // A song is out slowed and sped up as well, and all of them match, at some speed: the one that plays is the one that does at its own.
            val said = Ranking.versionOf(id.title)
            val versions = if (id.previewUrl != null) listOf(id) else attempt { versionsOf(id) }.getOrNull().orEmpty().ifEmpty { listOf(id) }
                .sortedBy { Ranking.versionOf(it.title) != said }.distinctBy { it.title }.take(5)
            var matched: Pair<Identity, SoundMatch.Match>? = null
            for (v in versions) {
                val m = hear(v, false)?.takeIf { it.same } ?: continue
                val own = abs(m.speed - 1.0) < OWN_SPEED
                if (matched == null || own) matched = v to m
                if (own) break
            }
            matched?.let { (v, m) ->
                val plays = Ranking.versionOf(v.title)
                when {
                    abs(m.speed - 1.0) < OWN_SPEED -> if (plays != said) title = Ranking.baseTitle(id.title) + (plays?.let { " ($it)" } ?: "")
                    plays == null -> speed = m.speed
                    // (Faster or slower than a version that is itself: no telling which that makes it. It stays what it's said to be.)
                }
                return SoundMatch.Verdict.SAME
            }
            if (!whole) return SoundMatch.Verdict.UNSURE
            return when (hear(id, true)?.same) { true -> SoundMatch.Verdict.SAME; false -> SoundMatch.Verdict.DIFFERENT; null -> SoundMatch.Verdict.UNSURE }
        }
    }

    /** The sound of a song: the catalogues' free half minute, or all of it from where it would be played. */
    private suspend fun fetchSound(id: Identity, whole: Boolean): FloatArray? {
        val app = context ?: return null
        if (!whole) {
            val url = id.previewUrl ?: catalog(id)?.previewUrl ?: return null
            return withContext(Dispatchers.IO) { MelodyIndex.sound(app, url) }
        }
        val song = Ranking.queries(id).take(2).firstNotNullOfOrNull { q -> search(q).let { l -> l.filter { !it.isVideo } + l.filter { it.isVideo } }.firstOrNull { Ranking.exact(id, it) } } ?: return null
        if (!com.ltots.app.download.Engine.ensureReady()) return null
        // (Kept where a streamed song looks for it: playing it afterwards needs no second fetch.)
        val file = kotlinx.coroutines.withTimeoutOrNull(WHOLE_MS) {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                com.ltots.app.download.OtherSources.fetch(app, "https://www.youtube.com/watch?v=${song.videoId}", File(app.cacheDir, "stream-copies/${song.videoId}"))
            }
        } ?: return null
        return ClipLoader.decode(app, android.net.Uri.fromFile(file), maxSeconds = 8 * 60)
    }

    /** What the separator made of the clip. */
    private class Isolated(
        val music: FloatArray,
        val voice: FloatArray,
        /** Voices cover the music. */
        val voiceHeavy: Boolean,
        /** The "voice" is really an instrument playing the tune. */
        val instrument: Boolean,
    ) {
        /** The tune on its own, when there is such a thing. */
        val tune: FloatArray? get() = voice.takeIf { instrument }
    }

    private suspend fun isolate(pcm: FloatArray): Isolated? {
        if (separatorModel == null || !separatorModel.isFile) {
            set(Step.SEPARATE, StepState.FAILED, "AI separator not downloaded")
            return null
        }
        set(Step.SEPARATE, StepState.RUNNING, "Separating…", 0f)
        val stems = attempt {
            separate(separatorModel, pcm.copyOf(minOf(pcm.size, SEPARATE_SECONDS * ClipAudio.RATE))) { f -> set(Step.SEPARATE, StepState.RUNNING, null, f) }
        }.getOrElse {
            set(Step.SEPARATE, StepState.FAILED, it.message ?: "The separator failed")
            return null
        }
        currentCoroutineContext().ensureActive()
        val ratio = Dsp.rms(stems.voice) / max(1e-6, Dsp.rms(stems.music))
        // A guitar, piano, violin or sax melody often ends up in the "voice" part.
        // Then it isn't talking over the song: it *is* the song, so keep it in.
        val instrument = ratio > 0.5 && instrumentLike(stems.voice, stems.music)
        set(Step.SEPARATE, StepState.DONE, when {
            instrument -> "An instrument plays the tune — kept it in"
            ratio > 1.5 -> "Lots of talking over the music — removed it"
            ratio > 0.5 -> "Voices over the music — separated them"
            else -> "Mostly music"
        })
        return Isolated(stems.music, stems.voice, voiceHeavy = ratio > 0.5 && !instrument, instrument)
    }

    /** Shazam, at normal speed and then at the speeds edits use. */
    private suspend fun matchSound(pcm: FloatArray, stems: Isolated?, answers: Answers, beforeSpeeds: suspend () -> Boolean) {
        set(Step.MATCH, StepState.RUNNING, "Asking Shazam…")
        val raw = rawWindows(pcm).map { Listen(pcm, it, ai = false) }
        val isolated = stems?.let { s -> pickWindows(s.music, s.music, s.voice, forStem = true).take(2).map { Listen(s.music, it, ai = true) } }.orEmpty()
        // With the separated music asked for: that first, then the moments of the untouched sound
        // with the least talking over them (or the loudest, when the "voice" is an instrument).
        val plan = if (stems == null) raw else {
            val quiet = if (stems.instrument) emptyList() else pickWindows(pcm, stems.music, stems.voice, forStem = false).take(2)
            isolated + quiet.map { Listen(pcm, it, ai = false) } +
                raw.filter { r -> quiet.none { abs(it.start - r.window.start) < 6 * ClipAudio.RATE } }.take(2)
        }
        ask(plan, answers) { from, wave -> if (from > 0) set(Step.MATCH, StepState.RUNNING, "Listening to other moments…", from / plan.size.toFloat()) else set(Step.MATCH, StepState.RUNNING, "Asking Shazam about ${if (wave.size > 1) "the best ${wave.size} moments" else "it"}…") }
        val hits = answers.hits
        val songsAt = hits.groupBy { Ranking.key(it.hit.title, it.hit.artist) }
        set(Step.MATCH, if (hits.isEmpty() && answers.gaveUp) StepState.FAILED else StepState.DONE, when {
            songsAt.size >= 2 && songsAt.values.map { g -> g.map { it.atSec } }.let { ts -> ts.all { a -> ts.all { b -> a === b || a.none { x -> b.any { y -> abs(x - y) < 6 } } } } } ->
                "${songsAt.size} different songs at different moments"
            hits.isNotEmpty() -> "${songsAt.size} match(es) from ${answers.asked} listen(s)"
            answers.gaveUp -> answers.error ?: "Couldn't reach Shazam"
            else -> "No match at normal speed"
        })

        if (hits.isNotEmpty() || answers.gaveUp) {
            set(Step.SPEED, StepState.SKIPPED, if (hits.isNotEmpty()) "Not needed" else "Shazam isn't answering")
            return
        }
        // The song may be in the video's own words: looking there is quicker than asking at nine speeds.
        if (beforeSpeeds()) { set(Step.SPEED, StepState.SKIPPED, "Not needed"); return }
        // When voices cover the song, sweep the separated music; otherwise the untouched sound.
        val best = isolated.firstOrNull()?.takeIf { stems?.voiceHeavy == true } ?: raw.first()
        ask(SPEEDS.map { Listen(best.src, best.window, best.ai, it) }, answers) { from, wave ->
            set(Step.SPEED, StepState.RUNNING, wave.joinToString(", ") { "%.2f×".format(it.speed) }, from / SPEEDS.size.toFloat())
        }
        val sped = answers.hits.firstOrNull()
        set(Step.SPEED, if (sped == null && answers.gaveUp) StepState.FAILED else StepState.DONE, when {
            sped != null -> "Found it at %.2f× — the video ${if (sped.speed > 1) "speeds it up" else "slows it down"}".format(sped.speed)
            answers.gaveUp -> answers.error ?: "Couldn't reach Shazam"
            else -> "No match at other speeds either"
        })
    }

    private fun identity(h: SoundHit): Identity {
        val kind = when { h.speed != 1.0 -> Clue.Kind.SOUND_SPEED; h.ai -> Clue.Kind.SOUND_AI; else -> Clue.Kind.SOUND }
        val note = when (kind) {
            Clue.Kind.SOUND -> "Sound match (Shazam)"
            Clue.Kind.SOUND_AI -> "Sound match after AI removed the voices"
            else -> "Sound match at %.2f× speed".format(h.speed)
        }
        return Identity(
            h.hit.title, h.hit.artist, album = h.hit.album, year = h.hit.year, coverUrl = h.hit.coverUrl,
            previewUrl = h.hit.previewUrl, speed = h.speed.takeIf { it != 1.0 }, heardAt = listOf(h.atSec), isrc = h.hit.isrc,
            clues = listOf(Clue(kind, (if (kind == Clue.Kind.SOUND_SPEED) 1.7 else 2.0) * skewFactor(h.hit), note)),
        )
    }

    /** Covers played on an instrument, hummed tunes. [tuneSrc]: the clip, or its tune alone. */
    private suspend fun byMelody(clip: ClipAudio, tuneSrc: FloatArray): List<Identity> {
        currentCoroutineContext().ensureActive()
        set(Step.MELODY, StepState.RUNNING, "Listening for the tune…")
        val q = attempt { Melody.contourInBackground(loudestStretch(tuneSrc, MELODY_SECONDS)) }.getOrDefault(FloatArray(0))
        if (Melody.voiced(q) < Melody.MIN_VOICED) {
            set(Step.MELODY, StepState.DONE, "No clear tune to follow")
            return emptyList()
        }
        val named = if (context != null) attempt { MelodyIndex.hearNamed(context, listOfNotNull(clip.tag?.let { "${it.title} ${it.artist}" }, clip.label.takeIf { !it.contains("://") }).joinToString(" ")) }.getOrDefault(emptyList()) else emptyList()
        val refs = (MelodyIndex.entries() + named).distinctBy { Ranking.key(it.title, it.artist) }
        val ranked = runCatching { Melody.rank(q, refs.map { it to it.tune }) }.getOrDefault(emptyList())
        val top = ranked.firstOrNull()
        val second = ranked.getOrNull(1)
        val out = ArrayList<Identity>()
        when {
            refs.size < 3 -> {
                context?.let { com.ltots.app.prep.LibraryPrep.runMelodyCharts(it) }
                set(Step.MELODY, StepState.SKIPPED, "No tunes to compare with yet — they're being fetched now; try again in a few minutes")
            }
            top != null && top.z >= Melody.CONFIDENT -> {
                out += Identity(top.key.title, top.key.artist, clues = listOf(Clue(Clue.Kind.MELODY, 1.5, "The tune matches (played or hummed, any key)")))
                if (second != null && second.z >= Melody.CONFIDENT) out += Identity(second.key.title, second.key.artist, clues = listOf(Clue(Clue.Kind.MELODY, 0.8, "The tune is close")))
                set(Step.MELODY, StepState.DONE, "Sounds like ${top.key.title} — ${top.key.artist}")
            }
            top != null && top.z >= Melody.POSSIBLE && (second == null || top.z - second.z >= 0.4) -> {
                out += Identity(top.key.title, top.key.artist, clues = listOf(Clue(Clue.Kind.MELODY, 0.6, "The tune is similar")))
                set(Step.MELODY, StepState.DONE, "Maybe ${top.key.title} — ${top.key.artist}")
            }
            else -> set(Step.MELODY, StepState.DONE, "No song with this tune among ${refs.size}")
        }
        return out
    }

    /**
     * Whisper writes down the sung words; YouTube Music is searched for them, and LRCLIB for songs
     * named after one of the lines (its search knows names, not words), whose lyrics then have to
     * contain what was heard.
     */
    private suspend fun byLyrics(pcm: FloatArray): List<Identity> {
        if (lyricsModel == null || !lyricsModel.isFile) {
            set(Step.LYRICS, StepState.FAILED, "AI lyrics listener not downloaded")
            return emptyList()
        }
        set(Step.LYRICS, StepState.RUNNING, "Listening…")
        val heard = attempt { hearWords(pcm) }.getOrNull()
        currentCoroutineContext().ensureActive()
        if (heard == null) {
            set(Step.LYRICS, StepState.DONE, "Couldn't make out any sung words")
            return emptyList()
        }
        set(Step.LYRICS, StepState.RUNNING, "Heard: “${heard.text.take(80)}”")
        val phrase = Lyricist.searchPhrase(heard.text)
        val (songs, named) = coroutineScope {
            val yt = async(Dispatchers.IO) { phrase?.let { attempt { search(it) }.getOrNull() }.orEmpty() }
            val lrc = async(Dispatchers.IO) { namedAfterALine(heard.text) }
            yt.await() to lrc.await()
        }
        val out = ArrayList<Identity>()
        songs.filter { !it.isVideo }.ifEmpty { songs }.take(3).forEachIndexed { i, s ->
            out += Identity(
                s.title, s.artistText, album = s.album?.name, coverUrl = s.thumbUrl, ytSong = s,
                clues = listOf(Clue(Clue.Kind.LYRICS, listOf(1.3, 0.8, 0.5)[i], "Lyrics match: “${phrase!!.take(60)}”")),
            )
        }
        for ((c, shared) in named) out += Identity(
            c.title, c.artist, album = c.album.ifBlank { null },
            clues = listOf(Clue(Clue.Kind.LYRICS, 1.6 * shared, "Its lyrics have ${(shared * 100).toInt()} % of the words heard (LRCLIB)")),
        )
        set(Step.LYRICS, StepState.DONE, if (out.isEmpty()) "Heard “${heard.text.take(60)}”, but no song has those words" else "Heard “${heard.text.take(60)}”")
        return out
    }

    /** Songs LRCLIB has under one of the lines heard, with how much of [heard] is in their lyrics. */
    private suspend fun namedAfterALine(heard: String): List<Pair<Candidate, Double>> {
        val found = ArrayList<Pair<Candidate, Double>>()
        for (line in hookLines(heard)) {
            val songs = attempt { searchLyrics(line) }.getOrNull() ?: continue
            for (c in songs) {
                val words = c.plain ?: c.synced?.let { s -> Lrc.parse(s).joinToString("\n") { it.text } } ?: continue
                val shared = LyricsMatch.wordsShared(heard, LyricsDoc(null, words))
                if (shared >= 0.6) found += c to shared
            }
        }
        return found.sortedByDescending { it.second }.distinctBy { Ranking.key(it.first.title, it.first.artist) }.take(2)
    }

    /**
     * What YouTube Music has for [id], searched under one name after another until the song itself
     * turns up. When it doesn't, the song's catalogue entry fills in the cover, album and preview,
     * and says what else it's called.
     */
    private suspend fun lookUp(id: Identity): Pair<Identity, List<YtSong>> {
        val found = LinkedHashMap<String, YtSong>()
        for (q in Ranking.queries(id)) {
            attempt { search(q) }.getOrNull()?.forEach { found.putIfAbsent(it.videoId, it) }
            if (id.ytSong != null || found.values.any { Ranking.exact(id, it) }) return id to found.values.toList()
        }
        val c = attempt { catalog(id) }.getOrNull() ?: return id to found.values.toList()
        var known = id.copy(
            album = id.album ?: c.album, year = id.year ?: c.year,
            coverUrl = id.coverUrl ?: c.coverUrl, previewUrl = id.previewUrl ?: c.previewUrl, seconds = c.seconds,
        )
        val alias = id.copy(title = c.title, artist = c.artist)
        if (alias.key != id.key) {
            known = known.copy(otherName = c.title to c.artist)
            val more = attempt { search(Ranking.queries(alias).first()) }.getOrNull().orEmpty()
            more.forEach { found.putIfAbsent(it.videoId, it) }
            (more.filter { !it.isVideo } + more).firstOrNull { Ranking.exact(alias, it) }?.let { known = known.copy(ytSong = it) }
        }
        return known to found.values.toList()
    }

    private suspend fun searchSongs(q: String): List<YtSong> {
        val r = InnerTube.search(q)
        val first = r.sections.flatMap { it.items }.filterIsInstance<YtSong>()
        val songsChip = r.chips.firstOrNull { it.text.equals("Songs", true) }?.params
        val songs = songsChip?.let { p -> runCatching { InnerTube.search(q, p).sections.flatMap { it.items }.filterIsInstance<YtSong>() }.getOrNull() }.orEmpty()
        return (first + songs).distinctBy { it.videoId }
    }

    private fun listenToLyrics(pcm: FloatArray): Heard? =
        Lyricist.open(lyricsModel!!)?.use { it.listen(loudestStretch(pcm, LYRICS_SECONDS)) }

    companion object {
        const val SEG = 12
        /** How long the other sites are searched for a song. */
        private const val ELSEWHERE_MS = 45_000L
        /** This close to its own speed it is that version: the speeds of edits are further apart. */
        private const val OWN_SPEED = 0.03
        /** How long a whole song may take to come, only to be compared. */
        private const val WHOLE_MS = 30_000L

        /** Names that may well be the same song: one is the other, or has it in it ("Paparazzi", "Paparazzi (Dubstep)"). */
        internal fun alike(a: String, b: String): Boolean {
            val x = com.ltots.app.lyrics.SongMatch.norm(Ranking.baseTitle(a)).split(' ').filter { it.isNotBlank() }
            val y = com.ltots.app.lyrics.SongMatch.norm(Ranking.baseTitle(b)).split(' ').filter { it.isNotBlank() }
            return x.isNotEmpty() && y.isNotEmpty() && (x.containsAll(y) || y.containsAll(x))
        }

        /**
         * The results without those there's nothing to download for. [copies]: what was found elsewhere, by
         * song. With a song that was recognised go the ones that only have a similar name: they're other songs.
         */
        internal fun onlyDownloadable(rows: List<Suggestion>, copies: Map<String, YtSong?>, known: Map<String, Identity>): List<Suggestion> {
            val lacking = rows.filter { it.song == null }.map { it.identityKey }.toSet()
            return rows.mapNotNull { r ->
                when {
                    // (A little less sure than the very song on YouTube Music.)
                    r.song == null -> copies[r.identityKey]?.let { r.copy(song = it, confidence = r.confidence * 0.9) }
                    r.identityKey in lacking && known[r.identityKey]?.recognised == true -> null
                    else -> r
                }
            }.let { l -> if (l.any { it.part != null }) l else l.sortedByDescending { it.confidence } }
        }

        /** Listens sent to Shazam at a time. */
        private const val WAVE = 2

        /**
         * The moments of the untouched sound to send, in order: the best one with the best one far
         * from it (a video that plays two songs gets both heard at once), then the rest. At most 6.
         */
        internal fun rawWindows(pcm: FloatArray): List<Window> {
            val loud = pickWindows(pcm, null, null, forStem = false)
            val span = spanWindows(pcm.size, loud.map { it.start }, max = 4)
            val first = loud.first()
            val far = (loud.drop(1) + span).filter { abs(it.start - first.start) >= 25 * ClipAudio.RATE }
                .maxByOrNull { Dsp.rms(pcm, it.start, it.start + it.length) }
            return (listOfNotNull(first, far) + loud + span).distinctBy { it.start }.take(6)
        }

        /** Short lines among the words heard: a chorus often is the song's name. At most 4. */
        internal fun hookLines(heard: String): List<String> =
            heard.split(" / ").map { it.trim() }.filter { it.split(' ').size in 2..7 }.distinctBy { it.lowercase() }
                .sortedBy { it.split(' ').size }.take(4)

        /**
         * Whether the separator's "voice" part is really an instrument playing the tune — a
         * guitar or piano melody, a violin, a sax — rather than someone talking or singing.
         * Speech comes in syllables with gaps between words; an instrument plays on steadily and
         * swells and fades together with the rest of the music.
         */
        internal fun instrumentLike(voice: FloatArray, music: FloatArray): Boolean {
            val frame = ClipAudio.RATE / 20 // 50 ms
            val n = minOf(voice.size, music.size) / frame
            if (n < 40) return false
            val v = DoubleArray(n) { Dsp.rms(voice, it * frame, (it + 1) * frame) }
            val m = DoubleArray(n) { Dsp.rms(music, it * frame, (it + 1) * frame) }
            // Only where something is playing at all.
            val loud = (v.indices).map { v[it] + m[it] }.sorted()[(n * 0.9).toInt()]
            val live = v.indices.filter { v[it] + m[it] > 0.1 * loud }
            if (live.size < 40) return false
            val vTop = live.map { v[it] }.sorted()[(live.size * 0.9).toInt()]
            if (vTop < 1e-6) return false
            // Share of the time the "voice" keeps sounding (talking is ~55–75 %, an instrument 85 %+).
            val steady = live.count { v[it] > 0.15 * vTop } / live.size.toDouble()
            // How closely its loudness follows the music's, in log scale.
            val lv = live.map { kotlin.math.ln(v[it] + 1e-6) }
            val lm = live.map { kotlin.math.ln(m[it] + 1e-6) }
            val av = lv.average(); val am = lm.average()
            var cov = 0.0; var sv = 0.0; var sm = 0.0
            for (i in lv.indices) { val a = lv[i] - av; val b = lm[i] - am; cov += a * b; sv += a * a; sm += b * b }
            val corr = if (sv > 0 && sm > 0) cov / kotlin.math.sqrt(sv * sm) else 0.0
            return steady >= 0.9 || (steady >= 0.8 && corr >= 0.3)
        }

        /** Shazam reports how far off the speed is; a closer fit is a more believable match. */
        internal fun skewFactor(h: ShazamHit): Double =
            1.0 - minOf(0.4, (abs(h.frequencySkew) + abs(h.timeSkew)) * 4.0)
        const val SEPARATE_SECONDS = 75

        /**
         * Extra 12-second moments every ~15 s across a clip of [size] samples, skipping those
         * within 6 s of a moment already listened to ([taken], sample starts). At most [max].
         */
        internal fun spanWindows(size: Int, taken: List<Int>, max: Int = 6): List<Window> {
            val rate = ClipAudio.RATE
            val len = SEG * rate
            if (size < 30 * rate) return emptyList()
            val out = ArrayList<Window>()
            var s = 0
            while (s + len <= size) {
                if ((taken + out.map { it.start }).all { abs(it - s) >= 6 * rate }) out += Window(s, len, 0.0)
                s += 15 * rate
            }
            // Always the very end too: the second song is often the last few seconds.
            val last = size - len
            if ((taken + out.map { it.start }).all { abs(it - last) >= 6 * rate }) out += Window(last, len, 0.0)
            if (out.size <= max) return out
            // Too many: keep them evenly spread, first and last included.
            return List(max) { i -> out[(i * (out.size - 1).toDouble() / (max - 1)).toInt()] }
        }
        const val LYRICS_SECONDS = 28
        const val MELODY_SECONDS = 30

        /** The loudest [seconds] of [src] (all of it when shorter). */
        internal fun loudestStretch(src: FloatArray, seconds: Int): FloatArray {
            val len = minOf(src.size, seconds * ClipAudio.RATE)
            if (src.size <= len) return src
            var best = -1.0; var start = 0; var s = 0
            while (s + len <= src.size) {
                val sc = Dsp.rms(src, s, s + len)
                if (sc > best) { best = sc; start = s }
                s += 3 * ClipAudio.RATE
            }
            return src.copyOfRange(start, start + len)
        }
        /** Clip speed vs. the record, in the order TikTok edits are common. Shazam tolerates ±5 %. */
        val SPEEDS = listOf(1.26, 0.86, 1.17, 1.36, 0.93, 0.79, 1.08, 1.47, 0.73)

        /**
         * The best 12-second moments to fingerprint: loud music with little talking over it,
         * at least 6 s apart. Short clips are used whole.
         */
        internal fun pickWindows(src: FloatArray, music: FloatArray?, voice: FloatArray?, forStem: Boolean): List<Window> {
            val rate = ClipAudio.RATE
            val len = minOf(src.size, SEG * rate)
            if (src.size <= len + rate) return listOf(Window(0, src.size, 1.0))
            val cands = ArrayList<Window>()
            var s = 0
            while (s + len <= src.size) {
                val e = s + len
                val sc = if (music != null && voice != null && e <= minOf(music.size, voice.size)) {
                    val m = Dsp.rms(music, s, e); val v = Dsp.rms(voice, s, e)
                    if (forStem) m else m / (v + 0.3 * m + 1e-6) * m
                } else Dsp.rms(src, s, e)
                cands += Window(s, len, sc)
                s += 3 * rate
            }
            val picked = ArrayList<Window>()
            for (w in cands.sortedByDescending { it.score }) {
                if (picked.all { abs(it.start - w.start) >= 6 * rate }) picked += w
                if (picked.size == 3) break
            }
            return picked
        }
    }
}

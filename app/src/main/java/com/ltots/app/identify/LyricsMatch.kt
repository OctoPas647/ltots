package com.ltots.app.identify

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.ltots.app.lyrics.LyricLine
import com.ltots.app.lyrics.Lyrics
import com.ltots.app.lyrics.LyricsDoc
import com.ltots.app.lyrics.SongQuery
import com.ltots.app.ytm.InnerTube
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The lyrics card's AI button: works out which song is really playing — from its sound, not its
 * name — and fetches that song's lyrics, lined up with this file.
 *
 * Edits and re-uploads ("Rather Be (But it hits different)" by some channel) carry the wrong
 * name, a different length and often a different speed. Shazam recognises the record from a few
 * moments of the file and says where in the record each moment is, so the record's synced
 * lyrics can be shifted and stretched onto this version. When Shazam doesn't know it, the
 * on-device Whisper model listens for sung words and the song is looked up by them.
 *
 * All of it decodes and listens to the whole song, so it only ever runs on a tap.
 */
object LyricsMatch {
    class Failed(message: String) : Exception(message)

    /** One recognised moment: [fileSec] in this file is [songSec] in the record. */
    internal data class Moment(val fileSec: Double, val songSec: Double?, val hit: ShazamHit, val speed: Double)

    /** How this file's time maps onto the record: songSec = intercept + rate × fileSec. */
    internal data class Timing(val rate: Double, val intercept: Double)

    private const val SEG = 12
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default + com.ltots.app.CrashReport.guard("lyrics match"))
    private var job: kotlinx.coroutines.Job? = null

    /** Runs the match for the lyrics card; progress and the result show there. */
    fun start(context: Context, q: SongQuery, trackId: Long) {
        job?.cancel()
        val app = context.applicationContext
        job = scope.launch {
            Lyrics.showMatching(q.key, "Starting…")
            try {
                val doc = match(app, q, trackId) { Lyrics.showMatching(q.key, it) }
                Lyrics.saveMatched(q.key, doc)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Failed) {
                Lyrics.showMatchFailed(q.key, e.message ?: "The AI match didn't work.")
            } catch (e: Exception) {
                Lyrics.showMatchFailed(q.key, "The AI match failed: ${e.message ?: "unknown error"}")
            }
        }
    }

    /** What [tune] is doing, or did, for song [key]. */
    data class Tuning(val key: String, val running: Boolean, val message: String)

    private val _tuning = MutableStateFlow<Tuning?>(null)
    val tuning: StateFlow<Tuning?> = _tuning
    private var tuneJob: kotlinx.coroutines.Job? = null

    /** Whether [tune] can do anything for [doc] (given the speech model). */
    fun canTune(doc: LyricsDoc, trackId: Long, durationMs: Long): Boolean =
        !doc.tuned && !doc.synced.isNullOrEmpty() && trackId >= 0 && durationMs > 0 && !Lyrics.isAiMatch(doc)

    /**
     * The lyrics card's "Fine-tune timing", for synced lyrics that came from a database: the AI
     * listens to the song for how far off they are (late, early, or drifting) and corrects them.
     */
    fun tune(context: Context, key: String, trackId: Long, doc: LyricsDoc, durationMs: Long) {
        tuneJob?.cancel()
        if (!canTune(doc, trackId, durationMs) || !com.ltots.app.lyrics.AiSync.modelReady.value) return
        val app = context.applicationContext
        _tuning.value = Tuning(key, true, "AI is listening to the song to check the timing…")
        tuneJob = scope.launch {
            val done = try {
                val better = refine(app, doc, trackId, durationMs) {}
                currentCoroutineContext().ensureActive()
                when {
                    better == doc -> "The timing already fits, or too few words could be made out."
                    // Replaced meanwhile (an .lrc file, a match): the correction isn't for those.
                    Lyrics.saved(key) != doc -> "These lyrics were changed meanwhile."
                    else -> { Lyrics.saveTuned(key, better); "Timing corrected." }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't check the timing."
            }
            _tuning.value = Tuning(key, false, done)
        }
    }

    suspend fun match(context: Context, q: SongQuery, trackId: Long, onStatus: (String) -> Unit): LyricsDoc = withContext(Dispatchers.Default) {
        if (trackId < 0) throw Failed("The AI match works on songs saved on the phone.")
        onStatus("Listening to the song…")
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), trackId)
        val maxSec = ((q.durationMs / 1000).toInt() + 5).coerceIn(30, 900)
        val pcm = ClipLoader.decode(context, uri, maxSec)
        if (pcm.size < 5 * ClipAudio.RATE || Dsp.rms(pcm) < 1e-4) throw Failed("Couldn't hear the song.")

        onStatus("Recognising it from its sound…")
        val moments = recognise(pcm, onStatus)
        if (moments.isNotEmpty()) {
            val song = moments.groupBy { Ranking.key(it.hit.title, it.hit.artist) }.values
                .maxWith(compareBy<List<Moment>> { it.size }.thenBy { g -> -g.minOf { abs(it.hit.timeSkew) } })
            val hit = song.first().hit
            onStatus("It's ${hit.artist} — ${hit.title}. Getting its lyrics…")
            // The record's own length is unknown here; this file's is the best first guess.
            val doc = runCatching { Lyrics.lookup(SongQuery(q.key, hit.title, hit.artist, hit.album, q.durationMs)) }.getOrNull()
                ?: lyricsFor(q.key, hit.title, hit.artist, hit.album)
                ?: throw Failed("It's ${hit.artist} — ${hit.title}, but no lyrics database has it.")
            val fileSec = if (q.durationMs > 0) q.durationMs / 1000.0 else pcm.size / ClipAudio.RATE.toDouble()
            val lined = lineUp(doc, song, fileSec, hit)
            return@withContext refine(context, lined, trackId, q.durationMs, onStatus)
        }

        // Not a known record: listen for the words instead.
        val whisper = AiModels.file(AiModels.Model.LYRICS).takeIf { AiModels.isInstalled(AiModels.Model.LYRICS) }
            ?: throw Failed("Shazam didn't recognise it. Download the AI lyrics listener on the Get tab to find songs by their words too.")
        onStatus("AI: listening for the words…")
        val heard = Lyricist.open(whisper)?.use { it.listen(loudest(pcm, 28)) }
            ?: throw Failed("Couldn't recognise it or make out any words.")
        val phrase = Lyricist.searchPhrase(heard.text) ?: throw Failed("Heard only “${heard.text.take(40)}” — not enough to find the song.")
        onStatus("Heard “${phrase.take(50)}” — looking it up…")
        // Several songs can share a phrase: the one whose lyrics hold most of what was heard.
        val found = runCatching { searchSongs(phrase) }.getOrNull().orEmpty().take(5).mapNotNull { s ->
            runCatching { lyricsFor(q.key, s.title, s.artistText, s.album?.name) }.getOrNull()?.let { d -> Triple(s, d, wordsShared(heard.text, d)) }
        }.maxByOrNull { it.third }?.takeIf { it.third >= 0.3 } ?: throw Failed("Heard “${phrase.take(50)}”, but no song's lyrics have those words.")
        val (song, doc) = found
        // No timing from the words alone: keep the record's timing only if the lengths agree.
        val sameLength = song.durationSec?.let { abs(it - q.durationMs / 1000.0) <= 4 } == true
        doc.copy(
            synced = doc.synced.takeIf { sameLength },
            plain = doc.plain ?: doc.synced?.joinToString("\n") { it.text },
            matchedAs = "${song.artistText} — ${song.title}",
            note = "AI matched it by the words it heard",
        )
    }

    /** How many of the words heard (3 letters or more) are in [doc]'s lyrics, 0..1. */
    internal fun wordsShared(heard: String, doc: LyricsDoc): Double {
        fun words(s: String) = com.ltots.app.lyrics.SongMatch.norm(s).split(' ').filter { it.length >= 3 }
        val text = doc.synced?.joinToString(" ") { it.text } ?: doc.plain.orEmpty()
        val known = words(text).toSet()
        val said = words(heard)
        return if (said.isEmpty() || known.isEmpty()) 0.0 else said.count { it in known }.toDouble() / said.size
    }

    /**
     * Fingerprints two moments of the song; once it's known, four more, which say where in the
     * record each moment is. If none is known, tries the speeds edits use, two at a time.
     */
    private suspend fun recognise(pcm: FloatArray, onStatus: (String) -> Unit): List<Moment> {
        val rate = ClipAudio.RATE
        val len = minOf(pcm.size, SEG * rate)
        val starts = listOf(0.28, 0.6, 0.12, 0.44, 0.76, 0.9).map { ((pcm.size - len) * it).toInt() }.distinct()
        val first = ask(pcm, starts.take(2).map { it to 1.0 })
        val rest = ask(pcm, starts.drop(2).map { it to 1.0 })
        if (first.isNotEmpty() || rest.isNotEmpty()) return first + rest
        val middle = starts[starts.size / 2]
        for (batch in Identifier.SPEEDS.chunked(2)) {
            onStatus("Trying sped-up & slowed versions… ${batch.joinToString(", ") { "%.2f×".format(it) }}")
            val found = ask(pcm, batch.map { middle to it })
            if (found.isNotEmpty()) {
                val sp = found.first().speed
                return found + ask(pcm, starts.filter { it != middle }.map { it to sp })
            }
        }
        return emptyList()
    }

    /** [Shazam.ask] paces these. One that fails is only a moment less; a busy Shazam ends the match. */
    private suspend fun ask(pcm: FloatArray, what: List<Pair<Int, Double>>): List<Moment> = coroutineScope {
        what.map { (start, speed) ->
            async(Dispatchers.Default) {
                val seg = pcm.copyOfRange(start, minOf(pcm.size, start + SEG * ClipAudio.RATE))
                val audio = if (speed == 1.0) seg else Dsp.resample(seg, speed)
                val clipped = if (audio.size > SEG * ClipAudio.RATE) audio.copyOf(SEG * ClipAudio.RATE) else audio
                try {
                    Shazam.ask(ShazamSignature.from(ClipLoader.normalize(clipped)))
                        ?.let { Moment(start / ClipAudio.RATE.toDouble(), it.offsetSec, it, speed) }
                } catch (e: Shazam.Busy) {
                    throw Failed(e.message ?: "Shazam is busy. Try again in a minute.")
                } catch (e: java.io.IOException) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
    }

    private suspend fun lyricsFor(key: String, title: String, artist: String, album: String?): LyricsDoc? =
        // No length: the record's length isn't this file's, so the name and artist decide.
        Lyrics.lookup(SongQuery(key, title, artist, album, 0L))

    /** Shifts and stretches the record's synced lyrics onto this file. */
    private fun lineUp(doc: LyricsDoc, moments: List<Moment>, fileSec: Double, hit: ShazamHit): LyricsDoc {
        val asWhat = "${hit.artist} — ${hit.title}"
        val t = timing(moments)
        val synced = doc.synced
        if (synced == null || t == null) {
            return doc.copy(matchedAs = asWhat, note = "AI recognised the song from its sound")
        }
        val mapped = mapLines(synced, wholeSong(snapToNormalSpeed(t, moments), doc.recordSec, fileSec), fileSec)
        val speedNote = if (abs(t.rate - 1) > 0.02) " · this version plays at %.2f×".format(t.rate) else ""
        return doc.copy(
            synced = mapped.takeIf { it.size >= 2 },
            plain = doc.plain ?: synced.joinToString("\n") { it.text },
            matchedAs = asWhat,
            note = "AI recognised the song and lined the lyrics up$speedNote",
        )
    }

    /**
     * The file→record timing from the recognised moments: a straight line through them when
     * there are several, else the one moment and the speed it was found at.
     */
    internal fun timing(moments: List<Moment>): Timing? {
        val pts = moments.mapNotNull { m -> m.songSec?.let { m.fileSec to it } }.distinctBy { it.first }
        if (pts.isEmpty()) return null
        val fallback = moments.first { it.songSec != null }.speed
        if (pts.size >= 2) {
            val mx = pts.map { it.first }.average(); val my = pts.map { it.second }.average()
            val sxx = pts.sumOf { (it.first - mx) * (it.first - mx) }
            if (sxx > 1e-6) {
                val slope = pts.sumOf { (it.first - mx) * (it.second - my) } / sxx
                // Several moments that don't sit on one line: an edit with cuts. Trust the speed.
                if (slope in 0.6..1.7) {
                    val worst = pts.maxOf { abs(my + slope * (it.first - mx) - it.second) }
                    if (worst < 1.5) return Timing(slope, my - slope * mx)
                }
            }
        }
        // Median moment, at the speed it was recognised at.
        val (fx, sy) = pts.sortedBy { it.second - fallback * it.first }[pts.size / 2]
        return Timing(fallback, sy - fallback * fx)
    }

    /**
     * A file at the record's own speed runs at exactly 1×: a fitted slope of 0.99 or 1.01 is only
     * measuring noise, and stretching the lyrics by it makes them drift further off as the song
     * goes on (a second or more by the end). So a slope within 3 % of 1 becomes exactly 1, with
     * the offset the moments agree on most (their median).
     */
    internal fun snapToNormalSpeed(t: Timing, moments: List<Moment>): Timing {
        if (abs(t.rate - 1.0) > 0.03) return t
        val offsets = moments.mapNotNull { m -> m.songSec?.let { it - m.fileSec } }.sorted()
        if (offsets.isEmpty()) return Timing(1.0, t.intercept)
        return Timing(1.0, offsets[offsets.size / 2])
    }

    /**
     * Shazam's moments are measured against Shazam's own copy of the record, which can start a
     * little earlier or later than the copy the lyrics were timed to (a different release, more
     * silence before the music) — that's what made AI lyrics run slightly late. When this file
     * is the whole song (its length, at the found speed, matches the lyrics' record), its start
     * is the record's start: the lyrics' own timeline is used, stretched to the file.
     */
    internal fun wholeSong(t: Timing, recordSec: Double?, fileSec: Double): Timing {
        if (recordSec == null || recordSec <= 0 || fileSec <= 0) return t
        // At normal speed the lengths don't say anything about speed (a longer outro or a bit of
        // silence would otherwise stretch every line and the lyrics drift): the rate stays 1, and
        // the start is the record's only when the file is the same length (the whole song).
        if (abs(t.rate - 1.0) <= 0.03) {
            val sameLength = abs(recordSec - fileSec) <= 2.0
            return Timing(1.0, if (sameLength && abs(t.intercept) <= 6.0) 0.0 else t.intercept)
        }
        val rate = recordSec / fileSec
        val sameSpeed = abs(rate - t.rate) <= 0.03 * t.rate
        val startsTogether = abs(t.intercept) <= 6.0
        return if (sameSpeed && startsTogether) Timing(rate, 0.0) else t
    }

    /**
     * With the on-device speech model there, the AI checks its own timing: it listens for the
     * words and, if the lines it hears are consistently earlier or later than placed, moves them
     * all by that much (edits whose start was cut can't use [wholeSong]).
     */
    private suspend fun refine(context: Context, doc: LyricsDoc, trackId: Long, durationMs: Long, onStatus: (String) -> Unit): LyricsDoc {
        val synced = doc.synced ?: return doc
        if (!com.ltots.app.lyrics.AiSync.modelReady.value || durationMs <= 0) return doc
        onStatus("Checking the timing by listening for the words…")
        val texts = synced.filter { it.text.isNotBlank() }
        val heard = runCatching { com.ltots.app.lyrics.AiSync.hear(context, trackId, texts.joinToString("\n") { it.text }, durationMs) }.getOrNull() ?: return doc
        val placed = texts.map { it.timeMs }
        val heardTimes = heard.lines.map { it.timeMs }
        // Lyrics that run slower or faster than the song (they drift): straighten them out.
        driftFrom(placed, heardTimes, heard.anchors)?.let { (slope, offset) ->
            return doc.copy(synced = synced.map { LyricLine((it.timeMs * slope + offset).toLong().coerceAtLeast(0L), it.text) })
        }
        val shift = shiftFrom(placed, heardTimes, heard.anchors) ?: return doc
        if (abs(shift) < 150) return doc
        return doc.copy(synced = synced.map { LyricLine((it.timeMs + shift).coerceAtLeast(0L), it.text) })
    }

    /**
     * When the heard lines get steadily further from the placed ones through the song (the
     * lyrics run at the wrong speed), the straight line placed → heard: (slope, offset in ms).
     * Theil–Sen (the median of the slopes between pairs of lines), so a few misheard lines don't
     * bend it. Null when there's no real drift, too few lines, or they don't agree.
     */
    internal fun driftFrom(placed: List<Long>, heard: List<Long>, anchors: List<Int>): Pair<Double, Double>? {
        val pts = anchors.filter { it < placed.size && it < heard.size }.map { placed[it].toDouble() to heard[it].toDouble() }
        if (pts.size < 8) return null
        val span = pts.maxOf { it.first } - pts.minOf { it.first }
        if (span < 60_000) return null // under a minute: a drift can't be told from noise
        val slopes = ArrayList<Double>()
        for (a in pts.indices) for (b in a + 1 until pts.size) {
            val dx = pts[b].first - pts[a].first
            if (dx > 15_000) slopes += (pts[b].second - pts[a].second) / dx
        }
        if (slopes.size < 10) return null
        slopes.sort()
        val slope = slopes[slopes.size / 2]
        if (slope !in 0.9..1.1) return null
        val offsets = pts.map { it.second - slope * it.first }.sorted()
        val offset = offsets[offsets.size / 2]
        // Worth it only if it changes the end of the song by over half a second.
        if (abs((slope - 1.0) * pts.maxOf { it.first }) < 500) return null
        // Most lines must sit on that line (within 0.7 s).
        val agree = pts.count { abs(slope * it.first + offset - it.second) <= 700 }
        return if (agree >= 0.6 * pts.size) slope to offset else null
    }

    /**
     * How far the placed lines are from where they were heard: the median difference over the
     * heard lines, if there are enough of them and they agree (else null — no change).
     */
    internal fun shiftFrom(placed: List<Long>, heard: List<Long>, anchors: List<Int>): Long? {
        val diffs = anchors.filter { it < placed.size && it < heard.size }.map { heard[it] - placed[it] }.sorted()
        if (diffs.size < 5) return null
        val median = diffs[diffs.size / 2]
        // Most heard lines must agree on it (within 0.7 s), not just half of them.
        val agree = diffs.count { abs(it - median) <= 700 }
        return if (agree >= 5 && agree >= 0.6 * diffs.size && abs(median) <= 5000) median else null
    }

    /** Record line times → this file's times; lines cut from this version are dropped. */
    internal fun mapLines(lines: List<LyricLine>, t: Timing, fileSec: Double): List<LyricLine> =
        lines.mapNotNull { l ->
            val sec = (l.timeMs / 1000.0 - t.intercept) / t.rate
            when {
                sec < -1.0 || sec > fileSec + 0.5 -> null
                else -> LyricLine((sec.coerceAtLeast(0.0) * 1000).toLong(), l.text)
            }
        }

    private fun loudest(pcm: FloatArray, seconds: Int): FloatArray {
        val len = minOf(pcm.size, seconds * ClipAudio.RATE)
        var best = -1.0; var start = 0; var s = 0
        while (s + len <= pcm.size) {
            val sc = Dsp.rms(pcm, s, s + len)
            if (sc > best) { best = sc; start = s }
            s += 3 * ClipAudio.RATE
        }
        return pcm.copyOfRange(start, start + len)
    }

    private suspend fun searchSongs(q: String): List<YtSong> {
        val r = InnerTube.search(q)
        val songsChip = r.chips.firstOrNull { it.text.equals("Songs", true) }?.params
        val songs = songsChip?.let { p -> runCatching { InnerTube.search(q, p).sections.flatMap { it.items }.filterIsInstance<YtSong>() }.getOrNull() }.orEmpty()
        val first = r.sections.flatMap { it.items }.filterIsInstance<YtSong>()
        return (songs + first).filter { !it.isVideo }.ifEmpty { songs + first }
    }
}

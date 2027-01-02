package com.ltots.app.identify

import com.ltots.app.lyrics.SongMatch
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.exp

/** One piece of evidence that the clip is a certain song. */
data class Clue(val kind: Kind, val weight: Double, val note: String) {
    /** SOUND_SAME: the song's own sound was found in the clip, here on the phone. */
    enum class Kind { TAG, SOUND, SOUND_AI, SOUND_SPEED, SOUND_SAME, LYRICS, MELODY }
}

/** A song the clip might be, with everything that points to it. */
data class Identity(
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: String? = null,
    val coverUrl: String? = null,
    val previewUrl: String? = null,
    /** How fast the video plays the song, when it isn't 1× (e.g. 1.26 for a sped-up edit). */
    val speed: Double? = null,
    val clues: List<Clue> = emptyList(),
    /** Already-known YouTube Music song (lyrics search finds songs directly). */
    val ytSong: YtSong? = null,
    /** Where in the clip its sound was recognised (seconds), for clips with several songs. */
    val heardAt: List<Double> = emptyList(),
    /** The recording's international code, when Shazam says it: finds it in any catalogue. */
    val isrc: String? = null,
    /** How long the song is, and its other name (title, artist), as the catalogue says. */
    val seconds: Int? = null,
    val otherName: Pair<String, String>? = null,
) {
    /** Recognised by its sound: this is the song, whether YouTube Music has it or not. */
    val recognised: Boolean get() = clues.any { it.kind == Clue.Kind.SOUND || it.kind == Clue.Kind.SOUND_AI || it.kind == Clue.Kind.SOUND_SPEED || it.kind == Clue.Kind.SOUND_SAME }
    val key: String get() = Ranking.key(title, artist)
    val score: Double get() = Ranking.score(clues)
}

/** A row on the results page. */
data class Suggestion(
    val title: String,
    val artist: String,
    val album: String?,
    val coverUrl: String?,
    /**
     * The song, ready to download: on YouTube Music, or a copy of it elsewhere (OtherSources.downloadable).
     * Null only while that's being looked for: what can't be downloaded isn't shown.
     */
    val song: YtSong?,
    /** 0..1 */
    val confidence: Double,
    val reasons: List<String>,
    /** "Original", "Sped up", "Remix"… when it differs from the main match. */
    val version: String? = null,
    val previewUrl: String? = null,
    val identityKey: String,
    /** Which song of the clip this is (1, 2, …) when the clip plays more than one; else null. */
    val part: Int? = null,
    /** Where in the clip that song plays (seconds), for the "at 0:45" label. */
    val heardAt: List<Double> = emptyList(),
)

object Ranking {
    fun key(title: String, artist: String): String =
        SongMatch.norm(baseTitle(title)) + "|" + SongMatch.norm(SongMatch.mainArtist(artist))

    private val versionWords = Regex(
        """\s*[(\[-]\s*[^)\]]*\b(sped\s*up|speed\s*up|slowed|reverb|nightcore|remix|edit|version|live|acoustic|instrumental|cover|tiktok|extended|radio|remaster(ed)?|mix|8d|bass\s*boosted)\b[^)\]]*[)\]]?""",
        RegexOption.IGNORE_CASE,
    )

    /** Song name without version notes: "Song (Sped Up)" → "Song". */
    fun baseTitle(t: String): String = SongMatch.cleanTitle(t).replace(versionWords, "").trim().ifBlank { SongMatch.cleanTitle(t) }

    /** What kind of version a title names, if any. */
    fun versionOf(title: String): String? {
        val t = title.lowercase()
        return when {
            Regex("""sped\s*up|speed\s*up|nightcore""").containsMatchIn(t) -> "Sped up"
            Regex("""slowed""").containsMatchIn(t) -> "Slowed"
            "remix" in t || Regex("""\bmix\b""").containsMatchIn(t) -> "Remix"
            Regex("""\blive\b""").containsMatchIn(t) -> "Live"
            "acoustic" in t -> "Acoustic"
            "instrumental" in t -> "Instrumental"
            Regex("""\bcover\b""").containsMatchIn(t) -> "Cover"
            Regex("""\bedit\b""").containsMatchIn(t) -> "Edit"
            else -> null
        }
    }

    /** Strongest clue counts fully, each further one a little less (they aren't independent). */
    fun score(clues: List<Clue>): Double {
        var s = 0.0
        var f = 1.0
        for (c in clues.sortedByDescending { it.weight }) { s += c.weight * f; f *= 0.6 }
        return s
    }

    /** Score → 0..1. One sound match ≈ 63 %, a music tag ≈ 78 %, both ≈ 93 %. */
    fun confidence(score: Double): Double = 1 - exp(-score / 2.0)

    /** Puts clues about the same song together. */
    fun merge(identities: List<Identity>): List<Identity> {
        val out = LinkedHashMap<String, Identity>()
        for (i in identities) {
            val k = i.key
            val prev = out[k]
            out[k] = if (prev == null) i else prev.copy(
                album = prev.album ?: i.album,
                year = prev.year ?: i.year,
                coverUrl = prev.coverUrl ?: i.coverUrl,
                previewUrl = prev.previewUrl ?: i.previewUrl,
                speed = prev.speed ?: i.speed,
                ytSong = prev.ytSong ?: i.ytSong,
                isrc = prev.isrc ?: i.isrc,
                clues = prev.clues + i.clues,
                heardAt = (prev.heardAt + i.heardAt).distinct().sorted(),
            )
        }
        return out.values.sortedByDescending { it.score }
    }

    /**
     * How well a YouTube Music song fits the identity: name and main artist must agree.
     * 0 = not this song.
     */
    fun fit(id: Identity, s: YtSong): Double {
        val ts = maxOf(SongMatch.similarity(baseTitle(id.title), baseTitle(s.title)), SongMatch.similarity(id.title, s.title))
        if (ts < 0.6) return 0.0
        val artists = s.artists.map { it.name } + s.artistText
        val asim = artists.maxOfOrNull { maxOf(SongMatch.similarity(SongMatch.mainArtist(id.artist), it), SongMatch.similarity(id.artist, it)) } ?: 0.0
        // Shazam often lists "A & B" where YouTube has "A, B"; the main artist is enough.
        // Uploads by other channels name the artist in the title instead: "Song (Artist) - …".
        val inTitle = SongMatch.norm(s.title).contains(SongMatch.norm(SongMatch.mainArtist(id.artist)).ifBlank { "\u0000" })
        val asimEff = if (asim < 0.5 && inTitle) 0.75 else asim
        if (asimEff < 0.5) return 0.0
        val official = if (s.isVideo) 0.0 else 0.1
        return ts * 0.55 + asimEff * 0.35 + official
    }

    /**
     * Whether [s] is really this song: a song that only [fit]s may be another one by the same
     * artist ("Love Story" for "Love"), which matters for a release YouTube Music doesn't have yet.
     */
    fun exact(id: Identity, s: YtSong): Boolean {
        if (fit(id, s) <= 0.0) return false
        val want = baseTitle(id.title)
        if (SongMatch.titleMatch(want, baseTitle(s.title)) >= 0.9) return true
        val name = SongMatch.norm(SongMatch.baseTitle(id.title))
        if (name.isEmpty()) return false
        // Uploads: "Artist - Song", "Song (Artist) - Background Music".
        return name == SongMatch.norm(SongMatch.baseTitle(s.title)) ||
            s.title.split(titleParts).any { SongMatch.norm(it) == name }
    }

    private val titleParts = Regex("""[()\[\]|:]|\s[-–—]\s""")

    /** What to search YouTube Music for, best first: a brand-new song often answers to only one of these. */
    fun queries(id: Identity): List<String> {
        val title = baseTitle(id.title)
        val artist = SongMatch.mainArtist(id.artist)
        return listOf(
            "$title ${id.artist}",
            "$artist $title",
            "$title $artist",
            "$artist ${SongMatch.baseTitle(id.title)}",
        ).map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    }

    /**
     * Turns identities plus what YouTube Music found for each into the ranked list.
     * [found] maps an identity key to YouTube Music search results for it. A song recognised by
     * its sound always gets its row, under its own name and cover, also when YouTube Music
     * doesn't have it (yet).
     */
    fun suggestions(identities: List<Identity>, found: Map<String, List<YtSong>>, maxRows: Int = 12): List<Suggestion> {
        val parts = parts(identities)
        val rows = ArrayList<Suggestion>()
        val seen = HashSet<String>()
        for (id in identities) {
            val conf = confidence(id.score)
            val reasons = id.clues.sortedByDescending { it.weight }.map { it.note }.distinct()
            val results = found[id.key].orEmpty()
            val ranked = results.map { it to fit(id, it) }.filter { it.second > 0 }.sortedByDescending { it.second }
            val wantVersion = speedVersion(id.speed) ?: versionOf(id.title)
            // The main row: the version the clip actually plays, when YouTube Music has it; else the original.
            val fits = if (id.recognised) ranked.filter { exact(id, it.first) } else ranked
            val main = id.ytSong
                ?: fits.firstOrNull { versionOf(it.first.title) == wantVersion && !it.first.isVideo }?.first
                ?: fits.firstOrNull { versionOf(it.first.title) == wantVersion }?.first
                ?: fits.firstOrNull { versionOf(it.first.title) == null && !it.first.isVideo }?.first
                ?: fits.firstOrNull()?.first
            if (main == null || seen.add(main.videoId)) {
                rows += Suggestion(
                    title = main?.title ?: id.title,
                    artist = main?.artistText?.ifBlank { null } ?: id.artist,
                    album = main?.album?.name ?: id.album,
                    coverUrl = main?.thumbUrl ?: id.coverUrl,
                    song = main,
                    confidence = conf,
                    reasons = reasons,
                    version = versionOf(main?.title ?: id.title),
                    previewUrl = id.previewUrl,
                    identityKey = id.key,
                    part = parts[id.key],
                    heardAt = id.heardAt,
                )
            }
            // Other versions of the same song: original vs. sped up, remixes, the music video.
            var alts = 0
            for ((s, _) in ranked) {
                if (alts >= 3) break
                if (!seen.add(s.videoId)) continue
                val v = versionOf(s.title)
                val factor = when {
                    main == null -> 0.4 // only a similar name
                    v == wantVersion -> 0.85
                    v == null && !s.isVideo -> 0.75 // the original of a sped-up edit
                    v == null -> 0.55 // music video
                    else -> 0.45
                }
                rows += Suggestion(
                    title = s.title, artist = s.artistText.ifBlank { id.artist }, album = s.album?.name,
                    coverUrl = s.thumbUrl ?: id.coverUrl, song = s, confidence = conf * factor,
                    reasons = listOf(when {
                        main == null -> "Similar name on YouTube Music"
                        s.isVideo -> "Music video of this song"
                        else -> "Another version of this song"
                    }),
                    version = v ?: if (s.isVideo) "Video" else "Original".takeIf { main != null },
                    identityKey = id.key,
                )
                alts++
            }
        }
        if (parts.size < 2) return rows.sortedByDescending { it.confidence }.take(maxRows)
        // Several songs in the clip: each one's best row first, in the order they play, then
        // their other versions, then everything else.
        val mains = rows.filter { it.part != null }.sortedBy { it.part }
        val rest = rows.filter { it.part == null }.sortedWith(compareBy<Suggestion> { parts[it.identityKey] ?: Int.MAX_VALUE }.thenByDescending { it.confidence })
        return (mains + rest).take(maxRows.coerceAtLeast(mains.size))
    }

    /**
     * Songs heard at different moments of the clip — a video that plays one song and then
     * another. Key → 1, 2, … in the order they play. Empty unless there are at least two that
     * were each recognised at moments where the other wasn't.
     */
    fun parts(identities: List<Identity>): Map<String, Int> {
        val heard = identities.filter { it.heardAt.isNotEmpty() && confidence(it.score) >= 0.45 }
        if (heard.size < 2) return emptyMap()
        // Keep songs whose moments don't overlap one already kept (a mix-up Shazam made on the same
        // moment is not a second song).
        val kept = ArrayList<Identity>()
        for (id in heard.sortedByDescending { it.score }) {
            if (kept.none { k -> k.heardAt.any { a -> id.heardAt.any { b -> abs(a - b) < 6 } } }) kept += id
            if (kept.size == 4) break
        }
        if (kept.size < 2) return emptyMap()
        return kept.sortedBy { it.heardAt.first() }.mapIndexed { i, id -> id.key to i + 1 }.toMap()
    }

    /** A clip played this fast is a sped-up / slowed edit. */
    fun speedVersion(speed: Double?): String? = when {
        speed == null || abs(speed - 1.0) < 0.06 -> null
        speed > 1 -> "Sped up"
        else -> "Slowed"
    }
}

/**
 * The open iTunes and Deezer catalogues, which have a new release the day it's out: the cover,
 * album and preview of a song YouTube Music doesn't know, and the name it goes by there. Only the
 * song's name and artist (or its ISRC) are sent.
 */
object SongCatalog {
    data class Entry(val title: String, val artist: String, val album: String?, val coverUrl: String?, val previewUrl: String?, val year: String?, val seconds: Int? = null)

    /** The song, or null when neither has it. Never throws for lack of network. */
    suspend fun find(id: Identity): Entry? = withContext(Dispatchers.IO) {
        val country = Shazam.region().second
        val term = "${SongMatch.mainArtist(id.artist)} ${Ranking.baseTitle(id.title)}"
        id.isrc?.let { code -> attempt { deezer(JSONObject(get("https://api.deezer.com/track/isrc:${enc(code)}"))) } }
            ?: attempt { best(id, itunes(JSONObject(get("https://itunes.apple.com/search?term=${enc(term)}&entity=song&limit=8&country=$country")))) }
            ?: attempt {
                val r = JSONObject(get("https://api.deezer.com/search?limit=8&q=${enc(term)}")).optJSONArray("data")
                best(id, (0 until (r?.length() ?: 0)).mapNotNull { deezer(r!!.getJSONObject(it)) })
            }
    }

    /** The song and its other versions (slowed, sped up, instrumental…) by the same artist, those with a preview. */
    suspend fun versions(id: Identity): List<Entry> = withContext(Dispatchers.IO) {
        val term = "${SongMatch.mainArtist(id.artist)} ${Ranking.baseTitle(id.title)}"
        currentCoroutineContext().ensureActive()
        sameSong(id, runCatching { itunes(JSONObject(get("https://itunes.apple.com/search?term=${enc(term)}&entity=song&limit=20&country=${Shazam.region().second}"))) }.getOrDefault(emptyList()))
            .ifEmpty { listOfNotNull(find(id)).filter { it.previewUrl != null } }
    }

    internal fun sameSong(id: Identity, found: List<Entry>): List<Entry> = found.filter {
        it.previewUrl != null && SongMatch.titleMatch(Ranking.baseTitle(id.title), Ranking.baseTitle(it.title)) >= 0.9 && SongMatch.artistMatch(id.artist, it.artist) >= 0.8
    }

    private suspend fun attempt(block: () -> Entry?): Entry? {
        currentCoroutineContext().ensureActive()
        return runCatching(block).getOrNull()
    }

    /** The same song by the same artist, or nothing. */
    internal fun best(id: Identity, found: List<Entry>): Entry? = found.firstOrNull {
        SongMatch.titleMatch(Ranking.baseTitle(id.title), Ranking.baseTitle(it.title)) >= 0.9 && SongMatch.artistMatch(id.artist, it.artist) >= 0.8
    }

    internal fun itunes(o: JSONObject): List<Entry> {
        val r = o.optJSONArray("results") ?: return emptyList()
        return (0 until r.length()).mapNotNull { r.optJSONObject(it) }.filter { it.optString("trackName").isNotBlank() }.map {
            Entry(
                it.optString("trackName"), it.optString("artistName"), it.optString("collectionName").ifBlank { null },
                it.optString("artworkUrl100").ifBlank { null }?.replace("100x100", "600x600"),
                it.optString("previewUrl").ifBlank { null }, it.optString("releaseDate").take(4).ifBlank { null },
                (it.optLong("trackTimeMillis") / 1000).toInt().takeIf { s -> s > 0 },
            )
        }
    }

    internal fun deezer(o: JSONObject): Entry? {
        val title = o.optString("title").ifBlank { return null } // an error has none
        val album = o.optJSONObject("album")
        return Entry(
            title, o.optJSONObject("artist")?.optString("name").orEmpty(), album?.optString("title")?.ifBlank { null },
            album?.optString("cover_big")?.ifBlank { null }, o.optString("preview").ifBlank { null }, o.optString("release_date").take(4).ifBlank { null },
            o.optInt("duration").takeIf { it > 0 },
        )
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 6_000; readTimeout = 8_000 }
        try { return c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }
}

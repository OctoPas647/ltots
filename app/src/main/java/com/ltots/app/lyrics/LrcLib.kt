package com.ltots.app.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * LRCLIB (lrclib.net): a free, open lyrics database with time-synced lyrics. No account or key.
 * Only the song's name, artist, album and length are sent.
 *
 * Every call waits for the network on [Dispatchers.IO], whoever makes it, and can be cancelled
 * between requests and while waiting for a busy service.
 */
class LrcLib(private val base: String = "https://lrclib.net/api", private val busyWaitMs: Long = 1_200) {
    class NetworkError(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** One retry when the service says it's busy. */
    private suspend fun fetch(url: String): String? = try {
        request(url)
    } catch (e: Busy) {
        delay(busyWaitMs)
        try { request(url) } catch (e2: Busy) { throw NetworkError(e2.message ?: "busy") }
    }

    private suspend fun request(url: String): String? = withContext(Dispatchers.IO) { fetchOnce(url) }

    private class Busy(msg: String) : Exception(msg)

    private fun fetchOnce(url: String): String? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "LToTS/1.0 (https://github.com/OctoPas647/ltots)")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = c.responseCode
            if (code == 404) return null
            if (code == 503 || code == 429) throw Busy("LRCLIB is busy ($code)")
            if (code !in 200..299) throw NetworkError("LRCLIB answered $code (${url.substringAfter("/api/").substringBefore('?')})")
            return c.inputStream.bufferedReader().use { it.readText() }
        } catch (e: FileNotFoundException) {
            return null
        } catch (e: NetworkError) {
            throw e
        } catch (e: Busy) {
            throw e
        } catch (e: Exception) {
            throw NetworkError(e.message ?: "network error", e)
        } finally {
            c.disconnect()
        }
    }

    private fun candidate(o: JSONObject) = Candidate(
        title = o.optString("trackName"),
        artist = o.optString("artistName"),
        album = o.optString("albumName"),
        durationSec = o.optDouble("duration", 0.0),
        synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" },
        plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" },
        instrumental = o.optBoolean("instrumental"),
    )

    /** Exact lookup by name, artist and length. */
    suspend fun get(artist: String, title: String, album: String?, durationSec: Long?): Candidate? {
        val url = buildString {
            append(base).append("/get?artist_name=").append(enc(artist)).append("&track_name=").append(enc(title))
            if (!album.isNullOrBlank()) append("&album_name=").append(enc(album))
            if (durationSec != null && durationSec > 0) append("&duration=").append(durationSec)
        }
        return fetch(url)?.let { candidate(JSONObject(it)) }
    }

    /** Free search; results are checked by [SongMatch] before use. */
    suspend fun search(artist: String?, title: String): List<Candidate> {
        val url = if (artist != null) "$base/search?track_name=${enc(title)}&artist_name=${enc(artist)}"
        else "$base/search?q=${enc(title)}"
        val body = fetch(url) ?: return emptyList()
        val arr = JSONArray(body)
        return List(arr.length()) { candidate(arr.getJSONObject(it)) }
    }

    /**
     * Finds lyrics for [q]: exact lookups first, then searches. A synced result is preferred;
     * plain lyrics are used only when no trustworthy synced version is available. [requests]: the most
     * questions to ask; the likeliest come first.
     */
    suspend fun find(q: SongQuery, requests: Int = Int.MAX_VALUE): Pair<Candidate, String>? =
        if (requests == Int.MAX_VALUE) findStrict(q) else findQuick(q, requests)

    private class Ask(val artist: String?, val title: String, val run: suspend () -> List<Candidate>)

    /**
     * The likeliest ways to ask, a few at most: exactly as the file is tagged, then a search by artist and
     * title (which finds the same song on another album too), then by the title's other reading
     * ("Artist - Song"), or the exact lookup without the album.
     */
    private suspend fun findQuick(q: SongQuery, requests: Int): Pair<Candidate, String>? {
        val secs = (q.durationMs / 1000).takeIf { it > 0 }
        val tries = SongMatch.interpretations(q)
        val named = tries.filter { it.first != null }
        val (artist, title) = named.firstOrNull() ?: tries.firstOrNull() ?: return null
        val asks = ArrayList<Ask>()
        if (artist != null) asks += Ask(artist, title) { listOfNotNull(get(artist, title, q.album, secs)) }
        asks += Ask(artist, title) { search(artist, title) }
        val other = named.drop(1).firstOrNull { it.second != title }
        if (other != null) asks += Ask(other.first, other.second) { search(other.first, other.second) }
        else if (artist != null && !q.album.isNullOrBlank()) asks += Ask(artist, title) { listOfNotNull(get(artist, title, null, secs)) }

        var reached = false
        var lastError: NetworkError? = null
        var best: Pair<Candidate, String>? = null
        for (ask in asks.take(requests)) {
            val found = try {
                ask.run().also { reached = true }
            } catch (e: NetworkError) {
                lastError = e
                continue
            }
            val c = SongMatch.best(q, ask.artist, ask.title, found.filter { LyricsQuality.ok(q, it) }) ?: continue
            val hit = c to listOfNotNull(ask.artist, ask.title).joinToString(" — ")
            if (c.synced != null) return hit
            if (best == null) best = hit
        }
        if (!reached) lastError?.let { throw it }
        return best
    }

    /**
     * For edits and re-uploads ("Rather Be (But it hits different)" by some channel): searches
     * by the song's own name alone and accepts an exact name match even when the length and
     * artist differ. The caller must not trust its timings for this file. Throws [NetworkError]
     * when it never got through at all.
     */
    suspend fun findLoose(q: SongQuery): Pair<Candidate, String>? {
        val base = SongMatch.baseTitle(q.title)
        val dash = Regex("""\s+[-–—]\s+""").split(base, limit = 2)
        val titles = LinkedHashSet<String>().apply { if (dash.size == 2) add(SongMatch.baseTitle(dash[1])); add(base) }
        val artist = q.artist?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }?.let(SongMatch::mainArtist)
        var reached = false
        var lastError: NetworkError? = null
        for (t in titles) {
            val runs = listOfNotNull(artist?.let { it to t }, (if (dash.size == 2) SongMatch.mainArtist(dash[0]) to t else null), null to t)
            for ((a, title) in runs) {
                val results = try {
                    search(a, title).also { reached = true }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NetworkError) {
                    lastError = e
                    continue
                } catch (e: Exception) {
                    continue // an answer that makes no sense
                }
                val c = SongMatch.pickLoose(q, a ?: artist, title, results) ?: continue
                return c to "${c.artist} — ${c.title}"
            }
        }
        if (!reached) lastError?.let { throw it }
        return null
    }

    private suspend fun findStrict(q: SongQuery): Pair<Candidate, String>? {
        val secs = (q.durationMs / 1000).takeIf { it > 0 }
        val tries = SongMatch.interpretations(q)
        var reached = false
        var lastError: NetworkError? = null
        var best: Pair<Candidate, String>? = null
        var bestScore = 0.0

        suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block().also { reached = true }
        } catch (e: NetworkError) {
            lastError = e; null
        }

        fun consider(c: Candidate?, artist: String?, title: String) {
            if (c == null || !LyricsQuality.ok(q, c)) return
            val score = SongMatch.score(q, artist, title, c)
            if (score <= 0.0) return
            val currentIsSynced = best?.first?.synced != null
            val candidateIsSynced = c.synced != null
            val shouldReplace = best == null ||
                (candidateIsSynced && !currentIsSynced) ||
                (candidateIsSynced == currentIsSynced && score > bestScore)
            if (shouldReplace) {
                best = c to "$artist — $title"
                bestScore = score
            }
        }

        for ((artist, title) in tries) {
            if (artist == null) continue
            val exact = attempt { get(artist, title, q.album, secs) }
            consider(exact, artist, title)
            if (exact?.synced != null) return best

            val exactWithoutAlbum = attempt { get(artist, title, null, secs) }
            consider(exactWithoutAlbum, artist, title)
            if (exactWithoutAlbum?.synced != null) return best
        }

        for ((artist, title) in tries.take(3)) {
            val results = attempt { search(artist, title) } ?: emptyList()
            val searchBest = SongMatch.best(q, artist, title, results.filter { LyricsQuality.ok(q, it) })
            consider(searchBest, artist, title)
            if (searchBest?.synced != null) return best
        }

        // Never got through at all: report it, so the song is tried again later.
        if (!reached) throw lastError ?: NetworkError("LRCLIB unreachable")
        return best
    }
}

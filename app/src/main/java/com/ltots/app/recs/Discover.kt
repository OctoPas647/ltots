package com.ltots.app.recs

import android.content.Context
import com.ltots.app.audio.AudioEngine
import com.ltots.app.data.Store
import com.ltots.app.data.attempt
import com.ltots.app.ytm.InnerTube
import com.ltots.app.ytm.YtAlbum
import com.ltots.app.ytm.YtArtist
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A radio: the endless queue YouTube Music plays after [seed]. */
data class Radio(val title: String, val subtitle: String, val thumbUrl: String?, val seed: YtSong)

/** The Home tab's "what's popular" part, for one country (or worldwide). */
data class DiscoverFeed(
    val region: String,
    val trending: List<YtSong>,
    val topSongs: List<YtSong>,
    val artists: List<YtArtist>,
    val albums: List<YtAlbum>,
    val radios: List<Radio>,
    val builtAt: Long,
)

/**
 * Popular music for the Home tab, from YouTube Music's charts and new releases: trending songs,
 * the top songs and artists of the chosen country (Home > region, worldwide by default), new
 * albums, and radios started from popular songs and from the user's favourites.
 */
object Discover {
    /** Charts change slowly: looked up again after a day, or when the page is refreshed. */
    private const val MAX_AGE_MS = Recommender.MAX_AGE_MS

    private val _feed = MutableStateFlow<DiscoverFeed?>(null)
    val feed: StateFlow<DiscoverFeed?> = _feed
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading
    private val refresh = Refresh("charts")
    /** The country the last attempt was for: another one isn't kept waiting for its failure. */
    @Volatile private var triedFor: String? = null
    private var loadedFrom: String? = null

    private fun file() = Store.userFile("discover.json")

    /** Countries to pick from, by name; "ZZ" is worldwide. */
    fun regions(): List<Pair<String, String>> =
        listOf("ZZ" to "Worldwide") + Locale.getISOCountries().map { it to Locale("", it).getDisplayCountry(Locale.ENGLISH) }.sortedBy { it.second }

    fun regionName(code: String): String = if (code == "ZZ") "Worldwide" else Locale("", code).getDisplayCountry(Locale.ENGLISH).ifBlank { code }

    /**
     * Shows what was found last at once, then looks again when that's old, for another country, or
     * [force]: once the page has been there for a moment, and to the end (see [Refresh]).
     */
    suspend fun load(context: Context, force: Boolean = false) {
        withContext(Dispatchers.IO) { showSaved() }
        val region = AudioEngine.settings.value.chartsRegion
        val f = _feed.value
        if (!force && f != null && f.region == region && System.currentTimeMillis() - f.builtAt < MAX_AGE_MS) return
        if (triedFor != region) refresh.forgetFailure()
        val app = context.applicationContext
        // (The country was changed while another one's were on their way: once more, for this one.)
        if (!refresh.run(force) { rebuild(app) } && triedFor != region) refresh.run(true) { rebuild(app) }
    }

    @Synchronized
    private fun showSaved() {
        if (loadedFrom == file().path) return
        loadedFrom = file().path
        _feed.value = runCatching { read(JSONObject(file().readText())) }.getOrNull()
    }

    /** False if there was nothing to be had. */
    private suspend fun rebuild(context: Context): Boolean {
        _loading.value = true
        val region = AudioEngine.settings.value.chartsRegion
        triedFor = region
        val file = file()
        try {
            val built = attempt { build(context, region) }.getOrNull()
            // Offline everything comes back empty: that's no reason to forget what's there, nor to
            // take it for today's answer.
            if (built == null || (built.trending.isEmpty() && built.topSongs.isEmpty() && built.artists.isEmpty() && built.albums.isEmpty())) {
                if (built != null && _feed.value?.region != region) _feed.value = built
                return false
            }
            if (file.path == file().path) _feed.value = built
            Store.writeLater(file) { write(built).toString() }
            return true
        } finally {
            _loading.value = false
        }
    }

    private suspend fun build(context: Context, region: String): DiscoverFeed = coroutineScope {
        val charts = async { attempt { InnerTube.charts(region) }.getOrDefault(emptyList()) }
        val releases = async { attempt { InnerTube.newReleases() }.getOrDefault(emptyList()) }
        val taste = async { attempt { AccountTaste.load(context) }.getOrNull() }
        val sections = charts.await()
        val artists = sections.flatMap { it.items.filterIsInstance<YtArtist>() }.distinctBy { it.browseId }.take(20)
        val songSections = sections.filter { s -> s.items.any { it is YtSong } }
        val trending = songSections.filter { it.title?.contains("trend", true) == true }.flatMap { it.items.filterIsInstance<YtSong>() }
            .distinctBy { it.videoId }.take(20)
        val top = songSections.filter { it.title?.contains("trend", true) != true }.flatMap { it.items.filterIsInstance<YtSong>() }
            .distinctBy { it.videoId }.filter { s -> trending.none { it.videoId == s.videoId } }.take(20)
        val albums = releases.await().filterIsInstance<YtAlbum>().distinctBy { it.browseId }.take(20)

        // Radios: from the user's own favourites first (liked, found with the song finder), then
        // from what's popular.
        val mine = taste.await()?.songs.orEmpty().filter { it.videoId != null }.sortedByDescending { it.weight }
            .map { YtSong(it.videoId!!, it.title, listOf(com.ltots.app.ytm.YtRef(it.artist, null))) }
        val seeds = (mine.take(6) + top.take(4) + trending.take(4)).distinctBy { com.ltots.app.download.Suggestions.key(it.title, it.artists.firstOrNull()?.name) }
            .distinctBy { it.artists.firstOrNull()?.name?.lowercase() ?: it.videoId }.take(10)
        val radios = seeds.map { s -> Radio("${s.title} Radio", s.artistText.ifBlank { "Songs like this" }, s.thumbUrl ?: "https://i.ytimg.com/vi/${s.videoId}/hqdefault.jpg", s) }
        DiscoverFeed(region, trending, top, artists, albums, radios, System.currentTimeMillis())
    }

    // ---- the last answer, kept -----------------------------------------------------------------

    private fun <T> list(a: JSONArray?, of: (JSONObject) -> T): List<T> = if (a == null) emptyList() else List(a.length()) { of(a.getJSONObject(it)) }

    internal fun write(f: DiscoverFeed): JSONObject {
        fun songs(l: List<YtSong>) = JSONArray(l.map { Recommender.songJson(it) })
        return JSONObject().put("at", f.builtAt).put("region", f.region).put("trending", songs(f.trending)).put("top", songs(f.topSongs))
            .put("artists", JSONArray(f.artists.map { JSONObject().put("id", it.browseId).put("t", it.title).put("th", it.thumbUrl ?: "").put("s", it.subtitle ?: "") }))
            .put("albums", JSONArray(f.albums.map {
                JSONObject().put("id", it.browseId).put("t", it.title).put("a", it.artist).put("y", it.year ?: "").put("th", it.thumbUrl ?: "").put("k", it.kind)
            }))
            .put("radios", JSONArray(f.radios.map { JSONObject().put("t", it.title).put("s", it.subtitle).put("th", it.thumbUrl ?: "").put("seed", Recommender.songJson(it.seed)) }))
    }

    internal fun read(o: JSONObject): DiscoverFeed {
        fun JSONObject.text(k: String) = optString(k).ifBlank { null }
        return DiscoverFeed(
            o.getString("region"), list(o.optJSONArray("trending"), Recommender::songOf), list(o.optJSONArray("top"), Recommender::songOf),
            list(o.optJSONArray("artists")) { YtArtist(it.getString("id"), it.optString("t"), it.text("th"), it.text("s")) },
            list(o.optJSONArray("albums")) { YtAlbum(it.getString("id"), it.optString("t"), it.optString("a"), it.text("y"), it.text("th"), it.text("k") ?: "Album") },
            list(o.optJSONArray("radios")) { Radio(it.optString("t"), it.optString("s"), it.text("th"), Recommender.songOf(it.getJSONObject("seed"))) },
            o.getLong("at"),
        )
    }

    /** A radio's songs (YouTube Music's queue after its song). */
    suspend fun radioSongs(r: Radio): List<RecSong> =
        InnerTube.radio(r.seed.videoId).distinctBy { it.videoId }.take(40).map { RecSong(it, 0.0, "Radio") }
}

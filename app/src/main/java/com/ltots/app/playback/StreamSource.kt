package com.ltots.app.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.ltots.app.data.Track
import com.ltots.app.download.Downloader
import com.ltots.app.download.Engine
import com.ltots.app.download.OtherSources
import com.ltots.app.download.WarmYtDlp
import com.ltots.app.ytm.YtSong
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Songs played whole, without saving them: a tap on a song on Home or in a search.
 *
 * In the queue such a song has an address of LToTS's own, `ltots-yt://song/<video id>`. What YouTube
 * calls the stream is only looked up when the player gets to it (yt-dlp, [WarmYtDlp]), as those
 * addresses stop working after a few hours. What has been heard is kept in LToTS's cache
 * ([KEEP_BYTES], the songs not played for longest go first), so hearing it again needs no network.
 *
 * All of it runs where the player is, in `:playback`.
 */
@UnstableApi
object StreamSource {
    const val SCHEME = "ltots-yt"
    private const val KEEP_BYTES = 500L * 1024 * 1024
    private const val VIDEO_ID = "videoId"

    fun uri(videoId: String): Uri = Uri.parse("$SCHEME://song/$videoId")
    /** With what it takes to recognise the same song elsewhere, should YouTube not give it. */
    private fun uri(s: YtSong): Uri = uri(s.videoId).buildUpon().appendQueryParameter("t", s.title).appendQueryParameter("a", s.artistText)
        .apply { s.durationSec?.let { appendQueryParameter("d", it.toString()) } }.build()
    fun isStream(uri: Uri?): Boolean = uri?.scheme == SCHEME
    fun videoId(uri: Uri?): String? = uri?.takeIf(::isStream)?.lastPathSegment

    /** [song] for the queue. It goes by the same key as the song saved, so it has the same EQ, pitch, lyrics and history. */
    fun item(song: YtSong): MediaItem {
        val item = Track(
            id = -1L, uri = uri(song), title = song.title, artist = song.artistText, album = song.album?.name ?: "",
            albumId = -1L, durationMs = (song.durationSec ?: 0) * 1000L, sampleRate = null, bitsPerSample = null, mime = null,
        ).toMediaItem()
        val md = item.mediaMetadata
        return item.buildUpon().setMediaMetadata(
            md.buildUpon()
                .setDurationMs(md.durationMs?.takeIf { it > 0 })
                .setArtworkUri(song.thumbUrl?.let { Uri.parse(cover(it)) })
                .setExtras(android.os.Bundle(md.extras ?: android.os.Bundle()).apply { putString(VIDEO_ID, song.videoId) })
                .build(),
        ).build()
    }

    /** The cover at a size for the whole screen's width (Google's image servers scale it). */
    private fun cover(url: String): String =
        if ("googleusercontent.com" in url || "ggpht.com" in url) url.substringBefore('=') + "=w768-h768-l90-rj" else url

    // ---- where the sound comes from ------------------------------------------------------------------

    /** A stream as YouTube calls it, and until when that works. */
    internal class Found(val url: String, val headers: Map<String, String>, val goodUntil: Long) {
        /** A copy from elsewhere is a file, and only the last few of those are kept. */
        fun there(): Boolean = !url.startsWith("file:") || File(Uri.parse(url).path.orEmpty()).isFile
    }

    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private val found = object : LinkedHashMap<String, Found>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Found>?) = size > 64
    }

    /** For tests: answers instead of yt-dlp. */
    @Volatile internal var finderForTest: ((String) -> Found)? = null

    /** Where [videoId] streams from. Waits for yt-dlp, unless it's known already. */
    @Throws(IOException::class)
    internal fun find(context: Context, uri: Uri, again: Boolean = false, fromStart: Boolean = true): Found {
        val videoId = videoId(uri) ?: throw IOException("Not a song: $uri")
        // (One song at a time is looked up twice at most: here and when it's played.)
        synchronized(found) { if (again) found.remove(videoId) else found[videoId]?.takeIf { System.currentTimeMillis() < it.goodUntil && it.there() }?.let { return it } }
        // (One at a time for a song: the player and the fade's second one may both want it. Told to stop, as the player expects it.)
        val f = try {
            synchronized(locks.getOrPut(videoId) { Any() }) {
                (if (again) null else synchronized(found) { found[videoId] }?.takeIf { System.currentTimeMillis() < it.goodUntil && it.there() })
                    ?: finderForTest?.invoke(videoId) ?: ask(context, videoId, uri, fromStart)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.InterruptedIOException("Not wanted any more").apply { initCause(e) }
        }
        synchronized(found) { found[videoId] = f }
        return f
    }

    /** Songs that come from somewhere else than YouTube stay with that: two files mustn't be mixed up half-way. */
    private fun elsewhere(context: Context) = context.getSharedPreferences("streams_elsewhere", Context.MODE_PRIVATE)

    private fun ask(context: Context, videoId: String, uri: Uri, fromStart: Boolean): Found {
        Engine.init(context)
        if (!kotlinx.coroutines.runBlocking { Engine.ensureReady() }) throw IOException(Engine.state.value.error ?: "The download engine couldn't start")
        elsewhere(context).getString(videoId, null)?.let { other ->
            // In the middle of a song only the rest of the same file will do.
            if (!fromStart) return copy(context, videoId, other)
            OtherSources.orNull { copy(context, videoId, other) }?.let { return it }
            elsewhere(context).edit().remove(videoId).apply()
            runCatching { cache(context).removeResource(videoId) }
        }
        return try {
            youTube(context, videoId)
        } catch (e: WarmYtDlp.Refused) {
            // YouTube doesn't give it: the same song from wherever else it is.
            if (!fromStart) throw e
            val copies = OtherSources.orNull {
                OtherSources.find(context, videoId, uri.getQueryParameter("t").orEmpty(), uri.getQueryParameter("a").orEmpty(), uri.getQueryParameter("d")?.toIntOrNull(), youTube = !e.botCheck)
            }.orEmpty()
            for (c in copies) {
                val f = OtherSources.orNull { copy(context, videoId, c.url) } ?: continue
                runCatching { cache(context).removeResource(videoId) }
                elsewhere(context).edit().putString(videoId, c.url).apply()
                return f
            }
            throw e
        }
    }

    /** The copy at [url], as a file the cache then takes its own copy of. Only the last few are kept. */
    private fun copy(context: Context, videoId: String, url: String): Found {
        val all = File(context.cacheDir, "stream-copies")
        val dir = File(all, videoId)
        val f = dir.listFiles()?.firstOrNull(OtherSources::whole) ?: OtherSources.fetch(context, url, dir)
        all.listFiles()?.filter { it != dir }?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.deleteRecursively() }
        return Found(Uri.fromFile(f).toString(), emptyMap(), System.currentTimeMillis() + 3_600_000L)
    }

    private fun youTube(context: Context, videoId: String): Found {
        val url = "https://music.youtube.com/watch?v=$videoId"
        val info = try {
            WarmYtDlp.info(context, url, listOf("-f", Downloader.FORMAT))
        } catch (e: IOException) {
            // The regular address asks YouTube as other kinds of player: often that still works.
            val other = "https://www.youtube.com/watch?v=$videoId"
            if (e is WarmYtDlp.Refused && e.botCheck) throw e
            if (e is WarmYtDlp.Refused) WarmYtDlp.info(context, other, listOf("-f", Downloader.FORMAT)) else usualWay(url)
        }
        return read(info) ?: throw IOException("No audio for $videoId")
    }

    /** Python started just for this, should it not stay running on this phone. */
    private fun usualWay(url: String): JSONObject = try {
        val out = YoutubeDL.execute(
            YoutubeDLRequest(url).apply { addOption("-J"); addOption("-f", Downloader.FORMAT); addOption("--no-playlist"); addOption("--cache-dir", Engine.cacheDir()) },
        ).out
        JSONObject(out.substring(out.indexOf('{').coerceAtLeast(0)))
    } catch (e: InterruptedException) {
        throw e
    } catch (e: Exception) {
        throw IOException(e.message, e)
    }

    internal fun read(info: JSONObject): Found? {
        val f = info.optJSONArray("requested_downloads")?.optJSONObject(0) ?: info
        val url = f.optString("url").ifBlank { info.optString("url") }.ifBlank { return null }
        val h = f.optJSONObject("http_headers") ?: info.optJSONObject("http_headers")
        return Found(url, h?.keys()?.asSequence()?.associateWith { h.optString(it) }.orEmpty(), goodUntil(url))
    }

    /** When a stream address stops working ("expire=" seconds in it), with a few minutes' margin; else in an hour. */
    internal fun goodUntil(url: String, now: Long = System.currentTimeMillis()): Long =
        Regex("[?&]expire=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()?.let { it * 1000 - 5 * 60_000 } ?: (now + 3_600_000L)

    // ---- for the player ----------------------------------------------------------------------------------

    private var cache: SimpleCache? = null

    @Synchronized
    private fun cache(context: Context): SimpleCache = cache ?: SimpleCache(
        File(context.cacheDir, "streams"), LeastRecentlyUsedCacheEvictor(KEEP_BYTES), StandaloneDatabaseProvider(context),
    ).also { cache = it }

    /** Reads `ltots-yt` addresses, and hands every other one to the phone's own HTTP. */
    fun factory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
        return DataSource.Factory {
            Switch(http) {
                CacheDataSource.Factory().setCache(cache(app)).setCacheKeyFactory { videoId(it.uri) ?: it.uri.toString() }
                    .setUpstreamDataSourceFactory { FromYouTube(app, http.createDataSource()) }
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()
            }
        }
    }

    /** Picks by the address. (The cache is only opened once there's a stream to play.) */
    private class Switch(private val http: DataSource.Factory, private val streams: () -> DataSource) : DataSource {
        private var now: DataSource? = null
        private val listeners = ArrayList<TransferListener>()
        override fun addTransferListener(transferListener: TransferListener) { listeners += transferListener }
        override fun open(dataSpec: DataSpec): Long {
            val s = if (isStream(dataSpec.uri)) streams() else http.createDataSource()
            listeners.forEach(s::addTransferListener)
            now = s
            return s.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = now!!.read(buffer, offset, length)
        override fun getUri(): Uri? = now?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = now?.responseHeaders ?: emptyMap()
        override fun close() { now?.close(); now = null }
    }

    /** One song, from wherever YouTube has it now. An address that has stopped working is looked up again, once. */
    private class FromYouTube(private val context: Context, private val http: HttpDataSource) : DataSource {
        private var asked: Uri? = null
        /** A copy from elsewhere is a file by now. */
        private val file = androidx.media3.datasource.FileDataSource()
        private var now: DataSource = http
        override fun addTransferListener(transferListener: TransferListener) { http.addTransferListener(transferListener); file.addTransferListener(transferListener) }
        override fun open(dataSpec: DataSpec): Long {
            asked = dataSpec.uri
            val fromStart = dataSpec.position == 0L
            fun from(f: Found): Long {
                now = if (f.url.startsWith("file:")) file else http
                return now.open(dataSpec.buildUpon().setUri(f.url).setHttpRequestHeaders(f.headers).build())
            }
            return try {
                from(find(context, dataSpec.uri, fromStart = fromStart))
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode != 403 && e.responseCode != 404 && e.responseCode != 410) throw e
                http.close()
                from(find(context, dataSpec.uri, again = true, fromStart = fromStart))
            }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = now.read(buffer, offset, length)
        // (LToTS's own address: the cache would remember YouTube's, and that one doesn't last.)
        override fun getUri(): Uri? = asked
        override fun getResponseHeaders(): Map<String, List<String>> = now.responseHeaders
        override fun close() { asked = null; now.close() }
    }

    /** YouTube said no: asking again and again changes nothing (and makes it worse). Anything else is tried again, as usual. */
    internal val patience = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.any { it is WarmYtDlp.Refused }) C.TIME_UNSET
            else super.getRetryDelayMsFor(loadErrorInfo)
    }

    /** What to tell about a song that couldn't be played. */
    fun problem(title: String, error: Throwable): String {
        val said = generateSequence(error) { it.cause }.take(8).mapNotNull { it.message }.toList()
        return when {
            said.any(WarmYtDlp::isBotCheck) -> "YouTube is asking for a sign-in check on this connection, so “$title” can't play right now. Try again later, or on another network."
            said.any { "unavailable" in it || "not available" in it || "Private video" in it } -> "“$title” isn't available on YouTube any more, or not in your country."
            else -> "Couldn't play “$title”. Check your connection and try again."
        }
    }

    /**
     * How much is loaded ahead. A whole song at once: the radio then sleeps till the next one, which is
     * the cheapest way for a phone to stream. (The phone's own files aren't affected.)
     */
    fun loadControl(): androidx.media3.exoplayer.DefaultLoadControl =
        androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMsForStreaming(AHEAD_MS, AHEAD_MS, 500, 2_000).build()

    private const val AHEAD_MS = 15 * 60_000

}

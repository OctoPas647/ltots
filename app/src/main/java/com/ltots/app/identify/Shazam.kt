package com.ltots.app.identify

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.GZIPInputStream

/** What Shazam said one fingerprint is. */
data class ShazamHit(
    val key: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: String? = null,
    val coverUrl: String? = null,
    val isrc: String? = null,
    /** Short preview of the original song (Apple Music), when Shazam offers one. */
    val previewUrl: String? = null,
    /** Shazam's own estimate of how much faster/slower the sample is (0 = same speed). */
    val frequencySkew: Double = 0.0,
    val timeSkew: Double = 0.0,
    /** Where in the song the sample starts, in seconds. */
    val offsetSec: Double? = null,
)

/**
 * Talks to Shazam's recognition service the way its apps do (unofficial; may change).
 * Sends only the fingerprint from [ShazamSignature], never the audio itself.
 *
 * [ask] is the one to use: it keeps the whole app to [MAX_AT_ONCE] requests at a time with
 * [SPACING_MS] between them, and waits when Shazam says it's busy. Bursts are what gets a phone
 * locked out for minutes.
 */
object Shazam {
    open class ShazamException(message: String, val code: Int = 0) : IOException(message)

    /** Too many requests: ask nothing for [retryAfterMs] (null: Shazam didn't say how long). */
    class Busy(val retryAfterMs: Long?) : ShazamException("Shazam is busy (too many requests). Try again in a minute.", 429)

    /** One of Shazam's own apps: path, headers and user agent that belong together. */
    internal data class Client(val device: String, val platform: String, val appVersion: String, val userAgent: String)

    /** In the order they're tried; one that's refused gives way to the next, which is then kept. */
    internal val clients = listOf(
        Client("iphone", "IPHONE", "27.4.1", "Shazam/27.4.1 CFNetwork/3826.500.131 Darwin/25.0.0"),
        Client("android", "ANDROID", "17.3.0", "Dalvik/2.1.0 (Linux; U; Android 16; Pixel 9 Build/BP2A.250605.031)"),
    )
    @Volatile private var client = 0

    internal class Reply(val code: Int, val body: String = "", val retryAfter: String? = null)

    /** Sends one request (tests answer here instead). */
    internal var send: (url: String, client: Client, language: String, body: String) -> Reply = ::post

    private const val MAX_AT_ONCE = 2
    private const val SPACING_MS = 400L
    /** Longer than this isn't waited for: the search ends and says so. */
    private const val LONGEST_WAIT_MS = 10_000L
    private const val TRIES = 3

    private val gate = Semaphore(MAX_AT_ONCE)
    /** When the next request may leave (System.nanoTime, in ms). */
    private var nextAt = Long.MIN_VALUE

    private fun nowMs() = System.nanoTime() / 1_000_000

    /** Takes the next free moment to send; how long to wait for it. */
    private fun reserve(): Long = synchronized(this) {
        val now = nowMs()
        val at = maxOf(now, nextAt)
        if (at - now > LONGEST_WAIT_MS) throw Busy(at - now)
        nextAt = at + SPACING_MS
        at - now
    }

    private fun quietFor(ms: Long) = synchronized(this) { nextAt = maxOf(nextAt, nowMs() + ms) }

    /** Forgets what earlier requests taught it (tests). */
    internal fun reset() = synchronized(this) { nextAt = Long.MIN_VALUE; client = 0; send = ::post }

    /**
     * Asks Shazam about one fingerprint, in turn. Null when Shazam doesn't know it. A busy Shazam
     * gets the pause it asks for (2 s, then 4 s, when it doesn't say) and is asked again; [Busy]
     * when it stays busy or wants a longer one: stop asking then.
     */
    suspend fun ask(sig: ShazamSignature): ShazamHit? = gate.withPermit {
        var attempt = 0
        while (true) {
            delay(reserve())
            try {
                return@withPermit withContext(Dispatchers.IO) { recognize(sig) }
            } catch (e: Busy) {
                val pause = e.retryAfterMs ?: (2_000L shl attempt)
                quietFor(pause)
                if (++attempt >= TRIES || pause > LONGEST_WAIT_MS) throw e
                // Another of its apps may have a limit of its own, once the pause is over.
                client = (client + 1) % clients.size
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    /** The phone's own language and country (what Shazam's app sends): regional catalogues differ. */
    internal fun region(locale: Locale = Locale.getDefault()): Pair<String, String> {
        val language = when (val l = locale.language.lowercase(Locale.ROOT)) {
            "iw" -> "he"; "in" -> "id"; "ji" -> "yi" // Java's old names
            else -> l
        }.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } } ?: "en"
        val country = locale.country.uppercase(Locale.ROOT).takeIf { it in Locale.getISOCountries() } ?: "US"
        return language to country
    }

    /**
     * One question to Shazam, right now (blocking). Null when Shazam doesn't know the fingerprint.
     * A client it refuses (401/403) is swapped for the next, a region it has no service for (400)
     * for the US.
     */
    fun recognize(sig: ShazamSignature, language: String = region().first, country: String = region().second): ShazamHit? {
        val body = JSONObject()
            .put("timezone", TimeZone.getDefault().id)
            .put("signature", JSONObject().put("uri", sig.toUri()).put("samplems", sig.durationMs))
            .put("timestamp", System.currentTimeMillis())
            .put("context", JSONObject())
            .put("geolocation", JSONObject())
            .toString()
        var lang = language
        var where = country
        var refused = 0
        while (true) {
            val index = client
            val c = clients[index]
            val u1 = UUID.randomUUID().toString().uppercase(Locale.ROOT)
            val u2 = UUID.randomUUID().toString().uppercase(Locale.ROOT)
            val url = "https://amp.shazam.com/discovery/v5/$lang/$where/${c.device}/-/tag/$u1/$u2" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true" +
                "&hubv5minorversion=v5.1&hidelb=true&video=v3"
            val r = send(url, c, lang, body)
            when {
                r.code in 200..299 -> return parse(JSONObject(r.body))
                r.code == 429 -> throw Busy(retryAfterMs(r.retryAfter))
                (r.code == 401 || r.code == 403) && ++refused < clients.size -> client = (index + 1) % clients.size
                r.code == 400 && where != "US" -> { lang = "en"; where = "US" }
                else -> throw ShazamException("Shazam returned ${r.code}", r.code)
            }
        }
    }

    /** "Retry-After": seconds, or a date. */
    internal fun retryAfterMs(header: String?, now: Long = System.currentTimeMillis()): Long? {
        val h = header?.trim()?.ifEmpty { null } ?: return null
        h.toLongOrNull()?.let { return it.coerceIn(0L, 86_400L) * 1000 }
        return runCatching {
            java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(h)?.let { (it.time - now).coerceAtLeast(0L) }
        }.getOrNull()
    }

    private fun post(url: String, client: Client, language: String, body: String): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "*/*")
        c.setRequestProperty("Accept-Language", language)
        c.setRequestProperty("Accept-Encoding", "gzip")
        c.setRequestProperty("X-Shazam-Platform", client.platform)
        c.setRequestProperty("X-Shazam-AppVersion", client.appVersion)
        c.setRequestProperty("User-Agent", client.userAgent)
        try {
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            if (code !in 200..299) return Reply(code, retryAfter = c.getHeaderField("Retry-After"))
            val raw = c.inputStream
            val stream = if (c.contentEncoding.equals("gzip", true)) GZIPInputStream(raw) else raw
            return Reply(code, stream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    internal fun parse(json: JSONObject): ShazamHit? {
        val track = json.optJSONObject("track") ?: return null
        val match = json.optJSONArray("matches")?.optJSONObject(0)
        val title = track.optString("title").ifBlank { return null }
        var album: String? = null
        var year: String? = null
        track.optJSONArray("sections")?.let { sections ->
            for (i in 0 until sections.length()) {
                val meta = sections.optJSONObject(i)?.optJSONArray("metadata") ?: continue
                for (j in 0 until meta.length()) {
                    val m = meta.optJSONObject(j) ?: continue
                    when (m.optString("title").lowercase()) {
                        "album" -> album = m.optString("text").ifBlank { null }
                        "released" -> year = m.optString("text").ifBlank { null }
                    }
                }
            }
        }
        var preview: String? = null
        track.optJSONObject("hub")?.optJSONArray("actions")?.let { a ->
            for (i in 0 until a.length()) {
                val uri = a.optJSONObject(i)?.optString("uri").orEmpty()
                if (uri.startsWith("http") && (uri.contains(".m4a") || uri.contains("audio"))) { preview = uri; break }
            }
        }
        val images = track.optJSONObject("images")
        return ShazamHit(
            key = track.optString("key"),
            title = title,
            artist = track.optString("subtitle"),
            album = album,
            year = year,
            coverUrl = images?.optString("coverarthq")?.ifBlank { null } ?: images?.optString("coverart")?.ifBlank { null },
            isrc = track.optString("isrc").ifBlank { null },
            previewUrl = preview,
            frequencySkew = match?.optDouble("frequencyskew", 0.0) ?: 0.0,
            timeSkew = match?.optDouble("timeskew", 0.0) ?: 0.0,
            offsetSec = match?.optDouble("offset")?.takeIf { !it.isNaN() },
        )
    }
}

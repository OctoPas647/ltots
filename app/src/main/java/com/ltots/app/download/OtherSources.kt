package com.ltots.app.download

import android.content.Context
import com.ltots.app.lyrics.SongMatch
import com.ltots.app.ytm.InnerTube
import com.ltots.app.ytm.YtSong
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * The same song somewhere else, for when YouTube Music doesn't give it: another upload of it on YouTube,
 * Music, YouTube itself, then SoundCloud. (A free lossless copy on the Internet Archive is looked for before any of this,
 * see [FreeLossless].)
 *
 * Only ever the same recording ([same]): the title and artist have to be there, the length has to fit, and
 * it mustn't be another version. Better no song than the wrong one.
 */
object OtherSources {
    class Copy(val url: String, val title: String, val from: String, val seconds: Int?, val site: String)

    private const val NOT_THERE = "none-"

    /** A song that's known but isn't on YouTube Music (the song finder's): it's downloaded from wherever else it is. */
    fun notOnYouTube(title: String, artist: String, album: String?, cover: String?): YtSong = YtSong(
        NOT_THERE + "%08x".format((SongMatch.norm(title) + "|" + SongMatch.norm(artist)).hashCode()), title,
        listOf(com.ltots.app.ytm.YtRef(artist, null)), album = album?.let { com.ltots.app.ytm.YtRef(it, null) }, thumbUrl = cover,
    )
    fun onYouTube(videoId: String): Boolean = !videoId.startsWith(NOT_THERE)

    /** At most this many of each site are tried for a song. */
    const val TRIES = 3
    const val YOUTUBE = "YouTube"

    /**
     * What [use] makes of the first copy it works for, or null. Once YouTube wants to see a person first, its
     * other copies aren't asked for.
     */
    internal fun <T : Any> firstThatWorks(copies: List<Copy>, use: (Copy) -> T?): T? {
        var refused = false
        for (c in copies) {
            if (refused && c.site == YOUTUBE) continue
            orNull { try { use(c) } catch (e: WarmYtDlp.Refused) { refused = refused || e.botCheck; null } }?.let { return it }
        }
        return null
    }

    private fun checked(context: Context) = context.getSharedPreferences("checked_copies", Context.MODE_PRIVATE)
    /** The copy that was found for a song that isn't on YouTube Music ([downloadable]): its address, and where that is. */
    fun known(context: Context, videoId: String): Copy? = checked(context).getString(videoId, null)?.split('\n')?.takeIf { it.size == 2 }
        ?.let { Copy(it[1], "", "", null, it[0]) }

    /**
     * A song that isn't on YouTube Music, if there's a copy of it that can really be downloaded: it's asked for
     * here, not only searched. Null if there's none. [names]: what the song goes by (title and artist). Blocking.
     * Throws when that can't be said: no site answered, or there are copies but none is given right now.
     */
    @Throws(java.io.IOException::class)
    fun downloadable(context: Context, names: List<Pair<String, String>>, album: String?, cover: String?, seconds: Int?): YtSong? {
        val (title, artist) = names.first()
        val song = notOnYouTube(title, artist, album, cover)
        var held = false
        for ((t, a) in names) {
            val copies = find(context, song.videoId, t, a, seconds, youTube = true)
            held = held || copies.isNotEmpty()
            val c = firstThatWorks(copies) { c -> c.takeIf { playable(WarmYtDlp.info(context, it.url, listOf("-f", FORMAT))) } } ?: continue
            checked(context).edit().putString(song.videoId, c.site + "\n" + c.url).apply()
            return song.copy(durationSec = seconds ?: c.seconds)
        }
        if (held) throw java.io.IOException("There are copies, but none of them is given right now")
        return null
    }

    /**
     * Uploads with the song's title, whoever they say it's by: the same recording goes round under different names.
     * Only its sound can tell ([keep] once it has). A few, the likeliest first. Blocking.
     */
    fun lookalikes(context: Context, title: String, artist: String): List<Copy> {
        val what = SongMatch.cleanTitle(title).ifBlank { return emptyList() }
        val found = ArrayList<Copy>()
        orNull { results(WarmYtDlp.info(context, "ytsearch10:${SongMatch.mainArtist(artist)} $what", listOf("--flat-playlist")), YOUTUBE) }?.let { found += it }
        orNull { results(WarmYtDlp.info(context, "scsearch10:$what", listOf("--flat-playlist")), "SoundCloud") }?.let { found += it }
        return likely(found, title)
    }

    internal fun likely(found: List<Copy>, title: String): List<Copy> {
        val want = words(SongMatch.cleanTitle(title)).ifEmpty { return emptyList() }
        return found.filter { c -> words(c.title).containsAll(want) && c.seconds != null && c.seconds in 60..480 }
            .distinctBy { it.url }.groupBy { it.site }.values.flatMap { it.take(2) }.sortedBy { it.site != YOUTUBE }
    }

    /** [c] is the song, as its sound showed: that's what's downloaded for it. */
    fun keep(context: Context, song: YtSong, c: Copy): YtSong {
        checked(context).edit().putString(song.videoId, c.site + "\n" + c.url).apply()
        return song.copy(durationSec = c.seconds)
    }

    /** There's sound in it to fetch. */
    internal fun playable(info: JSONObject): Boolean =
        info.optString("url").isNotBlank() || (info.optJSONArray("requested_downloads")?.length() ?: 0) > 0
    /** Any audio that isn't a 30-second sample (SoundCloud gives those for its paid songs). */
    const val FORMAT = "bestaudio[acodec=opus][format_id!*=preview]/bestaudio[format_id!*=preview]"

    /** Fetches the copy at [url] into [dir] and returns the file: SoundCloud gives songs in pieces, which yt-dlp puts together. */
    fun fetch(context: Context, url: String, dir: File): File {
        // Made somewhere else and moved here once it's whole: what was cut off is never taken for a song.
        val name = "copy-${dir.name}-${System.nanoTime()}"
        val work = File(context.cacheDir, "stream-work/$name").apply { mkdirs() }
        try {
            val info = File(work, "info.json").apply { writeText(WarmYtDlp.info(context, url, listOf("-f", FORMAT)).toString()) }
            WarmYtDlp.download(context, name, info, listOf("-f", FORMAT, "--no-mtime", "--concurrent-fragments", "8", "-o", File(work, "song.%(ext)s").absolutePath)) {}
            val made = work.listFiles()?.firstOrNull(::whole) ?: throw java.io.IOException("No file came of $url")
            dir.deleteRecursively(); dir.mkdirs()
            val song = File(dir, made.name)
            if (!made.renameTo(song)) throw java.io.IOException("Couldn't keep $url")
            return song
        } finally {
            work.deleteRecursively()
        }
    }

    /** A finished song, not a piece of one still being fetched. */
    internal fun whole(f: File): Boolean = f.name.startsWith("song.") && f.length() > 0 && f.name.count { it == '.' } == 1

    /** [block]'s answer, or null if it didn't work out. Being told to stop isn't that: it goes on up. */
    internal fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (e: InterruptedException) {
        throw e
    } catch (e: java.io.InterruptedIOException) {
        if (e is java.net.SocketTimeoutException) null else throw e
    } catch (e: Exception) {
        null
    }

    /** Copies of the song, the likeliest first. [youTube] false: YouTube refuses this connection altogether. Blocking. Throws when no site answers. */
    fun find(context: Context, videoId: String, title: String, artist: String, seconds: Int?, youTube: Boolean): List<Copy> {
        val who = SongMatch.mainArtist(artist).takeIf { it.isNotBlank() && it != "Unknown artist" } ?: return emptyList()
        val what = SongMatch.cleanTitle(title).ifBlank { return emptyList() }
        val out = ArrayList<Copy>()
        var answers = 0
        if (youTube) orNull {
            kotlinx.coroutines.runBlocking { InnerTube.search("$what $who") }.sections.flatMap { it.items }.filterIsInstance<YtSong>()
                .filter { it.videoId != videoId }.distinctBy { it.videoId }
                .mapTo(out) { Copy("https://www.youtube.com/watch?v=${it.videoId}", it.title, it.artistText, it.durationSec, YOUTUBE) }
        }
        // YouTube itself: most of what people put there isn't on YouTube Music.
        if (youTube) orNull { results(WarmYtDlp.info(context, "ytsearch10:$who $what", listOf("--flat-playlist")), YOUTUBE) }?.let { out += it; answers++ }
        orNull { results(WarmYtDlp.info(context, "scsearch10:$who $what", listOf("--flat-playlist")), "SoundCloud") }?.let { out += it; answers++ }
        if (answers == 0) throw java.io.IOException("No site answered")
        return pick(out.filter { !it.url.endsWith("=$videoId") }, title, artist, seconds)
    }

    /** The copies that are the song, the surest first: first those of its very length, then those a little longer or shorter (a few seconds of picture or silence). */
    internal fun pick(found: List<Copy>, title: String, artist: String, seconds: Int?): List<Copy> {
        val sure = found.filter { same(title, artist, seconds, it.title, it.from, it.seconds) }
        val near = if (seconds == null) emptyList() else found.filter { it !in sure && same(title, artist, seconds, it.title, it.from, it.seconds, loose = true) }
        fun order(l: List<Copy>) = l.distinctBy { it.url }
            .sortedBy { c -> if (seconds != null && c.seconds != null) abs(seconds - c.seconds) else 3 }
            .groupBy { it.site }.values.flatMap { it.take(TRIES) }
            // (Of equals YouTube's first: that's where the song was picked.)
            .sortedBy { it.site != YOUTUBE }
        return order(sure) + order(near)
    }

    internal fun results(found: JSONObject, site: String): List<Copy> {
        val a = found.optJSONArray("entries") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { e ->
            val url = e.optString("url").ifBlank { return@mapNotNull null }
            val by = listOf("uploader", "channel").firstNotNullOfOrNull { k -> e.optString(k).takeIf { it.isNotBlank() && it != "null" } }.orEmpty()
            Copy(url, e.optString("title"), by, e.optDouble("duration", 0.0).toInt().takeIf { it > 0 }, site)
        }
    }

    /** Words that make it another version, unless the song that's wanted has them too. */
    private val versions = setOf(
        "live", "remix", "mix", "cover", "covered", "karaoke", "instrumental", "acoustic", "acapella", "slowed", "reverb", "sped", "speed",
        "nightcore", "8d", "bass", "boosted", "edit", "bootleg", "mashup", "demo", "extended", "loop", "hour", "version", "dub", "vip", "flip",
        "rework", "accelerated", "accelerating", "reversed", "orchestral", "piano", "tribute", "teaser", "snippet", "preview", "reaction", "tutorial", "parody",
    )

    private fun words(s: String): List<String> = SongMatch.norm(s).split(' ').filter { it.isNotBlank() }

    /** Whether the copy ([foundTitle], put there by [foundBy]) is the song that's wanted, in the same version. */
    internal fun same(title: String, artist: String, seconds: Int?, foundTitle: String, foundBy: String, foundSeconds: Int?, loose: Boolean = false): Boolean {
        val want = words(SongMatch.cleanTitle(title)).ifEmpty { return false }
        val who = words(SongMatch.mainArtist(artist)).ifEmpty { return false }
        val name = words(foundTitle)
        val all = (name + words(foundBy)).toSet()
        if (!name.containsAll(want) || !(all.containsAll(who) || who.joinToString("") in all.joinToString(""))) return false
        val asked = words(title).toSet()
        if (name.any { it in versions && it !in asked } || asked.any { it in versions && it !in name }) return false
        // Without its length there's no telling a part, a loop or a longer cut from the song.
        if (foundSeconds == null) return false
        return if (seconds == null) foundSeconds in 60..720 else abs(seconds - foundSeconds) <= if (loose) 12 else maxOf(3, seconds * 2 / 100)
    }
}

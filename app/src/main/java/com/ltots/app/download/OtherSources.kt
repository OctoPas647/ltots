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
 * then SoundCloud. (A free lossless copy on the Internet Archive is looked for before any of this,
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

    /** At most this many are tried for a song. */
    const val TRIES = 3
    /** Any audio that isn't a 30-second sample (SoundCloud gives those for its paid songs). */
    const val FORMAT = "bestaudio[acodec=opus][format_id!*=preview]/bestaudio[format_id!*=preview]"

    /** Fetches the copy at [url] into [dir] and returns the file: SoundCloud gives songs in pieces, which yt-dlp puts together. */
    fun fetch(context: Context, url: String, dir: File): File {
        dir.deleteRecursively(); dir.mkdirs()
        val info = File(dir, "info.json").apply { writeText(WarmYtDlp.info(context, url, listOf("-f", FORMAT)).toString()) }
        WarmYtDlp.download(context, "copy-${dir.name}", info, listOf("-f", FORMAT, "--no-mtime", "-o", File(dir, "song.%(ext)s").absolutePath)) {}
        info.delete()
        return dir.listFiles()?.firstOrNull { it.name.startsWith("song.") && it.length() > 0 } ?: throw java.io.IOException("No file came of $url")
    }

    /** Copies of the song, the likeliest first. [youTube] false: YouTube refuses this connection altogether. Blocking. */
    fun find(context: Context, videoId: String, title: String, artist: String, seconds: Int?, youTube: Boolean): List<Copy> {
        val who = SongMatch.mainArtist(artist).takeIf { it.isNotBlank() && it != "Unknown artist" } ?: return emptyList()
        val what = SongMatch.cleanTitle(title).ifBlank { return emptyList() }
        val out = ArrayList<Copy>()
        if (youTube) runCatching {
            kotlinx.coroutines.runBlocking { InnerTube.search("$what $who") }.sections.flatMap { it.items }.filterIsInstance<YtSong>()
                .filter { it.videoId != videoId }.distinctBy { it.videoId }
                .mapTo(out) { Copy("https://www.youtube.com/watch?v=${it.videoId}", it.title, it.artistText, it.durationSec, "YouTube") }
        }
        runCatching { soundCloud(WarmYtDlp.info(context, "scsearch8:$who $what", listOf("--flat-playlist"))) }.onSuccess { out += it }
        return out.filter { same(title, artist, seconds, it.title, it.from, it.seconds) }
            .sortedBy { c -> if (seconds != null && c.seconds != null) abs(seconds - c.seconds) else 3 }
            // (Of equals YouTube's first: that's where the song was picked.)
            .sortedBy { it.site != "YouTube" }.take(TRIES)
    }

    internal fun soundCloud(found: JSONObject): List<Copy> {
        val a = found.optJSONArray("entries") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { e ->
            val url = e.optString("url").ifBlank { return@mapNotNull null }
            Copy(url, e.optString("title"), e.optString("uploader"), e.optDouble("duration", 0.0).toInt().takeIf { it > 0 }, "SoundCloud")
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
    internal fun same(title: String, artist: String, seconds: Int?, foundTitle: String, foundBy: String, foundSeconds: Int?): Boolean {
        val want = words(SongMatch.cleanTitle(title)).ifEmpty { return false }
        val who = words(SongMatch.mainArtist(artist)).ifEmpty { return false }
        val name = words(foundTitle)
        val all = (name + words(foundBy)).toSet()
        if (!name.containsAll(want) || !(all.containsAll(who) || who.joinToString("") in all.joinToString(""))) return false
        val asked = words(title).toSet()
        if (name.any { it in versions && it !in asked } || asked.any { it in versions && it !in name }) return false
        // Without its length there's no telling a part, a loop or a longer cut from the song.
        if (foundSeconds == null) return false
        return if (seconds == null) foundSeconds in 60..720 else abs(seconds - foundSeconds) <= maxOf(3, seconds * 2 / 100)
    }
}

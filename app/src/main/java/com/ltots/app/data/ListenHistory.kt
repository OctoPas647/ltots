package com.ltots.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** One song played, YouTube Music style: what it was, when, and how much of it was heard. */
data class Listen(
    /** [Track.profileKey] of the song. */
    val key: String,
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    /** When it started playing (ms since 1970). */
    val at: Long,
    /** How long it was really listened to (pauses not counted). */
    val listenedMs: Long = 0L,
) {
    /** Share of the song heard, 0..1 (1 when the length isn't known and it ran 30 s or more). */
    val completion: Float
        get() = if (durationMs > 0) (listenedMs.toFloat() / durationMs).coerceIn(0f, 1f)
        else if (listenedMs >= 30_000) 1f else listenedMs / 30_000f

    /** Skipped within the first 20 seconds (or the first fifth of a short song). */
    val skipped: Boolean get() = listenedMs < minOf(20_000L, durationMs / 5).coerceAtLeast(3_000L)
}

/**
 * Everything the user played, newest first: the Playing tab shows it when nothing is playing
 * (like YouTube Music's history), and the Home tab's recommendations learn from it.
 *
 * A song is logged once it has really played for a moment (so flicking through a queue doesn't
 * fill the history), and how long it was listened to is kept, so finished songs count more than
 * skipped ones. Kept per user, the last [MAX] plays. What's played reaches it through [PlayLog].
 */
object ListenHistory {
    const val MAX = 3000

    private val _items = MutableStateFlow<List<Listen>>(emptyList())
    /** Newest first. */
    val items: StateFlow<List<Listen>> = _items

    private var loaded = false

    private fun file() = Store.userFile("history.json")

    /** Reads the saved history, with what was played since (see [PlayLog]). Does its work once. */
    fun ensureLoaded() { if (load()) PlayLog.fold() }

    /** Only the saved history. True the first time. */
    @Synchronized
    internal fun load(): Boolean {
        if (loaded) return false
        loaded = true
        _items.value = runCatching { parse(file().readText()) }.getOrDefault(emptyList())
        return true
    }

    /** After switching user: their own history. */
    fun reload() {
        synchronized(this) { loaded = false }
        ensureLoaded()
    }

    // ---- from the play log -----------------------------------------------------------------------

    /** A song that has played for a moment. */
    @Synchronized
    internal fun add(l: Listen) = publish(listOf(l) + _items.value)

    internal fun has(key: String, at: Long): Boolean = _items.value.any { it.at == at && it.key == key }

    /** More of a song already in the history was heard: [totalMs] in all. False if it's in already. */
    @Synchronized
    internal fun extend(key: String, at: Long, totalMs: Long): Boolean {
        val list = _items.value
        val i = list.indexOfFirst { it.at == at && it.key == key }
        if (i < 0) return true // removed from the history: the statistics still count it
        if (list[i].listenedMs >= totalMs) return false
        publish(list.toMutableList().also { it[i] = it[i].copy(listenedMs = totalMs) })
        return true
    }

    private fun publish(list: List<Listen>) {
        val trimmed = if (list.size > MAX) list.take(MAX) else list
        _items.value = trimmed
        Store.writeLater(file()) { serialize(trimmed) }
    }

    /** Removes one entry (long-press > Remove from history). */
    fun remove(entry: Listen) {
        ensureLoaded()
        synchronized(this) { publish(_items.value.filterNot { it.key == entry.key && it.at == entry.at }) }
    }

    fun clear() {
        ensureLoaded()
        synchronized(this) { publish(emptyList()) }
        // The song that's playing counts as a new entry from here.
        com.ltots.app.playback.PlaybackBridge.restartPlayLog()
    }

    // ---- grouping, as YouTube Music shows it -----------------------------------------------

    /** "Today", "Yesterday", "This week", "Last week", then month names. */
    fun groups(list: List<Listen>, now: Long = System.currentTimeMillis()): List<Pair<String, List<Listen>>> {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        fun startOfDay(daysAgo: Int): Long = (cal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -daysAgo)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val today = startOfDay(0)
        val yesterday = startOfDay(1)
        val week = startOfDay(6)
        val lastWeek = startOfDay(13)
        val out = LinkedHashMap<String, MutableList<Listen>>()
        for (l in list) {
            val label = when {
                l.at >= today -> "Today"
                l.at >= yesterday -> "Yesterday"
                l.at >= week -> "This week"
                l.at >= lastWeek -> "Last week"
                else -> {
                    val c = Calendar.getInstance().apply { timeInMillis = l.at }
                    val month = c.getDisplayName(Calendar.MONTH, Calendar.LONG, java.util.Locale.getDefault()) ?: "Earlier"
                    if (c.get(Calendar.YEAR) == cal.get(Calendar.YEAR)) month else "$month ${c.get(Calendar.YEAR)}"
                }
            }
            out.getOrPut(label) { ArrayList() } += l
        }
        // YouTube Music lists a song once per day group: its latest play.
        return out.map { (k, v) -> k to v.distinctBy { it.key } }
    }

    // ---- file --------------------------------------------------------------------------------

    internal fun serialize(list: List<Listen>): String = JSONArray().apply {
        list.forEach { l ->
            put(JSONObject().put("k", l.key).put("id", l.trackId).put("t", l.title).put("a", l.artist).put("al", l.album)
                .put("d", l.durationMs).put("at", l.at).put("ms", l.listenedMs))
        }
    }.toString()

    internal fun parse(text: String): List<Listen> {
        val a = JSONArray(text)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Listen(
                key = o.optString("k").ifBlank { return@mapNotNull null },
                trackId = o.optLong("id", -1L),
                title = o.optString("t"),
                artist = o.optString("a"),
                album = o.optString("al"),
                durationMs = o.optLong("d"),
                at = o.optLong("at"),
                listenedMs = o.optLong("ms"),
            )
        }
    }
}

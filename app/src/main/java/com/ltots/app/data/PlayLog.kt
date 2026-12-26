package com.ltots.app.data

import com.ltots.app.AppProcess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * What was listened to, written down by the process that plays and added to the history and the
 * numbers by the process with the screen.
 *
 * `:playback` never reads the history or the statistics (megabytes, after years of listening):
 * it follows the song that's playing here and appends a short line to `plays.log` in the user's
 * folder when there's something to record (a play, more time on it, a skip). The screen's process
 * is the only one that ever writes history.json, the statistics and the play counts: it takes the
 * waiting lines over ([fold]) when they're first needed, and while it's open each time
 * [version] says there are new ones. A file lock keeps the handover whole; it's only held to add
 * a line or to rename the file.
 *
 * Called on [StatsThread], never on the main thread.
 */
object PlayLog {
    /** A song goes into the history after this much playing. */
    const val LOG_AFTER_MS = 2_500L
    /** A play counts after this much (or half the song, if it's shorter). */
    private const val COUNT_AFTER_MS = 30_000L

    private val _version = MutableStateFlow(0)
    /** Goes up with every line written. */
    val version: StateFlow<Int> = _version

    // ---- following the player ------------------------------------------------------------------

    private var current: Listen? = null
    private var logged = false
    /** How long the song has played for its play count (kept when the history is cleared). */
    private var countMs = 0L
    private var counted = false
    private var playingSince = 0L

    /** A new song was loaded in the player ([key] null: nothing). */
    @Synchronized
    fun onSong(
        key: String?, trackId: Long, title: String, artist: String, album: String, durationMs: Long, playing: Boolean,
        now: Long = System.currentTimeMillis(),
    ) {
        val out = ArrayList<JSONObject>()
        settle(now, out)
        // The song being left was started and dropped within its first seconds: a skip.
        current?.let { prev ->
            if (logged && prev.skipped) out += JSONObject().put("r", "skip").put("t", prev.title).put("a", prev.artist).put("at", prev.at)
        }
        current = key?.let { Listen(it, trackId, title, artist.takeIf { a -> a != Track.UNKNOWN } ?: "", album, durationMs, now) }
        logged = false; countMs = 0L; counted = false
        playingSince = if (playing && current != null) now else 0L
        write(out)
    }

    @Synchronized
    fun onPlaying(playing: Boolean, now: Long = System.currentTimeMillis()) {
        val out = ArrayList<JSONObject>()
        settle(now, out)
        playingSince = if (playing && current != null) now else 0L
        write(out)
    }

    /** A moment into a song while LToTS is on screen, so it shows in the history without waiting for a pause. */
    @Synchronized
    fun tick(now: Long = System.currentTimeMillis()) {
        if (playingSince == 0L || logged) return
        val out = ArrayList<JSONObject>()
        settle(now, out)
        playingSince = now
        write(out)
    }

    /** The history was cleared: the song that's playing starts a new entry. */
    @Synchronized
    fun restart(now: Long = System.currentTimeMillis()) {
        current = current?.copy(listenedMs = 0L, at = now)
        logged = false
        if (playingSince > 0) playingSince = now
    }

    /** Another user: what plays on belongs to nobody until the next song. */
    @Synchronized
    fun reset() {
        current = null; logged = false; countMs = 0L; counted = false; playingSince = 0L
    }

    /** Adds the time played since the last event, and works out what's worth writing down. */
    private fun settle(now: Long, out: MutableList<JSONObject>) {
        val before = current ?: return
        val added = if (playingSince > 0) (now - playingSince).coerceAtLeast(0L) else 0L
        playingSince = 0L
        val c = before.copy(listenedMs = before.listenedMs + added)
        current = c
        if (!logged && c.listenedMs >= LOG_AFTER_MS) {
            logged = true
            out += JSONObject().put("r", "play").put("k", c.key).put("id", c.trackId).put("t", c.title).put("a", c.artist).put("al", c.album)
                .put("d", c.durationMs).put("at", c.at).put("ms", c.listenedMs).put("w", now)
                .put("n", Awake.asleepAt(now))
                .put("tm", runCatching { com.ltots.app.playback.SleepTimer.state.value != null }.getOrDefault(false))
        } else if (logged && added > 0) {
            out += JSONObject().put("r", "time").put("k", c.key).put("t", c.title).put("a", c.artist).put("at", c.at)
                .put("ms", c.listenedMs).put("add", added).put("w", now)
        }
        countMs += added
        val needed = if (c.durationMs in 1 until 2 * COUNT_AFTER_MS) c.durationMs / 2 else COUNT_AFTER_MS
        if (!counted && countMs >= needed) {
            counted = true
            out += JSONObject().put("r", "count").put("k", c.key)
        }
    }

    // ---- the file ------------------------------------------------------------------------------

    private fun write(lines: List<JSONObject>) {
        if (lines.isEmpty()) return
        val dir = Store.userFile("plays.log").parentFile ?: return
        runCatching {
            locked(dir) {
                RandomAccessFile(File(dir, "plays.log"), "rw").use { f ->
                    // A line cut off by a kill mustn't swallow this one.
                    f.seek(f.length())
                    f.write(lines.joinToString("", prefix = if (f.length() > 0) "\n" else "") { "$it\n" }.toByteArray())
                }
            }
        }.onFailure { com.ltots.app.CrashReport.handled("PlayLog.write", it); return }
        _version.value++
        if (AppProcess.hasUi) fold()
    }

    private val inProcess = Any()

    /** Runs [block] with neither process touching [dir]'s log meanwhile. */
    private fun <T> locked(dir: File, block: () -> T): T = synchronized(inProcess) {
        dir.mkdirs()
        FileChannel.open(File(dir, "plays.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { ch ->
            ch.lock().use { block() }
        }
    }

    private val folding = Any()

    /** Runs [block] (switching to another user) with nothing being added to anybody's history meanwhile. */
    fun whileNotFolding(block: () -> Unit) = synchronized(folding) { block() }

    /**
     * Adds the waiting lines to the history, the statistics and the play counts, in the order they
     * happened. Only in the screen's process. The lines are set aside first and removed once
     * everything is saved, so a kill in between loses nothing.
     */
    fun fold() {
        if (!AppProcess.hasUi) return
        synchronized(folding) {
            PlayStats.ensureLoaded()
            ListenHistory.load()
            val dir = Store.userFile("plays.log").parentFile ?: return
            val log = File(dir, "plays.log")
            val taken = File(dir, "plays.taken")
            while (true) {
                // Left by a run that was ended halfway: some of it may be in already.
                val again = taken.isFile
                if (!again) {
                    if (!log.isFile) return
                    if (!runCatching { locked(dir) { log.renameTo(taken) } }.getOrDefault(false)) return
                }
                val lines = runCatching { taken.readLines() }.getOrElse { return }
                for (l in lines) if (l.isNotBlank()) runCatching { add(JSONObject(l), again) }
                Store.flush()
                if (!taken.delete()) return
            }
        }
    }

    private fun add(o: JSONObject, again: Boolean) {
        val title = o.optString("t"); val artist = o.optString("a")
        val at = o.optLong("at"); val whenMs = o.optLong("w", at)
        when (o.optString("r")) {
            "play" -> {
                val l = Listen(o.getString("k"), o.optLong("id", -1L), title, artist, o.optString("al"), o.optLong("d"), at, o.optLong("ms"))
                if (again && ListenHistory.has(l.key, at)) return
                ListenHistory.add(l)
                // The all-time numbers (Home's stats and Wrapped): one play, and the time so far.
                ListenStats.addPlay(title, artist, l.album, l.listenedMs, whenMs, night = o.optBoolean("n"), timer = o.optBoolean("tm"))
            }
            "time" -> {
                val isNew = ListenHistory.extend(o.getString("k"), at, o.optLong("ms"))
                if (again && !isNew) return
                ListenStats.addTime(title, artist, o.optLong("add"), whenMs)
            }
            "skip" -> ListenStats.addSkip(title, artist, at)
            "count" -> PlayStats.add(o.getString("k"))
        }
    }
}

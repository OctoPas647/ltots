package com.ltots.app.ui

import android.content.Context
import android.os.Build
import com.ltots.app.data.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Profile › Performance: how smoothly each part of LToTS draws on this phone, so the stutter
 * work can go where it's needed. Off unless switched on. It files the frame timings of
 * [Smoothness.watch] under the tab or page on screen and what it was doing (switching, scrolling,
 * anything else).
 *
 * Frames only arrive while LToTS is open and the screen is on. One small text file per day in
 * `perf/`, kept for 7 days. The FPS counter on screen ([PerfOverlay]) is a separate switch.
 */
object PerfLog {
    private const val KEEP_DAYS = 7
    private const val FLUSH_NS = 30_000_000_000L
    private const val LIVE_NS = 500_000_000L

    private val _enabled = MutableStateFlow(false)
    /** Tracking on, or off (the default). */
    val enabled: StateFlow<Boolean> = _enabled

    private val _saved = MutableStateFlow(0)
    /** Goes up each time the counts are saved, so an open Performance card shows the new ones. */
    val saved: StateFlow<Int> = _saved

    private val _overlay = MutableStateFlow(false)
    /** The FPS counter at the top of the screen. */
    val overlay: StateFlow<Boolean> = _overlay

    private var dir: File? = null
    private val recorder = PerfRecorder()
    private var today: PerfDay = PerfDay(dayOf(System.currentTimeMillis()))
    private var dirty = false
    private var lastFlushNs = 0L
    private var loaded = false

    /** Device-level facts for the shared log. */
    private var deviceLine = ""

    @Volatile private var lastScrollNs = 0L

    // The live counter: frames in the last half second.
    private var liveStartNs = 0L
    private var liveFrames = 0
    private var liveCostNs = 0L
    @Volatile private var lastFrameNs = 0L
    @Volatile private var liveFps = 0
    @Volatile private var liveHz = 0

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        loaded = true
        val d = File(Store.rootDir, "perf").apply { mkdirs() }
        dir = d
        runCatching {
            val s = File(d, "settings.txt").takeIf { it.exists() }?.readLines().orEmpty()
            _enabled.value = s.any { it == "enabled=1" }
            _overlay.value = s.any { it == "overlay=1" }
        }
        recorder.version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
        deviceLine = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
        dropOld(d)
        today = readDay(d, today.day) ?: PerfDay(today.day)
    }

    fun setEnabled(on: Boolean) { _enabled.value = on; saveSettings() }
    fun setOverlay(on: Boolean) { _overlay.value = on; saveSettings() }

    private fun saveSettings() {
        val d = dir ?: return
        Store.writeLater(File(d, "settings.txt")) { settingsText(_enabled.value, _overlay.value) }
    }

    private fun settingsText(enabled: Boolean, overlay: Boolean) = "enabled=${if (enabled) 1 else 0}\noverlay=${if (overlay) 1 else 0}\n"

    /** Switches tracking off in what's saved, before [init] reads it (see PowerMigration). */
    internal fun switchOffSaved() {
        val f = File(File(Store.rootDir, "perf"), "settings.txt")
        if (f.exists()) Store.writeFileNow(f, settingsText(enabled = false, overlay = f.readLines().any { it == "overlay=1" }))
    }

    // ---- what the app is doing (main thread) ----------------------------------------------

    /** The tab or page on screen now ("Library", "EQ", "Look"…). */
    @Synchronized
    fun enter(area: String) = recorder.enter(area, System.nanoTime())

    /** The tab pages are being swiped or are springing to a page. */
    @Synchronized
    fun moving(on: Boolean) = recorder.moving(on, System.nanoTime())

    /** The Smoothness level in use ("Balanced (Automatic)"). */
    @Synchronized
    fun smoothness(level: String) { recorder.smooth = level }

    /** A list or page just moved. Called on every scroll step, so it's only a write. */
    fun scrolled() { lastScrollNs = System.nanoTime() }

    // ---- frames (the frame-timing thread) ----------------------------------------------------

    /** One frame drawn: [totalNs] from input to on screen, [deadlineNs] what the screen allowed. */
    fun frame(totalNs: Long, deadlineNs: Long) {
        if (deadlineNs <= 0) return
        val now = System.nanoTime()
        if (_overlay.value) live(now, totalNs, deadlineNs)
        if (!_enabled.value) return
        val flush: Boolean
        synchronized(this) {
            recorder.frame(now, totalNs, deadlineNs, now - lastScrollNs < PerfRecorder.SCROLL_NS, System.currentTimeMillis(), today)
            dirty = true
            if (lastFlushNs == 0L) lastFlushNs = now
            flush = now - lastFlushNs > FLUSH_NS
        }
        if (flush) flush()
    }

    private fun live(now: Long, totalNs: Long, deadlineNs: Long) {
        lastFrameNs = now
        if (liveStartNs == 0L || now - liveStartNs > LIVE_NS * 3) { liveStartNs = now; liveFrames = 0; liveCostNs = 0L }
        liveFrames++
        liveCostNs += ((totalNs + deadlineNs - 1) / deadlineNs).coerceAtLeast(1) * deadlineNs
        if (now - liveStartNs >= LIVE_NS && liveCostNs > 0) {
            liveFps = (liveFrames * 1e9 / liveCostNs).toInt()
            liveHz = (1e9 / deadlineNs).toInt()
            liveStartNs = now; liveFrames = 0; liveCostNs = 0L
        }
    }

    /** For the counter: frames per second and refresh rate right now, or null while nothing draws. */
    fun liveNow(): Pair<Int, Int>? =
        if (lastFrameNs == 0L || System.nanoTime() - lastFrameNs > 800_000_000L) null else liveFps to liveHz

    // ---- saving ------------------------------------------------------------------------------

    /** Writes today's counts now (every 30 s while drawing, and when LToTS leaves the screen). */
    fun flush() {
        val d = dir ?: return
        val (day, text) = synchronized(this) {
            val now = System.nanoTime()
            val settled = recorder.settle(now, today)
            lastFlushNs = now
            val dayNow = dayOf(System.currentTimeMillis())
            val wasDirty = dirty || settled
            dirty = false
            val out = if (wasDirty) today.day to today.toText() else null
            if (dayNow != today.day) {
                today = PerfDay(dayNow)
                dropOld(d)
            }
            out ?: return
        }
        runCatching { Store.writeFileNow(File(d, "$day.txt"), text) }
        _saved.value++
    }

    /** The last 7 days, oldest first (today as it is right now). */
    fun days(): List<PerfDay> {
        val d = dir ?: return emptyList()
        val now = synchronized(this) { today.copy() }
        val files = d.listFiles { f -> f.name.matches(DAY_FILE) }.orEmpty()
            .map { it.name.removeSuffix(".txt") }.filter { it != now.day }.sorted()
        return files.mapNotNull { readDay(d, it) } + listOf(now).filterNot { it.isEmpty }
    }

    val version: String get() = recorder.version

    /** Deletes every day's counts. */
    @Synchronized
    fun clear() {
        today = PerfDay(today.day)
        dirty = false
        dir?.listFiles { f -> f.name.matches(DAY_FILE) }?.forEach { it.delete() }
    }

    /** The whole log as text, for Share log: per version and Smoothness level, then the slowest moments. */
    fun shareText(): String {
        val days = days()
        val clock = SimpleDateFormat("d MMM HH:mm:ss", Locale.ROOT)
        return buildString {
            append("LToTS performance log\n")
            append("Phone: ").append(deviceLine).append('\n')
            append("Now: LToTS ").append(recorder.version).append(", Smoothness ").append(recorder.smooth).append('\n')
            append("Days: ").append(days.joinToString { it.day }.ifEmpty { "none" }).append('\n')
            append("fps = frames per second delivered while drawing (of the screen's Hz); stutter = a frame 3x the deadline or longer; worst = slowest frame.\n")
            val groups = days.flatMap { it.rows.values }.groupBy { it.version to it.smooth }
            for ((g, rows) in groups.entries.sortedWith(compareBy({ it.key.first }, { it.key.second }))) {
                append("\n== ").append(g.first).append(" · Smoothness ").append(g.second).append(" ==\n")
                perfSummary(listOf(PerfDay("").also { d -> rows.forEach { d.merge(it) } })).forEach { r ->
                    append(r.title).append(": ").append(r.describe()).append(" · ").append(r.dropped).append(" late\n")
                }
            }
            val moments = days.flatMap { it.moments }.sortedByDescending { it.ms }.take(40)
            if (moments.isNotEmpty()) {
                append("\n== Slowest moments ==\n")
                moments.forEach { m ->
                    append(clock.format(Date(m.atMs))).append("  ").append(m.ms).append(" ms  ")
                    append(m.area).append(if (m.kind == PerfKind.SWITCH) "" else " (${m.kind.label})").append('\n')
                }
            }
        }
    }

    private val DAY_FILE = Regex("""\d{4}-\d{2}-\d{2}\.txt""")

    private fun dayOf(ms: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(ms))

    private fun readDay(d: File, day: String): PerfDay? = runCatching {
        val f = File(d, "$day.txt")
        if (f.exists()) PerfDay.parse(day, f.readText()) else null
    }.getOrNull()

    /** Removes days older than a week. */
    private fun dropOld(d: File) {
        val oldest = dayOf(System.currentTimeMillis() - (KEEP_DAYS - 1) * 86_400_000L)
        d.listFiles { f -> f.name.matches(DAY_FILE) }?.forEach { f ->
            if (f.name.removeSuffix(".txt") < oldest) f.delete()
        }
    }
}

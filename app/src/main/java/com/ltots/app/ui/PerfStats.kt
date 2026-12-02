package com.ltots.app.ui

/*
 * The counting behind Profile › Performance (see PerfLog): pure code, no Android, so it can be
 * tested on the desktop. Times are in nanoseconds unless a name says otherwise.
 */

/** What the app was doing while it drew the frames. */
enum class PerfKind(val label: String) {
    /** Going from one tab or page to another (the slide or fade between them). */
    SWITCH("switching"),
    /** A list or page moving under the finger or after a flick. */
    SCROLL("scrolling"),
    /** Anything else that redraws: animations, the playing song, the moving background. */
    OTHER("on screen"),
}

/**
 * Frames drawn in one [area] while doing one [kind] of thing, at one Smoothness level, in one
 * app version. Only frames the app actually draws count; a still screen draws none.
 */
class PerfRow(val area: String, val kind: PerfKind, val smooth: String, val version: String) {
    /** Frames drawn. */
    var frames = 0L
    /** Frames that missed the screen's deadline (each shows one refresh late). */
    var dropped = 0L
    /** Frames that took 3× the deadline or more: a hitch you can see. */
    var stutters = 0L
    /** The slowest frame. */
    var worstNs = 0L
    /** Screen time the frames really took, rounded up to whole refreshes. */
    var costNs = 0L
    /** Screen time they would have taken with none late (one refresh each). */
    var budgetNs = 0L
    /** How many separate switches (for [PerfKind.SWITCH]). */
    var events = 0L

    val key: String get() = key(area, kind, smooth, version)

    /** Frames per second actually delivered while drawing. */
    val avgFps: Double get() = if (costNs > 0) frames * 1e9 / costNs else 0.0
    /** The screen's refresh rate meanwhile. */
    val hz: Double get() = if (budgetNs > 0) frames * 1e9 / budgetNs else 0.0
    /** Stutters per 1000 frames: what the list is sorted by. */
    val stutterRate: Double get() = if (frames > 0) stutters * 1000.0 / frames else 0.0
    val worstMs: Int get() = ((worstNs + 500_000) / 1_000_000).toInt()

    fun add(totalNs: Long, deadlineNs: Long) {
        frames++
        if (totalNs > deadlineNs) dropped++
        if (totalNs >= deadlineNs * 3) stutters++
        if (totalNs > worstNs) worstNs = totalNs
        val refreshes = ((totalNs + deadlineNs - 1) / deadlineNs).coerceAtLeast(1)
        costNs += refreshes * deadlineNs
        budgetNs += deadlineNs
    }

    fun addAll(o: PerfRow) {
        frames += o.frames; dropped += o.dropped; stutters += o.stutters
        if (o.worstNs > worstNs) worstNs = o.worstNs
        costNs += o.costNs; budgetNs += o.budgetNs; events += o.events
    }

    /** The same counts under another area, kind, level or version. */
    fun copyAs(area: String = this.area, kind: PerfKind = this.kind, smooth: String = this.smooth, version: String = this.version) =
        PerfRow(area, kind, smooth, version).also { it.addAll(this) }

    fun toLine(): String = listOf(
        "R", clean(area), kind.name, clean(smooth), clean(version),
        frames, dropped, stutters, worstNs, costNs, budgetNs, events,
    ).joinToString("\t")

    companion object {
        fun key(area: String, kind: PerfKind, smooth: String, version: String) = "$area\u0000${kind.name}\u0000$smooth\u0000$version"

        fun fromLine(parts: List<String>): PerfRow? = runCatching {
            if (parts.size < 12 || parts[0] != "R") return null
            PerfRow(parts[1], PerfKind.valueOf(parts[2]), parts[3], parts[4]).apply {
                frames = parts[5].toLong(); dropped = parts[6].toLong(); stutters = parts[7].toLong()
                worstNs = parts[8].toLong(); costNs = parts[9].toLong(); budgetNs = parts[10].toLong(); events = parts[11].toLong()
            }
        }.getOrNull()
    }
}

/** One frame slow enough to note on its own (a freeze-like hitch), with when and where. */
data class PerfMoment(val atMs: Long, val area: String, val kind: PerfKind, val ms: Int) {
    fun toLine(): String = listOf("M", atMs, clean(area), kind.name, ms).joinToString("\t")

    companion object {
        fun fromLine(parts: List<String>): PerfMoment? = runCatching {
            if (parts.size < 5 || parts[0] != "M") return null
            PerfMoment(parts[1].toLong(), parts[2], PerfKind.valueOf(parts[3]), parts[4].toInt())
        }.getOrNull()
    }
}

/** Everything counted on one day ("2026-12-02"): one small text file each. */
class PerfDay(val day: String) {
    val rows = LinkedHashMap<String, PerfRow>()
    val moments = ArrayList<PerfMoment>()

    fun row(area: String, kind: PerfKind, smooth: String, version: String): PerfRow =
        rows.getOrPut(PerfRow.key(area, kind, smooth, version)) { PerfRow(area, kind, smooth, version) }

    fun merge(r: PerfRow) = row(r.area, r.kind, r.smooth, r.version).addAll(r)

    /** Keeps the [MAX_MOMENTS] slowest moments of the day. */
    fun moment(m: PerfMoment) {
        if (moments.size < MAX_MOMENTS) { moments += m; return }
        val least = moments.indices.minByOrNull { moments[it].ms } ?: return
        if (m.ms > moments[least].ms) moments[least] = m
    }

    val isEmpty: Boolean get() = rows.isEmpty() && moments.isEmpty()

    fun toText(): String = buildString {
        rows.values.forEach { append(it.toLine()).append('\n') }
        moments.forEach { append(it.toLine()).append('\n') }
    }

    fun copy(): PerfDay = PerfDay(day).also { d ->
        rows.values.forEach { d.merge(it) }
        d.moments += moments
    }

    companion object {
        /** A frame this slow or slower is kept as a moment. */
        const val MOMENT_MS = 100
        const val MAX_MOMENTS = 40

        fun parse(day: String, text: String): PerfDay = PerfDay(day).also { d ->
            text.lineSequence().forEach { line ->
                val parts = line.split('\t')
                when (parts.firstOrNull()) {
                    "R" -> PerfRow.fromLine(parts)?.let { d.merge(it) }
                    "M" -> PerfMoment.fromLine(parts)?.let { d.moment(it) }
                }
            }
        }
    }
}

/**
 * Turns the stream of frames into [PerfDay] rows. Told where the app is ([enter]) and whether the
 * tabs are being swiped ([moving]); every frame says whether a list scrolled just before it.
 *
 * Frames of a switch are held until the switch is over, so they're filed under where it went:
 * "Home → Library", also when a swipe only decides its page half-way.
 */
class PerfRecorder {
    var area: String = "Home"
        private set
    var smooth: String = "?"
    var version: String = "?"

    private var switchFrom: String? = null
    private var switchUntilNs = 0L
    private var swiping = false
    private val held = PerfRow("", PerfKind.SWITCH, "", "")
    private val heldMoments = ArrayList<Pair<Long, Int>>()

    /** The app is now showing [to] (a tab, a page, Look, History…). */
    fun enter(to: String, nowNs: Long) {
        if (to == area) return
        if (switchFrom == null) switchFrom = area
        area = to
        switchUntilNs = maxOf(switchUntilNs, nowNs + SWITCH_NS)
    }

    /** The tab pages are being swiped (or are springing to a page). */
    fun moving(on: Boolean, nowNs: Long) {
        swiping = on
        if (on) { if (switchFrom == null) switchFrom = area }
        else switchUntilNs = maxOf(switchUntilNs, nowNs + SWITCH_NS)
    }

    private fun switching(nowNs: Long) = switchFrom != null && (swiping || nowNs < switchUntilNs)

    /** Files a finished switch's frames under "from → to"; true when something was added. */
    fun settle(nowNs: Long, day: PerfDay): Boolean {
        val from = switchFrom ?: return false
        if (switching(nowNs)) return false
        switchFrom = null
        if (held.frames == 0L) { heldMoments.clear(); return false }
        val label = if (from == area) "Swipe on $area" else "$from → $area"
        day.merge(held.copyAs(area = label, smooth = smooth, version = version).also { it.events = 1 })
        heldMoments.forEach { (at, ms) -> day.moment(PerfMoment(at, label, PerfKind.SWITCH, ms)) }
        heldMoments.clear()
        held.frames = 0; held.dropped = 0; held.stutters = 0; held.worstNs = 0; held.costNs = 0; held.budgetNs = 0; held.events = 0
        return true
    }

    /** One frame drawn at [nowNs] that took [totalNs] against a [deadlineNs] budget. */
    fun frame(nowNs: Long, totalNs: Long, deadlineNs: Long, scrolling: Boolean, wallMs: Long, day: PerfDay) {
        if (deadlineNs <= 0 || totalNs <= 0) return
        settle(nowNs, day)
        val ms = (totalNs / 1_000_000).toInt()
        if (switching(nowNs)) {
            held.add(totalNs, deadlineNs)
            if (ms >= PerfDay.MOMENT_MS) heldMoments += wallMs to ms
            return
        }
        val kind = if (scrolling) PerfKind.SCROLL else PerfKind.OTHER
        day.row(area, kind, smooth, version).add(totalNs, deadlineNs)
        if (ms >= PerfDay.MOMENT_MS) day.moment(PerfMoment(wallMs, area, kind, ms))
    }

    companion object {
        /** How long after a page change its frames still count as the switch (the slide-in). */
        const val SWITCH_NS = 700_000_000L
        /** A frame within this long after a list moved counts as scrolling. */
        const val SCROLL_NS = 250_000_000L
    }
}

/** Areas and labels go into a tab-separated file: no tabs or line breaks inside them. */
private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

/**
 * Rows added up per area and kind (over days, levels and versions), slowest first: most stutters
 * per 1000 frames, then the slowest single frame.
 */
fun perfSummary(days: List<PerfDay>, version: String? = null): List<PerfRow> {
    val sum = LinkedHashMap<String, PerfRow>()
    for (d in days) for (r in d.rows.values) {
        if (version != null && r.version != version) continue
        sum.getOrPut(r.area + "\u0000" + r.kind.name) { PerfRow(r.area, r.kind, "", "") }.addAll(r)
    }
    return sum.values.sortedWith(compareByDescending<PerfRow> { it.stutterRate }.thenByDescending { it.worstNs })
}

/** One row as people read it: "112 fps of 120 · 4 stutters in 2,300 frames · worst 140 ms". */
fun PerfRow.describe(): String = buildString {
    append("%.0f fps of %.0f".format(java.util.Locale.ROOT, avgFps, hz))
    append(" · ").append(stutters).append(if (stutters == 1L) " stutter" else " stutters")
    append(" in ").append("%,d".format(java.util.Locale.ROOT, frames)).append(if (frames == 1L) " frame" else " frames")
    append(" · worst ").append(worstMs).append(" ms")
    if (kind == PerfKind.SWITCH && events > 0) append(" · ").append(events).append(if (events == 1L) " time" else " times")
}

/** "Library · scrolling", "Home → Library", "Playing". */
val PerfRow.title: String get() = when (kind) {
    PerfKind.SWITCH -> area
    PerfKind.SCROLL -> "$area · scrolling"
    PerfKind.OTHER -> area
}

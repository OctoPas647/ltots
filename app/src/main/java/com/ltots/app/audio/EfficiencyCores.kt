package com.ltots.app.audio

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import androidx.annotation.RequiresApi

/**
 * Background playback on the phone's efficiency cores.
 *
 * While LToTS isn't on screen, the audio thread (where the EQ, pitch and speed run) is pinned
 * to the lowest-capacity cluster of cores (at least two): the work is a steady trickle that never
 * needs a big core, and a small core does the same work for less energy. With LToTS back on
 * screen it gets its own cores back, so slider moves stay instant.
 *
 * Two layers, both best-effort:
 *  - **Affinity** (native, every Android version): the thread may only be scheduled on those
 *    cores. Phones with one kind of core, or where the app isn't allowed, simply skip it. Where
 *    Android itself keeps LToTS off the fast cores while it's out of sight, the thread is on them
 *    already ([alreadyRestricted]): nothing is moved, and it counts.
 *  - **ADPF power-efficiency hint** (Android 15+): tells the system's power HAL this thread
 *    prefers efficiency over speed, which also keeps its clock low on the cores it does use.
 *    Phones only follow it for a session that says how long its work really takes, so that's
 *    reported once every [REPORT_BLOCKS] blocks ([onBlockDone]). The session exists only while
 *    LToTS processes the sound: it's closed when the audio chip takes over, when the music
 *    pauses, and when the player goes ([setWorking]).
 *
 * **Safety valve:** should the small cores be too slow for what's asked (a pitch change with the
 * best engine on a weak phone), the phone's audio output runs dry. When that happens
 * [UNDERRUNS_TO_WIDEN] times while pinned, the thread gets all its cores back for the rest of the
 * song ([onNewSong]).
 *
 * The audio thread applies changes itself (a thread can only be moved reliably from inside): when
 * it next processes a block, or, since with nothing to process none may come, when [poke] has it
 * look. So nothing here blocks the main thread. Pre-render and
 * indexing threads are pinned for good when they start ([NativeDsp.THREAD_BACKGROUND]).
 */
object EfficiencyCores {
    /** Work is reported once every this many blocks (about half a second of music). */
    internal const val REPORT_BLOCKS = 24
    /** The output ran dry in this many stretches of [REPORT_BLOCKS] blocks: the small cores can't keep up. */
    internal const val UNDERRUNS_TO_WIDEN = 2
    /**
     * The work of a stretch should take at most this part of the time the stretch plays: far from
     * running dry, with no reason to hurry.
     */
    private const val TARGET_PART = 4
    /** Until the first report says how much music a stretch holds. */
    private const val FIRST_TARGET_NS = 100_000_000L

    /** An ADPF session (Android's own can't be made in tests). Used under [lock] only. */
    internal interface Hint {
        fun preferEfficiency()
        fun target(ns: Long)
        fun report(ns: Long)
        fun close()
    }

    // What the phone does, replaceable in tests.
    /** Moves the calling thread; returns what [NativeDsp.setThreadEfficiency] does. */
    @Volatile internal var pin: (Boolean) -> Int = ::pinNative
    /** Opens a session for the thread with this id, or null if the phone has none. */
    @Volatile internal var openHint: (Int, Long) -> Hint? = ::openAdpf
    /** Whether the last move found the thread kept there by Android already (asked on that thread). */
    @Volatile internal var restricted: () -> Boolean = ::restrictedNative
    /** Has the audio thread call [onAudioThread] soon; called whenever there's something new for it. Any thread. */
    @Volatile internal var poke: (() -> Unit)? = null
    /** How often the player's audio output has run dry (since it was made). */
    @Volatile internal var underruns: () -> Int = { ScreenOffBuffer.underruns() }

    private var appContext: Context? = null
    @Volatile private var wanted = false
    @Volatile private var generation = 0
    /** LToTS is processing sound that's being played. */
    @Volatile private var working = false
    /** The small cores were too slow for this song. */
    @Volatile private var widened = false

    // Only touched on the audio thread.
    private var appliedGen = -1
    private var appliedThread: Thread? = null
    private var blocks = 0
    private var workNs = 0L
    private var audioNs = 0L
    private var lastUnderruns = -1
    private var dryStretches = 0

    /** Guards [hint]: the audio thread opens it and reports to it, any thread may close it. */
    private val lock = Any()
    private var hint: Hint? = null
    private var hintTargetNs = 0L

    /** What the last change returned (cores now usable, 0 nothing to do, < 0 refused). For the stats card and tests. */
    @Volatile var lastResult = 0; private set
    /** Whether the audio thread is on the efficiency cores right now. */
    @Volatile var audioThreadEfficient = false; private set
    /** Whether it's there because Android keeps it off the fast cores, rather than pinned by LToTS. */
    @Volatile var alreadyRestricted = false; private set
    /** For diagnostics: where the audio thread is, in a few words. */
    val summary: String get() = when {
        !wanted -> "all cores (LToTS on screen)"
        widened -> "all cores (the small ones were too slow for this song)"
        audioThreadEfficient && alreadyRestricted -> "$lastResult efficiency cores (kept there by Android)"
        audioThreadEfficient -> "$lastResult efficiency cores"
        lastResult < 0 -> "not allowed to move (error ${-lastResult})"
        else -> "one kind of core"
    }
    /** Whether the small cores turned out too slow for this song, so it has them all. */
    val isWidened: Boolean get() = widened

    /** How many efficiency cores the phone has (0: one kind of core, nothing to pin). */
    val efficiencyCores: Int by lazy { if (NativeDsp.available) runCatching { NativeDsp.efficiencyCoreCount() }.getOrDefault(0) else 0 }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Background playback (true) or LToTS on screen (false). Applied by the audio thread. */
    fun setEfficient(on: Boolean) {
        if (on == wanted) return
        wanted = on
        generation++
        poke?.invoke()
    }

    val isEfficientWanted: Boolean get() = wanted

    /**
     * Whether LToTS is processing sound that's playing now: not while paused, not while the audio
     * chip plays by itself, not without a player. The ADPF session goes at once when it isn't, and
     * comes back with the next block processed after it is again. Any thread.
     */
    fun setWorking(on: Boolean) {
        if (on == working) return
        working = on
        generation++
        if (!on) closeHint()
        poke?.invoke()
    }

    /** A song starts: it's given a fresh try on the efficiency cores. Any thread. */
    fun onNewSong() {
        if (!widened) return
        widened = false
        generation++
        poke?.invoke()
    }

    /**
     * Called by the player's first audio processor for every block, and by [poke]: brings this
     * thread in line with [setEfficient] and [setWorking]. Costs two field reads when nothing changed.
     */
    fun onAudioThread() {
        val g = generation
        val t = Thread.currentThread()
        if (g == appliedGen && t === appliedThread) return
        if (t !== appliedThread) closeHint() // a new player thread: the old session was for another
        appliedGen = g
        appliedThread = t
        startStretch()
        lastUnderruns = -1
        dryStretches = 0
        apply()
    }

    private fun apply() {
        val on = wanted && !widened
        lastResult = pin(on)
        alreadyRestricted = on && lastResult > 0 && restricted()
        audioThreadEfficient = on && lastResult > 0
        com.ltots.app.CrashReport.note("audio thread", summary)
        if (on && working) openSession() else closeHint()
    }

    private fun startStretch() { blocks = 0; workNs = 0; audioNs = 0 }

    /** Whether the time blocks take is of use now: if not, nobody needs to look at the clock. */
    val measuring: Boolean get() = working && wanted && !widened

    /** More work on the block going through, by a later stage (pitch and speed). Audio thread. */
    fun addWork(ns: Long) { workNs += ns }

    /**
     * The first stage is done with a block that plays for [blockAudioNs], in [ns]. Every
     * [REPORT_BLOCKS] blocks the work is reported and the output checked; otherwise it only adds
     * up. Audio thread.
     */
    fun onBlockDone(ns: Long, blockAudioNs: Long) {
        // The stretch ends here rather than after the last block, whose later stages are still to come.
        if (blocks >= REPORT_BLOCKS) {
            report()
            startStretch()
            checkUnderruns()
        }
        blocks++
        workNs += ns
        audioNs += blockAudioNs
    }

    private fun report() = synchronized(lock) {
        val h = hint ?: return@synchronized
        if (workNs <= 0 || audioNs <= 0) return@synchronized
        val target = (audioNs / TARGET_PART).coerceAtLeast(1)
        // (Songs differ in how long their blocks are; within one it stays the same.)
        if (kotlin.math.abs(target - hintTargetNs) > hintTargetNs / 8) {
            hintTargetNs = target
            runCatching { h.target(target) }
        }
        runCatching { h.report(workNs) }
    }

    private fun checkUnderruns() {
        val now = underruns()
        val before = lastUnderruns
        lastUnderruns = now
        // Fewer than before: a new output, counting from nothing.
        if (before < 0 || now <= before || !audioThreadEfficient) return
        if (++dryStretches < UNDERRUNS_TO_WIDEN) return
        widened = true
        apply()
    }

    private fun openSession() = synchronized(lock) {
        // (Checked in here too: the music may have been paused this very moment.)
        if (hint != null || !working) return@synchronized
        hintTargetNs = FIRST_TARGET_NS
        hint = runCatching { openHint(Process.myTid(), FIRST_TARGET_NS) }.getOrNull()?.also { runCatching { it.preferEfficiency() } }
    }

    private fun closeHint() = synchronized(lock) {
        runCatching { hint?.close() }
        hint = null
    }

    private fun pinNative(on: Boolean): Int {
        if (on) ThreadPins.used = true
        return if (NativeDsp.available) runCatching { NativeDsp.setThreadEfficiency(on) }.getOrDefault(0) else 0
    }

    private fun restrictedNative(): Boolean = NativeDsp.available && runCatching { NativeDsp.restrictedBySystem() }.getOrDefault(false)

    private fun openAdpf(tid: Int, targetNs: Long): Hint? {
        if (Build.VERSION.SDK_INT < 35) return null
        val session = appContext?.getSystemService(PerformanceHintManager::class.java)
            ?.createHintSession(intArrayOf(tid), targetNs) ?: return null
        return Adpf(session)
    }

    @RequiresApi(35)
    private class Adpf(private val s: PerformanceHintManager.Session) : Hint {
        override fun preferEfficiency() = s.setPreferPowerEfficiency(true)
        override fun target(ns: Long) = s.updateTargetWorkDuration(ns)
        override fun report(ns: Long) = s.reportActualWorkDuration(ns)
        override fun close() = s.close()
    }

    /** For tests: as when nothing has played yet, with the phone's own parts back in place. */
    internal fun resetForTest() {
        closeHint()
        pin = ::pinNative
        restricted = ::restrictedNative
        poke = null
        alreadyRestricted = false
        openHint = ::openAdpf
        underruns = { ScreenOffBuffer.underruns() }
        wanted = false; working = false; widened = false
        generation = 0; appliedGen = -1; appliedThread = null
        lastUnderruns = -1; dryStretches = 0; lastResult = 0; audioThreadEfficient = false
        startStretch()
    }
}

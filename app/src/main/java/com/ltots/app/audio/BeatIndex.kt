package com.ltots.app.audio

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.LruCache
import com.ltots.app.identify.AiModels
import com.ltots.app.identify.ClipLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * The beats of each song, worked out once and kept on the phone (like the waveforms), so the
 * cover moves exactly on the beat. Only the song that's playing is done, only while its cover is
 * on screen with Move with the beat on (and has been for a few seconds), and with the fast classic tracker.
 * The beat AI hears a song only when asked to (Look > Move with the beat).
 */
object BeatIndex {
    private const val MAGIC = 0x4C544254 // "LTBT"
    private const val VERSION = 1
    /** Longest audio looked at (an hour-long mix only gets its first 30 minutes). */
    private const val MAX_SECONDS = 30 * 60

    /** How long a song's cover has to stay on screen before its beats are worked out. */
    private const val STAY_MS = 8_000L

    private lateinit var root: File
    private val memory = LruCache<String, BeatMap>(8)
    private val lock = Mutex()
    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            // Efficiency cores for good, and its FFTs stop the moment the screen goes off
            // (unless charging): a half-done map is dropped, never saved, and redone later.
            NativeDsp.markCurrentThread(NativeDsp.THREAD_BACKGROUND or NativeDsp.THREAD_NON_ESSENTIAL)
            r.run()
        }, "ltots-beats").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread + com.ltots.app.CrashReport.guard("beats"))
    private val pending = HashMap<String, kotlinx.coroutines.Job>()

    private val _ready = MutableStateFlow(0)
    /** Goes up whenever a song's beats become ready. */
    val ready: StateFlow<Int> = _ready

    fun init(context: Context) {
        root = File(context.filesDir, "ltots/beats").apply { mkdirs() }
    }

    val aiInstalled: Boolean
        get() = AiModels.isInstalled(AiModels.Model.BEAT_NET) && AiModels.isInstalled(AiModels.Model.BEAT_MEL)

    private fun key(uri: Uri) = MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    private fun file(uri: Uri) = File(root, key(uri) + ".beats")

    /** The song's beats if they're in memory (cheap, for every frame). */
    fun peek(uri: Uri): BeatMap? = memory.get(uri.toString())

    /** Whether the song is done — by the AI when [byAi]. */
    fun has(uri: Uri, byAi: Boolean = false): Boolean = (peek(uri) ?: load(uri))?.let { !byAi || it.byAi } ?: false

    fun load(uri: Uri): BeatMap? {
        memory.get(uri.toString())?.let { return it }
        val f = file(uri)
        if (!f.exists()) return null
        val m = runCatching {
            DataInputStream(f.inputStream().buffered()).use { s ->
                require(s.readInt() == MAGIC && s.readInt() == VERSION)
                val byAi = s.readBoolean()
                val n = s.readInt()
                fun floats() = FloatArray(n) { s.readFloat() }
                val times = floats(); val song = floats(); val lows = floats(); val mids = floats(); val highs = floats()
                val down = BooleanArray(n) { s.readBoolean() }
                BeatMap(times, song, lows, mids, highs, down, byAi)
            }
        }.getOrNull()
        if (m == null) { f.delete(); return null }
        memory.put(uri.toString(), m)
        return m
    }

    private fun save(uri: Uri, m: BeatMap) {
        val f = file(uri)
        val tmp = File(root, f.name + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { s ->
            s.writeInt(MAGIC); s.writeInt(VERSION); s.writeBoolean(m.byAi); s.writeInt(m.size)
            for (a in listOf(m.times, m.song, m.lows, m.mids, m.highs)) for (v in a) s.writeFloat(v)
            for (d in m.downbeat) s.writeBoolean(d)
        }
        tmp.renameTo(f)
    }

    /** Works out [uri]'s beats in the background, unless they're there: the classic way, or by the AI with [useAi]. */
    fun request(context: Context, uri: Uri, useAi: Boolean = false) {
        if (useAi && !aiInstalled || !SpectrumIndex.canIndex(uri)) return
        val app = context.applicationContext
        val tag = "$uri|$useAi"
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // It takes decoding the whole song once more: not for one that's only skipped past, or a
                // look at the page. The cover listens to the live sound until then.
                if (!useAi && load(uri) == null) kotlinx.coroutines.delay(STAY_MS)
                build(app, uri, useAi)
            } finally {
                val me = coroutineContext[kotlinx.coroutines.Job]
                synchronized(pending) { if (pending[tag] === me) pending.remove(tag) }
                if (useAi) _aiBusy.compareAndSet(uri, null)
            }
        }
        synchronized(pending) {
            if (pending[tag]?.isActive == true) { job.cancel(); return }
            // Only the playing song's are wanted. (What the AI was asked to hear by hand, it finishes.)
            if (!useAi) pending.entries.filter { it.key.endsWith("|false") }.forEach { it.value.cancel() }
            pending[tag] = job
            if (useAi) _aiBusy.value = uri
            job.start()
        }
    }

    /** The cover of [uri] isn't on screen any more: beats that aren't finished are dropped at once. */
    fun cancel(uri: Uri) = synchronized(pending) { pending.remove("$uri|false") }?.cancel()

    /** Whether [uri]'s beats are being worked out for the screen. (For tests.) */
    internal fun isWorkingOn(uri: Uri): Boolean = synchronized(pending) { pending["$uri|false"]?.isActive == true }

    private val _aiBusy = MutableStateFlow<Uri?>(null)
    /** The song the beat AI is listening to right now. */
    val aiBusy: StateFlow<Uri?> = _aiBusy

    /**
     * Works out [uri]'s beats if they aren't there yet — and, with [useAi] and the AI downloaded,
     * redoes classic ones with the AI. Runs on the caller's coroutine; use [request] from the UI.
     */
    suspend fun build(context: Context, uri: Uri, useAi: Boolean = false): BeatMap? = lock.withLock {
        val have = load(uri)
        val ai = useAi && aiInstalled
        if (have != null && (have.byAi || !ai)) return have
        // Screen off (not charging): don't even decode; it's redone when the screen is back.
        if (NativeDsp.beatsSuspended) return have
        // (Off the efficiency cores again before handing over, see [ThreadPins].)
        withContext(thread) { ThreadPins.background {
            val pcm = runCatching {
                ClipLoader.decode(context, uri, maxSeconds = MAX_SECONDS, outRate = BeatTracker.RATE, normalized = false)
            }.getOrNull() ?: return@withContext have
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            var map = have
            if (map == null && !ai) {
                map = runCatching { BeatTracker.classic(pcm) }.getOrNull()
                if (map != null) publish(uri, map)
            }
            if (ai && !NativeDsp.beatsSuspended) {
                val better = runCatching {
                    BeatTracker.Ai(AiModels.file(AiModels.Model.BEAT_MEL), AiModels.file(AiModels.Model.BEAT_NET)).use { BeatTracker.withAi(it, pcm) }
                }.getOrNull()
                    // (The AI couldn't: better the classic beats than none.)
                    ?: if (map == null) runCatching { BeatTracker.classic(pcm) }.getOrNull() else null
                if (better != null) { publish(uri, better); map = better }
            }
            map
        } }
    }

    private fun publish(uri: Uri, m: BeatMap) {
        save(uri, m)
        memory.put(uri.toString(), m)
        _ready.value++
    }
}

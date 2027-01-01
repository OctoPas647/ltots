package com.ltots.app.download

import android.content.Context
import android.os.SystemClock
import com.ltots.app.R
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * yt-dlp that stays running for a while, for asking about one song after another.
 *
 * The library starts Python anew for every question, and loading yt-dlp takes longer than YouTube does
 * to answer. Here one Python answers them all (res/raw/ytdlp_warm.py). It waits without using the
 * processor, and after [IDLE_MS] without a question it's ended, so it holds no memory either.
 *
 * The same yt-dlp, options and cache as everywhere else ([Engine]). If it can't be started, whoever
 * asked uses the usual way.
 */
internal object WarmYtDlp {
    private const val IDLE_MS = 60_000L
    private const val ANSWER_MS = 40_000L
    private const val STALL_MS = 60_000L

    /** yt-dlp answered, and the answer is no (the song is gone, blocked…): asking another way is no use. */
    class Refused(message: String) : IOException(message) {
        /** YouTube wants to see a person first: no song works from this connection for now, whichever way it's asked for. */
        val botCheck: Boolean get() = isBotCheck(message)
    }

    fun isBotCheck(message: String?): Boolean = message != null && ("not a bot" in message || "Sign in to confirm" in message)

    private class Running(val process: Process) {
        val waiting = ConcurrentHashMap<Long, CompletableFuture<JSONObject>>()
        val progress = ConcurrentHashMap<Long, (Float) -> Unit>()
        @Volatile var usedAt = SystemClock.elapsedRealtime()
        @Volatile var over = false
        val said = StringBuilder()
        fun end() {
            over = true
            runCatching { process.outputStream.close() }
            process.destroy()
            val e = IOException("yt-dlp stopped: ${synchronized(said) { said.takeLast(800) }}")
            waiting.values.toList().forEach { it.completeExceptionally(e) }
        }
    }

    private var running: Running? = null
    private val ids = AtomicLong()

    /** Gets it going (the engine has to be unpacked already), for a question that's about to come. */
    @Synchronized
    fun warmUp(context: Context): Boolean = runCatching { get(context.applicationContext) }.isSuccess

    /** What yt-dlp says about [url], asked with [args]. Waits for the answer. */
    fun info(context: Context, url: String, args: List<String>): JSONObject {
        val r = synchronized(this) { get(context.applicationContext) }
        val id = ids.incrementAndGet()
        val answer = CompletableFuture<JSONObject>()
        r.waiting[id] = answer
        try {
            r.usedAt = SystemClock.elapsedRealtime()
            send(r, JSONObject().put("id", id).put("url", url).put("args", JSONArray(common(context) + args)))
            val a = answer.get(ANSWER_MS, TimeUnit.MILLISECONDS)
            a.optJSONObject("info")?.let { return it }
            throw Refused(a.optString("error").ifBlank { "yt-dlp gave no answer" })
        } catch (e: TimeoutException) {
            // Stuck: the next question gets a new one.
            r.end()
            throw IOException("yt-dlp didn't answer in ${ANSWER_MS / 1000} s", e)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            r.waiting.remove(id)
            r.usedAt = SystemClock.elapsedRealtime()
        }
    }

    private val downloads = ConcurrentHashMap<String, Pair<Running, Long>>()

    /**
     * Downloads and tags the song described in [infoFile], with yt-dlp's [args]. [name]: to [cancel] it by.
     * Waits until it's done; given up when nothing has moved for [STALL_MS].
     */
    fun download(context: Context, name: String, infoFile: File, args: List<String>, onProgress: (Float) -> Unit) {
        val r = synchronized(this) { get(context.applicationContext) }
        val id = ids.incrementAndGet()
        val answer = CompletableFuture<JSONObject>()
        val movedAt = AtomicLong(SystemClock.elapsedRealtime())
        r.waiting[id] = answer
        r.progress[id] = { movedAt.set(SystemClock.elapsedRealtime()); if (it >= 0f) onProgress(it) }
        downloads[name] = r to id
        try {
            send(r, JSONObject().put("id", id).put("load", infoFile.absolutePath).put("args", JSONArray(common(context) + listOf(
                "--ffmpeg-location", File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").absolutePath) + args)))
            while (true) {
                val a = try {
                    answer.get(1, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                    if (!downloads.containsKey(name)) throw YoutubeDL.CanceledException()
                    if (SystemClock.elapsedRealtime() - movedAt.get() > STALL_MS) { tellCancel(r, id); throw IOException("The download stopped moving") }
                    continue
                }
                if (!downloads.containsKey(name)) throw YoutubeDL.CanceledException()
                if (a.optBoolean("done")) return
                throw Refused(a.optString("error").ifBlank { "yt-dlp gave no answer" })
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            tellCancel(r, id)
            throw e
        } finally {
            r.waiting.remove(id); r.progress.remove(id); downloads.remove(name)
            r.usedAt = SystemClock.elapsedRealtime()
        }
    }

    /** Stops the downloads whose name starts with [name]. */
    fun cancel(name: String) = downloads.keys.filter { it.startsWith(name) }.forEach { n -> downloads.remove(n)?.let { (r, id) -> tellCancel(r, id) } }

    private fun tellCancel(r: Running, id: Long) { runCatching { send(r, JSONObject().put("cancel", id)) } }

    private fun send(r: Running, o: JSONObject) {
        synchronized(r) { r.process.outputStream.apply { write((o.toString() + "\n").toByteArray()); flush() } }
        if (r.over) throw IOException("yt-dlp stopped")
    }

    /** Ends it now (the engine is about to be replaced). */
    @Synchronized
    fun stop() {
        running?.end()
        running = null
    }

    /** What the library itself adds to every call. */
    private fun common(context: Context): List<String> = listOf(
        "--js-runtimes", "quickjs:" + File(context.applicationInfo.nativeLibraryDir, "libqjs.so").absolutePath,
        "--cache-dir", Engine.cacheDir(), "--no-playlist", "--no-update",
    )

    private fun get(app: Context): Running {
        running?.takeIf { !it.over && it.process.isAlive }?.let { return it }
        val base = File(app.noBackupFilesDir, YoutubeDL.baseName)
        val python = File(base, "packages/python/usr")
        val lib = app.applicationInfo.nativeLibraryDir
        val script = File(app.cacheDir, "ytdlp_warm_${if (com.ltots.app.AppProcess.isPlayback) "playback" else "main"}.py") // (each process its own)
        app.resources.openRawResource(R.raw.ytdlp_warm).use { i -> script.outputStream().use { i.copyTo(it) } }
        val p = ProcessBuilder(
            File(lib, "libpython.so").absolutePath, script.absolutePath,
            File(base, "${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}").absolutePath,
        ).apply {
            // As the library sets it up.
            environment().let { e ->
                e["LD_LIBRARY_PATH"] = listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(base, "packages/$it/usr/lib").absolutePath }
                e["SSL_CERT_FILE"] = File(python, "etc/tls/cert.pem").absolutePath
                e["PATH"] = System.getenv("PATH").orEmpty() + ":" + lib
                e["PYTHONHOME"] = python.absolutePath
                e["HOME"] = python.absolutePath
                e["TMPDIR"] = app.cacheDir.absolutePath
            }
        }.start()
        val r = Running(p)
        running = r
        thread("LToTS-ytdlp") {
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    val a = JSONObject(line)
                    val id = a.optLong("id")
                    if (a.has("progress")) r.progress[id]?.invoke(a.optDouble("progress").toFloat()) else r.waiting[id]?.complete(a)
                }
            }
            r.end()
        }
        thread("LToTS-ytdlp-log") {
            runCatching {
                p.errorStream.bufferedReader().forEachLine { l -> synchronized(r.said) { r.said.append(l).append('\n'); if (r.said.length > 8_000) r.said.delete(0, 4_000) } }
            }
        }
        // Ends it once nobody has asked for a while. (A sleep that only counts while the phone is awake.)
        thread("LToTS-ytdlp-idle") {
            while (!r.over) {
                val left = r.usedAt + IDLE_MS - SystemClock.elapsedRealtime()
                if (left <= 0 && r.waiting.isEmpty()) { synchronized(this) { r.end(); if (running === r) running = null }; break }
                try { Thread.sleep(left.coerceIn(1_000L, IDLE_MS)) } catch (_: InterruptedException) { break }
            }
        }
        return r
    }

    private fun thread(name: String, run: () -> Unit) = Thread(run, name).apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }
}

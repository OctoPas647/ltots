package com.ltots.app.download

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class EngineState(
    val ready: Boolean = false,
    val preparing: Boolean = false,
    val updating: Boolean = false,
    val version: String? = null,
    val lastCheck: Long = 0L,
    val message: String? = null,
    val error: String? = null,
)

/**
 * yt-dlp with its Python, and FFmpeg. Unpacking and starting them takes seconds of processor time, so
 * that's done by whatever first needs them (a download, a link to read), never by opening a page.
 */
object Engine {
    private const val TAG = "LToTSEngine"
    const val BUNDLED_YTDLP = "2026.12.12"
    private const val WEEK = 7L * 24 * 3600_000L

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state
    private val mutex = Mutex()
    private lateinit var app: Context

    private fun prefsFile() = File(app.filesDir, "ltots/engine.json")
    private fun readPrefs(): JSONObject = runCatching { JSONObject(prefsFile().readText()) }.getOrDefault(JSONObject())
    private fun writePrefs(o: JSONObject) = runCatching { prefsFile().parentFile?.mkdirs(); prefsFile().writeText(o.toString()) }

    fun init(context: Context) {
        app = context.applicationContext
        val p = readPrefs()
        _state.value = _state.value.copy(version = p.optString("installed").ifBlank { null }, lastCheck = p.optLong("lastCheck"))
    }

    private fun describeFailure(step: String, e: Throwable): String {
        Log.e(TAG, "$step failed", e)
        val message = e.message?.take(300) ?: "unknown error"
        return "$step failed (${e.javaClass.simpleName}): $message"
    }

    private fun initEngine() {
        runCatching { YoutubeDL.init(app) }.onFailure {
            throw IllegalStateException(describeFailure("yt-dlp initialization", it), it)
        }
        runCatching { FFmpeg.init(app) }.onFailure {
            throw IllegalStateException(describeFailure("FFmpeg initialization", it), it)
        }
    }

    private fun clearEngineRuntime() {
        runCatching {
            File(app.noBackupFilesDir, YoutubeDL.baseName).deleteRecursively()
        }.onFailure {
            Log.w(TAG, "Could not clear cached download-engine runtime", it)
        }
    }

    /** The screen's process and the player's both use the engine: only one of them unpacks it at a time. */
    private fun <T> alone(block: () -> T): T {
        val f = File(app.filesDir, "ltots/engine.lock").apply { parentFile?.mkdirs() }
        return java.io.RandomAccessFile(f, "rw").use { r -> r.channel.lock().use { block() } }
    }

    suspend fun ensureReady(): Boolean = mutex.withLock {
        if (_state.value.ready) return true
        _state.value = _state.value.copy(preparing = true, error = null, message = "Preparing the download engine…")

        val ok = withContext(Dispatchers.IO) {
            runCatching { alone {
                val prefs = readPrefs()
                val binary = File(app.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}")
                // (Cut off while it was being updated, when the phone went off say: nothing would play or download any more. Back to the one that came with LToTS.)
                val installed = prefs.optString("installed").ifBlank { null }?.takeUnless { binary.isFile && binary.length() < 100_000 }
                if (installed == null || installed < BUNDLED_YTDLP) binary.delete()
                initEngine()
                val now = if (installed == null || installed < BUNDLED_YTDLP) BUNDLED_YTDLP else installed
                prefs.put("installed", now)
                writePrefs(prefs)
                _state.value = _state.value.copy(version = now)
            } }.recoverCatching { firstFailure -> alone {
                Log.e(TAG, "Download-engine startup failed; clearing cached runtime and retrying once", firstFailure)
                clearEngineRuntime()
                initEngine()
                val prefs = readPrefs()
                val installed = prefs.optString("installed").ifBlank { null }
                val now = if (installed == null || installed < BUNDLED_YTDLP) BUNDLED_YTDLP else installed
                prefs.put("installed", now)
                writePrefs(prefs)
                _state.value = _state.value.copy(version = now)
            } }
        }

        _state.value = _state.value.copy(
            ready = ok.isSuccess,
            preparing = false,
            message = null,
            error = ok.exceptionOrNull()?.let { failure ->
                Log.e(TAG, "Download engine could not start", failure)
                "The download engine couldn't start: ${failure.message?.take(500) ?: failure.javaClass.name}"
            },
        )
        ok.isSuccess
    }

    suspend fun update(): String {
        if (!ensureReady()) return _state.value.error ?: "Engine not ready"
        _state.value = _state.value.copy(updating = true, error = null)
        // (A download that starts meanwhile waits in [ensureReady] until the file has been replaced.)
        val result = mutex.withLock {
            WarmYtDlp.stop()
            withContext(Dispatchers.IO) { runCatching { alone { YoutubeDL.updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE) } } }
        }
        val prefs = readPrefs().put("lastCheck", System.currentTimeMillis())
        val msg = result.fold(
            onSuccess = { status ->
                if (status == YoutubeDL.UpdateStatus.DONE) {
                    YoutubeDL.version(app)?.let { prefs.put("installed", it) }
                    "Updated to yt-dlp ${YoutubeDL.version(app) ?: ""}".trim()
                } else "Already up to date"
            },
            onFailure = { "Update failed: ${it.message?.take(160) ?: "no connection?"}" },
        )
        writePrefs(prefs)
        _state.value = _state.value.copy(
            updating = false,
            version = prefs.optString("installed").ifBlank { null },
            lastCheck = prefs.optLong("lastCheck"),
            message = msg,
        )
        return msg
    }

    /**
     * A site couldn't be read: they change all the time, and yt-dlp follows within days. True if there was a
     * newer one, so it's worth asking again. Looked for twice a day at most, and never while songs download.
     */
    suspend fun updateAfterFailure(): Boolean {
        if (System.currentTimeMillis() - readPrefs().optLong("lastCheck") < 12 * 3600_000L || DownloadManager.hasWork()) return false
        val before = _state.value.version
        update()
        return _state.value.version != before
    }

    suspend fun autoUpdateIfDue() {
        if (System.currentTimeMillis() - readPrefs().optLong("lastCheck") < WEEK) return
        update()
    }

    fun clearMessage() { _state.value = _state.value.copy(message = null) }

    /**
     * yt-dlp's cache folder (YouTube's player code and solved signature puzzles). Every yt-dlp
     * call passes it: the download engine otherwise runs with no cache at all and works all of
     * that out again for each song, which was most of the wait before a download started.
     */
    fun cacheDir(): String = File(app.cacheDir, "yt-dlp").apply { mkdirs() }.absolutePath

    suspend fun selfTest(): String {
        val head = "LToTS engine test · Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.MODEL}) · ABI ${android.os.Build.SUPPORTED_ABIS.firstOrNull()}\n"
        if (!ensureReady()) return head + "FAILED to start: ${_state.value.error}"
        return withContext(Dispatchers.IO) {
            val sb = StringBuilder(head)
            runCatching {
                val v = YoutubeDL.execute(com.yausername.youtubedl_android.YoutubeDLRequest(emptyList()).addOption("--version"), "selftest-version")
                sb.append("yt-dlp ").append(v.out.trim()).append(" (").append(v.elapsedTime).append(" ms)\n")
                val req = com.yausername.youtubedl_android.YoutubeDLRequest("https://music.youtube.com/watch?v=dQw4w9WgXcQ")
                    .addOption("--simulate").addOption("--no-playlist")
                    .addOption("-f", Downloader.FORMAT)
                    .addOption("--print", "%(title)s · format %(format_id)s · %(acodec)s · %(abr)s kbps")
                val r = YoutubeDL.execute(req, "selftest")
                sb.append("OK: ").append(r.out.trim()).append(" (").append(r.elapsedTime / 1000).append(" s)\n")
                if (r.err.isNotBlank()) sb.append(r.err.trim().takeLast(1500)).append('\n')
            }.onFailure {
                sb.append("FAILED: ").append(it.javaClass.simpleName).append(": ").append(it.message?.takeLast(5000))
            }
            sb.toString()
        }
    }
}

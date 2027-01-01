package com.ltots.app.crash

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Every crash report LToTS has written, kept as plain text files on the phone
 * in LToTS's own folder (app storage, "crash-reports"). Settings > Reports lists them and exports
 * them as one file; nothing is put anywhere else by itself.
 *
 * Plain java.io only: this runs inside a crashing process too.
 */
object CrashLog {
    /** What kind of problem a report is about. */
    enum class Kind(val label: String, val title: String, val opensScreen: Boolean) {
        CRASH("Crash", "LToTS crashed", true),
        NATIVE("Native crash", "LToTS crashed (native code)", true),
        FREEZE("Freeze → closed", "LToTS froze and Android closed it", true),
        FREEZE_RECOVERED("Freeze", "LToTS froze for a moment", false),
        KILLED("Stopped by Android", "Android stopped LToTS", false),
        ;

        companion object {
            fun of(name: String): Kind = entries.firstOrNull { it.name == name } ?: CRASH
        }
    }

    /** One saved report. */
    data class Entry(val file: File, val kind: Kind, val at: Long, val summary: String)

    private const val DIR = "crash-reports"
    private const val KEEP = 40

    fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    private fun prefs(context: Context) = context.getSharedPreferences("crash_log", Context.MODE_PRIVATE)

    /**
     * Names the report not looked at yet. A file rather than a preference: LToTS's processes each
     * keep their own copy of the preferences, and one wouldn't hear of the other's crash.
     */
    private fun unseen(context: Context) = File(dir(context), "unseen")
    private fun unseenName(context: Context): String? = runCatching { unseen(context).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    /**
     * Saves a report and returns its file. The first line of [text] is its summary. Safe to call
     * from the uncaught-exception handler.
     */
    @Synchronized
    fun save(context: Context, kind: Kind, text: String, at: Long = System.currentTimeMillis()): File {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date(at))
        var f = File(dir(context), "${stamp}_${kind.name}.txt")
        var i = 2
        while (f.exists()) f = File(dir(context), "${stamp}_${kind.name}_${i++}.txt")
        f.writeText(text)
        // Not seen yet: a crash opens its report the next time LToTS opens.
        if (kind.opensScreen) runCatching { unseen(context).writeText(f.name) }
        trim(context)
        return f
    }

    /** Newest first. */
    fun list(context: Context): List<Entry> =
        (dir(context).listFiles { f -> f.isFile && f.name.endsWith(".txt") } ?: emptyArray())
            .mapNotNull { entry(it) }
            .sortedByDescending { it.at }

    fun entry(f: File): Entry? = runCatching {
        val base = f.name.removeSuffix(".txt")
        val parts = base.split('_', limit = 3)
        val at = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).parse("${parts[0]}_${parts[1]}")?.time ?: f.lastModified()
        // "FREEZE_RECOVERED", maybe with "_2" after it: the longest kind name that fits.
        val rest = parts.getOrNull(2) ?: ""
        val kind = Kind.entries.sortedByDescending { it.name.length }
            .firstOrNull { rest == it.name || rest.startsWith(it.name + "_") } ?: Kind.CRASH
        // Line 1 is "LToTS 0.1.x crashed"; the summary is the line marked "What:" (or the first one).
        val head = f.useLines { lines -> lines.take(40).toList() }
        val summary = head.firstOrNull { it.startsWith("What: ") }?.removePrefix("What: ")
            ?: head.firstOrNull { it.isNotBlank() } ?: ""
        Entry(f, kind, at, summary)
    }.getOrNull()

    fun delete(context: Context, f: File) {
        f.delete()
        if (unseenName(context) == f.name) unseen(context).delete()
    }

    fun deleteAll(context: Context) {
        dir(context).listFiles()?.forEach { if (it.isFile && it.name.endsWith(".txt")) it.delete() }
        unseen(context).delete()
    }

    /** The crash report not looked at yet, if any (and clears it: it's shown once). */
    fun takeUnseen(context: Context): File? {
        val name = unseenName(context) ?: return null
        unseen(context).delete()
        return File(dir(context), name).takeIf { it.exists() }
    }

    fun markSeen(context: Context, f: File) {
        if (unseenName(context) == f.name) unseen(context).delete()
    }

    private fun trim(context: Context) {
        val all = (dir(context).listFiles { f -> f.isFile && f.name.endsWith(".txt") } ?: return).sortedByDescending { it.name }
        all.drop(KEEP).forEach { it.delete() }
    }

    // ---- exporting ---------------------------------------------------------------------------------

    /**
     * All reports in one zip, in LToTS's own cache: to send, or to save where you pick (Settings ›
     * Reports › Export reports). Null when there are none. The last one made is replaced. [extra]: more
     * files to put in, name to text.
     */
    @Synchronized
    fun zip(context: Context, extra: Map<String, String> = emptyMap(), at: Long = System.currentTimeMillis()): File? {
        val reports = list(context)
        val more = extra.filterValues { it.isNotBlank() }
        if (reports.isEmpty() && more.isEmpty()) return null
        val out = File(context.cacheDir, EXPORT_DIR).apply { deleteRecursively(); mkdirs() }
            .resolve("LToTS-reports_${SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ROOT).format(Date(at))}.zip")
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            for (e in reports) {
                z.putNextEntry(ZipEntry(e.file.name).apply { time = e.at })
                e.file.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            for ((name, text) in more) {
                z.putNextEntry(ZipEntry(name).apply { time = at })
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out
    }

    /**
     * LToTS used to copy every report to Download/LToTS/Crash reports by itself. It doesn't any more,
     * and the copies it put there are removed, once. (Only files LToTS made can be seen and deleted this way.)
     */
    @Synchronized
    fun removeOldCopies(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(OLD_COPIES_GONE, false)) return
        runCatching {
            context.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$OLD_FOLDER/", "LToTS_%.txt"),
            )
            // The folders too, if nothing else is in them (a folder with something in it can't be deleted).
            val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), OLD_FOLDER)
            if (folder.delete()) folder.parentFile?.delete()
            p.edit().remove("exported").putBoolean(OLD_COPIES_GONE, true).apply()
        }
    }

    private const val OLD_FOLDER = "LToTS/Crash reports"
    private const val OLD_COPIES_GONE = "old_copies_gone"
    const val EXPORT_DIR = "report-export"
}

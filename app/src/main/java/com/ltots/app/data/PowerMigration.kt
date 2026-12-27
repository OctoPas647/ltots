package com.ltots.app.data

import android.annotation.SuppressLint
import android.content.Context
import com.ltots.app.CrashReport
import org.json.JSONObject
import java.io.File

/**
 * The battery-first defaults, brought to phones that had LToTS before them: once, ever.
 *
 * Settings are saved in full, so new defaults alone would only reach new installs. This writes the
 * handful that decide what LToTS costs into every user's saved files, straight into the JSON, so
 * whatever else is in there (also what this version doesn't know) stays as it is. It never touches
 * EQs, presets, look profiles, songs' own sound or the history, and once it has run ([KEY]) nothing
 * picked afterwards is ever changed again.
 *
 * It belongs to the screen's process, which is the one that writes these files, and runs before
 * anything reads them there. `:playback` hears of it when the screen connects.
 */
internal object PowerMigration {
    const val PREFS = "ltots_migrations"
    const val KEY = "power_overhaul_v1"

    /** Call after [Store.init], before the settings are read. */
    @SuppressLint("ApplySharedPref") // done or not done, never "maybe": it's a one-off
    fun runOnce(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY, false)) return
        val users = File(Store.rootDir, "users").listFiles { f -> f.isDirectory }.orEmpty()
        // A new install has nothing saved yet: it starts on the new defaults by itself.
        if (users.any { File(it, "settings.json").exists() || File(it, "theme.json").exists() }) {
            for (u in users) {
                patch(File(u, "settings.json")) {
                    put("batteryEq", true); put("preRender", false); put("aiLyrics", false); put("restVisFps", 30)
                }
                patch(File(u, "theme.json")) {
                    // (Switched off stays off: 45 would be more work, not less.)
                    if (optInt("vfps", -1) != 0) put("vfps", 45)
                    put("vfpsV", 3); put("maxHz", false); put("ghost", false)
                }
            }
            step("performance log") { com.ltots.app.ui.PerfLog.switchOffSaved() }
            step("icon colour") { context.getSharedPreferences("icon_color", Context.MODE_PRIVATE).edit().putBoolean("enabled", false).commit() }
            step("rooms") { context.getSharedPreferences("rooms", Context.MODE_PRIVATE).edit().putBoolean("available", false).commit() }
            step("library jobs") { com.ltots.app.prep.LibraryPrep.cancelScheduled(context) }
        }
        prefs.edit().putBoolean(KEY, true).commit()
    }

    /** Changes [f] in place; a file that isn't there, or can't be read, is left alone. */
    private fun patch(f: File, change: JSONObject.() -> Unit) = step(f.name) {
        if (f.exists()) Store.writeFileNow(f, JSONObject(f.readText()).apply(change).toString())
    }

    private fun step(what: String, block: () -> Unit) {
        runCatching(block).onFailure { CrashReport.handled("PowerMigration: $what", it) }
    }
}

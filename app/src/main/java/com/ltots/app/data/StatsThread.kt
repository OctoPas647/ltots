package com.ltots.app.data

import android.os.Process
import com.ltots.app.audio.NativeDsp
import java.util.concurrent.Executors

/**
 * The listening history and the play statistics are updated here, one after another, never on
 * the main thread. They read and write files and take locks that loading or Wrapped hold for a
 * while (a big imported history takes seconds to read); done on the main thread — as the
 * player's events used to — that froze the app, and long enough freezes make Android close it.
 *
 * Nobody waits for it, so it runs on the efficiency cores at background priority.
 */
object StatsThread {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            NativeDsp.markCurrentThread(NativeDsp.THREAD_BACKGROUND)
            r.run()
        }, "LToTS-stats").apply { isDaemon = true }
    }

    fun post(block: () -> Unit) {
        runCatching {
            executor.execute {
                try {
                    block()
                } catch (e: Throwable) {
                    com.ltots.app.CrashReport.handled("stats", e)
                }
            }
        }
    }
}

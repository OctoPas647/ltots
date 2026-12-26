package com.ltots.app.data

import com.ltots.app.download.DownloadManager

/**
 * Writes everything still waiting to be saved (settings, songs' sound, history, statistics,
 * downloads) at the moments after which Android may end LToTS without asking: a pause, leaving
 * the screen, being swiped away, the player closing. Saves are normally put off a moment so
 * quick changes are written once; this just doesn't wait.
 */
object SaveAll {
    /**
     * In the background, never holding up the screen. Behind the play statistics already on their
     * way (they're worked out on the same thread), so those are saved too.
     */
    fun soon() = StatsThread.post { now() }

    /** Before returning. */
    fun now() {
        Store.flush()
        // Downloads live in the screen's process; the music's never even loads them.
        if (com.ltots.app.AppProcess.hasUi) DownloadManager.flush()
    }
}

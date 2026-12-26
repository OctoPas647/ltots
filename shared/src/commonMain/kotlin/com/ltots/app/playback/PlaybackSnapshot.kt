package com.ltots.app.playback

/** What happens at the end of a song or the queue. [code] is Media3's number for it, and the saved one. */
enum class RepeatMode(val code: Int) {
    OFF(0), ONE(1), ALL(2);

    companion object {
        /** [OFF] for a number that means nothing. */
        fun of(code: Int): RepeatMode = entries.firstOrNull { it.code == code } ?: OFF
    }
}

/** One song of a saved queue: what it takes to show it and to play it again. */
data class SavedQueueItem(
    val id: String,
    /** Where the song is, as text. Without one it can't be played again: it's left out on reading. */
    val uri: String?,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val artworkUri: String? = null,
    val durationMs: Long? = null,
    /**
     * Whatever else the player keeps with the song; null if it keeps nothing. Text, Boolean, Int,
     * Long, Float and Double come back as exactly what they were; other things aren't saved.
     */
    val extras: Map<String, Any>? = null,
)

/** A queue and where it was, to carry on later ([PlaybackSnapshotJson] writes it down). */
data class PlaybackSnapshot(
    val items: List<SavedQueueItem>,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffleModeEnabled: Boolean,
    val repeatMode: RepeatMode,
    val savedAtWallMs: Long,
)

/** Where a queue carries on: which song, and where in it. */
data class ResumePoint(val index: Int, val positionMs: Long) {
    /**
     * This point once the songs that are gone are left out ([there]: which ones still exist, one
     * per song), or null when none is left. If this very song is gone, the next one still there
     * starts from its beginning; if everything from it on is gone, the first one does.
     */
    fun without(there: List<Boolean>): ResumePoint? {
        val left = there.count { it }
        if (left == 0) return null
        val before = there.take(index.coerceAtLeast(0)).count { it }
        return ResumePoint(
            index = if (before < left) before else 0,
            positionMs = if (there.getOrElse(index) { false }) positionMs else 0L,
        )
    }
}

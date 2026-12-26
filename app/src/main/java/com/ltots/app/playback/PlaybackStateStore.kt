package com.ltots.app.playback

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.ltots.app.CrashReport
import com.ltots.app.audio.PreRender
import com.ltots.app.rooms.RoomDataSource
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/**
 * The queue and where it was, on disk, so LToTS can let Android end it whenever nothing plays:
 * pressing play on the headphones (or in the notification) afterwards carries on at the same
 * song, millisecond, shuffle and repeat mode.
 *
 * Saved when something changes (pause, song change, queue, shuffle, repeat, leaving), never on a
 * timer: nothing here ever wakes the phone. One small JSON file, replaced in one step (written
 * next to it, then renamed), so a kill in the middle of a save leaves the previous one intact.
 */
@UnstableApi
object PlaybackStateStore {
    data class State(
        val items: List<MediaItem>,
        val currentIndex: Int,
        val positionMs: Long,
        val shuffleModeEnabled: Boolean,
        val repeatMode: Int,
        val savedAtWallMs: Long,
    )

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LToTS-playback-state").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
    }

    private val lock = Any()
    /** Held while the file is written, read or removed, so saves land in the order they were made. */
    private val fileLock = Any()
    /** What the file has to become: [state], or gone (null: the queue was cleared). */
    private class Change(val state: State?)
    /** The newest change not written yet (under [lock]). */
    private var pending: Change? = null
    private var scheduled = false

    private fun file(context: Context) = File(context.filesDir, "ltots/playback_state.json")

    /** Whether there's anything to resume (cheap: only looks at whether the file is there). */
    fun hasSaved(context: Context): Boolean =
        synchronized(lock) { pending }?.let { it.state != null } ?: file(context).isFile

    // ---- taking and saving ---------------------------------------------------------------------

    /** What [player] holds now, or null with an empty queue. On the player's thread. */
    fun capture(player: Player): State? {
        val n = player.mediaItemCount
        if (n == 0) return null
        return State(
            // A pre-rendered copy is a cache file: the song itself is what's remembered.
            items = List(n) { PreRender.originalItem(player.getMediaItemAt(it)) },
            currentIndex = player.currentMediaItemIndex.coerceIn(0, n - 1),
            // Played to the end: resuming starts that song again instead of ending at once.
            positionMs = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition.coerceAtLeast(0L),
            shuffleModeEnabled = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            savedAtWallMs = System.currentTimeMillis(),
        )
    }

    /** Saves [state] in the background; of several quick saves only the last is written. */
    fun saveLater(context: Context, state: State) = later(context, Change(state))

    /** Forgets the queue (it was cleared). */
    fun clear(context: Context) = later(context, Change(null))

    private fun later(context: Context, change: Change) {
        val app = context.applicationContext
        synchronized(lock) {
            pending = change
            if (scheduled) return
            scheduled = true
        }
        io.execute {
            synchronized(lock) { scheduled = false }
            flush(app)
        }
    }

    /** Saves [state] before returning (LToTS may be about to end). */
    fun saveNow(context: Context, state: State) {
        synchronized(lock) { pending = Change(state) }
        flush(context)
    }

    /** Writes the state still waiting, if any, before returning. */
    fun flush(context: Context): Unit = synchronized(fileLock) {
        val change = synchronized(lock) { pending.also { pending = null } } ?: return@synchronized
        runCatching {
            if (change.state != null) write(file(context), encode(change.state)) else file(context).delete()
        }.onFailure { CrashReport.handled("PlaybackStateStore.save", it) }
    }

    private fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    // ---- reading ---------------------------------------------------------------------------------

    /** The saved state, or null when there is none or it can't be read (then it's removed). */
    fun load(context: Context): State? = synchronized(fileLock) {
        synchronized(lock) { pending }?.let { return@synchronized it.state }
        val f = file(context)
        if (!f.isFile) return@synchronized null
        runCatching { decode(f.readText()) }
            .onFailure { CrashReport.handled("PlaybackStateStore.load", it) }
            .getOrNull()
            ?: null.also { f.delete() }
    }

    /**
     * [state] without the songs that are gone (deleted files, songs another phone had lent), or
     * null when none is left. If the current song is gone, the next one still there starts from
     * its beginning.
     */
    fun playable(context: Context, state: State): State? {
        val there = present(context, state.items.map { uriOf(it) })
        val at = ResumePoint(state.currentIndex, state.positionMs).without(there) ?: return null
        val items = state.items.filterIndexed { i, _ -> there[i] }
        return state.copy(items = items, currentIndex = at.index, positionMs = at.positionMs)
    }

    private fun uriOf(item: MediaItem): Uri? = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri

    /** Which of [uris] can still be opened. The phone's songs are looked up all at once. */
    private fun present(context: Context, uris: List<Uri?>): List<Boolean> {
        val collections = HashMap<Uri, Set<Long>?>()
        fun inCollection(u: Uri): Boolean {
            val id = runCatching { ContentUris.parseId(u) }.getOrNull() ?: return exists(context, u)
            val parent = Uri.parse(u.toString().substringBeforeLast('/'))
            val ids = collections.getOrPut(parent) {
                runCatching {
                    context.contentResolver.query(parent, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { c ->
                        HashSet<Long>(c.count).apply { while (c.moveToNext()) add(c.getLong(0)) }
                    }
                }.getOrNull()
            }
            // No answer from the phone's library: assume it's there (the player skips it if not).
            return ids == null || id in ids
        }
        return uris.map { u ->
            when (u?.scheme) {
                null, RoomDataSource.SCHEME -> false
                "file" -> u.path?.let { File(it).isFile } ?: false
                "content" -> if (u.authority == MediaStore.AUTHORITY) inCollection(u) else exists(context, u)
                else -> true
            }
        }
    }

    private fun exists(context: Context, u: Uri): Boolean =
        runCatching { context.contentResolver.openAssetFileDescriptor(u, "r")?.use { true } ?: false }.getOrDefault(false)

    // ---- to and from the saved form ------------------------------------------------------------------

    internal fun encode(s: State): String = PlaybackSnapshotJson.encode(
        PlaybackSnapshot(
            items = s.items.map(::savedItem),
            currentIndex = s.currentIndex,
            positionMs = s.positionMs,
            shuffleModeEnabled = s.shuffleModeEnabled,
            repeatMode = RepeatMode.of(s.repeatMode),
            savedAtWallMs = s.savedAtWallMs,
        )
    )

    internal fun decode(text: String): State? = PlaybackSnapshotJson.decode(text)?.let { s ->
        State(
            items = s.items.map(::mediaItem),
            currentIndex = s.currentIndex,
            positionMs = s.positionMs,
            shuffleModeEnabled = s.shuffleModeEnabled,
            repeatMode = s.repeatMode.code,
            savedAtWallMs = s.savedAtWallMs,
        )
    }

    private fun savedItem(item: MediaItem): SavedQueueItem {
        val md = item.mediaMetadata
        return SavedQueueItem(
            id = item.mediaId,
            uri = uriOf(item)?.toString(),
            title = md.title?.toString(),
            artist = md.artist?.toString(),
            album = md.albumTitle?.toString(),
            artworkUri = md.artworkUri?.toString(),
            durationMs = md.durationMs,
            extras = md.extras?.let(::mapOf),
        )
    }

    private fun mediaItem(s: SavedQueueItem): MediaItem {
        val uri = Uri.parse(s.uri)
        return MediaItem.Builder()
            .setMediaId(s.id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(s.title)
                    .setArtist(s.artist)
                    .setAlbumTitle(s.album)
                    .setArtworkUri(s.artworkUri?.let(Uri::parse))
                    .setDurationMs(s.durationMs)
                    .setExtras(s.extras?.let(::bundleOf))
                    .build()
            )
            .build()
    }

    private fun mapOf(b: Bundle): Map<String, Any> = buildMap {
        @Suppress("DEPRECATION") // the type isn't known ahead
        for (k in b.keySet()) b.get(k)?.let { put(k, it) }
    }

    private fun bundleOf(extras: Map<String, Any>): Bundle = Bundle().apply {
        for ((k, v) in extras) when (v) {
            is String -> putString(k, v)
            is Boolean -> putBoolean(k, v)
            is Int -> putInt(k, v)
            is Long -> putLong(k, v)
            is Float -> putFloat(k, v)
            is Double -> putDouble(k, v)
        }
    }
}

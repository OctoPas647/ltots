package com.ltots.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.ltots.app.data.LocalLibrary
import com.ltots.app.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Compose-friendly snapshot of the player, kept up to date from the media controller. */
@Stable
class PlayerUi {
    var controller: MediaController? by mutableStateOf(null)
    var isPlaying by mutableStateOf(false)
    var hasMedia by mutableStateOf(false)
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var mediaId by mutableStateOf<String?>(null)
    var trackId by mutableLongStateOf(-1L)
    var artworkData by mutableStateOf<ByteArray?>(null)
    var durationMs by mutableLongStateOf(0L)
    var positionMs by mutableLongStateOf(0L)
    var bufferedFraction by mutableFloatStateOf(0f)
    var shuffle by mutableStateOf(false)
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    /** Goes up whenever the song jumps to another place (a seek, another song), for who times things by it. */
    var jumps by mutableIntStateOf(0)

    fun refresh() {
        val c = controller ?: return
        isPlaying = c.isPlaying
        hasMedia = c.mediaItemCount > 0
        val md: MediaMetadata = c.mediaMetadata
        title = md.title?.toString() ?: c.currentMediaItem?.mediaMetadata?.title?.toString() ?: ""
        artist = (md.artist ?: c.currentMediaItem?.mediaMetadata?.artist)?.toString()?.takeIf { it != Track.UNKNOWN } ?: ""
        album = md.albumTitle?.toString() ?: ""
        mediaId = c.currentMediaItem?.mediaId
        trackId = c.currentMediaItem?.mediaMetadata?.extras?.getLong("trackId", -1L) ?: -1L
        artworkData = md.artworkData
        durationMs = c.duration.takeIf { it > 0 } ?: (c.currentMediaItem?.mediaMetadata?.durationMs ?: 0L)
        positionMs = c.currentPosition
        bufferedFraction = c.bufferedPercentage / 100f
        shuffle = c.shuffleModeEnabled
        repeatMode = c.repeatMode
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
            c.play()
        }
    }

    fun play(tracks: List<Track>, startIndex: Int, shuffle: Boolean = false) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        com.ltots.app.recs.SongPreview.stop()
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(tracks.map { it.toMediaItem() }, startIndex.coerceIn(0, tracks.size - 1), 0L)
        c.prepare()
        c.play()
    }
}

/** How often the position is looked at while LToTS rests untouched. */
private const val RESTING_POLL_MS = 1_000L

@Composable
fun rememberPlayerUi(controller: MediaController?): PlayerUi {
    val ui = remember { PlayerUi() }
    ui.controller = controller
    DisposableEffect(controller) {
        if (controller == null) {
            // The process that plays ended: the song stays shown, ready to go on, but it's silent.
            if (com.ltots.app.playback.PlayerConnection.lost) ui.isPlaying = false
            return@DisposableEffect onDispose { }
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) ui.jumps++
                ui.refresh()
            }
        }
        controller.addListener(listener)
        ui.refresh()
        onDispose { controller.removeListener(listener) }
    }
    // Seek bar position, refreshed only while the app is visible (awaitOnScreen): with the
    // screen off nothing here wakes the phone.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller, lifecycle) {
        while (true) {
            awaitOnScreen(lifecycle)
            ui.controller?.let { ui.positionMs = it.currentPosition; ui.bufferedFraction = it.bufferedPercentage / 100f }
            // Resting (nobody has touched the screen for a while): once a second, until a touch.
            if (ScreenRest.resting.value) withTimeoutOrNull(RESTING_POLL_MS) { ScreenRest.resting.first { !it } }
            // (On the moments everything else that moves is drawn at: see FrameGrid.)
            else if (ui.isPlaying) FrameGrid.await(FrameGrid.nextStep(System.nanoTime(), 250))
            else FrameGrid.pause(700)
        }
    }
    return ui
}

/** Artwork of the current song: the cached album thumbnail, else art embedded in the file. */
@Composable
fun rememberArtwork(trackId: Long, embedded: ByteArray?, px: Int = 768): Bitmap? {
    val context = LocalContext.current
    // In memory already (the next song's cover is fetched ahead, see [prefetchArtwork]): shown in
    // the same frame as the song change. Otherwise the last cover stays until the new one is
    // ready, instead of the page flashing empty.
    val state = produceState(if (trackId >= 0) LocalLibrary.peekArtwork(trackId, px) else null, trackId, embedded) {
        val cached = if (trackId >= 0) LocalLibrary.peekArtwork(trackId, px) else null
        value = cached ?: loadArtwork(context, trackId, embedded, px)
    }
    return state.value
}

/** Loads the cover of the song after [controller]'s current one, so it's ready when it starts. */
suspend fun prefetchArtwork(context: Context, controller: androidx.media3.common.Player?, px: Int = 768) {
    val c = controller ?: return
    val next = c.nextMediaItemIndex.takeIf { it != androidx.media3.common.C.INDEX_UNSET } ?: return
    val id = runCatching { c.getMediaItemAt(next).mediaMetadata.extras?.getLong("trackId", -1L) }.getOrNull() ?: -1L
    if (id >= 0) LocalLibrary.artwork(context, id, px)
}

suspend fun loadArtwork(context: Context, trackId: Long, embedded: ByteArray?, px: Int): Bitmap? {
    if (trackId >= 0) LocalLibrary.artwork(context, trackId, px)?.let { return it }
    if (embedded != null) return withContext(Dispatchers.Default) {
        runCatching { BitmapFactory.decodeByteArray(embedded, 0, embedded.size) }.getOrNull()
    }
    return null
}

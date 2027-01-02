package com.ltots.app.ui.screens

import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltots.app.data.Track
import com.ltots.app.ui.topInset
import com.ltots.app.download.DownloadManager
import com.ltots.app.download.DownloadTask
import com.ltots.app.download.Engine
import com.ltots.app.download.MAX_DOWNLOADS_AT_ONCE
import com.ltots.app.download.SyncedPlaylist
import com.ltots.app.download.TaskState
import com.ltots.app.identify.ClipSource
import com.ltots.app.identify.FinderState
import com.ltots.app.identify.LinkRoute
import com.ltots.app.identify.SongFinder
import com.ltots.app.ui.bottomChrome
import com.ltots.app.ui.Inbox
import com.ltots.app.ui.PlayerUi
import com.ltots.app.ui.components.NetImage
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.SectionTitle
import com.ltots.app.ui.components.SwitchRow
import com.ltots.app.ui.components.formatTime
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ytm.ArtistPage
import com.ltots.app.ytm.Collection
import com.ltots.app.ytm.InnerTube
import com.ltots.app.ytm.LinkTarget
import com.ltots.app.ytm.Links
import com.ltots.app.ytm.SearchResult
import com.ltots.app.ytm.YtAlbum
import com.ltots.app.ytm.YtArtist
import com.ltots.app.ytm.YtItem
import com.ltots.app.ytm.YtPlaylist
import com.ltots.app.ytm.YtSong
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One screen in the Downloads tab's back stack. */
private sealed interface Page {
    data class Search(val query: String, val params: String? = null) : Page
    data class AlbumPage(val id: String) : Page
    data class PlaylistPage(val id: String) : Page
    data class Artist(val id: String) : Page
}

private sealed interface Loaded {
    data object Loading : Loaded
    data class Error(val message: String) : Loaded
    data class Results(val result: SearchResult) : Loaded
    data class Coll(val c: Collection) : Loaded
    data class Art(val a: ArtistPage) : Loaded
}

@Composable
fun DownloadsScreen(player: PlayerUi, onOpenPlayer: () -> Unit) {
    val pal = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var input by rememberSaveable { mutableStateOf("") }
    val stack = remember { mutableStateListOf<Page>() }
    var loaded by remember { mutableStateOf<Loaded?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { delay(3200); toast = null } }

    // (The download engine isn't started for this page: the first download or link does that.)

    val page = stack.lastOrNull()
    val finderEntries by SongFinder.entries.collectAsStateWithLifecycle()
    // Back with best matches showing returns to the recent songs.
    BackHandler(enabled = stack.isEmpty() && finderEntries.isNotEmpty()) { SongFinder.clear() }

    // Load whatever page is on top of the stack.
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(page, reload) {
        val p = page ?: run { loaded = null; return@LaunchedEffect }
        loaded = Loaded.Loading
        loaded = runCatching<Loaded> {
            when (p) {
                is Page.Search -> Loaded.Results(InnerTube.search(p.query, p.params))
                is Page.AlbumPage -> Loaded.Coll(InnerTube.album(p.id))
                is Page.PlaylistPage -> Loaded.Coll(InnerTube.playlist(p.id))
                is Page.Artist -> Loaded.Art(InnerTube.artist(p.id))
            }
        }.getOrElse { Loaded.Error(it.message ?: "Couldn't reach YouTube Music. Check your connection.") }
    }

    val saved by DownloadManager.downloaded.collectAsStateWithLifecycle()
    /** A tap on a song plays it and opens Playing, and the ones after it in [among] follow. It isn't saved: that's the arrow. */
    fun play(song: YtSong, among: List<YtSong>) {
        if (player.streaming == song.videoId) { tappedAgain(player, onOpenPlayer); return }
        val list = among.distinctBy { it.videoId }
        player.playSongs(list, list.indexOfFirst { it.videoId == song.videoId }) { savedTrack(it, saved[it.videoId]) }
        if (opensPlaying()) onOpenPlayer()
    }

    fun open(item: YtItem, among: List<YtItem>) {
        when (item) {
            is YtSong -> play(item, among.filterIsInstance<YtSong>())
            is YtAlbum -> stack += Page.AlbumPage(item.browseId)
            is YtPlaylist -> stack += Page.PlaylistPage(item.playlistId)
            is YtArtist -> stack += Page.Artist(item.browseId)
        }
    }

    fun findSong(link: String) {
        stack.clear()
        SongFinder.start(ClipSource.Link(link))
    }

    /** Handles one thing typed or pasted. A link leaves the box empty at once, ready for the next. */
    fun submitOne(t: String) {
        val route = LinkRoute.of(t)
        if (route is LinkRoute.Search) { focus.clearFocus(); stack.clear(); stack += Page.Search(route.text); return }
        input = ""
        if (route is LinkRoute.FindSong) { findSong(route.url); return }
        when (val link = (route as LinkRoute.Music).target) {
            is LinkTarget.Song -> toast = if (DownloadManager.enqueueLink(link.videoId)) "Added to downloads" else "Already on your phone or in the queue"
            is LinkTarget.Album -> stack += Page.AlbumPage(link.browseId)
            is LinkTarget.Playlist -> stack += Page.PlaylistPage(link.playlistId)
            is LinkTarget.Artist -> stack += Page.Artist(link.channelId)
        }
    }

    fun submit(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        // Several links pasted together each count.
        val links = Regex("""https?://\S+""").findAll(t).map { it.value }.toList()
        if (links.size > 1) links.forEach(::submitOne) else submitOne(t)
    }

    // A video file shared to LToTS ("Find song with LToTS").
    val sharedFile by Inbox.sharedFile.collectAsStateWithLifecycle()
    LaunchedEffect(sharedFile) {
        val f = sharedFile ?: return@LaunchedEffect
        Inbox.sharedFile.value = null
        stack.clear()
        SongFinder.start(ClipSource.LocalFile(f, null))
    }

    // A link shared to LToTS from another app.
    val shared by Inbox.sharedText.collectAsStateWithLifecycle()
    LaunchedEffect(shared) {
        val s = shared ?: return@LaunchedEffect
        Inbox.sharedText.value = null
        input = s
        submit(s)
    }

    val finder = rememberFinderInputs { toast = it }
    // The bar floats at the top; what's under it scrolls on behind it, fading out on the way.
    val barTop = topInset() + 10.dp
    val under = barTop + BAR_HEIGHT + 10.dp
    com.ltots.app.ui.components.SwipeBackPage("Get page", enabled = stack.isNotEmpty(), onBack = { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }) {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().fadeUnder(barTop + BAR_HEIGHT / 2, under)) {
            val bottom = bottomChrome() + 12.dp
            when (val l = loaded) {
                // The downloads, until a link is given: then its best matches take their place.
                null -> if (finderEntries.isNotEmpty()) FinderList(
                    finderEntries, player, onOpenPlayer,
                    onOpenAlbum = { stack += Page.AlbumPage(it) },
                    onOpenArtist = { stack += Page.Artist(it) },
                    onToast = { toast = it }, padding = PaddingValues(top = under, bottom = bottom),
                ) else ShelfContent(player, onOpenPlayer, finder.video, PaddingValues(top = under, bottom = bottom))
                Loaded.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = pal.accent) }
                is Loaded.Error -> Message(l.message, "Try again") { reload++ }
                is Loaded.Results -> SearchContent(l.result, (page as? Page.Search)?.params, PaddingValues(top = under, bottom = bottom),
                    onChip = { chip -> (page as? Page.Search)?.let { p -> stack[stack.lastIndex] = p.copy(params = if (chip.selected) null else chip.params) } },
                    onOpen = ::open)
                is Loaded.Coll -> CollectionContent(l.c, PaddingValues(top = under, bottom = bottom), onToast = { toast = it }, onPlay = { play(it, l.c.tracks) })
                is Loaded.Art -> ArtistContent(l.a, PaddingValues(top = under, bottom = bottom), onOpen = ::open)
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = barTop).padding(horizontal = 14.dp)) {
            FloatingBar(
                input, back = if (stack.isNotEmpty()) ({ stack.removeAt(stack.lastIndex); if (stack.isEmpty()) input = "" }) else null,
                onInput = { new ->
                    // A link pasted in goes straight off, and the box is ready for the next.
                    if (new.length - input.length >= 10 && LinkRoute.of(new) !is LinkRoute.Search) submit(new) else input = new
                },
                onSubmit = { submit(input) },
                onClear = { input = ""; stack.clear() },
                onListen = finder.listen,
                onPaste = {
                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = cb.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (text.isNullOrBlank()) toast = "Clipboard is empty" else submit(text)
                },
            )
            AnimatedVisibility(toast != null) {
                Text(
                    toast ?: "", color = pal.onAccent, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(50)).background(pal.accent).padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
    }
}

private val BAR_HEIGHT = 54.dp

/** Search, listen and paste in one bar, floating over the page. */
@Composable
private fun FloatingBar(
    input: String, back: (() -> Unit)?, onInput: (String) -> Unit, onSubmit: () -> Unit, onClear: () -> Unit, onListen: () -> Unit, onPaste: () -> Unit,
) {
    val pal = LocalPalette.current
    GlassPanel(Modifier.fillMaxWidth().height(BAR_HEIGHT), shape = RoundedCornerShape(BAR_HEIGHT / 2), tintBoost = 0.1f) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(onClick = back, Modifier.size(46.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = pal.text) }
            else Icon(Icons.Rounded.Search, null, tint = pal.textDim, modifier = Modifier.padding(start = 12.dp, end = 10.dp).size(22.dp))
            Box(Modifier.weight(1f)) {
                if (input.isEmpty()) Text("Song, artist or link", color = pal.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    input, onInput, singleLine = true,
                    textStyle = TextStyle(color = pal.text, fontSize = 16.sp), cursorBrush = SolidColor(pal.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (input.isNotEmpty()) IconButton(onClick = onClear, Modifier.size(46.dp)) { Icon(Icons.Rounded.Close, "Clear", tint = pal.text) }
            else {
                IconButton(onClick = onListen, Modifier.size(46.dp)) { Icon(Icons.Rounded.Mic, "Listen for a song", tint = pal.text) }
                IconButton(onClick = onPaste, Modifier.size(46.dp)) { Icon(Icons.Rounded.ContentPaste, "Paste link", tint = pal.text) }
            }
        }
    }
}

/** What scrolls up under the floating bar is gone at [gone], and there in full from [full] on. */
private fun Modifier.fadeUnder(gone: androidx.compose.ui.unit.Dp, full: androidx.compose.ui.unit.Dp): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = gone.toPx(), endY = full.toPx()),
            size = androidx.compose.ui.geometry.Size(size.width, full.toPx()), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
    }

@Composable
private fun Message(text: String, action: String?, onAction: () -> Unit) {
    val pal = LocalPalette.current
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = pal.textDim, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(10.dp))
        Text(text, color = pal.textDim)
        if (action != null) { Spacer(Modifier.height(12.dp)); Pill(action, true, onAction) }
    }
}

// ---- rows ------------------------------------------------------------------------------------

@Composable
private fun DownloadBadge(videoId: String) {
    val pal = LocalPalette.current
    val done by DownloadManager.downloaded.collectAsStateWithLifecycle()
    val tasks by DownloadManager.tasks.collectAsStateWithLifecycle()
    val t = tasks.firstOrNull { it.meta.videoId == videoId && !it.state.finished }
    when {
        done.containsKey(videoId) -> Icon(Icons.Rounded.CheckCircle, "Downloaded", tint = pal.accent, modifier = Modifier.size(24.dp))
        t != null && t.state == TaskState.DOWNLOADING -> CircularProgressIndicator(
            progress = { t.progress }, color = pal.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp),
            trackColor = pal.text.copy(alpha = 0.12f),
        )
        t != null -> CircularProgressIndicator(color = pal.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
        else -> Icon(Icons.Rounded.Download, "Save", tint = pal.text, modifier = Modifier.size(24.dp))
    }
}

/** The arrow next to a song: saves it. Then it shows how far that is, and a tick. */
@Composable
private fun SaveButton(song: YtSong) {
    IconButton(onClick = { DownloadManager.enqueueSong(song) }) { DownloadBadge(song.videoId) }
}

@Composable
private fun ItemRow(item: YtItem, onClick: () -> Unit, leading: (@Composable () -> Unit)? = null) {
    val pal = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        val (shape, icon) = when (item) {
            is YtArtist -> CircleShape to Icons.Rounded.Person
            is YtAlbum -> RoundedCornerShape(10.dp) to Icons.Rounded.Album
            is YtPlaylist -> RoundedCornerShape(10.dp) to Icons.AutoMirrored.Rounded.QueueMusic
            else -> RoundedCornerShape(10.dp) to Icons.Rounded.Download
        }
        NetImage(item.thumbUrl, 50.dp, shape, placeholder = icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = when (item) {
                is YtSong -> listOfNotNull(
                    if (item.isVideo) "Video" else "Song",
                    item.artistText.ifBlank { null }, item.album?.name, item.durationSec?.let { formatTime(it * 1000L) },
                )
                is YtAlbum -> listOfNotNull(item.kind, item.artist.ifBlank { null }, item.year)
                is YtPlaylist -> listOfNotNull("Playlist", item.author.ifBlank { null }, item.countText)
                is YtArtist -> listOfNotNull("Artist", item.subtitle)
            }.joinToString(" · ")
            Text(sub, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        if (item is YtSong) SaveButton(item)
    }
}

// ---- search ----------------------------------------------------------------------------------

@Composable
private fun SearchContent(r: SearchResult, params: String?, padding: PaddingValues, onChip: (com.ltots.app.ytm.SearchChip) -> Unit, onOpen: (YtItem, List<YtItem>) -> Unit) {
    val pal = LocalPalette.current
    val all = r.sections.sumOf { it.items.size }
    if (all == 0) { Message("Nothing found. Try other words, or paste a link.", null) {}; return }
        LazyColumn(Modifier.fillMaxSize(), state = com.ltots.app.ui.rememberReadyList(), contentPadding = padding) {
            if (r.chips.isNotEmpty()) item(key = "chips") {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    r.chips.forEach { c -> Pill(c.text, c.selected || (params != null && c.params == params), { onChip(c) }) }
                }
            }
            // Keys include the position: YouTube sometimes lists the same song twice.
            r.sections.forEachIndexed { si, s ->
                s.title?.let { t -> item(key = "h$si") { SectionTitle(t, Modifier.padding(start = 12.dp, top = 8.dp)) } }
                itemsIndexed(s.items, key = { idx, it -> "$si-$idx-" + keyOf(it) }) { _, it -> ItemRow(it, onClick = { onOpen(it, s.items) }) }
            }
            item {
                Text(
                    "Tap a song to play it. The arrow saves it to your phone.",
                    color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp),
                )
            }
        }
}

private fun keyOf(i: YtItem) = when (i) {
    is YtSong -> "s" + i.videoId
    is YtAlbum -> "a" + i.browseId
    is YtPlaylist -> "p" + i.browseId
    is YtArtist -> "r" + i.browseId
}

// ---- album / playlist ------------------------------------------------------------------------

@Composable
private fun CollectionContent(c: Collection, padding: PaddingValues, onToast: (String) -> Unit, onPlay: (YtSong) -> Unit) {
    val pal = LocalPalette.current
    val scope = rememberCoroutineScope()
    val done by DownloadManager.downloaded.collectAsStateWithLifecycle()
    val synced by DownloadManager.synced.collectAsStateWithLifecycle()
    val selected = remember(c.id) { mutableStateListOf<String>().apply { addAll(c.tracks.map { it.videoId }) } }
    val missing = c.tracks.count { !done.containsKey(it.videoId) }
    val isSynced = synced.any { it.playlistId == c.id.removePrefix("VL") }

    LazyColumn(Modifier.fillMaxSize(), state = com.ltots.app.ui.rememberReadyList(), contentPadding = padding) {
        item("header") {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NetImage(c.thumbUrl, 112.dp, RoundedCornerShape(16.dp), placeholder = if (c.isAlbum) Icons.Rounded.Album else Icons.AutoMirrored.Rounded.QueueMusic, px = 400)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.title, style = MaterialTheme.typography.titleMedium, color = pal.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(c.subtitle, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        Text(
                            "${c.tracks.size} songs · " + if (missing == 0) "all downloaded" else "$missing not downloaded yet",
                            color = pal.textFaint, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val sel = selected.toSet()
                    val n = c.tracks.count { it.videoId in sel && !done.containsKey(it.videoId) }
                    Pill(if (n == 0) "Nothing new" else "Download $n", n > 0, {
                        val added = if (c.isAlbum) DownloadManager.enqueueAlbum(c, sel) else DownloadManager.enqueuePlaylist(c, sel)
                        onToast(if (added > 0) "Added $added song${if (added == 1) "" else "s"} to downloads" else "Already downloaded")
                    })
                    if (!c.isAlbum) {
                        Pill(if (isSynced) "Synced ✓" else "Keep in sync", isSynced, {
                            if (isSynced) {
                                DownloadManager.forgetPlaylist(c.id.removePrefix("VL")); onToast("Stopped syncing this playlist")
                            } else {
                                val added = DownloadManager.enqueuePlaylist(c, remember = true)
                                onToast("Syncing — $added new song${if (added == 1) "" else "s"} queued")
                            }
                        })
                    }
                    Pill(if (selected.size == c.tracks.size) "Select none" else "Select all", false, {
                        if (selected.size == c.tracks.size) selected.clear() else { selected.clear(); selected.addAll(c.tracks.map { it.videoId }) }
                    })
                }
            }
        }
        itemsIndexed(c.tracks, key = { idx, it -> "t$idx-" + it.videoId }) { _, t ->
            val on = t.videoId in selected
            ItemRow(t, onClick = { onPlay(t) }, leading = {
                com.ltots.app.ui.components.LCheckbox(
                    checked = on || done.containsKey(t.videoId),
                    onCheckedChange = { if (it) selected.add(t.videoId) else selected.remove(t.videoId) },
                    enabled = !done.containsKey(t.videoId),
                )
            })
        }
    }
}

// ---- artist ----------------------------------------------------------------------------------

@Composable
private fun ArtistContent(a: ArtistPage, padding: PaddingValues, onOpen: (YtItem, List<YtItem>) -> Unit) {
    val pal = LocalPalette.current
    LazyColumn(Modifier.fillMaxSize(), state = com.ltots.app.ui.rememberReadyList(), contentPadding = padding) {
        item("head") {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                NetImage(a.thumbUrl, 72.dp, CircleShape, placeholder = Icons.Rounded.Person, px = 300)
                Spacer(Modifier.width(14.dp))
                Text(a.name, style = MaterialTheme.typography.headlineSmall, color = pal.text)
            }
        }
        if (a.sections.isEmpty()) item { Text("Nothing to show for this artist here.", color = pal.textDim, modifier = Modifier.padding(16.dp)) }
        a.sections.forEachIndexed { i, s ->
            s.title?.let { t -> item("h$i") { SectionTitle(t, Modifier.padding(start = 12.dp, top = 8.dp)) } }
            itemsIndexed(s.items, key = { idx, it -> "$i-$idx-" + keyOf(it) }) { _, it -> ItemRow(it, onClick = { onOpen(it, s.items) }) }
        }
    }
}

// ---- the shelf: what's downloading, the newest songs as covers, then everything before -----------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfContent(player: PlayerUi, onOpenPlayer: () -> Unit, onVideo: () -> Unit, padding: PaddingValues) {
    val pal = LocalPalette.current
    val tasks by DownloadManager.tasks.collectAsStateWithLifecycle()
    val paused by DownloadManager.paused.collectAsStateWithLifecycle()
    val deleted by DownloadManager.deleted.collectAsStateWithLifecycle()
    val active = tasks.filter { !it.state.finished }
    val history = tasks.filter { it.state.finished }
    val saved by DownloadManager.downloaded.collectAsStateWithLifecycle()
    // The one that's furthest along stands for all of them; the others unfold.
    val first = active.firstOrNull { it.state.active } ?: active.firstOrNull()
    val newest = history.filter { it.state == TaskState.DONE && it.savedUri != null }.sortedByDescending { it.finishedAt }.take(12)
    var unfolded by rememberSaveable { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), state = com.ltots.app.ui.rememberReadyList(), contentPadding = padding) {
        if (first != null) {
            item("now") { NowDownloading(first, active.size - 1, paused, unfolded) { unfolded = !unfolded } }
            if (unfolded) items(active.filter { it.id != first.id }, key = { "q" + it.id }) { TaskRow(it, player, onOpenPlayer) }
        }
        if (newest.isNotEmpty()) {
            item("nh") { SectionTitle("New in your library", Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp)) }
            item("new") {
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(newest, key = { it.id }) { t ->
                        var menu by remember { mutableStateOf(false) }
                        val mine = player.mediaId != null && player.mediaId == playable(t, saved)?.mediaId
                        Column(Modifier.width(116.dp).clip(RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = true }) { playTask(t, saved, player, onOpenPlayer) }.padding(bottom = 6.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                NetImage(t.meta.coverUrl, 116.dp, RoundedCornerShape(12.dp), px = 300)
                                if (mine) PlayingMark(player)
                                QuickMenu(menu, t, saved, player, onOpenPlayer) { menu = false }
                            }
                            Text(t.meta.title, color = pal.text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text(t.meta.artist, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item("video") {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp).clip(RoundedCornerShape(18.dp)).clickable(onClick = onVideo).background(pal.text.copy(alpha = 0.07f))
                    .fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.VideoFile, null, tint = pal.accent)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Find the song in a video", color = pal.text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                    Text("Pick a video or a recording from your phone", color = pal.textDim, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (active.isEmpty() && history.isEmpty() && deleted.isEmpty()) item("none") {
            Text(
                "Search for a song, play it, and save the ones you like with the arrow. They show up here.",
                color = pal.textDim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(28.dp),
            )
        }
        if (history.isNotEmpty()) {
            item("hh") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Earlier", Modifier.weight(1f))
                    if (history.any { it.state == TaskState.FAILED }) {
                        Pill("Retry failed", false, { DownloadManager.retryFailed() })
                        Spacer(Modifier.width(8.dp))
                    }
                    Pill("Clear", false, { DownloadManager.clearFinished() })
                }
            }
            items(history.take(300), key = { "h" + it.id }) { TaskRow(it, player, onOpenPlayer) }
        }
        // Songs LToTS downloaded that were deleted from the phone since: one tap to get back.
        if (deleted.isNotEmpty()) {
            item("dh") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Deleted · ${deleted.size}", Modifier.weight(1f))
                    Pill("Get all back", false, { DownloadManager.redownloadAll() })
                    Spacer(Modifier.width(8.dp))
                    Pill("Forget all", false, { DownloadManager.forgetDeleted() })
                }
            }
            items(deleted, key = { "d" + it.meta.videoId }) { d -> DeletedRow(d) }
        }
    }
}

/** The download under way: its cover, how far it is, and how many wait behind it. */
@Composable
private fun NowDownloading(t: DownloadTask, more: Int, paused: Boolean, unfolded: Boolean, onUnfold: () -> Unit) {
    val pal = LocalPalette.current
    GlassPanel(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), tintBoost = 0.06f) {
        Row(Modifier.clickable(enabled = more > 0, onClick = onUnfold).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            NetImage(t.meta.coverUrl, 72.dp, RoundedCornerShape(14.dp), px = 200)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(t.meta.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        if (paused) "Paused" else if (t.state == TaskState.DOWNLOADING) "${(t.progress * 100).toInt()}%" else t.state.label,
                        if (more > 0) (if (unfolded) "hide $more more" else "$more more waiting") else null,
                    ).joinToString(" · "),
                    color = pal.textDim, style = MaterialTheme.typography.bodySmall,
                )
                val line = Modifier.fillMaxWidth().padding(top = 10.dp).height(5.dp).clip(RoundedCornerShape(3.dp))
                // (Nothing moves by itself: only real progress is drawn.)
                LinearProgressIndicator(
                    progress = { if (t.state == TaskState.DOWNLOADING) t.progress else if (t.state == TaskState.TAGGING || t.state == TaskState.SAVING) 1f else 0f },
                    modifier = line, color = pal.accent, trackColor = pal.text.copy(alpha = 0.12f), drawStopIndicator = {}, gapSize = 0.dp,
                )
            }
            IconButton(onClick = { DownloadManager.setPaused(!paused) }) {
                Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) "Resume" else "Pause", tint = pal.text)
            }
            IconButton(onClick = { if (more > 0) DownloadManager.cancelAll() else DownloadManager.cancel(t.id) }) {
                Icon(Icons.Rounded.Close, if (more > 0) "Cancel all" else "Cancel", tint = pal.textDim)
            }
        }
    }
}

/** The song of a download, to play: the file, or the stream while (or if) there's none. Null if it can't be had that way. */
private fun playable(t: DownloadTask, saved: Map<String, String>): androidx.media3.common.MediaItem? {
    val m = t.meta
    val file = (t.savedUri ?: saved[m.videoId])?.let { Uri.parse(it) }
    if (file != null) return Track(
        id = file.lastPathSegment?.toLongOrNull() ?: -1L, uri = file, title = m.title, artist = m.artist,
        album = m.album ?: "", albumId = -1, durationMs = (m.durationSec ?: 0) * 1000L, sampleRate = null, bitsPerSample = null, mime = null,
    ).toMediaItem()
    return com.ltots.app.playback.StreamSource.item(YtSong(
        m.videoId, m.title, m.artist.split(", ").map { com.ltots.app.ytm.YtRef(it, null) }, album = m.album?.let { com.ltots.app.ytm.YtRef(it, null) },
        durationSec = m.durationSec, thumbUrl = m.coverUrl,
    ))
}

/** Whether a tap on a song here opens the Playing page as well (Settings › Library & accounts › Get page). */
internal fun opensPlaying(): Boolean = com.ltots.app.audio.AudioEngine.settings.value.getOpensPlaying

/** A tap on the song that's playing already: to Playing, and it goes on if it was paused. Staying here: paused, or on again. */
internal fun tappedAgain(player: PlayerUi, onOpenPlayer: () -> Unit) {
    if (!opensPlaying()) { player.togglePlay(); return }
    if (!player.isPlaying && !player.loading) player.togglePlay()
    onOpenPlayer()
}

/** Plays a download at once and opens Playing. */
private fun playTask(t: DownloadTask, saved: Map<String, String>, player: PlayerUi, onOpenPlayer: () -> Unit) {
    val item = playable(t, saved) ?: return
    if (player.mediaId == item.mediaId) { tappedAgain(player, onOpenPlayer); return }
    player.playNow(item)
    if (opensPlaying()) onOpenPlayer()
}

/** Over the cover of the song that's playing. */
@Composable
private fun PlayingMark(player: PlayerUi) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
        if (player.loading) CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        else Icon(if (player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** Hold a song on Get: what can be done with it. */
@Composable
private fun QuickMenu(open: Boolean, t: DownloadTask, saved: Map<String, String>, player: PlayerUi, onOpenPlayer: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.DropdownMenu(open, onDismissRequest = onDismiss) {
        @Composable fun entry(text: String, go: () -> Unit) =
            androidx.compose.material3.DropdownMenuItem(text = { Text(text) }, onClick = { onDismiss(); go() })
        entry("Play and stay here") { playable(t, saved)?.let(player::playNow) }
        entry("Play next") { playable(t, saved)?.let { player.enqueue(it, next = true) } }
        entry("Add to queue") { playable(t, saved)?.let { player.enqueue(it, next = false) } }
        entry("Open Playing") { playable(t, saved)?.let { if (player.mediaId != it.mediaId) player.playNow(it) }; onOpenPlayer() }
        if (t.state.finished) entry("Remove from this list") { DownloadManager.forget(t.id) }
    }
}

/** A deleted download: tap the arrow to download it again, the cross to forget it for good. */
@Composable
private fun DeletedRow(d: com.ltots.app.download.DeletedSong) {
    val pal = LocalPalette.current
    val m = d.meta
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.alpha(0.55f)) { NetImage(m.coverUrl, 46.dp, RoundedCornerShape(10.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(m.title, color = pal.textDim, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(m.artist.takeIf { it.isNotBlank() }, "deleted " + android.text.format.DateUtils.getRelativeTimeSpanString(d.deletedAt, System.currentTimeMillis(), android.text.format.DateUtils.DAY_IN_MILLIS)).joinToString(" · "),
                color = pal.textFaint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { DownloadManager.redownload(m.videoId) }) { Icon(Icons.Rounded.Refresh, "Download again", tint = pal.accent) }
        IconButton(onClick = { DownloadManager.forgetDeleted(m.videoId) }) { Icon(Icons.Rounded.Close, "Forget", tint = pal.textFaint) }
    }
}

/** Profile > App settings · downloads: synced playlists, the song finder's AI, the engine. */
@Composable
internal fun DownloadSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val synced by DownloadManager.synced.collectAsStateWithLifecycle()
    val onToast: (String) -> Unit = { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() }
    if (synced.isNotEmpty()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Synced playlists", Modifier.weight(1f))
            Pill("Sync all", false, {
                scope.launch { onToast("Checking playlists…"); val n = DownloadManager.syncAll(); onToast(if (n == 0) "Everything is up to date" else "$n new songs queued") }
            })
        }
        synced.forEach { SyncedRow(it, onToast) }
    }
    val app by com.ltots.app.audio.AudioEngine.settings.collectAsStateWithLifecycle()
    SectionTitle("Get page")
    SwitchRow(
        "Open Playing with a song", app.getOpensPlaying, { on -> com.ltots.app.audio.AudioEngine.updateSettings { it.copy(getOpensPlaying = on) } },
        sub = "A tap on a song on the Get page plays it and opens the Playing page. Off: it plays and you stay where you are.",
    )
    FinderModelsCard()
    EngineCard(onToast)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskRow(t: DownloadTask, player: PlayerUi, onOpenPlayer: () -> Unit) {
    val pal = LocalPalette.current
    val m = t.meta
    var showLog by remember(t.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val saved by DownloadManager.downloaded.collectAsStateWithLifecycle()
    Column(
        // A tap plays the song, whatever it's doing: saved it's the file, else it's streamed meanwhile. Held: what else there is.
        Modifier.fillMaxWidth().combinedClickable(onLongClick = { menu = true }) {
            if (t.state == TaskState.FAILED) showLog = !showLog else playTask(t, saved, player, onOpenPlayer)
        }.padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val mine = player.mediaId != null && player.mediaId == playable(t, saved)?.mediaId
            Box(contentAlignment = Alignment.Center) {
                NetImage(m.coverUrl, 46.dp, RoundedCornerShape(10.dp))
                if (mine) PlayingMark(player)
                QuickMenu(menu, t, saved, player, onOpenPlayer) { menu = false }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.title, color = if (mine) pal.accent else pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = when (t.state) {
                    TaskState.DONE -> listOfNotNull(m.artist, m.album, t.qualityNote).joinToString(" · ")
                    TaskState.FAILED -> t.error ?: "Failed"
                    TaskState.SKIPPED -> "${m.artist} · ${t.error ?: t.state.label}"
                    TaskState.DOWNLOADING -> "${m.artist} · ${(t.progress * 100).toInt()}%"
                    else -> "${m.artist} · ${t.state.label}"
                }
                Text(
                    sub, color = if (t.state == TaskState.FAILED) Color(0xFFFF8A80) else pal.textDim,
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            when (t.state) {
                TaskState.FAILED, TaskState.CANCELED -> IconButton(onClick = { DownloadManager.retry(t.id) }) { Icon(Icons.Rounded.Refresh, "Retry", tint = pal.text) }
                TaskState.SKIPPED -> if (t.error == DownloadManager.IN_LIBRARY) Pill("Get anyway", false, { DownloadManager.downloadAnyway(t.id) })
                    else Icon(Icons.Rounded.CheckCircle, null, tint = pal.accent, modifier = Modifier.padding(12.dp))
                TaskState.DONE -> Icon(Icons.Rounded.CheckCircle, null, tint = pal.accent, modifier = Modifier.padding(12.dp))
                else -> IconButton(onClick = { DownloadManager.cancel(t.id) }) { Icon(Icons.Rounded.Close, "Cancel", tint = pal.textDim) }
            }
        }
        if (t.state.active || t.state == TaskState.QUEUED) {
            if (t.state == TaskState.DOWNLOADING) LinearProgressIndicator(
                progress = { t.progress }, color = pal.accent, trackColor = pal.text.copy(alpha = 0.1f),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
            ) else if (t.state != TaskState.QUEUED) LinearProgressIndicator(
                color = pal.accent, trackColor = pal.text.copy(alpha = 0.1f),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
            )
        }
        if (showLog && t.state == TaskState.FAILED) {
            DetailsBox(t.log ?: (t.error ?: "No details were recorded."), "LToTS download log — ${m.title}")
        }
    }
}

/** Scrollable, copyable technical details (what yt-dlp said). */
@Composable
private fun DetailsBox(text: String, clipLabel: String) {
    val pal = LocalPalette.current
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Box(
            Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.35f)).verticalScroll(rememberScrollState()).padding(10.dp)
        ) {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(text, color = pal.textDim, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Pill("Copy details", false, {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(android.content.ClipData.newPlainText(clipLabel, text))
        })
    }
}

@Composable
private fun SyncedRow(p: SyncedPlaylist, onToast: (String) -> Unit) {
    val pal = LocalPalette.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        NetImage(p.thumbUrl, 46.dp, RoundedCornerShape(10.dp), placeholder = Icons.AutoMirrored.Rounded.QueueMusic)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${p.trackCount} songs · synced ${ago(p.lastSync)}", color = pal.textDim, style = MaterialTheme.typography.bodySmall)
        }
        if (busy) CircularProgressIndicator(color = pal.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp).padding(end = 4.dp))
        else IconButton(onClick = {
            busy = true
            scope.launch {
                val n = runCatching { DownloadManager.sync(p.playlistId) }.getOrElse { onToast("Couldn't sync: ${it.message}"); -1 }
                if (n >= 0) onToast(if (n == 0) "“${p.title}” is up to date" else "$n new song${if (n == 1) "" else "s"} queued")
                busy = false
            }
        }) { Icon(Icons.Rounded.Sync, "Sync", tint = pal.text) }
        IconButton(onClick = { DownloadManager.forgetPlaylist(p.playlistId) }) { Icon(Icons.Rounded.Close, "Stop syncing", tint = pal.textFaint) }
    }
}

@Composable
private fun EngineCard(onToast: (String) -> Unit) {
    val pal = LocalPalette.current
    val scope = rememberCoroutineScope()
    val engine by Engine.state.collectAsStateWithLifecycle()
    val settings by DownloadManager.settings.collectAsStateWithLifecycle()
    var testing by remember { mutableStateOf(false) }
    var testReport by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(16.dp)) {
        SectionTitle("Download settings")
        Text("Downloads at once", color = pal.text)
        (1..MAX_DOWNLOADS_AT_ONCE).chunked(5).forEach { row ->
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { n ->
                    Box(
                        Modifier.size(44.dp).clip(CircleShape)
                            .background(if (settings.concurrency == n) pal.accent else pal.text.copy(alpha = 0.08f))
                            .clickable { DownloadManager.updateSettings { it.copy(concurrency = n) } },
                        contentAlignment = Alignment.Center,
                    ) { Text("$n", color = if (settings.concurrency == n) pal.onAccent else pal.text, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        SwitchRow(
            "Prefer official audio", settings.preferOfficialAudio, { on -> DownloadManager.updateSettings { it.copy(preferOfficialAudio = on) } },
            sub = "When you pick a music video, download the album version of the song instead (cleaner audio, proper tags).",
        )
        Spacer(Modifier.height(10.dp))
        SectionTitle("Download engine")
        Text(
            buildString {
                append("yt-dlp ").append(engine.version ?: Engine.BUNDLED_YTDLP)
                if (engine.lastCheck > 0) append(" · checked ").append(ago(engine.lastCheck))
                if (engine.preparing) append(" · starting…")
            },
            color = pal.textDim, style = MaterialTheme.typography.bodySmall,
        )
        engine.error?.let { Text(it, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(if (engine.updating) "Updating…" else "Update engine", false, {
                if (DownloadManager.hasWork()) onToast("Let the current downloads finish first")
                else if (!engine.updating) scope.launch { onToast(Engine.update()) }
            })
            Spacer(Modifier.width(8.dp))
            Pill(if (testing) "Testing…" else "Test engine", false, {
                if (!testing) { testing = true; scope.launch { testReport = Engine.selfTest(); testing = false } }
            })
        }
        Text("If downloads fail: Update engine, then Test engine. Tap a failed song to see why.",
            color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        testReport?.let { DetailsBox(it, "LToTS engine test") }
    }
}

private fun ago(t: Long): String {
    if (t <= 0) return "never"
    val m = (System.currentTimeMillis() - t) / 60000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 60 * 24 -> "${m / 60} h ago"
        else -> "${m / (60 * 24)} days ago"
    }
}

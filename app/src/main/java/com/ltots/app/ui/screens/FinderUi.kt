package com.ltots.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.VideoFile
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.ltots.app.data.Track
import com.ltots.app.download.DownloadManager
import com.ltots.app.identify.AiModels
import com.ltots.app.identify.ClipSource
import com.ltots.app.identify.FinderEntry
import com.ltots.app.identify.FinderState
import com.ltots.app.identify.IdentifyMode
import com.ltots.app.identify.IdentifyProgress
import com.ltots.app.identify.IdentifyRetry
import com.ltots.app.identify.Preview
import com.ltots.app.identify.SongFinder
import com.ltots.app.identify.Step
import com.ltots.app.identify.StepState
import com.ltots.app.identify.Suggestion
import com.ltots.app.ui.PlayerUi
import com.ltots.app.ui.components.NetImage
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.SectionTitle
import com.ltots.app.ui.theme.LocalPalette
import kotlinx.coroutines.launch

/** The song finder's other ways in (a video link goes straight into the search bar). */
internal class FinderInputs(val listen: () -> Unit, val video: () -> Unit)

@Composable
internal fun rememberFinderInputs(onToast: (String) -> Unit): FinderInputs {
    val context = LocalContext.current
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) SongFinder.start(ClipSource.Mic) else onToast("LToTS needs the microphone to listen")
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SongFinder.start(ClipSource.LocalFile(uri, displayName(context, uri)))
    }
    return FinderInputs(
        listen = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) SongFinder.start(ClipSource.Mic)
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        },
        video = { runCatching { picker.launch(arrayOf("video/*", "audio/*")) } },
    )
}

private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

/**
 * The song finder's content on the Get tab: every link given to it, one under the other, each
 * with its search in progress or its best matches.
 */
@Composable
fun FinderList(
    entries: List<FinderEntry>,
    player: PlayerUi,
    onOpenPlayer: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onToast: (String) -> Unit,
    padding: PaddingValues = PaddingValues(bottom = 12.dp),
) {
    val pal = LocalPalette.current
    // Which match is unfolded per link (absent: the first one; "": none), and "How it was found".
    val unfolded = remember { mutableStateMapOf<Long, String>() }
    val stepsShown = remember { mutableStateMapOf<Long, Boolean>() }
    // "Download & play": play it as soon as the download lands.
    var playWhenReady by remember { mutableStateOf<Suggestion?>(null) }
    val done by DownloadManager.downloaded.collectAsStateWithLifecycle()
    LaunchedEffect(done, playWhenReady) {
        val want = playWhenReady ?: return@LaunchedEffect
        val id = songOf(want).videoId
        val uriStr = done[id] ?: return@LaunchedEffect
        playWhenReady = null
        val uri = Uri.parse(uriStr)
        player.play(listOf(Track(
            id = uri.lastPathSegment?.toLongOrNull() ?: -1L, uri = uri, title = want.title, artist = want.artist,
            album = want.album ?: "", albumId = -1, durationMs = (want.song?.durationSec ?: 0) * 1000L,
            sampleRate = null, bitsPerSample = null, mime = null,
        )), 0)
        onOpenPlayer()
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        if (entries.size > 1) item("clear") {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${entries.size} links", color = pal.textDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Pill("Clear all", false, { Preview.stop(); SongFinder.clear() })
            }
        }
        for (e in entries) when (val s = e.state) {
            is FinderState.Waiting -> item("w${e.id}") { FinderHeader("In line…", s.label, e.id) }
            is FinderState.Listening -> item("l${e.id}") { ListeningView(s, e.id) }
            is FinderState.Working -> {
                item("h${e.id}") { FinderHeader("Finding the song…", s.label, e.id) }
                item("s${e.id}") { Steps(s.progress) }
            }
            is FinderState.Failed -> {
                item("h${e.id}") { FinderHeader("No match", s.label, e.id) }
                item("m${e.id}") {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.ErrorOutline, null, tint = pal.textDim, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(s.message, color = pal.textDim, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                s.signIn?.let { p -> item("i${e.id}") { SignInRow(p, e.id) } }
                // It was recognised, but there was nothing to download: that can be different next time.
                if (s.nothingToDownload) item("t${e.id}") { Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { Pill("Try again", true, { SongFinder.retry(e.id) }) } }
                // Only once there's a sound to search differently.
                if (s.progress.steps[Step.SOUND] == StepState.DONE) item("r${e.id}") { RetryRow(e.id, s.progress) }
                item("s${e.id}") { Steps(s.progress) }
                item("a${e.id}") { FinderModelsCard(onlyMissing = true) }
            }
            is FinderState.Results -> {
                item("h${e.id}") {
                    val songs = s.suggestions.mapNotNull { it.part }.distinct().size
                    FinderHeader(
                        if (songs >= 2) "$songs songs in this video" else "Best matches",
                        (if (songs >= 2) "In the order they play · " else "Most likely first · ") + s.label, e.id,
                    )
                }
                val open = unfolded[e.id] ?: s.suggestions.firstOrNull()?.let { keyOf(it) } ?: ""
                itemsIndexed(s.suggestions, key = { i, it -> "${e.id}-$i-" + keyOf(it) }) { i, sug ->
                    SuggestionRow(i + 1, sug, expanded = open == keyOf(sug), onClick = { unfolded[e.id] = if (open == keyOf(sug)) "" else keyOf(sug) },
                        player = player, onOpenPlayer = onOpenPlayer, onOpenAlbum = onOpenAlbum, onOpenArtist = onOpenArtist, onToast = onToast,
                        onDownloadAndPlay = { playWhenReady = it })
                }
                item("r${e.id}") { RetryRow(e.id, s.progress) }
                item("s${e.id}") {
                    val shown = stepsShown[e.id] == true
                    Column(Modifier.padding(top = 8.dp)) {
                        Text(
                            if (shown) "Hide how it was found" else "How it was found",
                            color = pal.accent, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { stepsShown[e.id] = !shown }.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        if (shown) Steps(s.progress)
                    }
                }
                item("a${e.id}") { FinderModelsCard(onlyMissing = true) }
            }
        }
    }
}

/** "Sign in to Instagram" — then the same link is tried again by itself. */
@Composable
private fun SignInRow(p: com.ltots.app.identify.Platform, id: Long) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Pill("Sign in to ${p.label}", true, {
            com.ltots.app.ui.components.SignInHost.open(com.ltots.app.ui.components.SignInTarget.Site(p)) { SongFinder.retry(id) }
        })
    }
}

/**
 * The heavier ways to search the same clip, each on a tap and only with its AI model there (the
 * model card below downloads them). What was just tried isn't offered again.
 */
@Composable
private fun RetryRow(id: Long, progress: IdentifyProgress) {
    val models by AiModels.status.collectAsStateWithLifecycle()
    fun tried(s: Step) = progress.steps[s] == StepState.DONE || progress.steps[s] == StepState.FAILED
    val uvr = AiModels.Model.SEPARATOR in models.installed && !tried(Step.SEPARATE)
    val whisper = AiModels.Model.LYRICS in models.installed && !tried(Step.LYRICS)
    if (!uvr && !whisper) return
    fun again(mode: IdentifyMode) { Preview.stop(); IdentifyRetry.start(id, mode) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text("Not it? Search the same sound another way (slower):", color = LocalPalette.current.textFaint, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (uvr) Pill("Retry with vocal isolation (UVR)", false, { again(IdentifyMode.VOCAL_ISOLATION) })
            if (whisper) Pill("Search by lyrics (Whisper)", false, { again(IdentifyMode.LYRICS) })
        }
    }
}

/** A link's title, with the X that stops it or closes its results. */
@Composable
private fun FinderHeader(title: String, label: String, id: Long) {
    val pal = LocalPalette.current
    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = pal.text)
            Text(label, color = pal.textFaint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { Preview.stop(); SongFinder.cancel(id) }) { Icon(Icons.Rounded.Close, "Close", tint = pal.textDim) }
    }
}

@Composable
private fun ListeningView(s: FinderState.Listening, id: Long) {
    val pal = LocalPalette.current
    val pulse = rememberInfiniteTransition(label = "pulse")
    val p by pulse.animateFloat(1f, 1.12f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "p")
    val level by animateFloatAsState(s.level, label = "level")
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.padding(top = 20.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(150.dp).scale(p + level * 0.35f).clip(CircleShape).background(pal.accent.copy(alpha = 0.18f)))
            Box(Modifier.size(104.dp).clip(CircleShape).background(pal.accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Mic, null, tint = pal.onAccent, modifier = Modifier.size(44.dp))
            }
        }
        Spacer(Modifier.height(22.dp))
        Text("Listening…", style = MaterialTheme.typography.titleMedium, color = pal.text)
        Text("Hold the phone near the music · ${s.secondsLeft} s", color = pal.textDim, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        Pill("Cancel", false, { SongFinder.cancel(id) })
    }
}

@Composable
private fun Steps(p: IdentifyProgress) {
    val pal = LocalPalette.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        for (step in Step.entries) {
            val st = p.steps[step] ?: StepState.WAITING
            // The AI steps only show when they were asked for.
            if (st == StepState.SKIPPED && (step == Step.SEPARATE || step == Step.LYRICS || step == Step.COMPARE)) continue
            Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                    when (st) {
                        StepState.RUNNING -> CircularProgressIndicator(color = pal.accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        StepState.DONE -> Icon(Icons.Rounded.CheckCircle, null, tint = pal.accent, modifier = Modifier.size(18.dp))
                        StepState.SKIPPED -> Icon(Icons.Rounded.RemoveCircleOutline, null, tint = pal.textFaint, modifier = Modifier.size(18.dp))
                        StepState.FAILED -> Icon(Icons.Rounded.ErrorOutline, null, tint = Color(0xFFFF8A80), modifier = Modifier.size(18.dp))
                        StepState.WAITING -> Box(Modifier.size(8.dp).clip(CircleShape).background(pal.textFaint.copy(alpha = 0.5f)))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        step.label, style = MaterialTheme.typography.bodyMedium,
                        color = if (st == StepState.WAITING || st == StepState.SKIPPED) pal.textFaint else pal.text,
                        fontWeight = if (st == StepState.RUNNING) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    p.details[step]?.let { Text(it, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    if (st == StepState.RUNNING && p.fraction != null) LinearProgressIndicator(
                        progress = { p.fraction }, color = pal.accent, trackColor = pal.text.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
            }
        }
    }
}

private fun keyOf(s: Suggestion) = s.song?.videoId ?: (s.identityKey + (s.version ?: ""))

/** The song to download for a match. */
private fun songOf(s: Suggestion): com.ltots.app.ytm.YtSong =
    s.song ?: com.ltots.app.download.OtherSources.notOnYouTube(s.title, s.artist, s.album, s.coverUrl)

@Composable
private fun SuggestionRow(
    rank: Int, s: Suggestion, expanded: Boolean, onClick: () -> Unit,
    player: PlayerUi, onOpenPlayer: () -> Unit, onOpenAlbum: (String) -> Unit, onOpenArtist: (String) -> Unit,
    onToast: (String) -> Unit, onDownloadAndPlay: (Suggestion) -> Unit,
) {
    val pal = LocalPalette.current
    val scope = rememberCoroutineScope()
    val preview by Preview.state.collectAsStateWithLifecycle()
    val done by DownloadManager.downloaded.collectAsStateWithLifecycle()
    val key = keyOf(s)
    // A tap plays the match, like every song on this page; the arrow at its end unfolds the rest of what can be done with it.
    fun play() {
        val song = songOf(s)
        Preview.stop()
        if (player.streaming == song.videoId) { tappedAgain(player, onOpenPlayer); return }
        player.playSongs(listOf(song), 0) { savedTrack(it, done[it.videoId]) }
        if (opensPlaying()) onOpenPlayer()
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).clip(RoundedCornerShape(16.dp))
            .background(if (expanded) pal.text.copy(alpha = 0.06f) else Color.Transparent)
            .clickable(onClickLabel = "Play", onClick = ::play).padding(start = 8.dp, end = 2.dp, top = 8.dp, bottom = 8.dp)
    ) {
        s.part?.let { part ->
            // A clip with several songs: which one this is and when it plays.
            Text(
                "Song $part" + (s.heardAt.takeIf { it.isNotEmpty() }?.let { at -> " · at " + at.take(3).joinToString(", ") { "%d:%02d".format(it.toInt() / 60, it.toInt() % 60) } } ?: ""),
                color = pal.accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 24.dp, bottom = 4.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$rank", color = if (rank == 1 || s.part != null) pal.accent else pal.textFaint, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(24.dp))
            NetImage(s.coverUrl, 52.dp, RoundedCornerShape(10.dp), placeholder = Icons.Rounded.MusicNote)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    s.version?.let {
                        Spacer(Modifier.width(6.dp))
                        Text(it, color = pal.accent, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(pal.accent.copy(alpha = 0.15f)).padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                }
                Text(listOfNotNull(s.artist, s.album).joinToString(" · "), color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Box(Modifier.width(70.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(pal.text.copy(alpha = 0.1f))) {
                        Box(Modifier.fillMaxWidth(s.confidence.toFloat().coerceIn(0.03f, 1f)).height(4.dp).background(pal.accent))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("${(s.confidence * 100).toInt()}% likely", color = pal.textFaint, style = MaterialTheme.typography.labelSmall)
                }
            }
            if (done.containsKey(songOf(s).videoId)) Icon(Icons.Rounded.CheckCircle, "Downloaded", tint = pal.accent, modifier = Modifier.size(22.dp))
            IconButton(onClick = onClick) { Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "Less" else "More about ${s.title}", tint = pal.textDim) }
        }
        if (expanded) {
            Column(Modifier.padding(start = 24.dp, top = 8.dp)) {
                s.reasons.take(3).forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AutoAwesome, null, tint = pal.textFaint, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(r, color = pal.textDim, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val song = s.song
                    // Not on YouTube Music: it's fetched from wherever else it is.
                    val wanted = songOf(s)
                    run {
                        val isDone = done.containsKey(wanted.videoId)
                        Pill(if (isDone) "Downloaded ✓" else "Download", !isDone, {
                            val n = DownloadManager.enqueueSong(wanted)
                            onToast(if (n > 0) "Downloading “${wanted.title}”" else "Already downloaded or in the queue")
                        })
                        Pill("Download & play", false, {
                            Preview.stop()
                            DownloadManager.enqueueSong(wanted)
                            onDownloadAndPlay(s)
                            if (!isDone) onToast("Downloading “${wanted.title}” — it plays when it's ready")
                        })
                    }
                    val previewing = preview.id == key
                    if (s.previewUrl != null || (song != null && com.ltots.app.download.OtherSources.onYouTube(song.videoId))) Pill(
                        when { previewing && preview.loading -> "Loading…"; previewing -> "Stop preview"; else -> "Preview" }, previewing, {
                            scope.launch {
                                Preview.toggle(key, s.previewUrl, song?.videoId?.takeIf(com.ltots.app.download.OtherSources::onYouTube)) { if (player.isPlaying) player.togglePlay() }
                                Preview.state.value.error?.let(onToast)
                            }
                        })
                    song?.album?.id?.let { id -> Pill("Open album", false, { Preview.stop(); onOpenAlbum(id) }) }
                    song?.artists?.firstOrNull { it.id != null }?.id?.let { id -> Pill("Artist", false, { Preview.stop(); onOpenArtist(id) }) }
                }
                if (s.song == null || !com.ltots.app.download.OtherSources.onYouTube(s.song.videoId)) Text("Not on YouTube Music: this copy comes from another site.", color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** Download / remove the song finder's AI models. */
@Composable
fun FinderModelsCard(onlyMissing: Boolean = false) {
    val pal = LocalPalette.current
    val st by AiModels.status.collectAsStateWithLifecycle()
    val models = AiModels.Model.entries.filter { it.forFinder && (!onlyMissing || it !in st.installed) }
    if (models.isEmpty()) return
    Column(Modifier.padding(16.dp)) {
        SectionTitle("Song finder AI")
        Text(
            "Runs on your phone. Downloaded once, then works offline (matching the sound still needs the internet).",
            color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp),
        )
        for (m in models) {
            val installed = m in st.installed
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.title, color = pal.text, fontWeight = FontWeight.SemiBold)
                    Text("${m.purpose} · ${m.bytes / 1_000_000} MB", color = pal.textDim, style = MaterialTheme.typography.bodySmall)
                    if (st.downloading == m) LinearProgressIndicator(
                        progress = { st.progress }, color = pal.accent, trackColor = pal.text.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
                Spacer(Modifier.width(8.dp))
                when {
                    st.downloading == m -> Text("${(st.progress * 100).toInt()}%", color = pal.textDim)
                    installed -> Pill("Remove", false, { AiModels.remove(m) })
                    else -> Pill("Download", true, { SongFinder.downloadModel(m) }, enabled = st.downloading == null)
                }
            }
        }
        st.error?.let { Text(it, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall) }
    }
}

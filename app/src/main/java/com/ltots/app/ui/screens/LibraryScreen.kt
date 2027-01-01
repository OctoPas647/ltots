package com.ltots.app.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.horizontalScroll
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.platform.LocalConfiguration
import com.ltots.app.ui.PageBars
import com.ltots.app.ui.rememberTopArea
import com.ltots.app.ui.components.GlassScrollbar
import com.ltots.app.ui.components.LocalScrollbarHost
import com.ltots.app.ui.components.RegisterScroll
import com.ltots.app.ui.components.ScrollLabel
import com.ltots.app.ui.components.ScrollbarHost
import com.ltots.app.ui.components.initialOf
import androidx.compose.ui.platform.LocalDensity
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.ltots.app.ui.glass.LocalBackdrop
import com.ltots.app.ui.glass.LocalGlassOverContent
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import com.ltots.app.ui.components.LETTERS_ROOM
import com.ltots.app.ui.components.litByLetter
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.ltots.app.audio.AudioEngine
import com.ltots.app.ui.topInset
import com.ltots.app.data.LocalLibrary
import com.ltots.app.data.Mix
import com.ltots.app.data.Mixes
import com.ltots.app.data.SongSort
import com.ltots.app.data.SongSorter
import com.ltots.app.data.Track
import com.ltots.app.ui.bottomChrome
import com.ltots.app.ui.PlayerUi
import com.ltots.app.ui.components.Logo
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.SegmentedToggle
import com.ltots.app.ui.components.formatTime
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.glass.glass
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.LocalThemeConfig
import java.util.Locale

private enum class LibView { SONGS, ALBUMS, ARTISTS, MIXES, DUPLICATES }

private data class Group(val title: String, val subtitle: String, val tracks: List<Track>)

@Composable
fun LibraryScreen(player: PlayerUi, onOpenPlayer: () -> Unit, onOpenHistory: () -> Unit = {}) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val audioPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    fun granted() = ContextCompat.checkSelfPermission(context, audioPerm) == PackageManager.PERMISSION_GRANTED
    var hasPerm by remember { mutableStateOf(granted()) }
    var reload by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerm = granted()
        LocalLibrary.invalidate() // what was read without the permission isn't all there is
        reload++
    }
    LaunchedEffect(Unit) {
        if (!hasPerm) {
            val perms = buildList {
                add(audioPerm)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            launcher.launch(perms.toTypedArray())
        }
    }

    val downloadsDone by com.ltots.app.download.DownloadManager.libraryVersion.collectAsStateWithLifecycle()
    // Shown straight from memory when the tab opens again; only re-read when something changed.
    val allTracks by produceState(if (hasPerm) LocalLibrary.cached() ?: emptyList() else emptyList(), hasPerm, reload, downloadsDone) {
        value = if (hasPerm) LocalLibrary.loadForScreen(context) else emptyList()
    }

    // Songs or All: what isn't a song (recordings, voice notes, call recordings, ringtones, short
    // sounds…) is told apart by its folder, name and tags, and the rest by the AI listening to it.
    var showAll by rememberSaveable { mutableStateOf(false) }
    val kindVerdicts by com.ltots.app.data.SongKinds.verdicts.collectAsStateWithLifecycle()
    val sorting by com.ltots.app.data.SongKinds.progress.collectAsStateWithLifecycle()
    val aiModels by com.ltots.app.identify.AiModels.status.collectAsStateWithLifecycle()
    val kindsAi = com.ltots.app.identify.AiModels.Model.MOODS in aiModels.installed
    LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.ltots.app.data.SongKinds.load() } }
    // (Sorted out off the main thread; the same library again is there from the first picture. Null: not yet.)
    val sortedOut by produceState(com.ltots.app.data.SongKinds.peekSongs(allTracks, kindVerdicts), allTracks, kindVerdicts) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { com.ltots.app.data.SongKinds.songs(allTracks, kindVerdicts) }
    }
    val songsOnly = sortedOut ?: emptyList<Track>()
    val tracks = if (showAll) allTracks else songsOnly

    var query by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf(LibView.SONGS) }
    var openGroup by remember { mutableStateOf<Group?>(null) }
    // The same recording saved more than once: looked for when it's asked for, not each time the page
    // opens. Null: not looked yet (for these songs).
    var duplicates by remember(songsOnly) { mutableStateOf<List<List<Track>>?>(null) }
    LaunchedEffect(songsOnly, view) {
        if (view == LibView.DUPLICATES && duplicates == null) {
            duplicates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { com.ltots.app.data.Duplicates.groups(songsOnly) }
        }
    }

    // The order of the Songs list (and so what plays next): a button's pick on this page, kept
    // until the app restarts, or else the one in App settings. Neither changes the other.
    val settings by AudioEngine.settings.collectAsStateWithLifecycle()
    val quickSort by SongSorter.quick.collectAsStateWithLifecycle()
    val sortBy = quickSort ?: settings.songSort
    val colors by SongSorter.colors.collectAsStateWithLifecycle()
    if (sortBy == SongSort.COLOR) LaunchedEffect(tracks) { SongSorter.findColors(context, tracks) }

    // Each song's real genre and popularity, from music databases: what was found so far. Looking up
    // more, and listening to files nobody is sure about, is for the user to start (LibraryScanBar).
    val genres by com.ltots.app.data.GenreFinder.genres.collectAsStateWithLifecycle()
    val popularity by com.ltots.app.data.GenreFinder.popularity.collectAsStateWithLifecycle()
    val lookingUp by com.ltots.app.data.GenreFinder.busy.collectAsStateWithLifecycle()
    val noGenreYet by com.ltots.app.data.GenreFinder.missing.collectAsStateWithLifecycle()
    LaunchedEffect(tracks) { if (tracks.isNotEmpty()) com.ltots.app.data.GenreFinder.showKnown(tracks) }
    val plays by com.ltots.app.data.PlayStats.plays.collectAsStateWithLifecycle()
    // What the mood model heard in each song, for themes and AI albums.
    val moods by com.ltots.app.moods.MoodIndex.embeddings.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.ltots.app.moods.MoodIndex.load() } }
    var showFilter by remember { mutableStateOf(false) }

    // The library after the user's filters (hidden artists, popular songs only), with genres.
    val shown = remember(tracks, genres, popularity, plays, lookingUp, settings.hiddenArtists, settings.onlyHits, settings.onlyMostPlayed, noGenreYet > 0) {
        // (Songs whose popularity isn't known stay in until they've been looked up.)
        com.ltots.app.data.LibraryFilter.apply(com.ltots.app.data.GenreFinder.apply(tracks, genres), settings, popularity, plays, lookingUp || noGenreYet > 0)
    }

    val filtered = remember(shown, query) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) shown else shown.filter {
            it.title.lowercase(Locale.ROOT).contains(q) || it.artist.lowercase(Locale.ROOT).contains(q) ||
                it.album.lowercase(Locale.ROOT).contains(q)
        }
    }

    // The top of the page: single things floating over the songs (Look > Glass > Glass Library buttons: of glass, or plain).
    val cfg = LocalThemeConfig.current
    val density = LocalDensity.current
    val headerGlass = cfg.libraryHeaderGlass
    val inner = pal.text.copy(alpha = 0.08f)

    // By default the clock and status icons are hidden on this page and the buttons stand beside the camera;
    // with them shown (Look > Library page) the buttons are right below.
    val compactTop = !cfg.libraryStatusBar
    PageBars.StatusBar(hide = compactTop && !cfg.hideStatusBar, show = cfg.libraryStatusBar && cfg.hideStatusBar)
    val area = rememberTopArea()
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    // Songs and Albums to the left of the camera, Artists and Mixes to the right: inside the screen's rounded
    // corners, and clear of the camera. With the clock shown, or the camera elsewhere, they're one row below.
    val around = compactTop && area.hasCutout && area.cutoutLeft > 110.dp && screenWidth - area.cutoutRight > 110.dp
    val placesTop = when {
        !compactTop -> topInset() + 6.dp
        around || !area.hasCutout -> area.minTop(CORNER_PAD, 60.dp, PLACE_HEIGHT / 2)
        else -> maxOf(area.cutoutBottom + 4.dp, area.minTop(CORNER_PAD, 60.dp, PLACE_HEIGHT / 2))
    }
    val placesEnd = placesTop + PLACE_HEIGHT + 8.dp
    val albums = remember(filtered) { filtered.distinctBy { it.albumId }.size }
    val artists = remember(filtered) { filtered.distinctBy { it.artist }.size }
    fun show(v: LibView) { view = v; openGroup = null }
    androidx.activity.compose.BackHandler(enabled = view != LibView.SONGS && openGroup == null) { view = LibView.SONGS }
    // Songs pass behind what floats here: it has to be solid enough to read.
    val solid = com.ltots.app.ui.glass.pageBase(cfg.pureBlack, pal.dark).copy(alpha = if (headerGlass) 0.72f else 0.94f)

    val places: @Composable () -> Unit = {
        @Composable fun RowScope.place(v: LibView, name: String) = Floating(headerGlass, RoundedCornerShape(50), if (view == v) pal.accent else solid, Modifier.weight(1f).height(PLACE_HEIGHT)) {
            Box(
                Modifier.fillMaxSize().clickable { show(v) }.semantics { selected = view == v }, contentAlignment = Alignment.Center,
            ) {
                Text(
                    name, color = if (view == v) pal.onAccent else pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                    // (Its size follows the button, not the phone's text size: between the camera and the corner there's no more room.)
                    fontSize = with(density) { 13.5.dp.toSp() },
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = CORNER_PAD, end = CORNER_PAD, top = placesTop), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (around) {
                Row(Modifier.width(area.cutoutLeft - CORNER_PAD - 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { place(LibView.SONGS, "Songs"); place(LibView.ALBUMS, "Albums") }
                Spacer(Modifier.weight(1f))
                Row(Modifier.width(screenWidth - area.cutoutRight - CORNER_PAD - 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { place(LibView.ARTISTS, "Artists"); place(LibView.MIXES, "Mixes") }
            } else { place(LibView.SONGS, "Songs"); place(LibView.ALBUMS, "Albums"); place(LibView.ARTISTS, "Artists"); place(LibView.MIXES, "Mixes") }
        }
    }

    // The logo, the search and shuffle: each on its own. They go as you scroll down, and come back on the way up.
    val finder: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().height(FINDER_HEIGHT).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Logo(46.dp)
            Floating(headerGlass, RoundedCornerShape(24.dp), solid, Modifier.weight(1f).height(48.dp)) {
                Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = pal.textDim, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text(
                            when {
                                songsOnly.isEmpty() -> "Search your music"
                                view == LibView.ALBUMS -> "Search ${"%,d".format(Locale.ROOT, albums)} albums"
                                view == LibView.ARTISTS -> "Search ${"%,d".format(Locale.ROOT, artists)} artists"
                                else -> "Search ${"%,d".format(Locale.ROOT, songsOnly.size)} songs"
                            },
                            color = pal.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        BasicTextField(
                            query, { query = it }, singleLine = true,
                            textStyle = TextStyle(color = pal.text, fontSize = 16.sp),
                            cursorBrush = SolidColor(pal.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }, Modifier.size(42.dp)) { Icon(Icons.Rounded.Close, "Clear", tint = pal.text) }
                    else IconButton(onClick = onOpenHistory, Modifier.size(42.dp)) { Icon(Icons.Rounded.History, "History", tint = pal.textDim) }
                }
            }
            Floating(headerGlass, CircleShape, if (filtered.isEmpty()) solid else pal.accent, Modifier.size(48.dp)) {
                Box(
                    Modifier.fillMaxSize().clickable(enabled = filtered.isNotEmpty()) { player.play(filtered, filtered.indices.random(), shuffle = true); onOpenPlayer() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Shuffle, "Shuffle all", tint = if (filtered.isEmpty()) pal.textFaint else pal.onAccent, modifier = Modifier.size(23.dp)) }
            }
        }
    }

    // Goes up with the songs: how they're sorted, and what's left out.
    val more: @Composable ColumnScope.() -> Unit = {
        if (hasPerm && allTracks.isNotEmpty() && openGroup == null && (view == LibView.SONGS || view == LibView.DUPLICATES)) {
            val filtering = settings.hiddenArtists.isNotEmpty() || settings.onlyHits || settings.onlyMostPlayed
            Row(
                Modifier.padding(bottom = 6.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                // Songs / All: only real songs, or every audio file on the phone.
                SegmentedToggle(listOf("Songs", "All"), if (showAll) 1 else 0, background = inner) { showAll = it == 1; openGroup = null }
                Pill("Filter", filtering, { showFilter = true })
                for (o in listOf(SongSort.COLOR, SongSort.GENRE)) Pill(o.label, sortBy == o, { SongSorter.setQuick(if (quickSort == o) null else o) })
                // The same recording saved more than once (remixes, live and sped-up versions don't count).
                Pill(
                    duplicates.orEmpty().sumOf { it.size - 1 }.let { if (it == 0) "Duplicates" else "Duplicates · $it" },
                    view == LibView.DUPLICATES, { show(if (view == LibView.DUPLICATES) LibView.SONGS else LibView.DUPLICATES) },
                )
            }
            val readingColors = remember(tracks, colors, sortBy) { sortBy == SongSort.COLOR && tracks.any { it.id !in colors } }
            val said = listOfNotNull(
                when {
                    sorting != null -> "${if (kindsAi) "AI is sorting" else "Sorting"} ${sorting!!.done}/${sorting!!.total} files…"
                    sortedOut == null -> null
                    showAll && allTracks.size > songsOnly.size -> "${allTracks.size - songsOnly.size} aren't songs"
                    !showAll && allTracks.size > songsOnly.size -> "${allTracks.size - songsOnly.size} recordings & sounds hidden"
                    else -> null
                },
                when {
                    readingColors -> "reading cover colours…"
                    lookingUp && sortBy == SongSort.GENRE -> "looking up genres…"
                    filtering && tracks.size > shown.size -> "${tracks.size - shown.size} filtered out"
                    else -> null
                },
            )
            if (said.isNotEmpty()) Text(
                said.joinToString(" · "), color = pal.textFaint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            if (view == LibView.SONGS) LibraryScanBar(tracks, allTracks, noGenreYet, kindsAi)
        }
    }

    // The list is the rest of the page: no box around it. It runs down behind the mini player
    // and the nav bar, and ends with enough room for the last song to scroll clear of them.
    val list: @Composable () -> Unit = {
        val bottom = bottomChrome()
        when {
            !hasPerm -> EmptyState(
                "LToTS needs access to your music",
                "Allow \"Music and audio\" so the app can find songs on your phone.",
                "Allow access",
            ) { launcher.launch(arrayOf(audioPerm)) }
            sortedOut == null && !showAll -> {} // a moment
            tracks.isEmpty() && allTracks.isNotEmpty() -> EmptyState("No songs yet", "Only recordings and sounds were found. Tap All to see them.", "Show all") { showAll = true }
            tracks.isEmpty() -> EmptyState("No songs found", "Put some music files on your phone (any folder) and they'll show up here.", null) {}
            openGroup != null -> com.ltots.app.ui.components.SwipeBackPage("Library group", onBack = { openGroup = null }) {
                GroupDetail(openGroup!!, player, bottom, onBack = { openGroup = null }, onPlayed = onOpenPlayer)
            }
            view == LibView.DUPLICATES -> duplicates?.let { found ->
                DuplicatesView(found, player, bottom, onOpenPlayer) {
                    reload++
                    com.ltots.app.download.DownloadManager.onLibraryFilesDeleted()
                }
            }
            view == LibView.SONGS -> SongList(
                remember(filtered, sortBy, if (sortBy == SongSort.COLOR) colors else null) { SongSorter.sort(filtered, sortBy, colors) },
                player, bottom, onOpenPlayer,
                note = if (showAll) { t -> com.ltots.app.data.SongKinds.describe(t, kindVerdicts) } else null,
                byTitle = sortBy == SongSort.TITLE,
                // The slider's bubble follows the order: the letter, the genre, or the colour.
                label = when (sortBy) {
                    SongSort.TITLE -> { t -> ScrollLabel.Words(initialOf(t.title)) }
                    SongSort.GENRE -> { t -> ScrollLabel.Words(SongSorter.familyName(t.genre) ?: SongSorter.genreName(t.genre) ?: "No genre") }
                    SongSort.COLOR -> { t -> colors[t.id]?.let { ScrollLabel.Swatch(it) } }
                    SongSort.RANDOM -> null
                },
            )
            view == LibView.MIXES -> {
                // Built off the main thread (see Mixes.buildAsync); shown at once when it's known.
                val mixes by produceState(Mixes.peek(filtered, moods), filtered, moods) { value = Mixes.buildAsync(context, filtered, moods) }
                mixes?.let { MixGrid(it, bottom) { m -> openGroup = Group(m.title, "${m.kind.label} · ${m.subtitle}", m.tracks) } }
            }
            view == LibView.ALBUMS -> AlbumGrid(
                remember(filtered) {
                    filtered.groupBy { it.albumId }.values.map { g ->
                        Group(g.first().album.ifBlank { "Unknown album" }, g.first().artist.takeIf { it != Track.UNKNOWN } ?: "", g)
                    }.let { l -> com.ltots.app.data.Alphabet.sorted(l) { it.title } }
                },
                bottom,
            ) { openGroup = it }
            else -> ArtistList(
                remember(filtered) {
                    filtered.groupBy { if (it.artist == Track.UNKNOWN) "Unknown artist" else it.artist }.map { (a, g) ->
                        Group(a, "${g.size} song${if (g.size == 1) "" else "s"}", g)
                    }.let { l -> com.ltots.app.data.Alphabet.sorted(l) { it.title } }
                },
                bottom,
            ) { openGroup = it }
        }
    }

    // The scroll slider (Look > Library page): starts a few pixels below the top menu and ends
    // just above the mini player and nav bar, or runs down behind them.
    val scrollHost = remember { ScrollbarHost() }
    val sliderBottom = if (cfg.scrollbarFullHeight) WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp
        else bottomChrome() - 32.dp + 6.dp
    val listLayer = rememberLayerBackdrop()
    var morePx by remember { mutableIntStateOf(0) }
    // An opened album, and the mixes with a card above them, begin below the whole top: there it stays.
    val stays = openGroup != null || view == LibView.MIXES || view == LibView.DUPLICATES || query.isNotEmpty()
    var away by remember { mutableStateOf(false) }
    val gone by androidx.compose.animation.core.animateFloatAsState(if (away && !stays) 1f else 0f, androidx.compose.animation.core.tween(220), label = "finder")
    val scrolled = { scrollHost.target?.scrolledPx() ?: 0f }
    val atTop by remember { androidx.compose.runtime.derivedStateOf { scrolled() < morePx + 1f } }
    LaunchedEffect(atTop, view) { if (atTop) away = false }
    // Down a little: away. Up a little: back.
    val turn = with(density) { 24.dp.toPx() }
    val follow = remember(turn) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            var run = 0f
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                run = if (run * consumed.y < 0f) consumed.y else run + consumed.y
                if (run < -turn && !atTop) away = true else if (run > turn) away = false
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    LaunchedEffect(scrollHost.held) { if (scrollHost.held) away = true }
    val moreDp = with(density) { morePx.toDp() }
    // Under a finger the slider keeps its place, whatever the top does.
    var sliderTop by remember { mutableStateOf(0.dp) }
    if (!scrollHost.held) sliderTop = placesEnd + (if (away && !stays) 0.dp else FINDER_HEIGHT) + (if (atTop && !away) moreDp else 0.dp) + 4.dp

    Box(Modifier.fillMaxSize().nestedScroll(follow)) {
        Box(
            Modifier.fillMaxSize().layerBackdrop(listLayer)
                // The songs are gone by the time they get to the buttons and the camera.
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val to = placesEnd.toPx()
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = placesTop.toPx() + PLACE_HEIGHT.toPx() / 2, endY = to),
                        size = androidx.compose.ui.geometry.Size(size.width, to), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                }.padding(horizontal = 16.dp),
        ) {
            CompositionLocalProvider(LocalListTop provides placesEnd + FINDER_HEIGHT + moreDp + 4.dp, LocalScrollbarHost provides scrollHost, content = list)
        }
        CompositionLocalProvider(LocalBackdrop provides listLayer, LocalGlassOverContent provides true) {
            Column(
                Modifier.offset { androidx.compose.ui.unit.IntOffset(0, ((placesEnd + FINDER_HEIGHT).toPx() - if (stays) 0f else scrolled()).roundToInt()) }
                    .graphicsLayer { alpha = if (stays) 1f else (1f - scrolled() / morePx.coerceAtLeast(1)).coerceIn(0f, 1f) }
                    .onSizeChanged { morePx = it.height }.padding(horizontal = 16.dp),
                content = more,
            )
            Box(
                Modifier.offset { androidx.compose.ui.unit.IntOffset(0, (placesEnd.toPx() - gone * (placesEnd + FINDER_HEIGHT).toPx()).roundToInt()) }
                    .graphicsLayer { alpha = 1f - gone },
            ) { finder() }
            places()
            GlassScrollbar(scrollHost, cfg.scrollbarShow, Modifier.align(Alignment.TopEnd).padding(top = sliderTop, bottom = sliderBottom))
        }
    }
    if (showFilter) LibraryFilterDialog(tracks, settings, onDismiss = { showFilter = false })
}

/** Room above a list for the floating top of the page (0 when the top isn't floating). */
private val LocalListTop = compositionLocalOf { 0.dp }

@Composable
private fun EmptyState(title: String, body: String, action: String?, onAction: () -> Unit) {
    val pal = LocalPalette.current
    Column(
        Modifier.fillMaxSize().padding(top = LocalListTop.current, bottom = bottomChrome()).padding(28.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.MusicNote, null, tint = pal.accent, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = pal.text)
        Spacer(Modifier.height(6.dp))
        Text(body, color = pal.textDim, style = MaterialTheme.typography.bodyMedium)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            Pill(action, selected = true, onClick = onAction)
        }
    }
}

/** How far in the first and last button stand, and how tall they are. */
private val CORNER_PAD = 18.dp
private val PLACE_HEIGHT = 38.dp
private val FINDER_HEIGHT = 60.dp

/** One thing floating over the songs by itself: glass (Look › Glass Library buttons), or plain. */
@Composable
private fun Floating(glass: Boolean, shape: androidx.compose.ui.graphics.Shape, fill: Color, modifier: Modifier, content: @Composable () -> Unit) {
    if (glass) GlassPanel(modifier, shape = shape, strength = 0.7f) { Box(Modifier.fillMaxSize().clip(shape).background(fill)) { content() } }
    else Box(modifier.clip(shape).background(fill)) { content() }
}

@Composable
private fun SongList(
    tracks: List<Track>, player: PlayerUi, bottom: Dp, onPlayed: () -> Unit,
    note: ((Track) -> String?)? = null, byTitle: Boolean = false, label: ((Track) -> ScrollLabel?)? = null,
) {
    val state = rememberLazyListState()
    RegisterScroll(state, index = remember(tracks, byTitle) { if (byTitle) com.ltots.app.data.Alphabet.index(tracks.map { it.title }) else null }, label = label?.let { l -> { i: Int -> tracks.getOrNull(i)?.let(l) } })
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(top = LocalListTop.current + 2.dp, bottom = bottom, end = if (byTitle) LETTERS_ROOM else 0.dp)) {
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, playing = player.trackId == t.id, note = note?.invoke(t), modifier = if (byTitle) Modifier.litByLetter(t.title, RoundedCornerShape(14.dp)) else Modifier) { player.play(tracks, i); onPlayed() }
        }
    }
}

@Composable
private fun TrackRow(t: Track, playing: Boolean, note: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val pal = LocalPalette.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(t.id, 48)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.title, color = if (playing) pal.accent else pal.text, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val sub = listOfNotNull(note, t.artist.takeIf { it != Track.UNKNOWN }, t.qualityLabel).joinToString("  ·  ")
            Text(sub, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(formatTime(t.durationMs), color = pal.textFaint, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Thumb(trackId: Long, sizeDp: Int) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val bmp by produceState(LocalLibrary.peekArtwork(trackId, 192), trackId) { value = LocalLibrary.peekArtwork(trackId, 192) ?: LocalLibrary.artwork(context, trackId, 192) }
    Box(
        Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)).background(pal.text.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) Image(remember(b) { b.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, tint = pal.textFaint, modifier = Modifier.size((sizeDp / 2).dp))
    }
}

@Composable
private fun AlbumGrid(groups: List<Group>, bottom: Dp, onOpen: (Group) -> Unit) {
    val pal = LocalPalette.current
    val state = rememberLazyGridState()
    RegisterScroll(state, index = remember(groups) { com.ltots.app.data.Alphabet.index(groups.map { it.title }) }, label = { i -> groups.getOrNull(i)?.let { ScrollLabel.Words(initialOf(it.title)) } })
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(start = 2.dp, end = LETTERS_ROOM, top = LocalListTop.current + 4.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(groups, key = { it.tracks.first().albumId }) { g ->
            Column(Modifier.litByLetter(g.title, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp)).clickable { onOpen(g) }.padding(bottom = 10.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f)) { BigThumb(g.tracks.first().id) }
                Spacer(Modifier.height(6.dp))
                Text(g.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(g.subtitle, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Playlists the app made from the library (see [Mixes]), in sections: games & soundtracks,
 * decades, genres. Each card shows its first song's cover.
 */
@Composable
private fun MixGrid(mixes: List<Mix>, bottom: Dp, onOpen: (Mix) -> Unit) {
    if (mixes.none { it.kind == Mix.Kind.AI_ALBUM || it.kind == Mix.Kind.THEME } && mixes.isNotEmpty()) {
        // No AI mixes yet: the card that sets them up sits above the other mixes.
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.padding(top = LocalListTop.current + 4.dp)) { MoodsCard() }
            Box(Modifier.weight(1f)) { CompositionLocalProvider(LocalListTop provides 8.dp) { MixGridBody(mixes, bottom, onOpen) } }
        }
        return
    }
    if (mixes.isEmpty()) {
        Column(Modifier.padding(top = LocalListTop.current + 4.dp)) { MoodsCard() }
        EmptyState(
            "No mixes yet",
            "Mixes appear by themselves once there are ${Mixes.MIN_SONGS} or more songs from the same game or soundtrack, the same decade or the same genre — and AI albums and moods once the mood listener has heard your songs.",
            null,
        ) {}
        return
    }
    MixGridBody(mixes, bottom, onOpen)
}

@Composable
private fun MixGridBody(mixes: List<Mix>, bottom: Dp, onOpen: (Mix) -> Unit) {
    val pal = LocalPalette.current
    val state = rememberLazyGridState()
    // The bubble names the section: each section's title, then its mixes.
    val sections = remember(mixes) { mixes.groupBy { it.kind }.flatMap { (k, g) -> List(g.size + 1) { k.label } } }
    RegisterScroll(state, label = { i -> sections.getOrNull(i)?.let { ScrollLabel.Words(it) } })
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(start = 2.dp, end = 2.dp, top = LocalListTop.current + 4.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for ((kind, group) in mixes.groupBy { it.kind }) {
            item(key = "head:${kind.name}", span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text(kind.label, color = pal.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                    // Under the AI albums: progress of the listening, and the button to update.
                    if (kind == Mix.Kind.AI_ALBUM) MoodsCard(compact = true)
                }
            }
            items(group, key = { it.id }) { m ->
                Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable { onOpen(m) }.padding(bottom = 10.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f)) { BigThumb(m.tracks.first().id) }
                    Spacer(Modifier.height(6.dp))
                    Text(m.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(m.subtitle, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun BigThumb(trackId: Long) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val bmp by produceState(LocalLibrary.peekArtwork(trackId, 384), trackId) { value = LocalLibrary.peekArtwork(trackId, 384) ?: LocalLibrary.artwork(context, trackId, 384) }
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(pal.text.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(remember(b) { b.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Album, null, tint = pal.textFaint, modifier = Modifier.size(48.dp))
    }
}

@Composable
private fun ArtistList(groups: List<Group>, bottom: Dp, onOpen: (Group) -> Unit) {
    val pal = LocalPalette.current
    val state = rememberLazyListState()
    RegisterScroll(state, index = remember(groups) { com.ltots.app.data.Alphabet.index(groups.map { it.title }) }, label = { i -> groups.getOrNull(i)?.let { ScrollLabel.Words(initialOf(it.title)) } })
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(top = LocalListTop.current + 2.dp, bottom = bottom, end = LETTERS_ROOM)) {
        items(groups, key = { it.title }) { g ->
            Row(
                Modifier.litByLetter(g.title, RoundedCornerShape(14.dp)).fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onOpen(g) }.padding(horizontal = 4.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(46.dp).clip(CircleShape).background(pal.accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Person, null, tint = pal.accent)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(g.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(g.subtitle, color = pal.textDim, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun GroupDetail(g: Group, player: PlayerUi, bottom: Dp, onBack: () -> Unit, onPlayed: () -> Unit) {
    val pal = LocalPalette.current
    Column(Modifier.fillMaxSize().padding(top = LocalListTop.current)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = pal.text) }
            Column(Modifier.weight(1f)) {
                Text(g.title, style = MaterialTheme.typography.titleMedium, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(g.subtitle, style = MaterialTheme.typography.bodySmall, color = pal.textDim, maxLines = 1)
            }
            IconButton(onClick = { player.play(g.tracks, 0); onPlayed() }) {
                Icon(Icons.Rounded.PlayArrow, "Play", tint = pal.accent, modifier = Modifier.size(30.dp))
            }
        }
        // The slider starts below this title row, clear of the play button.
        val state = rememberLazyListState()
        RegisterScroll(state, extraTop = 56.dp)
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = bottom)) {
            itemsIndexed(g.tracks, key = { _, t -> t.id }) { i, t ->
                TrackRow(t, playing = player.trackId == t.id) { player.play(g.tracks, i); onPlayed() }
            }
        }
    }
}

/**
 * Library > Duplicates: every recording that's on the phone more than once. The best copy of each
 * (lossless before lossy, then the finer and bigger file) is kept; the others are ticked for
 * deleting. Tap a copy to tick or untick it, the play button to hear it first. Android asks once
 * before anything is deleted.
 */
@Composable
private fun DuplicatesView(groups: List<List<Track>>, player: PlayerUi, bottom: Dp, onPlayed: () -> Unit, onDeleted: () -> Unit) {
    val pal = LocalPalette.current
    val context = LocalContext.current
    if (groups.isEmpty()) {
        EmptyState("No duplicates", "No recording is on your phone twice. Remixes, live, sped-up and other versions count as different songs.", null) {}
        return
    }
    val extras = remember(groups) { groups.flatMap { it.drop(1) }.mapTo(HashSet()) { it.id } }
    var remove by remember(groups) { mutableStateOf<Set<Long>>(extras) }
    val asked = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) onDeleted()
    }
    fun delete() {
        val uris = groups.flatten().filter { it.id in remove }.map { it.uri }
        if (uris.isEmpty()) return
        runCatching {
            val request = android.provider.MediaStore.createDeleteRequest(context.contentResolver, uris)
            asked.launch(androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build())
        }.onFailure { android.widget.Toast.makeText(context, "Couldn't ask Android to delete these files", android.widget.Toast.LENGTH_SHORT).show() }
    }
    val bytes = groups.flatten().filter { it.id in remove }.sumOf { it.sizeBytes }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = LocalListTop.current + 2.dp, bottom = bottom)) {
        item("head") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
                Text(
                    "${groups.size} recording${if (groups.size == 1) " is" else "s are"} on your phone more than once. " +
                        "The best copy of each is kept; remixes, live and sped-up versions aren't counted.",
                    color = pal.textDim, style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill(
                        if (remove.isEmpty()) "Nothing ticked" else "Delete ${remove.size} cop${if (remove.size == 1) "y" else "ies"} · ${"%.0f".format(Locale.ROOT, bytes / 1_000_000.0)} MB",
                        remove.isNotEmpty(), { delete() }, enabled = remove.isNotEmpty(),
                    )
                    Pill(if (remove == extras) "Untick all" else "Tick the extras", false, { remove = if (remove == extras) emptySet() else extras })
                }
            }
        }
        groups.forEach { g ->
            val first = g.first()
            item("g" + first.id) {
                Text(
                    listOfNotNull(first.title, first.artist.takeIf { it != Track.UNKNOWN }).joinToString(" — ") + "  ·  ${g.size} copies",
                    color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 2.dp),
                )
            }
            items(g, key = { "c" + it.id }) { t ->
                val going = t.id in remove
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable {
                            // One copy of every recording always stays.
                            remove = if (going) remove - t.id else if (g.count { it.id !in remove } > 1) remove + t.id else remove
                        }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape).background(if (going) Color(0xFFE5484D) else pal.text.copy(alpha = 0.1f)),
                        contentAlignment = Alignment.Center,
                    ) { if (going) Icon(Icons.Rounded.Close, null, tint = Color.White, modifier = Modifier.size(14.dp)) }
                    Spacer(Modifier.width(10.dp))
                    Thumb(t.id, 44)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            listOfNotNull(t.qualityLabel, "%.1f MB".format(Locale.ROOT, t.sizeBytes / 1_000_000.0), formatTime(t.durationMs)).joinToString("  ·  "),
                            color = if (going) pal.textDim else pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            (if (going) "Delete" else "Keep") + "  ·  " + listOfNotNull(t.folder, t.fileName).joinToString(""),
                            color = if (going) Color(0xFFFF8A80) else pal.accent, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { player.play(listOf(t), 0) }) { Icon(Icons.Rounded.PlayArrow, "Play this copy", tint = pal.textDim) }
                }
            }
        }
    }
}

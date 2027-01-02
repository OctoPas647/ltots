package com.ltots.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.ltots.app.CrashReport
import com.ltots.app.playback.PlayerConnection
import com.ltots.app.ui.glass.AppBackground
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.glass.LocalBackdrop
import com.ltots.app.ui.glass.pageLayer
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.screens.DownloadsScreen
import com.ltots.app.ui.screens.EqScreen
import com.ltots.app.ui.screens.LibraryScreen
import com.ltots.app.ui.screens.LookScreen
import com.ltots.app.ui.screens.NowPlayingScreen
import com.ltots.app.ui.screens.SettingsPage
import com.ltots.app.ui.screens.SettingsPageScreen
import com.ltots.app.ui.screens.SettingsScreen
import com.ltots.app.ui.screens.SoundScreen
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.ThemeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The tabs in the bar, left to right (also the pages you can swipe between). */
enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    LIBRARY("Library", Icons.Rounded.LibraryMusic),
    PLAYER("Playing", Icons.Rounded.MusicNote),
    DOWNLOADS("Get", Icons.Rounded.Download),
    /** Everything that can be set: looks, sound, battery, accounts and reports. (Links call it PROFILE.) */
    PROFILE("Settings", Icons.Rounded.Settings),
}

/** Pages that slide in over the tabs, from the Playing tab; any tab in the bar closes them. */
enum class Overlay { SOUND, EQ, ROOMS }

/**
 * Space the floating nav, the mini player (when shown) and the system navigation bar take at the
 * bottom, plus a little extra room; screens end their scrolling content with this much space.
 * Always the full-size bar's space, also while the bar is compact: lists would jump otherwise.
 */
val LocalBottomChrome = compositionLocalOf { 200.dp }

/** Height of the status bar (and a camera cut-out) at the top, which the pages draw under. */
val LocalTopInset = compositionLocalOf { 0.dp }

/**
 * Top space a page should leave so it starts below the status bar. Scrolling pages put it
 * inside the scroll, so their content scrolls on under the (transparent) status bar.
 */
@Composable
fun topInset(): Dp = LocalTopInset.current

/** Bottom space a screen should leave so its last item can scroll clear of the bars. */
@Composable
fun bottomChrome(): Dp = LocalBottomChrome.current

/** What the bars at the bottom cover, at full size and compact. */
class BarsCover(val full: Dp, val compact: Dp)

val LocalBarsCover = compositionLocalOf { BarsCover(158.dp, 126.dp) }

/**
 * The room a list leaves at its end so that its last item sits right above the bars, with nothing empty in
 * between. The bars are compact down there, and kept so while full-size ones would cover that item: also in a
 * list too short to shrink them by scrolling, and after a jump to the end. Give it to the list as its bottom padding.
 */
@Composable
fun roomAtEnd(list: androidx.compose.foundation.lazy.LazyListState): Dp = roomAtEnd(list) { px ->
    val l = list.layoutInfo
    val last = l.visibleItemsInfo.lastOrNull()
    !list.canScrollForward && last != null && last.index == l.totalItemsCount - 1 && last.offset + last.size > l.viewportEndOffset - l.afterContentPadding - px
}

@Composable
fun roomAtEnd(grid: androidx.compose.foundation.lazy.grid.LazyGridState): Dp = roomAtEnd(grid) { px ->
    val l = grid.layoutInfo
    val last = l.visibleItemsInfo.lastOrNull()
    !grid.canScrollForward && last != null && last.index == l.totalItemsCount - 1 && last.offset.y + last.size.height > l.viewportEndOffset - l.afterContentPadding - px
}

@Composable
private fun roomAtEnd(of: Any, covered: (Float) -> Boolean): Dp {
    val cover = LocalBarsCover.current
    val bars = LocalBars.current
    val more = with(androidx.compose.ui.platform.LocalDensity.current) { (cover.full - cover.compact).toPx() }
    val atEnd by remember(of, more) { androidx.compose.runtime.derivedStateOf { covered(more) } }
    if (bars != null) {
        LaunchedEffect(bars, atEnd) { bars.atEnd = atEnd }
        androidx.compose.runtime.DisposableEffect(bars, of) { onDispose { if (bars.atEnd) { bars.atEnd = false; bars.expand() } } }
    }
    return cover.compact + 4.dp
}

// Sizes of the bars at the bottom, full size and compact (while scrolling down a page).
private val NAV_FULL = 68.dp
private val NAV_COMPACT = 50.dp
private val MINI_FULL = 64.dp
private val MINI_COMPACT = 50.dp

@Composable
fun AppRoot() {
    val controller by PlayerConnection.controller.collectAsStateWithLifecycle()
    val player = rememberPlayerUi(controller)
    // Opens on Home, like YouTube Music and Spotify. The pager's page is the tab.
    val pager = rememberPagerState(initialPage = Tab.HOME.ordinal) { Tab.entries.size }
    val tab = Tab.entries[pager.currentPage.coerceIn(0, Tab.entries.lastIndex)]
    // Sound (output and signal path) or the EQ, slid in over the tabs from the Playing tab.
    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }
    // The listening history on the Playing tab (it shows there anyway when nothing plays).
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    // The page open on the Settings tab (none: its menu).
    var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val artwork = rememberArtwork(player.trackId, player.artworkData, url = player.artworkUrl)
    // A song that couldn't be played, wherever it was started from.
    player.problem?.let { p ->
        val c = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(p) { android.widget.Toast.makeText(c, p, android.widget.Toast.LENGTH_LONG).show(); player.problem = null }
    }
    // The next song's cover, fetched ahead so it shows the moment that song starts.
    val appContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(player.trackId) { runCatching { prefetchArtwork(appContext, player.controller) } }
    val backdrop = rememberLayerBackdrop()
    // The page itself (background + the open tab): the floating bars at the bottom bend and blur
    // it as it scrolls under them, like liquid glass on iOS.
    val pageBackdrop = com.ltots.app.ui.glass.rememberPageLayer()
    // Smoothness: on a phone that can't keep up, the bars bend only the background (Balanced) or
    // nothing (Light), instead of re-rendering the whole page under them on every frame.
    val effects = rememberEffects()
    val full = effects == com.ltots.app.data.Effects.FULL
    val cfg by ThemeState.config.collectAsStateWithLifecycle()
    // Nor where the visualizer moves (the Playing tab, the EQ): it's part of the page, so each of
    // its frames would have the bars blur and bend all of it again. There they sit on the
    // background like the panels do.
    val visualizerShown = cfg.visualizerFps > 0 &&
        (overlay == Overlay.EQ || (overlay == null && tab == Tab.PLAYER && player.hasMedia && !historyOpen))
    // Nor on Look, where every step of a slider draws the whole page again.
    val lookShown = overlay == null && tab == Tab.PROFILE && settingsPage == SettingsPage.LOOK
    val bendPage = full && !visualizerShown && !lookShown
    // Smoothness on Light draws no glass, and on the AMOLED themes there's only black behind it: no need
    // to keep a picture of the background as big as the screen.
    val backgroundUsed = !(effects == com.ltots.app.data.Effects.LIGHT && cfg.pureBlack)

    // Swiping between tabs: a setting (Profile > Look > Pages), and always off with gesture
    // navigation, whose back gesture owns the screen's edges.
    val gestureNav = rememberGestureNav()
    val swipe = cfg.swipeTabs && !gestureNav

    // The bottom bar and mini player shrink while a page scrolls down (see BarCollapse).
    val bar = rememberBarCollapse()

    // Dynamic colours: the theme follows the current cover.
    LaunchedEffect(artwork) { com.ltots.app.ui.theme.DynamicColor.onArtwork(artwork) }

    // ---- moving between tabs ----------------------------------------------------------------
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // A tab further than one page away is jumped to, then comes in with this (fade + rise):
    // sliding across the pages in between would build them all on the way.
    val pageEnter = remember { Animatable(1f) }
    val enterPage = remember { mutableIntStateOf(-1) }
    val enterRisePx = with(density) { 28.dp.toPx() }
    // The highlight behind the selected tab: follows a swipe exactly, springs on a tap.
    val indicator = remember { Animatable(pager.currentPage.toFloat()) }
    // Non-state flags (read inside effects only).
    val tapping = remember { booleanArrayOf(false) }
    val switchJob = remember { arrayOfNulls<Job>(1) }

    fun goTo(t: Tab, why: String) {
        if (overlay != null) CrashReport.step("close ${overlay?.name} ($why)")
        overlay = null
        if (t != Tab.PLAYER) historyOpen = false
        // Settings tapped while one of its pages is open: back to the menu.
        if (t == Tab.PROFILE && pager.currentPage == t.ordinal && why == "tab bar") settingsPage = null
        val from = pager.currentPage
        val to = t.ordinal
        CrashReport.step("go to ${t.name} from ${Tab.entries.getOrNull(from)?.name} ($why)")
        if (from == to && !pager.isScrollInProgress) { bar.expand(); return }
        switchJob[0]?.cancel()
        tapping[0] = true
        scope.launch { indicator.animateTo(to.toFloat(), Springs.page) }
        switchJob[0] = scope.launch {
            try {
                if (abs(to - from) <= 1) {
                    pager.animateScrollToPage(to, animationSpec = Springs.page)
                } else {
                    enterPage.intValue = to
                    pageEnter.snapTo(0f)
                    pager.scrollToPage(to)
                    pageEnter.animateTo(1f, Springs.enter)
                }
            } finally {
                tapping[0] = false
            }
        }
    }

    // Back on a tab with nothing open: to Home, and on Home a second press within 2 s closes the
    // app. Registered before the pages, so a page with something to close goes first.
    val backContext = androidx.compose.ui.platform.LocalContext.current
    val lastBackAt = remember { longArrayOf(0L) }
    androidx.activity.compose.BackHandler {
        if (tab != Tab.HOME) { goTo(Tab.HOME, "back"); return@BackHandler }
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBackAt[0] < 2_000L) {
            CrashReport.step("close the app (back twice on Home)")
            (backContext as? android.app.Activity)?.finish()
        } else {
            lastBackAt[0] = now
            android.widget.Toast.makeText(backContext, "Press back again to close", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    /** Straight to [t] without animating (links from outside the app, notifications). */
    suspend fun jumpTo(t: Tab) {
        switchJob[0]?.cancel()
        if (t != Tab.PLAYER) historyOpen = false
        pager.scrollToPage(t.ordinal)
        indicator.snapTo(t.ordinal.toFloat())
    }

    // A swipe moves the highlight with the finger (a tap animates it itself).
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage + pager.currentPageOffsetFraction }.collect { pos ->
            if (!tapping[0] && pager.isScrollInProgress) indicator.snapTo(pos.coerceIn(0f, Tab.entries.lastIndex.toFloat()))
        }
    }
    // Each time a page settles: the bars back to full size, and the crash report knows where we are.
    LaunchedEffect(pager) {
        var last = pager.settledPage
        CrashReport.note("tab", Tab.entries[last].name)
        snapshotFlow { pager.settledPage }.collect { page ->
            if (page == last) return@collect
            val t = Tab.entries.getOrNull(page) ?: return@collect
            CrashReport.step("tab ${Tab.entries.getOrNull(last)?.name} → ${t.name}")
            CrashReport.note("tab", t.name)
            if (t != Tab.PLAYER) historyOpen = false
            if (!tapping[0]) indicator.snapTo(page.toFloat())
            bar.expand()
            last = page
        }
    }
    // What the crash report says about the UI. Each is keyed on its own value, so it updates even
    // when only a page redraws (the Profile / Look switch is read inside its page, not up here).
    val swipeNote = when {
        gestureNav -> "off (gesture navigation)"
        cfg.swipeTabs -> "on"
        else -> "off (setting)"
    }
    LaunchedEffect(swipeNote) { CrashReport.note("swipe between tabs", swipeNote) }
    LaunchedEffect(effects) { CrashReport.note("smoothness", effects.name) }

    // Profile › Performance: which page the frames belong to, and when they're a page switch.
    val settledTab = Tab.entries[pager.settledPage.coerceIn(0, Tab.entries.lastIndex)]
    val perfArea = when (overlay) {
        Overlay.SOUND -> "Sound"
        Overlay.EQ -> "EQ"
        Overlay.ROOMS -> "Rooms"
        null -> when {
            settledTab == Tab.PLAYER && historyOpen -> "History"
            settledTab == Tab.PROFILE -> settingsPage?.title ?: "Settings"
            else -> settledTab.label
        }
    }
    LaunchedEffect(perfArea) { PerfLog.enter(perfArea) }
    LaunchedEffect(pager) { snapshotFlow { pager.isScrollInProgress }.collect { PerfLog.moving(it) } }
    val perfSmooth = effects.name.lowercase().replaceFirstChar { it.uppercase() } +
        if (cfg.effects == com.ltots.app.data.EffectsMode.AUTO) " (Automatic)" else ""
    LaunchedEffect(perfSmooth) { PerfLog.smoothness(perfSmooth) }
    LaunchedEffect(overlay) { CrashReport.note("overlay", overlay?.name ?: "none") }
    LaunchedEffect(settingsPage) { CrashReport.note("settings tab shows", settingsPage?.title ?: "the menu") }

    // Shared links open the Get tab; notifications can ask for a tab too.
    val shared by Inbox.sharedText.collectAsStateWithLifecycle()
    val wantTab by Inbox.openTab.collectAsStateWithLifecycle()
    LaunchedEffect(shared) { if (shared != null) { overlay = null; jumpTo(Tab.DOWNLOADS) } }
    val sharedFile by Inbox.sharedFile.collectAsStateWithLifecycle()
    LaunchedEffect(sharedFile) { if (sharedFile != null) { overlay = null; jumpTo(Tab.DOWNLOADS) } }
    LaunchedEffect(wantTab) {
        wantTab?.let { name ->
            CrashReport.step("open $name (link)")
            when (name) {
                "SOUND" -> { overlay = Overlay.SOUND }
                // The EQ and Look were tabs of their own; links to them still work.
                "EQ" -> { jumpTo(Tab.PLAYER); overlay = Overlay.EQ }
                "LOOK" -> { overlay = null; jumpTo(Tab.PROFILE); settingsPage = SettingsPage.LOOK }
                else -> { Tab.entries.firstOrNull { it.name == name }?.let { overlay = null; jumpTo(it) } }
            }
            Unit
        }
        Inbox.openTab.value = null
    }

    Box(Modifier.fillMaxSize()) {

        // nav bar 68 + its padding 10+10, mini player 64 + gap 10, system bar, and 32 extra.
        val miniShown = player.hasMedia && (tab != Tab.PLAYER || overlay != null || historyOpen)
        val sysBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val chrome = sysBar + NAV_FULL + 20.dp + (if (miniShown) MINI_FULL + 10.dp else 0.dp) + 32.dp
        val cover = BarsCover(chrome - 42.dp, chrome - 42.dp - (NAV_FULL - NAV_COMPACT) - (if (miniShown) MINI_FULL - MINI_COMPACT else 0.dp))
        val top = WindowInsets.statusBars.union(WindowInsets.displayCutout.only(WindowInsetsSides.Top)).asPaddingValues().calculateTopPadding()

        CompositionLocalProvider(LocalBackdrop provides backdrop, LocalBottomChrome provides chrome, LocalBarsCover provides cover, LocalBars provides bar, LocalEffects provides effects, LocalTopInset provides top,
            androidx.compose.ui.platform.LocalViewConfiguration provides roomyTouch()) {
          Box(Modifier.fillMaxSize().then(if (bendPage) Modifier.pageLayer(pageBackdrop) else Modifier)) {
            // The glass panels on the pages refract this layer.
            AppBackground(artwork, Modifier.fillMaxSize().then(if (backgroundUsed) Modifier.layerBackdrop(backdrop) else Modifier))
            // The pages reach up under the status bar, which stays transparent; each page leaves
            // room for it at its top (topInset()). A camera cutout at the side (landscape,
            // some phones) is kept clear here. Every vertical scroll on any page passes the
            // bar's connection on its way up, which shrinks and grows the bars.
            Box(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .nestedScroll(bar.connection)
            ) {
                // Each place keeps its own remembered state (scroll positions…) while hidden.
                val holder = rememberSaveableStateHolder()
                AnimatedContent(
                    targetState = overlay,
                    transitionSpec = {
                        // iOS push: the new page slides in from the right over the old one, which
                        // drifts a little left and fades; going back is the same in reverse.
                        val opening = targetState != null
                        val move = Springs.pushOffset
                        val fade = Springs.push
                        (if (opening) slideInHorizontally(move) { it } + fadeIn(fade, 0.6f)
                        else slideInHorizontally(move) { -it / 4 } + fadeIn(fade))
                            .togetherWith(
                                if (opening) slideOutHorizontally(move) { -it / 4 } + fadeOut(fade)
                                else slideOutHorizontally(move) { it } + fadeOut(fade)
                            ).apply { targetContentZIndex = if (opening) 1f else 0f }
                    },
                    label = "overlay",
                ) { o ->
                    holder.SaveableStateProvider(o?.name ?: "tabs") {
                        when (o) {
                            Overlay.SOUND -> com.ltots.app.ui.components.SwipeBackPage("SOUND", keepOffset = true, onBack = { overlay = null }) {
                                SoundScreen(
                                    onBack = { CrashReport.step("close SOUND (back)"); overlay = null },
                                    onOpenRooms = { CrashReport.step("open ROOMS (from Sound)"); overlay = Overlay.ROOMS },
                                )
                            }
                            Overlay.ROOMS -> com.ltots.app.ui.components.SwipeBackPage("ROOMS", keepOffset = true, onBack = { overlay = null }) {
                                com.ltots.app.ui.screens.RoomsScreen(onBack = { CrashReport.step("close ROOMS (back)"); overlay = null })
                            }
                            Overlay.EQ -> com.ltots.app.ui.components.SwipeBackPage("EQ", keepOffset = true, onBack = { overlay = null }) {
                                EqScreen(player, onBack = { CrashReport.step("close EQ (back)"); overlay = null })
                            }
                            null -> TabPages(
                                pager, swipe, pageEnter, enterPage, enterRisePx,
                            ) { t ->
                                when (t) {
                                    Tab.HOME -> com.ltots.app.ui.screens.HomeScreen(
                                        player,
                                        onOpenPlayer = { goTo(Tab.PLAYER, "from Home"); historyOpen = false },
                                        onOpenGet = { goTo(Tab.DOWNLOADS, "from Home") },
                                    )
                                    Tab.LIBRARY -> LibraryScreen(
                                        player, onOpenPlayer = { goTo(Tab.PLAYER, "from Library"); historyOpen = false },
                                        onOpenHistory = { goTo(Tab.PLAYER, "history from Library"); historyOpen = true },
                                    )
                                    Tab.PLAYER -> NowPlayingScreen(
                                        player, artwork,
                                        onOpenEq = { CrashReport.step("open EQ"); overlay = Overlay.EQ },
                                        onOpenSound = { CrashReport.step("open SOUND"); overlay = Overlay.SOUND },
                                        onOpenRooms = { CrashReport.step("open ROOMS (from Playing)"); overlay = Overlay.ROOMS },
                                        showHistory = historyOpen, onShowHistory = { historyOpen = it },
                                        // The pager builds this page while Library or Get is on screen: it does
                                        // nothing until it's the one that's shown.
                                        active = pager.currentPage == Tab.PLAYER.ordinal && overlay == null,
                                    )
                                    Tab.DOWNLOADS -> DownloadsScreen(player, onOpenPlayer = { goTo(Tab.PLAYER, "from Get") })
                                    Tab.PROFILE -> SettingsTab(
                                        artwork, settingsPage,
                                        onOpenRooms = { CrashReport.step("open ROOMS (from Settings)"); overlay = Overlay.ROOMS },
                                        onOpenSound = { CrashReport.step("open SOUND (from Settings)"); overlay = Overlay.SOUND },
                                        onOpenEq = { CrashReport.step("open EQ (from Settings)"); overlay = Overlay.EQ },
                                    ) { p ->
                                        CrashReport.step("Settings → ${p?.title ?: "the menu"}")
                                        settingsPage = p
                                    }
                                }
                            }
                        }
                    }
                }
            }
          }

          CompositionLocalProvider(
              LocalBackdrop provides (if (bendPage) pageBackdrop else backdrop),
              com.ltots.app.ui.glass.LocalGlassOverContent provides (bendPage || !full),
          ) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AnimatedVisibility(
                    visible = miniShown,
                    enter = fadeIn(Springs.push) + slideInVertically(Springs.pushOffset) { it / 2 },
                    exit = fadeOut(Springs.push) + slideOutVertically(Springs.pushOffset) { it / 2 },
                ) {
                    MiniPlayer(player, artwork, bar) {
                        CrashReport.step("open PLAYER (mini player)")
                        historyOpen = false
                        goTo(Tab.PLAYER, "mini player")
                    }
                }
                NavBar(bar, indicator, tab) { goTo(it, "tab bar") }
            }
          }
        }
        // Sign-in pages (song-finder sites, YouTube Music) open over everything.
        com.ltots.app.ui.components.SignInOverlay()
        // Rooms: the code to compare when two phones meet for the first time.
        com.ltots.app.ui.screens.RoomPairingDialog()
        // Profile › Performance › FPS counter on screen (only when switched on).
        PerfOverlay(Modifier.align(Alignment.TopCenter))
    }
}

/**
 * The tabs side by side. With swiping on they follow the finger and settle on a spring; with it
 * off they only move from the bar. Only the page on screen is built (plus its neighbour while
 * moving); each page keeps its scroll position and other remembered state while away.
 */
@Composable
private fun TabPages(
    pager: PagerState,
    swipe: Boolean,
    pageEnter: Animatable<Float, AnimationVector1D>,
    enterPage: androidx.compose.runtime.MutableIntState,
    enterRisePx: Float,
    page: @Composable (Tab) -> Unit,
) {
    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = swipe,
        beyondViewportPageCount = 0,
        key = { Tab.entries[it].name },
        // A third of the way (or any clear flick) is enough to mean "next tab"; less springs back.
        flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = Springs.page, snapPositionalThreshold = 0.33f),
    ) { i ->
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                // Read here (drawing), not while composing: the entrance redraws, never rebuilds.
                if (i == enterPage.intValue) {
                    val e = pageEnter.value
                    alpha = e.coerceIn(0f, 1f)
                    translationY = (1f - e) * enterRisePx
                }
                // What a page draws past its edges (the Playing tab's light and visualizer) never
                // shows on the page beside it. Only while they move: at rest there's no other page,
                // and the light may then reach under a camera cutout.
                clip = pager.isScrollInProgress || pager.currentPageOffsetFraction != 0f
            }
        ) {
            page(Tab.entries[i])
        }
    }
}

/** The Settings tab: its menu, and the page opened from it. */
@Composable
private fun SettingsTab(
    artwork: android.graphics.Bitmap?, page: SettingsPage?, onOpenRooms: () -> Unit, onOpenSound: () -> Unit, onOpenEq: () -> Unit, onPage: (SettingsPage?) -> Unit,
) {
    val holder = rememberSaveableStateHolder()
    // The very setting a held tile goes to, until its page has gone there.
    var spot by remember { mutableStateOf<String?>(null) }
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            // A page comes in from the right over the menu, and leaves that way.
            val move = Springs.pushOffset
            val fade = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)
            val dir = if (targetState != null) 1 else -1
            (slideInHorizontally(move) { dir * it / 3 } + fadeIn(fade))
                .togetherWith(slideOutHorizontally(move) { -dir * it / 3 } + fadeOut(fade))
        },
        label = "settings",
    ) { p ->
        holder.SaveableStateProvider(p?.name ?: "menu") {
            if (p == null) SettingsScreen(onOpen = { to, at -> spot = at; onPage(to) }, onOpenEq = onOpenEq)
            else com.ltots.app.ui.components.SwipeBackPage(p.title, keepOffset = true, onBack = { onPage(null) }) {
                if (p == SettingsPage.LOOK) LookScreen(artwork, onBack = { onPage(null) }, spot = spot, onSpot = { spot = null })
                else SettingsPageScreen(p, onBack = { onPage(null) }, onOpenRooms, onOpenSound, spot = spot, onSpot = { spot = null })
            }
        }
    }
}

/** Height between [full] and [compact] as the bar shrinks; read while measuring, so no rebuilds. */
private fun Modifier.collapsingHeight(bar: BarCollapse, full: Dp, compact: Dp): Modifier = layout { measurable, constraints ->
    val h = bar.lerp(full.toPx(), compact.toPx()).roundToInt()
        .coerceIn(constraints.minHeight, constraints.maxHeight)
    val p = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
    layout(p.width, h) { p.place(0, 0) }
}

@Composable
private fun MiniPlayer(player: PlayerUi, artwork: android.graphics.Bitmap?, bar: BarCollapse, onOpen: () -> Unit) {
    val pal = LocalPalette.current
    GlassPanel(
        Modifier.fillMaxWidth().collapsingHeight(bar, MINI_FULL, MINI_COMPACT),
        shape = RoundedCornerShape(22.dp),
        tintBoost = 0.08f,
    ) {
        Row(
            Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)).clickable(onClick = onOpen).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(44.dp)
                    .graphicsLayer {
                        // Shrinks towards its left edge, so the gap to the text stays the same.
                        val s = bar.lerp(1f, 0.76f)
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .clip(RoundedCornerShape(12.dp)).background(pal.text.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                if (artwork != null) Image(artwork.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(Icons.Rounded.MusicNote, null, tint = pal.textDim)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).graphicsLayer { translationX = bar.lerp(0f, -8.dp.toPx()) }) {
                // Compact: the artist fades out and the title moves down to the middle.
                Text(
                    player.title, color = pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { translationY = bar.lerp(0f, 8.dp.toPx()) },
                )
                Text(
                    player.artist, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = (1f - bar.value * 1.8f).coerceIn(0f, 1f) },
                )
            }
            SaveStreamed(player)
            IconButton(onClick = { player.togglePlay() }) {
                if (player.loading) androidx.compose.material3.CircularProgressIndicator(color = pal.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
                else Icon(if (player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/pause", tint = pal.accent, modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = { player.controller?.seekToNext() }) {
                Icon(Icons.Rounded.SkipNext, "Next", tint = pal.text)
            }
        }
        // Thin progress line along the bottom edge. The position is read while drawing, in its
        // own layer: as the song plays only this line is redrawn, not the mini player or its glass.
        // Only a step of a whole pixel is one: on a usual song that's twice a second, not every time the position is asked.
        val accent = pal.accent
        val linePx = remember { mutableIntStateOf(0) }
        val shown by remember(player) {
            androidx.compose.runtime.derivedStateOf {
                if (player.durationMs > 0 && linePx.intValue > 0) com.ltots.app.ui.screens.glideFraction(player.positionMs, player.durationMs, linePx.intValue) else 0f
            }
        }
        Box(
            Modifier.align(Alignment.BottomStart).padding(horizontal = 18.dp).fillMaxWidth().height(2.dp)
                .onSizeChanged { linePx.intValue = it.width }
                .graphicsLayer()
                .drawBehind {
                    val frac = shown
                    if (frac > 0f) {
                        drawRoundRect(accent, size = Size(size.width * frac, size.height),
                            cornerRadius = CornerRadius(1.dp.toPx()))
                    }
                }
        )
    }
}

/** For a song that's only being played, not on the phone: keep it. */
@Composable
internal fun SaveStreamed(player: PlayerUi) {
    val id = player.streaming ?: return
    val pal = LocalPalette.current
    val saved by com.ltots.app.download.DownloadManager.downloaded.collectAsStateWithLifecycle()
    val tasks by com.ltots.app.download.DownloadManager.tasks.collectAsStateWithLifecycle()
    val going = tasks.any { it.meta.videoId == id && !it.state.finished }
    IconButton(onClick = { player.playingSong()?.let { com.ltots.app.download.DownloadManager.enqueueSong(it) } }, enabled = id !in saved && !going) {
        when {
            going -> androidx.compose.material3.CircularProgressIndicator(color = pal.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
            id in saved -> Icon(Icons.Rounded.Check, "Saved", tint = pal.accent)
            else -> Icon(Icons.Rounded.Download, "Save this song", tint = pal.text)
        }
    }
}

@Composable
private fun NavBar(bar: BarCollapse, indicator: Animatable<Float, AnimationVector1D>, selected: Tab, onSelect: (Tab) -> Unit) {
    val pal = LocalPalette.current
    val highlight = pal.accent.copy(alpha = 0.22f)
    GlassPanel(Modifier.fillMaxWidth().collapsingHeight(bar, NAV_FULL, NAV_COMPACT), shape = RoundedCornerShape(34.dp), tintBoost = 0.04f) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 5.dp)
                // The highlight behind the selected tab, as one pill that slides between them.
                .drawBehind {
                    val n = Tab.entries.size
                    val w = size.width / n
                    val x = indicator.value.coerceIn(0f, (n - 1).toFloat()) * w
                    drawRoundRect(highlight, topLeft = Offset(x, 0f), size = Size(w, size.height), cornerRadius = CornerRadius(size.height / 2f))
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { t ->
                val on = t == selected
                val touch = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Box(
                    // iOS 26 glass press on the tab: swells, brightens, a light follows the finger.
                    Modifier.weight(1f).fillMaxHeight().glassPress(touch, RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                        .clickable(touch, indication = null) { onSelect(t) },
                    contentAlignment = Alignment.Center,
                ) {
                    // Full size: icon above its label. Compact: the label fades away and the
                    // (smaller) icon moves to the middle. All of it while drawing, no rebuilds.
                    Icon(
                        t.icon, null, tint = if (on) pal.accent else pal.textDim,
                        modifier = Modifier.size(24.dp).graphicsLayer {
                            val s = bar.lerp(1f, 0.86f)
                            scaleX = s; scaleY = s
                            translationY = bar.lerp(-8.dp.toPx(), 0f)
                        },
                    )
                    Text(
                        t.label, style = MaterialTheme.typography.labelSmall,
                        color = if (on) pal.text else pal.textFaint, maxLines = 1,
                        modifier = Modifier.graphicsLayer {
                            alpha = (1f - bar.value * 1.8f).coerceIn(0f, 1f)
                            translationY = bar.lerp(13.dp.toPx(), 19.dp.toPx())
                        },
                    )
                }
            }
        }
    }
}

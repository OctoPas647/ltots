package com.ltots.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ltots.app.ui.bottomChrome
import com.ltots.app.ui.glass.TopBlur
import com.ltots.app.ui.glass.blurEdge
import com.ltots.app.ui.glass.pageLayer
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.topInset
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Where things are on a [StickyPage]: its section titles ([SectionTitle] says where it is by itself), for the title at
 * the top, and a setting that was asked for ([spot]), to go to it and light it up.
 */
@Stable
class PageSpots internal constructor() {
    /** The setting to go to, until it's been found. */
    internal var wanted by mutableStateOf<String?>(null)
    internal var foundAt by mutableStateOf<Float?>(null)
    internal var lit by mutableStateOf<String?>(null)
    /** The section being read; null above the first one. */
    var current by mutableStateOf<String?>(null)
        private set
    /** The last change was to a section further down. */
    internal var forward = true
        private set
    private val titles = HashMap<Any, Pair<String, Float>>()
    /** Titles above this (px in the window) have been reached. */
    internal var line: () -> Float = { 0f }
    /** How many px the page can still go down, and the most that has been. */
    internal var left: () -> Float = { 0f }
    private var mostLeft = 0f
    internal var turn = 0f
    /** The section of the setting that was gone to: that's the title until the page is scrolled on. */
    private var held: Pair<String, Float>? = null

    internal fun title(id: Any, text: String, y: Float) { titles[id] = text to y; pick() }
    internal fun gone(id: Any) { titles.remove(id) }

    /** The page has gone to a setting at [y]. */
    internal fun hold(y: Float) { held = titles.values.filter { it.second <= y + 1f }.maxByOrNull { it.second }?.let { it.first to left() }; pick() }

    private fun pick() {
        val now = held?.let { (name, at) -> if (abs(left() - at) < 24f) titles.values.firstOrNull { it.first == name } else { held = null; null } } ?: sectionAt(titles.values.toList(), line(), left(), mostLeft, turn)
        left().let { if (it < 1e6f) mostLeft = maxOf(mostLeft, it) }
        if (now?.first == current) return
        val before = titles.values.firstOrNull { it.first == current }?.second
        forward = now != null && (before == null || now.second > before)
        current = now?.first
    }
}

/**
 * Which of [titles] (name, and where it is) is being read: the last one that has come up to [line]. The last sections of a
 * page never get up there; they take turns with the last one that does over what's [left] to scroll, each for
 * at least [turn] px of it, so that the end of the page is the last one. ([most]: what there was to scroll in the beginning.)
 */
internal fun sectionAt(titles: List<Pair<String, Float>>, line: Float, left: Float, most: Float, turn: Float = 0f): Pair<String, Float>? {
    val sorted = titles.sortedBy { it.second }
    val now = sorted.lastOrNull { it.second <= line }
    val never = sorted.filter { it.second - left > line }
    if (never.isEmpty() || left > 1e6f) return now
    val last = sorted.lastOrNull { it.second - left <= line }
    val inTurn = listOf(last) + never
    val stretch = maxOf(if (last != null) line - (last.second - left) else most, turn * inTurn.size).coerceAtMost(most)
    if (stretch <= 0f || left > stretch) return now
    return inTurn[((1f - left / stretch) * inTurn.size + 0.001f).toInt().coerceIn(0, never.size)]
}

internal val LocalSpots = staticCompositionLocalOf<PageSpots?> { null }

/** This is the setting called [name]: a [StickyPage] opened for it goes straight here, and it lights up for a moment. */
@Composable
fun Modifier.spot(name: String): Modifier {
    val s = LocalSpots.current ?: return this
    val lit = s.lit == name
    val glow by animateFloatAsState(if (lit) 1f else 0f, tween(if (lit) 120 else 900), label = "lit")
    val accent = LocalPalette.current.accent
    return this
        .then(if (s.wanted == name) Modifier.onGloballyPositioned { s.foundAt = it.positionInWindow().y } else Modifier)
        .then(if (lit || glow > 0f) Modifier.drawBehind {
            val out = 8.dp.toPx()
            drawRoundRect(accent.copy(alpha = 0.30f * glow), Offset(-out, -out / 2), Size(size.width + out * 2, size.height + out), CornerRadius(14.dp.toPx()))
        } else Modifier)
}

/** Says where the section called [text] begins. */
@Composable
internal fun Modifier.sectionStart(text: String): Modifier {
    val s = LocalSpots.current ?: return this
    val id = remember { Any() }
    DisposableEffect(s, id) { onDispose { s.gone(id) } }
    return this.onGloballyPositioned { s.title(id, text, it.positionInWindow().y) }.spot(text)
}

private val BAR = 56.dp

/**
 * A page with its way back and its title always there at the top of the screen. The title is that of the section being
 * read, and changes as the next one comes up; the page's own name stands small above it. What scrolls up
 * under it blurs, like at the top of the Library.
 *
 * [spot]: a setting to go to at once (see [Modifier.spot]); [onSpot] when that's done; [bring] has it built first, on a page
 * that only builds what's on the screen. [left]: how many px are left to scroll; [scrolled]: how many
 * it has been, which only matters near the top.
 */
@Composable
fun StickyPage(
    title: String, parent: String, onBack: () -> Unit, scroll: ScrollableState, left: () -> Float, scrolled: () -> Float, modifier: Modifier = Modifier,
    backLabel: String = "Back", spot: String? = null, onSpot: () -> Unit = {}, bring: suspend (String) -> Unit = {}, page: @Composable (top: Dp) -> Unit,
) {
    val pal = LocalPalette.current
    val density = LocalDensity.current
    val spots = remember { PageSpots() }
    // (Only then is it asked where it is: before, it may still be somewhere else.)
    LaunchedEffect(spot) { if (spot != null) { bring(spot); spots.wanted = spot } }
    val layer = com.ltots.app.ui.glass.rememberPageLayer()
    val blurs = com.ltots.app.ui.glass.topBlurs()
    val barEnd = topInset() + BAR
    var from by remember { mutableStateOf(0f) }
    val barPx = with(density) { barEnd.toPx() }
    val near = with(density) { 20.dp.toPx() }
    // A section counts once it's come up to the title.
    spots.line = { from + barPx + near }
    spots.left = left
    spots.turn = with(density) { 110.dp.toPx() }
    LaunchedEffect(spots.foundAt) {
        val y = spots.foundAt ?: return@LaunchedEffect
        val name = spots.wanted ?: return@LaunchedEffect
        val went = scroll.scrollBy(y - from - barPx - with(density) { 28.dp.toPx() })
        androidx.compose.runtime.withFrameNanos { }
        spots.hold(y - went)
        spots.wanted = null; spots.foundAt = null
        spots.lit = name
        delay(LIT_MS)
        spots.lit = null
        onSpot()
    }
    Box(modifier.fillMaxSize().onGloballyPositioned { from = it.positionInWindow().y }) {
        Box(Modifier.fillMaxSize().then(if (blurs) Modifier.pageLayer(layer) else Modifier)) {
            CompositionLocalProvider(LocalSpots provides spots, com.ltots.app.ui.glass.LocalFlatPanels provides blurs) { page(barEnd + 6.dp) }
        }
        // (Down to a little below the title: nothing with an edge touches its letters.)
        TopBlur(layer, barEnd + 10.dp) { blurEdge(barPx + 10.dp.toPx(), scrolled()) }
        Row(Modifier.fillMaxWidth().padding(top = topInset()).height(BAR).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Floating(true, CircleShape, Modifier.size(44.dp)) {
                Box(Modifier.fillMaxSize().clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, backLabel, tint = pal.text, modifier = Modifier.size(23.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            val now = spots.current
            Column(Modifier.weight(1f).testTag("page title").semantics { heading() }) {
                Text(if (now == null) parent else title, color = pal.textDim, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                AnimatedContent(
                    now ?: title,
                    transitionSpec = {
                        val d = if (spots.forward) 1 else -1
                        (slideInVertically(tween(180)) { d * it * 2 / 3 } + fadeIn(tween(180))).togetherWith(slideOutVertically(tween(140)) { -d * it * 2 / 3 } + fadeOut(tween(120)))
                    },
                    label = "title",
                ) { t -> Text(t, color = pal.text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** A [StickyPage] whose content is one column. */
@Composable
fun StickyColumn(
    title: String, parent: String, onBack: () -> Unit, backLabel: String = "Back", spot: String? = null, onSpot: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val scroll: ScrollState = rememberScrollState()
    StickyPage(title, parent, onBack, scroll, { (scroll.maxValue - scroll.value).toFloat() }, { scroll.value.toFloat() }, backLabel = backLabel, spot = spot, onSpot = onSpot) { top ->
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 14.dp)) {
            Spacer(Modifier.height(top))
            content()
            Spacer(Modifier.height(bottomChrome()))
        }
    }
}

/** How many px [list] can still go down; a lot while its last item isn't there yet. */
fun leftToScroll(list: LazyListState): Float {
    val l = list.layoutInfo
    val last = l.visibleItemsInfo.lastOrNull() ?: return Float.MAX_VALUE
    return if (last.index < l.totalItemsCount - 1) Float.MAX_VALUE else (last.offset + last.size - l.viewportEndOffset + l.afterContentPadding).toFloat().coerceAtLeast(0f)
}

/** How far [list] has been scrolled, as long as its first item is still there; then just far. */
fun scrolledBy(list: LazyListState): Float = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else 1e6f

private const val LIT_MS = 1_400L

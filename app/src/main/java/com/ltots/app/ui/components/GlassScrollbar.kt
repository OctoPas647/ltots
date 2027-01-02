package com.ltots.app.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.text.drawText
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ltots.app.data.ScrollbarShow
import com.ltots.app.ui.glass.glass
import com.ltots.app.ui.theme.LocalPalette
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.roundToInt

/** What the bubble beside the held slider shows: a letter or word, or a colour. */
sealed interface ScrollLabel {
    data class Words(val text: String) : ScrollLabel
    data class Swatch(val argb: Int) : ScrollLabel
}

/** The first letter of [s] for the slider's bubble ("#" for numbers and symbols). */
fun initialOf(s: String): String = com.ltots.app.data.Alphabet.initial(s)

/**
 * A list the slider drives: a [list] or a [grid], and what the bubble says for the item at a
 * given position (null: no bubble). [extraTop]: room to leave at the top of the slider for a
 * header the list has above it (a group's title row).
 */
@Stable
class ScrollTarget internal constructor(
    val list: LazyListState?,
    val grid: LazyGridState?,
    private val labelOf: () -> ((Int) -> ScrollLabel?)?,
    val extraTop: Dp,
    private val indexOf: () -> com.ltots.app.data.Alphabet.Index? = { null },
) {
    /** The letters of a list in alphabetical order: then the slider is an index of them. */
    val index: com.ltots.app.data.Alphabet.Index? get() = indexOf()

    /** How far it's been scrolled from its top, in px: exact near the top, which is where it's asked. */
    fun scrolledPx(): Float {
        val m = metrics()
        val offset = list?.firstVisibleItemScrollOffset ?: grid?.firstVisibleItemScrollOffset ?: 0
        return firstIndex / m.perRow * m.step + offset
    }

    internal fun jumpToItem(i: Int) = scrollTo(i, 0)

    /**
     * The item being read: the topmost at the top of the list, the last one at its end, and in between
     * ever further down the screen. By the topmost alone the end was never reached: the last screenful
     * of songs can't come up to the top.
     */
    fun readingIndex(): Int {
        val (a, b) = list?.layoutInfo?.visibleItemsInfo?.takeIf { it.isNotEmpty() }?.let { it.first().index to it.last().index }
            ?: grid?.layoutInfo?.visibleItemsInfo?.takeIf { it.isNotEmpty() }?.let { it.first().index to it.last().index } ?: return 0
        return a + ((b - a) * metrics().fraction).roundToInt()
    }

    fun label(index: Int): ScrollLabel? = labelOf()?.invoke(index)

    val scrolling: Boolean get() = list?.isScrollInProgress ?: grid?.isScrollInProgress ?: false
    val canScroll: Boolean get() = list?.let { it.canScrollForward || it.canScrollBackward }
        ?: grid?.let { it.canScrollForward || it.canScrollBackward } ?: false
    val firstIndex: Int get() = list?.firstVisibleItemIndex ?: grid?.firstVisibleItemIndex ?: 0

    /** How far down the list is (0..1) and how much of it fits on screen (0..1). */
    internal fun metrics(): Metrics = list?.let { listMetrics(it) } ?: grid?.let { gridMetrics(it) } ?: Metrics.NONE

    /** Jump to [f] (0..1) of the way down. */
    internal fun jumpTo(f: Float) {
        val m = metrics()
        if (m.total == 0) return
        if (f >= 0.999f) { scrollTo(m.total - 1, 0); return }
        val px = f * m.maxScroll
        val step = m.step.coerceAtLeast(1f)
        val row = (px / step).toInt()
        val index = (row * m.perRow).coerceIn(0, m.total - 1)
        scrollTo(index, (px - row * step).roundToInt().coerceAtLeast(0))
    }

    private fun scrollTo(index: Int, offset: Int) {
        list?.requestScrollToItem(index, offset)
        grid?.requestScrollToItem(index, offset)
    }

    internal class Metrics(
        val fraction: Float, val thumb: Float, val total: Int,
        /** Size of one row (item + gap), in px; [perRow] items in a row (1 in lists). */
        val step: Float, val perRow: Int, val maxScroll: Float,
    ) {
        companion object { val NONE = Metrics(0f, 1f, 0, 1f, 1, 0f) }
    }

    private fun listMetrics(s: LazyListState): Metrics {
        val info = s.layoutInfo
        val items = info.visibleItemsInfo
        if (items.isEmpty() || info.totalItemsCount == 0) return Metrics.NONE
        val first = items.first(); val last = items.last()
        val step = ((last.offset + last.size - first.offset).toFloat() / items.size).coerceAtLeast(1f)
        val viewport = info.viewportSize.height.toFloat()
        val content = step * info.totalItemsCount + info.beforeContentPadding + info.afterContentPadding
        val max = (content - viewport).coerceAtLeast(1f)
        val scrolled = first.index * step - first.offset
        val f = when {
            !s.canScrollBackward -> 0f
            !s.canScrollForward -> 1f
            else -> (scrolled / max).coerceIn(0f, 1f)
        }
        return Metrics(f, (viewport / content).coerceIn(0f, 1f), info.totalItemsCount, step, 1, max)
    }

    private fun gridMetrics(s: LazyGridState): Metrics {
        val info = s.layoutInfo
        val items = info.visibleItemsInfo
        if (items.isEmpty() || info.totalItemsCount == 0) return Metrics.NONE
        val perRow = (items.maxOf { it.column } + 1).coerceAtLeast(1)
        val first = items.first()
        val firstRow = items.minOf { it.row }; val lastRow = items.maxOf { it.row }
        val bottom = items.filter { it.row == lastRow }.maxOf { it.offset.y + it.size.height }
        val step = ((bottom - first.offset.y).toFloat() / (lastRow - firstRow + 1)).coerceAtLeast(1f)
        val rows = firstRow + ceil((info.totalItemsCount - first.index).toFloat() / perRow).toInt()
        val viewport = info.viewportSize.height.toFloat()
        val content = step * rows + info.beforeContentPadding + info.afterContentPadding
        val max = (content - viewport).coerceAtLeast(1f)
        val scrolled = firstRow * step - first.offset.y
        val f = when {
            !s.canScrollBackward -> 0f
            !s.canScrollForward -> 1f
            else -> (scrolled / max).coerceIn(0f, 1f)
        }
        return Metrics(f, (viewport / content).coerceIn(0f, 1f), info.totalItemsCount, step, perRow, max)
    }
}

/** The page's one slider shows whichever list registered last (the one on screen). */
@Stable
class ScrollbarHost {
    var target by mutableStateOf<ScrollTarget?>(null)
    /** A finger is on the slider. */
    var held by mutableStateOf(false)
    /** The letter a finger went to on the slider: what's under it is lit up in the list for a moment. */
    var lit by mutableStateOf<String?>(null)
}

val LocalScrollbarHost = staticCompositionLocalOf<ScrollbarHost?> { null }

/** Put this list under the page's scroll slider while it's shown. */
@Composable
fun RegisterScroll(list: LazyListState, extraTop: Dp = 0.dp, index: com.ltots.app.data.Alphabet.Index? = null, label: ((Int) -> ScrollLabel?)? = null) {
    val l = rememberUpdatedState(label)
    val x = rememberUpdatedState(index)
    Register(remember(list, extraTop) { ScrollTarget(list, null, { l.value }, extraTop) { x.value } })
}

@Composable
fun RegisterScroll(grid: LazyGridState, extraTop: Dp = 0.dp, index: com.ltots.app.data.Alphabet.Index? = null, label: ((Int) -> ScrollLabel?)? = null) {
    val l = rememberUpdatedState(label)
    val x = rememberUpdatedState(index)
    Register(remember(grid, extraTop) { ScrollTarget(null, grid, { l.value }, extraTop) { x.value } })
}

@Composable
private fun Register(target: ScrollTarget) {
    val host = LocalScrollbarHost.current ?: return
    DisposableEffect(host, target) {
        host.target = target
        onDispose { if (host.target === target) host.target = null }
    }
}

/**
 * The liquid-glass scroll slider: a slim glass rail down the right edge with the thumb in it.
 * Hold and drag anywhere on it (or tap) to jump; a glass bubble beside the thumb then says where
 * you are (the letter, genre or colour, depending on the order). Fills the height it's given.
 */
@Composable
fun GlassScrollbar(host: ScrollbarHost, show: ScrollbarShow, modifier: Modifier = Modifier) {
    val target = host.target ?: return
    if (show == ScrollbarShow.OFF) return
    // Everything about a held slider belongs to one list: a different list starts it afresh
    // (the drag used to stay "held" forever when the list changed under it).
    androidx.compose.runtime.key(target) { ScrollbarFor(target, show, modifier, host) }
}

@Composable
private fun ScrollbarFor(target: ScrollTarget, show: ScrollbarShow, modifier: Modifier, host: ScrollbarHost) {
    val canScroll by remember(target) { derivedStateOf { target.canScroll } }
    if (!canScroll) return
    val pal = LocalPalette.current
    val density = LocalDensity.current

    var dragging by remember { mutableStateOf(false) }
    // (Told at the touch itself: a frame later the page around it has already moved the slider away under the finger.)
    fun drag(on: Boolean) { dragging = on; host.held = on }
    DisposableEffect(Unit) { onDispose { host.held = false; host.lit = null } }
    // Letters are there all the time: what's hidden can't be taken hold of.
    target.index?.let { x -> LetterIndex(target, x, host, modifier, ::drag); return }
    val scrolling by remember(target) { derivedStateOf { target.scrolling } }
    // While scrolling: shows as the list moves, stays a moment after it stops.
    var lingering by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) lingering = true
        else { delay(1500); lingering = false }
    }
    val wanted = show == ScrollbarShow.ALWAYS || scrolling || dragging || lingering
    val alpha by animateFloatAsState(if (wanted) 1f else 0f, tween(if (wanted) 150 else 350), label = "sbAlpha")
    if (alpha < 0.01f && !wanted) return
    val railWidth by animateDpAsState(if (dragging) 12.dp else 8.dp, label = "sbWidth")

    val metrics = remember(target) { derivedStateOf { target.metrics() } }
    // How much of the list fits on screen, rounded so the thumb doesn't resize while scrolling.
    val thumbShare by remember(target) { derivedStateOf { (metrics.value.thumb * 40f).roundToInt() / 40f } }
    val label by remember(target) { derivedStateOf { if (dragging) target.label(target.firstIndex) else null } }

    BoxWithConstraints(modifier.padding(top = target.extraTop).fillMaxHeight()) {
        val trackPx = with(density) { maxHeight.toPx() }
        val thumbPx = (trackPx * thumbShare).coerceIn(with(density) { 44.dp.toPx() }, trackPx)
        val thumbDp = with(density) { thumbPx.toDp() }
        val inset = 2.dp
        fun thumbTop(): Float = (trackPx - thumbPx) * metrics.value.fraction
        // (Of the height it has at that moment: the slider grows and shrinks with what's around it.)
        fun jump(y: Float, height: Int) {
            val thumb = (height * thumbShare).coerceIn(minOf(with(density) { 44.dp.toPx() }, height.toFloat()), height.toFloat())
            val f = ((y - thumb / 2f) / (height - thumb).coerceAtLeast(1f)).coerceIn(0f, 1f)
            target.jumpTo(f)
        }
        val layer = Modifier.graphicsLayer { this.alpha = alpha }

        // The rail: liquid glass, like the bars, following the Glass settings.
        Box(
            Modifier.align(Alignment.TopEnd).padding(end = 4.dp).width(railWidth).fillMaxHeight()
                .then(layer).glass(RoundedCornerShape(50), strength = 0.55f)
        )
        // The thumb: a solid shape in the rail (not glass on glass).
        Box(
            Modifier.align(Alignment.TopEnd).padding(end = 4.dp + inset)
                .offset { IntOffset(0, (thumbTop() + inset.toPx()).roundToInt()) }
                .width(railWidth - inset * 2).height(thumbDp - inset * 2)
                .then(layer).clip(RoundedCornerShape(50))
                .background(if (dragging) pal.accent else pal.text.copy(alpha = 0.55f))
        )
        // Where you are, beside the thumb, while it's held.
        label?.let { l ->
            Box(
                Modifier.align(Alignment.TopEnd).padding(end = 4.dp + railWidth + 14.dp)
                    .offset { IntOffset(0, (thumbTop() + thumbPx / 2f - 24.dp.toPx()).roundToInt()) }
                    .heightIn(min = 48.dp).widthIn(min = 48.dp, max = 220.dp)
                    .glass(RoundedCornerShape(24.dp), strength = 0.8f, tintBoost = 0.08f),
                contentAlignment = Alignment.Center,
            ) {
                when (l) {
                    is ScrollLabel.Words -> Text(
                        l.text, color = pal.text, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = if (l.text.length <= 2) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                    is ScrollLabel.Swatch -> Box(Modifier.padding(10.dp).size(28.dp).clip(CircleShape).background(Color(l.argb)))
                }
            }
        }
        // Touch strip along the right edge: hold and drag (or tap) to jump.
        Box(
            Modifier.align(Alignment.TopEnd).width(28.dp).fillMaxHeight()
                .semantics { contentDescription = "Scroll slider" }
                .pointerInput(target) {
                    detectVerticalDragGestures(
                        onDragStart = { o -> drag(true); jump(o.y, size.height) },
                        onDragEnd = { drag(false) },
                        onDragCancel = { drag(false) },
                    ) { change, _ -> change.consume(); jump(change.position.y, size.height) }
                }
                .pointerInput(target) { detectTapGestures { o -> jump(o.y, size.height) } },
        )
    }
}

/** Room one letter needs to be read, and the slider's width with letters on it. */
private val LETTER_ROOM = 13.dp
private val INDEX_WIDTH = 24.dp
private val KNOB = 24.dp

/** Which of [n] letters are written out when only [room] fit: all, or every second, third… (the knob names the others). */
internal fun lettersShown(n: Int, room: Int): Int = if (room <= 0) n else ((n + room - 1) / room).coerceAtLeast(1)

/** Which letters are written out, every [every]th: counted afresh from the first Cyrillic one, so each alphabet begins with its first. */
internal fun lettersWritten(letters: List<String>, every: Int): List<Boolean> {
    val second = letters.indexOfFirst { it[0] in '\u0400'..'\u04FF' }.let { if (it < 0) letters.size else it }
    return letters.indices.map { i -> if (i >= second) (i - second) % every == 0 else i % every == 0 && (every == 1 || i != second - 1 || second == letters.size) }
}

/**
 * The slider of an alphabetical list: the letters there are songs for, down the edge, and the knob on the one
 * you're at, with that letter in it. Put a finger on it anywhere and it goes there at once, and along with the
 * finger: every letter has the same room, so the few at the bottom are as easy to hit as the many at the top.
 */
@Composable
private fun LetterIndex(target: ScrollTarget, x: com.ltots.app.data.Alphabet.Index, host: ScrollbarHost, modifier: Modifier, onDrag: (Boolean) -> Unit) {
    val pal = LocalPalette.current
    val density = LocalDensity.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var held by remember(x) { mutableStateOf(false) }
    /** Where the finger is, or was last (0..1): the knob stays there until the list is scrolled some other way. */
    var put by remember(x) { mutableStateOf<Float?>(null) }
    val scrolling by remember(target) { derivedStateOf { target.scrolling } }
    LaunchedEffect(scrolling) { if (scrolling && !held) put = null }
    val n = x.letters.size
    val at by remember(target, x) { derivedStateOf { put?.let(x::letterAt) ?: x.at(target.readingIndex()) } }
    LaunchedEffect(at, held) {
        if (!held) return@LaunchedEffect
        host.lit = x.letters[at]
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
    }
    LaunchedEffect(held) { if (!held && host.lit != null) { delay(LIT_MS); host.lit = null } }
    // (Another page in the meantime: nothing there may stay dimmed.)
    androidx.compose.runtime.DisposableEffect(x) { onDispose { host.lit = null; onDrag(false) } }
    val knob by animateFloatAsState(put?.let { (it * n).coerceIn(0.5f, n - 0.5f) } ?: (at + 0.5f), if (held) androidx.compose.animation.core.snap() else tween(120), label = "knob")
    val alpha by animateFloatAsState(if (held || scrolling) 1f else 0.6f, tween(250), label = "letters")
    BoxWithConstraints(modifier.padding(top = target.extraTop).fillMaxHeight()) {
        val h = with(density) { maxHeight.toPx() }
        val every = lettersShown(n, (maxHeight / LETTER_ROOM).toInt())
        val layer = Modifier.graphicsLayer { this.alpha = alpha }
        val text = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 0)
        val style = androidx.compose.ui.text.TextStyle(color = pal.text.copy(alpha = 0.8f), fontSize = with(density) { 10.dp.toSp() }, fontWeight = FontWeight.SemiBold)
        val written = remember(x, every, style) { x.letters.zip(lettersWritten(x.letters, every)).map { (l, on) -> if (on) text.measure(l, style) else null } }
        Box(
            Modifier.align(Alignment.TopEnd).padding(end = INDEX_EDGE).width(INDEX_WIDTH).fillMaxHeight()
                .then(layer).clip(RoundedCornerShape(50)).background(floatingFill().copy(alpha = 0.5f))
                // (Not glass: what's behind it is black or a plain colour, and the whole list had to be drawn again to blur it.)
                .border(1.dp, floatingEdge(), RoundedCornerShape(50))
                .drawWithCache {
                    val dot = pal.text.copy(alpha = 0.35f)
                    onDrawBehind {
                        val at = (knob / n * h).coerceIn(KNOB.toPx() / 2f, (h - KNOB.toPx() / 2f).coerceAtLeast(KNOB.toPx() / 2f))
                        written.forEachIndexed { i, t ->
                            val y = (i + 0.5f) / n * size.height
                            // (None peeks out from behind the knob.)
                            if (kotlin.math.abs(y - at) < KNOB.toPx() / 2f + 3.dp.toPx()) return@forEachIndexed
                            if (t != null) drawText(t, topLeft = androidx.compose.ui.geometry.Offset((size.width - t.size.width) / 2f, y - t.size.height / 2f))
                            else if (every == 2) drawCircle(dot, 1.dp.toPx(), androidx.compose.ui.geometry.Offset(size.width / 2f, y))
                        }
                    }
                },
        )
        Box(
            Modifier.align(Alignment.TopEnd).padding(end = INDEX_EDGE)
                .offset { IntOffset(0, (knob / n * h - KNOB.toPx() / 2f).coerceIn(0f, (h - KNOB.toPx()).coerceAtLeast(0f)).roundToInt()) }
                .size(KNOB).then(layer).clip(CircleShape).background(pal.accent),
            contentAlignment = Alignment.Center,
        ) { Text(x.letters[at], color = pal.onAccent, fontWeight = FontWeight.Bold, fontSize = with(density) { 13.dp.toSp() }, maxLines = 1) }
        if (held) Box(
            Modifier.align(Alignment.TopEnd).padding(end = INDEX_EDGE + INDEX_WIDTH + 22.dp)
                .offset { IntOffset(0, (knob / n * h - 30.dp.toPx()).roundToInt()) }
                .size(60.dp).glass(RoundedCornerShape(24.dp), strength = 0.8f, tintBoost = 0.08f),
            contentAlignment = Alignment.Center,
        ) { Text(x.letters[at], color = pal.text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        // (Of the height it has at that moment: the slider grows and shrinks with what's around it.)
        fun go(y: Float, height: Int) {
            val f = (y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
            put = f
            target.jumpToItem(x.item(f))
        }
        Box(
            Modifier.align(Alignment.TopEnd).width(INDEX_TOUCH).fillMaxHeight()
                // (A finger that slides along the letters isn't the phone's "back".)
                .systemGestureExclusion()
                .semantics { contentDescription = "Letters to scroll to" }
                .pointerInput(target, x) {
                    awaitEachGesture {
                        // From the first touch, whichever way it goes then: nothing to wait for, and nothing else gets it.
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        held = true; onDrag(true)
                        go(down.position.y, size.height)
                        try {
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                if (c.positionChanged()) go(c.position.y, size.height)
                                c.consume()
                            }
                        } finally {
                            held = false; onDrag(false)
                        }
                    }
                },
        )
    }
}

/** How long the songs of a letter stay lit after the finger has gone. */
private const val LIT_MS = 1_500L
/** The letters stand a little in from the edge of the screen; the finger has all of it, and more. */
private val INDEX_EDGE = 8.dp
private val INDEX_TOUCH = 48.dp
/** What a list leaves free at its end for them. */
val LETTERS_ROOM = 20.dp

/** A row or card of an alphabetical list: lit while its letter is under the finger, the others step back. */
@Composable
fun Modifier.litByLetter(name: String, shape: androidx.compose.ui.graphics.Shape): Modifier {
    val host = LocalScrollbarHost.current ?: return this
    val mine = remember(name) { initialOf(name) }
    val state by remember(host, mine) { derivedStateOf { host.lit?.let { it == mine } } }
    val accent = LocalPalette.current.accent
    return when (state) {
        null -> this
        true -> this.background(accent.copy(alpha = 0.3f), shape)
        false -> this.graphicsLayer { alpha = 0.4f }
    }
}

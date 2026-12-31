// From Uiverse.io by gharsh11032000 - https://uiverse.io/gharsh11032000/brave-pug-20
// MIT License, Copyright (c) gharsh11032000 (Harsh Gupta)
// From Uiverse.io by javierBarroso - https://uiverse.io/javierBarroso/blue-lion-57
// MIT License, Copyright (c) seyed-mohsen-mousavi (SEYED), javierBarroso (Javier Barroso)

package com.ltots.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.ltots.app.data.Effects
import com.ltots.app.data.KnobGlass
import com.ltots.app.ui.LocalEffects
import com.ltots.app.ui.Springs
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.LocalThemeConfig
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * The app's switches, sliders and checkboxes: Uiverse's glowing switch and glowing slider level,
 * mixed with iOS 26's liquid-glass knobs. The knobs are real glass: they bend (and on Full, blur)
 * the switch's track or the slider's bar right under them, which is drawn into a small layer of
 * its own for that. Look › Glass › Knob glass picks how much glass, Look › Colours › Bright
 * thumb rim how strong the thumbs' edge is. Everything moves on springs that a finger can catch
 * mid-way, as firm as Profile › motion says. No vibration.
 */

/** How the knobs are drawn right now (Look › Glass › Knob glass, and Smoothness). */
enum class KnobLook { BLUR, BEND, PLAIN }

@Composable
fun knobLook(): KnobLook = when (LocalThemeConfig.current.knobGlass) {
    KnobGlass.ALWAYS -> KnobLook.BLUR
    KnobGlass.PLAIN -> KnobLook.PLAIN
    KnobGlass.FOLLOW -> when (LocalEffects.current) {
        Effects.FULL -> KnobLook.BLUR
        Effects.BALANCED -> KnobLook.BEND
        Effects.LIGHT -> KnobLook.PLAIN
    }
}

/**
 * A knob: liquid glass over [backdrop] (the track or bar under it), or a plain white one.
 * [scaleX] / [scaleY] grow it while it's held, [clear] (0..1) makes the glass clearer (the frost
 * fades as it turns into a lens). All three are read while drawing, so they cost no rebuilding.
 */
@Composable
internal fun Modifier.knob(
    backdrop: LayerBackdrop?,
    shape: Shape,
    look: KnobLook,
    scaleX: () -> Float,
    scaleY: () -> Float,
    clear: () -> Float,
    rimAlpha: Float,
    rimWidth: Dp,
): Modifier {
    if (look == KnobLook.PLAIN || backdrop == null) {
        // The lightest there is: no shadow (a blur, drawn again with every move), only an edge that
        // tells white from a light page.
        return this
            .graphicsLayer { this.scaleX = scaleX(); this.scaleY = scaleY() }
            .background(Color.White, shape)
            .then(if (LocalPalette.current.dark) Modifier else Modifier.border(0.5.dp, Color.Black.copy(alpha = 0.18f), shape))
    }
    val blur = look == KnobLook.BLUR
    return this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            val min = size.minDimension
            if (blur) blur(1.2.dp.toPx())
            lens(
                refractionHeight = min * 0.32f,
                refractionAmount = min * 0.55f,
                depthEffect = true,
                chromaticAberration = blur,
            )
        },
        highlight = { Highlight.Default.copy(alpha = 0.9f) },
        shadow = { com.kyant.backdrop.shadow.Shadow(radius = 6.dp, color = Color.Black.copy(alpha = 0.32f)) },
        layerBlock = { this.scaleX = scaleX(); this.scaleY = scaleY() },
        onDrawSurface = {
            // Frosted white at rest, nearly clear while held, and a white rim either way.
            drawRect(Color.White.copy(alpha = 0.06f + 0.40f * (1f - clear())))
            if (rimAlpha > 0f) {
                drawOutline(
                    shape.createOutline(size, layoutDirection, this),
                    Color.White.copy(alpha = rimAlpha), style = Stroke(rimWidth.toPx()),
                )
            }
        },
    )
}

/**
 * Moves a knob or thumb sideways by [px]. A plain one as a layer: the picture that's there is shown
 * somewhere else, and nothing is laid out or drawn again. A glass one while placing it, because what
 * it bends depends on where it is.
 */
private fun Modifier.moved(look: KnobLook, px: Density.() -> Float): Modifier =
    if (look == KnobLook.PLAIN) graphicsLayer { translationX = px().roundToInt().toFloat() }
    else offset { IntOffset(px().roundToInt(), 0) }

// ---- switch ----------------------------------------------------------------------------------

private val SwitchW = 56.dp
private val SwitchH = 30.dp
private val KnobW = 36.dp
private val KnobH = 26.dp
private val KnobInset = 2.dp
/** While held the knob grows into a lens bigger than the track (iOS 26). */
private const val HELD_W = 44f / 36f
private const val HELD_H = 36f / 26f

/**
 * The app's on/off switch. Off: a grey track. On: the track fills with the accent and glows
 * round its outline. The knob is a liquid-glass pill that springs across with a slight overshoot;
 * while a finger is on it, it swells into a clear lens. Tap to flip it, or drag the knob: past
 * halfway it flips when you let go.
 */
@Composable
fun LSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val pal = LocalPalette.current
    val look = knobLook()
    val scope = rememberCoroutineScope()
    val pos = remember { Animatable(if (checked) 1f else 0f) }
    val held = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    val nowChecked by rememberUpdatedState(checked)
    val change by rememberUpdatedState(onChange)
    val move = spring<Float>(dampingRatio = 0.55f, stiffness = 520f * Springs.firmness)
    val swell = spring<Float>(dampingRatio = 0.7f, stiffness = 700f * Springs.firmness)

    LaunchedEffect(checked) { if (!dragging) pos.animateTo(if (checked) 1f else 0f, move) }

    val touch = remember { MutableInteractionSource() }
    LaunchedEffect(touch) {
        touch.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> launch { held.animateTo(1f, swell) }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch { if (!dragging) held.animateTo(0f, swell) }
            }
        }
    }

    val accent = pal.accent
    val offTrack = Color(0xFF787880).copy(alpha = if (pal.dark) 0.32f else 0.22f)
    val offEdge = pal.text.copy(alpha = 0.10f)
    val onEdge = lerp(accent, Color.White, 0.4f)
    val pill = RoundedCornerShape(50)
    val trackBackdrop = if (look == KnobLook.PLAIN) null else rememberLayerBackdrop()

    Box(
        modifier
            .size(SwitchW, SwitchH)
            .alpha(if (enabled) 1f else 0.38f)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val travelPx = (SwitchW - KnobW - KnobInset * 2).toPx()
                // Where the finger has the knob (kept here as well: the knob's own spring is
                // moved a moment later, and letting go must use where the finger really was).
                var at = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging = true
                        at = pos.value
                        scope.launch { held.animateTo(1f, swell) }
                    },
                    onDragEnd = {
                        dragging = false
                        val to = at > 0.5f
                        scope.launch { held.animateTo(0f, swell) }
                        if (to != nowChecked) change(to)
                        else scope.launch { pos.animateTo(if (to) 1f else 0f, move) }
                    },
                    onDragCancel = {
                        dragging = false
                        scope.launch { held.animateTo(0f, swell) }
                        scope.launch { pos.animateTo(if (nowChecked) 1f else 0f, move) }
                    },
                ) { c, dx ->
                    c.consume()
                    at = (at + dx / travelPx).coerceIn(0f, 1f)
                    val to = at
                    scope.launch { pos.snapTo(to) }
                }
            }
            .toggleable(
                value = checked,
                enabled = enabled,
                interactionSource = touch,
                indication = null,
                role = Role.Switch,
                onValueChange = onChange,
            ),
    ) {
        // The track: grey, filling with the accent and glowing as the knob comes across.
        Box(
            Modifier.matchParentSize()
                // (The glow is a wide blur: not on plain controls.)
                .then(
                    if (look == KnobLook.PLAIN) Modifier.graphicsLayer() else Modifier.dropShadow(pill) {
                        radius = 20.dp.toPx(); color = accent
                        alpha = if (enabled) 0.75f * pos.value.coerceIn(0f, 1f) else 0f
                    }
                )
                .then(if (trackBackdrop != null) Modifier.layerBackdrop(trackBackdrop) else Modifier)
                .drawBehind {
                    val p = pos.value.coerceIn(0f, 1f)
                    val r = CornerRadius(size.height / 2)
                    drawRoundRect(lerp(offTrack, accent, p), cornerRadius = r)
                    val w = 1.5.dp.toPx()
                    drawRoundRect(
                        lerp(offEdge, onEdge, p), topLeft = Offset(w / 2, w / 2),
                        size = Size(size.width - w, size.height - w), cornerRadius = r, style = Stroke(w),
                    )
                },
        )
        // The knob, moved without rebuilding anything.
        Box(
            Modifier
                .offset(y = KnobInset)
                .moved(look) { KnobInset.toPx() + (SwitchW - KnobW - KnobInset * 2).toPx() * pos.value }
                .size(KnobW, KnobH)
                .knob(
                    trackBackdrop, pill, look,
                    scaleX = { 1f + (HELD_W - 1f) * held.value },
                    scaleY = { 1f + (HELD_H - 1f) * held.value },
                    clear = { held.value },
                    rimAlpha = 0.55f, rimWidth = 1.dp,
                )
        )
    }
}

// ---- checkbox --------------------------------------------------------------------------------

/**
 * A tick box in the same style as the switch: an outlined rounded square that fills with the
 * accent and glows when ticked; the tick draws itself and the box springs a little.
 * [onCheckedChange] null: the row around it handles the tap.
 */
@Composable
fun LCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val pal = LocalPalette.current
    val p = remember { Animatable(if (checked) 1f else 0f) }
    val bounce = remember { Animatable(1f) }
    LaunchedEffect(checked) {
        launch { p.animateTo(if (checked) 1f else 0f, spring(dampingRatio = 0.8f, stiffness = 600f * Springs.firmness)) }
        if (p.value != (if (checked) 1f else 0f)) {
            bounce.snapTo(0.86f)
            bounce.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 600f * Springs.firmness))
        }
    }
    val accent = pal.accent
    val tick = pal.onAccent
    val edge = pal.textFaint
    val shape = RoundedCornerShape(6.dp)
    val glows = knobLook() != KnobLook.PLAIN
    Box(
        modifier
            .size(48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .then(
                if (onCheckedChange != null) Modifier.toggleable(
                    value = checked, enabled = enabled, role = Role.Checkbox,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = androidx.compose.material3.ripple(bounded = false, radius = 20.dp),
                    onValueChange = onCheckedChange,
                ) else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(22.dp)
                .graphicsLayer { scaleX = bounce.value; scaleY = bounce.value }
                .then(
                    if (!glows) Modifier
                    else Modifier.dropShadow(shape) { radius = 12.dp.toPx(); color = accent; alpha = if (enabled) 0.6f * p.value.coerceIn(0f, 1f) else 0f }
                )
                .drawBehind {
                    val v = p.value.coerceIn(0f, 1f)
                    val r = CornerRadius(6.dp.toPx())
                    drawRoundRect(accent.copy(alpha = v), cornerRadius = r)
                    val w = 1.5.dp.toPx()
                    drawRoundRect(
                        lerp(edge, accent, v), topLeft = Offset(w / 2, w / 2),
                        size = Size(size.width - w, size.height - w), cornerRadius = r, style = Stroke(w),
                    )
                    if (v > 0.01f) {
                        // The tick draws itself from its short end to its long end.
                        val a = Offset(size.width * 0.24f, size.height * 0.52f)
                        val b = Offset(size.width * 0.43f, size.height * 0.70f)
                        val c = Offset(size.width * 0.77f, size.height * 0.32f)
                        val first = (b - a).getDistance()
                        val second = (c - b).getDistance()
                        val len = (first + second) * v
                        val path = Path().apply {
                            moveTo(a.x, a.y)
                            if (len <= first) {
                                val t = len / first; lineTo(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                            } else {
                                lineTo(b.x, b.y)
                                val t = (len - first) / second; lineTo(b.x + (c.x - b.x) * t, b.y + (c.y - b.y) * t)
                            }
                        }
                        drawPath(path, tick, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
        )
    }
}

// ---- slider ----------------------------------------------------------------------------------

private val BarH = 14.dp
private val BarCorner = 6.dp
private val ThumbSize = 30.dp
private val PlainThumbSize = 24.dp
/** How much the glass thumb grows while held. The bar stays the same, so nothing below moves. */
private const val THUMB_HELD = 1.18f

/**
 * The app's slider: a thick bar whose accent level has a soft glowing front edge (drawn inside
 * the bar as a gradient, no real blur, so it costs nothing), with a clear liquid-glass thumb on
 * top that bends the bar under it and grows a little while held. With Look › Colours › Outlines
 * the bar has an outline; Bright thumb rim gives the thumb a strong white edge. Stepped sliders
 * snap without showing their steps.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    colors: SliderColors = SliderDefaults.colors(),
    /**
     * Where the bar and its thumb are shown (0..1) when that moves by itself, like a song's
     * position; null: at [value]. Only read while laying out and drawing, so moving it never
     * rebuilds the slider.
     */
    shown: (() -> Float?)? = null,
) {
    val pal = LocalPalette.current
    val cfg = LocalThemeConfig.current
    val look = knobLook()
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val dragged by source.collectIsDraggedAsState()
    val held = animateFloatAsState(
        if (pressed || dragged) 1f else 0f,
        spring(dampingRatio = 0.6f, stiffness = 700f * Springs.firmness), label = "thumb",
    )
    val barBackdrop = if (look == KnobLook.PLAIN) null else rememberLayerBackdrop()
    val level = if (enabled) colors.activeTrackColor else colors.disabledActiveTrackColor
    val rest = if (enabled) colors.inactiveTrackColor else colors.disabledInactiveTrackColor
    val outline = if (cfg.sliderOutlines) pal.text.copy(alpha = 0.8f) else null
    val barPx = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, colors = colors,
        interactionSource = source,
        steps = steps,
        thumb = { state ->
            if (shown == null) GlassThumb(barBackdrop, look, { held.value }, cfg.thumbRim)
            // The slider puts the thumb at its value; from there it's moved to where it's shown.
            else Box(
                Modifier.moved(look) {
                    val to = shown()
                    if (to == null) 0f else ((barPx.intValue * to).roundToInt() - (barPx.intValue * state.fraction()).roundToInt()).toFloat()
                },
            ) { GlassThumb(barBackdrop, look, { held.value }, cfg.thumbRim) }
        },
        track = { state ->
            GlowBar(
                fraction = { shown?.invoke() ?: state.fraction() }, level = level, rest = rest, outline = outline,
                modifier = (if (barBackdrop != null) Modifier.layerBackdrop(barBackdrop) else Modifier)
                    .then(if (shown != null) Modifier.onSizeChanged { barPx.intValue = it.width } else Modifier),
            )
        },
        valueRange = valueRange,
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun SliderState.fraction(): Float {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: return 0f
    return ((value - valueRange.start) / span).coerceIn(0f, 1f)
}

/**
 * The bar: [rest] colour with the [level] filling it up to [fraction], its front edge glowing. A layer
 * of its own, with its shape and gradients made once for its size and colours: as the level moves, only
 * they are drawn again, somewhere else.
 */
@Composable
internal fun GlowBar(fraction: () -> Float, level: Color, rest: Color, outline: Color?, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(BarH).graphicsLayer().drawWithCache {
            val r = BarCorner.toPx()
            val clip = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
            // Uiverse's glow: the level's front edge shines softly into the empty bar…
            val glowW = 40.dp.toPx()
            val glow = Brush.horizontalGradient(
                0f to level.copy(alpha = 0.9f), 0.35f to level.copy(alpha = 0.45f), 1f to Color.Transparent,
                startX = 0f, endX = glowW,
            )
            // …and is a little brighter just behind it. (Both start at the front edge: they're moved there.)
            val litW = 12.dp.toPx()
            val lit = Brush.horizontalGradient(listOf(Color.Transparent, lerp(level, Color.White, 0.35f)), startX = -litW, endX = 0f)
            val w = 1.dp.toPx()
            val edge = Stroke(w)
            onDrawBehind {
                clipPath(clip) {
                    drawRect(rest)
                    val x = size.width * fraction()
                    if (x > 0f) drawRect(level, size = Size(x, size.height))
                    translate(left = x) {
                        drawRect(glow, size = Size(glowW, size.height))
                        if (x > 0f) drawRect(lit, topLeft = Offset(-litW, 0f), size = Size(litW, size.height))
                    }
                }
                if (outline != null) drawRoundRect(
                    outline, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w),
                    cornerRadius = CornerRadius(r), style = edge,
                )
            }
        }
    )
}

/**
 * The slider's thumb: a clear glass circle with a white rim that bends what's under it
 * ([backdrop]) and grows a little while held ([held], 0..1). A plain white one with Knob glass
 * on Plain (or Smoothness on Light while it follows Smoothness).
 */
@Composable
internal fun GlassThumb(backdrop: LayerBackdrop?, look: KnobLook, held: () -> Float, brightRim: Boolean) {
    val plain = look == KnobLook.PLAIN || backdrop == null
    Box(Modifier.size(ThumbSize), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(if (plain) PlainThumbSize else ThumbSize).knob(
                backdrop, CircleShape, look,
                scaleX = { 1f + (THUMB_HELD - 1f) * held() },
                scaleY = { 1f + (THUMB_HELD - 1f) * held() },
                // The thumb is meant to be see-through: it stays clear, a touch clearer held.
                clear = { 0.75f + 0.25f * held() },
                rimAlpha = if (brightRim) 0.95f else 0.45f,
                rimWidth = if (brightRim) 1.6.dp else 1.dp,
            )
        )
    }
}

/**
 * A slider over a picture of its own (Look › Colours' rainbow and colour strips): the strip is
 * drawn by [strip] into the glass's layer, and only the glass thumb sits on it.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun StripSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    strip: @Composable (Modifier) -> Unit,
) {
    val cfg = LocalThemeConfig.current
    val look = knobLook()
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val dragged by source.collectIsDraggedAsState()
    val held = animateFloatAsState(
        if (pressed || dragged) 1f else 0f,
        spring(dampingRatio = 0.6f, stiffness = 700f * Springs.firmness), label = "thumb",
    )
    val backdrop = if (look == KnobLook.PLAIN) null else rememberLayerBackdrop()
    Slider(
        value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange, modifier = modifier, interactionSource = source,
        thumb = { GlassThumb(backdrop, look, { held.value }, cfg.thumbRim) },
        track = { strip(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) },
    )
}

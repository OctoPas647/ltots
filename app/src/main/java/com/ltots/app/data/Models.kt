package com.ltots.app.data

import com.ltots.app.audio.EqState
import org.json.JSONArray
import org.json.JSONObject

data class EqPreset(
    val name: String,
    val eq: EqState,
    val builtIn: Boolean = false,
    /** Group shown in the EQ tab (built-in presets only). */
    val category: String = "",
    /** One line about what it does, shown when it's picked. */
    val hint: String = "",
)

enum class SpectrumStyle(val label: String) { BARS("Bars"), CURVE("Curve"), MIRROR("Mirror") }

/** How the spectrum runs around the cover. */
enum class RingLayout(val label: String) {
    /** One continuous loop: bass at the top, round clockwise to the treble. */
    LOOP("One loop"),
    /** Both sides the same: bass at the bottom, treble at the top. */
    MIRRORED("Mirrored"),
    /** Both sides the same, upside down: bass at the top, treble at the bottom. */
    MIRRORED_FLIPPED("Mirrored, flipped"),
}

/** When the Library's scroll slider shows. */
enum class ScrollbarShow(val label: String) {
    OFF("Hidden"),
    /** Fades in while the list moves (or the slider is held), then out again. */
    SCROLLING("While scrolling"),
    ALWAYS("Always"),
}

/** Where the spectrum sits behind the full-size cover. */
enum class BehindLayout(val label: String) {
    /** Rising from the bottom, bass on the left (the original). */
    BELOW("From below"),
    /** Hanging down from the top, bass on the left. */
    ABOVE("From above"),
    /** Hanging down from the top, bass on the right. */
    ABOVE_FLIPPED("From above, flipped"),
    /** From below and from above at once; the top is a mirror image of the bottom (bass on the left on both). */
    BOTH_MIRRORED("Top & bottom, mirrored"),
    /** From below and from above at once; the top is the bottom turned round (bass on the right at the top). */
    BOTH("Top & bottom, not mirrored"),
    ;

    /** True when the spectrum shows at the top and the bottom at the same time. */
    val both: Boolean get() = this == BOTH_MIRRORED || this == BOTH
}

/** How much of the heavy visual work (glass, motion, visualizer rate) the app does. */
enum class Effects(val label: String) {
    /** Everything: the bars bend the page under them, real blur on every panel, all at full rate. */
    FULL("Full"),
    /**
     * Lighter: the bars bend the background instead of the whole page, panels bend without the
     * blur (the background is soft anyway), animations and visualizer at up to 60 fps.
     */
    BALANCED("Balanced"),
    /** Lightest: frosted panels with no blur or bending, animations and visualizer up to 30 fps. */
    LIGHT("Light"),
}

/** The Smoothness setting: let the app measure this phone (Automatic), or pick a level. */
/** Icon mode (Playing tab): how the icon's dark parts look. */
enum class IconFill(val label: String) {
    /** Left empty: the shape shows only through the bars round it. */
    DARK("Dark"),
    /** Frosted glass tinted with the accent (the play button's colour), using the Glass settings. */
    GLASS("Glass"),
    /** Solid accent, like the play button. */
    ACCENT("Accent"),
}

/** Icon mode: where the song's cover shows. */
enum class IconCover(val label: String) {
    OFF("Off"),
    /** Only inside the icon's dark parts. */
    INSIDE("Inside the icon"),
    /** The whole cover, full size, dimmed, behind the visualizer. */
    FULL("Full size"),
}

/** Icon mode: which way the bars grow from the outline of the dark parts. */
/** Move with the beat: which part of the sound the cover moves with. */
enum class BeatSource(val label: String, val loHz: Double, val hiHz: Double) {
    SONG("Song", 20.0, 20000.0),
    LOWS("Lows", 20.0, 250.0),
    MIDS("Mids", 250.0, 4000.0),
    HIGHS("Highs", 4000.0, 20000.0),
}

enum class IconBars(val label: String) { OUT("Outward"), IN("Inward"), BOTH("Both ways") }

/** Icon mode: what the icon's place shows while nothing is playing. */
enum class IconIdle(val label: String) { NOTHING("Show nothing"), SHAPE("Keep the icon"), COVER("Show the cover") }

enum class EffectsMode(val label: String) { AUTO("Automatic"), FULL("Full"), BALANCED("Balanced"), LIGHT("Light") }

/** Look › Glass › Knob glass: the switch knobs and slider thumbs. */
enum class KnobGlass(val label: String) {
    /** Full: blurs and bends what's under it; Balanced: only bends; Light: a plain white knob. */
    FOLLOW("Follow Smoothness"),
    /** Always blurs and bends, whatever Smoothness is on. */
    ALWAYS("Always glass"),
    /** Always a plain white knob: the lightest. */
    PLAIN("Plain"),
}

/**
 * A colour as hue (0..360), saturation and brightness (0..1). Kept next to the colour itself so
 * the three sliders stay independent: rebuilding them from the colour loses the hue and
 * saturation of dark or grey colours, which made one slider move the others.
 */
data class Hsv(val h: Float, val s: Float, val v: Float) {
    /** Opaque ARGB as a Long (the form the theme stores colours in). */
    fun toArgb(): Long {
        val hh = ((h % 360f) + 360f) % 360f
        val ss = s.coerceIn(0f, 1f); val vv = v.coerceIn(0f, 1f)
        val c = vv * ss
        val x = c * (1 - kotlin.math.abs((hh / 60f) % 2f - 1))
        val m = vv - c
        val (r, g, b) = when ((hh / 60f).toInt()) {
            0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = Math.round((f + m) * 255f).coerceIn(0, 255).toLong()
        return (0xFFL shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    companion object {
        fun of(argb: Long): Hsv {
            val r = ((argb shr 16) and 0xFF) / 255f
            val g = ((argb shr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val max = maxOf(r, g, b); val min = minOf(r, g, b); val d = max - min
            val h = when {
                d == 0f -> 0f
                max == r -> 60f * (((g - b) / d + 6f) % 6f)
                max == g -> 60f * ((b - r) / d + 2f)
                else -> 60f * ((r - g) / d + 4f)
            }
            return Hsv(h, if (max == 0f) 0f else d / max, max)
        }

        /** The stored [hsv] if it still describes [argb], otherwise worked out from [argb]. */
        fun resolve(argb: Long, hsv: Hsv?): Hsv = hsv?.takeIf { it.toArgb() == (argb and 0xFFFFFFFFL) } ?: of(argb)
    }
}

/** The Playing page's layouts. */
enum class PlayingStyle(val label: String, val about: String) {
    CLASSIC("Classic", "The cover with the visualizer, and a slim seek bar."),
    BOLD("Bold", "A tall bar that fills up, with the times inside. The easiest to hit with a thumb."),
    WAVE("Wave", "The song's own waveform is the seek bar, so you can see its quiet and loud parts. It's worked out once per song."),
    IMMERSIVE("Immersive", "The cover from edge to edge, and all the controls in one panel. The visualizer isn't drawn here."),
}

data class ThemeConfig(
    val accent: Long = 0xFF8B6CFF,
    /** The accent as hue/saturation/brightness, exactly as last set (see [Hsv]). */
    val accentHsv: Hsv? = null,
    /**
     * The background glow: one colour the moving background is made from (lighter and darker
     * shades of it drift around). Not shown on the AMOLED themes, and the song's cover takes its
     * place while cover colours are on.
     */
    val glow: Long = 0xFF5A30D8,
    val glowHsv: Hsv? = null,
    val animateBackground: Boolean = true,
    val animationSpeed: Float = 0.5f,
    /** Blend the current album art into the background (off unless you turn it on). */
    val artworkBackground: Boolean = false,
    val blurDp: Float = 22f,
    /** Edge refraction strength of the glass, 0..1. */
    val refraction: Float = 0.55f,
    /** How solid the song's cover is on the Playing tab, 0.1..1 (lower shows the spectrum behind it). */
    val coverOpacity: Float = 1f,
    /** Tint over the glass, 0..1 (how frosted it looks). */
    val glassTint: Float = 0.14f,
    /** Brightness of the specular rim light, 0..1. */
    val rimLight: Float = 0.7f,
    val cornerDp: Float = 28f,
    val darkMode: Boolean = true,
    val spectrumStyle: SpectrumStyle = SpectrumStyle.CURVE,
    val spectrumOpacity: Float = 0.85f,
    val showPreEqGhost: Boolean = false,
    /**
     * Visualizer refresh rate in frames per second (0 = off). Lower uses less battery. 30 is every fourth
     * picture of a 120 Hz screen, so it runs evenly; 45 fits none.
     */
    val visualizerFps: Int = 30,
    /** Playing tab: the visualizer wraps around the (smaller) cover; off = behind the cover. */
    val spectrumAroundCover: Boolean = true,
    val ringLayout: RingLayout = RingLayout.LOOP,
    val behindLayout: BehindLayout = BehindLayout.BELOW,
    /** How finely the live spectrum splits the sound (number of bars). */
    val analyzerBands: Int = 96,
    /** Run the app at the screen's highest refresh rate (120 Hz) instead of letting the phone pick. */
    val maxRefresh: Boolean = false,
    /** Smoothness: how much glass and motion to draw (Automatic adapts to how fast this phone is). */
    val effects: EffectsMode = EffectsMode.AUTO,
    /** AMOLED: pure #000 background — no colour blobs or artwork glow, so black pixels stay off. */
    val pureBlack: Boolean = false,
    /** Hide Android's navigation bar inside the app (swipe up from the bottom edge to reveal it). */
    val hideNavBar: Boolean = true,
    /** Hide the status bar (clock, battery) too, for fully full-screen. */
    val hideStatusBar: Boolean = false,
    /**
     * Swipe left and right between the tabs (Profile > Look > Pages). Only works with 3-button
     * navigation: with gesture navigation the screen edges belong to Android's back gesture, so
     * swiping between tabs stays off whatever this says.
     */
    val swipeTabs: Boolean = true,
    /** Accent follows the current song's cover: the AMOLED Cover theme. */
    val dynamicColors: Boolean = false,
    /**
     * Your own colour on the AMOLED themes, kept while you use another theme so that going back
     * to AMOLED brings it back (null = never changed: AMOLED's own cyan).
     */
    val amoledAccent: Long? = null,
    val amoledAccentHsv: Hsv? = null,
    /** Playing tab: the visualizer grows out of an icon's dark parts, in the cover's place. */
    val iconMode: Boolean = false,
    /** The picture used in icon mode: a file in the app's own storage (null = none picked yet). */
    val iconFile: String? = null,
    /** Pixels darker than this (0..1) count as the icon's dark parts. */
    val iconThreshold: Float = 0.5f,
    /** Swap black and white before tracing the icon. */
    val iconInvert: Boolean = false,
    /** Enclosed white holes smaller than this share of the picture are filled in (eye highlights). */
    val iconMinHole: Float = 0.001f,
    val iconFill: IconFill = IconFill.DARK,
    /** Where the song's cover shows: not at all, inside the dark parts, or full size behind. */
    val iconCover: IconCover = IconCover.OFF,
    /** How much darker the full-size cover is behind the visualizer, 0 (as is) .. 0.9. */
    val iconCoverDim: Float = 0.6f,
    val iconBars: IconBars = IconBars.OUT,
    val iconIdle: IconIdle = IconIdle.NOTHING,
    /** Keep the visualizer frozen as it was when the music stops, instead of letting it fall away. */
    val freezeVisualizer: Boolean = false,
    /**
     * Gradient flow (Playing tab): light around the cover in the colours of its edges, like a TV's
     * backlight. On AMOLED it melts into your own colour; on the other themes it fades out.
     */
    val gradientFlow: Boolean = false,
    /** Playing tab: the cover moves with the beat, hardest on drops and big bass moments. */
    val coverBeat: Boolean = false,
    /** How much the cover moves with the beat, 0..1. */
    val beatStrength: Float = 0.5f,
    /** What the cover moves with: the whole song (default), or only its lows, mids or highs. */
    val beatSource: BeatSource = BeatSource.SONG,
    /**
     * With the visualizer behind the cover: how solid the cover is where the bars pass behind it,
     * 0..1, on its own. The rest of the cover keeps [coverOpacity]. Null = the same as
     * [coverOpacity] (nothing different where the bars are).
     */
    val coverBarsOpacity: Float? = null,
    /** The Library page's top (title, search, buttons) sits on one liquid-glass panel. */
    val libraryHeaderGlass: Boolean = true,
    /**
     * The clock and status icons on the Library page. Off (default): they're hidden there and the
     * top menu moves up to the very top of the screen, logo in the top-left corner beside the
     * camera. On: the menu sits right below them. (This also holds when Hide status bar in App settings
     * hides them everywhere else.)
     */
    val libraryStatusBar: Boolean = false,
    /**
     * Outlines on every slider (Look > Colours). On: the accent can go all the way to black, the
     * outline keeps the sliders visible. Off: no outlines, and its Brightness stops at 50 %.
     */
    val sliderOutlines: Boolean = false,
    /** A brighter white rim on the slider thumbs' glass, so they show on any colour (even a black accent). */
    val thumbRim: Boolean = true,
    /** How the switch knobs and slider thumbs are drawn (Look › Glass). */
    val knobGlass: KnobGlass = KnobGlass.FOLLOW,
    /** The Library's liquid-glass scroll slider on the right edge. */
    val scrollbarShow: ScrollbarShow = ScrollbarShow.SCROLLING,
    /** The slider runs down behind the mini player and nav bar; off: it ends just above them. */
    val scrollbarFullHeight: Boolean = false,
    /**
     * Playing tab: the album-art background and the Gradient flow light fade into black towards
     * the top of the screen. A still gradient fixed to the screen: it doesn't move with the cover.
     */
    val playingTopFade: Boolean = true,
    /** How far down from the top the fade is fully dark, as a share of the screen's height. */
    val topFadeStart: Float = 0f,
    /** How long the blend from dark to the full colours is, as a share of the screen's height. */
    val topFadeLength: Float = 0.35f,
    /** How dark the top gets: 1 = black, less = only dimmed. */
    val topFadeDarkness: Float = 1f,
    /** How far the Gradient flow light reaches below the cover, compared with its other sides (1 = the same). */
    val glowReachDown: Float = 2f,
    /** How the Playing page is laid out (Look › Playing page). */
    val playingStyle: PlayingStyle = PlayingStyle.CLASSIC,
)

data class AppSettings(
    /** Bypass Android's mixer on USB DACs (Android 14+). */
    val bitPerfectUsb: Boolean = false,
    /** Remember pitch & speed per song (otherwise they reset on every new song). */
    val perSongPitchSpeed: Boolean = true,
    val analyzerBands: Int = 96,
    /** Keep voices sounding natural when shifting pitch (off = classic key change). */
    val preserveFormants: Boolean = false,
    /** Use Rubber Band's lighter engine for pitch/speed (about half the battery, slightly less polish). */
    val efficientPitch: Boolean = false,
    /** Lightest: speed changes at original pitch use Sonic (much cheaper than Rubber Band, a bit rougher). */
    val lightestSpeed: Boolean = false,
    /** 5-band mode also uses the phone's own bass boost for the lowest bass (when the phone has one). */
    val bassBoostHelp: Boolean = true,
    /** Pitch/speed used for every song when [perSongPitchSpeed] is off. */
    val globalPitchCents: Int = 0,
    val globalSpeed: Float = 1f,
    val globalTape: Boolean = false,
    /**
     * When nothing needs processing (EQ off or flat, original pitch and speed), let the phone's
     * audio chip decode and play the music so the main processor can sleep.
     */
    val directPlayback: Boolean = true,
    /**
     * The EQ is played by the phone's own built-in EQ (fitted to its few bands), so the audio chip
     * can keep playing by itself with an EQ on, on phones that allow it. The settings show it the
     * other way round: off is "Unrestricted EQ", every band exactly as set, worked out by LToTS.
     */
    val batteryEq: Boolean = true,
    /** Order of the Songs list, and so of what plays next (the Library page can pick another for now). */
    val songSort: SongSort = SongSort.TITLE,
    /** Time plain lyrics with the on-device AI by itself (the playing song, and in "Prepare now"). */
    val aiLyrics: Boolean = false,
    /** Artists left out of the Songs list, mixes and what plays next (main-artist names as shown). */
    val hiddenArtists: List<String> = emptyList(),
    /** Only songs that are well-known worldwide (by their popularity on Deezer). */
    val onlyHits: Boolean = false,
    /** Only the songs the user plays most. With [onlyHits] too, a song needs to be either. */
    val onlyMostPlayed: Boolean = false,
    /** Home tab: the country for trending songs, popular artists and charts ("ZZ" = worldwide). */
    val chartsRegion: String = "ZZ",
    /** Screen off: what happens to the EQ (battery first: the phone's own 5-band EQ). */
    val screenOffEq: ScreenOffEq = ScreenOffEq.FIVE_BAND,
    /** Screen off: what happens to pitch and speed (battery first: the lighter engine). */
    val screenOffPitch: ScreenOffPitch = ScreenOffPitch.LIGHTER,
    /**
     * Screen off: sound that still needs LToTS's processing is worked out ahead, a song at a
     * time, into a file the audio chip plays by itself, so the processor sleeps. Off unless asked for:
     * making the file takes the processor (and a wake lock) for a while.
     */
    val preRender: Boolean = false,
    /** Sleep timer: lengths offered, in minutes. */
    val sleepPresets: List<Int> = listOf(15, 30, 45, 60, 90),
    /** Sleep timer: the length the notification's moon button starts. */
    val sleepMinutes: Int = 30,
    /** Sleep timer: the music fades out over the last [sleepFadeSeconds] instead of stopping dead. */
    val sleepFade: Boolean = true,
    val sleepFadeSeconds: Int = 30,
    /** Sleep timer: when the time is up, let the song that's playing finish first. */
    val sleepFinishSong: Boolean = false,
    /** Fade from one song into the next, the two overlapping (Profile > App settings). */
    val crossfade: Boolean = false,
    val crossfadeSeconds: Int = 6,
    /** Profile: show the card with how efficiently the last listening session played. */
    val batteryStats: Boolean = true,
    /**
     * Screen on: after this many seconds without a touch the app "rests" (see [restBackground],
     * [restVisualizerFps]); 0 = never. Any touch wakes it.
     */
    val restAfterSeconds: Int = 10,
    /**
     * Resting: everything that moves stops (visualizer, beat, background, the seek bar's glide); only
     * the time played and the lyrics go on. Off: it only slows down, as [restBackground] and
     * [restVisualizerFps] say.
     */
    val restStopsAll: Boolean = true,
    /** Resting: the moving background stands still. */
    val restBackground: Boolean = true,
    /** Resting: the visualizer runs at most this fast (0 = as fast as always). */
    val restVisualizerFps: Int = 15,
    /** The moving background's frame rate (0 = every frame the screen shows). It drifts slowly, so 30 looks the same. */
    val backgroundFps: Int = 30,
    /**
     * Fine-tuning by eye and ear, in ms: more than 0 shows the visualizer and the cover's beat later,
     * less than 0 sooner. On top of the output's own delay, which is worked out by itself.
     */
    val visualSyncOffsetMs: Int = 0,
    /** Home > Rolls: the deal on show; the re-roll button picks a new one. */
    val rollSeed: Long = 1L,
    /** Wrapped: how kindly the stats are put, what counts as falling asleep, and which slides show. */
    val wrappedTone: WrappedTone = WrappedTone.SNARKY,
    val sleepRule: SleepRule = SleepRule.EITHER,
    val wrappedSlides: WrappedSlides = WrappedSlides.BOTH,
    /** How firm pages, bars and buttons move. */
    val motion: MotionFeel = MotionFeel.FIRM,
    /** A tap on a song on the Get page plays it and opens the Playing page; off: it only plays. */
    val getOpensPlaying: Boolean = true,
)

/** How far [AppSettings.visualSyncOffsetMs] goes either way. */
const val MAX_VISUAL_SYNC_MS = 250

/** How firm the app's springs are (see Springs.firmness). */
enum class MotionFeel(val label: String, val firmness: Float) {
    RELAXED("Relaxed", 0.62f),
    FIRM("Firm", 1f),
    SNAPPY("Snappy", 1.6f),
}

/** What the EQ does while the screen is off. */
enum class ScreenOffEq(val label: String) {
    /** Exactly the same EQ (processed by LToTS, or pre-rendered). */
    SAME("Same"),
    /** The phone's own EQ plays a fitted 5-band version, so the audio chip plays by itself. */
    FIVE_BAND("5-band"),
    /** No EQ at all with the screen off. */
    OFF("Off"),
}

/** What pitch and speed do while the screen is off. */
enum class ScreenOffPitch(val label: String) {
    SAME("Same"),
    /** The lighter Rubber Band engine (about half the processing). */
    LIGHTER("Lighter"),
    /** Lighter, and speed changes at original pitch with Sonic (the cheapest). */
    LIGHTEST("Lightest"),
    /** Original pitch and speed with the screen off. */
    OFF("Off"),
}

/** Hand-written JSON (de)serialisation — no reflection, so it survives R8 untouched. */
object Json {
    /** The visualizer's refresh rates there are to pick from (0 = off). */
    private val VISUALIZER_RATES = listOf(0, 30, 45, 60, 120)

    // An EQ and a song's sound are written the same way on every platform: see SoundJson.
    fun eq(e: EqState): JSONObject = SoundJson.eq(e).toOrgJson()
    fun eq(o: JSONObject): EqState = SoundJson.eq(o.toJsonObject())
    fun profile(p: SongProfile): JSONObject = SoundJson.profile(p).toOrgJson()
    fun profile(o: JSONObject): SongProfile = SoundJson.profile(o.toJsonObject())

    fun theme(t: ThemeConfig) = JSONObject().apply {
        put("accent", t.accent); put("gA", t.glow)
        put("anim", t.animateBackground); put("animSpeed", t.animationSpeed.toDouble())
        put("art", t.artworkBackground); put("blur", t.blurDp.toDouble())
        put("refr", t.refraction.toDouble()); put("coverAlpha", t.coverOpacity.toDouble())
        put("tint", t.glassTint.toDouble()); put("rim", t.rimLight.toDouble())
        put("corner", t.cornerDp.toDouble()); put("dark", t.darkMode)
        put("specStyle", t.spectrumStyle.name); put("specOpacity", t.spectrumOpacity.toDouble())
        put("ghost", t.showPreEqGhost); put("vfps", t.visualizerFps); put("vfpsV", 3)
        put("black", t.pureBlack); put("hideNav", t.hideNavBar); put("hideStatus", t.hideStatusBar); put("swipeTabs", t.swipeTabs)
        put("dyn", t.dynamicColors)
        t.accentHsv?.let { put("aHsv", hsvJson(it)) }
        t.glowHsv?.let { put("gHsv", hsvJson(it)) }
        put("bands", t.analyzerBands); put("maxHz", t.maxRefresh); put("wrap", t.spectrumAroundCover)
        put("ring", t.ringLayout.name); put("behind", t.behindLayout.name)
        put("fx", t.effects.name)
        t.amoledAccent?.let { put("amAccent", it) }
        t.amoledAccentHsv?.let { put("amHsv", hsvJson(it)) }
        put("icon", t.iconMode); t.iconFile?.let { put("iconFile", it) }
        put("iconThr", t.iconThreshold.toDouble()); put("iconInv", t.iconInvert)
        put("iconHole", t.iconMinHole.toDouble()); put("iconFill", t.iconFill.name)
        put("iconCoverMode", t.iconCover.name); put("iconDim", t.iconCoverDim.toDouble()); put("iconBars", t.iconBars.name); put("iconIdle", t.iconIdle.name)
        put("freeze", t.freezeVisualizer); put("gFlow", t.gradientFlow)
        put("beat", t.coverBeat); put("beatK", t.beatStrength.toDouble()); put("beatSrc", t.beatSource.name); t.coverBarsOpacity?.let { put("coverBars", it.toDouble()) }
        put("libGlass", t.libraryHeaderGlass)
        put("libStatus", t.libraryStatusBar); put("sliderOutlines", t.sliderOutlines); put("thumbRim", t.thumbRim); put("knobGlass", t.knobGlass.name); put("sbShow", t.scrollbarShow.name); put("sbFull", t.scrollbarFullHeight)
        put("tFade", t.playingTopFade); put("tFadeS", t.topFadeStart.toDouble()); put("tFadeL", t.topFadeLength.toDouble())
        put("tFadeD", t.topFadeDarkness.toDouble()); put("glowDown", t.glowReachDown.toDouble())
        put("playStyle", t.playingStyle.name)
    }

    private fun hsvJson(h: Hsv) = JSONArray().put(h.h.toDouble()).put(h.s.toDouble()).put(h.v.toDouble())
    private fun hsvOf(a: JSONArray?): Hsv? =
        if (a == null || a.length() < 3) null else Hsv(a.optDouble(0).toFloat(), a.optDouble(1).toFloat(), a.optDouble(2).toFloat())

    fun theme(o: JSONObject): ThemeConfig {
        val d = ThemeConfig()
        return ThemeConfig(
            accent = o.optLong("accent", d.accent),
            // Older saves had three glow colours (gA, gB, gC); the first one becomes the glow.
            glow = o.optLong("gA", d.glow),
            animateBackground = o.optBoolean("anim", d.animateBackground),
            animationSpeed = o.optDouble("animSpeed", d.animationSpeed.toDouble()).toFloat(),
            artworkBackground = o.optBoolean("art", d.artworkBackground),
            blurDp = o.optDouble("blur", d.blurDp.toDouble()).toFloat(),
            refraction = o.optDouble("refr", d.refraction.toDouble()).toFloat(),
            coverOpacity = o.optDouble("coverAlpha", d.coverOpacity.toDouble()).toFloat().coerceIn(0.1f, 1f),
            glassTint = o.optDouble("tint", d.glassTint.toDouble()).toFloat(),
            rimLight = o.optDouble("rim", d.rimLight.toDouble()).toFloat(),
            cornerDp = o.optDouble("corner", d.cornerDp.toDouble()).toFloat(),
            darkMode = o.optBoolean("dark", d.darkMode),
            spectrumStyle = runCatching { SpectrumStyle.valueOf(o.optString("specStyle")) }.getOrDefault(d.spectrumStyle),
            spectrumOpacity = o.optDouble("specOpacity", d.spectrumOpacity.toDouble()).toFloat(),
            showPreEqGhost = o.optBoolean("ghost", d.showPreEqGhost),
            visualizerFps = o.optInt("vfps", d.visualizerFps).let { if (it in VISUALIZER_RATES) it else d.visualizerFps }
                // 30 fps was the default once: saves from then move to today's (a rate picked after
                // that is kept).
                .let { if (it == 30 && o.optInt("vfpsV", 0) < 3) d.visualizerFps else it },
            analyzerBands = o.optInt("bands", d.analyzerBands).let { if (it in listOf(48, 96, 160)) it else d.analyzerBands },
            maxRefresh = o.optBoolean("maxHz", d.maxRefresh),
            spectrumAroundCover = o.optBoolean("wrap", d.spectrumAroundCover),
            ringLayout = runCatching { RingLayout.valueOf(o.optString("ring")) }.getOrDefault(d.ringLayout),
            behindLayout = runCatching { BehindLayout.valueOf(o.optString("behind")) }.getOrDefault(d.behindLayout),
            effects = runCatching { EffectsMode.valueOf(o.optString("fx")) }.getOrDefault(d.effects),
            accentHsv = hsvOf(o.optJSONArray("aHsv")),
            glowHsv = hsvOf(o.optJSONArray("gHsv")),
            pureBlack = o.optBoolean("black", d.pureBlack),
            hideNavBar = o.optBoolean("hideNav", d.hideNavBar),
            hideStatusBar = o.optBoolean("hideStatus", d.hideStatusBar),
            swipeTabs = o.optBoolean("swipeTabs", d.swipeTabs),
            // Cover colours belong to the AMOLED Cover theme only (the separate switch is gone).
            dynamicColors = o.optBoolean("dyn", d.dynamicColors) && o.optBoolean("black", d.pureBlack),
            amoledAccent = if (o.has("amAccent")) o.optLong("amAccent") else null,
            amoledAccentHsv = hsvOf(o.optJSONArray("amHsv")),
            iconMode = o.optBoolean("icon", d.iconMode),
            iconFile = o.optString("iconFile", "").ifEmpty { null },
            iconThreshold = o.optDouble("iconThr", d.iconThreshold.toDouble()).toFloat().coerceIn(0f, 1f),
            iconInvert = o.optBoolean("iconInv", d.iconInvert),
            iconMinHole = o.optDouble("iconHole", d.iconMinHole.toDouble()).toFloat().coerceIn(0f, 0.05f),
            iconFill = runCatching { IconFill.valueOf(o.optString("iconFill")) }.getOrDefault(d.iconFill),
            // Older saves had an on/off "cover behind the icon" (inside the dark parts).
            iconCover = runCatching { IconCover.valueOf(o.optString("iconCoverMode")) }.getOrNull()
                ?: if (o.optBoolean("iconCover", false)) IconCover.INSIDE else d.iconCover,
            iconCoverDim = o.optDouble("iconDim", d.iconCoverDim.toDouble()).toFloat().coerceIn(0f, 0.9f),
            iconBars = runCatching { IconBars.valueOf(o.optString("iconBars")) }.getOrDefault(d.iconBars),
            iconIdle = runCatching { IconIdle.valueOf(o.optString("iconIdle")) }.getOrDefault(d.iconIdle),
            freezeVisualizer = o.optBoolean("freeze", d.freezeVisualizer),
            gradientFlow = o.optBoolean("gFlow", d.gradientFlow),
            coverBeat = o.optBoolean("beat", d.coverBeat),
            beatStrength = o.optDouble("beatK", d.beatStrength.toDouble()).toFloat().coerceIn(0f, 1f),
            beatSource = runCatching { BeatSource.valueOf(o.optString("beatSrc")) }.getOrDefault(d.beatSource),
            // 100% in version 0.1.48 meant "off": the same as the rest of the cover.
            coverBarsOpacity = if (o.has("coverBars")) o.optDouble("coverBars").toFloat().coerceIn(0f, 1f).takeIf { it < 0.999f } else null,
            libraryHeaderGlass = o.optBoolean("libGlass", d.libraryHeaderGlass),
            libraryStatusBar = o.optBoolean("libStatus", d.libraryStatusBar),
            sliderOutlines = o.optBoolean("sliderOutlines", d.sliderOutlines),
            thumbRim = o.optBoolean("thumbRim", d.thumbRim),
            knobGlass = runCatching { KnobGlass.valueOf(o.optString("knobGlass")) }.getOrDefault(d.knobGlass),
            scrollbarShow = runCatching { ScrollbarShow.valueOf(o.optString("sbShow")) }.getOrDefault(d.scrollbarShow),
            scrollbarFullHeight = o.optBoolean("sbFull", d.scrollbarFullHeight),
            playingTopFade = o.optBoolean("tFade", d.playingTopFade),
            topFadeStart = o.optDouble("tFadeS", d.topFadeStart.toDouble()).toFloat().coerceIn(0f, 0.5f),
            topFadeLength = o.optDouble("tFadeL", d.topFadeLength.toDouble()).toFloat().coerceIn(0.05f, 0.8f),
            topFadeDarkness = o.optDouble("tFadeD", d.topFadeDarkness.toDouble()).toFloat().coerceIn(0f, 1f),
            playingStyle = runCatching { PlayingStyle.valueOf(o.optString("playStyle")) }.getOrDefault(d.playingStyle),
            glowReachDown = o.optDouble("glowDown", d.glowReachDown.toDouble()).toFloat().coerceIn(1f, 4f),
        )
    }

    fun settings(s: AppSettings) = JSONObject().apply {
        put("bitPerfect", s.bitPerfectUsb)
        put("perSongPS", s.perSongPitchSpeed)
        put("bands", s.analyzerBands)
        put("formants", s.preserveFormants); put("effPitch", s.efficientPitch)
        put("lightSpeed", s.lightestSpeed); put("bassHelp", s.bassBoostHelp)
        put("gPitch", s.globalPitchCents); put("gSpeed", s.globalSpeed.toDouble()); put("gTape", s.globalTape)
        put("direct", s.directPlayback)
        put("batteryEq", s.batteryEq)
        put("sort", s.songSort.name)
        put("aiLyrics", s.aiLyrics)
        put("hiddenArtists", JSONArray(s.hiddenArtists))
        put("onlyHits", s.onlyHits)
        put("onlyMostPlayed", s.onlyMostPlayed)
        put("region", s.chartsRegion)
        put("offEq", s.screenOffEq.name)
        put("offPitch", s.screenOffPitch.name)
        put("preRender", s.preRender)
        put("sleepPresets", JSONArray(s.sleepPresets))
        put("sleepMin", s.sleepMinutes)
        put("sleepFade", s.sleepFade); put("sleepFadeS", s.sleepFadeSeconds)
        put("crossfade", s.crossfade); put("crossfadeS", s.crossfadeSeconds)
        put("sleepFinish", s.sleepFinishSong)
        put("batteryStats", s.batteryStats)
        put("restAfter", s.restAfterSeconds); put("restAll", s.restStopsAll); put("restBg", s.restBackground)
        put("restVisFps", s.restVisualizerFps); put("bgFps", s.backgroundFps); put("visSync", s.visualSyncOffsetMs)
        put("motion", s.motion.name); put("getOpens", s.getOpensPlaying)
        put("rollSeed", s.rollSeed)
        put("wTone", s.wrappedTone.name); put("wSleep", s.sleepRule.name); put("wSlides", s.wrappedSlides.name)
    }

    fun settings(o: JSONObject) = AppSettings(
        bitPerfectUsb = o.optBoolean("bitPerfect", false),
        perSongPitchSpeed = o.optBoolean("perSongPS", true),
        analyzerBands = o.optInt("bands", 96),
        preserveFormants = o.optBoolean("formants", false),
        efficientPitch = o.optBoolean("effPitch", false),
        lightestSpeed = o.optBoolean("lightSpeed", false),
        bassBoostHelp = o.optBoolean("bassHelp", true),
        globalPitchCents = o.optInt("gPitch", 0),
        globalSpeed = o.optDouble("gSpeed", 1.0).toFloat(),
        globalTape = o.optBoolean("gTape", false),
        directPlayback = o.optBoolean("direct", true),
        batteryEq = o.optBoolean("batteryEq", true),
        songSort = runCatching { SongSort.valueOf(o.optString("sort")) }.getOrDefault(SongSort.TITLE),
        aiLyrics = o.optBoolean("aiLyrics", false),
        hiddenArtists = o.optJSONArray("hiddenArtists")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
        onlyHits = o.optBoolean("onlyHits", false),
        onlyMostPlayed = o.optBoolean("onlyMostPlayed", false),
        chartsRegion = o.optString("region", "ZZ").ifBlank { "ZZ" },
        screenOffEq = runCatching { ScreenOffEq.valueOf(o.optString("offEq")) }.getOrDefault(ScreenOffEq.FIVE_BAND),
        screenOffPitch = runCatching { ScreenOffPitch.valueOf(o.optString("offPitch")) }.getOrDefault(ScreenOffPitch.LIGHTER),
        preRender = o.optBoolean("preRender", false),
        sleepPresets = o.optJSONArray("sleepPresets")?.let { a -> List(a.length()) { a.optInt(it) }.filter { it in 1..600 }.distinct().sorted() }
            ?.takeIf { it.isNotEmpty() } ?: listOf(15, 30, 45, 60, 90),
        sleepMinutes = o.optInt("sleepMin", 30).coerceIn(1, 600),
        sleepFade = o.optBoolean("sleepFade", true),
        sleepFadeSeconds = o.optInt("sleepFadeS", 30).coerceIn(5, 120),
        crossfade = o.optBoolean("crossfade", false),
        crossfadeSeconds = o.optInt("crossfadeS", 6).coerceIn(1, 12),
        sleepFinishSong = o.optBoolean("sleepFinish", false),
        batteryStats = o.optBoolean("batteryStats", true),
        restAfterSeconds = o.optInt("restAfter", 10).coerceIn(0, 600),
        restStopsAll = o.optBoolean("restAll", true),
        restBackground = o.optBoolean("restBg", true),
        restVisualizerFps = o.optInt("restVisFps", 15).coerceIn(0, 240),
        backgroundFps = o.optInt("bgFps", 30).coerceIn(0, 240),
        visualSyncOffsetMs = o.optInt("visSync", 0).coerceIn(-MAX_VISUAL_SYNC_MS, MAX_VISUAL_SYNC_MS),
        motion = runCatching { MotionFeel.valueOf(o.optString("motion")) }.getOrDefault(MotionFeel.FIRM),
        getOpensPlaying = o.optBoolean("getOpens", true),
        rollSeed = o.optLong("rollSeed", 1L),
        wrappedTone = runCatching { WrappedTone.valueOf(o.optString("wTone")) }.getOrDefault(WrappedTone.SNARKY),
        sleepRule = runCatching { SleepRule.valueOf(o.optString("wSleep")) }.getOrDefault(SleepRule.EITHER),
        wrappedSlides = runCatching { WrappedSlides.valueOf(o.optString("wSlides")) }.getOrDefault(WrappedSlides.BOTH),
    )
}

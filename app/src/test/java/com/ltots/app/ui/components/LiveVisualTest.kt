package com.ltots.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.audio.Analyzer
import com.ltots.app.audio.AnalyzerTap
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.NativeDsp
import com.ltots.app.audio.SpectrumFrame
import com.ltots.app.audio.StreamInfo
import com.ltots.app.data.RingLayout
import com.ltots.app.data.Store
import com.ltots.app.ui.theme.LToTSTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The visualizer does its work once a frame, for a page that's shown, and nothing nobody sees. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class LiveVisualTest {
    @get:Rule val rule = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val owner = Owner().also { it.registry.currentState = Lifecycle.State.RESUMED }

    @Before fun setUp() {
        Store.init(ApplicationProvider.getApplicationContext())
        rule.mainClock.autoAdvance = false
    }

    @After fun tearDown() { rest(false); AudioEngine.updateSettings { it.copy(restStopsAll = true) }; playing(false); NativeDsp.suspendNonEssential(0) }

    private fun playing(on: Boolean, direct: Boolean = false) =
        AudioEngine.mirror(AudioEngine.PlayState(direct, on, null, false, false, false, StreamInfo()))

    private fun looked(v: LiveVisual) = LiveVisual::class.java.getDeclaredField("beatNanos").apply { isAccessible = true }.getLong(v) != 0L

    @Test fun aPageThatIsOnlyBuiltAheadDoesNothing() {
        var active by mutableStateOf(false)
        var beat by mutableStateOf(false)
        lateinit var v: LiveVisual
        playing(true)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LToTSTheme { v = rememberLiveVisual(wave = false, wantsBeat = beat, active = active) }
            }
        }
        fun pass(ms: Long) { repeat(3) { rule.waitForIdle(); rule.mainClock.advanceTimeBy(ms / 3 + 1) }; rule.waitForIdle() }
        pass(1_000)
        assertFalse("nobody watches the sound", AudioEngine.tap.watched)
        assertEquals("not one frame", 0L, v.tick)

        active = true
        pass(100)
        assertTrue(AudioEngine.tap.watched)
        val from = v.tick
        pass(1_000)
        // (It runs, that's all: frames are paced by the real clock, which hardly moves while the test's jumps ahead.)
        assertTrue("${v.tick - from} frames", v.tick - from >= 2)
        assertFalse("no beats looked for while nothing moves with them", looked(v))

        beat = true
        pass(300)
        assertTrue(looked(v))

        active = false // swiped to the Library
        pass(100)
        assertFalse(AudioEngine.tap.watched)
        val at = v.tick
        pass(5_000)
        assertEquals(at, v.tick)
    }

    /** Nobody touched the screen for a while: everything stops, and a touch brings it back. */
    @Test fun restingStopsEverything() {
        lateinit var v: LiveVisual
        playing(true)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LToTSTheme { v = rememberLiveVisual(wave = false, wantsBeat = true) }
            }
        }
        fun pass(n: Int = 4) { repeat(n) { rule.waitForIdle(); rule.mainClock.advanceTimeBy(50) }; rule.waitForIdle() }
        rest(false)
        pass()
        assertTrue(AudioEngine.tap.watched)
        val from = v.tick
        pass()
        assertTrue(v.tick > from)

        rest(true)
        // (The bars settle by the real clock.)
        val end = System.currentTimeMillis() + 5_000
        while (AudioEngine.tap.watched && System.currentTimeMillis() < end) { Thread.sleep(20); pass(1) }
        assertFalse("nobody looks at the sound", AudioEngine.tap.watched)
        assertEquals(0f, v.beat)
        val at = v.tick
        pass(40)
        assertEquals("not one frame", at, v.tick)

        com.ltots.app.ui.ScreenRest.touched()
        pass()
        assertTrue(AudioEngine.tap.watched && v.tick > at)

        // "Slow down only": it goes on, slower.
        AudioEngine.updateSettings { it.copy(restStopsAll = false) }
        rest(true)
        pass()
        assertTrue(AudioEngine.tap.watched)
        assertEquals(15, v.fps)
        AudioEngine.updateSettings { it.copy(restStopsAll = true) }
        rest(false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun rest(on: Boolean) {
        val f = com.ltots.app.ui.ScreenRest::class.java.getDeclaredField("_resting").apply { isAccessible = true }
        (f.get(com.ltots.app.ui.ScreenRest) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on
    }

    /** The page is scrolled down to the lyrics, or to the sliders under the EQ's curve. */
    @Test fun scrolledOutOfSightItStops() {
        var y by mutableStateOf(0)
        lateinit var v: LiveVisual
        playing(true)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LToTSTheme {
                    v = rememberLiveVisual(wave = false)
                    Box(Modifier.fillMaxSize()) { LiveSpectrum(v, Modifier.offset { IntOffset(0, y) }.size(100.dp)) }
                }
            }
        }
        fun pass() { repeat(4) { rule.waitForIdle(); rule.mainClock.advanceTimeBy(50) }; rule.waitForIdle() }
        pass()
        assertTrue(v.inView && AudioEngine.tap.watched)
        rule.runOnUiThread { y = -5_000 }
        pass()
        assertFalse(v.inView)
        assertFalse("nobody looks at the sound", AudioEngine.tap.watched)
        val at = v.tick
        pass()
        assertEquals("not one frame", at, v.tick)
        rule.runOnUiThread { y = 0 }
        pass()
        assertTrue("and back", v.inView && AudioEngine.tap.watched)
    }

    /** The song is decoded a second time only if the audio chip has it: otherwise its samples are there already. */
    @Test fun onlyTheChipsSongsAreDecodedForThePicture() {
        assertTrue(needsSongSpectrum(direct = true, playing = true, fps = 30, active = true))
        assertFalse("the processor plays it", needsSongSpectrum(direct = false, playing = true, fps = 30, active = true))
        assertFalse(needsSongSpectrum(direct = true, playing = false, fps = 30, active = true))
        assertFalse(needsSongSpectrum(direct = true, playing = true, fps = 0, active = true))
        assertFalse(needsSongSpectrum(direct = true, playing = true, fps = 30, active = false))
        val main = listOf("src/main/java", "app/src/main/java").map { java.io.File(it) }.first { it.isDirectory }
        val asking = main.walkTopDown().filter { it.extension == "kt" && "SpectrumIndex.request(" in it.readText() }.map { it.name }.toList()
        assertEquals("nobody else asks", listOf("LiveVisual.kt"), asking)
    }

    /** What's heard when a view opens was sent to the phone before it: not silence, but not known either. */
    @Test fun whatWasBufferedBeforeTheViewOpenedIsNotTakenForSilence() {
        val tap = AnalyzerTap()
        tap.onFormat(48_000, 2, 2, 4); tap.onFlush(0)
        tap.commit(96_000) // two seconds went by unwatched
        val release = tap.watch()
        var clock = 0L
        val a = Analyzer(tap, 48).also { it.clock = { clock += 50_000_000L; clock } }
        assertFalse("nothing seen yet", a.update(1_500_000, playing = true).live)
        tap.prepareWrite()
        for (i in 0 until 48_000) { val s = kotlin.math.sin(i * 0.2f) * 0.5f; tap.write(s, s) }
        tap.commit(48_000)
        assertFalse("still from before", a.update(1_500_000, playing = true).live)
        val now = a.update(2_500_000, playing = true)
        assertTrue(now.live)
        assertTrue("suspended: ${NativeDsp.visualsSuspended}, ${now.post.max()}", now.post.any { it > 0.1f })
        assertTrue("paused is paused", a.update(1_500_000, playing = false).live)
        release()
    }

    @Test fun theRingHasAtMost64BandsAnd96Points() {
        val r = RingLevels()
        val few = FloatArray(48) { it / 48f }
        assertSame("few enough: as they are", few, r.of(few))
        val many = FloatArray(160) { 0.5f }.also { it[80] = 1f }
        val out = r.of(many)
        assertEquals(64, out.size)
        assertTrue(out.all { it in 0.5f..1f } && out.any { it > 0.5f })
        assertSame("the same array every frame", out, r.of(many))
        assertEquals("the average stays", many.average(), out.average(), 0.01)
        for (n in listOf(24, 48, 96, 160)) assertTrue(RingLevels.points(n) in 48..96)
        // Every band of the ring is still reached by a point.
        val ring = CoverRing(1000f, 620f, 60f, 20f, RingLevels.points(96))
        val seen = (0 until ring.count).map { ring.levelAt(it, FloatArray(64) { b -> b / 63f }, RingLayout.LOOP) }
        assertTrue(seen.zipWithNext().all { (a, b) -> b > a })
    }

    @Test fun aFrameOnItsWayKeepsWhetherItIsLive() {
        val f = SpectrumFrame(24).also { it.live = false }
        val p = android.os.Parcel.obtain()
        com.ltots.app.playback.SpectrumStream.write(p, f, pre = false, wave = false)
        p.setDataPosition(0)
        val back = SpectrumFrame(24)
        com.ltots.app.playback.SpectrumStream.read(p, back)
        assertFalse(back.live)
        p.recycle()
    }
}

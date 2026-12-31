package com.ltots.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.Store
import com.ltots.app.ui.screens.GlidingSeekBar
import com.ltots.app.ui.screens.glideFraction
import com.ltots.app.ui.screens.glideStepMs
import com.ltots.app.ui.theme.LToTSTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** What the screen costs: nothing at all out of sight, and next to nothing for a gliding seek bar. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class OffScreenUiTest {
    @get:Rule val rule = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val owner = Owner()

    private fun state(s: Lifecycle.State) { rule.runOnUiThread { owner.registry.currentState = s }; rule.waitForIdle() }

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        Store.init(app)
        PerfLog.init(app)
        owner.registry.currentState = Lifecycle.State.RESUMED
        rule.mainClock.autoAdvance = false
    }

    @After fun tearDown() = PerfLog.setOverlay(false)

    @Test fun theFpsCounterDoesNotLookWhileNobodySeesIt() {
        PerfLog.setOverlay(true)
        var reads = 0
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { LToTSTheme { PerfOverlay(Modifier) { reads++; 60 to 120 } } }
        }
        rule.mainClock.advanceTimeBy(3_000)
        assertTrue("twice a second: $reads", reads in 5..8)
        state(Lifecycle.State.CREATED) // home, or the screen off
        rule.mainClock.advanceTimeBy(100)
        val at = reads
        rule.mainClock.advanceTimeBy(60_000)
        assertEquals("not once in a minute", at, reads)
        state(Lifecycle.State.RESUMED)
        rule.mainClock.advanceTimeBy(1_200)
        assertTrue("and carries on", reads > at)
        rule.onNodeWithText("60 / 120 fps").assertExists()
    }

    @Test fun theSeekBarGlidesWithoutBeingRebuilt() {
        val dur = 200_000L
        val start = 60_100L
        var composed = 0
        var reads = 0
        var gliding by mutableStateOf(true)
        val polled = mutableLongStateOf(start)
        var t0 = 0L
        fun now() = start + (rule.mainClock.currentTime - t0)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LToTSTheme {
                    Column(Modifier.fillMaxWidth()) {
                        GlidingSeekBar(gliding, dur, { polled.longValue }, { reads++; now() }, {}, onComposed = { composed++ })
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(500)
        t0 = rule.mainClock.currentTime
        rule.waitForIdle()

        // 800 ms within the same second: it moves, and nothing is composed again.
        val built = composed
        val from = reads
        fun picture() = rule.onRoot().captureToImage().asAndroidBitmap()
        val before = picture()
        rule.mainClock.advanceTimeBy(800)
        polled.longValue = now()
        Snapshot.sendApplyNotifications() // (as it does by itself on the main thread)
        rule.mainClock.advanceTimeBy(50)
        assertEquals("no rebuilding", built, composed)
        assertTrue("far fewer steps than frames: ${reads - from}", reads - from in 4..20)
        assertFalse("yet it moved", before.sameAs(picture()))

        // The next second: the time under it changes, once.
        rule.mainClock.advanceTimeBy(300)
        polled.longValue = 61_500
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText("1:01").assertExists()
        assertEquals(built + 1, composed)

        // Paused, and out of sight: it doesn't even look.
        fun glide(on: Boolean) { gliding = on; repeat(3) { rule.waitForIdle(); rule.mainClock.advanceTimeBy(100) } }
        glide(false)
        var at = reads
        rule.mainClock.advanceTimeBy(5_000)
        assertEquals(at, reads)
        glide(true)
        assertTrue(reads > at)
        state(Lifecycle.State.CREATED)
        rule.mainClock.advanceTimeBy(100)
        at = reads
        rule.mainClock.advanceTimeBy(5_000)
        assertEquals(at, reads)
    }

    /** Moved while it's drawn, the bar and its glass thumb look exactly as if the slider's value were there. */
    @Test fun aGlidingSliderLooksLikeAnyOther() {
        var value by mutableStateOf(0.37f)
        var shown by mutableStateOf<Float?>(null)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LToTSTheme { com.ltots.app.ui.components.LSlider(value, {}, Modifier.fillMaxWidth(), shown = { shown }) }
            }
        }
        fun picture(): android.graphics.Bitmap {
            repeat(3) { rule.waitForIdle(); rule.mainClock.advanceTimeBy(200) }
            return rule.onRoot().captureToImage().asAndroidBitmap()
        }
        val there = picture()
        value = 0.30f
        assertFalse(there.sameAs(picture()))
        shown = 0.37f
        assertTrue(there.sameAs(picture()))
    }

    @Test fun seekBarSteps() {
        assertEquals("4 minutes over 1000 pixels", 120L, glideStepMs(240_000, 2000))
        assertEquals("a dozen a second at most, however short the song", 83L, glideStepMs(1_000, 2000))
        assertTrue(1000 / glideStepMs(20_000, 2000) <= 12)
        assertEquals(250L, glideStepMs(3_600_000, 2000))
        assertEquals("nothing new to draw, nothing changes", glideFraction(60_000, 240_000, 2000), glideFraction(60_100, 240_000, 2000), 0f)
        assertEquals(0.25f, glideFraction(60_000, 240_000, 2000), 1e-6f)
        assertEquals(1f, glideFraction(250_000, 240_000, 2000), 0f)
    }

    /** Every flow the screen shows is let go of while it can't be seen (collectAsState never lets go). */
    @Test fun noFlowIsCollectedOffScreen() {
        val root = listOf(File("src/main/java/com/ltots/app"), File("app/src/main/java/com/ltots/app")).first { it.isDirectory }
        val files = File(root, "ui").walkTopDown().filter { it.extension == "kt" }.toList() + File(root, "MainActivity.kt")
        assertTrue(files.size > 30)
        val stray = files.filter { Regex("""\bcollectAsState\b""").containsMatchIn(it.readText()) }
        assertTrue("collectAsState in ${stray.map { it.name }}: use collectAsStateWithLifecycle", stray.isEmpty())
        assertTrue("PerfOverlay polls only on screen", "WhileOnScreen" in File(root, "ui/PerfOverlay.kt").readText())
        val main = File(root, "MainActivity.kt").readText()
        assertTrue("AppVisibility.set(true)" in main && "AppVisibility.set(false)" in main)
    }
}

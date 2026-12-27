package com.ltots.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.ltots.app.data.Store
import com.ltots.app.ui.screens.PerformanceCard
import com.ltots.app.ui.theme.LToTSTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Profile › Performance: counted frames show up per area, and the FPS counter switches on. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class PerformanceUiTest {
    @get:Rule val rule = createComposeRule()

    private val f = 8_333_333L
    private val switchMs = PerfRecorder.SWITCH_NS / 1_000_000 + 100

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        Store.init(app)
        PerfLog.init(app)
        PerfLog.clear()
        PerfLog.setEnabled(true) // off by default
        PerfLog.smoothness("Full")
        // Frames as the frame-timing thread hands them over: a switch to Library with a hitch,
        // scrolling Library, then a switch to Playing.
        PerfLog.enter("Library")
        repeat(40) { PerfLog.frame(f / 2, f) }
        PerfLog.frame(f * 6, f)
        Thread.sleep(switchMs)
        PerfLog.scrolled()
        repeat(60) { PerfLog.frame(f / 2, f) }
        repeat(3) { PerfLog.frame(f * 4, f) }
        PerfLog.enter("Playing")
        repeat(30) { PerfLog.frame(f / 2, f) }
        Thread.sleep(switchMs)
        PerfLog.frame(f / 2, f)
        PerfLog.flush()
    }

    @Test fun cardListsAreasAndCounterSwitchesOn() {
        val log = PerfLog.shareText()
        assertTrue(log, log.contains("Home → Library"))
        assertTrue(log, log.contains("Library · scrolling"))
        assertTrue(log, log.contains("Library → Playing"))

        rule.setContent {
            LToTSTheme {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) { PerformanceCard() }
                    PerfOverlay(Modifier.align(Alignment.TopCenter))
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Home → Library").assertExists()
        rule.onNodeWithText("Library · scrolling").assertExists()
        captureScreenRoboImage("build/ui-shots/60_performance_card.png")

        assertFalse(PerfLog.overlay.value)
        rule.onNodeWithText("FPS counter on screen").performClick()
        rule.waitForIdle()
        assertTrue(PerfLog.overlay.value)
        rule.onNodeWithText("idle").assertExists()
        PerfLog.setOverlay(false)
    }
}

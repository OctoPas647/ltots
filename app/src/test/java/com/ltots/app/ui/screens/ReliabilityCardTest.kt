package com.ltots.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.ltots.app.crash.ExitScanner
import com.ltots.app.ui.theme.LToTSTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild

/** The battery-settings steps: at the top of Profile only after the phone stopped the music, always under Crash reports. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class ReliabilityCardTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun show() = rule.setContent {
        LToTSTheme { Column(Modifier.background(Color.Black).padding(14.dp)) { ReliabilitySuggestion(); ReliabilityRow() } }
    }

    @Test fun notSuggestedWithoutAReason() {
        show()
        rule.onNodeWithText("The phone stopped your music", ignoreCase = true).assertDoesNotExist()
        // Always there to look up, folded away.
        rule.onNodeWithText("Background playback reliability").assertIsDisplayed()
        rule.onNodeWithText("Open settings").assertDoesNotExist()
        rule.onNodeWithText("Background playback reliability").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Open settings").assertExists()
        rule.onNodeWithText("Dismiss").assertDoesNotExist()
    }

    @Test fun suggestedAfterItHappenedUntilDismissed() {
        ShadowBuild.setManufacturer("Xiaomi")
        ShadowBuild.setBrand("Xiaomi")
        ExitScanner.notePlaybackKill(ctx, 1_000)
        show()
        rule.onNodeWithText("The phone stopped your music", ignoreCase = true).assertIsDisplayed()
        rule.onNodeWithText("Turn on Autostart (Background autostart).").assertIsDisplayed()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/ui-shots/41_reliability.png")
        assertTrue(ExitScanner.suggestReliability(ctx))
        rule.onNodeWithText("Dismiss").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("The phone stopped your music", ignoreCase = true).assertDoesNotExist()
        assertFalse(ExitScanner.suggestReliability(ctx))
    }
}

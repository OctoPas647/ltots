package com.ltots.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.ltots.app.data.KnobGlass
import com.ltots.app.data.Store
import com.ltots.app.ui.theme.LToTSTheme
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.ThemeState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The new switches, sliders and tick boxes: pictures for review, and the switch's tap and drag. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class ControlsShotTest {
    @get:Rule val rule = createComposeRule()

    @Before fun setUp() {
        Store.init(ApplicationProvider.getApplicationContext())
        ThemeState.update { ThemeState.amoled }
    }

    private fun gallery() {
        rule.setContent {
            LToTSTheme {
                val pal = LocalPalette.current
                Column(Modifier.fillMaxSize().background(Color.Black).padding(16.dp)) {
                    var a by remember { mutableStateOf(false) }
                    var b by remember { mutableStateOf(true) }
                    SwitchRow("Pre-render while in other apps", a, { a = it }, sub = "Off")
                    SwitchRow("Sleep timer in notification", b, { b = it }, sub = "On", modifier = Modifier.testTag("on"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Held", color = pal.text, modifier = Modifier.weight(1f))
                        LSwitch(true, {}, Modifier.testTag("held"))
                    }
                    SwitchRow("Grayed out", true, {}, enabled = false)
                    Spacer(Modifier.height(12.dp))
                    var bass by remember { mutableStateOf(4f) }
                    LabeledSlider("Bass boost", bass, { bass = it }, -12f..12f, "+4.0 dB", onReset = {}, isDefault = false)
                    LabeledSlider("Pitch", 3f, {}, -12f..12f, "+3 st", steps = 23, modifier = Modifier.testTag("pitch"))
                    LabeledSlider("Speed (tape mode on)", 1f, {}, 0.5f..2f, "1.00×", enabled = false)
                    Text("Hue", color = pal.textDim)
                    StripSlider(262f, {}, {}, 0f..360f, Modifier.fillMaxWidth()) { layer ->
                        androidx.compose.foundation.layout.Box(
                            Modifier.fillMaxWidth().height(26.dp).then(layer)
                                .background(Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }), androidx.compose.foundation.shape.RoundedCornerShape(13.dp))
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        com.ltots.app.ui.glass.GlassCircleButton({}, Modifier.size(56.dp).testTag("glassBtn")) {
                            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Favorite, null, tint = pal.text)
                        }
                        Spacer(Modifier.width(12.dp))
                        var c by remember { mutableStateOf(true) }
                        LCheckbox(c, { c = it })
                        LCheckbox(false, {})
                        Text("Tick boxes", color = pal.text)
                        Spacer(Modifier.width(12.dp))
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1500)
        rule.waitForIdle()
    }

    @Test fun glassControls() {
        gallery()
        // A finger on one switch and one slider, to see the glass swell.
        rule.onNodeWithTag("held").performTouchInput { down(center) }
        rule.onNodeWithTag("pitch").performTouchInput { down(1, center) }
        rule.onNodeWithTag("glassBtn").performTouchInput { down(2, center + androidx.compose.ui.geometry.Offset(-width * 0.2f, -height * 0.2f)) }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        captureScreenRoboImage("build/ui-shots/70_controls_glass.png")
    }

    @Test fun plainKnobsAndOutlines() {
        ThemeState.update { it.copy(knobGlass = KnobGlass.PLAIN, sliderOutlines = true) }
        gallery()
        captureScreenRoboImage("build/ui-shots/71_controls_plain_outlines.png")
    }

    @Test fun switchTapsAndDrags() {
        var on by mutableStateOf(false)
        rule.setContent { LToTSTheme { LSwitch(on, { on = it }, Modifier.testTag("s")) } }
        rule.onNodeWithTag("s").assertIsOff()
        rule.onNodeWithTag("s").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("s").assertIsOn()
        // Drag the knob back past halfway: off when the finger lifts.
        rule.onNodeWithTag("s").performTouchInput { swipeLeft(startX = width - 2f, endX = 2f, durationMillis = 300) }
        rule.waitForIdle()
        assertEquals(false, on)
        // A short drag that doesn't reach halfway leaves it as it was.
        rule.onNodeWithTag("s").performTouchInput { swipeRight(startX = 2f, endX = width * 0.3f, durationMillis = 300) }
        rule.waitForIdle()
        assertEquals(false, on)
        val switches = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).fetchSemanticsNodes()
        assertEquals(1, switches.size)
    }
}

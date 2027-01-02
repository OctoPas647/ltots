package com.ltots.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.ltots.app.MainActivity
import com.ltots.app.playback.PlaybackService
import com.ltots.app.playback.PlayerConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings: a held tile goes straight to its setting, and the title at the top stays, with the way back, and follows the section. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class SettingsNavTest {
    private val setup = object : ExternalResource() {
        var svc: org.robolectric.android.controller.ServiceController<PlaybackService>? = null
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val ctl = Robolectric.buildService(PlaybackService::class.java).create(); svc = ctl
            shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), ctl.get().onBind(Intent(MediaSessionService.SERVICE_INTERFACE)))
        }
        override fun after() { PlayerConnection.disconnect(); svc?.destroy() }
    }
    val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(setup).around(rule)

    private fun idle(ms: Long = 600) {
        rule.mainClock.advanceTimeBy(ms); rule.waitForIdle()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(100); rule.waitForIdle()
    }
    private fun title() = rule.onNodeWithTag("page title", useUnmergedTree = true).fetchSemanticsNode().children.flatMap { n -> texts(n) }.last()
    private fun texts(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } + n.children.flatMap(::texts)
    private fun top(text: String) = rule.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private val dp get() = 3f

    private fun hold(tile: String) {
        rule.openPlace("Settings") { idle(it) }
        if (rule.onAllNodes(hasContentDescription("Back to Settings")).fetchSemanticsNodes().isNotEmpty()) { rule.onNodeWithContentDescription("Back to Settings").performClick(); idle(1200) }
        rule.onNode(hasText(tile) and hasClickAction()).performTouchInput { longClick() }
        idle(900)
    }

    @Test fun everySectionGetsItsTurn() {
        // Five sections on a page that scrolls 1000 px; the last two never come up to the line.
        val at = listOf("A" to 300f, "B" to 700f, "C" to 1000f, "D" to 1400f, "E" to 1700f)
        val seen = (0..1000 step 20).map { s -> com.ltots.app.ui.components.sectionAt(at.map { it.first to it.second - s }, 100f, 1000f - s, 1000f)?.first }
        assertEquals(listOf(null, "A", "B", "C", "D", "E"), seen.distinct())
        assertEquals("E", seen.last())
    }

    @Test fun aHeldTileGoesToItsVerySetting() {
        rule.mainClock.autoAdvance = false
        idle()
        for ((tile, setting, section) in listOf(
            Triple("Rest", "Rest when untouched for", "Screen on"), Triple("Sleep timer", "SLEEP TIMER", "Sleep timer"),
            Triple("Fade songs", "Fade into the next song", "Between songs"), Triple("Cover light", "Gradient flow", "Beat & light"),
            Triple("Visualizer", "Refresh rate", "Visualizer style"), Triple("Beat", "Move with the beat", "Beat & light"),
            Triple("Playing page", "PLAYING PAGE", "Playing page"), Triple("Swipe pages", "Swipe between pages", "Pages"),
        )) {
            hold(tile)
            rule.onNode(hasText(setting), useUnmergedTree = true).assertIsDisplayed()
            assertTrue("$tile: $setting is near the top (${top(setting) / dp} dp)", top(setting) / dp in 50f..330f)
            if (tile == "Rest") rule.onRoot().captureRoboImage("build/ui-shots/60_settings_held_rest.png")
            println("HELD $tile -> ${title()} at ${top(setting) / dp}")
            assertEquals(tile, section, title())
        }
        // The equalizer's own page.
        hold("Equalizer")
        rule.onNodeWithContentDescription("EQ profiles").assertIsDisplayed()
    }

    @Test fun theTitleFollowsTheSection() {
        rule.mainClock.autoAdvance = false
        idle()
        rule.openPlace("Battery") { idle(it) }
        assertEquals("Battery", title())
        val bar = rule.onNodeWithContentDescription("Back to Settings").fetchSemanticsNode().boundsInRoot
        val seen = LinkedHashSet<String>()
        fun by(px: Float) { rule.onAllNodes(androidx.compose.ui.test.hasScrollAction() and androidx.compose.ui.test.hasAnyDescendant(hasText("SCREEN OFF"))).let { all -> all[all.fetchSemanticsNodes().size - 1] }.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, px) }; idle(700) }
        repeat(40) { by(300f); seen += title() }
        println("TITLES $seen")
        assertEquals(listOf("Playing", "Screen off", "Screen on", "Motion", "Smoothness"), seen.filter { it != "Battery" })
        assertEquals("the way back hasn't moved", bar, rule.onNodeWithContentDescription("Back to Settings").fetchSemanticsNode().boundsInRoot)
        rule.onRoot().captureRoboImage("build/ui-shots/61_settings_title_end.png")
        repeat(6) { by(-3000f) }
        assertEquals("Battery", title())
        rule.onNodeWithContentDescription("Back to Settings").performClick(); idle(1200)
        rule.onNodeWithText("Tap to switch, hold to go to its setting").assertIsDisplayed()
    }
}

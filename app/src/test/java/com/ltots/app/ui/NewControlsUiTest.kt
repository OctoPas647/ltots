package com.ltots.app.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.ltots.app.MainActivity
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqMath
import com.ltots.app.audio.EqTone
import com.ltots.app.data.LocalLibrary
import com.ltots.app.data.Store
import com.ltots.app.data.Track
import com.ltots.app.playback.PlaybackService
import com.ltots.app.playback.PlayerConnection
import com.ltots.app.ui.theme.ThemeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The full-page library, the EQ's reset and profiles, and the Look tab's profiles and gray-outs. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class NewControlsUiTest {
    private val setup = object : ExternalResource() {
        var svc: org.robolectric.android.controller.ServiceController<PlaybackService>? = null
        override fun before() {
            com.ltots.app.lyrics.Lyrics.api = com.ltots.app.lyrics.LrcLib("http://127.0.0.1:9/api")
            val app = ApplicationProvider.getApplicationContext<Application>()
            val ctl = Robolectric.buildService(PlaybackService::class.java).create()
            svc = ctl
            val binder = ctl.get().onBind(Intent(MediaSessionService.SERVICE_INTERFACE))
            shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), binder)
            // A library of songs, as if read from the phone.
            shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            val songs = (1..30).map { i ->
                Track(i.toLong(), Uri.parse("content://media/external/audio/media/$i"), "Song number $i", "Artist ${(i % 4) + 1}",
                    "Album ${(i % 3) + 1}", (i % 3).toLong(), 180_000L + i * 1000, 44100, 16, "audio/flac")
            }
            fun set(name: String, v: Any?) = LocalLibrary::class.java.getDeclaredField(name).apply { isAccessible = true }.set(LocalLibrary, v)
            set("cache", songs); set("stale", false)
        }

        override fun after() {
            PlayerConnection.disconnect()
            svc?.destroy()
        }
    }

    val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(setup).around(rule)

    private fun shot(name: String) {
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/ui-shots/$name.png")
    }

    /** The whole screen, pop-up menus included. */
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    private fun screen(name: String) {
        rule.waitForIdle()
        com.github.takahirom.roborazzi.captureScreenRoboImage("build/ui-shots/$name.png")
    }

    private fun idle(ms: Long = 600) {
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
    }

    /** Opens a tab, or the EQ / Look, which now live inside the Playing and Profile tabs. */
    private fun tab(label: String) = rule.openPlace(label) { idle(it) }

    /** Taps profile [name] in the open EQ profiles menu (the preset of the same name stays put). */
    private fun loadProfile(name: String) {
        rule.onNode(hasText(name) and hasText("Saved · tap to load")).performSemanticsAction(SemanticsActions.OnClick)
        idle(500)
    }

    /** On the Look page: scrolled to where [what] is. */
    private fun look(what: androidx.compose.ui.test.SemanticsMatcher) = rule.lookFor(what) { idle(it) }

    private fun click(text: String) {
        if (rule.onAllNodesWithTag("look page").fetchSemanticsNodes().isNotEmpty()) look(hasText(text))
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        idle(500)
    }

    @Test fun newControls() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("Library")

        // 1. Library: no box around the songs; the list runs down the whole page.
        rule.onNodeWithText("Song number 1").assertIsDisplayed()
        val rootH = rule.onRoot().fetchSemanticsNode().size.height
        val shown = (1..30).filter { i ->
            rule.onAllNodesWithText("Song number $i").fetchSemanticsNodes().isNotEmpty()
        }
        shot("10_library_full_page")
        // Down to the very end: the search stays where it is, and the last song is there.
        fun searchTop() = rule.onNodeWithText("Search 30 songs").fetchSemanticsNode().boundsInRoot.top
        val search = searchTop()
        repeat(4) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.2f, durationMillis = 120) }; idle() }
        rule.onNodeWithText("Song number 9").assertIsDisplayed()
        rule.onNodeWithText("Search 30 songs").assertIsDisplayed()
        org.junit.Assert.assertEquals(search, searchTop(), 0.5f)
        // How they're sorted went away on the way down…
        fun sorts() = rule.onAllNodes(hasText("Genre") and hasClickAction()).fetchSemanticsNodes().filter { it.boundsInRoot.height > 0f && it.layoutInfo.isPlaced }.size
        assertEquals("the sort buttons are gone while scrolling down", 0, sorts())
        shot("10a_library_end")
        // …and is back with the first scroll up, in the middle of the list, right under the search.
        rule.onRoot().performTouchInput { swipeDown(startY = height * 0.4f, endY = height * 0.62f, durationMillis = 200) }; idle()
        assertEquals("back on the way up", 1, sorts())
        assertTrue(rule.onAllNodesWithText("Song number 1").fetchSemanticsNodes().isEmpty() || rule.onNodeWithText("Song number 1").fetchSemanticsNode().boundsInRoot.top < search)
        assertTrue(rule.onNode(hasText("Genre") and hasClickAction()).fetchSemanticsNode().boundsInRoot.top > search)
        shot("10b_library_sorts_back")
        repeat(5) { rule.onRoot().performTouchInput { swipeDown(startY = height * 0.4f, endY = height * 0.8f, durationMillis = 120) }; idle() }
        println("LIBRARY rootH=$rootH shown=${shown.size}")

        // 2. EQ: reset and profiles, top right.
        tab("EQ")
        val rootW = rule.onRoot().fetchSemanticsNode().size.width
        val reset = rule.onNodeWithContentDescription("Reset EQ: every gain back to 0 dB").fetchSemanticsNode().boundsInRoot
        val profiles = rule.onNodeWithContentDescription("EQ profiles").fetchSemanticsNode().boundsInRoot
        val undo = rule.onNodeWithContentDescription("Undo the last EQ change").fetchSemanticsNode().boundsInRoot
        assertTrue("reset is in the top-right corner: $reset of $rootW", reset.right > rootW * 0.88f && reset.top < 400f)
        assertTrue("undo is just left of reset: $undo vs $reset", undo.right <= reset.left && undo.right > reset.left - 80f)
        assertTrue("profiles is just left of undo: $profiles vs $undo", profiles.right <= undo.left && profiles.right > undo.left - 80f)

        click("Genres"); click("Rock")
        val rock = Store.builtInPresets.first { it.name == "Rock" }.eq
        assertTrue(EqTone.sameShape(AudioEngine.effectiveEq.value, rock))

        // Save Rock as a new profile: Custom 1 (the "+" row at the bottom of the menu).
        rule.onNodeWithContentDescription("EQ profiles").performClick(); idle()
        screen("11_eq_profiles_menu")
        click("Save as new profile")
        rule.onNodeWithText("Custom 1").assertExists()
        rule.onNodeWithText("In use").assertExists()
        // Save the same EQ as another profile: still only one profile is in use (the last one).
        click("Save as new profile")
        rule.onNodeWithText("Custom 2").assertExists()
        assertEquals("only one EQ profile in use", 1, rule.onAllNodesWithText("In use").fetchSemanticsNodes().size)
        screen("11a_eq_profile_saved")
        // Every profile in the menu can be renamed and deleted. (The rename box itself is tested on
        // its own in ProfileDialogsTest: dialogs don't settle inside the whole app under the test runner.)
        rule.onNodeWithContentDescription("Rename Custom 1").assertExists()
        rule.onNodeWithContentDescription("Delete Custom 2").assertExists()
        com.ltots.app.data.EqProfiles.rename(0, "Rock"); idle()
        loadProfile("Rock") // a saved one loads and closes the menu

        // Reset: every gain back to 0 dB.
        rule.onNodeWithContentDescription("Reset EQ: every gain back to 0 dB").performClick(); idle()
        assertTrue("reset flattens the EQ", EqMath.isNeutral(AudioEngine.effectiveEq.value) || AudioEngine.effectiveEq.value.bands.all { !it.type.usesGain || it.gainDb == 0f })
        shot("12_eq_after_reset")

        // Load the Rock profile again: Rock is back.
        rule.onNodeWithContentDescription("EQ profiles").performClick(); idle()
        loadProfile("Rock")
        assertTrue("profile loads", EqTone.sameShape(AudioEngine.effectiveEq.value, rock))

        // Undo: the last change was loading the Rock profile, so one undo returns to the reset EQ.
        rule.onNodeWithContentDescription("Undo the last EQ change").performClick(); idle()
        assertTrue("undo goes back one step", !EqTone.sameShape(AudioEngine.effectiveEq.value, rock))

        // 3. Look: AMOLED grays out Glow (no background to colour); Blur and Refraction stay on:
        // they shape the bars at the bottom.
        tab("Look")
        look(hasText("AMOLED")); rule.onNodeWithText("AMOLED").performClick(); idle(1000)
        assertTrue(ThemeState.config.value.pureBlack)
        look(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.blurDp, 0f..60f))); rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.blurDp, 0f..60f))).assertIsEnabled()
        look(hasText("Glow")); rule.onNodeWithText("Glow").assertIsNotEnabled()
        rule.onAllNodesWithText("Prism edges").fetchSemanticsNodes().let { assertTrue("Prism edges removed", it.isEmpty()) }
        shot("13_look_amoled_grayed")

        // Look profiles, top right: Custom 1 is in use; a new one starts as a copy of this look.
        click("Custom 1")
        screen("14_look_profiles_menu")
        click("New look profile"); idle(1500)
        assertEquals(1, ThemeState.activeProfile.value)
        assertEquals("Custom 2", ThemeState.profiles.value[1].name)
        assertTrue(ThemeState.config.value.pureBlack)

        // Make Custom 2 Aurora with cover colours off: the glow is in use and can be changed.
        look(hasText("Aurora")); rule.onNodeWithText("Aurora").performClick(); idle(1000)
        assertTrue(!ThemeState.config.value.pureBlack)
        assertTrue("cover colours belong to AMOLED Cover only", !ThemeState.config.value.dynamicColors)
        rule.onAllNodesWithText("Colours from the song's cover").fetchSemanticsNodes().let { assertTrue("cover switch removed", it.isEmpty()) }
        look(hasText("Glow")); rule.onNodeWithText("Glow").assertIsEnabled()
        look(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.blurDp, 0f..60f))); rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.blurDp, 0f..60f))).assertIsEnabled()
        shot("15_look_aurora_glow")
        val aurora = ThemeState.config.value

        // Back to Custom 1: the AMOLED look returns; Custom 2 kept Aurora.
        click("Custom 2")
        click("Custom 1"); idle(1500)
        assertEquals(0, ThemeState.activeProfile.value)
        assertTrue(ThemeState.config.value.pureBlack)
        click("Custom 1")
        click("Custom 2"); idle(1500)
        assertEquals(aurora, ThemeState.config.value)
    }

    /**
     * Animations grays out where it can't work, the top & bottom visualizer, Smoothness, the
     * default look, and the preamp's reset button.
     */
    @Config(qualifiers = "w411dp-h2300dp-xxhdpi")
    @Test fun lookAndPreampAdditions() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("Look")
        val moving = hasText("Animations") and hasClickAction()
        fun speed() = hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.animationSpeed, 0.1f..3f))
        look(hasText("AMOLED Cover")); rule.onNodeWithText("AMOLED Cover").performClick(); idle(1000)
        look(moving); rule.onNode(moving).assertIsNotEnabled()
        look(speed()); rule.onNode(speed()).assertIsNotEnabled()
        look(hasText("AMOLED")); rule.onNodeWithText("AMOLED").performClick(); idle(1000)
        look(moving); rule.onNode(moving).assertIsNotEnabled()
        look(hasText("Aurora")); rule.onNodeWithText("Aurora").performClick(); idle(1000)
        look(moving); rule.onNode(moving).assertIsEnabled()
        look(speed()); rule.onNode(speed()).assertIsEnabled()
        assertTrue(ThemeState.config.value.animateBackground)

        click("Behind the cover")
        click("Top & bottom, mirrored")
        assertEquals(com.ltots.app.data.BehindLayout.BOTH_MIRRORED, ThemeState.config.value.behindLayout)
        click("Top & bottom, not mirrored")
        assertEquals(com.ltots.app.data.BehindLayout.BOTH, ThemeState.config.value.behindLayout)

        // Smoothness is on Settings › Battery.
        tab("Battery")
        click("Light")
        assertEquals(com.ltots.app.data.EffectsMode.LIGHT, ThemeState.config.value.effects)
        tab("Look")
        look(moving); rule.onNode(moving).assertIsEnabled() // still moves on Light, at up to 30 fps (said under it)
        look(hasText("The colours behind the glass drift around. Smoothness: Light moves them at up to 30 fps.")); rule.onNodeWithText("The colours behind the glass drift around. Smoothness: Light moves them at up to 30 fps.").assertExists()
        shot("18_look_smoothness_light")
        tab("Battery")
        click("Automatic")
        assertEquals(com.ltots.app.data.EffectsMode.AUTO, ThemeState.config.value.effects)
        tab("Look")

        // Freeze when music stops, and Gradient flow: two switches in the Visualizer card.
        click("Freeze when music stops")
        assertTrue(ThemeState.config.value.freezeVisualizer)
        click("Around the cover")
        click("Gradient flow")
        assertTrue(ThemeState.config.value.gradientFlow)
        shot("21_look_freeze_gradient_flow")

        // Move with the beat, and its strength.
        click("Move with the beat")
        assertTrue(ThemeState.config.value.coverBeat)
        look(hasText("Beat strength")); rule.onNodeWithText("Beat strength").assertExists()
        // Cover opacity with bars: only with the visualizer behind the cover.
        ThemeState.update { it.copy(coverOpacity = 0.73f) }; idle() // a value no other slider has
        val withBars = androidx.compose.ui.test.hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.coverOpacity, 0f..1f))
        look(withBars); rule.onNode(withBars).assertIsNotEnabled()
        click("Behind the cover")
        look(withBars); rule.onNode(withBars).assertIsEnabled()
        ThemeState.update { it.copy(coverBarsOpacity = 0.4f) }; idle()
        shot("22_look_beat_cover_bars")

        // Reset, top right: asks first, then everything is back to the default look.
        ThemeState.update { it.copy(analyzerBands = 160, artworkBackground = true) }; idle()
        look(androidx.compose.ui.test.hasContentDescription("Reset the look to default")); rule.onNodeWithContentDescription("Reset the look to default").performClick(); idle()
        shot("20_look_reset_dialog")
        rule.onNodeWithText("Reset Custom 1").performSemanticsAction(SemanticsActions.OnClick); idle(500)
        assertEquals(com.ltots.app.data.Hsv(180f, 1f, 1f), ThemeState.config.value.accentHsv)
        assertTrue(ThemeState.config.value.pureBlack)
        assertEquals(96, ThemeState.config.value.analyzerBands)
        assertTrue(!ThemeState.config.value.artworkBackground)
        // The one at the bottom of the page opens the same question.
        click("Reset everything to default")
        rule.onNodeWithText("Reset the look?").assertExists()
        rule.onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick); idle(500)

        // EQ: the preamp's own reset, back to 0 dB in one tap.
        tab("EQ")
        AudioEngine.updateEq { it.copy(preampDb = -6f) }; idle()
        rule.onNodeWithContentDescription("Reset Preamp").assertIsEnabled()
        rule.onNodeWithContentDescription("Reset Preamp").performSemanticsAction(SemanticsActions.OnClick); idle()
        assertEquals(0f, AudioEngine.effectiveEq.value.preampDb, 0f)
        rule.onNodeWithContentDescription("Reset Preamp").assertIsNotEnabled()
        shot("19_eq_preamp_reset")
    }

    /** The background colours drift as soon as a theme with them is picked (no restart needed). */
    @Test fun movingColoursMoveTheFirstTime() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("Look")
        look(hasText("AMOLED")); rule.onNodeWithText("AMOLED").performClick(); idle(1000)
        look(hasText("Aurora")); rule.onNodeWithText("Aurora").performClick(); idle(1000)
        assertTrue(ThemeState.config.value.animateBackground)
        fun gutter(): IntArray {
            val img = rule.onRoot().captureToImage().asAndroidBitmap()
            // The thin strip at the left edge, outside the glass panels: the background itself.
            return IntArray(40) { i -> img.getPixel(6, img.height * (i + 5) / 50) }
        }
        fun grid(): IntArray {
            val img = rule.onRoot().captureToImage().asAndroidBitmap()
            // Across the page, under the glass panels too (they show the moving colours through).
            return IntArray(400) { i -> img.getPixel(img.width * (i % 20 + 1) / 22, img.height * (i / 20 + 1) / 22) }
        }
        val a = gutter(); val ga = grid()
        idle(4000)
        val b = gutter(); val gb = grid()
        val moved = a.indices.count { a[it] != b[it] }
        val movedUnder = ga.indices.count { ga[it] != gb[it] }
        println("MOVING: $moved of ${a.size} edge samples changed, $movedUnder of ${ga.size} across the page")
        assertTrue("the background moved: $moved", moved > a.size / 4)
        assertTrue("the colours move under the glass too: $movedUnder", movedUnder > ga.size / 4)
    }

    /** A tall screen, so the Glass card shows without scrolling (scrolling stalls under Robolectric). */
    @Config(qualifiers = "w411dp-h2300dp-xxhdpi")
    @Test fun glassCardOnAmoled() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("Look")
        look(hasText("AMOLED")); rule.onNodeWithText("AMOLED").performClick(); idle(1000)
        look(hasText("Frost / tint")); rule.onNodeWithText("Frost / tint").assertIsDisplayed()
        // Refraction works on AMOLED too: it bends the page under the bars at the bottom.
        look(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.refraction, 0f..1f))); rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(ThemeState.config.value.refraction, 0f..1f))).assertIsEnabled()
        shot("13b_look_glass_amoled")
    }

    /** Unrestricted EQ: off by default (the phone's EQ plays a simplified curve, shown on the graph), and on. */
    @Config(qualifiers = "w411dp-h2300dp-xxhdpi")
    @Test fun batteryEq() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("EQ")
        click("Genres"); click("Rock")
        tab("Battery")
        rule.onNodeWithText("Unrestricted EQ").assertExists()
        idle(1000)
        assertTrue(AudioEngine.settings.value.batteryEq)
        assertTrue("the phone's EQ is doing the work: ${AudioEngine.phoneEq.status.value}", AudioEngine.batteryEqActive.value)
        rule.onNodeWithText("Play a song to see whether it works on this phone.").assertExists()
        shot("16_profile_battery_eq")
        tab("EQ")
        rule.onNodeWithText("plays the dashed line", substring = true).assertExists()
        shot("17_eq_battery_curve")
        // Unrestricted: LToTS's own EQ, every band. It can be switched right here.
        click("Unrestricted EQ")
        idle(1000)
        assertTrue(!AudioEngine.settings.value.batteryEq)
        assertTrue(!AudioEngine.batteryEqActive.value)
        rule.onNodeWithText("Every band plays exactly as drawn", substring = true).assertExists()
        // And back, on the Profile tab.
        tab("Battery")
        click("Unrestricted EQ")
        idle(1000)
        assertTrue(AudioEngine.batteryEqActive.value)
    }

    /** Profile: screen-off EQ / pitch choices, pre-render, the sleep timer's settings and the battery card switch. */
    @Config(qualifiers = "w411dp-h3000dp-xxhdpi")
    @Test fun screenOffAndSleepSettings() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("Battery")
        rule.onNodeWithText("EQ with the screen off").performScrollTo()
        idle()
        screen("45_profile_screen_off")
        // Pick Off for the EQ (the first "Off" on the page is the EQ's).
        rule.onAllNodesWithText("Off")[0].performSemanticsAction(SemanticsActions.OnClick)
        idle(500)
        assertTrue(AudioEngine.settings.value.screenOffEq == com.ltots.app.data.ScreenOffEq.OFF)
        tab("Sound settings")
        click("Finish the song")
        assertTrue(AudioEngine.settings.value.sleepFinishSong)
        AudioEngine.updateSettings { com.ltots.app.data.AppSettings() }
    }

    /** Pitch can be tuned to the cent: fine slider, ±1 ct, and typing an exact value or A = 432 Hz. */
    @Config(qualifiers = "w411dp-h3000dp-xxhdpi")
    @Test fun finePitch() {
        rule.mainClock.autoAdvance = false
        idle()
        tab("Library")
        click("Song number 1") // a song in the player shows the pitch controls
        idle(1500)
        tab("Playing")
        // On a screen this tall the lyrics card is in view: they're looked for by themselves.
        for (i in 0 until 50) { if (rule.onAllNodesWithText("No internet", substring = true).fetchSemanticsNodes().isNotEmpty()) break; Thread.sleep(20); idle(50) }
        rule.onNodeWithText("No internet", substring = true).assertExists()
        AudioEngine.setPitch(0)
        idle()
        // Fine slider: 1-cent resolution, on top of the semitone.
        rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(0f, -50f..50f)))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(17f) }
        idle()
        assertEquals(17, AudioEngine.pitchCents.value)
        click("+1 ct"); click("+1 ct")
        assertEquals(19, AudioEngine.pitchCents.value)
        click("+1 st")
        assertEquals(119, AudioEngine.pitchCents.value)
        rule.onNodeWithText("+1 st 19 ct").assertExists()
        shot("18_fine_pitch")
        // Tapping the value opens the exact-pitch dialog (tested on its own in ExactPitchDialogTest:
        // dialogs don't settle inside the whole app under the test runner).
        AudioEngine.setPitch(0)
    }
}

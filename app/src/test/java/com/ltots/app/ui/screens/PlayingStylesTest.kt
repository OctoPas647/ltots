package com.ltots.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.Wave
import com.ltots.app.data.PlayingStyle
import com.ltots.app.data.Store
import com.ltots.app.data.ThemeConfig
import com.ltots.app.ui.PlayerUi
import com.ltots.app.ui.glass.AppBackground
import com.ltots.app.ui.theme.LToTSTheme
import com.ltots.app.ui.theme.ThemeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Playing page's styles (Look › Playing page): each shows everything, and its bar seeks. Pictures for review. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class PlayingStylesTest {
    @get:Rule val rule = createComposeRule()

    @Before fun setUp() {
        Store.init(ApplicationProvider.getApplicationContext())
        AudioEngine.init(ApplicationProvider.getApplicationContext())
    }

    private fun cover(): Bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        fun fill(color: Int, l: Float, t: Float, r: Float, bb: Float) = c.drawRect(l, t, r, bb, Paint().apply { this.color = color })
        fill(0xFF4B3A7A.toInt(), 0f, 0f, 300f, 300f); fill(0xFFD06A78.toInt(), 0f, 130f, 300f, 300f); fill(0xFFF6B56C.toInt(), 0f, 230f, 300f, 300f)
        c.drawCircle(180f, 150f, 50f, Paint().apply { color = 0xFFFFE3B0.toInt() })
    }

    private fun show(style: PlayingStyle): PlayerUi {
        rule.mainClock.autoAdvance = false
        ThemeState.update { ThemeConfig(playingStyle = style, gradientFlow = true, glowReachDown = 4f, pureBlack = true, visualizerFps = 0, spectrumAroundCover = false) }
        val player = PlayerUi().apply { hasMedia = true; title = "A Song"; artist = "Someone"; durationMs = 232_000; positionMs = 84_000; mediaId = "song:x" }
        val art = cover()
        rule.setContent {
            LToTSTheme {
                Box(Modifier.fillMaxSize()) {
                    AppBackground(art, Modifier.fillMaxSize())
                    NowPlayingScreen(player, art, onOpenEq = {}, onOpenSound = {}, active = true)
                }
            }
        }
        repeat(6) { Thread.sleep(40); rule.mainClock.advanceTimeBy(200); rule.waitForIdle() }
        rule.onRoot().captureRoboImage("build/ui-shots/50_playing_${style.name.lowercase()}.png")
        assertTrue(rule.onAllNodesWithText("A Song").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("1:24").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("3:52").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithContentDescription("Play/pause").assertIsDisplayed()
        return player
    }

    private fun seeks(player: PlayerUi) {
        val bar = rule.onNodeWithContentDescription("Position in the song")
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(116_000, player.positionMs)
        bar.performTouchInput { down(centerLeft); moveTo(percentOffset(0.1f, 0.5f)); moveTo(percentOffset(0.5f, 0.5f)); moveTo(percentOffset(0.75f, 0.5f)); up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals("dragged there", 174_000.0, player.positionMs.toDouble(), 2_000.0)
        // Up and down is the page's: the song stays.
        val at = player.positionMs
        bar.performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, -200f)); up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(at, player.positionMs)
        bar.performTouchInput { down(percentOffset(0.25f, 0.5f)); up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals("tapped", 58_000.0, player.positionMs.toDouble(), 2_000.0)
    }

    @Test fun classic() { show(PlayingStyle.CLASSIC) }
    @Test fun bold() = seeks(show(PlayingStyle.BOLD))
    @Test fun wave() = seeks(show(PlayingStyle.WAVE))
    @Test fun immersive() { show(PlayingStyle.IMMERSIVE) }

    @Test fun theBarsAreTheSongsShape() {
        val n = 5600
        val w = Wave(100, 56_000, ByteArray(n) { if (it < n / 2) -20 else -100 }, ByteArray(n) { if (it < n / 2) 20 else 100 })
        val b = waveBars(w)
        assertEquals(WAVE_BARS, b.size)
        assertEquals(0.2f, b.first(), 0.01f); assertEquals(1f, b.last(), 0.01f)
        assertTrue(waveBars(Wave(100, 0, ByteArray(0), ByteArray(0))).all { it == 0f })
    }

    /** Saved looks from before there were styles open as they were. */
    @Test fun olderLooksStayClassic() {
        assertEquals(PlayingStyle.CLASSIC, com.ltots.app.data.Json.theme(org.json.JSONObject()).playingStyle)
        val t = ThemeConfig(playingStyle = PlayingStyle.WAVE)
        assertEquals(t.playingStyle, com.ltots.app.data.Json.theme(com.ltots.app.data.Json.theme(t)).playingStyle)
    }
}

package com.ltots.app.ui

import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** "When I tap a song I want it to start immediately": a tap while the player is away was lost. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PlayerUiTest {
    @Suppress("UNCHECKED_CAST")
    private fun waiting(ui: PlayerUi) = PlayerUi::class.java.getDeclaredField("waiting").apply { isAccessible = true }.get(ui)

    @Test fun aTapWaitsForThePlayer() {
        val ui = PlayerUi()
        ui.playNow(MediaItem.Builder().setMediaId("a").build())
        val first = waiting(ui)
        assertTrue("remembered", first != null)
        assertTrue("and shown to be on its way", ui.loading)
        ui.playNow(MediaItem.Builder().setMediaId("b").build())
        assertTrue("only the last tap counts", waiting(ui) != null && waiting(ui) !== first)
        ui.play(emptyList(), 0)
        assertEquals("nothing to play changes nothing", true, waiting(ui) != null)
    }
}

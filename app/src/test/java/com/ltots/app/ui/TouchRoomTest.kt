package com.ltots.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A small button also takes the touches right beside it, and never those on its neighbour. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class TouchRoomTest {
    @get:Rule val rule = createComposeRule()

    @Test fun nearMissesCount() {
        val hits = ArrayList<String>()
        rule.setContent {
            CompositionLocalProvider(LocalViewConfiguration provides roomyTouch()) {
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.padding(start = 100.dp, top = 100.dp)) {
                        Box(Modifier.size(30.dp).clickable { hits += "a" })
                        Box(Modifier.padding(start = 6.dp).size(30.dp).clickable { hits += "b" })
                    }
                }
            }
        }
        fun tap(x: Int, y: Int) = rule.onRoot().performTouchInput { click(Offset(x * density, y * density)) }
        tap(115, 88) // 12 dp above a: 48 dp wouldn't have got there
        tap(89, 115) // 11 dp left of a
        tap(115, 84) // 16 dp above: nobody's
        tap(138, 115) // on b, near a
        tap(132, 115) // between them: the nearer one
        assertEquals(listOf("a", "a", "b", "a"), hits)
    }
}

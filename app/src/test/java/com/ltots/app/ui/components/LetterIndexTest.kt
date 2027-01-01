package com.ltots.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.ltots.app.data.Alphabet
import com.ltots.app.data.ScrollbarShow
import com.ltots.app.ui.theme.LToTSTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Library's letters: A to Z, #, then А to Я at the bottom, and a finger on one goes there. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LetterIndexTest {
    @get:Rule val rule = createComposeRule()

    private val names = Alphabet.sorted(
        ('A'..'Z').flatMap { c -> List(8) { "$c song $it" } } + List(4) { "$it songs" } + "АБВГДЕЖЗИКЛМНОПРСТУФХЦЧШЮЯ".flatMap { c -> List(6) { "$c песен $it" } },
    ) { it }

    @Test fun aFingerGoesToTheLetter() {
        lateinit var list: LazyListState
        val host = ScrollbarHost()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LToTSTheme {
                list = rememberLazyListState()
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    CompositionLocalProvider(LocalScrollbarHost provides host) {
                        RegisterScroll(list, index = remember { Alphabet.index(names) })
                        LazyColumn(Modifier.fillMaxSize(), state = list) { items(names) { Text(it, Modifier.height(56.dp).padding(16.dp), color = Color.White) } }
                    }
                    GlassScrollbar(host, ScrollbarShow.ALWAYS, Modifier.align(Alignment.TopEnd).padding(vertical = 120.dp))
                }
            }
        }
        fun pass() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(200); rule.waitForIdle() }
        pass()
        val letters = Alphabet.index(names)!!
        assertEquals("A", letters.letters.first()); assertEquals("#", letters.letters[26]); assertEquals("Я", letters.letters.last())
        fun y(l: String) = (letters.letters.indexOf(l) + 0.02f) / letters.letters.size
        val bar = rule.onNodeWithContentDescription("Letters to scroll to")
        bar.performTouchInput { down(percentOffset(0.5f, 0.01f)); moveTo(percentOffset(0.5f, 0.2f)); moveTo(percentOffset(0.5f, y("М"))) }
        pass()
        assertEquals("М", Alphabet.initial(names[list.firstVisibleItemIndex]))
        assertTrue(host.held)
        rule.onRoot().captureRoboImage("build/ui-shots/60_letters_held.png")
        bar.performTouchInput { moveTo(percentOffset(0.5f, y("T"))) }
        pass()
        assertEquals("T", Alphabet.initial(names[list.firstVisibleItemIndex]))
        bar.performTouchInput { moveTo(percentOffset(0.5f, 1f)); up() }
        pass()
        assertFalse(host.held)
        assertEquals("the very last song shows", names.lastIndex, list.layoutInfo.visibleItemsInfo.last().index)
    }

    @Test fun lettersMakeRoomForEachOther() {
        assertEquals(1, lettersShown(20, 36)); assertEquals(1, lettersShown(36, 36))
        assertEquals(2, lettersShown(54, 36)); assertEquals(3, lettersShown(80, 36)); assertEquals(5, lettersShown(5, 0))
        val l = listOf("A", "B", "C", "D", "#", "А", "Б", "В")
        assertEquals("each alphabet begins with its first letter", listOf("A", "C", "А", "В"), l.zip(lettersWritten(l, 2)).filter { it.second }.map { it.first })
        assertTrue(lettersWritten(l, 1).all { it }); assertEquals(2, lettersWritten(listOf("A", "B", "C"), 2).count { it })
    }
}

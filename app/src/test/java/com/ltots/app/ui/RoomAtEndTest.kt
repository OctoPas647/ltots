package com.ltots.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A list ends right above the bars, and they're never over its last item there. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class RoomAtEndTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var bars: BarCollapse
    private lateinit var list: LazyListState
    private val shown = mutableStateOf(true)

    /** [n] rows of 60 dp under bars of 158 dp, 126 compact. */
    private fun rows(n: Int) {
        rule.setContent {
            bars = rememberBarCollapse()
            CompositionLocalProvider(LocalBars provides bars, LocalBarsCover provides BarsCover(158.dp, 126.dp)) {
                Box(Modifier.fillMaxSize().nestedScroll(bars.connection)) {
                    if (shown.value) {
                        list = rememberLazyListState()
                        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = roomAtEnd(list))) {
                            items(n) { Box(Modifier.fillMaxWidth().height(60.dp)) }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    /** Empty space between the last row and the compact bars, in dp. */
    private fun gap(): Float = list.layoutInfo.let { l -> with(rule.density) { (l.viewportSize.height - l.visibleItemsInfo.last().let { it.offset + it.size }).toDp().value } } - 126f

    @Test fun aJumpToTheEndEndsRightAboveTheBars() {
        rows(60)
        assertEquals("full size at the top", 0f, bars.value, 0.01f)
        rule.runOnIdle { list.requestScrollToItem(59) }
        rule.waitForIdle()
        assertEquals(59, list.layoutInfo.visibleItemsInfo.last().index)
        assertEquals(4f, gap(), 0.5f)
        assertEquals("compact, or they'd cover it", 1f, bars.value, 0.01f)
        rule.runOnIdle { bars.expand() }
        rule.waitForIdle()
        assertEquals("they stay so", 1f, bars.value, 0.01f)
        rule.onRoot().performTouchInput { swipeDown() }
        rule.waitForIdle()
        assertEquals("and grow on the way up", 0f, bars.value, 0.01f)
    }

    @Test fun aListThatJustFitsIsntCovered() {
        // 13 rows are 780 dp: free of compact bars (789), under full ones (757). It can't be scrolled.
        rows(13)
        assertTrue(!list.canScrollForward && !list.canScrollBackward)
        assertEquals(1f, bars.value, 0.01f)
        rule.runOnIdle { shown.value = false }
        rule.waitForIdle()
        assertEquals("another page has them at full size again", 0f, bars.value, 0.01f)
    }

    @Test fun aShortListLeavesThemAlone() {
        rows(5)
        assertEquals(0f, bars.value, 0.01f)
    }
}

package com.ltots.app.ui

import androidx.compose.ui.unit.dp
import com.ltots.app.ui.components.initialOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopAreaTest {
    @Test fun squareScreenNoCameraSitsAtTheGap() {
        assertEquals(6f, TopArea().minTop(30.dp, 40.dp, 11.dp).value, 0.01f)
    }

    @Test fun roundedCornerPushesACornerElementDown() {
        val area = TopArea(cornerRadius = 60.dp)
        val near = area.minTop(4.dp, 40.dp, 11.dp).value
        val far = area.minTop(30.dp, 40.dp, 11.dp).value
        assertTrue("an element tucked in the corner must move down ($near)", near > 10f)
        assertTrue("further in from the edge needs less room ($far < $near)", far < near)
    }

    @Test fun punchHoleInTheMiddleLeavesTheLogoAtTheTop() {
        // Like the Xiaomi 17 Ultra: a small camera in the middle of a ~400 dp wide screen.
        val area = TopArea(cutoutLeft = 192.dp, cutoutRight = 212.dp, cutoutBottom = 34.dp, hasCutout = true, cornerRadius = 36.dp)
        val logo = area.minTop(30.dp, 40.dp, 11.dp).value
        assertTrue("logo stays up by the camera, not below it ($logo)", logo < 12f)
        val button = area.minTop(30.dp, 42.dp, 21.dp, fromRight = true, screenWidth = 404.dp).value
        assertTrue("the round button on the right stays up too ($button)", button < 12f)
    }

    @Test fun cameraRightAboveMovesTheElementBelowIt() {
        val area = TopArea(cutoutLeft = 20.dp, cutoutRight = 60.dp, cutoutBottom = 30.dp, hasCutout = true)
        assertEquals(34f, area.minTop(30.dp, 40.dp, 11.dp).value, 0.01f)
    }

    /** The camera from [left] to [right], its hole ending at [bottom], as Android says it: from the screen's edge down. */
    private fun cam(left: Int, right: Int, bottom: Int, corner: Int = 40) = TopArea(left.dp, right.dp, bottom.dp, hasCutout = true, cornerRadius = corner.dp)

    /** The four buttons, as [from, to] in dp: on the screen, off the camera, none too narrow. */
    private fun check(name: String, area: TopArea, screen: Int, counts: List<Int>, beside: Boolean): ButtonRow {
        val row = area.buttonRow(screen.dp, 42.dp)
        assertEquals(name, counts, row.parts.map { it.count })
        val each = row.parts.flatMap { p -> val w = (p.width.value - 6f * (p.count - 1)) / p.count; List(p.count) { i -> p.x.value + i * (w + 6f) to p.x.value + i * (w + 6f) + w } }
        assertEquals(name, 4, each.size)
        each.forEach { (a, b) ->
            assertTrue("$name: on the screen ($a..$b)", a >= 17.9f && b <= screen - 17.9f)
            assertTrue("$name: wide enough to hit (${b - a})", b - a >= 57.9f)
            if (beside) assertTrue("$name: clear of the camera ($a..$b)", b <= area.cutoutLeft.value - 9.9f || a >= area.cutoutRight.value + 9.9f)
        }
        if (beside) assertTrue("$name: level with the camera, not below it (${row.top})", row.top + 21.dp - area.cutoutMiddle < 9.dp)
        if (!beside && area.hasCutout) assertTrue("$name: below the camera", row.top >= area.cutoutBottom)
        // Inside the round corner: the button's own corner circle fits in the screen's.
        val r = area.cornerRadius.value; val h = 21f; val x = each.first().first + h; val y = row.top.value + h
        if (x < r && y < r) assertTrue("$name: in the corner", kotlin.math.hypot(r - x, r - y) <= r - h)
        return row
    }

    @Test fun buttonsGoRoundTheCameraOfEveryPhone() {
        // In the middle: two on each side, level with it.
        val x = check("Xiaomi 17 Ultra", cam(190, 210, 34, 46), 400, listOf(2, 2), true)
        assertEquals("level with the camera", cam(190, 210, 34).cutoutMiddle.value, x.top.value + 21f, 8f)
        check("Samsung S24/S25", cam(168, 192, 36, 30), 360, listOf(2, 2), true)
        check("Samsung S25 Ultra", cam(194, 218, 36, 12), 412, listOf(2, 2), true)
        check("Pixel 8/9", cam(192, 220, 46, 48), 412, listOf(2, 2), true)
        check("Pixel 9 Pro, wide pill", cam(180, 232, 46, 48), 412, listOf(2, 2), true)
        // In a corner: all four beside it.
        check("Android's own example, in the very corner", cam(0, 52, 52, 0), 411, listOf(4), true)
        check("OnePlus 9, top left", cam(20, 50, 44, 36), 412, listOf(4), true)
        check("Honor / Realme, double hole top left", cam(16, 74, 42, 34), 412, listOf(4), true)
        check("Samsung S10, top right", cam(312, 342, 40, 30), 360, listOf(4), true)
        check("Samsung S10+, pill top right", cam(316, 384, 40, 30), 412, listOf(4), true)
        // A notch, or hardly any room: all four below.
        check("iPhone-like notch", cam(110, 302, 32, 40), 412, listOf(4), false)
        check("Drop in the middle of a narrow phone", cam(140, 180, 30, 24), 320, listOf(4), false)
        check("Double hole on a narrow phone", cam(16, 92, 40, 30), 340, listOf(4), false)
        // None at all: right at the top, in the corners' curve.
        val none = check("No camera", TopArea(cornerRadius = 36.dp), 412, listOf(4), false)
        assertTrue("at the top (${none.top})", none.top.value < 12f)
        check("No camera, square screen", TopArea(), 360, listOf(4), false)
    }

    @Test fun sliderBubbleInitials() {
        assertEquals("A", initialOf("abba"))
        assertEquals("Ч", initialOf("  чалга"))
        assertEquals("#", initialOf("2 Unlimited"))
        assertEquals("&", initialOf(""))
        assertEquals("by what it starts with, symbols too", "&", initialOf("(Bonus) track"))
    }
}

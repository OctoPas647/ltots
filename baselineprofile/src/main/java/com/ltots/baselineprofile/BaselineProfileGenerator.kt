package com.ltots.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the code LToTS runs while it starts and is used: every tab, swiping between them,
 * scrolling the lists, the Look page and the Sound page. Run on an emulator by CI:
 * `./gradlew :baselineprofile:connectedBenchmarkAndroidTest
 *   -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=BaselineProfile`
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    private val pkg = "com.ltots.app.benchmark"
    private val tabs = listOf("LIBRARY", "PLAYER", "DOWNLOADS", "PROFILE", "HOME")

    @Test
    fun generate() = rule.collect(packageName = pkg) {
        // No permission questions in the way of the taps.
        for (p in listOf("POST_NOTIFICATIONS", "READ_MEDIA_AUDIO", "RECORD_AUDIO", "BLUETOOTH_CONNECT")) {
            device.executeShellCommand("pm grant $pkg android.permission.$p")
        }
        pressHome()
        startActivityAndWait()
        device.waitForIdle()

        repeat(2) {
            // Each tab from the bar, with a scroll down and back up where there's a list.
            for (t in tabs) {
                open(device, t)
                scroll(device)
            }
            // Swiping between the tabs.
            val w = device.displayWidth
            val h = device.displayHeight
            repeat(4) { device.swipe((w * 0.85).toInt(), h / 2, (w * 0.15).toInt(), h / 2, 25); device.waitForIdle() }
            repeat(4) { device.swipe((w * 0.15).toInt(), h / 2, (w * 0.85).toInt(), h / 2, 25); device.waitForIdle() }
        }

        // The Library's other lists, and the letters down its side.
        open(device, "LIBRARY")
        for (t in listOf("Albums", "Artists", "Mixes", "Songs")) { tap(device, t); scroll(device) }
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe(w - 20, h * 4 / 10, w - 20, h * 7 / 10, 60)
        device.waitForIdle()
        // Every page of the Settings. (A name that isn't there any more stops the recording: the tab was renamed once,
        // and for weeks none of this was in the profile.)
        for (p in listOf("Look", "Sound", "Battery", "Library & accounts", "Reports")) {
            open(device, "PROFILE")
            tap(device, p)
            repeat(2) { scroll(device) }
            device.findObject(By.desc("Back to Settings"))?.click()
            device.waitForIdle()
        }
        // Playing › Sound (the speaker button at the top), and back.
        open(device, "PLAYER")
        device.findObject(By.text("Phone speaker"))?.click()
        device.waitForIdle()
        scroll(device)
        device.pressBack()
        device.waitForIdle()
    }

    /** Opens a tab by its link: the bar has no names on it to tap while it's small. */
    private fun open(device: UiDevice, tab: String) {
        device.executeShellCommand("am start -n $pkg/com.ltots.app.MainActivity --es ltots.tab $tab")
        device.waitForIdle()
    }

    /** Taps what's called [text], further down the page if need be. */
    private fun tap(device: UiDevice, text: String) {
        val w = device.displayWidth
        val h = device.displayHeight
        for (i in 0..3) {
            val found = device.wait(Until.findObject(By.text(text)), if (i == 0) 2_000 else 500)
            // (Not one that's under the bars at the bottom: the tap would go to them.)
            if (found != null && found.visibleBounds.centerY() < h * 0.89) { found.click(); device.waitForIdle(); return }
            device.swipe(w / 2, h * 6 / 10, w / 2, h * 3 / 10, 20)
            device.waitForIdle()
        }
        error("nothing called $text on the screen")
    }

    /** Flings the page down and back up, by its middle. (The first list on a page may be a small row in it: a fling in there is a tap on something.) */
    private fun scroll(device: UiDevice) {
        val x = device.displayWidth / 2
        val h = device.displayHeight
        device.swipe(x, h * 7 / 10, x, h * 3 / 10, 8)
        device.waitForIdle()
        device.swipe(x, h * 3 / 10, x, h * 7 / 10, 8)
        device.waitForIdle()
    }
}

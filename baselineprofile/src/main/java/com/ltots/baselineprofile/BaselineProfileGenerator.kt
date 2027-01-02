package com.ltots.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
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
    private val tabs = listOf("Library", "Playing", "Get", "Settings", "Home")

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
                device.findObject(By.text(t))?.click()
                device.waitForIdle()
                scroll(device)
            }
            // Swiping between the tabs.
            val w = device.displayWidth
            val h = device.displayHeight
            repeat(4) { device.swipe((w * 0.85).toInt(), h / 2, (w * 0.15).toInt(), h / 2, 25); device.waitForIdle() }
            repeat(4) { device.swipe((w * 0.15).toInt(), h / 2, (w * 0.85).toInt(), h / 2, 25); device.waitForIdle() }
        }

        // The Library's other lists, and the letters down its side.
        tap(device, "Library")
        for (t in listOf("Albums", "Artists", "Mixes", "Songs")) { tap(device, t); scroll(device) }
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe(w - 20, h * 4 / 10, w - 20, h * 7 / 10, 60)
        device.waitForIdle()
        // Every page of the Settings. (A name that isn't there any more stops the recording: the tab was renamed once,
        // and for weeks none of this was in the profile.)
        for (p in listOf("Look", "Sound", "Battery", "Library & accounts", "Reports")) {
            tap(device, "Settings")
            tap(device, p)
            repeat(2) { scroll(device) }
            device.pressBack()
            device.waitForIdle()
        }
        // Playing › Sound (the speaker button at the top), and back.
        device.findObject(By.text("Playing"))?.click()
        device.waitForIdle()
        device.findObject(By.text("Phone speaker"))?.click()
        device.waitForIdle()
        scroll(device)
        device.pressBack()
        device.waitForIdle()
    }

    /** The last one with that name: the bar's, when a page says it as well. */
    private fun tap(device: UiDevice, text: String) {
        checkNotNull(device.findObjects(By.text(text)).lastOrNull()) { "nothing called $text on the screen" }.click()
        device.waitForIdle()
    }

    private fun scroll(device: UiDevice) {
        val list = device.findObject(By.scrollable(true)) ?: return
        runCatching {
            list.setGestureMargin(device.displayWidth / 8)
            list.fling(Direction.DOWN)
            device.waitForIdle()
            list.fling(Direction.UP)
            device.waitForIdle()
        }
    }
}

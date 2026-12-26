package com.ltots.app.audio

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.AppVisibility
import com.ltots.app.playback.ScreenState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue

/** Waveforms for the screen stop when nobody can see them; the charging library pass carries on. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class WaveVisibilityTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val wave = Wave(WaveIndex.COL_RATE, 20, ByteArray(2), ByteArray(2))

    private val started = ConcurrentLinkedQueue<Uri>()
    private val gaveUp = ConcurrentLinkedQueue<Uri>()
    @Volatile private var finish = false

    @Before fun setUp() {
        ScreenState.setScreenOnForTest(true)
        AppVisibility.set(false)
        WaveIndex.init(app)
        // "Decodes" until told it's done, asking whether to carry on like the real one does.
        WaveIndex.decodeForTest = { uri, keepGoing ->
            started += uri
            while (!finish && keepGoing()) Thread.sleep(2)
            if (keepGoing()) wave else { gaveUp += uri; null }
        }
    }

    @After fun tearDown() {
        finish = true
        WaveIndex.decodeForTest = null
        ScreenState.setScreenOnForTest(true)
        AppVisibility.set(false)
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) { assertTrue("timed out: $what", System.currentTimeMillis() < end); Thread.sleep(5) }
    }

    @Test fun visibleMeansStartedWithTheScreenOn() {
        assertFalse("no activity yet", AppVisibility.foreground.value)
        AppVisibility.set(true)
        assertTrue(AppVisibility.foreground.value)
        ScreenState.setScreenOnForTest(false) // locked with LToTS on top: at once
        assertFalse(AppVisibility.foreground.value)
        ScreenState.setScreenOnForTest(true)
        assertTrue(AppVisibility.foreground.value)
        AppVisibility.set(false)
        assertFalse(AppVisibility.foreground.value)
    }

    @Test fun theScreensWaveformsStopWhenItGoesDarkAndComeBack() {
        val a = Uri.parse("content://media/a"); val b = Uri.parse("content://media/b")
        WaveIndex.request(app, listOf(a))
        assertTrue("nobody's looking: not even started", started.isEmpty())

        AppVisibility.set(true)
        WaveIndex.request(app, listOf(a, b))
        waitFor("a is being decoded") { a in started }
        ScreenState.setScreenOnForTest(false)
        waitFor("a is given up") { a in gaveUp }
        Thread.sleep(50)
        assertFalse("b never starts", b in started)
        assertFalse(WaveIndex.has(a))

        ScreenState.setScreenOnForTest(true)
        finish = true
        WaveIndex.request(app, listOf(a, b))
        waitFor("both done") { WaveIndex.has(a) && WaveIndex.has(b) }
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    @Test fun theChargingPassRunsWithNobodyLooking() = runBlocking {
        val c = Uri.parse("content://media/c")
        assertNull("for the screen: no", WaveIndex.build(app, c))
        val job = GlobalScope.async(Dispatchers.Default) { WaveIndex.build(app, c, forBackgroundWorker = true) }
        waitFor("c is being decoded") { c in started }
        // The screen going on and off meanwhile doesn't matter to it.
        AppVisibility.set(true); ScreenState.setScreenOnForTest(false); AppVisibility.set(false)
        Thread.sleep(50)
        assertTrue(gaveUp.isEmpty())
        finish = true
        assertNotNull(job.await())
        assertTrue(WaveIndex.has(c))

        // Its own job stopping (unplugged) does end it.
        finish = false
        val d = Uri.parse("content://media/d")
        val stopped = GlobalScope.async(Dispatchers.Default) { WaveIndex.build(app, d, forBackgroundWorker = true) }
        waitFor("d is being decoded") { d in started }
        stopped.cancel()
        waitFor("d is given up") { d in gaveUp }
        assertFalse(WaveIndex.has(d))
        assertEquals(1, gaveUp.size)
    }
}

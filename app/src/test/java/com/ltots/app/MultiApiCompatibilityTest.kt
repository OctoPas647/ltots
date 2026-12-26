package com.ltots.app

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.AlarmManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.audio.AudioEngine
import com.ltots.app.crash.CrashLog
import com.ltots.app.crash.ExitScanner
import com.ltots.app.crash.OemBatteryGuide
import com.ltots.app.data.AppSettings
import com.ltots.app.data.AppVisibility
import com.ltots.app.download.DownloadManager
import com.ltots.app.playback.PlaybackService
import com.ltots.app.playback.PlaybackStateStore
import com.ltots.app.playback.ScreenState
import com.ltots.app.playback.SleepTimer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowPowerManager

/**
 * The parts of LToTS that lean on Android the most, on every Android version it runs on: 12, 13,
 * 14, 15 and 16. Everything else (screens and their pictures, the sound) is tested on 16 only.
 *
 * All versions share one JVM, and a native library belongs to the first of them that loads it: the
 * others run on the Kotlin versions of the EQ and FFT. Nothing here is about the sound.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [31, 33, 34, 35, 36])
class MultiApiCompatibilityTest {
    private lateinit var app: Application
    private lateinit var rig: ServiceRig

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        rig = ServiceRig(app)
        // Every phone gives this one without asking; without it ExoPlayer never holds its wake lock.
        shadowOf(app).grantPermissions(android.Manifest.permission.WAKE_LOCK)
        // (What's built for one test is still there in the next: one process per Android version.)
        if (!AudioEngine.remote) rig.forgetSaved()
    }

    @After fun tearDown() {
        AppProcess.nameForTest = null
        AppProcess.remoteForTest = false
        AudioEngine.remote = false
        rig.destroy()
        SleepTimer.cancel()
        AudioEngine.updateSettings { AppSettings() }
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ScreenState.setScreenOnForTest(true)
        setPrivate(LToTSApp.Companion, "uiReady", false, LToTSApp::class.java)
        setPrivate(LToTSApp.Companion, "libraryReady", false, LToTSApp::class.java)
        idle()
    }

    // ---- starting without a screen ---------------------------------------------------------------

    /** Application.onCreate has run already; nothing but the bare minimum may have. */
    private fun startedLightly() {
        assertEquals("the Android version asked for", RuntimeEnvironment.getApiLevel(), Build.VERSION.SDK_INT)
        idle()
        assertNull("no service started from the background", shadowOf(app).peekNextStartedService())
        assertNull("no activity either", shadowOf(app).peekNextStartedActivity())
        assertFalse("nothing for a screen", getPrivate(LToTSApp.Companion, "uiReady", LToTSApp::class.java) as Boolean)
        assertFalse("nothing heavy", getPrivate(LToTSApp.Companion, "libraryReady", LToTSApp::class.java) as Boolean)
        assertTrue(DownloadManager.tasks.value.isEmpty())
        assertFalse("no background jobs", androidx.work.WorkManager.isInitialized())
        assertFalse(AppVisibility.foreground.value)
        assertNull("awake for nothing", ShadowPowerManager.getLatestWakeLock()?.takeIf { it.isHeld })
    }

    @Test fun startsWithoutAScreen() = startedLightly()

    @Config(application = PlaybackProcessApp::class)
    @Test fun thePlayersProcessStarts() {
        assertTrue(LToTSApp.isPlaybackProcess(app))
        startedLightly()
        LToTSApp.ensureUiInitialized(app) // not even when asked
        startedLightly()
    }

    @Config(application = ScreenProcessApp::class)
    @Test fun theScreensProcessStarts() {
        assertFalse(LToTSApp.isPlaybackProcess(app))
        assertTrue(AppProcess.remoteAudio)
        startedLightly()
        assertNull("no player here", AudioEngine.player.value)
    }

    // ---- the player's whole life -------------------------------------------------------------------

    private fun headphones() = MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.android.systemui", 1, 1, 1, 1, true, Bundle.EMPTY, true)

    @Test fun playPauseLetGoAndCarryOn() {
        var s = rig.start()
        rig.play(index = 1, positionMs = 900)
        rig.player.pause()
        idle()
        val at = rig.player.currentPosition
        assertEquals(1, rig.saved()!!.currentIndex)
        assertEquals(at, rig.saved()!!.positionMs)

        // Paused: kept for the grace, then let go of.
        idle(PlaybackService.PAUSE_GRACE_MS - 1_000)
        assertFalse(shadowOf(s).isStoppedBySelf)
        idle(2_000)
        assertTrue("stopped itself", shadowOf(s).isStoppedBySelf)
        assertTrue("out of the foreground", shadowOf(s).isForegroundStopped)
        assertEquals("decoder, output and wake lock released", Player.STATE_IDLE, rig.player.playbackState)
        rig.destroy()
        assertNull(AudioEngine.player.value)

        // A new one, and play on the headphones: the same song, the same place.
        s = rig.start()
        assertEquals(0, rig.player.mediaItemCount)
        val r = s.SessionCallback().onPlaybackResumption(s.session!!, headphones(), true).get()
        assertEquals(listOf("song:1", "song:2", "song:3"), r.mediaItems.map { it.mediaId })
        assertEquals(1, r.startIndex)
        assertEquals(at, r.startPositionMs)
        rig.player.setMediaItems(r.mediaItems, r.startIndex, r.startPositionMs)
        rig.player.prepare()
        rig.player.play()
        idle()
        assertTrue(PlaybackService.activelyPlaying(rig.player))
        rig.destroy()
        assertNotNull("still there for next time", PlaybackStateStore.load(app))
    }

    // ---- the sleep timer ----------------------------------------------------------------------------

    private fun alarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    /** Set, kept through the end of the process, and stopping the music from its alarm. */
    private fun sleepTimer(exact: Boolean) {
        ShadowAlarmManager.setCanScheduleExactAlarms(exact)
        assertEquals(exact, SleepTimer.preciseAllowed(app))
        rig.start()
        rig.play()
        AudioEngine.updateSettings { it.copy(sleepFade = false) }
        SleepTimer.start(app, 10)
        val due = SystemClock.elapsedRealtime() + 10 * 60_000L
        val alarm = alarms().single()
        assertEquals(due.toDouble(), alarm.triggerAtMs.toDouble(), 100.0)
        assertTrue("in deep sleep too", alarm.isAllowWhileIdle)
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarm.type)
        val window = if (exact) ShadowAlarmManager.WINDOW_EXACT else ShadowAlarmManager.WINDOW_HEURISTIC
        assertEquals("exact only when Android allows it", window, alarm.windowLengthMs)

        // Android ends LToTS; the alarm starts it again when the time is up.
        val intent = shadowOf(alarm.operation).savedIntent
        SleepTimer.forgetForTest()
        app.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE).edit().putLong("endsAtWallMs", System.currentTimeMillis() - 100).commit()
        SleepTimer.Receiver().onReceive(app, intent)
        assertFalse("the music stopped", rig.player.playWhenReady)
        assertNull(SleepTimer.state.value)
        assertTrue(alarms().isEmpty())

        // One that's still running is picked up where it was.
        SleepTimer.start(app, 20)
        SleepTimer.forgetForTest()
        SleepTimer.init(app)
        assertNotNull(SleepTimer.state.value)
        assertEquals(1, alarms().size)
        SleepTimer.cancel()
        assertTrue(alarms().isEmpty())
    }

    @Test fun sleepTimerWithExactAlarms() = sleepTimer(exact = true)
    @Test fun sleepTimerWithoutExactAlarms() = sleepTimer(exact = false)

    // ---- how the last run ended, and the phone's battery settings -------------------------------------

    private fun ended(process: String, importance: Int, reason: Int, at: Long, doing: String) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setImportance(importance).setReason(reason)
                .setTimestamp(at).setProcessStateSummary(doing.toByteArray()).build()
        )

    @Test fun readsHowTheLastRunEnded() {
        app.getSharedPreferences("crash_log", Context.MODE_PRIVATE).edit().clear().commit()
        CrashLog.deleteAll(app)
        val main = app.packageName
        ended("$main:playback", IMPORTANCE_FOREGROUND_SERVICE, ApplicationExitInfo.REASON_LOW_MEMORY, 1_000_000, "playing=true screen=off")
        ended(main, IMPORTANCE_CACHED, ApplicationExitInfo.REASON_LOW_MEMORY, 1_100_000, "playing=true screen=off")
        ended(main, IMPORTANCE_CACHED, ApplicationExitInfo.REASON_CRASH_NATIVE, 1_200_000, "screen=off")
        ended("$main:crash", IMPORTANCE_CACHED, ApplicationExitInfo.REASON_CRASH_NATIVE, 1_300_000, "")
        val found = ExitScanner.scan(app, "trail")
        assertEquals(listOf(CrashLog.Kind.KILLED, CrashLog.Kind.NATIVE), found.map { it.kind })
        assertTrue("(SDK ${Build.VERSION.SDK_INT})" in found[0].file.readText())
        assertTrue(ExitScanner.suggestReliability(app))
        assertTrue("only once", ExitScanner.scan(app, null).isEmpty())
        CrashLog.deleteAll(app)
    }

    @Test fun opensTheBatterySettings() {
        // As on a phone: only pages that exist open.
        shadowOf(app).checkActivities(true)
        val details = ComponentName("com.android.settings", "com.android.settings.AppDetails")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(details)
            addIntentFilterForActivity(details, android.content.IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                addCategory(android.content.Intent.CATEGORY_DEFAULT); addDataScheme("package")
            })
        }
        for (oem in OemBatteryGuide.Oem.entries) {
            assertTrue("$oem", OemBatteryGuide.guide(oem).steps.isNotEmpty())
            assertTrue("$oem: something opens", OemBatteryGuide.open(app, oem))
            assertEquals("$oem", Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(app).nextStartedActivity.action)
        }
        assertFalse(OemBatteryGuide.isExempt(app))
        shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
        assertTrue(OemBatteryGuide.isExempt(app))
    }

    // ---- the screen -----------------------------------------------------------------------------------

    @Test fun theScreenOpensLeavesAndComesBack() {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        ScreenState.setScreenOnForTest(true)
        assertFalse(AppVisibility.foreground.value)
        val activity = Robolectric.buildActivity(MainActivity::class.java).create()
        assertFalse(AppVisibility.foreground.value)
        activity.start().postCreate(null).resume().visible()
        idle(500)
        assertTrue(AppVisibility.foreground.value)
        assertTrue(CrashReport.inFront)

        activity.pause().stop()
        idle(500)
        assertFalse(AppVisibility.foreground.value)
        assertFalse(CrashReport.inFront)

        activity.restart().start().resume()
        idle(500)
        assertTrue(AppVisibility.foreground.value)
        ScreenState.setScreenOnForTest(false)
        assertFalse("locked with LToTS on top", AppVisibility.foreground.value)
        ScreenState.setScreenOnForTest(true)
        assertTrue(AppVisibility.foreground.value)

        activity.pause().stop().destroy()
        idle(500)
        assertFalse(AppVisibility.foreground.value)
        assertTrue("no crash on the way", CrashLog.list(app).isEmpty())
    }
}

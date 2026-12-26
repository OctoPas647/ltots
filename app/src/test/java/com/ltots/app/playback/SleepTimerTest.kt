package com.ltots.app.playback

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.audio.AudioEngine
import com.ltots.app.data.Store
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The sleep timer: one alarm (no ticking), at the fade's start; stopping clears everything. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SleepTimerTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Store.init(ctx)
        AudioEngine.init(ctx)
        AudioEngine.buildPlayer(ctx)
    }

    @After fun tearDown() {
        SleepTimer.cancel()
        AudioEngine.updateSettings { com.ltots.app.data.AppSettings() }
        AudioEngine.releasePlayer()
    }

    private fun alarms() = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Test fun oneAlarmAtTheFadesStart() {
        AudioEngine.updateSettings { it.copy(sleepFade = true, sleepFadeSeconds = 30) }
        val t0 = SystemClock.elapsedRealtime()
        SleepTimer.start(ctx, 15)
        val s = SleepTimer.state.value
        assertNotNull(s)
        assertEquals((t0 + 15 * 60_000L).toDouble(), s!!.endsAt.toDouble(), 50.0)
        assertEquals("exactly one alarm", 1, alarms().size)
        assertEquals("due when the fade starts", (s.endsAt - 30_000L).toDouble(), alarms().first().triggerAtTime.toDouble(), 50.0)
    }

    @Test fun cancelClearsTheAlarm() {
        SleepTimer.start(ctx, 30)
        SleepTimer.cancel()
        assertNull(SleepTimer.state.value)
        assertTrue(alarms().isEmpty())
    }

    @Test fun nothingPlayingWhenDueJustEnds() {
        AudioEngine.updateSettings { it.copy(sleepFade = false) }
        SleepTimer.start(ctx, 1)
        ShadowLooper.idleMainLooper(61, java.util.concurrent.TimeUnit.SECONDS)
        SleepTimer.onDue()
        assertNull(SleepTimer.state.value)
    }

    // ---- LToTS ended by Android while the timer runs ----

    @Test fun carriesOnInANewProcess() {
        AudioEngine.updateSettings { it.copy(sleepFade = true, sleepFadeSeconds = 30) }
        SleepTimer.start(ctx, 20)
        val ends = SleepTimer.state.value!!.endsAt
        SleepTimer.forgetForTest() // the process is gone; what's on disk stays
        assertNull(SleepTimer.state.value)
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.MINUTES)

        SleepTimer.init(ctx) // the new process's player starts
        val s = SleepTimer.state.value
        assertNotNull(s)
        // The simulated clock on the wall and the one since start-up don't advance alike: what's
        // left is what the wall clock says.
        val left = ctx.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE).getLong("endsAtWallMs", 0) - System.currentTimeMillis()
        assertEquals((SystemClock.elapsedRealtime() + left).toDouble(), s!!.endsAt.toDouble(), 500.0)
        assertTrue(s.endsAt >= ends)
        assertEquals("one alarm again", 1, alarms().size)
        assertEquals((s.endsAt - 30_000L).toDouble(), alarms().first().triggerAtTime.toDouble(), 50.0)
    }

    @Test fun keepsWhetherItWasFinishingTheSong() {
        ctx.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE).edit()
            .putLong("endsAtWallMs", System.currentTimeMillis() + 90_000).putBoolean("finishing", true).putBoolean("fading", true).commit()
        SleepTimer.init(ctx)
        val s = SleepTimer.state.value!!
        assertTrue(s.finishing && s.fading)
    }

    /** The alarm starts a new process: it finds its timer, stops what plays, and clears up. */
    @Test fun theAlarmStillStopsTheMusic() {
        AudioEngine.updateSettings { it.copy(sleepFade = false) }
        SleepTimer.start(ctx, 1)
        val pending = shadowOf(alarms().first().operation).savedIntent
        SleepTimer.forgetForTest()
        ctx.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE).edit().putLong("endsAtWallMs", System.currentTimeMillis() - 200).commit()
        AudioEngine.player.value!!.playWhenReady = true

        SleepTimer.Receiver().onReceive(ctx, pending)
        assertEquals(false, AudioEngine.player.value!!.playWhenReady)
        assertNull(SleepTimer.state.value)
        assertTrue(alarms().isEmpty())
        assertTrue("nothing left on disk", ctx.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test fun oneThatRanOutLongAgoIsForgotten() {
        val prefs = ctx.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE)
        prefs.edit().putLong("endsAtWallMs", System.currentTimeMillis() - 3_600_000).commit()
        SleepTimer.init(ctx)
        assertNull(SleepTimer.state.value)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun cancelledStaysCancelled() {
        SleepTimer.start(ctx, 30)
        SleepTimer.cancel()
        SleepTimer.forgetForTest()
        SleepTimer.init(ctx)
        assertNull(SleepTimer.state.value)
    }

    @Test fun notificationMoonUsesTheUsualLength() {
        AudioEngine.updateSettings { it.copy(sleepMinutes = 45) }
        val t0 = SystemClock.elapsedRealtime()
        SleepTimer.toggle(ctx)
        assertEquals((t0 + 45 * 60_000L).toDouble(), SleepTimer.state.value!!.endsAt.toDouble(), 50.0)
        SleepTimer.toggle(ctx)
        assertNull(SleepTimer.state.value)
    }
}

package com.ltots.app.crash

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/** Two processes: which of their endings matter, and which are just Android taking its memory back. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ExitScannerTest {
    private lateinit var ctx: Context
    private val main get() = ctx.packageName
    private val playback get() = ctx.packageName + ":playback"

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("crash_log", Context.MODE_PRIVATE).edit().clear().commit()
        CrashLog.deleteAll(ctx)
    }

    @After fun tearDown() = CrashLog.deleteAll(ctx)

    private fun ended(
        process: String, importance: Int, at: Long, doing: String? = null,
        reason: Int = ApplicationExitInfo.REASON_LOW_MEMORY,
    ) = shadowOf(ctx.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
        ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setImportance(importance).setReason(reason).setTimestamp(at)
            .apply { if (doing != null) setProcessStateSummary(doing.toByteArray()) }.build()
    )

    private fun scan() = ExitScanner.scan(ctx, "main trail") { "playback trail" }

    @Test fun theMusicStoppedMidSong() {
        ended(playback, IMPORTANCE_FOREGROUND_SERVICE, 1_000_000, "playing=true screen=off song=X")
        val found = scan()
        assertEquals(listOf(CrashLog.Kind.KILLED), found.map { it.kind })
        assertTrue(ExitScanner.suggestReliability(ctx))
        val text = found[0].file.readText()
        assertTrue(text, "Process: the music player (:playback)" in text)
        assertTrue(text, "Music player stopped by Android: LOW_MEMORY" in found[0].summary)
        assertTrue(text, "playback trail" in text && "main trail" !in text)
        assertTrue("only once", scan().isEmpty())
    }

    /** What the two processes are for. */
    @Test fun theScreensProcessMayGoWhenItIsntOnScreen() {
        var at = 2_000_000L
        for (importance in listOf(IMPORTANCE_FOREGROUND_SERVICE, IMPORTANCE_VISIBLE, IMPORTANCE_PERCEPTIBLE, IMPORTANCE_CACHED))
            for (reason in listOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_FREEZER, ApplicationExitInfo.REASON_USER_REQUESTED))
                ended(main, importance, at++, "playing=true screen=on", reason)
        assertTrue(scan().isEmpty())
        assertTrue(CrashLog.list(ctx).isEmpty())
        assertFalse(ExitScanner.suggestReliability(ctx))
    }

    @Test fun theScreensProcessEndedOnScreen() {
        ended(main, IMPORTANCE_FOREGROUND, 3_000_000, "screen=on tab=HOME")
        val found = scan()
        assertEquals(listOf(CrashLog.Kind.KILLED), found.map { it.kind })
        val text = found[0].file.readText()
        assertTrue(text, "Process: the app's screen (main)" in text && "main trail" in text)
        assertTrue(ExitScanner.suggestReliability(ctx))
    }

    @Test fun thePlayerMayGoWhenNothingPlays() {
        ended(playback, IMPORTANCE_FOREGROUND, 4_000_000, "playing=false screen=on") // the screen was connected to it
        ended(playback, IMPORTANCE_FOREGROUND, 4_000_001)
        ended(playback, IMPORTANCE_CACHED, 4_000_002, "playing=true")
        assertTrue(scan().isEmpty())
        assertFalse(ExitScanner.suggestReliability(ctx))
    }

    /** A crash is a crash, wherever; the crash screen's own process never counts. */
    @Test fun crashesOfEitherAreReported() {
        ended(main, IMPORTANCE_CACHED, 5_000_000, reason = ApplicationExitInfo.REASON_CRASH_NATIVE)
        ended(playback, IMPORTANCE_CACHED, 5_100_000, reason = ApplicationExitInfo.REASON_CRASH_NATIVE)
        ended("$main:crash", IMPORTANCE_FOREGROUND, 5_200_000, reason = ApplicationExitInfo.REASON_CRASH_NATIVE)
        val found = scan()
        assertEquals(listOf(CrashLog.Kind.NATIVE, CrashLog.Kind.NATIVE), found.map { it.kind })
        assertTrue("(main)" in found[0].file.readText())
        assertTrue("(:playback)" in found[1].file.readText())
        assertFalse(ExitScanner.suggestReliability(ctx))
    }

    @Test fun aPermissionTakenAwayIsntTheBatterysDoing() {
        ended(playback, IMPORTANCE_FOREGROUND_SERVICE, 6_000_000, "playing=true", ApplicationExitInfo.REASON_PERMISSION_CHANGE)
        assertEquals(1, scan().size)
        assertFalse(ExitScanner.suggestReliability(ctx))
    }

    /** A tester's phone: 16 reports in two seconds after installing, not one of them about anything. */
    @Test fun samsungStartingItForItselfIsNoReport() {
        repeat(15) { ended(main, IMPORTANCE_FOREGROUND, 7_000_000L + it, null, ApplicationExitInfo.REASON_SIGNALED) }
        shadowOf(ctx.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(main).setImportance(IMPORTANCE_FOREGROUND).setReason(ApplicationExitInfo.REASON_OTHER)
                .setTimestamp(7_000_100).setDescription("stop com.ltots.app due to SPEG").setProcessStateSummary("screen=on".toByteArray()).build()
        )
        assertTrue(scan().isEmpty())
        assertTrue(CrashLog.list(ctx).isEmpty())
        assertFalse(ExitScanner.suggestReliability(ctx))
    }

    /** ...but one that crashes before it gets that far still is. */
    @Test fun aCrashOnTheWayUpIsStillReported() {
        ended(main, IMPORTANCE_FOREGROUND, 8_000_000, null, ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(listOf(CrashLog.Kind.NATIVE), scan().map { it.kind })
    }
}

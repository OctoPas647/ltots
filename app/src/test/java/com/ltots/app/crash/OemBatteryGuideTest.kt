package com.ltots.app.crash

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ApplicationExitInfo
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.crash.OemBatteryGuide.Oem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The right steps for each maker's phone, and only suggested after the phone really stopped the music. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class OemBatteryGuideTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun knowsTheMaker() {
        val phones = mapOf(
            ("Xiaomi" to "Xiaomi") to Oem.XIAOMI,
            ("Xiaomi" to "Redmi") to Oem.XIAOMI,
            ("Xiaomi" to "POCO") to Oem.XIAOMI,
            ("samsung" to "samsung") to Oem.SAMSUNG,
            ("OnePlus" to "OnePlus") to Oem.OPPO,
            ("OPPO" to "OPPO") to Oem.OPPO,
            ("realme" to "realme") to Oem.OPPO,
            ("vivo" to "vivo") to Oem.VIVO,
            ("vivo" to "iQOO") to Oem.VIVO,
            ("HUAWEI" to "HUAWEI") to Oem.HUAWEI,
            ("HONOR" to "HONOR") to Oem.HUAWEI,
            ("motorola" to "motorola") to Oem.MOTOROLA,
            ("Google" to "google") to Oem.GENERIC,
            ("Sony" to "Sony") to Oem.GENERIC,
        )
        for ((names, oem) in phones) assertEquals("$names", oem, OemBatteryGuide.detect(names.first, names.second))
        assertEquals(Oem.GENERIC, OemBatteryGuide.detect(null, null))
        assertEquals("a name that only contains one", Oem.GENERIC, OemBatteryGuide.detect("notvivo", "honorable"))
    }

    @Test fun stepsNameTheMakersOwnSwitches() {
        val expected = mapOf(
            Oem.XIAOMI to "Autostart", Oem.SAMSUNG to "Never auto sleeping", Oem.OPPO to "background activity",
            Oem.VIVO to "Background power consumption", Oem.HUAWEI to "Manage automatically", Oem.MOTOROLA to "Unrestricted", Oem.GENERIC to "Unrestricted",
        )
        for (oem in Oem.entries) {
            val g = OemBatteryGuide.guide(oem)
            assertEquals(oem, g.oem)
            assertTrue("$oem: short", g.steps.size in 2..4)
            assertTrue("$oem: ${g.steps}", g.steps.any { expected.getValue(oem) in it })
        }
    }

    @Test fun alwaysEndsWithAndroidsOwnPages() {
        for (oem in Oem.entries) {
            val pages = OemBatteryGuide.intents(ctx, oem, exempt = false)
            assertEquals("$oem", listOf(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS), pages.takeLast(2).map { it.action })
            assertEquals("package:${ctx.packageName}", pages.last().dataString)
            // Already allowed: Android's question would open nothing.
            assertFalse(OemBatteryGuide.intents(ctx, oem, exempt = true).any { it.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
        }
        assertTrue(OemBatteryGuide.intents(ctx, Oem.XIAOMI, exempt = false).first().component!!.packageName.startsWith("com.miui"))
        assertEquals(2, OemBatteryGuide.intents(ctx, Oem.GENERIC, exempt = false).size)
    }

    private fun ended(
        importance: Int = IMPORTANCE_FOREGROUND_SERVICE,
        kind: CrashLog.Kind = CrashLog.Kind.KILLED,
        reason: Int = ApplicationExitInfo.REASON_USER_REQUESTED,
        doing: String? = "playing=true screen=off",
    ) = ExitScanner.endedMidSong(kind, importance, reason, doing)

    @Test fun onlyCountsBeingStoppedMidSong() {
        assertTrue(ended())
        assertTrue(ended(importance = IMPORTANCE_FOREGROUND))
        assertTrue("no word from LToTS, but its player was in the foreground", ended(doing = null))
        assertFalse("paused", ended(doing = "playing=false screen=off"))
        assertFalse("only on screen", ended(importance = IMPORTANCE_FOREGROUND, doing = null))
        assertFalse("in the background, not playing", ended(importance = IMPORTANCE_CACHED))
        assertFalse("a crash isn't the battery's doing", ended(kind = CrashLog.Kind.CRASH))
        assertFalse("a permission was switched off", ended(reason = ApplicationExitInfo.REASON_PERMISSION_CHANGE))
    }

    @Test fun suggestedOnceForEachTime() {
        assertFalse("never on a fresh install", ExitScanner.suggestReliability(ctx))
        ExitScanner.notePlaybackKill(ctx, 1_000)
        assertTrue(ExitScanner.suggestReliability(ctx))
        ExitScanner.dismissReliability(ctx)
        assertFalse(ExitScanner.suggestReliability(ctx))
        ExitScanner.notePlaybackKill(ctx, 1_000)
        assertFalse("the same one again", ExitScanner.suggestReliability(ctx))
        ExitScanner.notePlaybackKill(ctx, 2_000)
        assertTrue("it happened again", ExitScanner.suggestReliability(ctx))
    }
}

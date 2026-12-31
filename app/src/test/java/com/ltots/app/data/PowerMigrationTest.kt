package com.ltots.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The battery-first defaults reach phones that had LToTS already: once, and nothing else is touched. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PowerMigrationTest {
    private lateinit var ctx: Context
    private val users get() = File(Store.rootDir, "users")

    private fun prefs(name: String) = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Store.init(ctx)
        // (The app has started already, as a new install.)
        prefs(PowerMigration.PREFS).edit().clear().commit()
        users.listFiles()?.forEach { u -> u.listFiles()?.filter { it.isFile }?.forEach { it.delete() } }
    }

    private fun user(id: String, vfps: Int) {
        val d = File(users, id).apply { mkdirs() }
        File(d, "settings.json").writeText(
            """{"batteryEq":false,"preRender":true,"aiLyrics":true,"restVisFps":60,"region":"BG","fromTheFuture":7}""")
        File(d, "theme.json").writeText("""{"vfps":$vfps,"maxHz":true,"ghost":true,"accent":4278255615}""")
        File(d, "default_eq.json").writeText("""{"mine":1}""")
        File(d, "look_profiles.json").writeText("""{"items":[{"name":"A","look":{"vfps":120}}]}""")
    }

    private fun json(id: String, f: String) = JSONObject(File(File(users, id), f).readText())

    @Test fun everyUsersCostlySettingsOnceAndNothingElse() {
        user("a", 120); user("b", 0)
        prefs("icon_color").edit().putBoolean("enabled", true).commit()
        prefs("rooms").edit().putBoolean("available", true).putString("mode", "SPEAKERS").commit()
        val perf = File(Store.rootDir, "perf").apply { mkdirs() }.resolve("settings.txt").apply { writeText("enabled=1\noverlay=1\n") }

        PowerMigration.runOnce(ctx)

        for (u in listOf("a", "b")) {
            val s = Json.settings(json(u, "settings.json"))
            assertTrue(s.batteryEq); assertFalse(s.preRender); assertFalse(s.aiLyrics); assertEquals(15, s.restVisualizerFps)
            assertEquals("BG", s.chartsRegion)
            assertEquals("what this version doesn't know stays", 7, json(u, "settings.json").getInt("fromTheFuture"))
            val t = Json.theme(json(u, "theme.json"))
            assertFalse(t.maxRefresh); assertFalse(t.showPreEqGhost)
            assertEquals(4278255615L, t.accent)
            assertEquals("""{"mine":1}""", File(File(users, u), "default_eq.json").readText())
            assertEquals(120, json(u, "look_profiles.json").getJSONArray("items").getJSONObject(0).getJSONObject("look").getInt("vfps"))
        }
        assertEquals(30, Json.theme(json("a", "theme.json")).visualizerFps)
        assertEquals("a visualizer that was off stays off", 0, Json.theme(json("b", "theme.json")).visualizerFps)
        assertFalse(prefs("icon_color").getBoolean("enabled", true))
        assertFalse(prefs("rooms").getBoolean("available", true))
        assertEquals("SPEAKERS", prefs("rooms").getString("mode", null))
        assertEquals("enabled=0\noverlay=1\n", perf.readText())

        // Picked again afterwards: it stays picked.
        user("a", 120)
        PowerMigration.runOnce(ctx)
        assertFalse(Json.settings(json("a", "settings.json")).batteryEq)
        assertEquals(120, Json.theme(json("a", "theme.json")).visualizerFps)
    }

    @Test fun aNewInstallHasNothingToChange() {
        prefs("icon_color").edit().putBoolean("enabled", true).commit()
        PowerMigration.runOnce(ctx)
        assertTrue("not touched", prefs("icon_color").getBoolean("enabled", false))
        assertTrue(prefs(PowerMigration.PREFS).getBoolean(PowerMigration.KEY, false))
        // What's saved from now on is the user's own.
        user("a", 120)
        PowerMigration.runOnce(ctx)
        assertFalse(Json.settings(json("a", "settings.json")).batteryEq)
    }

    @Test fun anUnreadableFileStopsNothing() {
        user("a", 120)
        File(File(users, "a"), "settings.json").writeText("{ not json")
        PowerMigration.runOnce(ctx)
        assertEquals("{ not json", File(File(users, "a"), "settings.json").readText())
        assertEquals(30, Json.theme(json("a", "theme.json")).visualizerFps)
    }

    /** Phones that had the first round already: only the visualizer's rates change, once. */
    @Test fun theSecondRoundOnItsOwn() {
        user("a", 45); user("b", 0); user("c", 120)
        prefs(PowerMigration.PREFS).edit().putBoolean(PowerMigration.KEY, true).commit()
        PowerMigration.runOnce(ctx)
        assertEquals(listOf(30, 0, 30), listOf("a", "b", "c").map { Json.theme(json(it, "theme.json")).visualizerFps })
        val s = Json.settings(json("a", "settings.json"))
        assertEquals(15, s.restVisualizerFps)
        assertFalse("what the first round decided isn't decided again", s.batteryEq)
        assertTrue(s.preRender)
        assertTrue(Json.theme(json("a", "theme.json")).maxRefresh)
        assertTrue(prefs(PowerMigration.PREFS).getBoolean(PowerMigration.KEY_V2, false))

        // Picked by hand from now on: it stays.
        user("a", 45)
        PowerMigration.runOnce(ctx)
        assertEquals(45, Json.theme(json("a", "theme.json")).visualizerFps)
        assertEquals(60, Json.settings(json("a", "settings.json")).restVisualizerFps)
    }

    @Test fun theDefaultsAreTheSame() {
        assertEquals(30, ThemeConfig().visualizerFps)
        assertEquals(15, AppSettings().restVisualizerFps)
        assertEquals(15, Json.settings(JSONObject()).restVisualizerFps)
        assertEquals(30, Json.theme(JSONObject()).visualizerFps)
    }
}

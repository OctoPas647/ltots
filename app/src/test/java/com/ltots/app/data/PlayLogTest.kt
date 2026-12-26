package com.ltots.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.AppProcess
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch

/** What `:playback` writes down ends up in the history and the numbers, once, whoever was running when. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PlayLogTest {
    private lateinit var ctx: Context
    private val log get() = Store.userFile("plays.log")
    private val taken get() = Store.userFile("plays.taken")
    private var now = System.currentTimeMillis() - 3_600_000L

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Store.init(ctx)
        PlayLog.reset()
        log.delete(); taken.delete()
        Store.userFile("history.json").delete()
        Store.userFile("stats").deleteRecursively()
        ListenStats.reload()
        ListenHistory.reload()
    }

    @After fun tearDown() { AppProcess.nameForTest = null }

    private fun inPlayback(f: () -> Unit) {
        AppProcess.nameForTest = "com.ltots.app:playback"
        try { f() } finally { AppProcess.nameForTest = null }
    }

    private fun song(n: Int, playing: Boolean = true, durationMs: Long = 200_000) =
        PlayLog.onSong("song:$n", n.toLong(), "Song $n", "Artist", "Album", durationMs, playing, now)

    private fun after(ms: Long) { now += ms }

    @Test fun playsTimeSkipsAndCounts() {
        val counted = PlayStats.plays.value
        inPlayback {
            song(1)
            after(60_000); PlayLog.onPlaying(false, now)
            after(500_000); PlayLog.onPlaying(true, now) // the pause isn't listening
            after(40_000); song(2)
            after(5_000); song(3) // skipped
            after(1_000); song(4) // flicked past: never logged
            after(3_000); PlayLog.tick(now)
        }
        assertTrue("`:playback` leaves the history alone", ListenHistory.items.value.isEmpty())
        assertFalse(Store.userFile("history.json").exists())
        assertTrue(log.isFile)

        PlayLog.fold()
        assertEquals(listOf("song:4", "song:2", "song:1"), ListenHistory.items.value.map { it.key })
        assertEquals(listOf(3_000L, 5_000L, 100_000L), ListenHistory.items.value.map { it.listenedMs })
        val s = ListenStats.summary(null)
        assertEquals(3, s.plays)
        assertEquals(108_000L, s.totalMs)
        assertEquals(1, s.songs.first { it.title == "Song 2" }.skips)
        assertEquals("over 30 seconds", (counted["song:1"] ?: 0) + 1, PlayStats.plays.value["song:1"])
        assertEquals(counted["song:2"], PlayStats.plays.value["song:2"])
        // Saved, and nothing left to add twice.
        assertTrue("song:4" in Store.userFile("history.json").readText())
        assertFalse(log.exists() || taken.exists())
        PlayLog.fold()
        assertEquals(3, ListenStats.summary(null).plays)
    }

    /** The screen's process was ended while it was adding them: they're all there next time, once. */
    @Test fun aFoldCutShortIsFinished() {
        inPlayback {
            song(1); after(10_000); PlayLog.onPlaying(false, now)
            after(1_000); PlayLog.onPlaying(true, now); after(20_000); song(2); after(4_000); PlayLog.tick(now)
        }
        val lines = log.readText()
        PlayLog.fold()
        val history = ListenHistory.items.value
        val plays = ListenStats.summary(null).plays
        val ms = ListenStats.summary(null).totalMs
        // Added and saved, but ended before the lines were removed.
        taken.writeText(lines)
        inPlayback { after(6_000); PlayLog.onPlaying(false, now) }
        PlayLog.fold()
        assertEquals(history.map { it.key }, ListenHistory.items.value.map { it.key })
        assertEquals(plays, ListenStats.summary(null).plays)
        assertEquals("only what's new", ms + 6_000, ListenStats.summary(null).totalMs)
        assertEquals(10_000L, ListenHistory.items.value[0].listenedMs)
    }

    @Test fun aLineCutOffCostsOnlyItself() {
        inPlayback { song(1); after(5_000); PlayLog.tick(now) }
        log.appendText("""{"r":"play","k":"so""")
        inPlayback { song(2); after(5_000); PlayLog.tick(now) }
        PlayLog.fold()
        assertEquals(listOf("song:2", "song:1"), ListenHistory.items.value.map { it.key })
    }

    /** Written and added at the same time, from two threads (on a phone: two processes). */
    @Test fun nothingIsLostInBetween() {
        val done = CountDownLatch(1)
        val screen = Thread { while (done.count > 0) PlayLog.fold() }.apply { start() }
        // The role is the whole JVM's here, so the lines are written with the screen's; the folding runs in both threads.
        for (i in 1..150) { song(i); after(4_000); PlayLog.tick(now) }
        done.countDown()
        screen.join()
        PlayLog.fold()
        assertEquals(150, ListenStats.summary(null).plays)
        assertEquals((150 downTo 1).map { "song:$it" }, ListenHistory.items.value.map { it.key })
    }

    @Test fun clearingTheHistoryStartsANewEntry() {
        song(1); after(5_000); PlayLog.tick(now)
        assertEquals(1, ListenHistory.items.value.size)
        ListenHistory.clear()
        val end = CountDownLatch(1)
        StatsThread.post { end.countDown() }
        end.await()
        assertTrue(ListenHistory.items.value.isEmpty())
        PlayLog.restart(now)
        after(3_000); PlayLog.tick(now)
        assertEquals(listOf(3_000L), ListenHistory.items.value.map { it.listenedMs })
    }

    /** What `:playback` heard for the last user stays theirs. */
    @Test fun eachUserHasTheirOwn() {
        inPlayback { song(1); after(5_000); PlayLog.tick(now) }
        val first = Users.active.value
        val second = Users.add("Second")!!
        com.ltots.app.profiles.UserSwitch.switchTo(second.id)
        assertTrue(ListenHistory.items.value.isEmpty())
        com.ltots.app.profiles.UserSwitch.switchTo(first)
        assertEquals(listOf("song:1"), ListenHistory.items.value.map { it.key })
        Users.remove(second.id)
        assertFalse(File(Store.rootDir, "users/${second.id}").exists())
    }
}

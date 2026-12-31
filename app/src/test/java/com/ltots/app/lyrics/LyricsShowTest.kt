package com.ltots.app.lyrics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.ui.screens.lyricsInView
import com.ltots.app.ui.screens.untilNextLine
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What the lyrics card asks for: little, only for the song that's on, and only while it can be seen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class LyricsShowTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val lrclib = CopyOnWriteArrayList<String>()
    private val netease = CopyOnWriteArrayList<String>()
    private val slow = CountDownLatch(1)
    private val pool = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = pool
        fun answer(x: com.sun.net.httpserver.HttpExchange, body: String) {
            val b = body.toByteArray()
            x.sendResponseHeaders(200, b.size.toLong())
            x.responseBody.use { it.write(b) }
        }
        createContext("/api") { x ->
            val q = x.requestURI.query
            lrclib += x.requestURI.path + "?" + q
            if ("Slow" in q) slow.await(20, TimeUnit.SECONDS)
            val hit = """{"trackName":"Known Song","artistName":"Artist","albumName":"","duration":100,"syncedLyrics":"[00:10.00] one line\n[00:40.00] another line\n[01:20.00] the last line"}"""
            if ("/get" in x.requestURI.path && "Known" !in q) { x.sendResponseHeaders(404, -1); x.close() }
            else answer(x, if ("/get" in x.requestURI.path) hit else "[]")
        }
        createContext("/netease") { x -> netease += x.requestURI.query; answer(x, """{"result":{"songs":[]}}""") }
        start()
    }

    private fun query(name: String) = SongQuery("show-test-$name", "$name Song", "Artist", "Album", 100_000)
    private fun stateOf(q: SongQuery) = Lyrics.current.value?.takeIf { it.first == q.key }?.second

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) { assertTrue("timed out: $what", System.currentTimeMillis() < end); Thread.sleep(5) }
    }

    @Before fun setUp() {
        Lyrics.init(ctx)
        Lyrics.api = LrcLib("http://127.0.0.1:${server.address.port}/api", busyWaitMs = 10)
        Lyrics.netease = NetEase("http://127.0.0.1:${server.address.port}/netease")
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        assertTrue("online", Lyrics.online(ctx))
    }

    @After fun tearDown() {
        slow.countDown()
        Lyrics.leave()
        server.stop(0)
        pool.shutdownNow()
        Lyrics.api = LrcLib("http://127.0.0.1:9/api")
        Lyrics.netease = NetEase("http://127.0.0.1:9")
    }

    @Test fun aSongNobodyKnowsCostsAFewQuestionsOnce() {
        val q = query("Unknown")
        Lyrics.show(ctx, q)
        until("looked up") { stateOf(q) == LyricsState.NotFound }
        assertTrue("LRCLIB: $lrclib", lrclib.size in 1..3)
        assertEquals("NetEase: $netease", 1, netease.size)
        // The next time it plays it isn't asked about at all.
        val asked = lrclib.size
        Lyrics.show(ctx, query("Known")); until("another song") { stateOf(query("Known")) is LyricsState.Found }
        val between = lrclib.size
        Lyrics.show(ctx, q)
        until("known to have none") { stateOf(q) == LyricsState.NotFound }
        assertEquals(between, lrclib.size)
        assertFalse("but \"Prepare now\" may still look closer", Lyrics.hasLooked(q.key))
        // "Search again" asks in every way there is.
        Lyrics.retry(ctx, q)
        until("begun") { lrclib.size > between }
        until("looked up again") { stateOf(q) == LyricsState.NotFound && !Lyrics.isLookingUp(q.key) }
        assertTrue("${lrclib.size - between} after $asked", lrclib.size - between > 3)
        assertTrue(Lyrics.hasLooked(q.key))
    }

    @Test fun oneThatIsKnownTakesOne() {
        val q = query("Known")
        Lyrics.show(ctx, q)
        until("found") { stateOf(q) is LyricsState.Found }
        assertEquals(1, lrclib.size)
        assertEquals(0, netease.size)
        Lyrics.show(ctx, q)
        assertTrue("shown at once from now on", stateOf(q) is LyricsState.Found)
        assertEquals(1, lrclib.size)
    }

    @Test fun skippingASongDropsItsLookup() {
        val old = query("Slow"); val new = query("Known")
        Lyrics.show(ctx, old)
        until("asked") { lrclib.isNotEmpty() }
        Lyrics.show(ctx, old)
        assertTrue("the same song again is the same lookup", Lyrics.isLookingUp(old.key))
        Lyrics.show(ctx, new)
        assertFalse(Lyrics.isLookingUp(old.key))
        until("the new one's") { stateOf(new) is LyricsState.Found }
        slow.countDown()
        Thread.sleep(300)
        assertEquals("not one more question for the old one", 1, lrclib.count { "Slow" in it })
        assertTrue("nor does it take the card", stateOf(new) is LyricsState.Found)
        assertTrue("and nothing was made up about it", Lyrics.saved(old.key) === Lyrics.Unknown)
    }

    @Test fun scrolledAwayOrGoneItIsDroppedToo() {
        val q = query("Slow")
        Lyrics.show(ctx, q)
        until("asked") { lrclib.isNotEmpty() }
        Lyrics.leave(q.key)
        assertTrue("still that song: it's finished", Lyrics.isLookingUp(q.key))
        Lyrics.leave("another")
        assertFalse(Lyrics.isLookingUp(q.key))
    }

    @Test fun belowTheFoldIsNotInView() {
        val bars = 2000f; val enough = 250f
        assertFalse("not placed, or on the tab next door", lyricsInView(Rect.Zero, bars, enough))
        assertFalse("only its title peeks out over the bars", lyricsInView(Rect(0f, 1850f, 1000f, 2300f), bars, enough))
        assertFalse("behind the bars", lyricsInView(Rect(0f, 2100f, 1000f, 2300f), bars, enough))
        assertTrue("scrolled to", lyricsInView(Rect(0f, 1500f, 1000f, 2300f), bars, enough))
        assertTrue("its end still there", lyricsInView(Rect(0f, 0f, 1000f, 300f), bars, enough))
    }

    @Test fun lyricsWakeForTheNextLineAndNotBefore() {
        val lines = listOf(LyricLine(10_000, "a"), LyricLine(14_000, "b"), LyricLine(14_050, "c"))
        assertEquals("far from it: a look every two seconds", 2_000L, untilNextLine(lines, -1, 0, 1f))
        assertEquals("right after it begins", 948L, untilNextLine(lines, 0, 13_000, 1f))
        assertEquals("twice as fast, half the wait", 478L, untilNextLine(lines, 0, 13_000, 2f))
        assertEquals("never a frantic one", 100L, untilNextLine(lines, 1, 13_990, 1f))
        assertEquals("the last one", 2_000L, untilNextLine(lines, 2, 20_000, 1f))
        // A four-minute song with a line every four seconds: how often it wakes.
        val song = List(60) { LyricLine(it * 4_000L, "x") }
        var t = 0L; var wakes = 0
        while (t < 240_000) { t += untilNextLine(song, Lrc.lineAt(song, t + 60), t, 1f); wakes++ }
        assertTrue("$wakes wake-ups instead of 6000", wakes < 200)
    }
}

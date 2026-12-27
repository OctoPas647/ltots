package com.ltots.app.lyrics

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** LRCLIB against a server on this computer: nothing blocks, and waiting can be cancelled. */
class LrcLibTest {
    private val asked = AtomicInteger()
    private var answer: (Int) -> Pair<Int, String> = { 200 to "[]" }
    private val pool = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = pool
        createContext("/api") { x ->
            val (code, text) = answer(asked.incrementAndGet())
            val b = text.toByteArray()
            x.sendResponseHeaders(code, b.size.toLong())
            x.responseBody.use { it.write(b) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}/api"

    @After fun tearDown() { server.stop(0); pool.shutdownNow() }

    private val song = """[{"trackName":"Song","artistName":"Artist","albumName":"","duration":200,"plainLyrics":"la la"}]"""

    @Test fun aBusyServiceIsAskedOnceMore() = runBlocking {
        answer = { n -> if (n == 1) 429 to "" else 200 to song }
        assertEquals("Song", LrcLib(base, busyWaitMs = 20).search("Artist", "Song").single().title)
        assertEquals(2, asked.get())
        answer = { 503 to "" }
        try {
            LrcLib(base, busyWaitMs = 20).search("Artist", "Song")
            fail("still busy")
        } catch (e: LrcLib.NetworkError) {
            assertTrue(e.message!!, "503" in e.message!!)
        }
        assertEquals(4, asked.get())
    }

    /** The wait before the second try holds no thread: this one, the caller's, goes on meanwhile. */
    @Test fun waitingBlocksNobodyAndCanBeCancelled() = runBlocking {
        answer = { 429 to "" }
        var ticks = 0
        val search = launch { LrcLib(base, busyWaitMs = 60_000).search("Artist", "Song") }
        withTimeout(10_000) { while (asked.get() == 0 || ticks < 20) { delay(5); ticks++ } }
        delay(100)
        withTimeout(2_000) { search.cancelAndJoin() }
        assertEquals("not asked again", 1, asked.get())
    }

    /** More slow lookups at once than Dispatchers.Default has threads don't hold it up. */
    @Test fun slowAnswersStayOffTheDefaultDispatcher() = runBlocking {
        answer = { Thread.sleep(1_500); 200 to "[]" }
        val cores = Runtime.getRuntime().availableProcessors()
        val jobs = List(cores.coerceAtMost(32) + 2) { launch(Dispatchers.Default) { LrcLib(base).search("Artist", "Song") } }
        withTimeout(10_000) { while (asked.get() == 0) delay(5) }
        val t0 = System.nanoTime()
        async(Dispatchers.Default) { }.await()
        assertTrue("Dispatchers.Default was blocked", (System.nanoTime() - t0) / 1_000_000 < 1_000)
        jobs.forEach { it.cancelAndJoin() }
    }

    @Test fun byNameAloneSaysWhenItNeverGotThrough() = runBlocking {
        val q = SongQuery("k", "Song (Sped Up)", "Artist", null, 200_000)
        try {
            LrcLib("http://127.0.0.1:9/api").findLoose(q)
            fail("nobody there")
        } catch (_: LrcLib.NetworkError) {}
        assertEquals("asked, and there's nothing", null, LrcLib(base).findLoose(q))
    }
}

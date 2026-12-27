package com.ltots.app.lyrics

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One slow lookup doesn't hold up another song's, and the same song isn't looked up twice at once. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class LyricsLookupTest {
    private val slow = CountDownLatch(1)
    private val slowAsked = AtomicInteger()
    private val pool = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = pool
        createContext("/api") { x ->
            val name = if ("Slow" in x.requestURI.query) "Slow" else "Quick"
            if (name == "Slow") { slowAsked.incrementAndGet(); slow.await(20, TimeUnit.SECONDS) }
            val b = """{"trackName":"$name Song","artistName":"Artist","albumName":"","duration":100,"syncedLyrics":"[00:10.00] one line\n[00:40.00] another line\n[01:20.00] the last line"}""".toByteArray()
            x.sendResponseHeaders(200, b.size.toLong())
            x.responseBody.use { it.write(b) }
        }
        start()
    }

    private fun query(name: String) = SongQuery("lookup-test-$name", "$name Song", "Artist", null, 100_000)

    @Before fun setUp() {
        Lyrics.init(ApplicationProvider.getApplicationContext())
        Lyrics.api = LrcLib("http://127.0.0.1:${server.address.port}/api")
    }

    @After fun tearDown() {
        slow.countDown()
        server.stop(0)
        pool.shutdownNow()
        Lyrics.api = LrcLib("http://127.0.0.1:9/api")
    }

    @Test fun songsDoNotWaitForEachOther() = runBlocking {
        val first = async(Dispatchers.Default) { Lyrics.fetch(query("Slow")) }
        val same = async(Dispatchers.Default) { Lyrics.fetch(query("Slow")) }
        withTimeout(10_000) { while (slowAsked.get() == 0) delay(5) }
        val quick = withTimeout(10_000) { Lyrics.fetch(query("Quick")) }
        assertEquals(3, quick!!.synced!!.size)
        assertFalse(first.isCompleted)
        slow.countDown()
        assertEquals(3, withTimeout(10_000) { first.await() }!!.synced!!.size)
        assertEquals(first.await(), withTimeout(10_000) { same.await() })
        assertEquals("asked once for both", 1, slowAsked.get())
    }
}

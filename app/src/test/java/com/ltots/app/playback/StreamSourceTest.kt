package com.ltots.app.playback

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.Track
import com.ltots.app.ytm.YtRef
import com.ltots.app.ytm.YtSong
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/** "The music stops after 30 seconds": songs that aren't saved play whole, from wherever YouTube has them now. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class StreamSourceTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var server: HttpServer
    private var song = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val served = AtomicInteger()
    private val lookups = AtomicInteger()
    /** Which path still works: addresses expire. */
    @Volatile private var good = "/1"

    @Before fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { x ->
                if (x.requestURI.path != good || x.requestHeaders.getFirst("X-Song") != "yes") { x.sendResponseHeaders(403, -1); x.close(); return@createContext }
                served.incrementAndGet()
                val from = x.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
                if (from > 0) x.responseHeaders.add("Content-Range", "bytes $from-${song.size - 1}/${song.size}")
                x.sendResponseHeaders(if (from > 0) 206 else 200, (song.size - from).toLong())
                x.responseBody.use { it.write(song, from, song.size - from) }
            }
            start()
        }
        StreamSource.finderForTest = {
            val n = lookups.incrementAndGet()
            StreamSource.Found("http://127.0.0.1:${server.address.port}/$n", mapOf("X-Song" to "yes"), System.currentTimeMillis() + 60_000)
        }
    }

    @After fun tearDown() { StreamSource.finderForTest = null; server.stop(0) }

    private fun read(id: String, from: Long = 0): ByteArray {
        val s = StreamSource.factory(ctx).createDataSource()
        try {
            s.open(DataSpec.Builder().setUri(StreamSource.uri(id)).setPosition(from).build())
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            while (true) { val n = s.read(buf, 0, buf.size); if (n < 0) break; out.write(buf, 0, n) }
            return out.toByteArray()
        } finally {
            s.close()
        }
    }

    @Test fun playsTheWholeSongAndKeepsIt() {
        assertArrayEquals("all of it", song, read("whole"))
        assertEquals(1, lookups.get()); assertEquals(1, served.get())
        // Again, and from the middle: no network, no looking up.
        assertArrayEquals(song, read("whole"))
        assertArrayEquals(song.copyOfRange(100_000, song.size), read("whole", 100_000))
        assertEquals(1, lookups.get()); assertEquals(1, served.get())
    }

    @Test fun anAddressThatStoppedWorkingIsLookedUpAgainOnce() {
        good = "/2"
        assertArrayEquals(song, read("expired"))
        assertEquals(2, lookups.get())
        // Refused both times: that's an error, not an endless round.
        good = "/none"
        val at = lookups.get()
        val e = runCatching { read("refused") }.exceptionOrNull()
        assertTrue("$e", e is IOException)
        assertEquals(at + 2, lookups.get())
    }

    private fun player() = androidx.media3.test.utils.TestExoPlayerBuilder(ctx).setClock(androidx.media3.test.utils.FakeClock(true))
        .setMediaSourceFactory(
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory(StreamSource.factory(ctx)).setLoadErrorHandlingPolicy(StreamSource.patience),
        ).build()

    /** The testers' bug itself: a song of 75 seconds plays for 75 seconds, in a real player. */
    @Test fun theMusicDoesntStopAfterHalfAMinute() {
        val f = java.io.File(ctx.cacheDir, "long.wav").also { com.ltots.app.audio.RealPlayerTest.writeWav(it, 75, sr = 8000) }
        song = f.readBytes()
        val p = player()
        try {
            p.setMediaItem(StreamSource.item(YtSong("seventyfive", "Long", listOf(YtRef("Someone", null)))))
            p.prepare(); p.play()
            for (state in listOf(androidx.media3.common.Player.STATE_READY, androidx.media3.common.Player.STATE_ENDED))
                androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance(p).untilState(state)
            assertEquals(75_000.0, p.duration.toDouble(), 50.0)
            assertEquals("to its very end", p.duration.toDouble(), p.currentPosition.toDouble(), 100.0)
        } finally {
            p.release()
        }
    }

    /** YouTube says no: it's asked once, not over and over, and the message says why. */
    @Test fun aRefusalIsFinal() {
        val no = "ERROR: [youtube] x: Sign in to confirm you’re not a bot. Use --cookies"
        StreamSource.finderForTest = { lookups.incrementAndGet(); throw com.ltots.app.download.WarmYtDlp.Refused(no) }
        val p = player()
        try {
            p.setMediaItem(StreamSource.item(YtSong("no", "No", listOf(YtRef("Someone", null)))))
            p.prepare(); p.play()
            val e = androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance(p).untilPlayerError()
            assertEquals(1, lookups.get())
            assertTrue("sign-in check" in StreamSource.problem("No", e))
        } finally {
            p.release()
        }
        assertTrue("isn't available" in StreamSource.problem("Gone", IOException(com.ltots.app.download.WarmYtDlp.Refused("ERROR: Video unavailable"))))
        assertTrue("connection" in StreamSource.problem("Off", IOException("Unable to resolve host")))
    }

    /** A copy from SoundCloud is a file by the time it's played. */
    @Test fun playsACopyFromElsewhere() {
        val f = java.io.File(ctx.cacheDir, "copy.m4a").apply { writeBytes(song) }
        StreamSource.finderForTest = { StreamSource.Found(Uri.fromFile(f).toString(), emptyMap(), System.currentTimeMillis() + 60_000) }
        assertArrayEquals(song, read("elsewhere"))
        f.delete()
        assertArrayEquals("kept", song, read("elsewhere"))
    }

    /** Only the last few copies are kept: one that's gone is fetched again, not looked for in vain. */
    @Test fun aCopyThatWasClearedAwayIsFetchedAgain() {
        fun copy(n: Int) = java.io.File(ctx.cacheDir, "gone$n.m4a")
        StreamSource.finderForTest = { val n = lookups.incrementAndGet(); copy(n).writeBytes(song); StreamSource.Found(Uri.fromFile(copy(n)).toString(), emptyMap(), System.currentTimeMillis() + 60_000) }
        StreamSource.find(ctx, StreamSource.uri("gone"))
        copy(1).delete()
        assertArrayEquals(song, read("gone"))
        assertEquals(2, lookups.get())
    }

    @Test fun readsWhatYtDlpSays() {
        val later = (System.currentTimeMillis() + 6 * 3_600_000L) / 1000
        val f = StreamSource.read(JSONObject("""{"id":"a","requested_downloads":[{"url":"https://x/v?expire=$later&a=1","http_headers":{"User-Agent":"UA"}}]}"""))!!
        assertEquals("https://x/v?expire=$later&a=1", f.url)
        assertEquals(mapOf("User-Agent" to "UA"), f.headers)
        assertEquals("a little before it ends", later * 1000 - 300_000, f.goodUntil)
        assertEquals("https://y", StreamSource.read(JSONObject("""{"url":"https://y"}"""))!!.url)
        assertNull(StreamSource.read(JSONObject("{}")))
    }

    /** The same song, saved or not: one EQ, one history, and the queue survives LToTS being ended. */
    @Test fun inTheQueueItsTheSameSong() {
        val s = YtSong("abc123", "A Song", listOf(YtRef("Someone", null)), durationSec = 200, thumbUrl = "https://lh3.googleusercontent.com/x=w60-h60")
        val item = StreamSource.item(s)
        val file = Track(5, Uri.parse("content://media/5"), "A Song", "Someone", "", -1, 200_000, null, null, null)
        assertEquals(file.toMediaItem().mediaId, item.mediaId)
        assertEquals("abc123", StreamSource.videoId(item.requestMetadata.mediaUri))
        assertTrue(item.mediaMetadata.artworkUri.toString().endsWith("=w768-h768-l90-rj"))
        assertFalse(StreamSource.isStream(Uri.parse("https://music.youtube.com/")))

        val state = PlaybackStateStore.State(listOf(item), 0, 42_000, false, 0, 1)
        val back = PlaybackStateStore.playable(ctx, PlaybackStateStore.decode(PlaybackStateStore.encode(state))!!)!!
        assertEquals("abc123", StreamSource.videoId(back.items.single().localConfiguration!!.uri))
        assertEquals(42_000, back.positionMs)
    }
}

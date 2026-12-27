package com.ltots.app.identify

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** How Shazam is asked: as one app at a time, in the phone's region, and never in bursts. */
class ShazamTest {
    private val sig = ShazamSignature.from(FloatArray(16_000 * 3) { (Math.sin(it * 0.17) * 0.5).toFloat() })
    private val hit = """{"matches":[{"offset":12.5,"timeskew":0.0,"frequencyskew":0.0}],"track":{"key":"1","title":"New Song","subtitle":"Artist","isrc":"XX1","images":{"coverart":"c"}}}"""

    private class Sent(val url: String, val client: Shazam.Client, val language: String, val atMs: Long)
    private val sent = Collections.synchronizedList(ArrayList<Sent>())

    private fun answer(reply: (Int) -> Shazam.Reply) {
        Shazam.send = { url, client, language, body ->
            assertTrue(JSONObject(body).getJSONObject("signature").getString("uri").startsWith("data:audio"))
            val n = synchronized(sent) { sent += Sent(url, client, language, System.nanoTime() / 1_000_000); sent.size }
            reply(n)
        }
    }

    @Before fun setUp() = Shazam.reset()
    @After fun tearDown() = Shazam.reset()

    @Test fun pathHeadersAndUserAgentBelongTogether() {
        for (c in Shazam.clients) {
            val ios = c.device == "iphone"
            assertEquals(if (ios) "IPHONE" else "ANDROID", c.platform)
            assertTrue(c.userAgent, c.userAgent.startsWith(if (ios) "Shazam/${c.appVersion} CFNetwork" else "Dalvik/"))
        }
        answer { Shazam.Reply(200, hit) }
        val h = Shazam.recognize(sig, "bg", "BG")!!
        assertEquals("New Song", h.title)
        assertEquals("XX1", h.isrc)
        assertTrue(sent[0].url, "/v5/bg/BG/${sent[0].client.device}/" in sent[0].url)
        assertEquals("bg", sent[0].language)
    }

    @Test fun aRefusedClientGivesWayToTheNext() {
        answer { n -> if (n == 1) Shazam.Reply(403) else Shazam.Reply(200, hit) }
        assertEquals("New Song", Shazam.recognize(sig)!!.title)
        assertEquals(Shazam.clients, sent.map { it.client })
        // And the one that works is kept.
        Shazam.recognize(sig)
        assertEquals(Shazam.clients[1], sent.last().client)
        // All refused: an error, not a loop.
        sent.clear()
        answer { Shazam.Reply(401) }
        try { Shazam.recognize(sig); fail() } catch (e: Shazam.ShazamException) { assertEquals(401, e.code) }
        assertEquals(Shazam.clients.size, sent.size)
    }

    @Test fun aRegionWithoutShazamFallsBackToTheUs() {
        answer { n -> if (n == 1) Shazam.Reply(400) else Shazam.Reply(200, """{"matches":[]}""") }
        assertNull(Shazam.recognize(sig, "fr", "AQ"))
        assertTrue(sent[1].url, "/v5/en/US/" in sent[1].url)
    }

    @Test fun thePhonesRegion() {
        assertEquals("bg" to "BG", Shazam.region(Locale.forLanguageTag("bg-BG")))
        assertEquals("ja" to "JP", Shazam.region(Locale.JAPAN))
        assertEquals("he" to "IL", Shazam.region(Locale.forLanguageTag("he-IL")))
        assertEquals("pt" to "BR", Shazam.region(Locale.forLanguageTag("pt-BR")))
        assertEquals("zh" to "TW", Shazam.region(Locale.forLanguageTag("zh-Hant-TW")))
        // Nothing usable: no country, a region number, a language of three letters.
        assertEquals("en" to "US", Shazam.region(Locale.ROOT))
        assertEquals("es" to "US", Shazam.region(Locale.forLanguageTag("es-419")))
        assertEquals("en" to "PH", Shazam.region(Locale.forLanguageTag("fil-PH")))
    }

    @Test fun retryAfterInSecondsOrAsADate() {
        assertEquals(7_000L, Shazam.retryAfterMs("7"))
        assertEquals(30_000L, Shazam.retryAfterMs("Thu, 01 Jan 1970 00:01:00 GMT", now = 30_000))
        assertNull(Shazam.retryAfterMs(null))
        assertNull(Shazam.retryAfterMs("soon"))
    }

    @Test fun aShortPauseIsWaitedOut() = runBlocking {
        answer { n -> if (n == 1) Shazam.Reply(429, retryAfter = "1") else Shazam.Reply(200, hit) }
        assertEquals("New Song", Shazam.ask(sig)!!.title)
        assertEquals(2, sent.size)
        assertTrue("${sent[1].atMs - sent[0].atMs} ms", sent[1].atMs - sent[0].atMs >= 950)
    }

    @Test fun aLongPauseEndsIt() = runBlocking {
        answer { Shazam.Reply(429, retryAfter = "120") }
        repeat(3) { try { Shazam.ask(sig); fail("busy") } catch (_: Shazam.Busy) {} }
        assertEquals("not asked again while it wants quiet", 1, sent.size)
    }

    @Test fun neverMoreThanTwoAtOnceAndSpacedOut(): Unit = runBlocking {
        val now = AtomicInteger()
        val most = AtomicInteger()
        answer {
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            Thread.sleep(600)
            now.decrementAndGet()
            Shazam.Reply(200, """{"matches":[]}""")
        }
        List(5) { async { Shazam.ask(sig) } }.awaitAll()
        assertEquals(5, sent.size)
        assertTrue("${most.get()} at once", most.get() <= 2)
        sent.map { it.atMs }.sorted().zipWithNext { a, b -> assertTrue("${b - a} ms apart", b - a >= 300) }
    }
}

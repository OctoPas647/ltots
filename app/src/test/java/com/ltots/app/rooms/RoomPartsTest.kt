package com.ltots.app.rooms

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The room's pieces that are Android's own: frames on a stream, pairing. (The rest: `:shared`.) */
class RoomPartsTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- frames ----------------------------------------------------------------------------

    @Test fun wireFrames() {
        val buf = ByteArrayOutputStream()
        val out = DataOutputStream(buf)
        RoomWire.writeJson(out, RoomWire.STATE, org.json.JSONObject().put("mode", "SPEAKERS"))
        RoomWire.write(out, RoomWire.AUDIO, byteArrayOf(1, 2, 3))
        val input = DataInputStream(ByteArrayInputStream(buf.toByteArray()))
        val a = RoomWire.read(input)!!
        assertEquals(RoomWire.STATE, a.type)
        assertEquals("SPEAKERS", a.json().getString("mode"))
        val b = RoomWire.read(input)!!
        assertArrayEquals(byteArrayOf(1, 2, 3), b.payload)
        assertNull(RoomWire.read(input))
    }

    /** The bytes every version of LToTS has sent, and nothing read from a stream that's broken. */
    @Test fun frameBytesOnTheStream() {
        val buf = ByteArrayOutputStream()
        RoomWire.write(DataOutputStream(buf), RoomWire.AUDIO, byteArrayOf(7, 8))
        assertArrayEquals(byteArrayOf(20, 0, 0, 0, 2, 7, 8), buf.toByteArray())
        fun read(vararg b: Int) = RoomWire.read(DataInputStream(ByteArrayInputStream(ByteArray(b.size) { b[it].toByte() })))
        assertThrows(IOException::class.java) { read(20, 0xFF, 0xFF, 0xFF, 0xFF) }
        assertThrows(IOException::class.java) { read(20, 0, 0x40, 0, 1) }
        assertThrows(IOException::class.java) { read(20, 0, 0, 0, 5, 1, 2) }
        assertThrows(IOException::class.java) { read(20, 0, 0) }
    }

    // ---- pairing ----------------------------------------------------------------------------

    @Test fun bothPhonesShowTheSameCodeAndAnIntruderCannotMatchIt() {
        val a = RoomCrypto.newKeyPair()
        val b = RoomCrypto.newKeyPair()
        val m = RoomCrypto.newKeyPair() // someone in the middle
        val na = RoomCrypto.nonce(); val nb = RoomCrypto.nonce()
        val sa = RoomCrypto.shared(a.private, b.public)
        val sb = RoomCrypto.shared(b.private, a.public)
        assertArrayEquals(sa, sb)
        val codeA = RoomCrypto.pairingCode(sa, na, nb)
        assertEquals(codeA, RoomCrypto.pairingCode(sb, nb, na))
        assertEquals(4, codeA.length)
        val sm = RoomCrypto.shared(a.private, m.public)
        assertNotEquals(codeA, RoomCrypto.pairingCode(sm, na, nb))
        // Each phone's proof only checks out for its own id.
        val mac = RoomCrypto.authMac(sa, "aaaa", na, nb)
        assertArrayEquals(mac, RoomCrypto.authMac(sb, "aaaa", nb, na))
        assertTrue(!mac.contentEquals(RoomCrypto.authMac(sb, "bbbb", nb, na)))
    }

    /** Two phones over a real socket: the code once, then they know each other. */
    @Test fun handshakeAsksOnceThenRemembers() {
        val ida = RoomIdentity(tmp.newFolder("a"), "Xiaomi")
        val idb = RoomIdentity(tmp.newFolder("b"), "Nothing")
        val pool = Executors.newFixedThreadPool(2)
        fun meet(): Triple<Hello?, Hello?, Int> {
            var asked = 0
            val server = ServerSocket(0)
            val fb = pool.submit<Hello?> {
                server.accept().use { s -> RoomLink.handshake(s, idb, "node", 1, { _, _ -> synchronized(this) { asked++ }; true }) }
            }
            val ha = Socket("127.0.0.1", server.localPort).use { s ->
                RoomLink.handshake(s, ida, "main", 2, { _, _ -> synchronized(this) { asked++ }; true })
            }
            val hb = fb.get(10, TimeUnit.SECONDS)
            server.close()
            return Triple(ha, hb, asked)
        }
        val (ha, hb, asked) = meet()
        assertNotNull(ha); assertNotNull(hb)
        assertEquals("node", ha!!.role)
        assertEquals("main", hb!!.role)
        assertEquals(idb.id, ha.peer.id)
        assertEquals("Nothing", ha.peer.name)
        assertEquals("both phones show the code the first time", 2, asked)
        val (ha2, hb2, asked2) = meet()
        assertNotNull(ha2); assertNotNull(hb2)
        assertEquals("no code once paired", 0, asked2)
        // Remembered on disk too.
        assertTrue(RoomIdentity(tmp.root.resolve("a"), "Xiaomi").isTrusted(idb.id, idb.publicKey))
        pool.shutdownNow()
    }

    @Test fun refusedCodeMeansNoLink() {
        val ida = RoomIdentity(tmp.newFolder("a"), "A")
        val idb = RoomIdentity(tmp.newFolder("b"), "B")
        val pool = Executors.newSingleThreadExecutor()
        val server = ServerSocket(0)
        val fb = pool.submit<Hello?> { server.accept().use { s -> RoomLink.handshake(s, idb, "node", 1, { _, _ -> false }) } }
        // The refusing phone hangs up without reading the rest: depending on the system (Windows) and
        // the moment, that's a "no" or a broken connection here. No link either way.
        val ha = try {
            Socket("127.0.0.1", server.localPort).use { s -> RoomLink.handshake(s, ida, "main", 2, { _, _ -> true }) }
        } catch (_: java.net.SocketException) {
            null
        }
        assertNull(ha)
        assertNull(fb.get(10, TimeUnit.SECONDS))
        assertTrue(!ida.isTrusted(idb.id, idb.publicKey))
        server.close()
        pool.shutdownNow()
    }
}

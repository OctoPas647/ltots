package com.ltots.app.rooms

import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** What goes over the wire: audio packets, frames and clock pings. */
class RoomWireTest {
    @Test fun audioPacketRoundTrips24Bit() {
        val frames = 960
        val src = FloatArray(frames * 2) { i -> (sin(i * 0.013) * 0.9).toFloat() }
        src[0] = 1.5f // clipped
        src[1] = -1f
        val bytes = AudioPacket.encode(77, 12_345L, 9_000_000_000L, 48000, 2, src, 0, frames, gain = 1f)
        val c = AudioPacket.decode(bytes)
        assertEquals(77, c.epoch)
        assertEquals(12_345L, c.startFrame)
        assertEquals(9_000_000_000L, c.groupNs)
        assertEquals(48000, c.sampleRate)
        assertEquals(2, c.channels)
        assertEquals(frames, c.frames)
        assertEquals(9_000_000_000L + 20_000_000L, c.endNs)
        assertEquals(1f, c.samples[0], 1e-6f)
        assertEquals(-1f, c.samples[1], 1e-6f)
        // Half a 24-bit step at most.
        for (i in 2 until src.size) assertEquals(src[i], c.samples[i], 6.5e-8f)
    }

    /** Byte for byte what every version of LToTS sends: phones of different versions share rooms. */
    @Test fun audioPacketBytes() {
        val bytes = AudioPacket.encode(-2, 12_345_678_901L, 9_000_000_000_123L, 48000, 2, floatArrayOf(9f, 0f, 1f, -1f, 0.5f, -0.25f, 1.5f), 1, 3)
        val header = "feffffff351cdcdf020000007b90cd792f08000080bb00000203000000"
        val samples = "000000ffff7f0000800000400000e0ffff7f"
        assertEquals(header + samples, bytes.toHexString())
        assertEquals(-2, AudioPacket.decode(bytes).epoch)
        // Something that isn't a number is silence, not a crash.
        assertEquals(0f, AudioPacket.decode(AudioPacket.encode(0, 0, 0, 48000, 1, floatArrayOf(Float.NaN), 0, 1)).samples[0])
    }

    @Test fun badAudioPacketsAreRefused() {
        val good = AudioPacket.encode(1, 0, 0, 48000, 2, FloatArray(20), 0, 10)
        assertFailsWith<IllegalArgumentException> { AudioPacket.decode(good.copyOf(good.size - 1)) }
        assertFailsWith<IllegalArgumentException> { AudioPacket.decode(good.copyOf(10)) }
        assertFailsWith<IllegalArgumentException> { AudioPacket.decode(good.copyOf().also { it[24] = 0 }) } // no channels
        // More frames than the packet holds, up to numbers that overflow.
        for (hi in listOf(0x01, 0x2B, 0x40, 0x7F, 0xFF)) {
            assertFailsWith<IllegalArgumentException> { AudioPacket.decode(good.copyOf().also { it[28] = hi.toByte() }) }
        }
    }

    // ---- frames ----------------------------------------------------------------------------

    @Test fun frameHeaders() {
        assertContentEquals(byteArrayOf(20, 0, 1, 2, 3), RoomWire.header(RoomWire.AUDIO, 0x010203))
        val h = RoomWire.header(RoomWire.BYE, 1234)
        assertEquals(RoomWire.HEADER_SIZE, h.size)
        assertEquals(RoomWire.BYE, RoomWire.typeOf(h))
        assertEquals(1234, RoomWire.lengthOf(h))
        assertEquals(RoomWire.MAX_FRAME, RoomWire.lengthOf(RoomWire.header(1, RoomWire.MAX_FRAME)))
        assertEquals(-1, RoomWire.lengthOf(RoomWire.header(1, RoomWire.MAX_FRAME + 1)))
        assertEquals(-1, RoomWire.lengthOf(RoomWire.header(1, -5)))
    }

    // ---- the clock ping ----------------------------------------------------------------------

    @Test fun clockPackets() {
        val token = 0x1234_5678_9ABCL
        val req = ClockPacket.request(token, 5, 111L)
        assertNull(ClockPacket.reply(req, req.size, token + 1, 1, 2), "wrong token is ignored")
        val rep = ClockPacket.reply(req, req.size, token, 222L, 333L)!!
        val r = ClockPacket.parseReply(rep, rep.size, token)!!
        assertEquals(5, r.seq); assertEquals(111L, r.t0); assertEquals(222L, r.t1); assertEquals(333L, r.t2)
    }

    @Test fun clockPacketBytes() {
        val token = -0x0123_4567_89AB_CDEFL
        val req = ClockPacket.request(token, 5, 111_222_333_444L)
        assertEquals("4c54434bfedcba98765432110000000500000019e55e2004", req.toHexString())
        // The main answers out of a bigger buffer, with whatever was in it before.
        val buf = ByteArray(64) { 0x55 }
        req.copyInto(buf)
        val reply = ClockPacket.reply(buf, req.size, token, 222L, -333L)!!
        assertEquals("4c54434bfedcba98765432110000000500000019e55e200400000000000000defffffffffffffeb3", reply.toHexString())
        assertNull(ClockPacket.reply(buf, req.size - 1, token, 1, 2), "too short")
        assertNull(ClockPacket.parseReply(reply, reply.size - 1, token), "too short")
        assertNull(ClockPacket.parseReply(reply, reply.size, token + 1), "someone else's")
    }
}

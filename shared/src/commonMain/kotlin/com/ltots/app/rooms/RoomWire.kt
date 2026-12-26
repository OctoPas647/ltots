package com.ltots.app.rooms

import com.ltots.app.platform.ByteReader
import com.ltots.app.platform.ByteWriter
import kotlin.math.floor

/**
 * What the phones say to each other over the room's TCP link: length-prefixed frames, each a
 * one-byte type and a payload. Control messages are small JSON objects; audio is binary
 * ([AudioPacket]).
 *
 * A frame is its type (1 byte), the payload's length (4 bytes, big-endian) and the payload.
 * Reading and writing them on a socket is each platform's own (Android: RoomWireIo.kt).
 */
object RoomWire {
    const val VERSION = 1

    // Handshake
    const val HELLO = 1
    const val PAIR_OK = 3
    const val PAIR_NO = 4
    const val AUTH = 5
    const val WELCOME = 6

    // Running room
    /** Main → all: the room's state (mode, members, who plays, now playing). */
    const val STATE = 10
    /** Node → main: this phone's status (earbuds link, output, sync). */
    const val REPORT = 11
    /** Main → all: a piece of the music. */
    const val AUDIO = 20
    /** Main → all: forget queued music from this group time on (pause, seek, skip). */
    const val CUT = 21
    /** Node → main: play / pause / next / previous / switch earbuds now / settings. */
    const val CONTROL = 30
    /** Main → all: the calibration's schedule of chirps. */
    const val CAL_PLAN = 40
    /** Listening phone → main: what it heard. */
    const val CAL_RESULT = 42
    /** Main → one node: change your latency adjustment by this much / to this value. */
    const val ADJUST = 43
    /** Main → one node: play to these outputs (empty: the phone's usual one). */
    const val OUTPUTS = 44
    /** Main → one phone: record the music from / to these group times and compare (no whistle). */
    const val MUSIC_CHECK = 45
    /** That phone → main: the speakers it heard in the music. */
    const val MUSIC_RESULT = 46
    /** Node → main: "make me the main". */
    const val MAIN_REQUEST = 50
    /** Old main → new main: everything needed to carry on playing. */
    const val MAIN_HANDOFF = 51
    /** Old main → everyone: the main is moving to this phone at this time. */
    const val NEW_MAIN = 52
    /** New main → old main: ready to start at this group time (the old one plays until then). */
    const val MAIN_READY = 53
    const val BYE = 60

    /** Frames bigger than this are refused (a bad or hostile peer). */
    const val MAX_FRAME = 4 * 1024 * 1024

    /** What goes before a frame's payload: its type and length. */
    const val HEADER_SIZE = 1 + 4

    class Frame(val type: Int, val payload: ByteArray)

    /** The [HEADER_SIZE] bytes that announce a payload of [length] bytes. */
    fun header(type: Int, length: Int): ByteArray =
        ByteWriter(ByteArray(HEADER_SIZE)).byte(type).int(length).bytes

    /** The type a [header] announces. */
    fun typeOf(header: ByteArray): Int = ByteReader(header).byte()

    /** The payload length a [header] announces, or -1 if it's one to refuse (hang up then). */
    fun lengthOf(header: ByteArray): Int = ByteReader(header, pos = 1).int().let { if (it in 0..MAX_FRAME) it else -1 }
}

/**
 * One piece of the music on its way to the other phones: 24-bit PCM (more than any Bluetooth
 * link carries) with the group time its first frame is to be heard at.
 */
class AudioChunk(
    /** Changes at every flush (seek, skip, new main): older pieces are stale. */
    val epoch: Int,
    /** Frame number of the first frame within its epoch. */
    val startFrame: Long,
    /** Group time (ns) at which the first frame is to be heard. */
    val groupNs: Long,
    val sampleRate: Int,
    val channels: Int,
    /** Interleaved samples, frames × channels. */
    val samples: FloatArray,
) {
    val frames: Int get() = samples.size / channels
    /** Group time just after the last frame. */
    val endNs: Long get() = groupNs + frames * 1_000_000_000L / sampleRate
}

object AudioPacket {
    private const val HEADER = 4 + 8 + 8 + 4 + 1 + 4

    /** [frames] frames from [src] at [offset] (in samples), scaled by [gain]. */
    fun encode(
        epoch: Int, startFrame: Long, groupNs: Long, sampleRate: Int, channels: Int,
        src: FloatArray, offset: Int, frames: Int, gain: Float = 1f,
    ): ByteArray {
        val n = frames * channels
        val bytes = ByteArray(HEADER + n * 3)
        ByteWriter(bytes, littleEndian = true)
            .int(epoch).long(startFrame).long(groupNs).int(sampleRate).byte(channels).int(frames)
        var p = HEADER
        for (i in 0 until n) {
            val v = (src[offset + i] * gain).coerceIn(-1f, 1f)
            // Rounded in double, so it's exact, the same on every platform, and silence for a NaN.
            val s = floor(v * 8_388_608f + 0.5).toInt().coerceIn(-8_388_608, 8_388_607)
            bytes[p] = s.toByte()
            bytes[p + 1] = (s shr 8).toByte()
            bytes[p + 2] = (s shr 16).toByte()
            p += 3
        }
        return bytes
    }

    fun decode(bytes: ByteArray): AudioChunk {
        require(bytes.size >= HEADER) { "Short audio packet" }
        val b = ByteReader(bytes, littleEndian = true)
        val epoch = b.int()
        val startFrame = b.long()
        val groupNs = b.long()
        val rate = b.int()
        val channels = b.byte()
        val frames = b.int()
        // (A frame takes at least 3 bytes, so more frames than bytes is nonsense too big to multiply.)
        require(channels in 1..8 && rate in 8000..384000 && frames in 0..bytes.size) { "Bad audio header" }
        val n = frames * channels
        require(bytes.size >= HEADER + n * 3) { "Short audio packet" }
        val out = FloatArray(n)
        var p = HEADER
        for (i in 0 until n) {
            // Sign-extend the 24-bit sample.
            val s = (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or (bytes[p + 2].toInt() shl 16)
            out[i] = s / 8_388_608f
            p += 3
        }
        return AudioChunk(epoch, startFrame, groupNs, rate, channels, out)
    }
}

/** The clock ping over UDP (see [ClockEstimator]). */
object ClockPacket {
    const val MAGIC = 0x4C54434B // "LTCK"
    const val REQUEST_SIZE = 4 + 8 + 4 + 8
    const val REPLY_SIZE = REQUEST_SIZE + 16

    fun request(token: Long, seq: Int, t0: Long): ByteArray =
        ByteWriter(ByteArray(REQUEST_SIZE)).int(MAGIC).long(token).int(seq).long(t0).bytes

    /** The main's answer: the request with its receive and send times appended. */
    fun reply(request: ByteArray, length: Int, token: Long, t1: Long, t2: Long): ByteArray? {
        if (length < REQUEST_SIZE || !isOurs(request, token)) return null
        return ByteWriter(request.copyOf(REPLY_SIZE), pos = REQUEST_SIZE).long(t1).long(t2).bytes
    }

    class Reply(val seq: Int, val t0: Long, val t1: Long, val t2: Long)

    fun parseReply(bytes: ByteArray, length: Int, token: Long): Reply? {
        if (length < REPLY_SIZE || !isOurs(bytes, token)) return null
        val b = ByteReader(bytes, pos = 4 + 8)
        val seq = b.int()
        val t0 = b.long()
        return Reply(seq, t0, b.long(), b.long())
    }

    private fun isOurs(packet: ByteArray, token: Long): Boolean =
        ByteReader(packet).let { it.int() == MAGIC && it.long() == token }
}

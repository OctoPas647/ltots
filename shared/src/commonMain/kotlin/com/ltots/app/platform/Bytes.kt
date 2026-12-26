package com.ltots.app.platform

/** Writes numbers into [bytes] one after the other, from [pos] on. */
internal class ByteWriter(val bytes: ByteArray, var pos: Int = 0, private val littleEndian: Boolean = false) {
    fun byte(v: Int) = apply { bytes[pos++] = v.toByte() }
    fun int(v: Int) = number(v.toLong(), 4)
    fun long(v: Long) = number(v, 8)

    private fun number(v: Long, size: Int) = apply {
        for (i in 0 until size) bytes[pos + i] = (v shr shift(i, size)).toByte()
        pos += size
    }

    private fun shift(i: Int, size: Int) = 8 * if (littleEndian) i else size - 1 - i
}

/** Reads numbers out of [bytes] one after the other, from [pos] on. */
internal class ByteReader(private val bytes: ByteArray, var pos: Int = 0, private val littleEndian: Boolean = false) {
    /** 0..255. */
    fun byte(): Int = bytes[pos++].toInt() and 0xFF
    fun int(): Int = number(4).toInt()
    fun long(): Long = number(8)

    private fun number(size: Int): Long {
        var v = 0L
        for (i in 0 until size) {
            val at = pos + if (littleEndian) size - 1 - i else i
            v = (v shl 8) or (bytes[at].toLong() and 0xFF)
        }
        pos += size
        return v
    }
}

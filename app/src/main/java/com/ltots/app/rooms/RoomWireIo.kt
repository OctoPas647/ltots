package com.ltots.app.rooms

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

// [RoomWire]'s frames on a socket, and their JSON as Android reads it.

fun RoomWire.write(out: DataOutputStream, type: Int, payload: ByteArray) {
    synchronized(out) {
        out.write(header(type, payload.size))
        out.write(payload)
        out.flush()
    }
}

fun RoomWire.writeJson(out: DataOutputStream, type: Int, json: JSONObject) =
    write(out, type, json.toString().toByteArray(Charsets.UTF_8))

fun RoomWire.Frame.json(): JSONObject = JSONObject(String(payload, Charsets.UTF_8))

/** The next frame, or null at the end of the stream. */
fun RoomWire.read(input: DataInputStream): RoomWire.Frame? {
    val header = ByteArray(RoomWire.HEADER_SIZE)
    try {
        header[0] = input.readByte()
    } catch (e: EOFException) {
        return null
    }
    input.readFully(header, 1, header.size - 1)
    val len = lengthOf(header)
    if (len < 0) throw IOException("Bad frame length")
    val buf = ByteArray(len)
    input.readFully(buf)
    return RoomWire.Frame(typeOf(header), buf)
}

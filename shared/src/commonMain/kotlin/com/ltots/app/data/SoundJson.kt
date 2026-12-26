package com.ltots.app.data

import com.ltots.app.audio.EqBand
import com.ltots.app.audio.EqDefaults
import com.ltots.app.audio.EqState
import com.ltots.app.audio.FilterType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * How an EQ and a song's sound are written down: in saved files, in exported ones, and between
 * phones in a room. The one place that knows, on every platform (Android's `Json` wraps it).
 */
object SoundJson {
    fun eq(e: EqState): JsonObject = jsonOf(
        "enabled" to e.enabled,
        "preamp" to e.preampDb.toDouble(),
        "auto" to e.autoHeadroom,
        "bands" to JsonArray(e.bands.map { b ->
            jsonOf(
                "type" to b.type.name, "f" to b.freqHz.toDouble(), "g" to b.gainDb.toDouble(),
                "q" to b.q.toDouble(), "on" to b.enabled,
            )
        }),
    )

    /** The bands get new ids. Anything missing has its usual value. */
    fun eq(o: JsonObject): EqState = EqState(
        enabled = o.bool("enabled") ?: true,
        bands = o.array("bands").orEmpty().map { band(it.jsonObject) },
        preampDb = o.float("preamp") ?: 0f,
        autoHeadroom = o.bool("auto") ?: true,
    )

    private fun band(b: JsonObject) = EqBand(
        id = EqDefaults.newId(),
        type = FilterType.entries.firstOrNull { it.name == b.text("type") } ?: FilterType.PEAK,
        freqHz = b.float("f") ?: 1000f,
        gainDb = b.float("g") ?: 0f,
        q = b.float("q") ?: 1f,
        enabled = b.bool("on") ?: true,
    )

    /** What the song leaves to the defaults isn't written. */
    fun profile(p: SongProfile): JsonObject = jsonOf(
        "eq" to p.eq?.let { eq(it) }, "pitch" to p.pitchCents, "speed" to p.speed?.toDouble(), "tape" to p.tape,
    )

    fun profile(o: JsonObject): SongProfile = SongProfile(
        eq = o.obj("eq")?.let { eq(it) },
        pitchCents = o.int("pitch"), speed = o.float("speed"), tape = o.bool("tape"),
    )

    // ---- as text (iOS) -----------------------------------------------------------------------

    fun encodeEq(e: EqState): String = eq(e).toString()
    fun encodeProfile(p: SongProfile): String = profile(p).toString()

    /** Null when [text] isn't an EQ (damaged). */
    fun decodeEq(text: String): EqState? = parse(text) { eq(it) }

    /** Null when [text] isn't a song's sound (damaged). */
    fun decodeProfile(text: String): SongProfile? = parse(text) { profile(it) }

    private fun <T> parse(text: String, read: (JsonObject) -> T): T? = try {
        read(Json.parseToJsonElement(text).jsonObject)
    } catch (_: IllegalArgumentException) {
        null
    }
}

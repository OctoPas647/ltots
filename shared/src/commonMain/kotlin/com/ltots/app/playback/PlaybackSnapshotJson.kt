package com.ltots.app.playback

import com.ltots.app.data.array
import com.ltots.app.data.bool
import com.ltots.app.data.int
import com.ltots.app.data.jsonOf
import com.ltots.app.data.long
import com.ltots.app.data.obj
import com.ltots.app.data.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A [PlaybackSnapshot] as the text of a file. */
object PlaybackSnapshotJson {
    private const val VERSION = 1

    fun encode(s: PlaybackSnapshot): String = jsonOf(
        "v" to VERSION,
        "index" to s.currentIndex,
        "pos" to s.positionMs,
        "shuffle" to s.shuffleModeEnabled,
        "repeat" to s.repeatMode.code,
        "savedAt" to s.savedAtWallMs,
        "items" to JsonArray(s.items.map(::itemJson)),
    ).toString()

    /**
     * The snapshot in [text], or null when it holds no song that can be played. One damaged song
     * doesn't cost the rest of the queue. Throws IllegalArgumentException when [text] isn't JSON at
     * all (half a file).
     */
    @Throws(IllegalArgumentException::class)
    fun decode(text: String): PlaybackSnapshot? {
        val o = Json.parseToJsonElement(text) as? JsonObject ?: return null
        val saved = o.array("items")?.map(::itemOf) ?: return null
        val items = saved.filterNotNull()
        if (items.isEmpty()) return null
        return PlaybackSnapshot(
            items = items,
            currentIndex = saved.take((o.int("index") ?: 0).coerceAtLeast(0)).count { it != null }.coerceAtMost(items.size - 1),
            positionMs = (o.long("pos") ?: 0L).coerceAtLeast(0L),
            shuffleModeEnabled = o.bool("shuffle") ?: false,
            repeatMode = RepeatMode.of(o.int("repeat") ?: 0),
            savedAtWallMs = o.long("savedAt") ?: 0L,
        )
    }

    private fun itemJson(it: SavedQueueItem): JsonObject = jsonOf(
        "id" to it.id, "uri" to it.uri, "title" to it.title, "artist" to it.artist, "album" to it.album,
        "art" to it.artworkUri, "dur" to it.durationMs, "extras" to it.extras?.let(::extrasJson),
    )

    /** Null for a damaged song. */
    private fun itemOf(e: JsonElement): SavedQueueItem? {
        val o = e as? JsonObject ?: return null
        return SavedQueueItem(
            id = o.text("id") ?: "",
            uri = o.text("uri") ?: return null,
            title = o.text("title"), artist = o.text("artist"), album = o.text("album"),
            artworkUri = o.text("art"),
            durationMs = o.long("dur"),
            extras = o.obj("extras")?.let(::extrasOf),
        )
    }

    /** Each value with its type, so a Long comes back a Long (JSON alone can't tell it from an Int). */
    private fun extrasJson(extras: Map<String, Any>): JsonObject = jsonOf(
        *extras.mapNotNull { (key, v) ->
            when (v) {
                is String -> typed("s", v)
                is Boolean -> typed("b", v)
                is Int -> typed("i", v)
                is Long -> typed("l", v)
                // As text: JSON has no way to write infinity or "not a number".
                is Float -> typed("f", v.toString())
                is Double -> typed("d", v.toString())
                else -> null // pictures and the like aren't worth keeping
            }?.let { key to it }
        }.toTypedArray()
    )

    private fun typed(type: String, value: Any) = jsonOf("t" to type, "v" to value)

    private fun extrasOf(o: JsonObject): Map<String, Any> = buildMap {
        for (key in o.keys) {
            val e = o.obj(key) ?: continue
            when (e.text("t")) {
                "s" -> e.text("v")
                "b" -> e.bool("v")
                "i" -> e.int("v")
                "l" -> e.long("v")
                "f" -> e.text("v")?.toFloatOrNull()
                "d" -> e.text("v")?.toDoubleOrNull()
                else -> null
            }?.let { put(key, it) }
        }
    }
}

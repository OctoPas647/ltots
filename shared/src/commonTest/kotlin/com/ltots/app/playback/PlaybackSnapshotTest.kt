package com.ltots.app.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The saved queue: everything comes back as it was, and a damaged file never does harm. */
class PlaybackSnapshotTest {
    private fun song(n: Int) = SavedQueueItem(
        id = "song:$n", uri = "file:///music/song$n.mp3", title = "Title $n “ü” \"q\"", artist = "Artist $n", album = "Album $n",
        artworkUri = "content://art/$n", durationMs = 200_000L + n,
        extras = mapOf("trackId" to 5_000_000_000L + n, "small" to n, "id" to 12L, "text" to "t\n$n", "flag" to true, "speed" to 1.25f, "gain" to Double.NEGATIVE_INFINITY),
    )

    private fun snapshot(vararg items: SavedQueueItem, index: Int = 0) =
        PlaybackSnapshot(items.toList(), index, 83_417L, shuffleModeEnabled = true, repeatMode = RepeatMode.ALL, savedAtWallMs = 1_700_000_000_000L)

    @Test fun everythingComesBackWithItsType() {
        val s = snapshot(song(1), song(2), SavedQueueItem("bare", "https://example.com/a.mp3"), index = 2)
        assertEquals(s, PlaybackSnapshotJson.decode(PlaybackSnapshotJson.encode(s)))
    }

    /** A file the Android app wrote before this code was shared: updating keeps the queue. */
    @Test fun readsOlderFiles() {
        val s = PlaybackSnapshotJson.decode(
            """{"v":1,"index":1,"pos":1234,"shuffle":false,"repeat":1,"savedAt":17,"items":[{"id":"a","uri":"file:\/\/\/a.mp3"},""" +
                """{"id":"b","uri":"content:\/\/media\/external\/audio\/media\/7","title":"B","dur":1000,"extras":{"trackId":{"t":"l","v":7},"g":{"t":"f","v":"1.5"}}}]}"""
        )
        assertEquals(
            PlaybackSnapshot(
                listOf(
                    SavedQueueItem("a", "file:///a.mp3"),
                    SavedQueueItem("b", "content://media/external/audio/media/7", title = "B", durationMs = 1000, extras = mapOf("trackId" to 7L, "g" to 1.5f)),
                ),
                1, 1234, false, RepeatMode.ONE, 17,
            ),
            s,
        )
    }

    @Test fun whatCantBeKeptIsLeftOut() {
        val s = snapshot(song(1).copy(extras = mapOf("picture" to listOf(1, 2), "n" to 1)))
        assertEquals(mapOf<String, Any>("n" to 1), PlaybackSnapshotJson.decode(PlaybackSnapshotJson.encode(s))!!.items[0].extras)
        // A song that can't be played again (no address) doesn't move the place in the queue.
        val b = PlaybackSnapshotJson.decode(PlaybackSnapshotJson.encode(snapshot(song(1).copy(uri = null), song(2), song(3), index = 2)))!!
        assertEquals("song:3", b.items[b.currentIndex].id)
    }

    @Test fun damagedFiles() {
        for (half in listOf("", "{", "{\"v\":1,\"items\":[{\"id\":\"a\",\"uri\":\"file:///a")) {
            assertFailsWith<IllegalArgumentException>(half) { PlaybackSnapshotJson.decode(half) }
        }
        for (empty in listOf("[]", "null", "{}", "{\"items\":[]}", "{\"items\":[{\"id\":\"no address\"},7]}")) {
            assertNull(PlaybackSnapshotJson.decode(empty), empty)
        }
        val odd = PlaybackSnapshotJson.decode("""{"index":99,"pos":-5,"repeat":7,"items":[{"uri":"a"},null,{"uri":"b"}]}""")!!
        assertEquals(PlaybackSnapshot(listOf(SavedQueueItem("", "a"), SavedQueueItem("", "b")), 1, 0, false, RepeatMode.OFF, 0), odd)
    }

    @Test fun carriesOnWithoutTheSongsThatAreGone() {
        val at = ResumePoint(2, 60_000)
        assertEquals(at, at.without(listOf(true, true, true, true)))
        assertEquals(ResumePoint(1, 60_000), at.without(listOf(false, true, true, true)))
        assertEquals(ResumePoint(1, 0), at.without(listOf(false, true, false, true)), "this song is gone: the next one, from its start")
        assertEquals(ResumePoint(0, 0), at.without(listOf(false, true, false, false)), "nothing after it: from the top")
        assertNull(at.without(listOf(false, false, false, false)))
        assertNull(at.without(emptyList()))
    }

    /** Media3's numbers (Player.REPEAT_MODE_*), which older files hold too. */
    @Test fun repeatModeNumbers() {
        assertEquals(listOf(0, 1, 2), listOf(RepeatMode.OFF, RepeatMode.ONE, RepeatMode.ALL).map { it.code })
        assertEquals(RepeatMode.OFF, RepeatMode.of(-1))
    }
}

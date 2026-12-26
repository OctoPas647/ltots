package com.ltots.app.data

import com.ltots.app.audio.EqBand
import com.ltots.app.audio.EqState
import com.ltots.app.audio.FilterType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An EQ and a song's sound as text: what's saved on one phone is read the same on any other. */
class SoundJsonTest {
    private val eq = EqState(
        enabled = false, preampDb = -2.5f, autoHeadroom = false,
        bands = listOf(EqBand(1, FilterType.LOW_SHELF, 105f, 3.3f, 0.7f), EqBand(2, FilterType.HIGH_PASS, 31.2f, 0f, 1f, enabled = false)),
    )

    private fun EqState.noIds() = copy(bands = bands.map { it.copy(id = 0) })

    @Test fun everythingComesBackExactly() {
        val back = SoundJson.decodeEq(SoundJson.encodeEq(eq))!!
        assertEquals(eq.noIds(), back.noIds())
        assertEquals(2, back.bands.map { it.id }.toSet().size)
        val p = SongProfile(eq, pitchCents = -150, speed = 1.1f, tape = true)
        val b = SoundJson.decodeProfile(SoundJson.encodeProfile(p))!!
        assertEquals(p.copy(eq = p.eq!!.noIds()), b.copy(eq = b.eq!!.noIds()))
    }

    @Test fun onlyWhatTheSongChangesIsWritten() {
        assertEquals("""{"pitch":100}""", SoundJson.encodeProfile(SongProfile(pitchCents = 100)))
        assertEquals("{}", SoundJson.encodeProfile(SongProfile()))
        assertTrue(SongProfile().isEmpty)
        assertFalse(SongProfile(tape = false).isEmpty)
    }

    /** A file as the Android app writes it (whole numbers without a decimal point). */
    @Test fun readsAndroidsFiles() {
        val p = SoundJson.decodeProfile(
            """{"eq":{"enabled":true,"preamp":0,"auto":true,"bands":[{"type":"PEAK","f":1000,"g":6,"q":0.699999988079071,"on":true}]},"pitch":-200,"speed":1.25,"tape":false}"""
        )!!
        assertEquals(EqState(bands = listOf(EqBand(0, FilterType.PEAK, 1000f, 6f, 0.7f))), p.eq!!.noIds())
        assertEquals(-200, p.pitchCents)
        assertEquals(1.25f, p.speed)
        assertEquals(false, p.tape)
    }

    @Test fun missingOrUnknownValuesAreTheUsualOnes() {
        assertEquals(EqState(bands = emptyList()), SoundJson.decodeEq("{}"))
        val b = SoundJson.decodeEq("""{"bands":[{"type":"FROM_THE_FUTURE"}],"extra":[1]}""")!!.bands.single()
        assertEquals(EqBand(b.id, FilterType.PEAK, 1000f, 0f, 1f), b)
        assertEquals(SongProfile(), SoundJson.decodeProfile("""{"eq":null,"pitch":null}"""))
    }

    @Test fun damagedTextIsNothing() {
        for (bad in listOf("", "{", "[]", "null", "{\"bands\":[1]}")) assertNull(SoundJson.decodeEq(bad), bad)
        assertNull(SoundJson.decodeProfile("{\"eq\":{\"ba"))
    }
}

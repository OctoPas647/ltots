package com.ltots.app.audio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The filters themselves, the tone sliders, and Battery EQ, away from Android's presets. */
class EqTest {
    private val fs = 48000.0

    private fun graphic(vararg gains: Float) = EqState(bands = EqDefaults.tenBand().mapIndexed { i, b -> b.copy(gainDb = gains[i]) })
    private val bassBoost = graphic(6f, 5f, 3.5f, 1.5f, 0f, 0f, 0f, 0f, 0f, 0f)
    private val vShape = graphic(5f, 4f, 2f, 0f, -2f, -2f, 0f, 2f, 4f, 5f)

    private fun db(type: FilterType, f: Double, gain: Float = 6f, at: Float = 1000f) =
        BiquadCoefs.design(EqBand(1, type, at, gain, 0.7f), fs).magnitudeDb(f, fs)

    // ---- filters -----------------------------------------------------------------------------

    @Test fun everyFilterDoesWhatItSays() {
        assertEquals(6.0, db(FilterType.PEAK, 1000.0), 1e-9)
        assertEquals(0.0, db(FilterType.PEAK, 20.0), 0.05)
        assertEquals(6.0, db(FilterType.LOW_SHELF, 20.0), 0.05)
        assertEquals(0.0, db(FilterType.LOW_SHELF, 20000.0), 0.05)
        assertEquals(0.0, db(FilterType.HIGH_SHELF, 20.0), 0.05)
        assertEquals(6.0, db(FilterType.HIGH_SHELF, 20000.0), 0.05)
        assertTrue(db(FilterType.HIGH_PASS, 100.0) < -35)
        assertEquals(0.0, db(FilterType.HIGH_PASS, 15000.0), 0.05)
        assertTrue(db(FilterType.LOW_PASS, 10000.0) < -35)
        assertEquals(0.0, db(FilterType.LOW_PASS, 50.0), 0.05)
    }

    /** RBJ's peak filter (1 kHz, +6 dB, Q 1, 48 kHz), worked out apart from this code. */
    @Test fun peakCoefficients() {
        val c = BiquadCoefs.design(EqBand(1, FilterType.PEAK, 1000f, 6f, 1f), fs)
        assertEquals(1.0439530870, c.b0, 1e-9)
        assertEquals(-1.8953207239, c.b1, 1e-9)
        assertEquals(0.8677222848, c.b2, 1e-9)
        assertEquals(c.b1, c.a1, 1e-12)
        assertEquals(0.9116753718, c.a2, 1e-9)
    }

    @Test fun flatOrSwitchedOffBandsAreNothing() {
        assertSame(BiquadCoefs.IDENTITY, BiquadCoefs.design(EqBand(1, freqHz = 1000f), fs))
        assertSame(BiquadCoefs.IDENTITY, BiquadCoefs.design(EqBand(1, freqHz = 1000f, gainDb = 6f, enabled = false), fs))
        assertTrue(EqMath.isNeutral(EqState()))
        assertTrue(EqMath.isNeutral(bassBoost.copy(enabled = false)))
        assertFalse(EqMath.isNeutral(EqState(preampDb = -1f)))
        assertFalse(EqMath.isNeutral(bassBoost))
    }

    @Test fun headroomTakesTheBoostBack() {
        val peak = EqMath.peakBoostDb(bassBoost)
        assertEquals(6.0, peak, 0.5)
        assertEquals(-peak, EqMath.inputGainDb(bassBoost), 1e-9)
        assertEquals(2.0, EqMath.inputGainDb(bassBoost.copy(autoHeadroom = false, preampDb = 2f)), 1e-9)
    }

    @Test fun standardBands() {
        val b = EqDefaults.tenBand()
        assertEquals(10, b.size)
        assertEquals(31f, b.first().freqHz)
        assertEquals(16000f, b.last().freqHz, 11f)
        assertEquals(b.size, b.map { it.id }.toSet().size, "every band has an id of its own")
        assertTrue(EqDefaults.spaced(0).isEmpty())
        assertEquals(1000f, EqDefaults.spaced(1).single().freqHz)
    }

    /** The same EQ comes back from the cache, also after others pushed older ones out. */
    @Test fun fitsAreRemembered() {
        val first = EqSmooth.filters(bassBoost)
        repeat(7) { i -> EqSmooth.filters(graphic(i + 1f, 3f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)) }
        assertSame(first, EqSmooth.filters(bassBoost), "used again before it was the oldest")
        repeat(7) { i -> EqSmooth.filters(graphic(i + 1f, 4f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)) }
        assertSame(first, EqSmooth.filters(bassBoost), "being used kept it")
        repeat(8) { i -> EqSmooth.filters(graphic(i + 1f, 5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)) }
        val again = EqSmooth.filters(bassBoost)
        assertTrue(first !== again, "the oldest goes")
        assertEquals(first, again)
    }

    // ---- tone sliders --------------------------------------------------------------------------

    @Test fun toneSliderLandsOnItsValueAndLeavesTheRest() {
        var s = EqTone.set(EqState(), ToneRegion.BASS, 6f)
        assertEquals(6f, EqTone.level(s, ToneRegion.BASS), 0.15f)
        assertTrue(s.bands.filter { it.freqHz >= 2000f }.all { it.gainDb == 0f })
        s = EqTone.set(s, ToneRegion.TREBLE, -4f)
        assertEquals(-4f, EqTone.level(s, ToneRegion.TREBLE), 0.15f)
        assertEquals(6f, EqTone.level(s, ToneRegion.BASS), 0.15f)
        assertTrue(EqMath.isNeutral(EqTone.flatten(s)))
    }

    @Test fun toneSliderAddsABandWhereThereIsNone() {
        val treble = EqState(bands = listOf(EqBand(1, FilterType.HIGH_SHELF, 10000f, 2f, 0.7f)))
        val s = EqTone.set(treble, ToneRegion.BASS, 3f)
        assertEquals(2, s.bands.size)
        assertEquals(3f, EqTone.level(s, ToneRegion.BASS), 0.01f)
    }

    @Test fun sameShapeIgnoresIdsAndOrder() {
        val copy = vShape.copy(bands = vShape.bands.map { it.copy(id = EqDefaults.newId()) }.reversed())
        assertTrue(EqTone.sameShape(vShape, copy))
        assertFalse(EqTone.sameShape(vShape, bassBoost))
    }

    // ---- Battery EQ ----------------------------------------------------------------------------

    private val phone = PhoneEqLayout.STANDARD

    @Test fun batteryEqFollowsBroadShapes() {
        assertContentEquals(FloatArray(5), BatteryEqFit.fit(EqState(), phone))
        for (eq in listOf(bassBoost, vShape)) {
            val levels = BatteryEqFit.fit(eq, phone)
            assertTrue(BatteryEqFit.errorDb(eq, phone, levels) < 1.5, levels.joinToString())
            assertTrue(levels.all { it in phone.minDb..phone.maxDb }, levels.joinToString())
        }
        val levels = BatteryEqFit.fit(bassBoost, phone)
        assertTrue(levels[0] - levels[4] > 4f, levels.joinToString())
    }

    @Test fun batteryEqStaysWithinThePhonesLimits() {
        val extreme = EqState(bands = EqDefaults.tenBand().map { it.copy(gainDb = 24f) }, autoHeadroom = false)
        val levels = BatteryEqFit.fit(extreme, phone)
        assertTrue(levels.all { it in -15f..15f }, levels.joinToString())
        val odd = PhoneEqLayout.sanitized(List(5) { 0f }, List(5) { Float.NaN }, emptyList(), 0f, 0f)
        assertTrue(odd.centersHz.all { it in 20f..20000f } && odd.minDb < odd.maxDb, "$odd")
        assertTrue(BatteryEqFit.fit(vShape, odd).all { it.isFinite() && it in odd.minDb..odd.maxDb })
    }

    @Test fun phoneBassBoostOnlyWhenItHelps() {
        val (plain, none) = BatteryEqFit.fitWithBass(EqState(), phone)
        assertContentEquals(FloatArray(5), plain)
        assertEquals(0f, none)
        val deep = EqState(bands = listOf(EqBand(1, FilterType.LOW_SHELF, 70f, 9f, 0.7f)), autoHeadroom = false)
        val alone = BatteryEqFit.errorDb(deep, phone, BatteryEqFit.fit(deep, phone))
        val (levels, bass) = BatteryEqFit.fitWithBass(deep, phone)
        assertTrue(bass in 0f..BatteryEqFit.BASS_MAX_DB)
        assertTrue(BatteryEqFit.errorDb(deep, phone, levels, bass) <= alone + 0.05)
    }

    @Test fun phoneCurveLinesUpWithTheRealOne() {
        val curve = BatteryEqFit.phoneCurve(vShape, phone, BatteryEqFit.fit(vShape, phone))
        fun at(hz: Double) = curve[(ln(hz / 20.0) / ln(1000.0) * 239).toInt()]
        assertTrue(at(60.0) > at(1000.0) + 3f)
        assertTrue(abs(at(60.0)) < 12f)
    }
}

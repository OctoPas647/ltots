package com.ltots.app.rooms

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/** The calibration whistle, found in a noisy, echoing recording. */
class ChirpTest {
    @Test fun chirpIsFoundToAFractionOfAMillisecond() {
        val rate = 48000
        val rnd = Random(5)
        val chirp = Chirp.make(rate)
        val rec = FloatArray(rate * 3) { (rnd.nextDouble(-0.02, 0.02)).toFloat() }
        // A hum, the chirp at 1.2345 s (quiet, through a room) and a wall echo 9 ms later.
        val at = 1.2345 * rate
        for (i in rec.indices) rec[i] += (0.05 * sin(2 * PI * 50 * i / rate)).toFloat()
        fun add(start: Double, gain: Float) {
            val s0 = start.toInt()
            val frac = start - s0
            for (j in chirp.indices) {
                val k = s0 + j
                if (k + 1 >= rec.size) break
                // Fractional delay by linear interpolation between neighbours.
                rec[k] += (gain * chirp[j] * (1 - frac)).toFloat()
                rec[k + 1] += (gain * chirp[j] * frac).toFloat()
            }
        }
        add(at, 0.15f)
        add(at + 0.009 * rate, 0.12f)
        val hit = Chirp.find(rec, chirp, (at - 0.3 * rate).toInt(), (at + 0.3 * rate).toInt())!!
        val errMs = (hit.index - at) / rate * 1000
        assertTrue(abs(errMs) < 0.15, "found $errMs ms off")
        assertTrue(hit.clarity > 6, "clarity ${hit.clarity}")
        // Nothing there: no confident hit.
        val quiet = FloatArray(rate) { (rnd.nextDouble(-0.02, 0.02)).toFloat() }
        val none = Chirp.find(quiet, chirp, 1000, 30000)
        assertTrue(none == null || none.clarity < 6, "noise clarity ${none?.clarity}")
    }
}

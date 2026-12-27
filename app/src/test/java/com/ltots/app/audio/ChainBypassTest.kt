package com.ltots.app.audio

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stages with nothing to do are left out of the path when the output is set up, and asked back in when needed. */
class ChainBypassTest {
    private class Needs : ChainNeeds {
        var eqNow = false; var eqNext = false; var pitchNow = false
        override fun eq(coming: Boolean) = eqNow || (coming && eqNext)
        override fun pitch(coming: Boolean) = pitchNow
    }

    private val rock = EqState(bands = listOf(EqBand(1, FilterType.PEAK, 1000f, 6f, 1f)), autoHeadroom = false)

    private inner class Rig(val src: StaticSoundSource = StaticSoundSource()) {
        val needs = Needs()
        val tap = AnalyzerTap()
        var passedBy: Boolean? = null
        val chain = LToTSProcessorChain(EqProcessor(tap, src), TimePitchProcessor(src), OutputStage(), needs) { passedBy = it }
        fun sink() = SinkSimulator(chain).also { it.start() }
        val active get() = chain.audioProcessors.map { it.isActive }
    }

    @Test fun untouchedSoundIsNotTouchedAtAll() {
        val r = Rig()
        r.sink()
        assertEquals(listOf(false, false, false), r.active)
        assertEquals(true, r.passedBy)
        assertFalse(r.chain.missing())
        // The Sound page and the USB routing still know what's playing.
        assertEquals(48_000, r.tap.info.value.sampleRate)
        assertEquals(C.ENCODING_PCM_16BIT, r.tap.info.value.outputEncoding)
    }

    @Test fun anEditAsksForTheStagesBack() {
        val r = Rig()
        r.sink()
        r.src.eq = rock; r.needs.eqNow = true
        assertTrue(r.chain.missing())
        val s = r.sink()
        assertEquals("pitch still has nothing to do", listOf(true, false, true), r.active)
        assertEquals(false, r.passedBy)
        assertFalse(r.chain.missing())
        s.write(Signals.sine(1000.0, 1.0, 0.2)); s.end()
        val db = 20 * kotlin.math.log10(Signals.rms(s.left(), 8000, 40000) / (0.2 / kotlin.math.sqrt(2.0)))
        assertEquals(6.0, db, 0.2)
        // Flat again: the stages stay until the output is set up next, there's nothing to interrupt for.
        r.src.eq = EqState(enabled = false); r.needs.eqNow = false
        assertFalse(r.chain.missing())
    }

    @Test fun pitchBringsTheConversionWithIt() {
        val r = Rig(StaticSoundSource(pitch = 1.5))
        r.needs.pitchNow = true
        val s = r.sink()
        assertEquals("the pitch engine and the limiter work on 32-bit float", listOf(true, true, true), r.active)
        s.write(Signals.sine(440.0, 3.0, 0.3)); s.end()
        assertEquals(660.0, Signals.dominantFreq(s.left(), 48_000), 2.0)
    }

    @Test fun theNextSongsNeedsCountWhenSettingUpButInterruptNothing() {
        val r = Rig()
        r.sink()
        r.needs.eqNext = true
        assertFalse("the playing song isn't cut for the next one", r.chain.missing())
        r.sink()
        assertTrue(r.active.first())
    }

    @Test fun aLiveViewKeepsTheSoundComingPast() {
        val r = Rig()
        val release = r.tap.watch()
        r.sink()
        assertTrue(r.active.first())
        release()
        r.sink()
        assertFalse(r.active.first())
    }

    @Test fun bitPerfectOutputIsAlwaysMadeHere() {
        val r = Rig()
        r.chain.output.int16Output = true
        r.sink()
        assertTrue(r.active.last())
    }

    /** Without the trip through 64-bit the samples and the live view are the same as with it. */
    @Test fun theShortWayIsExact() {
        val pcm = Signals.music(1.0)
        val tap = AnalyzerTap()
        val src = StaticSoundSource()
        val s = SinkSimulator(LToTSProcessorChain(EqProcessor(tap, src), TimePitchProcessor(src), OutputStage()))
        val release = tap.watch()
        s.start(); s.write(pcm); s.end()
        release()
        for (i in pcm.indices) assertEquals("sample $i", OutputStage.softLimit(pcm[i] / 32768.0).toFloat(), s.out[i], 0f)
        for (f in 0 until 1000) assertEquals((pcm[2 * f] / 32768f + pcm[2 * f + 1] / 32768f) / 2, tap.post[f], 1e-6f)
    }
}

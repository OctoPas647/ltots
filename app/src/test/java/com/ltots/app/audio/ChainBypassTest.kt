package com.ltots.app.audio

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stages with nothing to do are left out of the path when the output is set up (the first only hands the
 * bytes on), and asked back in when needed. A live view never needs that.
 */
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
        assertEquals("only the first is there, and it does nothing", listOf(true, false, false), r.active)
        assertTrue(r.chain.eq.untouched)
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
        assertFalse(r.chain.eq.untouched)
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
        assertFalse(r.chain.eq.untouched)
    }

    /** Opening the Playing tab mid-song: the samples are copied as they go by, and nothing else changes. */
    @Test fun aLiveViewOpensAndClosesWithoutAnyoneHearingIt() {
        val r = Rig(StaticSoundSource(eq = EqState(enabled = false)))
        val pcm = Signals.music(1.5)
        val third = pcm.size / 3 / 2 * 2
        val s = r.sink()
        s.write(pcm.copyOfRange(0, third))
        assertTrue("nobody looks: nothing is copied", r.tap.post.all { it == 0f })
        val release = r.tap.watch()
        s.write(pcm.copyOfRange(third, 2 * third))
        release()
        s.write(pcm.copyOfRange(2 * third, pcm.size)); s.end()
        assertFalse("the output isn't set up again for it", r.chain.missing())
        assertEquals(1, s.flushPoints.size)
        assertEquals("16-bit in, 16-bit out", C.ENCODING_PCM_16BIT, s.outputEncoding)
        assertEquals(pcm.size, s.out.size)
        for (i in pcm.indices) assertEquals("sample $i, to the bit", pcm[i] / 32768f, s.out[i], 0f)
        val from = third / 2
        for (f in from until from + 1000) {
            val m = (pcm[2 * f] / 32768f + pcm[2 * f + 1] / 32768f) / 2
            assertEquals(m, r.tap.post[f], 1e-6f)
            assertEquals("the same before the EQ", m, r.tap.pre[f], 1e-6f)
        }
        assertEquals("closed again: the rest isn't copied", 0f, r.tap.post[2 * third / 2 + 5000], 0f)
        assertEquals("but the time is still kept", pcm.size / 2L, r.tap.published)
    }

    @Test fun everyFormatOfTheDecoderPassesAsItIs() {
        for ((enc, bytes) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4, C.ENCODING_PCM_FLOAT to 4)) {
            val r = Rig()
            val release = r.tap.watch()
            r.chain.eq.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48_000, 2, enc))
            r.chain.eq.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
            val raw = ByteArray(480 * 2 * bytes) { (it * 7 % 61).toByte() }
            val b = java.nio.ByteBuffer.allocateDirect(raw.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).put(raw).also { it.flip() }
            r.chain.eq.queueInput(b)
            assertFalse(b.hasRemaining())
            val out = r.chain.eq.output
            org.junit.Assert.assertArrayEquals("encoding $enc", raw, ByteArray(out.remaining()).also { out.get(it) })
            assertEquals(480L, r.tap.published)
            release()
        }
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

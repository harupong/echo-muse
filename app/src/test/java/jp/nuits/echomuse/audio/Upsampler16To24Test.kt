package jp.nuits.echomuse.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Upsampler16To24Test {
    private fun tone(hz: Double, samples: Int) =
        ShortArray(samples) { (AMPLITUDE * sin(2 * PI * hz * it / 16_000)).roundToInt().toShort() }

    private fun convert(input: ShortArray, chunk: Int = input.size): ShortArray {
        val upsampler = Upsampler16To24()
        val out = ShortArray(input.size * 3 / 2)
        var written = 0
        input.toList().chunked(chunk).forEach {
            written += upsampler.process(it.toShortArray(), it.size, out, written)
        }
        assertEquals(out.size, written)
        return out
    }

    /** The amplitude of [hz] in 24 kHz [pcm], past the start of the filter. */
    private fun level(pcm: ShortArray, hz: Double): Double {
        var re = 0.0
        var im = 0.0
        val from = 240
        for (i in from until pcm.size) {
            re += pcm[i] * cos(2 * PI * hz * i / 24_000)
            im += pcm[i] * sin(2 * PI * hz * i / 24_000)
        }
        return 2 * hypot(re, im) / (pcm.size - from)
    }

    @Test
    fun aToneKeepsItsPitchAndLevel() {
        for (hz in listOf(200.0, 1_000.0, 3_000.0, 5_000.0)) {
            val out = convert(tone(hz, 16_000))
            assertTrue("$hz Hz", abs(level(out, hz) / AMPLITUDE - 1) < 0.1)
        }
    }

    @Test
    fun noImageOfAToneAppearsAbove8k() {
        for (hz in listOf(1_000.0, 5_000.0)) {
            assertTrue("$hz Hz", level(convert(tone(hz, 16_000)), 16_000 - hz) < AMPLITUDE * 0.02)
        }
    }

    @Test
    fun silenceAndASteadyLevelStayAsTheyAre() {
        assertTrue(convert(ShortArray(320)).all { it.toInt() == 0 })
        assertTrue(convert(ShortArray(320) { Short.MAX_VALUE }).drop(48).all { it >= Short.MAX_VALUE - 1 })
    }

    @Test
    fun theSizeOfTheChunksDoesNotMatter() {
        val input = tone(700.0, 960)
        assertArrayEquals(convert(input), convert(input, chunk = 160))
    }

    private companion object {
        const val AMPLITUDE = 10_000
    }
}

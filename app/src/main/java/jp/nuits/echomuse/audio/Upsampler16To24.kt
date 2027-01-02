package jp.nuits.echomuse.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Streaming 16 kHz to 24 kHz conversion: every two samples in give three out. */
class Upsampler16To24 {
    private val history = ShortArray(TAPS)

    /** Converts [count] samples of [input], an even number, into `count * 3 / 2` samples of [output]. */
    fun process(input: ShortArray, count: Int, output: ShortArray, outputOffset: Int = 0): Int {
        require(count % 2 == 0) { "$count is odd" }
        var out = outputOffset
        var i = 0
        while (i < count) {
            push(input[i])
            output[out++] = filter(0)
            output[out++] = filter(2)
            push(input[i + 1])
            output[out++] = filter(1)
            i += 2
        }
        return out - outputOffset
    }

    private fun push(sample: Short) {
        System.arraycopy(history, 1, history, 0, TAPS - 1)
        history[TAPS - 1] = sample
    }

    private fun filter(phase: Int): Short {
        val taps = PHASES[phase]
        var sum = 0f
        for (k in 0 until TAPS) sum += taps[k] * history[TAPS - 1 - k]
        return sum.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    private companion object {
        const val TAPS = 16

        /** A windowed sinc at 48 kHz that passes up to 7.2 kHz, split into the three positions between input samples. */
        val PHASES: Array<FloatArray> = run {
            val length = TAPS * 3
            val center = (length - 1) / 2.0
            val cutoff = 7_200.0 / 48_000.0
            val taps = DoubleArray(length) { n ->
                val x = n - center
                val sinc = if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
                sinc * (0.54 - 0.46 * cos(2 * PI * n / (length - 1)))
            }
            Array(3) { phase ->
                val part = DoubleArray(TAPS) { taps[it * 3 + phase] }
                val gain = part.sum()
                FloatArray(TAPS) { (part[it] / gain).toFloat() }
            }
        }
    }
}

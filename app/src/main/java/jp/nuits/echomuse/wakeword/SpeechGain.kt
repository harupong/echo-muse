package jp.nuits.echomuse.wakeword

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Brings speech to the level chibi-asr was trained on. The model compares each frequency band with fixed averages, so
 * speech from across the room, which the Echo Show 5 records at -50 dBFS and less, looks like silence to it.
 *
 * Only the recognizer hears the result; Muse gets the audio as it was recorded.
 */
class SpeechGain {
    /** The level of the louder parts of the speech; 0 before any. */
    private var speechRms = 0.0
    private var quietFrames = 0
    private var gain = 0.0
    private var wasDuringAlertBurst = false

    var lastInputRms: Double = 0.0
        private set
    var lastNoiseRms: Double = 0.0
        private set
    var lastGain: Double = 1.0
        private set

    /** The start of a segment until its speech is known well enough; null after that. */
    private var opening: ArrayList<WakeVadGate.Frame>? = null
    private var openingSpeechFrames = 0
    private var openingRms = 0.0

    /**
     * Takes the next frame and returns those that are ready, in order. A segment is held back until its first word can be
     * judged, so that the word is not read with a gain that moves. This costs no time: the lead-in comes in one go, and
     * the chunk the word lies in is not full yet.
     */
    fun apply(frame: WakeVadGate.Frame): List<WakeVadGate.Frame> {
        if (frame.startsSegment) {
            reset()
            opening = ArrayList()
        }
        val held = opening ?: return listOf(amplified(frame))
        held.add(frame)
        if (openingSpeechFrames > 0 || frame.isSpeech) openingSpeechFrames += 1
        if (!frame.duringAlertBurst) {
            openingRms = maxOf(openingRms, WakeVadGate.rms(frame.pcm, 0, frame.pcm.size))
        }
        if (openingSpeechFrames < OPENING_FRAMES && held.size < MAX_OPENING_FRAMES) return emptyList()
        opening = null
        speechRms = openingRms
        return held.map(::amplified)
    }

    private fun amplified(frame: WakeVadGate.Frame): WakeVadGate.Frame {
        val pcm = frame.pcm
        val inputRms = WakeVadGate.rms(pcm, 0, pcm.size)
        if (frame.duringAlertBurst) {
            wasDuringAlertBurst = true
            lastInputRms = inputRms
            lastNoiseRms = frame.noiseRms
            lastGain = 1.0
            return frame
        }
        if (wasDuringAlertBurst) {
            wasDuringAlertBurst = false
            speechRms = 0.0
            quietFrames = 0
            gain = 0.0
        }
        follow(inputRms, frame.noiseRms)

        val wanted = when (speechRms) {
            0.0 -> NOISE_RMS / frame.noiseRms
            else -> TARGET_RMS / speechRms
        }.coerceIn(1.0, MAX_GAIN)
        // Down at once, since a loud sound must not be distorted.
        val from = if (gain == 0.0) wanted else gain
        val to = minOf(wanted, from * MAX_RISE)
        gain = to
        lastInputRms = inputRms
        lastNoiseRms = frame.noiseRms
        lastGain = to
        if (from == 1.0 && to == 1.0) return frame
        val louder = ShortArray(pcm.size) { i ->
            limit(pcm[i] * (from + (to - from) * minOf(1.0, (i + 1.0) / RAMP_SAMPLES)))
        }
        return WakeVadGate.Frame(
            louder,
            frame.capturedAtMs,
            frame.startsSegment,
            frame.isSpeech,
            frame.noiseRms,
            frame.ringingGeneration,
            frame.duringAlertBurst,
        )
    }

    /** Forgets who spoke; the next one may stand elsewhere. */
    fun reset() {
        speechRms = 0.0
        quietFrames = 0
        gain = 0.0
        wasDuringAlertBurst = false
        opening = null
        openingSpeechFrames = 0
        openingRms = 0.0
    }

    private fun follow(rms: Double, noiseRms: Double) {
        if (rms < noiseRms * SPEECH_OVER_NOISE) {
            quietFrames += 1
            if (quietFrames >= FORGET_FRAMES) speechRms = 0.0
            return
        }
        quietFrames = 0
        speechRms = when {
            speechRms == 0.0 -> rms
            rms >= speechRms -> speechRms + (rms - speechRms) * ATTACK
            else -> maxOf(rms, speechRms * RELEASE)
        }
    }

    /** Bends what would exceed the range of 16 bits, rather than cutting it off. */
    private fun limit(sample: Double): Short {
        val size = abs(sample)
        if (size <= KNEE) return sample.roundToInt().toShort()
        val bent = KNEE + (CEILING - KNEE) * (1 - exp(-(size - KNEE) / (CEILING - KNEE)))
        return (if (sample < 0) -bent else bent).roundToInt().toShort()
    }

    private companion object {
        /** From the first frame of speech on: 200 ms, in which a first vowel is reached. */
        const val OPENING_FRAMES = 5

        /** More than the gate's lead-in and the above: no speech is coming after all. */
        const val MAX_OPENING_FRAMES = 30

        /**
         * For the loudest frames of a word; the whole of it is some 5 dB below. Louder than this, calls from nearby,
         * which reach -30 dBFS by themselves, are read worse than without a gain, and distant ones no better.
         */
        val TARGET_RMS = WakeVadGate.rmsOf(-26.0)
        val MAX_GAIN = WakeVadGate.gainOf(26.0)

        /** Where noise alone is brought to, at most. */
        val NOISE_RMS = WakeVadGate.rmsOf(-58.0)

        val SPEECH_OVER_NOISE = WakeVadGate.gainOf(9.0)

        // Per frame of 40 ms.
        val MAX_RISE = WakeVadGate.gainOf(12.0)

        /** So that a request spoken softly after a loud wake word is raised within half a second. */
        val RELEASE = WakeVadGate.gainOf(-0.8)

        /** The part of the way to a louder level: a stressed kana must not push down the ones beside it. */
        const val ATTACK = 0.25

        /** 1 s: longer than the pauses within a request. */
        const val FORGET_FRAMES = 25

        /** 10 ms at 24 kHz. */
        const val RAMP_SAMPLES = 240.0
        const val KNEE = 24_000.0
        const val CEILING = 32_000.0
    }
}

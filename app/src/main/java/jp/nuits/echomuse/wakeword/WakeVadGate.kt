package jp.nuits.echomuse.wakeword

import java.util.ArrayDeque
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Lets only speech through to the recognizer, with the lead-in and the tail it needs: it misses words that
 * nothing comes before, and reads a word only once the 0.64 s chunk it lies in is full.
 *
 * Also detects the hardware microphone mute, which gives exact zeros, and swallows the loud click after it.
 */
class WakeVadGate(
    thresholdDbfs: Double = THRESHOLD_DBFS,
    preSpeechMs: Int = 900,
    hangoverMs: Int = 850,
    postUnmuteDiscardMs: Int = 400,
) {
    enum class State { IDLE, SPEECH, MUTED, SETTLING }

    /** A capture frame to be read; [startsSegment] when audio before it was left out. */
    class Frame(val pcm: ShortArray, val capturedAtMs: Long, val startsSegment: Boolean = false)

    private val threshold = rmsOf(thresholdDbfs)
    private val preSpeechSamples = preSpeechMs * SAMPLES_PER_MS
    private val hangoverSamples = hangoverMs * SAMPLES_PER_MS
    private val discardSamples = postUnmuteDiscardMs * SAMPLES_PER_MS

    private val preSpeech = ArrayDeque<Frame>()
    private var preSpeechHeld = 0
    private var remaining = 0
    private var zeroFrames = 0

    var state = State.IDLE
        private set

    fun process(pcm: ShortArray, offset: Int, count: Int, nowMs: Long, emit: (Frame) -> Unit) {
        if (count <= 0) return
        val rms = rms(pcm, offset, count)
        if (rms == 0.0) {
            zeroFrames += 1
            if (zeroFrames >= MUTE_FRAMES || state == State.SETTLING) onMuted()
            if (state == State.MUTED) return
        } else {
            zeroFrames = 0
            if (state == State.MUTED) {
                state = State.SETTLING
                remaining = discardSamples
            }
            if (state == State.SETTLING) {
                remaining -= count
                if (remaining <= 0) state = State.IDLE
                return
            }
        }

        val copy = pcm.copyOfRange(offset, offset + count)
        val speech = rms >= threshold
        if (state == State.IDLE) {
            preSpeech.addLast(Frame(copy, nowMs))
            preSpeechHeld += count
            if (!speech) {
                while (preSpeechHeld - preSpeech.first.pcm.size >= preSpeechSamples) {
                    preSpeechHeld -= preSpeech.removeFirst().pcm.size
                }
                return
            }
            state = State.SPEECH
            remaining = hangoverSamples
            var first = true
            for (held in preSpeech) {
                emit(Frame(held.pcm, held.capturedAtMs, startsSegment = first))
                first = false
            }
            clearPreSpeech()
            return
        }

        emit(Frame(copy, nowMs))
        if (speech) {
            remaining = hangoverSamples
        } else {
            remaining -= count
            if (remaining <= 0) state = State.IDLE
        }
    }

    /** The microphone is known to be muted without its zeros being fed. */
    fun onMuted() {
        clearPreSpeech()
        state = State.MUTED
    }

    fun reset() {
        clearPreSpeech()
        zeroFrames = 0
        // A mute outlives a reset: what follows it is still the click.
        if (state == State.SPEECH) state = State.IDLE
    }

    private fun clearPreSpeech() {
        preSpeech.clear()
        preSpeechHeld = 0
    }

    companion object {
        /** Between the room's noise (about -72 dBFS) and quiet speech at the Echo Show 5's microphone. */
        const val THRESHOLD_DBFS = -55.0
        private const val SAMPLES_PER_MS = 24

        /** A live microphone never gives a whole frame of zeros; two rule out a glitch. */
        private const val MUTE_FRAMES = 2

        fun rmsOf(dbfs: Double): Double = 32768.0 * 10.0.pow(dbfs / 20.0)

        fun rms(pcm: ShortArray, offset: Int, count: Int): Double {
            if (count <= 0) return 0.0
            var sum = 0L
            for (i in offset until offset + count) {
                val v = pcm[i].toLong()
                sum += v * v
            }
            return sqrt(sum.toDouble() / count)
        }
    }
}

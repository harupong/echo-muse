package jp.nuits.echomuse.wakeword

import java.util.ArrayDeque
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Lets only speech through to the recognizer, with the lead-in and the tail it needs: it misses words that
 * nothing comes before, and reads a word only once the 0.64 s chunk it lies in is full. What counts as speech
 * depends on the room, see [NoiseFloor].
 *
 * Also detects the hardware microphone mute, which gives exact zeros, and swallows the loud click after it.
 */
class WakeVadGate(
    preSpeechMs: Int = 900,
    hangoverMs: Int = 850,
    postUnmuteDiscardMs: Int = 400,
) {
    enum class State { IDLE, SPEECH, MUTED, SETTLING }

    /**
     * A capture frame to be read; [startsSegment] when audio before it was left out. [isSpeech] by its level, [noiseRms]
     * as [NoiseFloor] knew it then.
     */
    class Frame(
        val pcm: ShortArray,
        val capturedAtMs: Long,
        val startsSegment: Boolean = false,
        val isSpeech: Boolean = false,
        val noiseRms: Double = rmsOf(-70.0),
        val ringingGeneration: Int = 0,
        val duringAlertBurst: Boolean = false,
    )

    private val noise = NoiseFloor()
    private val preSpeechSamples = preSpeechMs * SAMPLES_PER_MS
    private val hangoverSamples = hangoverMs * SAMPLES_PER_MS
    private val discardSamples = postUnmuteDiscardMs * SAMPLES_PER_MS

    private val preSpeech = ArrayDeque<Frame>()
    private var preSpeechHeld = 0
    private var remaining = 0
    private var zeroFrames = 0
    private var leftOut = false

    /** Lets everything through while set, except from a muted microphone: what follows the wake word may be softer. */
    var heldOpen = false

    var state = State.IDLE
        private set

    fun process(
        pcm: ShortArray,
        offset: Int,
        count: Int,
        nowMs: Long,
        emit: (Frame) -> Unit,
        ringingGeneration: Int = 0,
        duringAlertBurst: Boolean = false,
    ) {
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
        if (!duringAlertBurst) noise.observe(rms)
        val loud = rms >= noise.speechThreshold
        val speech = loud || heldOpen
        if (state == State.IDLE) {
            preSpeech.addLast(
                Frame(
                    copy,
                    nowMs,
                    isSpeech = loud,
                    noiseRms = noise.rms,
                    ringingGeneration = ringingGeneration,
                    duringAlertBurst = duringAlertBurst,
                ),
            )
            preSpeechHeld += count
            if (!speech) {
                while (preSpeechHeld - preSpeech.first.pcm.size >= preSpeechSamples) {
                    preSpeechHeld -= preSpeech.removeFirst().pcm.size
                    leftOut = true
                }
                return
            }
            state = State.SPEECH
            remaining = hangoverSamples
            // A gate that is held open continues what it let through before, if it can.
            var first = leftOut || !heldOpen
            for (held in preSpeech) {
                emit(
                    Frame(
                        held.pcm,
                        held.capturedAtMs,
                        first,
                        held.isSpeech,
                        held.noiseRms,
                        held.ringingGeneration,
                        held.duringAlertBurst,
                    ),
                )
                first = false
            }
            clearPreSpeech()
            return
        }

        emit(
            Frame(
                copy,
                nowMs,
                isSpeech = loud,
                noiseRms = noise.rms,
                ringingGeneration = ringingGeneration,
                duringAlertBurst = duringAlertBurst,
            ),
        )
        if (speech) {
            remaining = hangoverSamples
        } else {
            remaining -= count
            if (remaining <= 0) {
                state = State.IDLE
                leftOut = false
            }
        }
    }

    /** The microphone is known to be muted without its zeros being fed. */
    fun onMuted() {
        clearPreSpeech()
        leftOut = true
        state = State.MUTED
    }

    /** Forgets the audio, not how loud the room is. */
    fun reset() {
        clearPreSpeech()
        leftOut = true
        heldOpen = false
        zeroFrames = 0
        // A mute outlives a reset: what follows it is still the click.
        if (state == State.SPEECH) state = State.IDLE
    }

    private fun clearPreSpeech() {
        preSpeech.clear()
        preSpeechHeld = 0
    }

    companion object {
        private const val SAMPLES_PER_MS = 24

        /** A live microphone never gives a whole frame of zeros; two rule out a glitch. */
        private const val MUTE_FRAMES = 2

        fun rmsOf(dbfs: Double): Double = 32768.0 * gainOf(dbfs)

        fun gainOf(db: Double): Double = 10.0.pow(db / 20.0)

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

package jp.nuits.echomuse.wakeword

import java.util.ArrayDeque

/**
 * Queues live 24 kHz mono PCM16LE frames for an active voice/video call while keeping
 * pre-wake audio ("Hey Muse" itself) and wake-chime bleed out of the transmitted stream.
 *
 * With the kana engine a detection arrives up to about a second after the wake word ended, so its calls
 * start with the pre-roll from the wake word on. That audio is held back until [OneBreathGate] knows whether
 * a request follows it ([releaseHold]) or not ([discardAndMute]).
 */
class PreRollFrameBuffer(
    private val maxPreRollFrames: Int = 63, // 2.5 s: wake word + chunk latency + inference
    private val maxStartupFrames: Int = 2275, // 91 seconds at 25 fps (40 ms frames)
) {
    private class Frame(val bytes: ByteArray, val capturedAtMs: Long)

    private val lock = Any()
    private val preRoll = ArrayDeque<Frame>(maxPreRollFrames + 1)
    private val activeQueue = ArrayDeque<ByteArray>(256)
    private var capturing = false
    private var muteUntilElapsedMs = 0L
    private var holdUntilElapsedMs = 0L
    var preRollBytesAtTrigger: Int = 0
        private set

    fun pushFrame(frameBytes: ByteArray, nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()) {
        synchronized(lock) {
            if (!capturing) {
                if (maxPreRollFrames > 0) {
                    while (preRoll.size >= maxPreRollFrames) {
                        preRoll.removeFirst()
                    }
                    preRoll.addLast(Frame(frameBytes, nowElapsedMs))
                }
            } else {
                if (nowElapsedMs < muteUntilElapsedMs) {
                    return
                }
                while (activeQueue.size >= maxStartupFrames) {
                    activeQueue.removeFirst()
                }
                activeQueue.addLast(frameBytes)
            }
        }
    }

    /**
     * Begins queuing microphone frames for a call.
     * When [includePreRoll] is false (tap to talk and "Hey Muse"), previously buffered audio containing the
     * spoken wake phrase is discarded so it is never sent as a user utterance to Muse. Frames arriving before
     * [muteUntilElapsedMs] (e.g. while the local wake chime plays) are also suppressed.
     * When it is true, the queue starts with the pre-roll captured from [preRollFromElapsedMs] on, and nothing
     * is delivered before [holdUntilElapsedMs] unless [releaseHold] comes first.
     */
    fun startCapture(
        includePreRoll: Boolean = false,
        muteUntilElapsedMs: Long = 0L,
        preRollFromElapsedMs: Long = 0L,
        holdUntilElapsedMs: Long = 0L,
    ) {
        synchronized(lock) {
            activeQueue.clear()
            var bytes = 0
            if (includePreRoll) {
                for (frame in preRoll) {
                    if (frame.capturedAtMs < preRollFromElapsedMs) continue
                    bytes += frame.bytes.size
                    activeQueue.addLast(frame.bytes)
                }
            }
            preRoll.clear()
            preRollBytesAtTrigger = bytes
            this.muteUntilElapsedMs = muteUntilElapsedMs
            this.holdUntilElapsedMs = holdUntilElapsedMs
            capturing = true
        }
    }

    fun muteUntil(untilElapsedMs: Long) {
        synchronized(lock) {
            if (untilElapsedMs > muteUntilElapsedMs) {
                muteUntilElapsedMs = untilElapsedMs
            }
        }
    }

    /** Lets held frames through, wake word and the request after it alike. */
    fun releaseHold() {
        synchronized(lock) {
            holdUntilElapsedMs = 0L
        }
    }

    /** Drops everything queued so far (a bare wake word), and what comes in before [untilElapsedMs]. */
    fun discardAndMute(untilElapsedMs: Long) {
        synchronized(lock) {
            activeQueue.clear()
            preRollBytesAtTrigger = 0
            holdUntilElapsedMs = 0L
            muteUntil(untilElapsedMs)
        }
    }

    fun pollTriggeredFrame(nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()): ByteArray? {
        synchronized(lock) {
            if (!capturing || nowElapsedMs < holdUntilElapsedMs || activeQueue.isEmpty()) return null
            return activeQueue.removeFirst()
        }
    }

    fun backlogBytes(): Int {
        synchronized(lock) {
            return activeQueue.size * 1920
        }
    }

    fun reset() {
        synchronized(lock) {
            capturing = false
            muteUntilElapsedMs = 0L
            holdUntilElapsedMs = 0L
            preRollBytesAtTrigger = 0
            preRoll.clear()
            activeQueue.clear()
        }
    }
}

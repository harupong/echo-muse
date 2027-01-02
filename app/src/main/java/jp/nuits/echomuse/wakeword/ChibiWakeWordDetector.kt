package jp.nuits.echomuse.wakeword

import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The native recognizer, or a stand-in in tests. Only one thread at a time may use it. */
interface KanaRecognizer {
    /** See [ChibiWakeWordNative.nativeFeed24k]. */
    fun feed24k(pcm24k: ShortArray, targetKana: String): String?
    fun reset()
    fun close()
}

private class NativeKanaRecognizer(private val handle: Long) : KanaRecognizer {
    override fun feed24k(pcm24k: ShortArray, targetKana: String): String? =
        ChibiWakeWordNative.nativeFeed24k(handle, pcm24k, 0, pcm24k.size, targetKana)

    override fun reset() = ChibiWakeWordNative.nativeReset(handle)

    override fun close() = ChibiWakeWordNative.nativeDestroy(handle)
}

/**
 * Listens for any Japanese name with chibi-asr's streaming kana recognizer.
 *
 * Reading a 0.64 s chunk takes about 0.2 s on the Echo Show 5, so the microphone thread only runs the
 * [WakeVadGate] and queues frames; the thread `chibi-ww-worker` owns the recognizer and makes every call to it.
 * [feed24k] thus reports a detection some frames after the audio it was found in.
 *
 * The recognizer alone hears the audio through [SpeechGain].
 *
 * With [readsFollowUp] it does not listen for the name again after a detection, but reads on without a break and
 * collects the kana in [followUp], until [reset] or for at most [FOLLOW_UP_MAX_MS].
 */
class ChibiWakeWordDetector internal constructor(
    private val recognizer: KanaRecognizer,
    target: WakeWordTarget,
    sensitivity: KanaSensitivity = KanaSensitivity.STANDARD,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    private val maxQueuedFrames: Int = 100, // 4 s
    private val readsFollowUp: Boolean = false,
) : WakeWordDetector {

    private class Detection(val handoff: WakeHandoff)

    // Used by the microphone thread only.
    private val gate = WakeVadGate()
    private var handoff: WakeHandoff? = null
    private var followsUntilMs = 0L

    // Used by the worker only.
    private val gain = SpeechGain()
    private val matcher = KanaWakeMatcher()
    private val fedAtMs = ArrayDeque<Long>()
    private var followingSinceMs: Long? = null

    private val lock = ReentrantLock()
    private val work = lock.newCondition()

    // Guarded by lock.
    private val queue = ArrayDeque<WakeVadGate.Frame>()
    private var audioLost = false
    private var droppedFrames = 0L
    private var resetRequested = false
    private var epoch = 0
    private var detection: Detection? = null
    private var heardSince: WakeFollowUp? = null
    private var peakScore = 0f
    private var closed = false

    @Volatile
    private var target: WakeWordTarget = target

    @Volatile
    private var sensitivity: KanaSensitivity = sensitivity

    @Volatile
    private var failed = false

    private val worker = Thread(::runWorker, "chibi-ww-worker").apply {
        isDaemon = true
        start()
    }

    /** Listens for another name, or more or less strictly, from the next chunk on. */
    fun update(nextTarget: WakeWordTarget, nextSensitivity: KanaSensitivity) {
        target = nextTarget
        sensitivity = nextSensitivity
    }

    override fun feed24k(pcm24k: ShortArray, offset: Int, count: Int): Boolean {
        val now = clockMs()
        if (gate.heldOpen && now >= followsUntilMs) gate.heldOpen = false
        gate.process(pcm24k, offset, count, now, ::enqueue)
        val found = lock.withLock { detection.also { detection = null } } ?: return false
        handoff = found.handoff
        if (readsFollowUp) {
            gate.heldOpen = true
            followsUntilMs = now + WakeFollowUpGate.MAX_WAIT_MS
        }
        return true
    }

    /** What was read since the last detection; null without one, and once it was given up. */
    val followUp: WakeFollowUp? get() = lock.withLock { heardSince }

    override fun onMicMuted() = gate.onMuted()

    override fun reset() {
        gate.reset()
        handoff = null
        lock.withLock {
            queue.clear()
            audioLost = false
            detection = null
            heardSince = null
            epoch += 1
            resetRequested = true
            work.signal()
        }
    }

    override fun isAvailable(): Boolean = !failed && lock.withLock { !closed }

    override fun takePeakScore(): Float = lock.withLock { peakScore.also { peakScore = 0f } }

    override fun takeHandoff(): WakeHandoff? = handoff.also { handoff = null }

    /** The worker frees the recognizer itself, once the chunk it may be reading is done. */
    override fun close() {
        lock.withLock {
            closed = true
            queue.clear()
            work.signal()
        }
        try {
            worker.join(CLOSE_WAIT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun enqueue(frame: WakeVadGate.Frame) {
        lock.withLock {
            if (closed || failed) return
            while (queue.size >= maxQueuedFrames) {
                queue.removeFirst()
                audioLost = true
                droppedFrames += 1
                if (droppedFrames % 25L == 1L) Log.w(TAG, "The recognizer cannot keep up: $droppedFrames frames dropped")
            }
            queue.addLast(frame)
            work.signal()
        }
    }

    private fun runWorker() {
        try {
            var failures = 0
            while (true) {
                var frame: WakeVadGate.Frame? = null
                var frameEpoch = 0
                var gap = false
                lock.withLock {
                    while (!closed && !resetRequested && queue.isEmpty()) work.await()
                    if (closed) return
                    if (resetRequested) {
                        resetRequested = false
                    } else {
                        frame = queue.removeFirst()
                        frameEpoch = epoch
                        gap = audioLost
                        audioLost = false
                    }
                }
                val next = frame
                if (next == null) {
                    forgetAudio()
                    continue
                }
                if (gap || next.startsSegment) matcher.clearWindow()
                if (gap) lock.withLock { heardSince = heardSince?.copy(intact = false) }
                for (ready in gain.apply(next)) {
                    when (read(ready, frameEpoch)) {
                        null -> {
                            failures += 1
                            Log.e(TAG, "Inference failed ($failures of $MAX_FAILURES in a row)")
                            if (failures >= MAX_FAILURES) {
                                failed = true
                                return
                            }
                            forgetAudio()
                        }
                        true -> failures = 0
                        false -> Unit
                    }
                }
            }
        } catch (e: Throwable) {
            failed = true
            Log.e(TAG, "The recognizer thread died", e)
        } finally {
            recognizer.close()
        }
    }

    private fun forgetAudio() {
        recognizer.reset()
        gain.reset()
        matcher.clearWindow()
        fedAtMs.clear()
        if (followingSinceMs != null) {
            followingSinceMs = null
            lock.withLock { heardSince = null }
        }
    }

    /** Adds a chunk to [followUp], which a [reset] in the meantime has ended already. */
    private fun follow(sinceMs: Long, kana: String, atMs: Long, frameEpoch: Int) {
        if (atMs - sinceMs > FOLLOW_UP_MAX_MS) {
            forgetAudio()
            return
        }
        lock.withLock {
            val before = heardSince
            if (epoch != frameEpoch || before == null) return
            heardSince = before.copy(
                kana = before.kana + kana,
                readUntilMs = atMs,
                lastKanaMs = if (kana.any { it in 'ァ'..'ヶ' }) atMs else before.lastKanaMs,
            )
        }
    }

    /** Whether [frame] completed a chunk; null on error. */
    private fun read(frame: WakeVadGate.Frame, frameEpoch: Int): Boolean? {
        while (fedAtMs.size >= STRADDLE_FRAMES) fedAtMs.removeFirst()
        fedAtMs.addLast(frame.capturedAtMs)

        val wanted = target
        val startedAt = System.nanoTime()
        val result = recognizer.feed24k(frame.pcm, wanted.scoredKana) ?: return null
        if (result.isEmpty()) return false
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        val kana = result.substringBefore('\t')
        val score = result.substringAfter('\t', "").toFloatOrNull()
        followingSinceMs?.let { since ->
            if (Log.isLoggable(TAG, Log.VERBOSE)) Log.v(TAG, "kana=[$kana] elapsedMs=$elapsedMs -> after the wake word")
            follow(since, kana, frame.capturedAtMs, frameEpoch)
            return true
        }
        matcher.scoreThreshold = sensitivity.scoreThreshold * wanted.scoreScale
        val decision = matcher.onChunk(kana, score, wanted.allCandidates, frame.capturedAtMs)
        // What people say in the room stays out of the log, unless asked for with
        // `adb shell setprop log.tag.ChibiWakeWord VERBOSE`; DEBUG gives the scores alone.
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "kana=[$kana] score=${score ?: "-"} elapsedMs=$elapsedMs -> ${decision.outcome} ${decision.matched}".trimEnd())
        } else if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "score=${score ?: "-"} elapsedMs=$elapsedMs -> ${decision.outcome}")
        }

        if (decision.triggered) {
            Log.i(TAG, "Wake word heard: ${decision.outcome} score=${score ?: "-"} elapsedMs=$elapsedMs")
            val back = if (decision.startsInPreviousChunk) STRADDLE_FRAMES else CHUNK_FRAMES
            val found = Detection(
                WakeHandoff(
                    wakeStartMs = fedAtMs.elementAt((fedAtMs.size - back).coerceAtLeast(0)),
                    chunkEndMs = frame.capturedAtMs,
                    kanaAfterWake = decision.kanaAfterWake,
                )
            )
            if (readsFollowUp) followingSinceMs = frame.capturedAtMs else forgetAudio()
            lock.withLock {
                if (epoch == frameEpoch) {
                    detection = found
                    if (readsFollowUp) {
                        heardSince = WakeFollowUp(
                            decision.tail,
                            readUntilMs = frame.capturedAtMs,
                            lastKanaMs = frame.capturedAtMs,
                            unsureKana = decision.unsureKana,
                        )
                    }
                }
            }
        }
        lock.withLock { if (epoch == frameEpoch && score != null && score > peakScore) peakScore = score }
        return true
    }

    companion object {
        private const val TAG = "ChibiWakeWord"
        private const val MAX_FAILURES = 5
        private const val CLOSE_WAIT_MS = 1_500L

        /** A safety net: whoever takes the detection resets the detector sooner. */
        private const val FOLLOW_UP_MAX_MS = 8_000L

        // In frames of 40 ms: a chunk with its look-ahead (0.685 s) and 0.24 s before it, since the model
        // writes a kana some time after its sound began; and the same with the chunk before.
        private const val CHUNK_FRAMES = 24
        private const val STRADDLE_FRAMES = CHUNK_FRAMES + 16

        /** Null when the library or the model does not load. */
        fun open(model: File, target: WakeWordTarget, sensitivity: KanaSensitivity): ChibiWakeWordDetector? {
            return try {
                if (ChibiWakeWordNative.nativeIsNeonEnabled()) {
                    Log.i(TAG, "libchibi_wakeword.so loaded, nativeIsNeonEnabled=true")
                } else {
                    Log.e(TAG, "!!! nativeIsNeonEnabled=false: this libchibi_wakeword.so is far too slow for live audio !!!")
                }
                val startedAt = System.nanoTime()
                val handle = ChibiWakeWordNative.nativeCreate(model.path, true)
                if (handle == 0L) {
                    Log.e(TAG, "Could not load $model")
                    return null
                }
                Log.i(TAG, "Mapped $model in ${(System.nanoTime() - startedAt) / 1_000_000} ms")
                ChibiWakeWordDetector(NativeKanaRecognizer(handle), target, sensitivity, readsFollowUp = true)
            } catch (e: LinkageError) {
                Log.e(TAG, "Could not load libchibi_wakeword.so", e)
                null
            }
        }
    }
}

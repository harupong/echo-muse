package jp.nuits.echomuse.tts

import android.util.Log
import java.io.Closeable
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSink

/**
 * Speaks a voice call's transcript with [synthesizer] on [track] in place of Muse's own audio, which it drops.
 *
 * The SDK writes to it as to a track, and [onEvent] must get the call's events. Neither ever waits for the synthesis or
 * the playback: one thread synthesizes and another feeds [track] ([start]). If the synthesizer cannot be used, Muse's
 * own audio is passed on from then on.
 *
 * [queuedBytes] is what the SDK keeps the microphone shut by, so it counts everything still to be heard, from text that
 * waits for its clause to end up to the echo of the last sample.
 */
class TtsVoiceSink(
    private val track: VoicePcmSink,
    private val synthesizer: SpeechSynthesizer,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : VoicePcmSink, Closeable {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    // Everything below is guarded by lock. The track is written to and flushed outside it, since both may wait.
    private var closed = false

    /** Muse's own audio is played instead. */
    private var passing = false

    /** Counts the times everything was dropped; what was begun before the last one is void. */
    private var generation = 0

    private val chunker = SpeechChunker()
    private var responseId: String? = null
    private var responseOpen = false
    private var responseHasText = false
    private val heardResponses = ArrayDeque<String>()
    private var firstDeltaMs = LONG_AGO
    private var lastDeltaMs = LONG_AGO

    private val texts = ArrayDeque<String>()
    private var synthesizingChars = 0
    private var failures = 0
    private val voice = ArrayDeque<ByteArray>()
    private var voiceOffset = 0
    private var voiceBytes = 0

    /** Positions in what was written to the track since it was last flushed. */
    private var written = 0L
    private var voiceEnd = 0L
    private var played = 0L
    private var playedMovedMs = 0L

    /** When there last was something to be heard, or that a reply began. */
    private var lastBusyMs = LONG_AGO
    private var lastVoiceMs = LONG_AGO

    /** When Muse's own audio would have been over. */
    private var originalUntilMs = LONG_AGO

    /** A flush that was taken for a change of replies, until the new reply goes on; else [LONG_AGO]. */
    private var switchedMs = LONG_AGO
    private var switchSeen = false
    private var writesSinceSwitch = 0
    private var bargeInMs = LONG_AGO

    override val queueCapacityBytes: Int
        get() = track.queueCapacityBytes

    override val queuedBytes: Int
        get() = lock.withLock { if (passing) track.queuedBytes else queuedLocked(nowMs()) }

    fun start() {
        Thread(::synthesisLoop, "tts-synthesis").start()
        Thread(::playbackLoop, "tts-playback").apply { priority = Thread.MAX_PRIORITY }.start()
    }

    /** Muse's own audio: dropped, but it tells how long the reply goes on. */
    override fun writePcm(pcm: ByteArray): Int {
        lock.withLock {
            if (!passing) {
                val now = nowMs()
                originalUntilMs = maxOf(now, originalUntilMs) + pcm.size / BYTES_PER_MS
                if (switchedMs != LONG_AGO && ++writesSinceSwitch >= 2) switchedMs = LONG_AGO
                return queuedLocked(now)
            }
        }
        return track.writePcm(pcm)
    }

    /**
     * The SDK flushes when the user interrupts, and also when the audio of a new reply comes while the last one still
     * plays. The words of the new reply are some 24 ms ahead of its audio, so then they are here already, and neither
     * they nor the end of the last reply may be lost. Such a flush is the first soon after a reply's first words.
     * Should it have been an interruption after all, the reply does not go on, and [pump] drops it a little later.
     */
    override fun flushPcm(): Int {
        lock.withLock {
            if (!passing) {
                val now = nowMs()
                val requested = now - bargeInMs < BARGE_IN_WINDOW_MS
                bargeInMs = LONG_AGO
                if (!requested && !switchSeen && now - firstDeltaMs <= SWITCH_WINDOW_MS) {
                    switchSeen = true
                    switchedMs = now
                    writesSinceSwitch = 0
                    return 0
                }
            }
        }
        return drop()
    }

    /** The user asked for silence, so the flush that follows is no change of replies. */
    fun bargeIn() {
        lock.withLock { bargeInMs = nowMs() }
        drop()
    }

    fun onEvent(event: VoiceCallEvent) {
        when (event) {
            is VoiceCallEvent.TranscriptDelta -> if (event.text.isNotEmpty()) onDelta(event.responseId, event.text)
            // Noise gives replies without a word. They end nothing.
            is VoiceCallEvent.TranscriptDone -> if (event.text.isNotBlank()) onDone(event.responseId, event.text)
            // Follows a flush for a stuck or ended call.
            is VoiceCallEvent.PlaybackFlushed -> if (lock.withLock { switchedMs != LONG_AGO }) drop()
            else -> Unit
        }
    }

    private fun onDelta(id: String?, text: String) = lock.withLock {
        if (closed || passing) return@withLock
        val now = nowMs()
        openLocked(id, now)
        lastDeltaMs = now
        responseHasText = true
        chunker.append(text).forEach(::enqueueLocked)
        changed.signalAll()
    }

    private fun onDone(id: String?, text: String) = lock.withLock {
        if (closed || passing) return@withLock
        val current = id == responseId && responseHasText
        if (!current) {
            // Late, for a reply that another has followed.
            if (id != null && id in heardResponses) return@withLock
            // It came without deltas.
            openLocked(id, nowMs())
            responseHasText = true
            chunker.append(text).forEach(::enqueueLocked)
        }
        switchedMs = LONG_AGO
        chunker.finish()?.let(::enqueueLocked)
        responseOpen = false
        changed.signalAll()
    }

    private fun openLocked(id: String?, now: Long) {
        // The same reply goes on. One without an id does so until it is done or dropped.
        if (id == responseId && (responseOpen || id != null)) {
            switchedMs = LONG_AGO
            responseOpen = true
            return
        }
        chunker.finish()?.let(::enqueueLocked)
        chunker.startReply()
        responseId = id
        responseOpen = true
        responseHasText = false
        if (id != null) {
            heardResponses.addLast(id)
            if (heardResponses.size > 16) heardResponses.removeFirst()
        }
        firstDeltaMs = now
        lastBusyMs = now
        switchSeen = false
        switchedMs = LONG_AGO
    }

    private fun enqueueLocked(text: String) {
        texts.addLast(text)
    }

    /** Stops at once and forgets all that was to be said. Returns how much audio that was. */
    private fun drop(): Int {
        val ours = lock.withLock {
            generation++
            chunker.clear()
            texts.clear()
            val bytes = voiceBytes
            clearVoiceLocked()
            synthesizingChars = 0
            responseOpen = false
            firstDeltaMs = LONG_AGO
            switchedMs = LONG_AGO
            lastBusyMs = LONG_AGO
            originalUntilMs = LONG_AGO
            changed.signalAll()
            bytes
        }
        return ours + track.flushPcm()
    }

    private fun clearVoiceLocked() {
        voice.clear()
        voiceOffset = 0
        voiceBytes = 0
        written = 0L
        voiceEnd = 0L
        played = 0L
    }

    private fun updatePlayedLocked(now: Long) {
        val at = (written - track.queuedBytes).coerceAtLeast(0L)
        if (at > played) {
            played = at
            playedMovedMs = now
        }
    }

    /** The voice still to be heard, synthesized or not. */
    private fun unheardLocked(now: Long): Long {
        updatePlayedLocked(now)
        val chars = chunker.pendingChars + texts.sumOf { it.length } + synthesizingChars
        val inTrack = (voiceEnd - played).coerceAtLeast(0L)
        if (inTrack > 0 || voiceBytes > 0) lastVoiceMs = now
        return inTrack + voiceBytes + chars.toLong() * BYTES_PER_CHAR
    }

    private fun queuedLocked(now: Long): Int {
        val unheard = unheardLocked(now)
        val limit = (track.queueCapacityBytes - RealtimeVoiceCall.FRAME_BYTES).toLong()
        return when {
            unheard > 0 -> {
                lastBusyMs = now
                // At the full capacity the SDK would stop writing. And it gives up on playback whose length does not
                // change for long, so the capped value moves as well.
                if (unheard < limit) unheard.toInt().coerceAtLeast(2) else (limit - unheard % CAP_SWING).toInt()
            }
            // The words of a reply come in steps, between which the voice may have caught up.
            responseOpen && now < originalUntilMs -> moving(now)
            now - lastBusyMs < SETTLE_MS -> moving(now)
            else -> 0
        }
    }

    private fun moving(now: Long): Int = (RealtimeVoiceCall.FRAME_BYTES + now % 100 * 2).toInt()

    // Synthesis

    private fun synthesisLoop() {
        try {
            if (!synthesizer.prepare()) {
                Log.w(TAG, "No local voice for this call: Muse's own audio is played")
                passOn()
                return
            }
            while (true) {
                lock.withLock {
                    while (!closed && !passing && !canSynthesizeLocked()) changed.await()
                    if (closed || passing) return
                }
                synthesizeNext()
            }
        } catch (e: Throwable) {
            Log.e(TAG, "The local voice failed", e)
            passOn()
        } finally {
            synthesizer.close()
        }
    }

    private fun canSynthesizeLocked() = texts.isNotEmpty() && voiceBytes < LOOKAHEAD_BYTES

    /** Synthesizes one piece, if there is one and room for it. */
    internal fun synthesizeNext(): Boolean {
        val text: String
        val begun: Int
        lock.withLock {
            if (!canSynthesizeLocked()) return false
            text = texts.removeFirst()
            synthesizingChars = text.length
            begun = generation
        }
        val pcm = synthesizer.synthesize(text)
        val broken = lock.withLock {
            if (begun != generation) return true
            synthesizingChars = 0
            if (pcm == null) {
                failures++
            } else {
                failures = 0
                if (pcm.isNotEmpty()) {
                    voice.addLast(pcm)
                    voiceBytes += pcm.size
                }
            }
            changed.signalAll()
            failures >= MAX_FAILURES
        }
        if (broken) {
            Log.w(TAG, "$MAX_FAILURES failures in a row: Muse's own audio is played")
            passOn()
        }
        return true
    }

    internal fun passOn() = lock.withLock {
        passing = true
        generation++
        chunker.clear()
        texts.clear()
        voice.clear()
        voiceBytes = 0
        changed.signalAll()
    }

    // Playback

    private fun playbackLoop() {
        try {
            while (true) {
                val waitMs = pump()
                lock.withLock {
                    if (closed || passing) return
                    if (waitMs == null) {
                        if (isIdleLocked()) changed.await()
                    } else {
                        changed.await(waitMs, TimeUnit.MILLISECONDS)
                    }
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "The playback of the local voice failed", e)
            passOn()
        }
    }

    private fun isIdleLocked() = !closed && !passing && voiceBytes == 0 && voiceEnd <= played &&
        chunker.pendingChars == 0 && switchedMs == LONG_AGO

    /** Does what is due and fills the track. Returns how long until it has to be called again, null for until something changes. */
    internal fun pump(): Long? {
        val interrupted = lock.withLock {
            if (closed || passing) return null
            val now = nowMs()
            unheardLocked(now)
            speakRestLocked(now)
            switchedMs != LONG_AGO && now - switchedMs > SWITCH_CONFIRM_MS
        }
        // The reply did not go on after the flush: it was an interruption.
        if (interrupted) drop()
        while (feed()) Unit
        return lock.withLock { if (isIdleLocked()) null else TICK_MS }
    }

    /** Text that has waited too long for the end of its clause. */
    private fun speakRestLocked(now: Long) {
        if (chunker.pendingChars == 0) return
        if (now - lastDeltaMs >= REST_AFTER_MS) {
            // The reply seems to have ended without saying so. Were the text kept, the microphone would stay shut.
            chunker.finish()?.let(::enqueueLocked)
            changed.signalAll()
            return
        }
        val dry = voiceBytes == 0 && voiceEnd <= played && texts.isEmpty() && synthesizingChars == 0
        if (dry && now - maxOf(lastVoiceMs, firstDeltaMs) >= DRY_MS) {
            chunker.cutEarly()?.let {
                enqueueLocked(it)
                changed.signalAll()
            }
        }
    }

    /** Writes one frame of voice, or of silence where the track needs it. Returns whether to go on at once. */
    private fun feed(): Boolean {
        val frame: ByteArray
        val isVoice: Boolean
        val hasRoom: Boolean
        val begun: Int
        lock.withLock {
            if (closed || passing) return false
            val now = nowMs()
            updatePlayedLocked(now)
            hasRoom = track.queuedBytes + RealtimeVoiceCall.FRAME_BYTES <= track.queueCapacityBytes
            isVoice = hasRoom && voiceBytes > 0
            begun = generation
            frame = when {
                isVoice -> {
                    if (voiceEnd <= played) playedMovedMs = now
                    nextFrameLocked()
                }
                // An Android track plays only once its buffer has been full, so the end of a short piece needs company,
                // of the next piece if that is about to come.
                voiceEnd > played && now - playedMovedMs >= (if (texts.isEmpty() && synthesizingChars == 0) STALL_MS else STALL_FOR_NEXT_MS) ->
                    ByteArray(RealtimeVoiceCall.FRAME_BYTES)
                else -> return false
            }
        }
        track.writePcm(frame)
        val void = lock.withLock {
            if (begun == generation) {
                written += frame.size
                if (isVoice) voiceEnd = written
                false
            } else {
                true
            }
        }
        // Everything was dropped meanwhile, and this frame may have come after the track's flush.
        if (void) track.flushPcm()
        return hasRoom && !void
    }

    private fun nextFrameLocked(): ByteArray {
        val from = voice.first()
        val size = minOf(RealtimeVoiceCall.FRAME_BYTES, from.size - voiceOffset)
        val frame = from.copyOfRange(voiceOffset, voiceOffset + size)
        voiceOffset += size
        voiceBytes -= size
        if (voiceOffset == from.size) {
            voice.removeFirst()
            voiceOffset = 0
        }
        // There may be room for more synthesis.
        changed.signalAll()
        return frame
    }

    /** Ends both threads, the one in the middle of a synthesis after it; the synthesizer is closed then. */
    override fun close() {
        lock.withLock {
            closed = true
            generation++
            texts.clear()
            clearVoiceLocked()
            changed.signalAll()
        }
    }

    companion object {
        private const val TAG = "ChibiTts"
        private const val LONG_AGO = Long.MIN_VALUE / 2
        private const val BYTES_PER_MS = RealtimeVoiceCall.SAMPLE_RATE * 2 / 1000

        /** About 6 characters a second. */
        internal const val BYTES_PER_CHAR = 8_000

        /** No divisor of what is played between two looks of the SDK, 100 ms or 4800 bytes, or it would see no change. */
        private const val CAP_SWING = 4_006

        /** From the last sample leaving the track until the room is quiet. */
        internal const val SETTLE_MS = 300L

        /** The flush came 16 to 24 ms after the first words (2026-12-23, 3 of 3). */
        internal const val SWITCH_WINDOW_MS = 500L
        internal const val SWITCH_CONFIRM_MS = 1_500L
        private const val BARGE_IN_WINDOW_MS = 2_000L

        /** Deltas come every 1280 ms at most. */
        internal const val REST_AFTER_MS = 2_500L
        internal const val DRY_MS = 700L
        private const val STALL_MS = 80L
        private const val STALL_FOR_NEXT_MS = 350L
        private const val TICK_MS = 20L

        /** 15 s of voice, 720 KB. */
        private const val LOOKAHEAD_BYTES = 15 * RealtimeVoiceCall.SAMPLE_RATE * 2
        private const val MAX_FAILURES = 3
    }
}

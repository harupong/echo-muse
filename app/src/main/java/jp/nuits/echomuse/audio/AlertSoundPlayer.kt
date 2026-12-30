package jp.nuits.echomuse.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import jp.nuits.muse.protocol.RealtimeVoiceCall
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Synthesizes and plays alert/notification audio directly at 24 kHz mono PCM16LE:
 * - Timer ringing uses USAGE_ALARM with an intermittent pattern (~1.25s chime + ~1.05s silence)
 *   and gentle volume ramp-up so "Hey Muse" can still be recognized during silent gaps without AEC.
 * - Morning alarms use a distinct, softer rising motif (~1.3s + ~1.05s silence) with a slower
 *   "sunrise" volume ramp so waking up is gradual rather than startling.
 * - Reminder notifications (`alert.notify`) use USAGE_NOTIFICATION for a distinct one-shot chime
 *   with coalesced single-slot execution, cancellation on alert ringing, and monotonic timing.
 */
class AlertSoundPlayer(
    private val elapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
) {
    companion object {
        private const val TAG = "ChibiWakeWord"
        private const val SAMPLE_RATE = RealtimeVoiceCall.SAMPLE_RATE // 24000 Hz
        private const val SILENCE_GAP_MS = 1_850L
        private const val BURST_TAIL_MS = 450L
        private const val MAX_RING_DURATION_MS = 10 * 60_000L
        private val RAMP_GAINS = floatArrayOf(0.45f, 0.65f, 0.82f, 1.0f)
        private val ALARM_RAMP_GAINS = floatArrayOf(0.25f, 0.42f, 0.60f, 0.78f, 0.92f, 1.0f)
    }

    private data class ToneSpec(
        val freqHz: Double,
        val durationMs: Int,
        val startOffsetMs: Int,
        val amplitude: Double,
        val decayRate: Double = 6.5,
    )

    private val ringGeneration = AtomicInteger(0)
    private val ringing = AtomicBoolean(false)
    private val ringingAlarmMotif = AtomicBoolean(false)
    @Volatile
    private var burstActive = false
    @Volatile
    private var burstAudibleUntilElapsedMs = Long.MIN_VALUE
    private val trackLock = Any()
    private var activeRingTrack: AudioTrack? = null
    private var activeRingTrackGen: Int = 0
    @Volatile
    private var ringThread: Thread? = null

    private val notifyGeneration = AtomicInteger(0)
    private val notifyTrackLock = Any()
    private var activeNotifyTrack: AudioTrack? = null
    private var activeNotifyTrackGen: Int = 0
    private val notifyExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "echomuse-notify-chime").apply { isDaemon = true }
    }

    // Warm, distinct 5-note timer motif (~1.25s) followed by 1.05s silence for wake-word capture.
    private val timerPatternPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 1250,
            tones = listOf(
                ToneSpec(freqHz = 783.99, durationMs = 240, startOffsetMs = 0, amplitude = 0.60, decayRate = 6.0),    // G5
                ToneSpec(freqHz = 987.77, durationMs = 240, startOffsetMs = 180, amplitude = 0.62, decayRate = 6.0),  // B5
                ToneSpec(freqHz = 1174.66, durationMs = 340, startOffsetMs = 360, amplitude = 0.66, decayRate = 5.5), // D6
                ToneSpec(freqHz = 783.99, durationMs = 220, startOffsetMs = 740, amplitude = 0.56, decayRate = 6.5),  // G5
                ToneSpec(freqHz = 1174.66, durationMs = 320, startOffsetMs = 910, amplitude = 0.64, decayRate = 5.5), // D6
            ),
        )
    }

    // Gentle rising morning motif (~1.3s): C5-E5-G5-C6 arpeggio resolving on a soft E6/G5 pair,
    // followed by 1.05s silence so "Hey Muse" can still be heard between bursts.
    private val alarmPatternPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 1300,
            tones = listOf(
                ToneSpec(freqHz = 523.25, durationMs = 300, startOffsetMs = 0, amplitude = 0.52, decayRate = 4.5),    // C5
                ToneSpec(freqHz = 659.25, durationMs = 300, startOffsetMs = 190, amplitude = 0.54, decayRate = 4.5),  // E5
                ToneSpec(freqHz = 783.99, durationMs = 320, startOffsetMs = 380, amplitude = 0.56, decayRate = 4.5),  // G5
                ToneSpec(freqHz = 1046.50, durationMs = 420, startOffsetMs = 580, amplitude = 0.58, decayRate = 4.0), // C6
                ToneSpec(freqHz = 1318.51, durationMs = 420, startOffsetMs = 860, amplitude = 0.48, decayRate = 4.0), // E6
                ToneSpec(freqHz = 783.99, durationMs = 420, startOffsetMs = 860, amplitude = 0.30, decayRate = 4.0),  // G5 (harmony)
            ),
        )
    }

    // Pleasant 3-note reminder notification chime (~760ms), clearly distinct from wake/timer chimes.
    private val notificationChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 760,
            tones = listOf(
                ToneSpec(freqHz = 659.25, durationMs = 240, startOffsetMs = 0, amplitude = 0.55, decayRate = 7.0),   // E5
                ToneSpec(freqHz = 880.00, durationMs = 260, startOffsetMs = 170, amplitude = 0.58, decayRate = 6.5), // A5
                ToneSpec(freqHz = 1318.51, durationMs = 380, startOffsetMs = 350, amplitude = 0.56, decayRate = 5.5), // E6
            ),
        )
    }

    fun isRinging(): Boolean = ringing.get()

    /** Active ringing generation (> 0) while ringing, or 0 when idle. */
    fun currentRingGeneration(): Int = if (ringing.get()) ringGeneration.get() else 0

    /** True while an alert chime burst is playing or its tail (output latency and echo, [BURST_TAIL_MS]) is decaying. */
    fun isBurstAudible(): Boolean = burstActive || elapsedMsProvider() < burstAudibleUntilElapsedMs

    /** True while ringing with the morning-alarm motif (as opposed to the timer motif). */
    fun isRingingAlarmMotif(): Boolean = ringing.get() && ringingAlarmMotif.get()

    fun startRinging(isAlarm: Boolean = false, onAutoTimeout: (() -> Unit)? = null) {
        // Cancel any pending/playing notification chime so it cannot bleed into timer silence gaps (M8).
        cancelNotificationChimes()
        val gen = ringGeneration.incrementAndGet()
        ringingAlarmMotif.set(isAlarm)
        ringing.set(true)
        val gains = if (isAlarm) ALARM_RAMP_GAINS else RAMP_GAINS
        stopActiveRingTrackImmediate(expectedGen = null)
        ringThread?.interrupt()

        val worker = Thread({
            // Use monotonic clock for ring duration & burst wait so NTP/clock jumps never break ringing (M2).
            val startedAtElapsedMs = elapsedMsProvider()
            var cycle = 0
            try {
                while (ringing.get() && ringGeneration.get() == gen) {
                    if (elapsedMsProvider() - startedAtElapsedMs >= MAX_RING_DURATION_MS) {
                        if (ringGeneration.get() == gen) {
                            ringing.set(false)
                            onAutoTimeout?.invoke()
                        }
                        break
                    }
                    val gain = gains[cycle.coerceAtMost(gains.lastIndex)]
                    playOneRingBurst(gen, gain, isAlarm)
                    cycle += 1
                    if (!ringing.get() || ringGeneration.get() != gen) break
                    val gapDeadline = elapsedMsProvider() + SILENCE_GAP_MS
                    while (ringing.get() && ringGeneration.get() == gen) {
                        val rem = gapDeadline - elapsedMsProvider()
                        if (rem <= 0L) break
                        try {
                            Thread.sleep(rem.coerceAtMost(60L))
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            } finally {
                // Only stop track if it belongs to this generation so an old thread never kills a new ring (L1).
                stopActiveRingTrackImmediate(expectedGen = gen)
            }
        }, "echomuse-alert-ring-$gen").apply {
            isDaemon = true
        }
        ringThread = worker
        worker.start()
    }

    fun stopRinging() {
        ringGeneration.incrementAndGet()
        ringing.set(false)
        ringingAlarmMotif.set(false)
        if (burstActive) {
            burstAudibleUntilElapsedMs = elapsedMsProvider() + BURST_TAIL_MS
            burstActive = false
        }
        stopActiveRingTrackImmediate(expectedGen = null)
        ringThread?.interrupt()
        ringThread = null
    }

    /**
     * Schedules a one-shot notification chime, coalescing any superseded queued chimes and
     * re-evaluating priority via [acquirePolicy] right before playback (M8).
     */
    fun playNotificationChime(
        acquirePolicy: () -> NotificationAudioPolicy,
        onFinished: () -> Unit,
    ) {
        val gen = notifyGeneration.incrementAndGet()
        stopActiveNotifyTrackImmediate(expectedGen = null)
        notifyExecutor.execute {
            if (notifyGeneration.get() != gen || ringing.get()) {
                return@execute
            }
            val policy = acquirePolicy()
            if (policy == NotificationAudioPolicy.SUPPRESS) {
                return@execute
            }
            var track: AudioTrack? = null
            try {
                if (notifyGeneration.get() != gen || ringing.get()) {
                    return@execute
                }
                val gain = if (policy == NotificationAudioPolicy.SOFT) 0.35f else 0.90f
                val pcm = notificationChimePcm
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                synchronized(notifyTrackLock) {
                    if (notifyGeneration.get() != gen || ringing.get()) {
                        track.release()
                        track = null
                        return@execute
                    }
                    activeNotifyTrack = track
                    activeNotifyTrackGen = gen
                }
                track?.setVolume(gain)
                track?.write(pcm, 0, pcm.size)
                track?.play()

                val durationMs = (pcm.size / 2L) * 1000L / SAMPLE_RATE + 80L
                val deadline = elapsedMsProvider() + durationMs
                while (notifyGeneration.get() == gen && !ringing.get()) {
                    val rem = deadline - elapsedMsProvider()
                    if (rem <= 0L) break
                    Thread.sleep(rem.coerceAtMost(50L))
                }
            } catch (_: InterruptedException) {
            } catch (_: Exception) {
            } finally {
                synchronized(notifyTrackLock) {
                    if (activeNotifyTrack === track && activeNotifyTrackGen == gen) {
                        activeNotifyTrack = null
                        activeNotifyTrackGen = 0
                    }
                }
                try {
                    track?.pause()
                    track?.flush()
                    track?.stop()
                } catch (_: Exception) {
                }
                try {
                    track?.release()
                } catch (_: Exception) {
                }
                onFinished()
            }
        }
    }

    fun cancelNotificationChimes() {
        notifyGeneration.incrementAndGet()
        stopActiveNotifyTrackImmediate(expectedGen = null)
    }

    private fun playOneRingBurst(gen: Int, gain: Float, isAlarm: Boolean) {
        var track: AudioTrack? = null
        try {
            val pcm = if (isAlarm) alarmPatternPcm else timerPatternPcm
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            synchronized(trackLock) {
                if (!ringing.get() || ringGeneration.get() != gen) {
                    track.release()
                    track = null
                    return
                }
                activeRingTrack = track
                activeRingTrackGen = gen
            }
            track?.setVolume(gain)
            track?.write(pcm, 0, pcm.size)
            val burstStartMs = elapsedMsProvider()
            burstActive = true
            if (Log.isLoggable(TAG, Log.VERBOSE)) {
                Log.v(TAG, "Alert burst start: gen=$gen isAlarm=$isAlarm gain=$gain t=$burstStartMs")
            }
            track?.play()

            val durationMs = (pcm.size / 2L) * 1000L / SAMPLE_RATE + 80L
            val deadline = burstStartMs + durationMs
            while (ringing.get() && ringGeneration.get() == gen) {
                val rem = deadline - elapsedMsProvider()
                if (rem <= 0L) break
                Thread.sleep(rem.coerceAtMost(50L))
            }
            if (Log.isLoggable(TAG, Log.VERBOSE)) {
                Log.v(TAG, "Alert burst end: gen=$gen t=${elapsedMsProvider()}")
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        } finally {
            burstAudibleUntilElapsedMs = elapsedMsProvider() + BURST_TAIL_MS
            burstActive = false
            synchronized(trackLock) {
                if (activeRingTrack === track && activeRingTrackGen == gen) {
                    activeRingTrack = null
                    activeRingTrackGen = 0
                }
            }
            try {
                track?.pause()
                track?.flush()
                track?.stop()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun stopActiveRingTrackImmediate(expectedGen: Int?) {
        val tr = synchronized(trackLock) {
            if (expectedGen != null && activeRingTrackGen != expectedGen) {
                return
            }
            val prev = activeRingTrack
            activeRingTrack = null
            activeRingTrackGen = 0
            prev
        }
        if (tr != null) {
            try {
                tr.pause()
                tr.flush()
                tr.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun stopActiveNotifyTrackImmediate(expectedGen: Int?) {
        val tr = synchronized(notifyTrackLock) {
            if (expectedGen != null && activeNotifyTrackGen != expectedGen) {
                return
            }
            val prev = activeNotifyTrack
            activeNotifyTrack = null
            activeNotifyTrackGen = 0
            prev
        }
        if (tr != null) {
            try {
                tr.pause()
                tr.flush()
                tr.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun synthesize(totalDurationMs: Int, tones: List<ToneSpec>): ByteArray {
        val totalSamples = (SAMPLE_RATE * totalDurationMs) / 1000
        val mix = DoubleArray(totalSamples)
        for (tone in tones) {
            val startIdx = (SAMPLE_RATE * tone.startOffsetMs) / 1000
            val lenSamples = (SAMPLE_RATE * tone.durationMs) / 1000
            val attackSamples = ((SAMPLE_RATE * 10) / 1000).coerceAtLeast(1)
            val releaseSamples = ((SAMPLE_RATE * 24) / 1000).coerceAtLeast(1)
            for (i in 0 until lenSamples) {
                val outIdx = startIdx + i
                if (outIdx >= totalSamples) break
                val t = i.toDouble() / SAMPLE_RATE
                val attack = if (i < attackSamples) {
                    0.5 * (1.0 - cos(PI * i / attackSamples))
                } else {
                    1.0
                }
                val rem = lenSamples - 1 - i
                val release = if (rem < releaseSamples) {
                    0.5 * (1.0 - cos(PI * rem / releaseSamples))
                } else {
                    1.0
                }
                val env = attack * release * exp(-tone.decayRate * t)
                val wave = 0.78 * sin(2.0 * PI * tone.freqHz * t) +
                    0.16 * sin(2.0 * PI * (tone.freqHz * 2.0) * t) +
                    0.06 * sin(2.0 * PI * (tone.freqHz * 3.0) * t)
                mix[outIdx] += tone.amplitude * env * wave
            }
        }
        val bytes = ByteArray(totalSamples * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalSamples) {
            val clamped = mix[i].coerceIn(-0.95, 0.95)
            bb.putShort((clamped * 32767.0).roundToInt().toShort())
        }
        return bytes
    }
}

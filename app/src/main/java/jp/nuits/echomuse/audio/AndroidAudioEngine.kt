package jp.nuits.echomuse.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import jp.nuits.muse.protocol.RealtimeVoiceCall
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

object EarconPlayer {
    private const val SAMPLE_RATE = RealtimeVoiceCall.SAMPLE_RATE // 24000 Hz

    private data class ToneSpec(
        val freqHz: Double,
        val durationMs: Int,
        val startOffsetMs: Int,
        val amplitude: Double,
        val decayRate: Double = 7.5,
    )

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "echomuse-earcon").apply { isDaemon = true }
    }

    // Distinct ascending 2-note chime (C5 -> G5, ~270ms) on "Hey Muse" detection / tap
    private val wakeChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 270,
            tones = listOf(
                ToneSpec(freqHz = 523.25, durationMs = 115, startOffsetMs = 0, amplitude = 0.56, decayRate = 8.0),
                ToneSpec(freqHz = 783.99, durationMs = 185, startOffsetMs = 85, amplitude = 0.62, decayRate = 7.0),
            ),
        )
    }

    // Crisp soft bell ping (C6, ~130ms) when Muse server connection is ready and listening
    private val readyChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 135,
            tones = listOf(
                ToneSpec(freqHz = 1046.50, durationMs = 130, startOffsetMs = 0, amplitude = 0.44, decayRate = 12.0),
            ),
        )
    }

    // Warm descending 2-note chime (G5 -> C5, ~250ms) when voice call ends
    private val endChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 250,
            tones = listOf(
                ToneSpec(freqHz = 783.99, durationMs = 100, startOffsetMs = 0, amplitude = 0.45, decayRate = 9.0),
                ToneSpec(freqHz = 523.25, durationMs = 165, startOffsetMs = 80, amplitude = 0.48, decayRate = 8.0),
            ),
        )
    }

    // Two quick high notes (E6 -> A6, ~240ms) when a timer was set or stopped on the device itself
    private val confirmChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 240,
            tones = listOf(
                ToneSpec(freqHz = 1318.51, durationMs = 90, startOffsetMs = 0, amplitude = 0.42, decayRate = 10.0),
                ToneSpec(freqHz = 1760.00, durationMs = 150, startOffsetMs = 90, amplitude = 0.42, decayRate = 9.0),
            ),
        )
    }

    fun playWakeChime() = playPcmAsync(wakeChimePcm)
    fun playReadyChime() = playPcmAsync(readyChimePcm)
    fun playEndChime() = playPcmAsync(endChimePcm)
    fun playConfirmChime() = playPcmAsync(confirmChimePcm)

    private fun synthesize(totalDurationMs: Int, tones: List<ToneSpec>): ByteArray {
        val totalSamples = (SAMPLE_RATE * totalDurationMs) / 1000
        val mix = DoubleArray(totalSamples)
        for (tone in tones) {
            val startIdx = (SAMPLE_RATE * tone.startOffsetMs) / 1000
            val lenSamples = (SAMPLE_RATE * tone.durationMs) / 1000
            val attackSamples = ((SAMPLE_RATE * 8) / 1000).coerceAtLeast(1)
            val releaseSamples = ((SAMPLE_RATE * 18) / 1000).coerceAtLeast(1)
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
                // Fundamental + gentle 2nd harmonic for warm smart-speaker bell timber
                val wave = 0.82 * sin(2.0 * PI * tone.freqHz * t) +
                    0.18 * sin(2.0 * PI * (tone.freqHz * 2.0) * t)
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

    private fun playPcmAsync(pcm: ByteArray) {
        executor.execute {
            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) AudioAttributes.USAGE_ASSISTANT
                                else AudioAttributes.USAGE_MEDIA
                            )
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
                track.write(pcm, 0, pcm.size)
                track.play()
                val durationMs = (pcm.size / 2L) * 1000L / SAMPLE_RATE
                Thread.sleep(durationMs + 90L)
            } catch (_: Exception) {
            } finally {
                try {
                    track?.stop()
                } catch (_: Exception) {
                }
                try {
                    track?.release()
                } catch (_: Exception) {
                }
            }
        }
    }
}

/** The open microphone, read as 24 kHz mono PCM16. */
class MicStream internal constructor(
    private val record: AudioRecord,
    /** Opened for a call rather than for the wake word. Only on stock Fire OS do the two differ. */
    val forCall: Boolean,
    private val captures16k: Boolean,
) : Closeable {
    private val upsampler = Upsampler16To24()
    private val input = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES * 2 / 3)
    private var buffered = 0

    internal fun start() = record.startRecording()

    val isRecording: Boolean get() = record.recordingState == AudioRecord.RECORDSTATE_RECORDING

    /** Reads into [out] from [offset]: the samples read, 0 when there are none yet, or an `AudioRecord` error. */
    fun read(out: ShortArray, offset: Int, count: Int): Int {
        if (!captures16k) return record.read(out, offset, count)
        val wanted = minOf(input.size, count * 2 / 3)
        val n = record.read(input, buffered, wanted - buffered)
        if (n < 0) return n
        buffered += n
        if (buffered < wanted) return 0
        buffered = 0
        return upsampler.process(input, wanted, out, offset)
    }

    override fun close() {
        try {
            record.stop()
        } catch (_: Exception) {
        }
        record.release()
    }
}

class AndroidMic24kCapture(private val besideAlexa: Boolean = StockAlexa.isPresent) {

    /**
     * Beside Alexa only 16 kHz mono will do: Fire OS's audio HAL delivers that whatever else it is asked for. With
     * VOICE_RECOGNITION, which Alexa records with itself, its echo canceller runs once per client and Alexa loses every
     * other frame; MIC and VOICE_COMMUNICATION leave it alone. The latter takes much more of the speaker's sound out.
     */
    fun open(forCall: Boolean): MicStream {
        val sources = when {
            !besideAlexa -> intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            forCall -> intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)
            else -> intArrayOf(MediaRecorder.AudioSource.MIC)
        }
        val sampleRate = if (besideAlexa) 16_000 else RealtimeVoiceCall.SAMPLE_RATE
        return MicStream(openRecord(sources, sampleRate), forCall = besideAlexa && forCall, captures16k = besideAlexa)
    }

    /**
     * Replaces the running [old] by one for the other use and returns the one that runs now: one of the old kind when the
     * other does not start, [old] itself when it does not even open. Throws when neither starts.
     *
     * Beside Alexa, Fire OS runs a single recording of all other apps and refuses to start a second one, so [old] has to
     * stop first. The next one is open by then: with no client left, the HAL would take its input down.
     */
    fun switchOver(old: MicStream, forCall: Boolean): MicStream {
        val next = try {
            open(forCall)
        } catch (_: Exception) {
            return old
        }
        old.close()
        if (startOrClose(next)) return next
        return openStarted(!forCall)
    }

    /** A running microphone. Throws when it does not start, which [AudioRecord] itself keeps quiet about. */
    fun openStarted(forCall: Boolean): MicStream {
        val stream = open(forCall)
        check(startOrClose(stream)) { "マイクの録音を開始できませんでした" }
        return stream
    }

    private fun startOrClose(stream: MicStream): Boolean {
        val runs = try {
            stream.start()
            stream.isRecording
        } catch (_: IllegalStateException) {
            false
        }
        if (!runs) stream.close()
        return runs
    }

    /** Whether [stream] has to be replaced now that a call is or is not going on. */
    fun mustReopen(stream: MicStream, callActive: Boolean): Boolean = besideAlexa && stream.forCall != callActive

    @SuppressLint("MissingPermission")
    private fun openRecord(sources: IntArray, sampleRate: Int): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(RealtimeVoiceCall.FRAME_BYTES * 8)
        for (src in sources) {
            try {
                val rec = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: Exception) {
            }
        }
        throw IllegalStateException("マイク初期化に失敗しました（RECORD_AUDIO権限を確認してください）")
    }

    companion object {
        fun shortsToLittleEndianBytes(shorts: ShortArray, count: Int = shorts.size): ByteArray {
            val bytes = ByteArray(count * 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts, 0, count)
            return bytes
        }

        fun shortRms(shorts: ShortArray, count: Int): Int {
            if (count <= 0) return 0
            var sumSq = 0.0
            for (i in 0 until count) {
                val v = shorts[i].toDouble()
                sumSq += v * v
            }
            return kotlin.math.sqrt(sumSq / count).toInt()
        }

        fun isPureDigitalSilence(shorts: ShortArray, count: Int): Boolean {
            if (count <= 0) return true
            for (i in 0 until count) {
                if (shorts[i].toInt() != 0) return false
            }
            return true
        }
    }
}

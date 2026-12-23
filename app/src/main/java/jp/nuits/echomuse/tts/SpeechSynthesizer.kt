package jp.nuits.echomuse.tts

import android.os.SystemClock
import android.util.Log
import java.io.Closeable

/** Turns text into speech. Used by one thread only, [close] included. */
interface SpeechSynthesizer : Closeable {
    /** Loads what it needs; false if it cannot speak. */
    fun prepare(): Boolean

    /** 24 kHz mono PCM16LE, empty if [text] has nothing to pronounce; null on error. */
    fun synthesize(text: String): ByteArray?
}

/** chibi-yomi and chibi-tts, in memory from [prepare] to [close]. */
class ChibiSpeechSynthesizer(private val models: TtsModelFiles, private val voice: String) : SpeechSynthesizer {
    private var handle = 0L

    override fun prepare(): Boolean {
        val startedAt = SystemClock.elapsedRealtime()
        handle = try {
            ChibiTtsNative.nativeCreate(models.yomi.path, models.voice.path, models.words.path, THREADS)
        } catch (e: LinkageError) {
            Log.e(TAG, "libchibi_tts.so is unavailable", e)
            0L
        }
        if (handle == 0L) return false
        Log.i(TAG, "Loaded in ${SystemClock.elapsedRealtime() - startedAt} ms: voice=$voice neon=${ChibiTtsNative.nativeIsNeonEnabled()}")
        return true
    }

    override fun synthesize(text: String): ByteArray? {
        val startedAt = SystemClock.elapsedRealtime()
        val pcm = ChibiTtsNative.nativeSynthesize(handle, text, voice, SPEED, GAIN) ?: return null
        // How long, never what was said.
        Log.i(TAG, "Spoke ${text.length} chars: ${pcm.size / 48} ms of audio in ${SystemClock.elapsedRealtime() - startedAt} ms")
        return pcm
    }

    override fun close() {
        if (handle == 0L) return
        ChibiTtsNative.nativeDestroy(handle)
        handle = 0L
        Log.i(TAG, "Released")
    }

    companion object {
        private const val TAG = "ChibiTts"

        /** Leaves two of the Echo Show 5's four cores to the call. */
        private const val THREADS = 2
        private const val SPEED = 1f

        /** The voices are louder than Muse's own and peak a little above full scale. */
        private const val GAIN = 0.9f
    }
}

package jp.nuits.echomuse.wakeword

import java.io.Closeable

enum class WakeWordEngineType(val code: String) {
    /** chibi-asr streaming kana recognizer matching an arbitrary Japanese name. */
    CHIBI_KANA("chibi_kana"),

    /** Meta's built-in fixed "Hey Muse" model. */
    HEY_MUSE("hey_muse"),
    ;

    companion object {
        fun fromCode(code: String?): WakeWordEngineType? = when (code?.trim()?.lowercase()) {
            "chibi_kana", "chibi" -> CHIBI_KANA
            "hey_muse", "heymuse" -> HEY_MUSE
            else -> null
        }
    }
}

/**
 * How sure the kana engine must be when it did not read the name letter by letter. Measured with "きなこ" behind
 * [SpeechGain], on recordings of the Echo Show 5 and on synthetic voices, down to 32 dB softer: misread calls scored
 * 0.47 to 0.67 ("キナカ", "キラコ", "キノコ"), the faintest of them 0.2 to 0.4; names and words that sound alike 0.43 at most
 * ("キナイコード", "ヒナコ"), the word キノコ 0.19, and noise 0.001.
 */
enum class KanaSensitivity(val code: String, val scoreThreshold: Float) {
    LOW("low", 0.60f),
    STANDARD("standard", 0.45f),
    HIGH("high", 0.35f),
    ;

    companion object {
        fun fromCode(code: String?): KanaSensitivity? = entries.firstOrNull { it.code == code?.trim()?.lowercase() }
    }
}

/**
 * Where the audio around a detected wake word lies, on the `elapsedRealtime` capture clock, so that a
 * request spoken in the same breath can be handed to Muse. See [OneBreathGate].
 */
data class WakeHandoff(
    /** Start of the audio that holds the wake word. */
    val wakeStartMs: Long,
    /** Capture time of the frame that completed the detecting chunk; the wake word ended before it. */
    val chunkEndMs: Long,
    /** The recognizer already read more speech after the wake word. */
    val kanaAfterWake: Boolean,
)

/** A wake-word engine fed from the microphone loop with 24 kHz mono PCM16. */
interface WakeWordDetector : Closeable {
    /** Takes one capture frame. Returns true once per detection, which may stem from earlier frames. */
    fun feed24k(pcm24k: ShortArray, offset: Int = 0, count: Int = pcm24k.size): Boolean

    /** Tells the engine that the microphone is hardware-muted, instead of feeding it the zeros. */
    fun onMicMuted() {}

    /** Forgets all audio heard so far and any detection not yet returned by [feed24k]. */
    fun reset()

    /** False when the engine cannot detect anything any more and has to be replaced. */
    fun isAvailable(): Boolean

    /** The best score since the last call. */
    fun takePeakScore(): Float

    /** The audio position of the detection [feed24k] just reported, or null if the engine does not know it. */
    fun takeHandoff(): WakeHandoff? = null
}

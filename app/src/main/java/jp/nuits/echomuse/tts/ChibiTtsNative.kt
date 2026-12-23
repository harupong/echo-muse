package jp.nuits.echomuse.tts

/** JNI surface of `libchibi_tts.so` (see `native/chibi_tts/src/jni.rs` for the contract). */
object ChibiTtsNative {
    init {
        System.loadLibrary("chibi_tts")
    }

    /** Loads both models; 0 = error. Calls with one handle must not overlap. */
    @JvmStatic
    external fun nativeCreate(yomiPath: String, ttsPath: String, wordsPath: String, threads: Int): Long

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    /** The names of the voices in the file, one a line; `null` = not a voice model this library can speak with. */
    @JvmStatic
    external fun nativeListVoices(ttsPath: String): String?

    /** 24 kHz mono PCM16LE; empty = nothing to pronounce, `null` = error. [text] must be NFKC. */
    @JvmStatic
    external fun nativeSynthesize(handle: Long, text: String, voice: String, speed: Float, gain: Float): ByteArray?

    @JvmStatic
    external fun nativeIsNeonEnabled(): Boolean
}

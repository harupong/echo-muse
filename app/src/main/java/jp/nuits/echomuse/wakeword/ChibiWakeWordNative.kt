package jp.nuits.echomuse.wakeword

/** JNI surface of `libchibi_wakeword.so` (see `native/chibi_wakeword/src/jni.rs` for the contract). */
object ChibiWakeWordNative {
    init {
        System.loadLibrary("chibi_wakeword")
    }

    @JvmStatic
    external fun nativeCreate(modelPath: String, useRounded: Boolean): Long

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeReset(handle: Long)

    /** `""` = no chunk completed, `"<kana>\t<score>"` = chunk read, `null` = error (needs [nativeReset]). */
    @JvmStatic
    external fun nativeFeed24k(handle: Long, pcm24k: ShortArray, offset: Int, count: Int, targetKana: String): String?

    @JvmStatic
    external fun nativeIsNeonEnabled(): Boolean
}

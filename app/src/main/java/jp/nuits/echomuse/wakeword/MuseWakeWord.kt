package jp.nuits.echomuse.wakeword

import jp.nuits.muse.wakeword.WakeSensitivity
import jp.nuits.muse.wakeword.WakeWordDetector as SdkWakeWordDetector

/** The SDK's fixed "Hey Muse" model behind the interface it shares with the kana engine. */
class MuseWakeWord(sensitivity: WakeSensitivity = WakeSensitivity.DEFAULT) : WakeWordDetector {
    private val sdk = SdkWakeWordDetector(sensitivity)

    @Volatile
    private var closed = false

    // The SDK always reads from the start of the array.
    override fun feed24k(pcm24k: ShortArray, offset: Int, count: Int): Boolean =
        sdk.feed24k(if (offset == 0) pcm24k else pcm24k.copyOfRange(offset, offset + count), count)

    override fun takePeakScore(): Float = sdk.takePeakScore()

    override fun isAvailable(): Boolean = !closed

    override fun reset() = sdk.reset()

    override fun close() {
        closed = true
        sdk.close()
    }
}

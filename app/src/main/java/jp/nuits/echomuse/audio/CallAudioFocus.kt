package jp.nuits.echomuse.audio

import android.media.AudioManager
import android.util.Log

/**
 * Audio focus for the length of a call, for stock Fire OS only: Alexa's music stops for it, and Alexa taking the focus
 * is how this app learns that Alexa was called, which ends the Muse call.
 */
internal class CallAudioFocus(private val manager: AudioManager) {
    private var listener: AudioManager.OnAudioFocusChangeListener? = null

    /** Calls [onLost] at most once, unless [release] comes first. */
    @Suppress("DEPRECATION")
    @Synchronized
    fun acquire(onLost: () -> Unit) {
        release()
        val own = object : AudioManager.OnAudioFocusChangeListener {
            override fun onAudioFocusChange(change: Int) {
                // Alexa asks for no more than to be louder than the rest (LOSS_TRANSIENT_CAN_DUCK), but is listening then.
                if (change >= 0) return
                if (take(this)) onLost()
            }
        }
        listener = own
        // Refused only while the system itself is in a phone call. The Muse call goes on without it then.
        if (manager.requestAudioFocus(own, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) !=
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        ) Log.w("CallAudioFocus", "No audio focus for the call")
    }

    @Suppress("DEPRECATION")
    @Synchronized
    fun release() {
        listener?.let { manager.abandonAudioFocus(it) }
        listener = null
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun take(own: AudioManager.OnAudioFocusChangeListener): Boolean {
        if (listener !== own) return false
        manager.abandonAudioFocus(own)
        listener = null
        return true
    }
}

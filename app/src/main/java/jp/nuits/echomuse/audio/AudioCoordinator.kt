package jp.nuits.echomuse.audio

/**
 * Coordinates audio priority across all Echo Muse audio sources so higher-priority
 * cues (timers/alarms, Muse calls, reminder chimes) cleanly pause or duck lower-priority
 * playback (such as future background music) and only auto-resume when appropriate.
 *
 * Priority order (highest -> lowest):
 * 1. ALERT (timers / alarms - USAGE_ALARM)
 * 2. CALL (Muse realtime voice/video call - USAGE_ASSISTANT)
 * 3. NOTIFICATION (alert.notify reminder chime - USAGE_NOTIFICATION)
 * 4. MEDIA (future background music playback - USAGE_MEDIA)
 */
interface MediaPlaybackController {
    val isPlaying: Boolean
    fun pauseForInterruption()
    fun resumeAfterInterruption()
    fun duck(ducked: Boolean)
}

enum class NotificationAudioPolicy {
    /** Full volume notification chime (media is ducked while playing). */
    FULL,

    /** Softer chime while a Muse voice/video call is active. */
    SOFT,

    /** Suppress chime because a higher-priority alert is actively ringing. */
    SUPPRESS,
}

class AudioCoordinator {
    // Single lock serializes state transitions AND controller side-effects so pause/resume/duck
    // calls can never overtake each other across threads (L4).
    private val lock = Any()
    private var mediaController: MediaPlaybackController? = null
    private var mediaGeneration: Long = 0L
    private var pausedMediaForGen: Long? = null
    private var mediaDucked: Boolean = false

    private var alertRinging: Boolean = false
    private var callActive: Boolean = false
    private var notificationChimesActive: Int = 0

    fun registerMediaController(controller: MediaPlaybackController?) {
        synchronized(lock) {
            mediaController = controller
            pausedMediaForGen = null
            mediaDucked = false
            if (controller != null) {
                reconcileMediaLocked(controller)
            }
        }
    }

    /**
     * Call whenever background media explicitly stops, changes track by user command,
     * or starts fresh playback so stale auto-resume tokens are invalidated and active
     * higher-priority audio constraints are re-applied immediately.
     */
    fun notifyMediaStateChanged() {
        synchronized(lock) {
            mediaGeneration += 1
            pausedMediaForGen = null
            val ctrl = mediaController
            if (ctrl != null) {
                reconcileMediaLocked(ctrl)
            }
        }
    }

    fun isAlertRinging(): Boolean = synchronized(lock) { alertRinging }

    fun isCallActive(): Boolean = synchronized(lock) { callActive }

    fun onAlertRingingStarted() {
        synchronized(lock) {
            if (alertRinging) return
            alertRinging = true
            val ctrl = mediaController ?: return
            reconcileMediaLocked(ctrl)
        }
    }

    fun onAlertRingingStopped() {
        synchronized(lock) {
            if (!alertRinging) return
            alertRinging = false
            val ctrl = mediaController ?: return
            reconcileMediaLocked(ctrl)
        }
    }

    fun onCallStarted() {
        synchronized(lock) {
            if (callActive) return
            callActive = true
            val ctrl = mediaController ?: return
            reconcileMediaLocked(ctrl)
        }
    }

    fun onCallEnded() {
        synchronized(lock) {
            if (!callActive) return
            callActive = false
            val ctrl = mediaController ?: return
            reconcileMediaLocked(ctrl)
        }
    }

    /**
     * Requests permission to play a notification chime (e.g. `alert.notify`).
     * Caller MUST pair any non-SUPPRESS return value with [onNotificationChimeFinished].
     */
    fun beginNotificationChime(): NotificationAudioPolicy {
        synchronized(lock) {
            if (alertRinging) {
                return NotificationAudioPolicy.SUPPRESS
            }
            notificationChimesActive += 1
            val policy = if (callActive) NotificationAudioPolicy.SOFT else NotificationAudioPolicy.FULL
            val ctrl = mediaController
            if (ctrl != null) {
                reconcileMediaLocked(ctrl)
            }
            return policy
        }
    }

    fun onNotificationChimeFinished() {
        synchronized(lock) {
            if (notificationChimesActive > 0) {
                notificationChimesActive -= 1
            }
            val ctrl = mediaController ?: return
            reconcileMediaLocked(ctrl)
        }
    }

    private fun reconcileMediaLocked(ctrl: MediaPlaybackController) {
        val mustPause = alertRinging || callActive
        if (mustPause) {
            if (mediaDucked) {
                mediaDucked = false
                ctrl.duck(false)
            }
            if (pausedMediaForGen == null && ctrl.isPlaying) {
                pausedMediaForGen = mediaGeneration
                ctrl.pauseForInterruption()
            }
            return
        }

        // Neither alert nor call is active: resume if we paused for the current media generation.
        if (pausedMediaForGen != null) {
            val shouldResume = pausedMediaForGen == mediaGeneration
            pausedMediaForGen = null
            if (shouldResume) {
                ctrl.resumeAfterInterruption()
            }
        }

        val shouldDuck = notificationChimesActive > 0 && ctrl.isPlaying
        if (shouldDuck && !mediaDucked) {
            mediaDucked = true
            ctrl.duck(true)
        } else if (!shouldDuck && mediaDucked) {
            mediaDucked = false
            ctrl.duck(false)
        }
    }
}

package jp.nuits.echomuse.service

import jp.nuits.echomuse.wakeword.WakeWordEngineType

/** The notice on how to resume the VM replaces the clock. A call or the setup covers it, as an alert does. */
internal val EchoMuseUiState.showsSuspendedNotice: Boolean
    get() = effectiveStage == ScreenStage.STANDBY && suspendedVmId != null

/** Nothing moves about on the clock while something else is in front of it. */
internal val EchoMuseUiState.allowsStandbyMotion: Boolean
    get() = effectiveStage == ScreenStage.STANDBY && suspendedVmId == null && alertSnapshot.primaryAlert == null

/**
 * Whether the microphone listens for the wake word. A ringing alert can always be stopped by voice, even when
 * no call could follow: while unpaired, suspended, in the setup or right after a call. Beside Alexa the setup is not
 * on the screen by itself, so the wake word brings it up.
 */
internal fun EchoMuseUiState.listensForWakeWord(callActive: Boolean, micMuted: Boolean, nowElapsedMs: Long): Boolean {
    if (callActive || micMuted || !wakeWordEnabled) return false
    return alertSnapshot.hasRingingAlert || showsSetupOnWakeWord ||
        ((startsCallOnWakeWord || takesTimersAfterWakeWord) && nowElapsedMs >= postHangupGuardUntilElapsedMs)
}

/** Whether a timer asked for after the wake word is set on the device itself, which works while Muse sleeps. */
internal val EchoMuseUiState.takesTimersAfterWakeWord: Boolean
    get() = effectiveStage == ScreenStage.STANDBY && wakeWord.engine == WakeWordEngineType.CHIBI_KANA

/** Whether the wake word opens a call, rather than only stopping what rang. */
internal val EchoMuseUiState.startsCallOnWakeWord: Boolean
    get() = isPaired && suspendedVmId == null && effectiveStage == ScreenStage.STANDBY

/** Whether the wake word brings up the setup, as there is no Muse to call yet. */
internal val EchoMuseUiState.showsSetupOnWakeWord: Boolean
    get() = besideAlexa && effectiveStage == ScreenStage.SETUP && !pairingWindowOpen

/** When this app's screen gives way to Alexa's home again. Times are `elapsedRealtime`. */
internal class ReturnToAlexa {
    private var inUse = false
    private var dueAtMs = 0L

    /** Brought to the front, or touched. */
    fun onAttention(st: EchoMuseUiState, nowMs: Long) {
        dueAtMs = nowMs + UNTOUCHED_MS
        // A touch after a call counts for more than the end of it; the touch that ends it does not.
        if (!st.keepsScreen(nowMs)) inUse = false
    }

    private fun EchoMuseUiState.keepsScreen(nowMs: Long): Boolean =
        callPhase != CallPhase.IDLE || wakeFollowUpActive || pairingWindowOpen || alertSnapshot.primaryAlert != null ||
            (notice != null && nowMs - notice.postedAtElapsedMs < NOTICE_MS)

    fun isDue(st: EchoMuseUiState, nowMs: Long): Boolean {
        if (!st.besideAlexa) return false
        if (st.keepsScreen(nowMs)) {
            inUse = true
            return false
        }
        if (inUse) {
            inUse = false
            val unread = st.errorSeverity != ErrorSeverity.NONE || st.showsSuspendedNotice
            dueAtMs = nowMs + if (unread) UNREAD_MS else FINISHED_MS
        }
        return nowMs >= dueAtMs
    }

    internal companion object {
        const val UNTOUCHED_MS = 60_000L
        const val NOTICE_MS = 5_000L
        const val UNREAD_MS = 10_000L
        const val FINISHED_MS = 2_000L
    }
}

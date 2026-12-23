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
 * no call could follow: while unpaired, suspended, in the setup or right after a call.
 */
internal fun EchoMuseUiState.listensForWakeWord(callActive: Boolean, micMuted: Boolean, nowElapsedMs: Long): Boolean {
    if (callActive || micMuted || !wakeWordEnabled) return false
    return alertSnapshot.hasRingingAlert ||
        ((startsCallOnWakeWord || takesTimersAfterWakeWord) && nowElapsedMs >= postHangupGuardUntilElapsedMs)
}

/** Whether a timer asked for after the wake word is set on the device itself, which works while Muse sleeps. */
internal val EchoMuseUiState.takesTimersAfterWakeWord: Boolean
    get() = effectiveStage == ScreenStage.STANDBY && wakeWord.engine == WakeWordEngineType.CHIBI_KANA

/** Whether the wake word opens a call, rather than only stopping what rang. */
internal val EchoMuseUiState.startsCallOnWakeWord: Boolean
    get() = isPaired && suspendedVmId == null && effectiveStage == ScreenStage.STANDBY

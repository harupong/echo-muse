package jp.nuits.echomuse.service

import jp.nuits.echomuse.alert.ActiveAlert
import jp.nuits.echomuse.alert.AlertKind
import jp.nuits.echomuse.alert.AlertSnapshot
import jp.nuits.echomuse.wakeword.WakeWordSettings
import jp.nuits.echomuse.wakeword.WakeWordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyRulesTest {
    private val standby = EchoMuseUiState(hasSdkToken = true, isPaired = true, pairedOwnerKey = "a")

    private fun alert(ringing: Boolean) = AlertSnapshot(
        activeAlerts = listOf(
            ActiveAlert(
                occurrenceId = "occ",
                kind = AlertKind.ALARM,
                sourceId = "alm",
                title = "起床",
                body = "",
                startedAtEpochMs = 0,
                startedAtElapsedMs = 0,
                ringing = ringing,
                timedOut = !ringing,
                snoozeMinutesDefault = 9,
            ),
        ),
    )

    private fun EchoMuseUiState.listens(call: Boolean = false, muted: Boolean = false, now: Long = 5_000) =
        listensForWakeWord(call, muted, now)

    /** Where no wake word would open a call. */
    private val closedStates = mapOf(
        "unpaired" to standby.copy(isPaired = false),
        "suspended" to standby.copy(suspendedVmId = "vm"),
        "setup" to standby.copy(setupOverrideStep = 3),
    )

    @Test fun listensOnTheClockOnly() {
        assertTrue(standby.listens())
        assertTrue(standby.startsCallOnWakeWord)
        for ((name, state) in closedStates) {
            assertFalse(name, state.listens())
            assertFalse(name, state.startsCallOnWakeWord)
        }
        val afterCall = standby.copy(postHangupGuardUntilElapsedMs = 5_001)
        assertFalse(afterCall.listens())
        assertTrue(afterCall.listens(now = 5_001))
    }

    /** The kana engine hears timer requests, which need no Muse. */
    @Test fun listensForTimersWhileMuseSleeps() {
        val kana = WakeWordStatus.resolve(WakeWordSettings(lastSyncedMuseName = "きなこ"), chibiAvailable = true)
        for ((name, state) in closedStates) {
            assertEquals(name, name == "suspended", state.copy(wakeWord = kana).listens())
            assertFalse(name, state.copy(wakeWord = kana).startsCallOnWakeWord)
            assertFalse(name, state.takesTimersAfterWakeWord)
        }
        assertFalse(standby.copy(wakeWord = kana, postHangupGuardUntilElapsedMs = 5_001).listens())
    }

    @Test fun aRingingAlertCanBeStoppedByVoiceAnywhere() {
        for ((name, state) in closedStates + ("guard" to standby.copy(postHangupGuardUntilElapsedMs = 9_000))) {
            assertTrue(name, state.copy(alertSnapshot = alert(ringing = true)).listens())
            assertFalse(name, state.copy(alertSnapshot = alert(ringing = false)).listens())
        }
        // It only stops the ringing there: no call follows.
        for ((name, state) in closedStates) {
            assertFalse(name, state.copy(alertSnapshot = alert(ringing = true)).startsCallOnWakeWord)
        }
    }

    @Test fun ringingDoesNotOverrideTheSwitchTheMuteOrACall() {
        val ringing = standby.copy(alertSnapshot = alert(ringing = true))
        assertTrue(ringing.listens())
        assertFalse(ringing.listens(call = true))
        assertFalse(ringing.listens(muted = true))
        assertFalse(ringing.copy(wakeWordEnabled = false).listens())
    }

    @Test fun theClockRestsBehindAnythingElse() {
        assertTrue(standby.allowsStandbyMotion)
        assertFalse(standby.copy(alertSnapshot = alert(ringing = true)).allowsStandbyMotion)
        assertFalse(standby.copy(alertSnapshot = alert(ringing = false)).allowsStandbyMotion)
        assertFalse(standby.copy(callPhase = CallPhase.LISTENING).allowsStandbyMotion)
        for ((name, state) in closedStates) assertFalse(name, state.allowsStandbyMotion)
    }

    @Test fun anAlertGivesWayToTheScreenBeneathIt() {
        val suspended = standby.copy(suspendedVmId = "vm")
        for (state in listOf(suspended, suspended.copy(alertSnapshot = alert(ringing = true)))) {
            assertTrue(state.showsSuspendedNotice)
            assertEquals(ScreenStage.STANDBY, state.effectiveStage)
        }
        assertFalse(standby.showsSuspendedNotice)
        assertFalse(suspended.copy(callPhase = CallPhase.LISTENING).showsSuspendedNotice)
    }

    @Test
    fun besideAlexaTheWakeWordBringsUpTheSetup() {
        val unpaired = standby.copy(isPaired = false, hasSdkToken = false, besideAlexa = true)
        assertTrue(unpaired.showsSetupOnWakeWord)
        assertTrue(unpaired.listens())
        assertFalse("Hears nothing when muted", unpaired.listens(muted = true))
        assertFalse("Already on the screen", unpaired.copy(pairingWindowOpen = true).showsSetupOnWakeWord)
        assertFalse("The setup is the home screen", unpaired.copy(besideAlexa = false).showsSetupOnWakeWord)
        assertFalse(standby.copy(besideAlexa = true).showsSetupOnWakeWord)
    }

    @Test
    fun theScreenGoesBackToAlexaAfterACall() {
        val beside = standby.copy(besideAlexa = true)
        val timer = ReturnToAlexa().apply { onAttention(standby, 0) }
        assertFalse(timer.isDue(beside.copy(callPhase = CallPhase.LISTENING), 1_000))
        assertFalse("A long call", timer.isDue(beside.copy(callPhase = CallPhase.LISTENING), 600_000))
        assertFalse(timer.isDue(beside, 600_100))
        assertFalse(timer.isDue(beside, 601_000))
        assertTrue(timer.isDue(beside, 600_100 + ReturnToAlexa.FINISHED_MS))
    }

    @Test
    fun anErrorStaysLongerThanAnOrdinaryEnd() {
        val beside = standby.copy(besideAlexa = true)
        val timer = ReturnToAlexa().apply { onAttention(standby, 0) }
        timer.isDue(beside.copy(callPhase = CallPhase.LISTENING), 1_000)
        val failed = beside.copy(errorSeverity = ErrorSeverity.AUTH_REQUIRED)
        assertFalse(timer.isDue(failed, 2_000))
        assertFalse(timer.isDue(failed, 2_000 + ReturnToAlexa.FINISHED_MS))
        assertTrue(timer.isDue(failed, 2_000 + ReturnToAlexa.UNREAD_MS))
    }

    @Test
    fun anUntouchedScreenGoesBackToAlexaAndATouchKeepsIt() {
        val beside = standby.copy(besideAlexa = true)
        val timer = ReturnToAlexa().apply { onAttention(standby, 0) }
        assertFalse(timer.isDue(beside, 59_000))
        timer.onAttention(beside, 59_000)
        assertFalse(timer.isDue(beside, 61_000))
        assertTrue(timer.isDue(beside, 59_000 + ReturnToAlexa.UNTOUCHED_MS))
    }

    @Test
    fun theScreenStaysWhileSomethingRingsOrPairsAndOnOtherDevices() {
        val beside = standby.copy(besideAlexa = true)
        val late = 10 * ReturnToAlexa.UNTOUCHED_MS
        assertFalse(ReturnToAlexa().isDue(beside.copy(alertSnapshot = alert(ringing = true)), late))
        assertFalse(ReturnToAlexa().isDue(beside.copy(pairingWindowOpen = true), late))
        assertFalse(ReturnToAlexa().isDue(beside.copy(besideAlexa = false), late))
    }

    @Test
    fun aTouchRightAfterACallKeepsTheScreenButTheTouchThatEndsItDoesNot() {
        val beside = standby.copy(besideAlexa = true)
        val inCall = beside.copy(callPhase = CallPhase.LISTENING)
        val after = ReturnToAlexa().apply { onAttention(standby, 0) }
        after.isDue(inCall, 1_000)
        after.onAttention(beside, 1_500)
        assertFalse(after.isDue(beside, 2_000))
        assertFalse(after.isDue(beside, 2_000 + ReturnToAlexa.UNREAD_MS))

        val ending = ReturnToAlexa().apply { onAttention(standby, 0) }
        ending.isDue(inCall, 1_000)
        ending.onAttention(inCall, 1_500)
        assertFalse(ending.isDue(beside, 2_000))
        assertTrue(ending.isDue(beside, 2_000 + ReturnToAlexa.FINISHED_MS))
    }
}

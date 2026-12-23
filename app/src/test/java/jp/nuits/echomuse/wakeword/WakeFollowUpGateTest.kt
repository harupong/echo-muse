package jp.nuits.echomuse.wakeword

import jp.nuits.echomuse.wakeword.WakeFollowUpGate.CallReason
import jp.nuits.echomuse.wakeword.WakeFollowUpGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wake word is heard from 1.0 to 1.6 s and read in a chunk that ends at 1.96 s. */
class WakeFollowUpGateTest {
    private val gate = WakeFollowUpGate()
    private val handoff = WakeHandoff(wakeStartMs = 1_000, chunkEndMs = 1_960, kanaAfterWake = false)

    private fun observe(rms: Double, fromMs: Long, untilMs: Long) {
        for (t in fromMs until untilMs step 40) gate.observe(rms, t)
    }

    private fun heard(kana: String, readUntil: Long, lastKana: Long = readUntil, intact: Boolean = true) =
        WakeFollowUp(kana, readUntilMs = readUntil, lastKanaMs = lastKana, intact = intact)

    /** Speech goes on from 1.8 s until [untilMs]. */
    private fun startWithSpeech(untilMs: Long) {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 1_800)
        observe(700.0, 1_800, untilMs)
        gate.start(handoff, 2_160)
    }

    @Test
    fun aTimerIsSetAsSoonAsItsVerbIsRead() {
        startWithSpeech(3_400)
        assertEquals(Decision.Pending, gate.decide(heard("", 1_960), 2_160))
        assertEquals(Decision.Pending, gate.decide(heard("サンポンタイム", 2_600), 2_800))
        assertEquals(
            Decision.Timer(LocalTimerCommand.Start(180), handoff),
            gate.decide(heard("サンポンタイムヲカケテ", 3_240), 3_400),
        )
        assertFalse(gate.isPending)
    }

    @Test
    fun withoutAVerbItWaitsForTheEndOfTheRequest() {
        startWithSpeech(2_600)
        observe(8.0, 2_600, 3_240)
        assertEquals(Decision.Pending, gate.decide(heard("サンプンタイマー", 2_600), 2_800))
        assertEquals("quiet, but not read to the end", Decision.Pending, gate.decide(heard("サンプンタイマー", 2_600), 3_040))
        assertEquals(
            Decision.Timer(LocalTimerCommand.Start(180), handoff),
            gate.decide(heard("サンプンタイマー", 3_240, lastKana = 2_600), 3_240),
        )
    }

    @Test
    fun noiseDoesNotKeepATimerWaiting() {
        startWithSpeech(3_400)
        assertEquals(Decision.Pending, gate.decide(heard("", 1_960), 2_160))
        assertEquals(Decision.Pending, gate.decide(heard("サンプンタイマー", 2_600), 2_800))
        assertEquals(
            Decision.Timer(LocalTimerCommand.Start(180), handoff),
            gate.decide(heard("サンプンタイマー", 3_240, lastKana = 2_600), 3_300),
        )
    }

    @Test
    fun anotherRequestGoesToMuseAtOnce() {
        startWithSpeech(2_200)
        assertEquals(Decision.Call(handoff, CallReason.NOT_TIMER), gate.decide(heard("キョウノ", 1_960), 2_160))
        assertFalse(gate.isPending)
    }

    @Test
    fun aRequestThatOnlyBeganLikeATimerGoesToMuse() {
        startWithSpeech(2_600)
        observe(8.0, 2_600, 3_480)
        assertEquals(Decision.Pending, gate.decide(heard("サンプン", 2_600), 2_800))
        assertEquals(
            Decision.Call(handoff, CallReason.INCOMPLETE),
            gate.decide(heard("サンプン", 3_240, lastKana = 2_600), 3_440),
        )
    }

    @Test
    fun aBreathWithinTheRequestDoesNotEndIt() {
        startWithSpeech(2_600)
        observe(8.0, 2_600, 3_240)
        assertEquals(Decision.Pending, gate.decide(heard("サンプン", 2_600), 2_800))
        assertEquals(Decision.Pending, gate.decide(heard("サンプン", 3_240, lastKana = 2_600), 3_240))
        observe(700.0, 3_240, 4_080)
        assertEquals("a whole chunk without kana", Decision.Pending, gate.decide(heard("サンプン", 3_240, lastKana = 2_600), 3_440))
        assertEquals(
            Decision.Timer(LocalTimerCommand.Start(180), handoff),
            gate.decide(heard("サンプンタイマーカケテ", 3_880), 4_080),
        )
    }

    @Test
    fun noiseAfterABeginningDoesNotKeepItWaiting() {
        startWithSpeech(5_000)
        assertEquals(Decision.Pending, gate.decide(heard("", 1_960), 2_160))
        assertEquals(Decision.Pending, gate.decide(heard("サンプン", 2_600), 2_800))
        assertEquals(Decision.Pending, gate.decide(heard("サンプン", 3_240, lastKana = 2_600), 3_440))
        assertEquals(
            Decision.Call(handoff, CallReason.INCOMPLETE),
            gate.decide(heard("サンプン", 3_880, lastKana = 2_600), 4_080),
        )
    }

    @Test
    fun theEndOfAMisreadNameDoesNotHideTheTimer() {
        startWithSpeech(3_400)
        assertEquals(
            Decision.Timer(LocalTimerCommand.Start(180), handoff),
            gate.decide(heard("ッコサンプンタイマーカケテ", 3_240).copy(unsureKana = 2), 3_400),
        )
    }

    @Test
    fun aBareWakeWordDoesNotWaitForKana() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_200)
        gate.start(handoff, 2_160)
        assertEquals(Decision.Call(null, CallReason.BARE), gate.decide(heard("", 1_960), 2_160))
    }

    /** By the level it is a bare wake word, as when the request began softly or within the chunk of the wake word. */
    @Test
    fun kanaAfterTheWakeWordAreNoBareWakeWord() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_200)
        gate.start(handoff, 2_160)
        assertEquals(Decision.Pending, gate.decide(heard("タイマワジュ", 1_960), 2_160))
        assertEquals(
            Decision.Timer(LocalTimerCommand.Start(600), handoff),
            gate.decide(heard("タイマワジュップンカケテ", 2_600), 2_800),
        )

        gate.start(handoff, 2_160)
        assertEquals(Decision.Call(handoff, CallReason.NOT_TIMER), gate.decide(heard("キョウノ", 1_960), 2_160))
    }

    @Test
    fun theWakeWordsOwnEndIsNoRequest() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_200)
        for (heard in listOf(heard("オ_", 1_960), heard("ー？", 1_960), heard("ッコ", 1_960).copy(unsureKana = 2))) {
            gate.start(handoff, 2_160)
            assertEquals(heard.kana, Decision.Call(null, CallReason.BARE), gate.decide(heard, 2_160))
        }
    }

    @Test
    fun speechWithoutKanaGoesToMuse() {
        startWithSpeech(4_000)
        assertEquals(Decision.Pending, gate.decide(heard("", 1_960), 2_160))
        assertEquals(Decision.Pending, gate.decide(heard("", 2_600, lastKana = 1_960), 2_800))
        assertEquals("one empty chunk is no end", Decision.Pending, gate.decide(heard("", 3_240, lastKana = 1_960), 3_440))
        assertEquals(Decision.Call(handoff, CallReason.NO_KANA), gate.decide(heard("", 3_880, lastKana = 1_960), 3_960))
    }

    /** One soft sound at 2.12 s, too short to be sure of by its level. */
    @Test
    fun aFaintSoundIsReadBeforeTheCallIsTakenForBare() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_120)
        gate.start(handoff, 2_120)
        gate.observe(60.0, 2_120)
        observe(8.0, 2_160, 2_760)
        assertEquals(Decision.Pending, gate.decide(heard("", 1_960), 2_760))
        assertEquals(Decision.Pending, gate.decide(heard("サンプン", 2_600), 2_800))
        assertTrue(gate.isPending)
    }

    @Test
    fun aFaintSoundWithoutKanaLeavesTheCallBare() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_120)
        gate.start(handoff, 2_120)
        gate.observe(60.0, 2_120)
        observe(8.0, 2_160, 2_760)
        assertEquals(Decision.Pending, gate.decide(heard("", 1_960), 2_760))
        assertTrue(gate.isPending)
        assertEquals(Decision.Call(null, CallReason.BARE), gate.decide(heard("", 2_600, lastKana = 1_960), 2_800))
    }

    @Test
    fun kanaWithAGapAreNotTrusted() {
        startWithSpeech(3_400)
        assertEquals(Decision.Call(handoff, CallReason.NOT_INTACT), gate.decide(heard("サンプンタイマーカケテ", 3_240, intact = false), 3_400))
        gate.start(handoff, 2_160)
        assertEquals("the recognizer failed", Decision.Call(handoff, CallReason.NOT_INTACT), gate.decide(null, 3_400))
    }

    @Test
    fun theWaitIsLimited() {
        startWithSpeech(6_200)
        assertEquals(Decision.Pending, gate.decide(heard("サン", 6_000), 6_120))
        assertTrue(gate.isPending)
        assertEquals(Decision.Call(handoff, CallReason.TIMEOUT), gate.decide(heard("サン", 6_100), 2_160 + WakeFollowUpGate.MAX_WAIT_MS))
    }

    @Test
    fun cancelled() {
        startWithSpeech(2_200)
        gate.cancel()
        assertFalse(gate.isPending)
        assertEquals(Decision.Pending, gate.decide(heard("キョウノ", 1_960), 2_160))
    }
}

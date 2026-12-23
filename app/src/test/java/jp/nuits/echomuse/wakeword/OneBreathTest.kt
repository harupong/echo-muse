package jp.nuits.echomuse.wakeword

import jp.nuits.echomuse.wakeword.OneBreathGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OneBreathTest {
    private val gate = OneBreathGate()

    private fun observe(rms: Double, fromMs: Long, untilMs: Long) {
        for (t in fromMs until untilMs step 40) gate.observe(rms, t)
    }

    private fun handoff(kanaAfter: Boolean = false) = WakeHandoff(wakeStartMs = 1_000, chunkEndMs = 1_960, kanaAfterWake = kanaAfter)

    @Test
    fun requestAlreadyRead() {
        gate.start(handoff(kanaAfter = true), 2_200)
        assertEquals(Decision.ONE_BREATH, gate.decide(2_200))
        assertFalse(gate.isPending)
    }

    @Test
    fun speechAfterTheChunk() {
        observe(800.0, 1_000, 1_800)
        observe(8.0, 1_800, 2_100)
        gate.start(handoff(), 2_100)
        assertEquals(Decision.PENDING, gate.decide(2_100))
        observe(600.0, 2_120, 2_200)
        assertEquals(Decision.ONE_BREATH, gate.decide(2_200))
    }

    @Test
    fun bareWakeWord() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_160)
        gate.start(handoff(), 2_160)
        assertEquals(Decision.BARE_WAKE_WORD, gate.decide(2_160))
    }

    @Test
    fun roomEchoIsNoRequest() {
        observe(3_000.0, 1_000, 1_800)
        var echo = 700.0
        for (t in 1_800L until 2_300 step 40) {
            gate.observe(maxOf(echo, 8.0), t)
            echo *= 0.7 // 60 dB in 0.8 s
        }
        gate.start(handoff(), 2_300)
        assertEquals(Decision.BARE_WAKE_WORD, gate.decide(2_300))
    }

    /** "きなこ!" called out, and the request said 34 dB softer. */
    @Test
    fun aSoftRequestAfterALoudCall() {
        observe(8.0, 0, 1_000)
        observe(3_000.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_100)
        gate.start(handoff(), 2_100)
        observe(60.0, 2_120, 2_200)
        assertEquals(Decision.ONE_BREATH, gate.decide(2_200))
    }

    @Test
    fun theNoiseOfAFanIsNoRequest() {
        observe(60.0, -6_000, 1_000)
        observe(800.0, 1_000, 1_600)
        observe(70.0, 1_600, 2_160)
        gate.start(handoff(), 2_160)
        assertEquals(Decision.BARE_WAKE_WORD, gate.decide(2_160))
    }

    @Test
    fun waitsNoLongerThanTheLimit() {
        observe(800.0, 1_000, 2_080) // the last vowel drawn out
        gate.start(handoff(), 2_080)
        assertEquals(Decision.PENDING, gate.decide(2_080))
        assertEquals(Decision.BARE_WAKE_WORD, gate.decide(2_080 + OneBreathGate.MAX_WAIT_MS))
    }

    /** "きなこ" until 1.56 s, then a pause and a request whose soft consonant comes first. */
    @Test
    fun aRequestStartingAsTheWaitRunsOutIsNotCutOff() {
        observe(2_000.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_080)
        gate.start(handoff(), 2_040)
        assertEquals(Decision.PENDING, gate.decide(2_040))
        // 520 ms after the last loud frame, yet the level has just risen.
        gate.observe(90.0, 2_080)
        assertEquals(Decision.PENDING, gate.decide(2_080))
        gate.observe(110.0, 2_120)
        assertEquals(Decision.PENDING, gate.decide(2_120))
        observe(900.0, 2_160, 2_240)
        assertEquals(Decision.ONE_BREATH, gate.decide(2_200))
    }

    @Test
    fun aClickDelaysTheAnswerOnlyBriefly() {
        observe(800.0, 1_000, 1_600)
        observe(8.0, 1_600, 2_080)
        gate.start(handoff(), 2_040)
        gate.observe(500.0, 2_120)
        assertEquals(Decision.PENDING, gate.decide(2_120))
        observe(8.0, 2_160, 2_720)
        assertEquals(Decision.BARE_WAKE_WORD, gate.decide(2_680))
    }

    @Test
    fun cancelled() {
        gate.start(handoff(kanaAfter = true), 2_000)
        gate.cancel()
        assertEquals(Decision.PENDING, gate.decide(5_000))
    }

    private fun frame(n: Int) = byteArrayOf(n.toByte())

    private fun PreRollFrameBuffer.drain(nowMs: Long) =
        generateSequence { pollTriggeredFrame(nowMs) }.map { it[0].toInt() }.toList()

    @Test
    fun heldPreRollIsHandedOverFromTheWakeWordOn() {
        val buf = PreRollFrameBuffer()
        for (n in 0 until 100) buf.pushFrame(frame(n), n * 40L)
        buf.startCapture(includePreRoll = true, preRollFromElapsedMs = 90 * 40L, holdUntilElapsedMs = 4_800)
        buf.pushFrame(frame(100), 4_000)
        assertNull(buf.pollTriggeredFrame(4_040))
        buf.releaseHold()
        assertEquals((90..100).toList(), buf.drain(4_040))
    }

    @Test
    fun preRollHoldsTwoAndAHalfSeconds() {
        val buf = PreRollFrameBuffer()
        for (n in 0 until 100) buf.pushFrame(frame(n), n * 40L)
        buf.startCapture(includePreRoll = true)
        assertEquals((37..99).toList(), buf.drain(4_000))
    }

    @Test
    fun theHoldRunsOutByItself() {
        val buf = PreRollFrameBuffer()
        buf.pushFrame(frame(1), 0)
        buf.startCapture(includePreRoll = true, holdUntilElapsedMs = 800)
        assertNull(buf.pollTriggeredFrame(799))
        assertEquals(listOf(1), buf.drain(800))
    }

    @Test
    fun bareWakeWordIsNeverSent() {
        val buf = PreRollFrameBuffer()
        buf.pushFrame(frame(1), 0)
        buf.startCapture(includePreRoll = true, holdUntilElapsedMs = 800)
        buf.pushFrame(frame(2), 40)
        buf.discardAndMute(untilElapsedMs = 400)
        buf.pushFrame(frame(3), 80)
        buf.pushFrame(frame(4), 400)
        assertEquals(listOf(4), buf.drain(400))
    }
}

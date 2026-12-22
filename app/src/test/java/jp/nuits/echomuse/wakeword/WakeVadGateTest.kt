package jp.nuits.echomuse.wakeword

import jp.nuits.echomuse.wakeword.WakeVadGate.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeVadGateTest {
    private val gate = WakeVadGate()
    private val out = ArrayList<WakeVadGate.Frame>()
    private var now = 0L

    /** Frames of 40 ms, all at [level], which is their RMS too. */
    private fun feed(level: Int, frames: Int) = repeat(frames) {
        gate.process(ShortArray(960) { i -> (if (i % 2 == 0) level else -level).toShort() }, 0, 960, now, out::add)
        now += 40
    }

    @Test
    fun thresholdIsMinus55Dbfs() {
        assertEquals(58.27, WakeVadGate.rmsOf(-55.0), 0.01)
        feed(58, 5)
        assertEquals(State.IDLE, gate.state)
        feed(59, 1)
        assertEquals(State.SPEECH, gate.state)
    }

    @Test
    fun roomNoiseIsNotRead() {
        feed(8, 500)
        assertTrue(out.isEmpty())
    }

    @Test
    fun speechComesWithItsLeadIn() {
        feed(8, 100)
        feed(500, 1)
        // 23 frames (920 ms) of noise, then the speech.
        assertEquals(24, out.size)
        assertEquals(8, out.first().pcm[0].toInt())
        assertEquals(500, out.last().pcm[0].toInt())
        assertTrue(out.first().startsSegment)
        assertFalse(out.drop(1).any { it.startsSegment })
        assertEquals((77L..100L).map { it * 40 }, out.map { it.capturedAtMs })
    }

    @Test
    fun speechTrailsOff() {
        feed(500, 10)
        out.clear()
        feed(8, 100)
        assertEquals(22, out.size) // 850 ms rounded up to whole frames
        assertEquals(State.IDLE, gate.state)
    }

    @Test
    fun aPauseWithinSpeechIsReadThrough() {
        feed(500, 5)
        feed(8, 15)
        feed(500, 5)
        assertEquals(25, out.size)
        assertEquals(1, out.count { it.startsSegment })
    }

    @Test
    fun nothingIsReadTwice() {
        feed(500, 5)
        feed(8, 30)
        feed(500, 5)
        assertEquals(out.size, out.map { it.capturedAtMs }.distinct().size)
        assertEquals(40, out.size)
        assertEquals(2, out.count { it.startsSegment })
    }

    @Test
    fun muteAndTheClickAfterIt() {
        feed(8, 30)
        feed(0, 10)
        assertEquals(State.MUTED, gate.state)
        feed(6514, 2)
        assertEquals(State.SETTLING, gate.state)
        feed(768, 3)
        feed(8, 5)
        assertEquals(State.IDLE, gate.state)
        assertTrue(out.isEmpty())

        feed(500, 1)
        assertEquals("neither the time before the mute nor the click is a lead-in", 1, out.size)
    }

    @Test
    fun muteDuringSpeechEndsIt() {
        feed(500, 5)
        out.clear()
        feed(0, 50)
        assertEquals(1, out.size)
        assertEquals(State.MUTED, gate.state)
    }

    @Test
    fun mutedAgainWhileSettling() {
        feed(0, 3)
        feed(6514, 2)
        feed(0, 1)
        assertEquals(State.MUTED, gate.state)
        feed(6514, 9)
        assertEquals(State.SETTLING, gate.state)
        assertTrue(out.isEmpty())
    }

    @Test
    fun muteToldFromOutsideSurvivesAReset() {
        feed(8, 10)
        gate.onMuted()
        gate.reset()
        feed(6514, 5)
        assertEquals(State.SETTLING, gate.state)
        assertTrue(out.isEmpty())
    }

    @Test
    fun aSingleZeroFrameIsNoMute() {
        feed(500, 3)
        feed(0, 1)
        feed(500, 3)
        assertEquals(State.SPEECH, gate.state)
        assertEquals(7, out.size)
    }

    @Test
    fun offsetAndFrameAreCopied() {
        val pcm = ShortArray(1920) { if (it < 960) 0 else 700 }
        gate.process(pcm, 960, 960, 0L, out::add)
        pcm.fill(1)
        assertEquals(960, out.single().pcm.size)
        assertTrue(out.single().pcm.all { it.toInt() == 700 })
    }
}

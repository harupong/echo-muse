package jp.nuits.echomuse.wakeword

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechGainTest {
    private val gain = SpeechGain()
    private var samples = 0

    /** A tone of 250 Hz, ten periods to a frame. */
    private fun tone(
        dbfs: Double,
        speech: Boolean = true,
        starts: Boolean = false,
        noiseDbfs: Double = -72.0,
        duringAlertBurst: Boolean = false,
    ): WakeVadGate.Frame {
        val peak = WakeVadGate.rmsOf(dbfs) * sqrt(2.0)
        val pcm = ShortArray(960) { (peak * sin(2 * PI * (samples + it) / 96)).toInt().toShort() }
        samples += 960
        return WakeVadGate.Frame(
            pcm,
            0L,
            starts,
            speech,
            WakeVadGate.rmsOf(noiseDbfs),
            duringAlertBurst = duringAlertBurst,
        )
    }

    private fun dbfs(frame: WakeVadGate.Frame) =
        20 * log10(WakeVadGate.rms(frame.pcm, 0, frame.pcm.size) / 32768)

    /** The lead-in of a segment, as the gate gives it, and the speech after it. */
    private fun segment(levels: List<Double>, noiseDbfs: Double = -72.0): List<WakeVadGate.Frame> {
        val out = ArrayList<WakeVadGate.Frame>()
        repeat(23) { out += gain.apply(tone(noiseDbfs, speech = false, starts = it == 0, noiseDbfs = noiseDbfs)) }
        for (level in levels) out += gain.apply(tone(level, noiseDbfs = noiseDbfs))
        return out
    }

    @Test
    fun distantSpeechIsRaised() {
        val out = segment(List(20) { -50.0 })
        assertEquals("nothing is lost", 43, out.size)
        assertEquals(List(20) { -26.0 }, out.drop(23).map { Math.round(dbfs(it)).toDouble() })
    }

    @Test
    fun theFirstWordIsReadWithOneGain() {
        val levels = listOf(-60.0, -48.0, -42.0, -40.0, -44.0, -43.0, -41.0)
        val gains = segment(levels).drop(23).zip(levels).map { (frame, before) -> dbfs(frame) - before }
        assertTrue("$gains", gains.max() - gains.min() < 3.0)
    }

    @Test
    fun aSegmentWaitsForItsFirstWordOnly() {
        repeat(23) { assertTrue(gain.apply(tone(-72.0, speech = false, starts = it == 0)).isEmpty()) }
        repeat(4) { assertTrue(gain.apply(tone(-50.0)).isEmpty()) }
        assertEquals(28, gain.apply(tone(-50.0)).size)
        assertEquals(1, gain.apply(tone(-50.0)).size)
    }

    @Test
    fun loudSpeechIsLeftAlone() {
        val frames = List(10) { tone(-20.0, starts = it == 0) }
        val out = frames.flatMap(gain::apply)
        for ((before, after) in frames.zip(out)) assertSame(before, after)
    }

    @Test
    fun aShoutAfterAWhisperIsBentAndNotCutOff() {
        val out = segment(List(10) { -52.0 } + List(20) { -8.0 }).drop(33)
        for (frame in out) {
            assertTrue(frame.pcm.maxOf { abs(it.toInt()) } <= 32_000)
            assertTrue("no flat top", frame.pcm.toList().zipWithNext().zipWithNext().count { (a, b) ->
                a.first == a.second && b.first == b.second && abs(a.first.toInt()) > 31_900
            } < 960 / 2)
        }
        assertEquals("and soon as it was", -8.0, dbfs(out.last()), 0.5)
    }

    @Test
    fun theGainIsLimited() {
        assertEquals(-60.0 + 26, dbfs(segment(List(10) { -60.0 }).last()), 0.5)
    }

    @Test
    fun noiseAloneStaysFaint() {
        segment(List(10) { -50.0 })
        val after = List(60) { gain.apply(tone(-70.0, speech = false)).single() }
        assertTrue("${dbfs(after.last())}", dbfs(after.last()) < -54)

        gain.reset()
        // Louder than the gate can tell from speech.
        val fan = List(60) { gain.apply(tone(-45.0, noiseDbfs = -46.0)).single() }
        assertEquals(-45.0, dbfs(fan.last()), 0.1)
    }

    @Test
    fun aSoftRequestAfterALoudCallIsRaisedWithinHalfASecond() {
        val out = segment(List(15) { -25.0 } + List(20) { -45.0 }).drop(23)
        assertEquals(-25.0, dbfs(out[14]), 0.5)
        assertTrue("${dbfs(out[27])}", dbfs(out[27]) > -36)
        assertEquals(-26.0, dbfs(out.last()), 4.5)
    }

    @Test
    fun aPauseWithinTheRequestKeepsTheGain() {
        segment(List(10) { -50.0 })
        val pause = List(10) { gain.apply(tone(-72.0, speech = false)).single() }
        assertEquals(-72.0 + 24, dbfs(pause.last()), 1.0)
    }

    @Test
    fun distantSpeechRightAfterLoudAlertBurstGetsFullGainImmediately() {
        val out = ArrayList<WakeVadGate.Frame>()
        // Loud alert burst (-25 dBFS) opens the segment and plays for 15 frames.
        repeat(15) {
            out += gain.apply(tone(-25.0, speech = true, starts = it == 0, noiseDbfs = -63.0, duringAlertBurst = true))
        }
        // Burst ends; distant voice (-50 dBFS) speaks immediately in the silence gap.
        val firstVoice = gain.apply(tone(-50.0, speech = true, noiseDbfs = -63.0, duringAlertBurst = false)).single()
        assertEquals("first voice frame after burst reaches target level immediately", -26.0, dbfs(firstVoice), 1.5)
    }
}

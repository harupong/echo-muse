package jp.nuits.echomuse.tts

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FRAME = RealtimeVoiceCall.FRAME_BYTES
private const val BYTES_PER_MS = 48

class TtsVoiceSinkTest {
    private var now = 10_000L

    /** Plays like an Android track: not before its buffer has been full once, nor after it ran dry. */
    private inner class FakeTrack : VoicePcmSink {
        val heard = java.io.ByteArrayOutputStream()
        private val buffer = ArrayDeque<Byte>()
        private var playing = false
        var flushes = 0
        override val queueCapacityBytes = 48_000
        override val queuedBytes get() = buffer.size

        override fun writePcm(pcm: ByteArray): Int {
            pcm.forEach(buffer::addLast)
            if (buffer.size >= queueCapacityBytes) playing = true
            return queuedBytes
        }

        override fun flushPcm(): Int {
            flushes++
            playing = false
            return buffer.size.also { buffer.clear() }
        }

        fun play(ms: Int) {
            if (!playing) return
            repeat(minOf(ms * BYTES_PER_MS, buffer.size)) { heard.write(buffer.removeFirst().toInt()) }
            if (buffer.isEmpty()) playing = false
        }

        fun has(mark: Int) = heard.toByteArray().any { it.toInt() == mark }
    }

    /** 100 ms a character, all samples of the n-th piece n. */
    private class FakeSynthesizer : SpeechSynthesizer {
        val texts = mutableListOf<String>()
        var broken = false
        var during: () -> Unit = {}
        override fun prepare() = true
        override fun close() = Unit
        override fun synthesize(text: String): ByteArray? {
            texts += text
            during()
            return if (broken) null else ByteArray(text.length * 100 * BYTES_PER_MS) { texts.size.toByte() }
        }
    }

    private val track = FakeTrack()
    private val synthesizer = FakeSynthesizer()
    private val sink = TtsVoiceSink(track, synthesizer) { now }
    private val original = ByteArray(FRAME) { 99 }

    private fun delta(id: String?, text: String) = sink.onEvent(VoiceCallEvent.TranscriptDelta(id, text))
    private fun done(id: String?, text: String) = sink.onEvent(VoiceCallEvent.TranscriptDone(id, text))

    private fun pass(ms: Int, original: Boolean = false) {
        repeat(ms / 20) {
            while (sink.synthesizeNext()) Unit
            sink.pump()
            now += 20
            track.play(20)
            if (original && it % 2 == 0) sink.writePcm(this.original)
        }
    }

    @Test
    fun theTranscriptIsHeardInPlaceOfTheOriginal() {
        delta("a", "今日は晴れですよ。")
        sink.writePcm(original)
        pass(1_500)
        assertEquals(listOf("今日は晴れですよ。"), synthesizer.texts)
        assertTrue(track.has(1))
        assertFalse(track.has(99))
        assertEquals(9 * 100 * BYTES_PER_MS, track.heard.toByteArray().count { it.toInt() == 1 })
    }

    @Test
    fun aNewReplysFlushLosesNeitherItsFirstClauseNorTheEndOfTheLast() {
        delta("a", "はい、わかりました。")
        done("a", "はい、わかりました。")
        pass(300)
        // The SDK: words of the next reply first, its audio 24 ms later, which flushes the last reply's.
        delta("b", "明日の東京は、午前中")
        now += 24
        sink.flushPcm()
        assertEquals(0, track.flushes)
        repeat(3) { sink.writePcm(original) }
        now += 600
        delta("b", "は晴れです。")
        done("b", "明日の東京は、午前中は晴れです。")
        pass(8_000)
        assertEquals(listOf("はい、わかりました。", "明日の東京は、", "午前中は晴れです。"), synthesizer.texts)
        val heard = track.heard.toByteArray()
        assertEquals(listOf(10, 7, 9), (1..3).map { mark -> heard.count { it.toInt() == mark } / (100 * BYTES_PER_MS) })
        assertEquals(0, track.flushes)
        assertEquals(0, sink.queuedBytes)
    }

    @Test
    fun aFlushInTheMiddleOfAReplySilencesIt() {
        delta("a", "今日は晴れですよ。明日の東京は、雨")
        pass(1_000, original = true)
        assertTrue(track.has(1))
        sink.flushPcm()
        assertEquals(1, track.flushes)
        assertEquals(0, sink.queuedBytes)
        val heard = track.heard.size()
        // What the server still says of it must not be heard either.
        done("a", "今日は晴れですよ。明日の東京は、雨です。")
        pass(3_000)
        assertEquals(heard, track.heard.size())
    }

    @Test
    fun onlyTheFirstFlushAfterAReplysStartIsAChangeOfReplies() {
        delta("a", "今日は晴れですよ。")
        now += 24
        sink.flushPcm()
        now += 40
        sink.flushPcm()
        assertEquals(1, track.flushes)
        pass(2_000)
        assertFalse(track.has(1))
    }

    @Test
    fun aFlushAfterWhichTheReplyDoesNotGoOnWasAnInterruption() {
        delta("a", "今日は晴れですよ。")
        now += 100
        sink.flushPcm()
        assertTrue(sink.queuedBytes > 0)
        pass(1_600)
        assertEquals(1, track.flushes)
        assertEquals(0, sink.queuedBytes)
    }

    @Test
    fun theButtonSilencesEvenAReplyThatJustBegan() {
        delta("a", "今日は晴れですよ。")
        now += 24
        sink.bargeIn()
        assertEquals(0, sink.queuedBytes)
        // The SDK had one more step of words on the way, then flushes.
        delta("a", "明日は雨です。")
        sink.flushPcm()
        pass(2_000)
        assertEquals(0, track.heard.size())
        assertEquals(0, sink.queuedBytes)
        // The next reply is heard again.
        delta("b", "はい、わかりました。")
        pass(2_000)
        assertTrue(track.heard.size() > 0)
    }

    @Test
    fun whatWasBeingSynthesizedWhenInterruptedIsNotHeard() {
        delta("a", "今日は晴れですよ。")
        now += 1_000
        synthesizer.during = { sink.flushPcm() }
        assertTrue(sink.synthesizeNext())
        assertEquals(0, sink.queuedBytes)
        synthesizer.during = {}
        pass(1_000)
        assertEquals(0, track.heard.size())
    }

    @Test
    fun emptyRepliesChangeNothing() {
        done("x", "")
        done(null, " ")
        assertEquals(0, sink.queuedBytes)
        delta("a", "今日は晴")
        done("x", "")
        delta("a", "れです。")
        pass(1_000)
        assertEquals(listOf("今日は晴れです。"), synthesizer.texts)
    }

    @Test
    fun aReplyWithoutStepsIsReadFromItsEnd() {
        done("a", "今日は晴れです。")
        done("a", "今日は晴れです。")
        pass(1_000)
        assertEquals(listOf("今日は晴れです。"), synthesizer.texts)
    }

    @Test
    fun repliesWithoutIdsWork() {
        delta(null, "今日は晴")
        delta(null, "れです。")
        done(null, "今日は晴れです。")
        delta(null, "はい。")
        done(null, "はい。")
        pass(1_000)
        assertEquals(listOf("今日は晴れです。", "はい。"), synthesizer.texts)
    }

    @Test
    fun theLateEndOfAnEarlierReplyIsNotReadAgain() {
        delta("a", "今日は晴れです")
        delta("b", "明日は雨です。")
        done("a", "今日は晴れです")
        pass(1_000)
        assertEquals(listOf("今日は晴れです", "明日は雨です。"), synthesizer.texts)
    }

    @Test
    fun theMicrophoneStaysShutFromTheFirstWordToTheEcho() {
        delta("a", "今日")
        assertTrue("text waiting for its clause", sink.queuedBytes > 0)
        delta("a", "は晴れです。")
        done("a", "今日は晴れです。")
        assertTrue("text waiting for its synthesis", sink.queuedBytes > 0)
        val end = now + 10_000
        var heardLast = 0L
        var openedAt = 0L
        while (now < end && openedAt == 0L) {
            val before = track.heard.toByteArray().count { it.toInt() == 1 }
            pass(20)
            if (track.heard.toByteArray().count { it.toInt() == 1 } > before) heardLast = now
            if (sink.queuedBytes == 0) openedAt = now
        }
        assertEquals(8 * 100 * BYTES_PER_MS, track.heard.toByteArray().count { it.toInt() == 1 })
        assertTrue("opened ${openedAt - heardLast} ms after the voice", openedAt - heardLast in 250..400)
    }

    @Test
    fun theReportNeverStopsTheSdkFromWriting() {
        delta("a", "とても長い話です。".repeat(40))
        pass(200)
        var last = 0
        repeat(100) {
            // How often the SDK looks. A value that does not change for 25 s would be taken for a stuck playback.
            pass(100)
            val queued = sink.queuedBytes
            assertTrue("$queued", queued in 1..track.queueCapacityBytes - FRAME)
            assertTrue(sink.writePcm(original) <= track.queueCapacityBytes - FRAME)
            assertNotEquals(last, queued)
            last = queued
        }
    }

    @Test
    fun aShortReplyIsHeardAtOnce() {
        delta("a", "はい。")
        done("a", "はい。")
        pass(200)
        assertTrue("the track only starts once it is full", track.has(1))
    }

    @Test
    fun aLongClauseIsBegunWhenTheVoiceHasRunDry() {
        delta("a", "その映画なら来週の金曜日から近くの映画館で上映される")
        pass(600, original = true)
        assertEquals(emptyList<String>(), synthesizer.texts)
        pass(200, original = true)
        assertEquals(listOf("その映画なら来週の金曜日から近くの映画館で、"), synthesizer.texts)
    }

    @Test
    fun textWhoseEndNeverComesIsSpokenAndLetsTheMicrophoneOpen() {
        delta("a", "そうです")
        pass(2_400)
        assertEquals(emptyList<String>(), synthesizer.texts)
        pass(2_000)
        assertEquals(listOf("そうです"), synthesizer.texts)
        assertEquals(0, sink.queuedBytes)
    }

    @Test
    fun theMicrophoneStaysShutWhileTheOriginalGoesOn() {
        delta("a", "はい。")
        repeat(100) { sink.writePcm(original) }
        pass(2_000)
        assertTrue("4 s of the reply's own audio came", sink.queuedBytes > 0)
        done("a", "はい。")
        assertEquals(0, sink.queuedBytes)
    }

    @Test
    fun theOriginalIsPlayedOnceTheSynthesisKeepsFailing() {
        synthesizer.broken = true
        delta("a", "今日は晴れです。明日は雨です。明後日は曇りです。")
        repeat(3) { sink.synthesizeNext() }
        assertEquals(FRAME, sink.writePcm(original))
        assertEquals(FRAME, sink.queuedBytes)
        delta("a", "その次は雪です。")
        assertFalse(sink.synthesizeNext())
        assertEquals(FRAME, sink.flushPcm())
    }

    @Test
    fun theThreadsSpeakAndEnd() {
        val closed = java.util.concurrent.CountDownLatch(1)
        val synthesizer = object : SpeechSynthesizer {
            override fun prepare() = true
            override fun synthesize(text: String) = ByteArray(4_800) { 1 }
            override fun close() = closed.countDown()
        }
        val written = java.util.concurrent.CountDownLatch(3)
        val track = object : VoicePcmSink {
            override val queueCapacityBytes = 48_000
            override val queuedBytes = 0
            override fun writePcm(pcm: ByteArray) = 0.also { written.countDown() }
            override fun flushPcm() = 0
        }
        val sink = TtsVoiceSink(track, synthesizer)
        sink.start()
        sink.onEvent(VoiceCallEvent.TranscriptDone("a", "はい。"))
        assertTrue(written.await(5, java.util.concurrent.TimeUnit.SECONDS))
        sink.close()
        assertTrue("the models are released", closed.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }
}

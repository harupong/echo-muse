package jp.nuits.echomuse.wakeword

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChibiWakeWordDetectorTest {
    /** Reads a chunk every 16 frames, taking the next of [chunks] for it. */
    private class FakeRecognizer : KanaRecognizer {
        val chunks = CopyOnWriteArrayList<String?>()
        val threads = CopyOnWriteArrayList<String>()
        val targets = CopyOnWriteArrayList<String>()
        val resets = AtomicInteger()
        val frames = AtomicInteger()
        val peaks = CopyOnWriteArrayList<Int>()
        val closed = CountDownLatch(1)

        @Volatile
        var gate: CountDownLatch? = null
        val entered = CountDownLatch(1)
        private var pending = 0

        override fun feed24k(pcm24k: ShortArray, targetKana: String): String? {
            threads.addIfAbsent(Thread.currentThread().name)
            entered.countDown()
            gate?.await(5, TimeUnit.SECONDS)
            peaks.add(pcm24k.max().toInt())
            frames.incrementAndGet()
            if (++pending < 16) return ""
            pending = 0
            targets.add(targetKana)
            return if (chunks.isEmpty()) "\t0.0" else chunks.removeAt(0)
        }

        override fun reset() {
            pending = 0
            resets.incrementAndGet()
        }

        override fun close() = closed.countDown()
    }

    private val recognizer = FakeRecognizer()
    private var now = 0L
    private var detector = open()

    private fun open(maxQueued: Int = 100, readsFollowUp: Boolean = false) = ChibiWakeWordDetector(
        recognizer,
        WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "きなこ")),
        clockMs = { now },
        maxQueuedFrames = maxQueued,
        readsFollowUp = readsFollowUp,
    )

    @After
    fun close() = detector.close()

    private fun feed(level: Int, frames: Int): Boolean {
        var woke = false
        repeat(frames) {
            woke = detector.feed24k(ShortArray(960) { level.toShort() }) || woke
            now += 40
        }
        return woke
    }

    private fun settle(expectedFrames: Int) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (recognizer.frames.get() < expectedFrames) {
            check(System.nanoTime() < deadline) { "only ${recognizer.frames.get()} frames read" }
            Thread.sleep(2)
        }
        Thread.sleep(20)
    }

    @Test
    fun reportsADetectionOnceFromTheWorkerThread() {
        recognizer.chunks.add("キナコ\t0.31")
        feed(500, 16)
        settle(16)
        assertTrue(feed(8, 1))
        assertFalse(feed(8, 1))
        assertEquals(listOf("chibi-ww-worker"), recognizer.threads.toList())
        assertEquals("キナコ", recognizer.targets.first())
        assertEquals("reset after the trigger", 1, recognizer.resets.get())
        assertEquals(0.31f, detector.takePeakScore(), 0f)
        assertEquals(0f, detector.takePeakScore(), 0f)

        val handoff = detector.takeHandoff()
        assertNotNull(handoff)
        assertEquals(0L, handoff!!.wakeStartMs)
        assertEquals(600L, handoff.chunkEndMs)
        assertNull(detector.takeHandoff())
    }

    @Test
    fun wordAcrossChunks() {
        recognizer.chunks.addAll(listOf("オハヨウ_\t0.0", "キナ\t0.2", "コ\t0.2"))
        feed(500, 48)
        settle(48)
        assertTrue(feed(8, 1))
        // 40 frames back from the end of the third chunk.
        assertEquals(8 * 40L, detector.takeHandoff()!!.wakeStartMs)
    }

    @Test
    fun theWordInsideOtherSpeechDoesNotWake() {
        recognizer.chunks.addAll(listOf("オオ\t0.0", "キナコエ\t0.886"))
        feed(500, 32)
        settle(32)
        assertFalse(feed(8, 1))
        assertNull(detector.takeHandoff())
    }

    @Test
    fun silenceIsNotReadAndKeepsTheRecognizerState() {
        feed(8, 200)
        assertEquals(0, recognizer.frames.get())
        feed(500, 5)
        settle(28)
        feed(8, 200)
        settle(28 + 22)
        assertEquals(28 + 22, recognizer.frames.get())
        assertEquals(0, recognizer.resets.get())
    }

    @Test
    fun followsAnotherName() {
        detector.update(WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "もも")), KanaSensitivity.STANDARD)
        recognizer.chunks.addAll(listOf("キナコ\t0.0", "_モモ\t0.3"))
        feed(500, 16)
        settle(16)
        assertFalse(feed(500, 1))
        feed(500, 15)
        settle(32)
        assertTrue(feed(8, 1))
        assertEquals("モモ", recognizer.targets.first())
    }

    @Test
    fun sensitivityAppliesFromTheNextChunkOn() {
        val target = WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "きなこ"))
        detector.update(target, KanaSensitivity.LOW)
        recognizer.chunks.addAll(listOf("_\t0.1", "コ\t0.52", "\t0.0", "コ\t0.39", "\t0.0", "コ\t0.39"))
        feed(500, 48)
        settle(48)
        assertFalse("missed at low", feed(500, 1))
        detector.update(target, KanaSensitivity.STANDARD)
        feed(500, 31)
        settle(80)
        assertFalse("missed at standard", feed(500, 1))
        detector.update(target, KanaSensitivity.HIGH)
        feed(500, 15)
        settle(96)
        assertTrue(feed(8, 1))
    }

    @Test
    fun resetDropsADetectionStillBeingComputed() {
        recognizer.chunks.add("キナコ\t0.9")
        val hold = CountDownLatch(1)
        recognizer.gate = hold
        feed(500, 5)
        assertTrue(recognizer.entered.await(5, TimeUnit.SECONDS))
        recognizer.gate = null
        feed(500, 11)
        detector.reset()
        hold.countDown()
        Thread.sleep(50)
        assertFalse(feed(8, 1))
        assertNull(detector.takeHandoff())
        assertTrue(recognizer.resets.get() >= 1)
    }

    @Test
    fun theRecognizerHearsQuietSpeechLouder() {
        feed(8, 50)
        val quiet = ShortArray(960) { 80 }
        repeat(8) { detector.feed24k(quiet); now += 40 }
        settle(23 + 8)
        assertTrue("${recognizer.peaks}", recognizer.peaks.last() > 1_000)
        assertTrue("the caller's audio stays as it is", quiet.all { it.toInt() == 80 })
    }

    /** Too soft for the gate, which stays open for as long as a request may follow. */
    @Test
    fun aSoftFollowUpIsReadWithoutABreak() {
        openForFollowUp()
        recognizer.chunks.add("キナコ\t0.9")
        feed(500, 16)
        settle(16)
        assertTrue(feed(8, 1))
        feed(14, 90)
        settle(16 + 91)
        assertEquals(16 + 91, recognizer.frames.get())
        assertTrue(detector.followUp!!.intact)
        feed(14, 60)
        settle(16 + 100 + 22)
        assertEquals("the wait for a request is over", 16 + 100 + 22, recognizer.frames.get())
    }

    private fun openForFollowUp(maxQueued: Int = 100) {
        detector.close()
        detector = open(maxQueued, readsFollowUp = true)
    }

    @Test
    fun readsOnWithoutABreakAfterADetection() {
        openForFollowUp()
        assertNull(detector.followUp)
        recognizer.chunks.addAll(listOf("キ\t0.1", "ノコ\t0.522124", "サンポンタイム\t0.0", "_キナコ\t0.9", "\t0.0"))
        feed(500, 32)
        settle(32)
        assertTrue(feed(500, 1))
        assertEquals(WakeFollowUp("", readUntilMs = 1_240, lastKanaMs = 1_240), detector.followUp)
        assertFalse(feed(500, 15))
        settle(48)
        assertEquals("サンポンタイム", detector.followUp!!.kana)
        assertFalse("the name again is no new call", feed(500, 32))
        settle(80)
        assertEquals(WakeFollowUp("サンポンタイム_キナコ", readUntilMs = 3_160, lastKanaMs = 2_520), detector.followUp)
        assertEquals("the audio is one piece", 0, recognizer.resets.get())

        detector.reset()
        assertNull(detector.followUp)
        now += 5_000
        recognizer.chunks.add("キナコ\t0.9")
        feed(500, 16)
        settle(96)
        assertTrue("listens again", feed(8, 1))
        assertEquals(1, recognizer.resets.get())
    }

    @Test
    fun aFollowUpWithLostAudioIsMarked() {
        openForFollowUp(maxQueued = 10)
        recognizer.chunks.add("キナコ\t0.9")
        repeat(16) {
            feed(500, 1)
            if (it >= 4) settle(it + 1)
        }
        assertTrue(feed(500, 1))
        assertTrue(detector.followUp!!.intact)
        val hold = CountDownLatch(1)
        recognizer.gate = hold
        feed(500, 30)
        recognizer.gate = null
        hold.countDown()
        settle(26)
        assertFalse(detector.followUp!!.intact)
    }

    @Test
    fun aForgottenFollowUpEndsByItself() {
        openForFollowUp()
        recognizer.chunks.add("キナコ\t0.9")
        feed(500, 16)
        settle(16)
        assertTrue(feed(500, 1))
        for (chunk in 1..13) {
            feed(500, 16)
            settle(17 + chunk * 16)
        }
        assertNull(detector.followUp)
        assertEquals(1, recognizer.resets.get())
    }

    @Test
    fun overloadDropsTheOldestAndNeverBlocksTheMicrophone() {
        detector.close()
        detector = open(maxQueued = 10)
        val hold = CountDownLatch(1)
        recognizer.gate = hold
        feed(500, 5) // the worker has taken these
        assertTrue(recognizer.entered.await(5, TimeUnit.SECONDS))
        val startedAt = System.nanoTime()
        feed(500, 200)
        assertTrue((System.nanoTime() - startedAt) / 1_000_000 < 1_000)
        recognizer.gate = null
        hold.countDown()
        settle(15)
        assertEquals(15, recognizer.frames.get())
    }

    @Test
    fun aFailedInferenceIsResetAndRepeatedOnesGiveUp() {
        recognizer.chunks.addAll(listOf(null, "オハヨウ\t0.0", null, null, null, null, null))
        feed(500, 32)
        settle(32)
        assertEquals(1, recognizer.resets.get())
        assertTrue(detector.isAvailable())
        feed(500, 80)
        assertTrue(recognizer.closed.await(5, TimeUnit.SECONDS))
        assertFalse(detector.isAvailable())
        assertFalse(feed(500, 5))
    }

    @Test
    fun closeFreesTheRecognizer() {
        assertTrue(detector.isAvailable())
        detector.close()
        assertEquals(0, recognizer.closed.count)
        assertFalse(detector.isAvailable())
        detector.close()
    }

    @Test
    fun directStopWordReportsAlertStopGenerationWithoutWaking() {
        detector.update(WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "アレクサ")), KanaSensitivity.STANDARD)
        detector.setAlertRingingGeneration(7)
        recognizer.chunks.add("ストップ\t0.000016")
        feed(500, 16)
        settle(16)
        assertFalse("direct stop must not wake/start call", feed(8, 1))
        assertEquals(7, detector.takeAlertStopGeneration())
        assertEquals(0, detector.takeAlertStopGeneration())
        assertNull(detector.takeHandoff())
    }

    @Test
    fun ringingRelaxedMatchStopsOnlyWhileRinging() {
        detector.update(WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "アレクサ")), KanaSensitivity.STANDARD)

        // Idle (ringingGeneration == 0): "アレサン" 0.341 neither wakes nor stops.
        detector.setAlertRingingGeneration(0)
        recognizer.chunks.add("アレサン\t0.341453")
        feed(500, 16)
        settle(16)
        assertFalse(feed(8, 1))
        assertEquals(0, detector.takeAlertStopGeneration())

        // Ringing (ringingGeneration == 3): "ラックサン" 0.244 stops the alert without waking.
        detector.setAlertRingingGeneration(3)
        recognizer.chunks.add("ラックサン\t0.244361")
        feed(500, 16)
        settle(32)
        assertFalse(feed(8, 1))
        assertEquals(3, detector.takeAlertStopGeneration())
    }

    @Test
    fun garbageKanaDuringBurstDoesNotEmbedSpeechAfterBurst() {
        detector.update(WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "アレクサ")), KanaSensitivity.STANDARD)
        detector.setAlertRingingGeneration(4, burstAudible = true)
        recognizer.chunks.addAll(listOf("ゴミカナ\t0.0", "ストップ\t0.0"))
        feed(500, 16)
        settle(16)
        // Burst ends -> window clears cleanly on worker before next chunk.
        detector.setAlertRingingGeneration(4, burstAudible = false)
        feed(500, 16)
        settle(32)
        assertFalse(feed(8, 1))
        assertEquals(4, detector.takeAlertStopGeneration())
    }
}

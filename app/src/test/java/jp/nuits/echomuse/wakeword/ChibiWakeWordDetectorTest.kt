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
        val closed = CountDownLatch(1)

        @Volatile
        var gate: CountDownLatch? = null
        val entered = CountDownLatch(1)
        private var pending = 0

        override fun feed24k(pcm24k: ShortArray, targetKana: String): String? {
            threads.addIfAbsent(Thread.currentThread().name)
            entered.countDown()
            gate?.await(5, TimeUnit.SECONDS)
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

    private fun open(maxQueued: Int = 100) = ChibiWakeWordDetector(
        recognizer,
        WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "きなこ")),
        clockMs = { now },
        maxQueuedFrames = maxQueued,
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
        feed(500, 1)
        settle(24)
        feed(8, 200)
        settle(24 + 22)
        assertEquals(24 + 22, recognizer.frames.get())
        assertEquals(0, recognizer.resets.get())
    }

    @Test
    fun followsAnotherName() {
        detector.updateTarget(WakeWordKana.resolve(WakeWordSettings(lastSyncedMuseName = "もも")))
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
    fun resetDropsADetectionStillBeingComputed() {
        recognizer.chunks.add("キナコ\t0.9")
        val hold = CountDownLatch(1)
        recognizer.gate = hold
        feed(500, 1)
        assertTrue(recognizer.entered.await(5, TimeUnit.SECONDS))
        recognizer.gate = null
        feed(500, 15)
        detector.reset()
        hold.countDown()
        Thread.sleep(50)
        assertFalse(feed(8, 1))
        assertNull(detector.takeHandoff())
        assertTrue(recognizer.resets.get() >= 1)
    }

    @Test
    fun overloadDropsTheOldestAndNeverBlocksTheMicrophone() {
        detector.close()
        detector = open(maxQueued = 10)
        val hold = CountDownLatch(1)
        recognizer.gate = hold
        feed(500, 1)
        assertTrue(recognizer.entered.await(5, TimeUnit.SECONDS))
        val startedAt = System.nanoTime()
        feed(500, 200)
        assertTrue((System.nanoTime() - startedAt) / 1_000_000 < 1_000)
        recognizer.gate = null
        hold.countDown()
        settle(11)
        assertEquals(11, recognizer.frames.get())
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
}

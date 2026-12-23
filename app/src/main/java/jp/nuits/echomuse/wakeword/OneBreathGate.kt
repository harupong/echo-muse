package jp.nuits.echomuse.wakeword

import java.util.ArrayDeque

/**
 * Tells "きなこ、10秒タイマーかけて" said in one breath from a bare "きなこ" that waits for an answer.
 * The first must reach Muse whole, without a chime over it; the second gets the chime and is not sent.
 *
 * The wake word is known only 0.2 to 0.9 s after it ended, so mostly the answer is there at once; else it is
 * waited for, at most [MAX_WAIT_MS].
 */
class OneBreathGate {
    enum class Decision { PENDING, ONE_BREATH, BARE_WAKE_WORD }

    private class Level(val atMs: Long, val rms: Double)

    private val levels = ArrayDeque<Level>()
    private val noise = NoiseFloor()
    private var handoff: WakeHandoff? = null
    private var startedAtMs = 0L

    val isPending: Boolean get() = handoff != null

    /** The level of every capture frame, before and after the detection. Returns whether it is as loud as speech. */
    fun observe(rms: Double, nowMs: Long): Boolean {
        noise.observe(rms)
        while (levels.size >= HISTORY_FRAMES) levels.removeFirst()
        levels.addLast(Level(nowMs, rms))
        return rms >= noise.speechThreshold
    }

    fun start(detected: WakeHandoff, nowMs: Long) {
        handoff = detected
        startedAtMs = nowMs
    }

    fun cancel() {
        handoff = null
    }

    fun decide(nowMs: Long): Decision {
        val detected = handoff ?: return Decision.PENDING
        val decision = when {
            detected.kanaAfterWake -> Decision.ONE_BREATH
            else -> judgeLevels(detected, nowMs)
        }
        if (decision != Decision.PENDING) handoff = null
        return decision
    }

    private fun judgeLevels(detected: WakeHandoff, nowMs: Long): Decision {
        val since = levels.filter { it.atMs >= detected.wakeStartMs }
        val active = active(since)

        var run = 0
        for ((level, isActive) in since.zip(active)) {
            run = if (level.atMs > detected.chunkEndMs + WORD_TAIL_MS && isActive) run + 1 else 0
            if (run >= SPEECH_FRAMES) return Decision.ONE_BREATH
        }
        // The request may be starting just now; one more look at it costs less than cutting off its beginning.
        if (nowMs - (lastOnsetMs(since, detected.chunkEndMs) ?: Long.MIN_VALUE / 2) < ONSET_HOLD_MS) {
            return Decision.PENDING
        }
        val lastActiveMs = active.lastIndexOf(true).let { if (it >= 0) since[it].atMs else detected.wakeStartMs }
        return if (nowMs - lastActiveMs >= QUIET_MS || nowMs - startedAtMs >= MAX_WAIT_MS) {
            Decision.BARE_WAKE_WORD
        } else {
            Decision.PENDING
        }
    }

    /** When someone last spoke since [fromMs]; [fromMs] itself if no one did. */
    fun lastActiveMs(fromMs: Long): Long {
        val all = levels.toList()
        val last = active(all).lastIndexOf(true)
        return if (last >= 0) maxOf(all[last].atMs, fromMs) else fromMs
    }

    /** Whether someone went on speaking after the wake word, however softly. */
    fun spokeAfter(detected: WakeHandoff): Boolean =
        (detected.chunkEndMs + WORD_TAIL_MS).let { lastActiveMs(it) > it }

    /**
     * Which frames are speech: louder than the room's noise and than what may be left of the sounds before. That echo
     * dies away, so a request may be much softer than the wake word that was called out before it.
     */
    private fun active(levels: List<Level>): List<Boolean> {
        val threshold = noise.speechThreshold
        var echo = 0.0
        return levels.map { level ->
            echo *= ECHO_DECAY
            val active = level.rms >= maxOf(threshold, echo)
            echo = maxOf(echo, level.rms * ECHO_LEVEL)
            active
        }
    }

    /**
     * When the level last rose steeply after [afterMs]. Consonants such as the サ of サンプン begin far below the
     * level of the wake word's vowels, but unlike its echo they get louder.
     */
    private fun lastOnsetMs(levels: List<Level>, afterMs: Long): Long? =
        (ONSET_BASE_FRAMES until levels.size).lastOrNull { i ->
            val level = levels[i]
            val before = levels.subList(i - ONSET_BASE_FRAMES, i).sumOf { it.rms } / ONSET_BASE_FRAMES
            level.atMs > afterMs && level.rms >= noise.speechThreshold && level.rms >= before * ONSET_RISE
        }?.let { levels[it].atMs }

    companion object {
        /** An onset at its very end prolongs it by [ONSET_HOLD_MS]. */
        const val MAX_WAIT_MS = 640L

        /** The pause of a comma is shorter. */
        private const val QUIET_MS = 520L

        private const val ONSET_HOLD_MS = 120L
        private const val ONSET_BASE_FRAMES = 3
        private const val ONSET_RISE = 2.0

        /** Echo starts 10 dB below its sound and falls by 60 dB in a second, as in a tiled kitchen. */
        private val ECHO_LEVEL = WakeVadGate.gainOf(-10.0)
        private val ECHO_DECAY = WakeVadGate.gainOf(-2.4)

        /** How long the wake word's last vowel may go on after the chunk it was read in. */
        private const val WORD_TAIL_MS = 120L
        private const val SPEECH_FRAMES = 2
        private const val HISTORY_FRAMES = 63
    }
}

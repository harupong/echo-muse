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
    private var handoff: WakeHandoff? = null
    private var startedAtMs = 0L

    val isPending: Boolean get() = handoff != null

    /** The level of every capture frame, before and after the detection. */
    fun observe(rms: Double, nowMs: Long) {
        while (levels.size >= HISTORY_FRAMES) levels.removeFirst()
        levels.addLast(Level(nowMs, rms))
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
        val peak = since.maxOfOrNull { it.rms } ?: 0.0
        // Room echo after a loud word stays below a tenth of it.
        val active = maxOf(WakeVadGate.rmsOf(WakeVadGate.THRESHOLD_DBFS), peak * 0.1)

        var run = 0
        for (level in since) {
            run = if (level.atMs > detected.chunkEndMs + WORD_TAIL_MS && level.rms >= active) run + 1 else 0
            if (run >= SPEECH_FRAMES) return Decision.ONE_BREATH
        }
        val lastActiveMs = since.lastOrNull { it.rms >= active }?.atMs ?: detected.wakeStartMs
        return if (nowMs - lastActiveMs >= QUIET_MS || nowMs - startedAtMs >= MAX_WAIT_MS) {
            Decision.BARE_WAKE_WORD
        } else {
            Decision.PENDING
        }
    }

    companion object {
        const val MAX_WAIT_MS = 640L

        /** The pause of a comma is shorter. */
        private const val QUIET_MS = 440L

        /** How long the wake word's last vowel may go on after the chunk it was read in. */
        private const val WORD_TAIL_MS = 120L
        private const val SPEECH_FRAMES = 2
        private const val HISTORY_FRAMES = 63
    }
}

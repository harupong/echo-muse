package jp.nuits.echomuse.wakeword

import jp.nuits.echomuse.wakeword.LocalTimerCommandParser.Reading

/** What the kana engine has read since the wake word, on the capture clock of [WakeHandoff]. */
data class WakeFollowUp(
    val kana: String,
    /** Audio captured up to here has been read. */
    val readUntilMs: Long,
    /** [readUntilMs] of the last chunk that held kana. */
    val lastKanaMs: Long,
    /** False once audio was lost, so that a word may be missing from [kana]. */
    val intact: Boolean = true,
    /** See [KanaWakeMatcher.Decision.unsureKana]. */
    val unsureKana: Int = 0,
)

/**
 * Decides what a wake word leads to: a timer the device sets itself, or a call to Muse with or without the
 * request that followed. Kana read after the wake word make it a request; without any, [OneBreathGate] tells the two
 * apart by the level. Only a request waits for its kana, and only for as long as these may still become a timer command.
 */
class WakeFollowUpGate {
    sealed interface Decision {
        data object Pending : Decision

        /** [handoff] when a request follows the wake word, null when it was bare. */
        data class Call(val handoff: WakeHandoff?, val reason: CallReason) : Decision

        /** [handoff] is for handing the request to Muse after all. */
        data class Timer(val command: LocalTimerCommand, val handoff: WakeHandoff) : Decision
    }

    /** Why it is no timer, for the log, which must not tell what was said. */
    enum class CallReason(val code: String) {
        /** Nothing was said after the wake word. */
        BARE("bare"),

        /** What was read can be no timer command. */
        NOT_TIMER("not_timer"),

        /** Speech, but not a kana was read. */
        NO_KANA("no_kana"),

        /** It began like a timer command and then ended. */
        INCOMPLETE("incomplete"),

        /** It could still have become one after [MAX_WAIT_MS]. */
        TIMEOUT("timeout"),

        /** Audio was lost or the recognizer failed. */
        NOT_INTACT("not_intact"),
    }

    private val oneBreath = OneBreathGate()
    private var handoff: WakeHandoff? = null
    private var startedAtMs = 0L

    /** When it became clear that a request follows. */
    private var spokenAtMs: Long? = null

    /** By the level nothing followed the wake word, or too little to tell. */
    private var seemsBare = false

    val isPending: Boolean get() = handoff != null

    /** See [OneBreathGate.observe]. */
    fun observe(rms: Double, nowMs: Long): Boolean = oneBreath.observe(rms, nowMs)

    fun start(detected: WakeHandoff, nowMs: Long) {
        handoff = detected
        startedAtMs = nowMs
        spokenAtMs = null
        seemsBare = false
        oneBreath.start(detected, nowMs)
    }

    fun cancel() {
        handoff = null
        oneBreath.cancel()
    }

    fun decide(heard: WakeFollowUp?, nowMs: Long): Decision {
        val detected = handoff ?: return Decision.Pending
        val decision = judge(detected, heard, nowMs)
        if (decision != Decision.Pending) cancel()
        return decision
    }

    private fun judge(detected: WakeHandoff, heard: WakeFollowUp?, nowMs: Long): Decision {
        val spokenAt = spokenAtMs ?: when {
            heard != null && holdsSpeech(heard) -> nowMs
            seemsBare -> return judgeBare(detected, heard, nowMs)
            else -> when (oneBreath.decide(nowMs)) {
                OneBreathGate.Decision.PENDING -> return Decision.Pending
                OneBreathGate.Decision.BARE_WAKE_WORD -> return judgeBare(detected, heard, nowMs)
                OneBreathGate.Decision.ONE_BREATH -> nowMs
            }
        }.also { spokenAtMs = it }
        if (heard == null || !heard.intact) return Decision.Call(detected, CallReason.NOT_INTACT)
        val timedOut = nowMs - startedAtMs >= MAX_WAIT_MS
        val hasKana = heard.kana.any { it in 'ァ'..'ヶ' }
        return when (val reading = LocalTimerCommandParser.read(heard.kana, heard.unsureKana)) {
            Reading.NotCommand -> Decision.Call(detected, CallReason.NOT_TIMER)
            Reading.Partial -> when {
                timedOut -> Decision.Call(detected, CallReason.TIMEOUT)
                // "3分" and a breath before "タイマーかけて" is no end yet, nor is one chunk of soft speech without kana.
                !hasEnded(detected, heard, spokenAt, nowMs, PAUSE_MS, 2 * CHUNK_MS) -> Decision.Pending
                else -> Decision.Call(detected, if (hasKana) CallReason.INCOMPLETE else CallReason.NO_KANA)
            }
            is Reading.Command ->
                if (reading.complete || timedOut || hasEnded(detected, heard, spokenAt, nowMs, QUIET_MS, CHUNK_MS)) {
                    Decision.Timer(reading.command, detected)
                } else {
                    Decision.Pending
                }
        }
    }

    /** A bare wake word loses the audio after it, so whatever sound came then is read first. */
    private fun judgeBare(detected: WakeHandoff, heard: WakeFollowUp?, nowMs: Long): Decision {
        seemsBare = true
        val unread = heard != null && heard.intact && oneBreath.spokeAfter(detected) &&
            heard.readUntilMs < oneBreath.lastActiveMs(detected.wakeStartMs) + KANA_LAG_MS
        return if (unread && nowMs - startedAtMs < MAX_WAIT_MS) Decision.Pending else Decision.Call(null, CallReason.BARE)
    }

    /** Whether kana were read that cannot be the end of the wake word itself, misread or drawn out ("キナコオ"). */
    private fun holdsSpeech(heard: WakeFollowUp): Boolean =
        heard.kana.drop(heard.unsureKana).dropWhile { it !in 'ァ'..'ヶ' || it in DRAWN_OUT }.any { it in 'ァ'..'ヶ' }

    /** Whether it was quiet for [quietMs] and all is read, or, with noise going on, no kana came of [emptyMs] of audio. */
    private fun hasEnded(
        detected: WakeHandoff, heard: WakeFollowUp, spokenAt: Long, nowMs: Long, quietMs: Long, emptyMs: Long,
    ): Boolean {
        val lastActive = oneBreath.lastActiveMs(detected.wakeStartMs)
        return (nowMs - lastActive >= quietMs && heard.readUntilMs >= lastActive + KANA_LAG_MS) ||
            heard.readUntilMs - maxOf(heard.lastKanaMs, spokenAt) >= emptyMs
    }

    companion object {
        /** The pre-roll of the call has to hold this and the wake word before it. */
        const val MAX_WAIT_MS = 4_000L

        /** After a request that is whole but for its verb. */
        private const val QUIET_MS = 440L

        /** Within a request that is not whole yet. */
        private const val PAUSE_MS = 800L

        private const val DRAWN_OUT = "アイウエオァィゥェォンッ"

        /** The model writes a kana some time after its sound began. */
        private const val KANA_LAG_MS = 200L

        /** A little less than the 640 ms of a chunk, for the jitter of the capture times. */
        private const val CHUNK_MS = 600L
    }
}

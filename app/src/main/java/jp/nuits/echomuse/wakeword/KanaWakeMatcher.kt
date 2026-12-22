package jp.nuits.echomuse.wakeword

/**
 * Decides from the recognizer's chunks whether the wake word was said. A word may be split over two chunks
 * ("キナ" + "コ"), so it is looked for in the last two joined together.
 *
 * It counts only where an utterance begins or right after a callout ("ネエキナコ"): inside other speech it is
 * a part of another word, as in "オオキナコエ" (大きな声). What comes after it does not matter, since a request
 * may follow in the same breath ("キナコジュウビョウタイマー").
 */
class KanaWakeMatcher(
    private val scoreThreshold: Float = SCORE_THRESHOLD,
    private val cooldownMs: Long = COOLDOWN_MS,
) {
    enum class Outcome {
        NONE,
        COOLDOWN,

        /** Heard, but in the middle of other speech. */
        EMBEDDED,
        KANA_MATCH,
        SCORE_MATCH,
    }

    data class Decision(
        val outcome: Outcome,
        val matched: String = "",
        /** The word began in the chunk before this one, as far as is known. */
        val startsInPreviousChunk: Boolean = false,
        val kanaAfterWake: Boolean = false,
    ) {
        val triggered: Boolean get() = outcome == Outcome.KANA_MATCH || outcome == Outcome.SCORE_MATCH
    }

    /** The chunk before the next one, after enough of the earlier ones to tell what leads up to it. */
    private var heard = ""
    private var previousLength = 0
    private var cooldownUntilMs = Long.MIN_VALUE

    /** [kana] and [score] of one chunk, whose audio was captured at [nowMs]. */
    fun onChunk(kana: String, score: Float?, candidates: List<String>, nowMs: Long): Decision {
        val decision = judge(heard + kana, heard.length - previousLength, heard.length, score, candidates)
        if (!decision.triggered) {
            // A whole chunk without kana is a pause.
            heard = if (kana.isEmpty()) "" else (heard + kana).takeLast(kana.length + CONTEXT_KANA)
            previousLength = kana.length
            return decision
        }
        clearWindow()
        if (nowMs < cooldownUntilMs) return decision.copy(outcome = Outcome.COOLDOWN)
        cooldownUntilMs = nowMs + cooldownMs
        return decision
    }

    /** Forgets the chunks, not the cooldown: for a break in the audio, across which nothing may be joined. */
    fun clearWindow() {
        heard = ""
        previousLength = 0
    }

    /** Looks at the words in [text] that begin at [from] or later; the newest chunk begins at [split]. */
    private fun judge(text: String, from: Int, split: Int, score: Float?, candidates: List<String>): Decision {
        var embedded = false
        for (candidate in candidates) {
            if (candidate.isEmpty()) continue
            var start = text.lastIndexOf(candidate)
            // A match that ends in the previous chunk was already judged then.
            while (start >= from && start + candidate.length > split) {
                if (opensUtterance(text, start)) {
                    return Decision(
                        outcome = Outcome.KANA_MATCH,
                        matched = candidate,
                        startsInPreviousChunk = start < split,
                        kanaAfterWake = text.substring(start + candidate.length).count { it !in "_ー？" } >= 2,
                    )
                }
                embedded = true
                start = text.lastIndexOf(candidate, start - 1)
            }
        }
        if (score != null && score >= scoreThreshold) {
            if (!embedded && closestOpensUtterance(text, from, split, candidates.firstOrNull().orEmpty())) {
                return Decision(Outcome.SCORE_MATCH, matched = "score", startsInPreviousChunk = true)
            }
            embedded = true
        }
        return Decision(if (embedded) Outcome.EMBEDDED else Outcome.NONE)
    }

    /**
     * Whether the part of [text] most like [word] opens an utterance. The score does not say where the word
     * was, but one this high leaves room for a misread kana or two only.
     */
    private fun closestOpensUtterance(text: String, from: Int, split: Int, word: String): Boolean {
        val distances = (from..text.length).associateWith { distance(word, text, it, split) }
        val least = distances.values.min()
        return distances.any { (start, distance) -> distance == least && opensUtterance(text, start) }
    }

    /** The fewest edits that turn [word] into a part of [text] from [start] to [minEnd] or any later end. */
    private fun distance(word: String, text: String, start: Int, minEnd: Int): Int {
        var row = IntArray(word.length + 1) { it }
        var least = if (start >= minEnd) row.last() else Int.MAX_VALUE
        for (i in start until text.length) {
            val next = IntArray(word.length + 1)
            next[0] = row[0] + 1
            for (j in 1..word.length) {
                val replaced = row[j - 1] + if (word[j - 1] == text[i]) 0 else 1
                next[j] = minOf(replaced, row[j] + 1, next[j - 1] + 1)
            }
            row = next
            if (i + 1 >= minEnd) least = minOf(least, row.last())
        }
        return least
    }

    private fun opensUtterance(text: String, at: Int): Boolean =
        at == 0 || !isKana(text[at - 1]) ||
            CALLOUTS.any { text.startsWith(it, at - it.length) && opensUtterance(text, at - it.length) }

    private fun isKana(c: Char) = c in 'ァ'..'ヶ' || c == 'ー'

    companion object {
        /** Well above what near misses such as "キノコ" reach (0.15). */
        const val SCORE_THRESHOLD = 0.65f
        const val COOLDOWN_MS = 2_500L

        /** What people say right before a name, as the recognizer writes it. */
        private val CALLOUTS = listOf("ネ", "ネエ", "ネー", "ヘイ", "オイ", "アノ", "アノオ", "アノー")

        /** Longer than any run of callouts. */
        private const val CONTEXT_KANA = 32
    }
}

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
    /** See [KanaSensitivity]; may change between two chunks. */
    var scoreThreshold: Float = KanaSensitivity.LOW.scoreThreshold,
    private val cooldownMs: Long = COOLDOWN_MS,
) {
    enum class Outcome {
        NONE,
        COOLDOWN,

        /** Heard, but in the middle of other speech. */
        EMBEDDED,
        KANA_MATCH,
        SCORE_MATCH,

        /** Direct alert-stop phrase or ringing-relaxed match; stops ringing without starting a call. */
        STOP_MATCH,
    }

    data class Decision(
        val outcome: Outcome,
        val matched: String = "",
        /** The word began in the chunk before this one, as far as is known. */
        val startsInPreviousChunk: Boolean = false,
        val kanaAfterWake: Boolean = false,
        /** What was read after the word; where a misread word ended is a guess. */
        val tail: String = "",
        /** So many characters at the start of [tail] may still belong to a misread word: "キナ" + "ゴ", or "ゴ" of 5分. */
        val unsureKana: Int = 0,
    ) {
        val triggered: Boolean get() = outcome == Outcome.KANA_MATCH || outcome == Outcome.SCORE_MATCH
        val isStop: Boolean get() = outcome == Outcome.STOP_MATCH
    }

    /** The chunk before the next one, after enough of the earlier ones to tell what leads up to it. */
    private var heard = ""
    private var previousLength = 0
    private var cooldownUntilMs = Long.MIN_VALUE

    /** [kana] and [score] of one chunk, whose audio was captured at [nowMs]. */
    fun onChunk(
        kana: String,
        score: Float?,
        candidates: List<String>,
        nowMs: Long,
        stopWords: List<String> = emptyList(),
        ringingStopCandidates: List<String> = emptyList(),
        ringingScoreThreshold: Float? = null,
    ): Decision {
        val decision = judge(
            text = heard + kana,
            from = heard.length - previousLength,
            split = heard.length,
            score = score,
            candidates = candidates,
            stopWords = stopWords,
            ringingStopCandidates = ringingStopCandidates,
            ringingScoreThreshold = ringingScoreThreshold,
        )
        if (decision.isStop) {
            clearWindow()
            return decision
        }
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
    private fun judge(
        text: String,
        from: Int,
        split: Int,
        score: Float?,
        candidates: List<String>,
        stopWords: List<String>,
        ringingStopCandidates: List<String>,
        ringingScoreThreshold: Float?,
    ): Decision {
        var embedded = false
        for (candidate in candidates) {
            if (candidate.isEmpty()) continue
            var start = text.lastIndexOf(candidate)
            // A match that ends in the previous chunk was already judged then.
            while (start >= from && start + candidate.length > split) {
                if (opensUtterance(text, start)) {
                    val tail = text.substring(start + candidate.length)
                    return Decision(
                        outcome = Outcome.KANA_MATCH,
                        matched = candidate,
                        startsInPreviousChunk = start < split,
                        kanaAfterWake = holdsSpeech(tail),
                        tail = tail,
                    )
                }
                embedded = true
                start = text.lastIndexOf(candidate, start - 1)
            }
        }
        if (score != null && score >= scoreThreshold) {
            val word = candidates.firstOrNull().orEmpty()
            val closest = if (embedded) null else closestIfOpening(text, from, split, word)
            if (closest != null) {
                return Decision(
                    outcome = Outcome.SCORE_MATCH,
                    matched = "score",
                    startsInPreviousChunk = true,
                    // What may still be the name's is no request: "キナッコ" is a bare call.
                    kanaAfterWake = holdsSpeech(text.substring(closest.latestEnd)),
                    tail = text.substring(closest.end),
                    unsureKana = closest.latestEnd - closest.end,
                )
            }
            embedded = true
        }
        for (phrase in stopWords) {
            if (phrase.isEmpty()) continue
            var start = text.lastIndexOf(phrase)
            while (start >= from && start + phrase.length > split) {
                if (opensUtterance(text, start)) {
                    return Decision(
                        outcome = Outcome.STOP_MATCH,
                        matched = phrase,
                        startsInPreviousChunk = start < split,
                    )
                }
                start = text.lastIndexOf(phrase, start - 1)
            }
        }
        for (candidate in ringingStopCandidates) {
            if (candidate.isEmpty()) continue
            var start = text.lastIndexOf(candidate)
            while (start >= from && start + candidate.length > split) {
                if (opensUtterance(text, start)) {
                    return Decision(
                        outcome = Outcome.STOP_MATCH,
                        matched = candidate,
                        startsInPreviousChunk = start < split,
                    )
                }
                start = text.lastIndexOf(candidate, start - 1)
            }
        }
        if (ringingScoreThreshold != null && score != null && score >= ringingScoreThreshold && !embedded) {
            val word = candidates.firstOrNull().orEmpty()
            if (word.isNotEmpty() && closestIfOpening(text, from, split, word) != null) {
                return Decision(
                    outcome = Outcome.STOP_MATCH,
                    matched = "ring_score",
                    startsInPreviousChunk = true,
                )
            }
        }
        return Decision(if (embedded) Outcome.EMBEDDED else Outcome.NONE)
    }

    /** A single kana may be the word's own last vowel, drawn out. */
    private fun holdsSpeech(tail: String) = tail.count { it !in "_ー？" } >= 2

    /** A part of the text, by the edits that turn the word into it. */
    private class Likeness(
        val edits: Int,
        val end: Int,
        /** Where it may end as well: just as like the word, and on a kana that sounds like its last one. */
        val latestEnd: Int = end,
    )

    /**
     * The part of [text] most like [word], or null when it does not open an utterance. The score does
     * not say where the word was, but one this high leaves room for a misread kana or two only.
     */
    private fun closestIfOpening(text: String, from: Int, split: Int, word: String): Likeness? {
        val likenesses = (from..text.length).associateWith { likeness(word, text, it, split) }
        val least = likenesses.values.minOf { it.edits }
        return likenesses.entries.firstOrNull { (start, it) -> it.edits == least && opensUtterance(text, start) }?.value
    }

    /** The part of [text] from [start] to [minEnd] or any later end that is most like [word]; the shortest of equals. */
    private fun likeness(word: String, text: String, start: Int, minEnd: Int): Likeness {
        var row = IntArray(word.length + 1) { it }
        var least = Likeness(if (start >= minEnd) row.last() else Int.MAX_VALUE, start)
        for (i in start until text.length) {
            val next = IntArray(word.length + 1)
            next[0] = row[0] + 1
            for (j in 1..word.length) {
                val replaced = row[j - 1] + if (word[j - 1] == text[i]) 0 else 1
                next[j] = minOf(replaced, row[j] + 1, next[j - 1] + 1)
            }
            row = next
            if (i + 1 < minEnd) continue
            if (row.last() < least.edits) {
                least = Likeness(row.last(), i + 1)
            } else if (row.last() == least.edits && least.edits < word.length && soundsLike(text[i], word.last())) {
                least = Likeness(least.edits, least.end, latestEnd = i + 1)
            }
        }
        return least
    }

    /** Whether two kana share their vowel, which the recognizer mistakes less often than the consonant. */
    private fun soundsLike(a: Char, b: Char) = a == b || SAME_VOWEL.any { a in it && b in it }

    private fun opensUtterance(text: String, at: Int): Boolean =
        at == 0 || !isKana(text[at - 1]) ||
            CALLOUTS.any { text.startsWith(it, at - it.length) && opensUtterance(text, at - it.length) }

    private fun isKana(c: Char) = c in 'ァ'..'ヶ' || c == 'ー'

    companion object {
        const val COOLDOWN_MS = 2_500L

        /** What people say right before a name, as the recognizer writes it. */
        private val CALLOUTS = listOf(
            "ネ", "ネエ", "ネー", "ヘイ", "ヘーイ", "オイ", "オーイ", "アノ", "アノオ", "アノー", "チョット",
        )

        private val SAME_VOWEL = listOf(
            "アカガサザタダナハバパマヤラワャ", "イキギシジチヂニヒビピミリ", "ウクグスズツヅヌフブプムユルュ",
            "エケゲセゼテデネヘベペメレ", "オコゴソゾトドノホボポモヨロヲョ",
        )

        /** Longer than any run of callouts. */
        private const val CONTEXT_KANA = 32
    }
}

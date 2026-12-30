package jp.nuits.echomuse.wakeword

import jp.nuits.echomuse.wakeword.KanaWakeMatcher.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KanaWakeMatcherTest {
    private val candidates = listOf("キナコ", "キラコ")
    private val matcher = KanaWakeMatcher()
    private var now = 10_000L

    private fun hear(kana: String, score: Float? = 0.01f) =
        matcher.onChunk(kana, score, candidates, now).also { now += 640 }

    @Test
    fun wordInOneChunk() {
        val decision = hear("ネエキナコ")
        assertEquals(Outcome.KANA_MATCH, decision.outcome)
        assertEquals("キナコ", decision.matched)
        assertFalse(decision.startsInPreviousChunk)
        assertFalse(decision.kanaAfterWake)
    }

    @Test
    fun wordSplitOverTwoChunks() {
        assertEquals(Outcome.NONE, hear("キナ").outcome)
        val decision = hear("コ")
        assertEquals(Outcome.KANA_MATCH, decision.outcome)
        assertTrue(decision.startsInPreviousChunk)
    }

    @Test
    fun aliasCounts() {
        assertEquals("キラコ", hear("キラコ").matched)
    }

    @Test
    fun aBreakBetweenTheHalvesKeepsThemApart() {
        hear("キナ")
        hear("")
        assertEquals(Outcome.NONE, hear("コ").outcome)

        hear("キナ")
        matcher.clearWindow()
        assertEquals(Outcome.NONE, hear("コ").outcome)
    }

    @Test
    fun nearMissesAreIgnored() {
        for (kana in listOf("キノコ", "オハヨウ", "キナ", "ナコ", "キンコ", "")) {
            assertEquals(kana, Outcome.NONE, hear(kana, 0.15f).outcome)
            hear("")
        }
    }

    @Test
    fun scoreAlone() {
        assertEquals(Outcome.NONE, hear("キノコ", 0.59f).outcome)
        hear("")
        val decision = hear("キャナコ", 0.60f)
        assertEquals(Outcome.SCORE_MATCH, decision.outcome)
        assertTrue(decision.triggered)
        assertFalse(decision.kanaAfterWake)
    }

    @Test
    fun missingScoreStillMatchesKana() {
        assertEquals(Outcome.NONE, hear("オハヨウ", null).outcome)
        assertEquals(Outcome.KANA_MATCH, hear("_キナコ", null).outcome)
    }

    @Test
    fun cooldown() {
        assertTrue(hear("キナコ").triggered)
        assertEquals(Outcome.COOLDOWN, hear("キナコ").outcome)
        assertFalse(hear("", 0.9f).triggered)
        now += 2_500
        assertTrue(hear("キナコ").triggered)
    }

    @Test
    fun theSameWordTriggersOnce() {
        assertTrue(hear("キナコ").triggered)
        now += 5_000
        assertEquals(Outcome.NONE, hear("オハヨウ").outcome)
    }

    @Test
    fun requestAfterTheWakeWord() {
        assertTrue(hear("キナコ_ジュウ").kanaAfterWake)
        now += 5_000
        assertFalse("one trailing kana may be the word's own vowel", hear("キナコオ_").kanaAfterWake)
    }

    @Test
    fun requestAfterAMisreadWakeWord() {
        for ((kana, expected) in listOf(
            "キノコサンプン" to true, "キャナコ_ジュウ" to true, "キナゴサンプン" to true,
            "キノコ" to false, "キノコオ_" to false, "キノコー？" to false,
            // All of it may be the name.
            "キナッコ" to false,
        )) {
            matcher.clearWindow()
            now += 5_000
            val decision = hear(kana, 0.666f)
            assertEquals(kana, Outcome.SCORE_MATCH, decision.outcome)
            assertEquals(kana, expected, decision.kanaAfterWake)
        }
    }

    @Test
    fun whatFollowsTheWord() {
        assertEquals("_ジュウ", hear("ネエキナコ_ジュウ").tail)
        now += 5_000
        hear("キナ")
        assertEquals("サンプ", hear("コサンプ").tail)
        // Misread words end where they are most like the name.
        for ((chunks, tail) in listOf(
            listOf("キ", "ノコ") to "", listOf("コ") to "", listOf("キノコサンプン") to "サンプン", listOf("キ", "ノコサン") to "サン",
        )) {
            now += 5_000
            matcher.clearWindow()
            val decision = chunks.map { hear(it, if (it == chunks.last()) 0.7f else 0.1f) }.last()
            assertEquals("$chunks", Outcome.SCORE_MATCH, decision.outcome)
            assertEquals("$chunks", tail, decision.tail)
        }
    }

    /** Where it is not clear whether the last kana belong to a misread name, they are counted. */
    @Test
    fun whatMayBelongToAMisreadWord() {
        for ((kana, expected) in listOf(
            "キナッコサンプン" to ("ッコサンプン" to 2), "キナゴサンプン" to ("ゴサンプン" to 1), "キナ_コサンプン" to ("_コサンプン" to 2),
            // Another vowel is no misread コ, but the request.
            "キナサンプン" to ("サンプン" to 0), "キナニジュップン" to ("ニジュップン" to 0),
            "キノコサンプン" to ("サンプン" to 0), "サンプンゴ" to ("サンプンゴ" to 0),
        )) {
            matcher.clearWindow()
            now += 5_000
            val decision = hear(kana, 0.7f)
            assertEquals(kana, Outcome.SCORE_MATCH, decision.outcome)
            assertEquals(kana, expected, decision.tail to decision.unsureKana)
        }
    }

    @Test
    fun anotherNameFromTheNextChunkOn() {
        assertEquals(Outcome.NONE, matcher.onChunk("モモ", 0f, listOf("キナコ"), now).outcome)
        assertEquals(Outcome.KANA_MATCH, matcher.onChunk("_モモ", 0f, listOf("モモ"), now).outcome)
    }

    /** What one utterance comes to; [chunks] are separated by "|", each with its score after ":" if it matters. */
    private fun say(
        chunks: String,
        names: List<String> = candidates,
        sensitivity: KanaSensitivity = KanaSensitivity.LOW,
    ): Outcome {
        val fresh = KanaWakeMatcher(sensitivity.scoreThreshold)
        val outcomes = chunks.split('|').map { chunk ->
            val score = chunk.substringAfter(':', "0.01").toFloat()
            fresh.onChunk(chunk.substringBefore(':'), score, names, now).outcome
        }
        return outcomes.firstOrNull { it != Outcome.NONE } ?: Outcome.NONE
    }

    @Test
    fun acceptedWhereAnUtteranceBegins() {
        for (chunks in listOf(
            "キナコ", "_キナコ", "オハヨウ_キナコ", "オハヨウ？キナコ", "オハヨウ||キナコ", "オハヨウ|_キナ|コ",
            "キナコジュウビョウタイマーカケテ", "キナコ|ジュウビョウタイマ", "キナコチャン", "キナ|コチャン",
        )) {
            assertEquals(chunks, Outcome.KANA_MATCH, say(chunks))
        }
    }

    @Test
    fun acceptedAfterACallout() {
        for (chunks in listOf(
            "ネエキナコ", "ネーキナコ", "ネキナコ", "ヘイキナコ", "オイキナコ", "アノキナコ", "アノオ|キナコ", "アノーキナコ",
            "ネエネエ|キナコ", "ネエ|キナ|コ", "オハヨウ_ネエキナコ", "オーイキナコ", "ヘーイキナコ", "チョットキナコ",
            "ネエチョット|キナコ",
        )) {
            assertEquals(chunks, Outcome.KANA_MATCH, say(chunks))
        }
        for (chunks in listOf("カネキナコ", "アオイキナコ", "オハヨウネエキナコ", "モウチョットキナコ", "チョットオオキナコエ", "アオーイキナコ")) {
            assertEquals("no callout: $chunks", Outcome.EMBEDDED, say("$chunks:0.9"))
        }
    }

    /** 大きな声, もっと大きな声で話して and 大きなことを言う as the model read and scored them, cut in different places. */
    @Test
    fun rejectedInsideOtherSpeechHoweverHighTheScore() {
        for (chunks in listOf(
            "オオキナコエ", "オオキナコエ:0.919", "オオ|キナコエ:0.886", "オオキ|ナコエ_:0.996", "オオキナ:0.117|コエ:0.972",
            "オオ|キナ|コエ:0.972", "モットオ|オキナコエ:0.998|デハナシテ", "モット|オオキナコ:0.996|エデハナシ",
            "ボウ|キナコトヲ:0.973|イウ", "オオキ|ナコトヲイ:0.995|ウ",
            // The score may stay high into the chunk after the word.
            "オオキナコ:0.9|:0.9", "オオキナコ:0.9|エ:0.9", "オオキナコ:0.9|_:0.9",
        )) {
            for (sensitivity in KanaSensitivity.entries) {
                assertEquals("$chunks $sensitivity", Outcome.EMBEDDED, say(chunks, sensitivity = sensitivity))
            }
        }
    }

    /** Calls of "きなこ" that were misread behind [SpeechGain], and what else was heard. */
    @Test
    fun sensitivityDecidesOnMisreadCalls() {
        fun outcomes(chunks: String) = KanaSensitivity.entries.map { say(chunks, sensitivity = it) }
        assertEquals(List(3) { Outcome.SCORE_MATCH }, outcomes("キノコ:0.67|ジュウビョウタ:0.12"))
        assertEquals(listOf(Outcome.NONE, Outcome.SCORE_MATCH, Outcome.SCORE_MATCH), outcomes("キ|ノコ:0.522124"))
        assertEquals(listOf(Outcome.NONE, Outcome.SCORE_MATCH, Outcome.SCORE_MATCH), outcomes("キナカ:0.47"))
        assertEquals(listOf(Outcome.NONE, Outcome.NONE, Outcome.SCORE_MATCH), outcomes("キンナコ:0.40"))
        // 機内コード and ひな子さん, brought to the level of a call.
        assertEquals(listOf(Outcome.NONE, Outcome.NONE, Outcome.SCORE_MATCH), outcomes("キナイ:0.04|コードヲカ:0.43"))
        assertEquals(listOf(Outcome.NONE, Outcome.NONE, Outcome.SCORE_MATCH), outcomes("ヒナ:0.05|コサンワ:0.40"))
        for (chunks in listOf("キノコ:0.19", "オハヨウ:0.027", "サンポンタイム:0.027|ヲカケテ:0.000001")) {
            assertEquals(chunks, List(3) { Outcome.NONE }, outcomes(chunks))
        }
    }

    @Test
    fun scoreAloneCountsOnlyWhereAnUtteranceBegins() {
        for (chunks in listOf("ヒナ|コジュウ:0.656", "キャナコ:0.7", "ネエ|ヒナコ:0.7", "オハヨウ_キャナコ:0.7", "ナコ:0.7", ":0.7")) {
            assertEquals(chunks, Outcome.SCORE_MATCH, say(chunks))
        }
        for (chunks in listOf("オオキャナコエ:0.7", "オオ|キナゴエ:0.7", "オオキ|コトヲイウ:0.7", "オオキナ|エ:0.7")) {
            assertEquals(chunks, Outcome.EMBEDDED, say(chunks))
        }
    }

    @Test
    fun aCallAfterAnEmbeddedOneStillCounts() {
        assertEquals(Outcome.EMBEDDED, hear("オオキナコエ", 0.9f).outcome)
        assertEquals(Outcome.KANA_MATCH, hear("_キナコ", 0.9f).outcome)
        now += 5_000
        assertEquals("within one chunk", Outcome.KANA_MATCH, hear("キナコ_オオキナコエ", 0.9f).outcome)
    }

    @Test
    fun otherNames() {
        for ((name, speech) in listOf("ミュー" to "アミュウズ", "ミュー" to "アミューズ", "モモ" to "スモモ", "ソラ" to "アオ|ソラ")) {
            for (sensitivity in KanaSensitivity.entries) {
                assertEquals("$name in $speech", Outcome.EMBEDDED, say("$speech:0.9", listOf(name), sensitivity))
            }
        }
        for (name in listOf("ミュー", "モモ", "ソラ", "コタロウ")) {
            assertEquals(Outcome.KANA_MATCH, say(name, listOf(name)))
            assertEquals(Outcome.KANA_MATCH, say("ネエ${name}オンガクカケテ", listOf(name)))
        }
    }

    @Test
    fun longSpeechIsNoBoundary() {
        repeat(50) { hear("アイウエオカ") }
        assertEquals(Outcome.EMBEDDED, hear("キナコ", 0.9f).outcome)
    }

    @Test
    fun stopWordsMatchAtUtteranceStartWithoutCooldown() {
        val stopWords = listOf("ストップ", "トメテ")
        val alexa = listOf("アレクサ")

        val direct = matcher.onChunk("ストップ", 0.000016f, alexa, now, stopWords = stopWords)
        assertEquals(Outcome.STOP_MATCH, direct.outcome)
        assertEquals("ストップ", direct.matched)
        assertFalse(direct.triggered)
        assertTrue(direct.isStop)

        // STOP_MATCH must not trigger wake cooldown: immediate wake call still succeeds.
        now += 640
        assertEquals(Outcome.KANA_MATCH, matcher.onChunk("アレクサ", 0.5f, alexa, now).outcome)

        // Chunk-straddling stop word works.
        now += 3_000
        assertEquals(Outcome.NONE, matcher.onChunk("スト", 0.0f, alexa, now, stopWords = stopWords).outcome)
        now += 640
        val splitStop = matcher.onChunk("ップ", 0.0f, alexa, now, stopWords = stopWords)
        assertEquals(Outcome.STOP_MATCH, splitStop.outcome)
        assertTrue(splitStop.startsInPreviousChunk)

        // Embedded stop word ("ノンストップ") is ignored.
        now += 640
        assertEquals(Outcome.NONE, matcher.onChunk("ノンストップ", 0.0f, alexa, now, stopWords = stopWords).outcome)
    }

    @Test
    fun ringingRelaxedAliasesAndScoreOnlyApplyWhenProvided() {
        val alexa = listOf("アレクサ")
        val ringingAliases = listOf("アレサン", "アレサ")

        // Without ringing parameters, "アレサン" (0.341) and "ラックサン" (0.244) do not trigger.
        assertEquals(Outcome.NONE, matcher.onChunk("アレサン", 0.341f, alexa, now).outcome)
        now += 640
        matcher.clearWindow()
        assertEquals(Outcome.NONE, matcher.onChunk("ラックサン", 0.244f, alexa, now).outcome)

        // With ringing parameters, both trigger STOP_MATCH (stop only, not normal wake).
        now += 640
        matcher.clearWindow()
        val aliasStop = matcher.onChunk(
            "アレサン",
            0.341f,
            alexa,
            now,
            ringingStopCandidates = ringingAliases,
            ringingScoreThreshold = 0.22f,
        )
        assertEquals(Outcome.STOP_MATCH, aliasStop.outcome)
        assertEquals("アレサン", aliasStop.matched)

        now += 640
        matcher.clearWindow()
        val scoreStop = matcher.onChunk(
            "ラックサン",
            0.244f,
            alexa,
            now,
            ringingStopCandidates = ringingAliases,
            ringingScoreThreshold = 0.22f,
        )
        assertEquals(Outcome.STOP_MATCH, scoreStop.outcome)
        assertEquals("ring_score", scoreStop.matched)

        // Exact normal wake word still takes precedence as KANA_MATCH.
        now += 640
        matcher.clearWindow()
        val normalWake = matcher.onChunk(
            "アレクサ",
            0.6f,
            alexa,
            now,
            stopWords = listOf("ストップ"),
            ringingStopCandidates = ringingAliases,
            ringingScoreThreshold = 0.22f,
        )
        assertEquals(Outcome.KANA_MATCH, normalWake.outcome)
    }
}

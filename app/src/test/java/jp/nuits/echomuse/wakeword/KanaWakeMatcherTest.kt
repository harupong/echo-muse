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
        assertEquals(Outcome.NONE, hear("キノコ", 0.64f).outcome)
        hear("")
        val decision = hear("キャナコ", 0.65f)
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
    fun anotherNameFromTheNextChunkOn() {
        assertEquals(Outcome.NONE, matcher.onChunk("モモ", 0f, listOf("キナコ"), now).outcome)
        assertEquals(Outcome.KANA_MATCH, matcher.onChunk("_モモ", 0f, listOf("モモ"), now).outcome)
    }

    /** What one utterance comes to; [chunks] are separated by "|", each with its score after ":" if it matters. */
    private fun say(chunks: String, names: List<String> = candidates): Outcome {
        val fresh = KanaWakeMatcher()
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
            "ネエネエ|キナコ", "ネエ|キナ|コ", "オハヨウ_ネエキナコ",
        )) {
            assertEquals(chunks, Outcome.KANA_MATCH, say(chunks))
        }
        for (chunks in listOf("カネキナコ", "アオイキナコ", "オハヨウネエキナコ")) {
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
            assertEquals(chunks, Outcome.EMBEDDED, say(chunks))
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
            assertEquals("$name in $speech", Outcome.EMBEDDED, say("$speech:0.9", listOf(name)))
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
}

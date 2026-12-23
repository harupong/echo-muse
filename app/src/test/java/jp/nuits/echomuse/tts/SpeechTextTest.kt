package jp.nuits.echomuse.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test
    fun markdownIsNotRead() {
        assertEquals("これは重要です。", SpeechText.clean("これは **重要** です。"))
        assertEquals("買い物リスト", SpeechText.clean("## 買い物リスト"))
        assertEquals("牛乳", SpeechText.clean("- 牛乳"))
        assertEquals("牛乳", SpeechText.clean("・牛乳\n"))
        assertEquals("2、卵を割る", SpeechText.clean("2. 卵を割る"))
        assertEquals("公式サイトを見て", SpeechText.clean("[公式サイト](https://example.com/a?b=1)を見て"))
        assertEquals("ここをどうぞ", SpeechText.clean("ここ https://example.com/a?b=1 をどうぞ"))
        assertEquals("adb devicesを実行", SpeechText.clean("`adb devices` を実行"))
        assertEquals("", SpeechText.clean("---"))
    }

    @Test
    fun picturesAreDroppedAndUnitsKept() {
        assertEquals("晴れです。", SpeechText.clean("晴れ☀️です😀👨‍👩‍👧。"))
        assertEquals("23.5°Cです", SpeechText.clean("２３．５℃です"))
        assertEquals("-5°C", SpeechText.clean("-5℃"))
        assertEquals("東京、大阪", SpeechText.clean("東京 → 大阪"))
        assertEquals("1,234円と50%", SpeechText.clean("1,234円と50％"))
        assertEquals("Good morning", SpeechText.clean(" Good  morning "))
    }

    @Test
    fun nothingToPronounceGivesNothing() {
        for (text in listOf("", " \n", "。", "**", "😀", "…！？", "」")) assertEquals(text, "", SpeechText.clean(text))
    }

    private fun pieces(vararg steps: String): List<String> {
        val chunker = SpeechChunker()
        return steps.flatMap(chunker::append) + listOfNotNull(chunker.finish())
    }

    @Test
    fun sentencesAndLongClausesArePieces() {
        assertEquals(
            listOf("明日の東京は、", "午前中は晴れて、", "午後から少し、雲が増えそうです。", "傘は「いりません。」", "では!"),
            pieces("明日の東京は、午前中は晴れて、午後から少し、雲が増えそうです。傘は「いりません。」では！"),
        )
    }

    @Test
    fun onlyTheFirstClauseMayBeShort() {
        assertEquals(listOf("はい、そうですね、", "今日は、晴れです。"), pieces("はい、そうですね、今日は、晴れです。"))
        val chunker = SpeechChunker()
        assertEquals(listOf("今日の天気、"), chunker.append("今日の天気、"))
        assertEquals(emptyList<String>(), chunker.append("今日の天気、"))
        chunker.finish()
        chunker.startReply()
        assertEquals(listOf("今日の天気、"), chunker.append("今日の天気、"))
    }

    @Test
    fun stepsDoNotChangeThePieces() {
        val text = "おはようございます！今日は3.5度、最高は 1,234 です。\n- **牛乳**を買う\n- https://example.com/?a=1 を見る？はい"
        assertEquals(pieces(text), pieces(*text.map { it.toString() }.toTypedArray()))
        assertEquals("を見る?", pieces(text).dropLast(1).last())
    }

    @Test
    fun textWithoutPunctuationIsCutInTheEnd() {
        val pieces = pieces("あ".repeat(150))
        assertEquals(listOf(60, 60, 30), pieces.map { it.length })
    }

    @Test
    fun earlyCutsAreMadeWhereASpeakerCouldPause() {
        val chunker = SpeechChunker()
        chunker.append("来週の金曜日から近くの映画館で上映される")
        assertEquals("来週の金曜日から近くの映画館で、", chunker.cutEarly())
        assertNull("too short", chunker.cutEarly())
        assertEquals("上映される", chunker.finish())
        chunker.append("ウェブブラウザアプリケーション")
        assertNull("no place to pause", chunker.cutEarly())
        assertTrue(chunker.pendingChars > 0)
    }
}

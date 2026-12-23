package jp.nuits.echomuse.wakeword

import jp.nuits.echomuse.wakeword.LocalTimerCommand.Cancel
import jp.nuits.echomuse.wakeword.LocalTimerCommand.Start
import jp.nuits.echomuse.wakeword.LocalTimerCommandParser.Reading
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalTimerCommandParserTest {
    private fun read(kana: String) = LocalTimerCommandParser.read(kana)

    private fun assertComplete(expected: LocalTimerCommand, vararg texts: String) {
        for (text in texts) assertEquals(text, Reading.Command(expected, complete = true), read(text))
    }

    private fun assertOpen(expected: LocalTimerCommand, vararg texts: String) {
        for (text in texts) assertEquals(text, Reading.Command(expected, complete = false), read(text))
    }

    /** As the Echo Show 5 wrote them. */
    @Test
    fun asHeardOnTheDevice() {
        assertComplete(Start(180), "サンポンタイムヲカケテ")
        assertOpen(Start(180), "サンポンタイム")
        assertComplete(Start(300), "ゴフンタイマーカケテ")
        assertOpen(Start(10), "ジュウビョウタイマー")
        assertOpen(Start(90), "イップンハンタイマー")
        assertOpen(Start(3_600), "イチジカンタイマー")
    }

    /** は comes as it sounds, "ワ". */
    @Test
    fun particleAsItSounds() {
        assertEquals(Reading.Partial, read("タイマワ"))
        assertEquals(Reading.Partial, read("タイマワジュ"))
        assertOpen(Start(600), "タイマワジュップン", "タイマーワ_ジュップン")
        assertComplete(Start(600), "タイマワジュップンカケテ", "ワ_ジュップンタイマーカケテ")
        assertComplete(Cancel(), "タイマワトメテ", "タイマーワイラナイ")
        assertComplete(Cancel(seconds = 180), "サンプンタイマワトメテ")
        assertComplete(Cancel(all = true), "タイマワゼンブトメテ")
        for (text in listOf("サンプンタイマワアトナンプン", "タイマワアトナンプン", "タイマートメルニワ")) {
            assertEquals(text, Reading.NotCommand, read(text))
        }
    }

    @Test
    fun durations() {
        val minutes = mapOf(
            1 to listOf("イップン", "イチフン", "イプン"),
            2 to listOf("ニフン", "ニプン"),
            3 to listOf("サンプン", "サンフン", "サンブン", "サンポン", "サン_プン", "サンプンカン"),
            4 to listOf("ヨンプン", "ヨンフン"),
            5 to listOf("ゴフン", "ゴーフン", "ゴホン"),
            6 to listOf("ロップン", "ロクフン"),
            7 to listOf("ナナフン", "シチフン"),
            8 to listOf("ハップン", "ハチフン"),
            9 to listOf("キュウフン", "キューフン"),
            10 to listOf("ジュップン", "ジップン", "ジュウプン", "ジュープン", "ジュッポン"),
            13 to listOf("ジュウサンプン"),
            15 to listOf("ジュウゴフン", "ジューゴフン"),
            20 to listOf("ニジュップン", "ニジュウプン"),
            30 to listOf("サンジュップン"),
            45 to listOf("ヨンジュウゴフン"),
            50 to listOf("ゴジュップン"),
            90 to listOf("キュウジュップン"),
            100 to listOf("ヒャクプン", "ヒャップン"),
            120 to listOf("ヒャクニジュップン"),
        )
        for ((value, texts) in minutes) {
            for (text in texts) assertOpen(Start(value * 60), "${text}タイマー", "${text}ノタイマー", "${text}ダケタイマ")
        }
        assertOpen(Start(30), "サンジュウビョウタイマー", "サンジュービョータイマー")
        assertOpen(Start(210), "サンプンハンタイマー", "サンプンサンジュウビョウノタイマー", "サンプント_サンジュウビョウタイマー")
        assertOpen(Start(7_200), "ニジカンタイマー")
        assertOpen(Start(5_400), "イチジカンハンノタイマー", "イチジカンサンジュップンタイマー", "キュウジュップンタイマー")
        assertOpen(Start(1_800), "ハンジカンタイマー")
        assertOpen(Start(3_723), "イチジカンニフンサンビョウタイマー")
        assertOpen(Start(86_400), "ニジュウヨジカンタイマー")
    }

    @Test
    fun startVerbsAndOrders() {
        assertComplete(
            Start(180),
            "サンプンタイマーカケテ", "サンプンノタイマーヲ_カケテ", "サンプンタイマーセット", "サンプンタイマーヲセットシテ",
            "サンプンタイマーオネガイ", "サンプンタイマーヲオネガイシマス", "サンプンタイマースタート", "サンプンデタイマーカケテクダサイ",
            "タイマーサンプンカケテ", "タイマーヲサンプンニセットシテ", "タイマーサンプンデオネガイ",
        )
        assertOpen(Start(180), "タイマーサンプン", "タイマーヲ_サンプン", "サンプンタイマーヲ", "サンプンタイマーカケ", "サンプンタイマーセッ")
    }

    @Test
    fun whatMayComeFirst() {
        assertComplete(
            Start(180),
            "_サンプンタイマーカケテ", "オ_サンプンタイマーカケテ", "エット_サンプンタイマーカケテ", "エーット、サンプンタイマーカケテ",
            "アノー_サンプンタイマーカケテ", "チャン_サンプンタイマーカケテ", "ッサンプンタイマーカケテ", "ハ_サンプンタイマーカケテ", "ウ_サンプンタイマーカケテ", "ジャア_エート_サンプンタイマーカケテ",
        )
    }

    /** The end of a wake word that was misread. */
    @Test
    fun whatMayBelongToTheWakeWord() {
        fun read(kana: String, unsure: Int) = LocalTimerCommandParser.read(kana, unsure)
        val three = Reading.Command(Start(180), complete = true)
        assertEquals(three, read("ゴサンプンタイマーカケテ", 1))
        assertEquals(three, read("ッコ_サンプンタイマーカケテ", 2))
        assertEquals(three, read("_コーサンプンタイマーカケテ", 3))
        assertEquals(Reading.Command(Cancel(), complete = true), read("ゴタイマートメテ", 1))
        assertEquals("not unless the matcher says so", Reading.NotCommand, read("コサンプンタイマーカケテ"))
        assertEquals("ゴ is the number", Reading.Command(Start(300), complete = true), read("ゴフンタイマーカケテ", 1))
        assertEquals("10 or 50 minutes", Reading.NotCommand, read("ゴジュップンタイマーカケテ", 1))
        for (length in 0..5) assertEquals(Reading.Partial, read("ゴサンプンタイ".take(length), 1))
    }

    @Test
    fun cancelling() {
        assertComplete(
            Cancel(),
            "タイマートメテ", "タイマーヲトメテ", "タイマーキャンセル", "タイマーヲキャンセルシテ", "タイマーケシテ", "タイマーヤメテ",
            "タイマーストップ", "タイムトメテ", "タイマーテイシ", "タイマーハイラナイ", "タイマーカイジョシテ",
        )
        assertComplete(Cancel(seconds = 180), "サンプンタイマートメテ", "サンプンノタイマーヲキャンセル")
        assertComplete(Cancel(all = true), "タイマーゼンブトメテ", "ゼンブノタイマーヲケシテ", "タイマーヲスベテキャンセル")
    }

    /** Whatever the device cannot do or is not surely asked to do is for Muse. */
    @Test
    fun othersAreNoTimerCommands() {
        for (text in listOf(
            "キョウノテンキハ", "オンガクカケテ", "テレビケシテ", "デンキトメテ", "オハヨウ", "アシタノヨテイ",
            // A duration, but no timer.
            "サンプンマッテ", "サンプンゴニオシエテ", "ゴフンデツクレルリョウリ", "サンポイコウ", "サンプンアラームカケテ",
            // A timer, but no duration.
            "タイマーカケテ", "タイマーアトナンプン", "タイマーノツカイカタ", "タイムスリップ", "タイムラインミセテ",
            // About a timer.
            "サンプンタイマーノノコリ", "サンプンタイマーッテナニ", "サンプンタイマーハアトナンプン", "サンプンタイマーカケタ",
            "サンプンタイマーカケテル", "サンプンタイマーカケナイデ", "サンプンタイマーセットシタ", "タイマートメナイデ", "タイマートメテナイ",
            "サンプンタイマーカケナオシテ", "タイマーサンプンエンチョウシテ", "タイマーサンプンフヤシテ",
            // More than one.
            "サンプントゴフンノタイマーカケテ", "サンプンタイマートゴフンタイマーカケテ",
            // Something else first: a label, or another request.
            "パスタノサンプンタイマーカケテ", "オンガクトメテサンプンタイマーカケテ",
            // Out of range.
            "ニジュウゴジカンタイマーカケテ",
        )) {
            assertEquals(text, Reading.NotCommand, read(text))
        }
    }

    @Test
    fun beginningsWaitForMore() {
        for (text in listOf("", "_", "オ", "サ", "サン", "サンプン", "サンプンノ", "サンプンタイ", "ジュウ", "イチジ", "タイマ", "タイマーヲ", "タイマート", "ゼンブノ")) {
            assertEquals(text, Reading.Partial, read(text))
        }
        // It could be カケテ, but 止めて as well.
        for (text in listOf("サンプンタイマート", "サンプンタイマース")) assertEquals(text, Reading.Partial, read(text))
    }

    /** However the recognizer cuts a request into chunks, no part of it may be taken for something else. */
    @Test
    fun noPrefixOfARequestIsGivenUpOrMisread() {
        for ((text, expected) in listOf(
            "サンポンタイムヲカケテ" to Start(180),
            "イチジカンサンジュップンノタイマーヲセット" to Start(5_400),
            "ニジュウゴフンハンタイマーオネガイ" to Start(1_530),
            "サンプンタイマーキャンセル" to Cancel(180),
            "タイマーヲサンプンカケテ" to Start(180),
            "タイマワジュップンカケテ" to Start(600),
            "タイマーゼンブトメテ" to Cancel(all = true),
        )) {
            for (length in 0 until text.length) {
                val reading = read(text.take(length))
                val fits = reading == Reading.Partial || reading is Reading.Command &&
                    (reading.command == expected || !reading.complete)
                assertEquals("${text.take(length)}: $reading", true, fits)
            }
            assertComplete(expected, text)
        }
    }
}

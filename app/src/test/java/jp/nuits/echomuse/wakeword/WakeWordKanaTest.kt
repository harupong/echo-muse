package jp.nuits.echomuse.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordKanaTest {
    private fun follow(name: String, kana: String = "", aliases: List<String> = emptyList()) =
        WakeWordKana.resolve(
            WakeWordSettings(lastSyncedMuseName = name, customKana = kana, customAliases = aliases),
        )

    @Test
    fun hiraganaBecomesKatakana() {
        assertEquals("キナコ", WakeWordKana.normalize("きなこ"))
        assertEquals("ァィゥェォッャュョヴ", WakeWordKana.normalize("ぁぃぅぇぉっゃゅょゔ"))
        assertEquals("ァンヶ", WakeWordKana.normalize("ぁんゖ"))
        assertEquals("キナコ", WakeWordKana.normalize("キナコ"))
        assertEquals("ムースー", WakeWordKana.normalize("むーすー"))
    }

    @Test
    fun spacesPunctuationAndWidthAreEvenedOut() {
        assertEquals("キナコ", WakeWordKana.normalize(" き な　こ、!。♪「」・"))
        assertEquals("ガギパー", WakeWordKana.normalize("ｶﾞｷﾞﾊﾟｰ"))
        // A dakuten written as a combining mark.
        assertEquals("ガ", WakeWordKana.normalize("か\u3099"))
    }

    @Test
    fun onlyKanaOfTwoOrMoreIsAReading() {
        assertEquals("キナ", WakeWordKana.readingOf("きな"))
        assertNull(WakeWordKana.readingOf("き"))
        assertNull(WakeWordKana.readingOf(""))
        assertNull(WakeWordKana.readingOf("♪、。"))
        assertNull(WakeWordKana.readingOf("黄粉"))
        assertNull(WakeWordKana.readingOf("Muse"))
        assertNull(WakeWordKana.readingOf("きなこ2"))
        assertNull(WakeWordKana.readingOf("ーキナコ"))
    }

    @Test
    fun followsTheMuseName() {
        val target = follow("きなこ")
        assertEquals("きなこ", target.displayName)
        assertEquals("キナコ", target.targetKana)
        assertEquals(listOf("キナコ", "キラコ"), target.allCandidates)
        assertTrue(target.fromMuseName)
        assertFalse(target.needsManualReading)

        assertEquals("モモチャン", follow("ももちゃん♪").targetKana)
        assertEquals(listOf("モモチャン"), follow("ももちゃん♪").allCandidates)
    }

    @Test
    fun followingWinsOverTheManualReading() {
        assertEquals("キナコ", follow("きなこ", kana = "ももちゃん").targetKana)
    }

    @Test
    fun aNameWithoutAReadingTakesTheManualOne() {
        for (name in listOf("黄粉", "Kinako", "Muse", "")) {
            val target = follow(name, kana = "きなこ")
            assertEquals("キナコ", target.targetKana)
            assertEquals("きなこ", target.displayName)
            assertFalse(target.fromMuseName)
            assertFalse(target.needsManualReading)
        }
    }

    @Test
    fun withoutAnyReadingHeyMuseTakesOver() {
        for (name in listOf("黄粉", "Muse", "")) {
            val target = follow(name)
            assertTrue(target.needsManualReading)
            assertEquals("", target.targetKana)
            assertTrue(target.allCandidates.isEmpty())
        }
        val status = WakeWordStatus.resolve(WakeWordSettings(lastSyncedMuseName = "黄粉"), chibiAvailable = true)
        assertEquals(WakeWordEngineType.HEY_MUSE, status.engine)
        assertEquals("Hey Muse", status.phrase)
    }

    @Test
    fun notFollowingUsesTheManualReadingOnly() {
        val settings = WakeWordSettings(followMuseName = false, customKana = "もも", lastSyncedMuseName = "きなこ")
        assertEquals("モモ", WakeWordKana.resolve(settings).targetKana)
        assertTrue(WakeWordKana.resolve(settings.copy(customKana = "")).needsManualReading)
        assertTrue(WakeWordKana.resolve(settings.copy(customKana = "桃")).needsManualReading)
    }

    @Test
    fun customAliasesJoinTheBuiltInOnes() {
        val target = follow("きなこ", aliases = listOf("きらこ", "キナゴ", "黄粉", "あ"))
        assertEquals(listOf("キナコ", "キラコ", "キナゴ"), target.allCandidates)
        assertEquals(listOf("キナゴ", "ヒナコ", "ミナコ"), WakeWordKana.parseAliases("キナゴ, ヒナコ、 ミナコ,,"))
    }

    @Test
    fun aNameOftenMisreadIsScoredMoreLeniently() {
        val purin = follow("ぷりんちゃん")
        assertEquals("プリンチャン", purin.targetKana)
        assertEquals(listOf("プリンチャン"), purin.allCandidates)
        assertEquals("プリンチャン,プリーチャン,プリーャン", purin.scoredKana)
        assertEquals(0.07f, KanaSensitivity.STANDARD.scoreThreshold * purin.scoreScale, 0.001f)
        val kinako = follow("きなこ")
        assertEquals("キナコ", kinako.scoredKana)
        assertEquals(1f, kinako.scoreScale, 0f)
    }

    @Test
    fun kanaTheModelNeverWritesAreRespelled() {
        assertEquals("カケイ", follow("ヵヶヰ").targetKana)
    }

    @Test
    fun engineInEffect() {
        val kinako = WakeWordSettings(lastSyncedMuseName = "きなこ")
        assertEquals(WakeWordEngineType.CHIBI_KANA, WakeWordStatus.resolve(kinako, true).engine)
        assertEquals("きなこ", WakeWordStatus.resolve(kinako, true).phrase)
        assertEquals("Hey Muse", WakeWordStatus.resolve(kinako, false).phrase)
        val heyMuse = kinako.copy(engine = WakeWordEngineType.HEY_MUSE)
        assertEquals("Hey Muse", WakeWordStatus.resolve(heyMuse, true).phrase)
    }

    @Test
    fun romajiFromTheLatinKeyboard() {
        val expected = mapOf(
            "kinako" to "キナコ",
            "Momo-chan" to "モモーチャン",
            "momochan" to "モモチャン",
            "shin'ichi" to "シンイチ",
            "kinnko" to "キンコ",
            "konnichiha" to "コンニチハ",
            "matcha" to "マッチャ",
            "nyattou" to "ニャットウ",
            "fuji" to "フジ",
            "tsukushi" to "ツクシ",
            "きなこ" to "キナコ",
            "ooki" to "オオキ",
            "ran" to "ラン",
        )
        for ((typed, kana) in expected) assertEquals(typed, kana, WakeWordKana.fromRomaji(typed))
        for (typed in listOf("", "a", "xyz", "kin4ko", "kinak", "黄粉")) assertNull(typed, WakeWordKana.fromRomaji(typed))
    }
}

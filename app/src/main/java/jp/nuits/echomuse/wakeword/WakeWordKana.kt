package jp.nuits.echomuse.wakeword

import java.text.Normalizer

/** User choices about the wake word, persisted by [WakeWordSettingsStore] in `wakeword_settings.json`. */
data class WakeWordSettings(
    val engine: WakeWordEngineType = WakeWordEngineType.CHIBI_KANA,
    val followMuseName: Boolean = true,
    /** Manual reading as typed: used when not following, or when the Muse name has no kana reading. */
    val customKana: String = "",
    val customAliases: List<String> = emptyList(),
    /** Last name received from the Muse server, so that an offline boot knows it too. */
    val lastSyncedMuseName: String = "",
    /** Of the kana engine only; "Hey Muse" has its own. */
    val kanaSensitivity: KanaSensitivity = KanaSensitivity.STANDARD,
)

/** What to listen for and what to call it on screen. */
data class WakeWordTarget(
    val displayName: String,
    /** Empty when [needsManualReading]. */
    val targetKana: String,
    /** [targetKana] first, then the phonetic aliases. */
    val allCandidates: List<String>,
    val needsManualReading: Boolean,
    /** The reading comes from the Muse name, not from the manual setting. */
    val fromMuseName: Boolean,
    /** What the recognizer scores: [targetKana], and with commas between them other spellings that may fit better. */
    val scoredKana: String = targetKana,
    /** What the threshold of [KanaSensitivity] is multiplied by, for a word the recognizer is less sure of. */
    val scoreScale: Float = 1f,
)

object WakeWordKana {
    const val MIN_KANA_LENGTH = 2

    /** What the recognizer is known to hear instead of a name. */
    val BUILT_IN_ALIASES: Map<String, List<String>> = mapOf(
        "キナコ" to listOf("キラコ"),
    )

    /** How to score a name that the recognizer seldom reads letter by letter. */
    private class Scoring(val otherSpellings: List<String>, val scale: Float)

    /**
     * プリンチャン is mostly misread ("トリーヌ", "フリン", "ブリチャ"), but still scores far above other speech. At the standard
     * 0.07, 99 % of 135 synthetic calls were heard, nothing in 87 minutes of read Japanese, and 9 % of 420 phrases picked to
     * sound alike, mainly other names in -リンチャン. The measurements: docs/stock-alexa-coexistence.md.
     */
    private val SCORING = mapOf(
        "プリンチャン" to Scoring(otherSpellings = listOf("プリーチャン", "プリーャン"), scale = 0.156f),
    )

    /** Katakana the model has no token for, and the ones it writes for the same sound. */
    private val MODEL_SPELLING = mapOf('ヵ' to 'カ', 'ヶ' to 'ケ', 'ヰ' to 'イ')

    /**
     * [text] in full-width katakana without spaces, punctuation and symbols. Kanji, Latin letters and digits
     * are kept, so that [isValidKana] refuses them.
     */
    fun normalize(text: String): String {
        val composed = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val out = StringBuilder(composed.length)
        var i = 0
        while (i < composed.length) {
            val cp = composed.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp in 'ぁ'.code..'ゖ'.code -> out.append((cp + ('ァ'.code - 'ぁ'.code)).toChar())
                cp == 'ー'.code -> out.append('ー')
                isIgnorable(cp) -> Unit
                else -> out.appendCodePoint(cp)
            }
        }
        return out.toString()
    }

    fun isValidKana(kana: String): Boolean =
        kana.length >= MIN_KANA_LENGTH && kana.first() != 'ー' && kana.all { it in 'ァ'..'ヶ' || it == 'ー' }

    /** The reading of [text] in katakana, or null when it is not written in kana or is too short. */
    fun readingOf(text: String): String? = normalize(text).takeIf { isValidKana(it) }

    fun parseAliases(text: String): List<String> =
        text.split(',', '、', '，').map { it.trim() }.filter { it.isNotEmpty() }

    fun resolve(settings: WakeWordSettings, museName: String = settings.lastSyncedMuseName): WakeWordTarget {
        val name = museName.trim()
        if (settings.followMuseName) {
            readingOf(name)?.let { return target(name, it, settings, fromMuseName = true) }
        }
        val custom = settings.customKana.trim()
        readingOf(custom)?.let { return target(custom, it, settings, fromMuseName = false) }
        return WakeWordTarget(
            displayName = name,
            targetKana = "",
            allCandidates = emptyList(),
            needsManualReading = true,
            fromMuseName = false,
        )
    }

    private fun target(display: String, reading: String, settings: WakeWordSettings, fromMuseName: Boolean): WakeWordTarget {
        val aliases = BUILT_IN_ALIASES[reading].orEmpty() + settings.customAliases.mapNotNull { readingOf(it) }
        val kana = modelSpelling(reading)
        val scoring = SCORING[kana]
        return WakeWordTarget(
            displayName = display,
            targetKana = kana,
            allCandidates = (listOf(reading) + aliases).map { modelSpelling(it) }.distinct(),
            needsManualReading = false,
            fromMuseName = fromMuseName,
            scoredKana = (listOf(kana) + scoring?.otherSpellings.orEmpty()).joinToString(","),
            scoreScale = scoring?.scale ?: 1f,
        )
    }

    private fun modelSpelling(kana: String): String = kana.map { MODEL_SPELLING[it] ?: it }.joinToString("")

    private fun isIgnorable(cp: Int): Boolean {
        if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return true
        return when (Character.getType(cp).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
            Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
            Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
            Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL, Character.FORMAT, Character.CONTROL,
            Character.NON_SPACING_MARK, Character.ENCLOSING_MARK,
            -> true
            else -> false
        }
    }

    /**
     * The reading of romaji (Hepburn or kunrei) or kana typed into the on-device dialog; LineageOS ships no
     * Japanese keyboard. "n" before a vowel belongs to it unless split by an apostrophe: shin'ichi is シンイチ.
     * Null when something in [text] cannot be read.
     */
    fun fromRomaji(text: String): String? {
        val src = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filterNot { it.isWhitespace() }
        val out = StringBuilder()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (c == '-') {
                out.append('ー')
                i += 1
                continue
            }
            if (c !in 'a'..'z') {
                if (c != '\'') out.append(c)
                i += 1
                continue
            }
            val next = src.getOrNull(i + 1)
            if (c == 'n' && (next == null || next !in "aiueoy")) {
                out.append('ン')
                // "nn" before a consonant or the end is one ン typed the IME way.
                i += if (next == 'n' && src.getOrNull(i + 2)?.let { it in "aiueoy" } != true) 2 else 1
                continue
            }
            if (c == next || (c == 't' && next == 'c')) {
                if (c !in "aiueo") {
                    out.append('ッ')
                    i += 1
                    continue
                }
            }
            val len = (3 downTo 1).firstOrNull { ROMAJI.containsKey(src.substring(i, minOf(i + it, src.length))) }
                ?: return null
            val key = src.substring(i, minOf(i + len, src.length))
            out.append(ROMAJI.getValue(key))
            i += key.length
        }
        return readingOf(out.toString())
    }

    private val ROMAJI: Map<String, String> = buildMap {
        fun row(prefix: String, kana: String) =
            "aiueo".forEachIndexed { n, v -> if (kana[n] != '　') put("$prefix$v", kana[n].toString()) }
        row("", "アイウエオ")
        row("k", "カキクケコ")
        row("g", "ガギグゲゴ")
        row("s", "サシスセソ")
        row("z", "ザジズゼゾ")
        row("t", "タチツテト")
        row("d", "ダヂヅデド")
        row("n", "ナニヌネノ")
        row("h", "ハヒフヘホ")
        row("b", "バビブベボ")
        row("p", "パピプペポ")
        row("m", "マミムメモ")
        row("y", "ヤ　ユ　ヨ")
        row("r", "ラリルレロ")
        row("l", "ラリルレロ")
        row("w", "ワ　　　ヲ")
        for ((prefix, kana) in mapOf(
            "ky" to "キ", "gy" to "ギ", "sy" to "シ", "zy" to "ジ", "jy" to "ジ", "ty" to "チ", "dy" to "ヂ", "cy" to "チ",
            "ny" to "ニ", "hy" to "ヒ", "by" to "ビ", "py" to "ピ", "my" to "ミ", "ry" to "リ", "ly" to "リ",
            "sh" to "シ", "ch" to "チ", "j" to "ジ",
        )) {
            put("${prefix}a", "${kana}ャ")
            put("${prefix}u", "${kana}ュ")
            put("${prefix}o", "${kana}ョ")
            put("${prefix}e", "${kana}ェ")
        }
        put("shi", "シ")
        put("chi", "チ")
        put("tsu", "ツ")
        put("ji", "ジ")
        put("fu", "フ")
        for ((v, small) in mapOf("a" to "ァ", "i" to "ィ", "e" to "ェ", "o" to "ォ")) {
            put("f$v", "フ$small")
            put("v$v", "ヴ$small")
        }
        put("vu", "ヴ")
        put("wi", "ウィ")
        put("we", "ウェ")
    }
}

/** The wake word as the UI, `echomuse.health` and the audio loop see it. */
data class WakeWordStatus(
    val settings: WakeWordSettings,
    val target: WakeWordTarget,
    /** The engine in effect: "Hey Muse" too when the kana engine is chosen but cannot run. */
    val engine: WakeWordEngineType,
    /** False once the kana engine turned out to have no model or not to load. */
    val chibiAvailable: Boolean,
) {
    /** What to say to wake the device. */
    val phrase: String
        get() = if (engine == WakeWordEngineType.CHIBI_KANA) target.displayName else HEY_MUSE_PHRASE

    companion object {
        const val HEY_MUSE_PHRASE = "Hey Muse"

        fun resolve(settings: WakeWordSettings, chibiAvailable: Boolean): WakeWordStatus {
            val target = WakeWordKana.resolve(settings)
            val useChibi = settings.engine == WakeWordEngineType.CHIBI_KANA && chibiAvailable && !target.needsManualReading
            return WakeWordStatus(
                settings = settings,
                target = target,
                engine = if (useChibi) WakeWordEngineType.CHIBI_KANA else WakeWordEngineType.HEY_MUSE,
                chibiAvailable = chibiAvailable,
            )
        }
    }
}

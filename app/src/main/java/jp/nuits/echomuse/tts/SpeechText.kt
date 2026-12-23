package jp.nuits.echomuse.tts

import java.text.Normalizer

/** Makes a piece of Muse's transcript fit to be read aloud. */
object SpeechText {
    private val LINK = Regex("""!?\[([^\]]*)\]\([^)]*\)""")
    private val URL = Regex("""https?://[A-Za-z0-9_\-./?%&=#~:;,+@!$'*]+""")
    private val LINE_MARK = Regex("""(?m)^[ \t]*(?:(?:[-*+•・◦‣]|#{1,6}|>)[ \t]+|[•・◦‣][ \t]*|(?:-{3,}|\*{3,}|_{3,})[ \t]*$)""")
    private val LIST_NUMBER = Regex("""(?m)^[ \t]*(\d{1,2})[.)][ \t]+""")
    private val ARROW = Regex("""[ \t]*(?:[←-⇿]|[-=]>)[ \t]*""")
    private val SPACES = Regex("""[ \t]+""")

    /** Japanese is written without spaces, and those that Markdown leaves would be heard as pauses. */
    private val SPACE_IN_JAPANESE = Regex("""(?<=[^\x00-\x7F]) | (?=[^\x00-\x7F])""")
    private val DROPPED = "*`※".toSet()
    private val SEPARATORS = "#|\\_".toSet()

    /** The text in NFKC without Markdown, URLs and pictures; empty if nothing in it can be pronounced. */
    fun clean(raw: String): String {
        var text = LINK.replace(raw, "$1")
        text = URL.replace(text, " ")
        text = LINE_MARK.replace(text, "")
        text = LIST_NUMBER.replace(text, "$1、")
        text = ARROW.replace(text, "、")
        text = Normalizer.normalize(withoutPictures(text), Normalizer.Form.NFKC)
        text = SPACE_IN_JAPANESE.replace(SPACES.replace(text, " "), "").trim()
        return if (isSpoken(text)) text else ""
    }

    fun isSpoken(text: String): Boolean = text.codePoints().anyMatch(Character::isLetterOrDigit)

    private fun withoutPictures(text: String): String = buildString(text.length) {
        text.codePoints().forEach { c ->
            when {
                c < 0x10000 && c.toChar() in DROPPED -> Unit
                c < 0x10000 && c.toChar() in SEPARATORS -> append(' ')
                // ℃, ㎏ and the like are symbols too, but become letters in NFKC.
                isPicture(c) && !becomesText(c) -> append(' ')
                else -> appendCodePoint(c)
            }
        }
    }

    private fun isPicture(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.OTHER_SYMBOL -> c != '°'.code
        Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED, Character.FORMAT, Character.CONTROL ->
            c != '\n'.code && c != '\t'.code
        Character.MODIFIER_SYMBOL -> c in 0x1F3FB..0x1F3FF
        Character.NON_SPACING_MARK -> c in 0xFE00..0xFE0F
        Character.ENCLOSING_MARK -> true
        else -> false
    }

    private fun becomesText(c: Int): Boolean =
        isSpoken(Normalizer.normalize(String(Character.toChars(c)), Normalizer.Form.NFKC))
}

/**
 * Cuts a transcript that comes in small steps into pieces to be synthesized one by one: at the end of a sentence, or
 * after a 、 once the piece is long enough to sound natural. Not thread-safe.
 */
class SpeechChunker {
    private val rest = StringBuilder()
    private var first = true

    /** Letters and digits not handed out yet. */
    val pendingChars: Int
        get() = rest.count(Char::isLetterOrDigit)

    /** A new reply: its first piece may be short, to be heard soon. */
    fun startReply() {
        first = true
    }

    fun append(text: String): List<String> {
        rest.append(text)
        val pieces = mutableListOf<String>()
        var from = 0
        var at = 0
        while (at < rest.length) {
            val length = at + 1 - from
            if (endsSentence(at) || rest[at] in COMMAS && length >= (if (first) FIRST_CLAUSE else CLAUSE)) {
                while (at + 1 < rest.length && rest[at + 1] in TRAILING) at++
            } else if (length < LONGEST) {
                at++
                continue
            }
            take(from, at + 1)?.let(pieces::add)
            from = at + 1
            at = from
        }
        rest.delete(0, from)
        return pieces
    }

    /** What is left, at the end of a reply. */
    fun finish(): String? = take(0, rest.length).also { rest.setLength(0) }

    /**
     * For when the voice has run dry in the middle of a long clause: the part of it up to the last place where a
     * speaker could pause, or null if there is none yet.
     */
    fun cutEarly(): String? {
        if (pendingChars < EARLY_FROM) return null
        val at = (rest.length - 1 downTo EARLY_CLAUSE).firstOrNull { pausesBefore(it, PARTICLES) }
            ?: (rest.length - 1 downTo EARLY_CLAUSE).firstOrNull { pausesBefore(it, null) }
            ?: return null
        // Without a mark the voice would fall as at the end of a sentence.
        val piece = take(0, at)?.let { "$it、" }
        rest.delete(0, at)
        return piece
    }

    fun clear() {
        rest.setLength(0)
        first = true
    }

    private fun take(from: Int, to: Int): String? {
        val piece = SpeechText.clean(rest.substring(from, to))
        if (piece.isEmpty()) return null
        first = false
        return piece
    }

    private fun endsSentence(at: Int): Boolean = when (rest[at]) {
        '。', '！', '？', '\n' -> true
        // In a URL they end nothing, and what follows may not be here yet.
        '!', '?' -> at + 1 < rest.length && !(rest[at + 1].code < 0x80 && rest[at + 1].isLetterOrDigit())
        else -> false
    }

    /** Whether hiragana, the last of it in [after] if given, meets a new word at [at]. */
    private fun pausesBefore(at: Int, after: Set<Char>?): Boolean {
        val before = rest[at - 1]
        val next = rest[at]
        if (after != null && before !in after) return false
        return isHiragana(before) && next.isLetterOrDigit() && !isHiragana(next) && next != 'ー'
    }

    private fun isHiragana(c: Char) = c in 'ぁ'..'ゖ'

    companion object {
        /** Characters up to and with the 、 that make a clause of its own. */
        const val CLAUSE = 8
        const val FIRST_CLAUSE = 5

        /** Longer than any clause that is spoken in one breath; only text without punctuation gets here. */
        const val LONGEST = 60
        const val EARLY_FROM = 10
        private const val EARLY_CLAUSE = 6
        private val COMMAS = "、，".toSet()
        private val TRAILING = "。！？!?…」』）)】〉》”’\"".toSet()
        private val PARTICLES = "はがをにでともへてばらど".toSet()
    }
}

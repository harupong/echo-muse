package jp.nuits.echomuse.wakeword

/** A timer request the device can carry out without Muse. */
sealed interface LocalTimerCommand {
    data class Start(val seconds: Int) : LocalTimerCommand

    /** Stops the timer that was set for [seconds] if given, every timer if [all], else the only one. */
    data class Cancel(val seconds: Int? = null, val all: Boolean = false) : LocalTimerCommand
}

/**
 * Finds timer requests in the kana the recognizer writes after the wake word, such as "サンポンタイムヲカケテ" for
 * 3分タイマーをかけて. The kana come in piece by piece, so that [read] also tells whether what is there may still
 * become a request; anything else should reach Muse without waiting.
 *
 * It is strict about the whole sentence rather than looking for words in it: a timer needs the word タイマー, a
 * duration and nothing unexpected after them, so that a question about a timer or two of them at once go to Muse.
 */
object LocalTimerCommandParser {
    sealed interface Reading {
        /** Not a timer request, whatever follows. */
        data object NotCommand : Reading

        /** The beginning of one, perhaps. Also nothing at all. */
        data object Partial : Reading

        /** [complete] once the verb was heard: until then "3分タイマー" may go on as "3分タイマー止めて". */
        data class Command(val command: LocalTimerCommand, val complete: Boolean) : Reading
    }

    const val MAX_SECONDS = 86_400

    /**
     * The first [unsureKana] characters may be the end of a misread wake word rather than a part of the request.
     * Where that decides between two durations ("ゴ" + "ジュップン"), it is no command.
     */
    fun read(kana: String, unsureKana: Int = 0): Reading =
        Parse(normalize(kana), normalize(kana.take(unsureKana)).length).result()

    /** Word gaps, long vowel marks and question marks come and go in the recognizer's output. */
    private fun normalize(kana: String): String = buildString {
        for (c in kana) {
            when (c) {
                'ヂ' -> append('ジ')
                'ォ' -> append('オ')
                in 'ァ'..'ヶ' -> append(c)
            }
        }
    }

    // All without "ー", see [normalize]. The model writes the particle は as it sounds, "ワ", but not always.

    /** What may come before the request: the drawn-out end of the name, a particle after it, and words to gain time. */
    private val FILLERS = listOf("ア", "ウ", "エ", "オ", "ン", "ッ", "ハ", "ワ", "ヲ", "ノ", "アノ", "アノネ", "エト", "エット", "ジャ", "ジャア", "ネ", "ネエ", "チョット", "チャン", "イマカラ")
    private const val MAX_FILLERS = 3

    private val ONES = mapOf(
        "イチ" to 1, "イッ" to 1, "イ" to 1, "ニ" to 2, "サン" to 3, "ヨン" to 4, "ヨ" to 4, "シ" to 4, "ゴ" to 5,
        "ロク" to 6, "ロッ" to 6, "ナナ" to 7, "シチ" to 7, "ハチ" to 8, "ハッ" to 8, "キュウ" to 9, "キュ" to 9, "ク" to 9,
    )
    private val TENS_DIGITS = mapOf(
        "ニ" to 2, "サン" to 3, "ヨン" to 4, "ゴ" to 5, "ロク" to 6, "ナナ" to 7, "ハチ" to 8, "キュウ" to 9, "キュ" to 9,
    )
    private val TEN = listOf("ジュウ", "ジュッ", "ジュ", "ジッ")
    private val HUNDRED = listOf("ヒャク", "ヒャッ")

    private val HOURS = listOf("ジカン", "ジガン")
    private val MINUTES = listOf("フン", "プン", "ブン", "ホン", "ポン", "ボン", "フ", "プ")
    private val SECONDS = listOf("ビョウ", "ビョ", "ビヨウ", "ピョウ", "ミョウ")
    private val HALF = listOf("ハン")
    private val HALF_HOUR = listOf("ハンジカン")
    private val SPAN = listOf("カン")
    private val AND = listOf("ト")

    private val TIMER = listOf("タイマ", "タイマア", "タイム", "ダイマ")
    private val BEFORE_TIMER = listOf("ノ", "デ", "ダケ")
    private val ALL = listOf("ゼンブ", "ゼンブノ", "スベテ", "スベテノ", "ミンナ")
    private val OBJECT = listOf("ヲ", "オ")
    private val TOPIC = listOf("ヲ", "オ", "ハ", "ワ", "モ")
    private val BEFORE_DURATION = listOf("ヲ", "オ", "ハ", "ワ", "デ")
    private val AFTER_DURATION = listOf("ヲ", "オ", "ニ", "デ", "ノ")

    private val START_VERBS = listOf(
        "カケテ", "カケデ", "カケト", "カケヨ", "カケル", "カキテ", "ガケテ", "タケテ", "セット", "セト", "シテ", "スル", "スタト", "スタット",
        "オネガイ", "オネガ", "ハジメテ", "ハジメヨ", "ツケテ", "ハカッテ", "ハカテ", "タノム", "ヨロシク", "イレテ", "キドウ", "ツクッテ",
        "クダサイ", "チョウダイ",
    )
    private val CANCEL_VERBS = listOf(
        "トメテ", "トメト", "トメヨ", "トメル", "ストップ", "キャンセル", "キャンセ", "ケシテ", "ケス", "ヤメテ", "ヤメル", "テイシ", "オワリ",
        "オワッテ", "オワラセ", "カイジョ", "トリケシ", "トリケス", "トリヤメ", "クリア", "イラナイ",
    )

    /** After a verb: it was denied, asked about or told of. */
    private val NOT_A_REQUEST = listOf("ナイ", "シタ", "テル", "テイル", "ニハ", "ニワ", "ノカ", "ナオ")

    private class Parse(private val text: String, private val unsure: Int) {
        private class Value(val seconds: Int, val end: Int)

        /** Some word that was tried was cut off by the end of the text. */
        private var ranOut = false
        private val complete = LinkedHashSet<LocalTimerCommand>()
        private val open = LinkedHashSet<LocalTimerCommand>()

        fun result(): Reading {
            var starts = setOf(0, unsure)
            val from = LinkedHashSet(starts)
            repeat(MAX_FILLERS) {
                starts = starts.flatMap { ends(it, FILLERS) }.toSet()
                from += starts
            }
            for (at in from) sentence(at)
            return when {
                complete.size == 1 -> Reading.Command(complete.single(), complete = true)
                complete.size > 1 || open.size > 1 -> Reading.NotCommand
                open.size == 1 -> Reading.Command(open.single(), complete = false)
                ranOut -> Reading.Partial
                else -> Reading.NotCommand
            }
        }

        private fun sentence(at: Int) {
            // 3分のタイマーかけて, 3分タイマー止めて
            for (duration in durations(at)) {
                for (noun in ends(optional(duration.end, BEFORE_TIMER), TIMER)) {
                    startVerb(noun, OBJECT, duration.seconds)
                    cancelVerb(noun, duration.seconds, all = false)
                }
            }
            // タイマー止めて, タイマーを3分で, タイマー全部止めて
            for (noun in ends(at, TIMER)) {
                cancelVerb(noun, null, all = false)
                for (duration in optional(noun, BEFORE_DURATION).flatMap { durations(it) }) {
                    startVerb(duration.end, AFTER_DURATION, duration.seconds)
                }
            }
            // 全部のタイマー止めて
            for (noun in ends(ends(at, ALL), TIMER)) cancelVerb(noun, null, all = true)
        }

        private fun startVerb(at: Int, particles: List<String>, seconds: Int) {
            if (seconds !in 1..MAX_SECONDS) return
            val command = LocalTimerCommand.Start(seconds)
            for (verb in optional(at, particles)) {
                // Cut off here it is a request all the same, unless it might as well be 止めて.
                val begun = text.substring(verb)
                if (begun.isEmpty() || (isBegun(begun, START_VERBS) && !isBegun(begun, CANCEL_VERBS))) open += command
                if (ends(verb, START_VERBS).any { isRequest(it) }) complete += command
            }
        }

        private fun cancelVerb(at: Int, seconds: Int?, all: Boolean) {
            for (particle in optional(at, TOPIC)) {
                if (ends(particle, CANCEL_VERBS).any { isRequest(it) }) complete += LocalTimerCommand.Cancel(seconds, all)
                for (verb in ends(particle, ALL)) {
                    if (ends(verb, CANCEL_VERBS).any { isRequest(it) }) complete += LocalTimerCommand.Cancel(null, all = true)
                }
            }
        }

        private fun isBegun(begun: String, words: List<String>) = words.any { it.startsWith(begun) }

        private fun isRequest(verbEnd: Int) = NOT_A_REQUEST.none { text.indexOf(it, verbEnd - 1) >= 0 }

        private fun durations(at: Int): List<Value> {
            val halfHour = ends(at, HALF_HOUR).map { Value(1_800, it) }
            val hours = amounts(at, HOURS, 3_600).flatMap { hour ->
                listOf(hour) + ends(hour.end, HALF).map { Value(hour.seconds + 1_800, it) } +
                    after(hour) { minutes(it) + seconds(it) }
            }
            return halfHour + hours + minutes(at) + seconds(at)
        }

        private fun minutes(at: Int): List<Value> = amounts(at, MINUTES, 60).flatMap { minute ->
            listOf(minute) + ends(minute.end, SPAN).map { Value(minute.seconds, it) } +
                ends(minute.end, HALF).map { Value(minute.seconds + 30, it) } + after(minute) { seconds(it) }
        }

        private fun seconds(at: Int): List<Value> = amounts(at, SECONDS, 1).flatMap { second ->
            listOf(second) + ends(second.end, SPAN).map { Value(second.seconds, it) }
        }

        /** [whole] with a smaller part behind it, of less than sixty. */
        private fun after(whole: Value, parts: (Int) -> List<Value>): List<Value> {
            val limit = if (whole.seconds >= 3_600) 3_600 else 60
            return optional(whole.end, AND).flatMap(parts).filter { it.seconds < limit }
                .map { Value(whole.seconds + it.seconds, it.end) }
        }

        private fun amounts(at: Int, units: List<String>, unitSeconds: Int): List<Value> =
            numbers(at).flatMap { number -> ends(number.end, units).map { Value(number.seconds * unitSeconds, it) } }

        /** 1 to 199. */
        private fun numbers(at: Int): List<Value> = below100(at) + ends(at, HUNDRED).flatMap { end ->
            listOf(Value(100, end)) + below100(end).map { Value(100 + it.seconds, it.end) }
        }

        private fun below100(at: Int): List<Value> {
            val tens = ends(at, TEN).map { Value(10, it) } +
                values(at, TENS_DIGITS).flatMap { digit -> ends(digit.end, TEN).map { Value(digit.seconds * 10, it) } }
            return values(at, ONES) + tens + tens.flatMap { ten ->
                values(ten.end, ONES).map { Value(ten.seconds + it.seconds, it.end) }
            }
        }

        private fun values(at: Int, words: Map<String, Int>): List<Value> =
            words.flatMap { (word, value) -> ends(at, listOf(word)).map { Value(value, it) } }

        private fun optional(at: Int, words: List<String>): List<Int> = listOf(at) + ends(at, words)

        private fun ends(starts: List<Int>, words: List<String>): List<Int> = starts.flatMap { ends(it, words) }

        /** Where each of [words] that stands at [at] ends. */
        private fun ends(at: Int, words: List<String>): List<Int> = words.mapNotNull { word ->
            when {
                text.startsWith(word, at) -> at + word.length
                else -> {
                    if (text.length - at < word.length && word.startsWith(text.substring(at))) ranOut = true
                    null
                }
            }
        }
    }
}

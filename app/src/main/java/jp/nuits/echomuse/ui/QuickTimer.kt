package jp.nuits.echomuse.ui

/** What the timer screen offers, in minutes. */
internal object QuickTimer {
    val PRESETS = listOf(1, 3, 5, 10, 15)
    const val INITIAL_CUSTOM = 20
    const val MAX = 180

    fun adjust(minutes: Int, by: Int): Int = (minutes + by).coerceIn(1, MAX)
}

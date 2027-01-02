package jp.nuits.echomuse.audio

import android.os.Build

/**
 * Stock Fire OS, where Alexa keeps listening beside this app. The screen belongs to Alexa's home except while Muse is
 * called, and the microphone is opened the way that leaves Alexa's own recording whole.
 *
 * What was measured on an Echo Show 5 (2nd gen), Fire OS 6: docs/stock-alexa-coexistence.md.
 */
object StockAlexa {
    val isPresent: Boolean by lazy { isStockFireOs(Build.MANUFACTURER, Build.VERSION.SDK_INT) }

    /** LineageOS on the same device also names Amazon as the manufacturer, but is Android 11. */
    internal fun isStockFireOs(manufacturer: String?, sdk: Int): Boolean =
        manufacturer.equals("Amazon", ignoreCase = true) && sdk < Build.VERSION_CODES.R
}

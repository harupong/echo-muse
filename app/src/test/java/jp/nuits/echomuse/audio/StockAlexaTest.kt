package jp.nuits.echomuse.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockAlexaTest {
    @Test
    fun onlyFireOsHasAlexaBesideThisApp() {
        assertTrue(StockAlexa.isStockFireOs("Amazon", 25))
        assertFalse("LineageOS on an Echo Show", StockAlexa.isStockFireOs("Amazon", 30))
        assertFalse(StockAlexa.isStockFireOs("Google", 28))
        assertFalse(StockAlexa.isStockFireOs(null, 0))
    }
}

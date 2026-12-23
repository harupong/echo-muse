package jp.nuits.echomuse.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickTimerTest {
    @Test
    fun customMinutesStayInRange() {
        assertEquals(25, QuickTimer.adjust(20, 5))
        assertEquals(19, QuickTimer.adjust(20, -1))
        assertEquals(1, QuickTimer.adjust(3, -5))
        assertEquals(QuickTimer.MAX, QuickTimer.adjust(QuickTimer.MAX - 1, 5))
    }
}

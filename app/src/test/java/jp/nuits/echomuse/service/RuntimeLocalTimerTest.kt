package jp.nuits.echomuse.service

import jp.nuits.echomuse.alert.AlertEngine
import jp.nuits.echomuse.alert.InMemoryAlertStore
import jp.nuits.echomuse.alert.SystemAlertClock
import jp.nuits.echomuse.wakeword.LocalTimerCommand
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Timers asked for by voice without Muse. */
class RuntimeLocalTimerTest {
    private val engine = AlertEngine(InMemoryAlertStore(), SystemAlertClock)
    private val notice get() = EchoMuseRuntime.state.value.notice

    @Before fun setUp() {
        EchoMuseRuntime.attachStoreForTest(null, null, EchoMuseUiState(suspendedVmId = "vm"))
        EchoMuseRuntime.attachAlertsForTest(engine)
    }

    @After fun tearDown() {
        EchoMuseRuntime.attachAlertsForTest(null)
        EchoMuseRuntime.attachStoreForTest(null, null, EchoMuseUiState())
    }

    private fun start(seconds: Int) = EchoMuseRuntime.runLocalTimerCommand(LocalTimerCommand.Start(seconds))

    private fun cancel(seconds: Int? = null, all: Boolean = false) =
        EchoMuseRuntime.runLocalTimerCommand(LocalTimerCommand.Cancel(seconds, all))

    private fun running() = engine.listTimers().map { it.entry.durationSec }

    @Test fun aTimerIsSetAndConfirmed() {
        assertNull(notice)
        assertTrue(start(180))
        assertEquals(listOf(180), running())
        assertEquals("3分のタイマーを開始しました", notice?.text)
        val first = notice!!.id
        assertTrue(start(180))
        assertTrue("shown again", notice!!.id > first)
    }

    @Test fun aRefusalIsShown() {
        repeat(AlertEngine.MAX_ACTIVE_TIMERS) { start(180) }
        assertTrue(start(60))
        assertEquals("同時に使えるタイマーは12件までです", notice?.text)
        assertEquals(AlertEngine.MAX_ACTIVE_TIMERS, running().size)
    }

    @Test fun cancelling() {
        assertTrue(cancel())
        assertEquals("稼働中のタイマーはありません", notice?.text)
        start(180)
        assertTrue(cancel())
        assertTrue(running().isEmpty())
        start(180)
        start(300)
        assertTrue(cancel(seconds = 180))
        assertEquals(listOf(300), running())
        start(180)
        assertTrue(cancel(all = true))
        assertTrue(running().isEmpty())
    }

    @Test fun museSettlesWhichTimerWasMeant() {
        start(180)
        start(300)
        assertFalse(cancel())
        assertFalse(cancel(seconds = 600))
        start(180)
        assertFalse(cancel(seconds = 180))
        assertEquals(listOf(180, 180, 300), running())
    }
}

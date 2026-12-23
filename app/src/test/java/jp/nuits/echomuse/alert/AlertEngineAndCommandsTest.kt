package jp.nuits.echomuse.alert

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId

class AlertEngineAndCommandsTest {

    private class FakeClock(
        var nowEpochMs: Long = 1_797_688_800_000L, // 2026-12-19 23:00:00+09:00
        var nowElapsedMs: Long = 100_000L,
        var currentBootId: String = "boot-aaa",
        private val zone: ZoneId = ZoneId.of("Asia/Tokyo"),
    ) : AlertClock {
        override fun epochMs(): Long = nowEpochMs
        override fun elapsedMs(): Long = nowElapsedMs
        override fun zoneId(): ZoneId = zone
        override fun bootId(): String = currentBootId

        fun advanceMs(ms: Long) {
            nowEpochMs += ms
            nowElapsedMs += ms
        }
    }

    private class FlakyStore : AlertPersistence {
        var failSaves = false
        var saveAttempts = 0
        private val delegate = InMemoryAlertStore()

        override fun load(): PersistedAlertState = delegate.load()

        override fun save(timers: List<TimerEntry>, alarms: List<AlarmEntry>) {
            saveAttempts += 1
            if (failSaves) throw IOException("simulated disk full")
            delegate.save(timers, alarms)
        }
    }

    private fun sequentialIds(): () -> String {
        var seq = 0
        return { "%04d".format(++seq) }
    }

    @Test
    fun unnamedTimersAreToldApartAndCancelledOneByOne() {
        val engine = AlertEngine(InMemoryAlertStore(), FakeClock(), sequentialIds())
        engine.startTimer(300)
        engine.startTimer(10)
        engine.startTimer(600, "パスタ")
        assertEquals(listOf("10秒タイマー", "5分タイマー", "パスタ"), engine.listTimers().map { it.entry.listLabel })

        val five = engine.listTimers().single { it.entry.durationSec == 300 }.entry
        assertEquals("アラーム", five.copy(alertKind = AlertKind.ALARM).listLabel)
        assertEquals(listOf(five), engine.cancelTimer(id = five.id).cancelled)
        assertEquals(listOf(10, 600), engine.listTimers().map { it.entry.durationSec })
    }

    @Test
    fun timerStartTickDismissAndIdempotency() {
        val clock = FakeClock()
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, clock, sequentialIds())

        val started = engine.startTimer(180, "カップラーメン")
        assertTrue(started.ok)
        assertEquals("3分のタイマー「カップラーメン」を開始しました", started.confirmJa)
        assertEquals(1, engine.listTimers().size)
        assertEquals(180, engine.listTimers().first().remainingSec)

        clock.advanceMs(179_000L)
        assertTrue(engine.tick().isEmpty())
        assertEquals(1, engine.listTimers().first().remainingSec)

        clock.advanceMs(1_000L)
        val fired = engine.tick()
        assertEquals(1, fired.size)
        val alert = fired.first()
        assertEquals(AlertKind.TIMER, alert.kind)
        assertEquals("カップラーメン", alert.title)
        assertTrue(alert.ringing)
        assertTrue(engine.listTimers().isEmpty())
        assertTrue(engine.snapshot().hasRingingAlert)

        val dismissed1 = engine.dismiss(alert.occurrenceId)
        assertEquals(1, dismissed1.size)
        assertFalse(engine.snapshot().hasRingingAlert)
        assertTrue(engine.dismiss(alert.occurrenceId).isEmpty())
    }

    @Test
    fun ntpJumpDoesNotReverseTimerOrderingOrNextTriggerDelay_H1() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())

        // Start 300s timer A
        assertTrue(engine.startTimer(300, "タイマーA").ok)
        // Wall clock jumps +1 hour due to NTP while monotonic clock barely moves
        clock.nowEpochMs += 3_600_000L
        // Start 5s timer B
        assertTrue(engine.startTimer(5, "タイマーB").ok)

        assertEquals(5_000L, engine.nextTriggerDelayMs())
        assertEquals("タイマーB", engine.snapshot().nextTimer?.label)

        clock.nowElapsedMs += 5_000L
        val fired = engine.tick()
        assertEquals(1, fired.size)
        assertEquals("タイマーB", fired.first().title)
        assertEquals(295_000L, engine.nextTriggerDelayMs())
    }

    @Test
    fun sameBootProcessRestartSurvivesNtpJumpUsingMonotonicDeadline_H2() {
        val tmpDir = Files.createTempDirectory("echomuse-sameboot-test").toFile()
        try {
            val clock1 = FakeClock(nowEpochMs = 1_797_688_800_000L, nowElapsedMs = 100_000L, currentBootId = "boot-same")
            val engine1 = AlertEngine(FileAlertStore(tmpDir), clock1, sequentialIds())
            assertTrue(engine1.startTimer(180, "カップ麺").ok)

            // Same boot, process restarted after 10s elapsed, wall clock jumped +1 hour via NTP
            val clock2 = FakeClock(
                nowEpochMs = clock1.nowEpochMs + 3_600_000L,
                nowElapsedMs = clock1.nowElapsedMs + 10_000L,
                currentBootId = "boot-same",
            )
            val engine2 = AlertEngine(FileAlertStore(tmpDir), clock2, sequentialIds())
            val fired = engine2.restoreFromStore()

            assertTrue(fired.isEmpty())
            assertEquals(1, engine2.listTimers().size)
            assertEquals("カップ麺", engine2.listTimers().first().entry.label)
            assertEquals(170, engine2.listTimers().first().remainingSec)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun deviceRebootRestoreHandlesFutureRecentAndStaleTimers() {
        val tmpDir = Files.createTempDirectory("echomuse-reboot-test").toFile()
        try {
            val clock1 = FakeClock(nowEpochMs = 1_797_688_800_000L, nowElapsedMs = 50_000L, currentBootId = "boot-1")
            val engine1 = AlertEngine(FileAlertStore(tmpDir), clock1, sequentialIds())

            engine1.startTimer(60, "古いやつ")
            engine1.startTimer(18 * 60, "直前タイマー")
            engine1.startTimer(30 * 60, "未来タイマー")

            // Actual device reboot (different bootId) 20 minutes later
            val clock2 = FakeClock(
                nowEpochMs = clock1.nowEpochMs + 20 * 60_000L,
                nowElapsedMs = 5_000L,
                currentBootId = "boot-2",
            )
            val engine2 = AlertEngine(FileAlertStore(tmpDir), clock2, sequentialIds())

            val firedOnBoot = engine2.restoreFromStore()
            assertEquals(1, firedOnBoot.size)
            assertEquals("直前タイマー", firedOnBoot.first().title)
            assertTrue(firedOnBoot.first().ringing)

            val remaining = engine2.listTimers()
            assertEquals(1, remaining.size)
            assertEquals("未来タイマー", remaining.first().entry.label)
            assertEquals(10 * 60, remaining.first().remainingSec)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun persistenceFailureNeverDropsExpiringTimerAndRollsBackMutations_H4() {
        val clock = FakeClock()
        val store = FlakyStore()
        val engine = AlertEngine(store, clock, sequentialIds())

        assertTrue(engine.startTimer(30, "ゆで卵").ok)
        assertEquals(1, engine.listTimers().size)

        // Simulate disk failure during mutation -> startTimer & cancelTimer fail without corrupting state
        store.failSaves = true
        assertFalse(engine.startTimer(60, "失敗するはず").ok)
        assertEquals(1, engine.listTimers().size)
        assertFalse(engine.cancelTimer(label = "ゆで卵").ok)
        assertEquals(1, engine.listTimers().size)

        // Timer expires while disk is still failing -> MUST still fire and alert!
        clock.advanceMs(30_000L)
        val fired = engine.tick()
        assertEquals(1, fired.size)
        assertEquals("ゆで卵", fired.first().title)
        assertTrue(engine.snapshot().hasRingingAlert)
        assertTrue(engine.listTimers().isEmpty())

        // Snooze fails cleanly while disk is failing without losing the active alert
        assertFalse(engine.snooze(minutes = 1).ok)
        assertEquals(1, engine.snapshot().activeAlerts.size)

        // Disk recovers -> next tick flushes dirty state cleanly
        store.failSaves = false
        engine.tick()
        assertTrue(store.loadTimers().isEmpty())
    }

    @Test
    fun autoTimeoutTransitionsEngineStateAndPreventsReRinging_M1() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())

        engine.startTimer(10, "朝のタイマー")
        clock.advanceMs(10_000L)
        engine.tick()
        assertTrue(engine.snapshot().hasRingingAlert)

        assertTrue(engine.markRingingTimedOut())
        assertFalse(engine.snapshot().hasRingingAlert)
        val card = engine.snapshot().primaryAlert
        assertNotNull(card)
        assertTrue(card!!.timedOut)
        assertFalse(card.ringing)
        assertFalse(engine.markRingingTimedOut())
    }

    @Test
    fun cancelTimerRejectsAmbiguousPartialLabelMatches_M3() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())

        engine.startTimer(180, "パスタ1")
        engine.startTimer(480, "パスタ2")

        val ambig = engine.cancelTimer(label = "パスタ")
        assertFalse(ambig.ok)
        assertEquals(2, ambig.ambiguousMatches.size)
        assertEquals(2, engine.listTimers().size)

        val exact = engine.cancelTimer(label = "パスタ1")
        assertTrue(exact.ok)
        assertEquals(1, exact.cancelled.size)
        assertEquals(1, engine.listTimers().size)
    }

    @Test
    fun burstOfNotificationsNeverEvictsActivelyRingingTimer_M4() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())

        engine.startTimer(5, "大事なタイマー")
        clock.advanceMs(5_000L)
        engine.tick()
        assertTrue(engine.snapshot().hasRingingAlert)

        // Push 30 non-ringing reminder notifications
        for (i in 1..30) {
            engine.postNotification(rawTitle = "通知$i", urgent = false)
        }

        val snap = engine.snapshot()
        assertTrue(snap.hasRingingAlert)
        assertEquals("大事なタイマー", snap.primaryAlert?.title)
        assertTrue(snap.activeAlerts.size <= AlertEngine.MAX_ACTIVE_ALERTS)
    }

    @Test
    fun clearAllWipesTimersAndAlertsOnUnpair_M7() {
        val clock = FakeClock()
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, clock, sequentialIds())

        engine.startTimer(120, "秘密のタイマー")
        engine.postNotification("秘密の予定")
        engine.clearAll()

        assertTrue(engine.listTimers().isEmpty())
        assertTrue(engine.snapshot().activeAlerts.isEmpty())
        assertTrue(store.loadTimers().isEmpty())
    }

    @Test
    fun commandHandlerValidatesStrictNumbersBooleansAndOccurrenceIds_M9() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        val posted = mutableListOf<Pair<ActiveAlert, Boolean>>()
        val handler = AlertCommandHandler(
            engine = engine,
            clock = clock,
            onNotificationPosted = { alert, chime -> posted.add(alert to chime) },
        )

        fun refusal(name: String, params: JSONObject) =
            assertThrows(CommandFailure::class.java) { handler.execute(name, params) }

        // Integer overflow, floats, and invalid strings MUST be rejected (M9)
        assertEquals("invalid_params", refusal("timer.start", JSONObject().put("seconds", 4_294_967_297L)).code)
        assertEquals("invalid_params", refusal("timer.start", JSONObject().put("seconds", 1.5)).code)
        assertEquals("invalid_params", refusal("timer.start", JSONObject().put("seconds", "3分")).code)
        assertEquals("invalid_params", refusal("timer.start", JSONObject().put("seconds", 0)).code)

        // The SDK refuses a stringified integer, and so does the handler
        assertEquals("invalid_params", refusal("timer.start", JSONObject().put("seconds", "180")).code)
        val startResp = handler.execute("timer.start", JSONObject().put("seconds", 180).put("label", "カップラーメン"))
        assertEquals("3分のタイマー「カップラーメン」を開始しました", startResp.getString("confirm_ja"))

        // Invalid snooze_minutes / boolean rejected instead of silently clamped
        assertEquals("invalid_params", refusal("alert.notify", JSONObject().put("title", "買い出し").put("snooze_minutes", 999)).code)
        assertEquals("invalid_params", refusal("alert.notify", JSONObject().put("title", "買い出し").put("chime", "maybe")).code)

        // Valid alert.notify
        val notifyResp = handler.execute(
            "alert.notify",
            JSONObject().put("title", "買い出し").put("body", "12/22 10:00").put("chime", true),
        )
        assertEquals("買い出し", notifyResp.getString("title"))
        assertEquals(1, posted.size)

        // Dismissing unknown occurrence_id reports accurately while keeping existing card (Nit 2)
        val missDismiss = handler.execute("alert.dismiss", JSONObject().put("occurrence_id", "occ_missing"))
        assertEquals("指定された通知はすでに終了しています", missDismiss.getString("confirm_ja"))
        assertNotNull(engine.snapshot().primaryAlert)

        // Invalid snooze minutes rejected
        assertEquals("invalid_params", refusal("alert.snooze", JSONObject().put("minutes", 0)).code)
        assertEquals("invalid_params", refusal("alert.snooze", JSONObject().put("minutes", 121)).code)
        assertEquals("invalid_params", refusal("alert.snooze", JSONObject().put("minutes", 2.5)).code)

        // Valid snooze
        val snoozeResp = handler.execute("alert.snooze", JSONObject().put("minutes", 5))
        assertTrue(snoozeResp.getString("timer_id").isNotEmpty())
        assertNull(engine.snapshot().primaryAlert)
        assertEquals(2, engine.listTimers().size)

        // Ambiguous partial label cancel returns matches array in payload (M3)
        engine.startTimer(120, "カップラーメン2")
        val ambigCancel = refusal("timer.cancel", JSONObject().put("label", "ラーメン"))
        assertEquals("ambiguous", ambigCancel.code)
        assertEquals(2, ambigCancel.payload!!.getJSONArray("matches").length())

        // Exact label match still succeeds unambiguously
        val exactCancel = handler.execute("timer.cancel", JSONObject().put("label", "カップラーメン"))
        assertEquals(1, exactCancel.getInt("cancelled_count"))
    }

    @Test
    fun formattersProduceExpectedJapaneseAndTimeStrings() {
        assertEquals("0秒", AlertFormatters.formatDurationJa(0))
        assertEquals("45秒", AlertFormatters.formatDurationJa(45))
        assertEquals("3分", AlertFormatters.formatDurationJa(180))
        assertEquals("1分30秒", AlertFormatters.formatDurationJa(90))
        assertEquals("1時間1分1秒", AlertFormatters.formatDurationJa(3661))

        assertEquals("03:00", AlertFormatters.formatCountdown(180_000L))
        assertEquals("02:59", AlertFormatters.formatCountdown(178_100L))
        assertEquals("1:01:01", AlertFormatters.formatCountdown(3_661_000L))
        assertEquals("+00:08", AlertFormatters.formatOverdue(8_400L))
        assertNotNull(AlertFormatters.formatIso(1_797_688_800_000L, ZoneId.of("Asia/Tokyo")))
    }
}

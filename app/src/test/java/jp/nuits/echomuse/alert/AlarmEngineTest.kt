package jp.nuits.echomuse.alert

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class AlarmEngineTest {

    private class FakeClock(
        var nowEpochMs: Long = SAT_2300_JST, // 2026-12-19 (Sat) 23:00:00+09:00
        var nowElapsedMs: Long = 100_000L,
        var currentBootId: String = "boot-aaa",
        var zone: ZoneId = TOKYO,
    ) : AlertClock {
        override fun epochMs(): Long = nowEpochMs
        override fun elapsedMs(): Long = nowElapsedMs
        override fun zoneId(): ZoneId = zone
        override fun bootId(): String = currentBootId

        fun advanceMs(ms: Long) {
            nowEpochMs += ms
            nowElapsedMs += ms
        }

        /** Advances both clocks so wall time becomes exactly [epochMs]. */
        fun advanceTo(epochMs: Long) {
            advanceMs(epochMs - nowEpochMs)
        }
    }

    private class FlakyStore : AlertPersistence {
        var failSaves = false
        private val delegate = InMemoryAlertStore()

        override fun load(): PersistedAlertState = delegate.load()

        override fun save(timers: List<TimerEntry>, alarms: List<AlarmEntry>) {
            if (failSaves) throw IOException("simulated disk full")
            delegate.save(timers, alarms)
        }
    }

    companion object {
        private val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")
        private val NEW_YORK: ZoneId = ZoneId.of("America/New_York")
        private const val SAT_2300_JST = 1_797_688_800_000L

        private fun at(zone: ZoneId, y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
            ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()

        private fun jst(mo: Int, d: Int, h: Int, mi: Int, y: Int = 2026): Long = at(TOKYO, y, mo, d, h, mi)

        private fun local(epochMs: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(epochMs).atZone(zone)
    }

    private fun sequentialIds(): () -> String {
        var seq = 0
        return { "%04d".format(++seq) }
    }

    @Test
    fun fakeClockBaselineIsSaturdayNightInTokyo() {
        val z = local(SAT_2300_JST, TOKYO)
        assertEquals(DayOfWeek.SATURDAY, z.dayOfWeek)
        assertEquals(23, z.hour)
        assertEquals(jst(12, 19, 23, 0), SAT_2300_JST)
    }

    @Test
    fun oneShotAlarmTodayVsTomorrowRolloverAndConfirmText() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())

        val later = engine.setAlarm(23, 30)
        assertTrue(later.ok)
        assertEquals("alm_0001", later.alarm!!.id)
        assertEquals(jst(12, 19, 23, 30), later.alarm!!.nextTriggerEpochMs)
        assertEquals("今日 23:30 にアラームをセットしました", later.confirmJa)

        val morning = engine.setAlarm(7, 0, "起床")
        assertTrue(morning.ok)
        assertEquals(jst(12, 20, 7, 0), morning.alarm!!.nextTriggerEpochMs)
        assertEquals("明日 07:00 にアラーム「起床」をセットしました", morning.confirmJa)

        // Exactly "now" is not strictly in the future -> tomorrow.
        val exactlyNow = engine.setAlarm(23, 0)
        assertEquals(jst(12, 20, 23, 0), exactlyNow.alarm!!.nextTriggerEpochMs)
        assertEquals("明日 23:00 にアラームをセットしました", exactlyNow.confirmJa)

        // Snapshot ordered by next trigger; nextAlarm is the earliest enabled.
        val snap = engine.snapshot()
        assertEquals(listOf("23:30", "07:00", "23:00"), snap.alarms.map { it.timeText })
        assertEquals("23:30", snap.nextAlarm?.timeText)
        assertEquals(jst(12, 19, 23, 30), engine.nextAlarmEpochMs())
    }

    @Test
    fun repeatingAlarmsPickEarliestMatchingDay() {
        val now = SAT_2300_JST
        fun next(h: Int, m: Int, days: Set<DayOfWeek>) =
            AlarmEntry.computeNextTriggerEpochMs(h, m, days, now, TOKYO)

        val all = DayOfWeek.entries.toSet()
        assertEquals(jst(12, 20, 7, 0), next(7, 0, all)) // daily -> Sun
        assertEquals(jst(12, 21, 7, 0), next(7, 0, AlarmEntry.WEEKDAYS)) // weekdays -> Mon
        assertEquals(jst(12, 20, 7, 0), next(7, 0, AlarmEntry.WEEKENDS)) // weekends -> Sun
        val mwf = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
        assertEquals(jst(12, 21, 6, 30), next(6, 30, mwf))
        assertEquals(jst(12, 19, 23, 30), next(23, 30, setOf(DayOfWeek.SATURDAY))) // later today
        assertEquals(jst(12, 26, 22, 0), next(22, 0, setOf(DayOfWeek.SATURDAY))) // passed today -> next week
        assertEquals(jst(12, 26, 23, 0), next(23, 0, setOf(DayOfWeek.SATURDAY))) // exactly now -> next week

        val engine = AlertEngine(InMemoryAlertStore(), FakeClock(), sequentialIds())
        assertEquals("毎日 07:00 にアラーム「起床」をセットしました", engine.setAlarm(7, 0, "起床", all).confirmJa)
        assertEquals("平日 06:30 にアラームをセットしました", engine.setAlarm(6, 30, "", AlarmEntry.WEEKDAYS).confirmJa)
        assertEquals("月・水・金 06:00 にアラームをセットしました", engine.setAlarm(6, 0, "", mwf).confirmJa)
    }

    @Test
    fun repeatSummaryCodeAndParsing() {
        fun entry(days: Set<DayOfWeek>) = AlarmEntry(
            id = "alm_x", label = "", hour = 7, minute = 5, repeatDays = days,
            createdAtEpochMs = 0L, nextTriggerEpochMs = 1L,
        )
        assertEquals("07:05", entry(emptySet()).timeText)
        assertEquals("アラーム", entry(emptySet()).displayLabel)
        assertEquals("1回のみ" to "none", entry(emptySet()).let { it.repeatSummaryJa() to it.repeatCode() })
        assertEquals("毎日" to "daily", entry(DayOfWeek.entries.toSet()).let { it.repeatSummaryJa() to it.repeatCode() })
        assertEquals("平日" to "weekdays", entry(AlarmEntry.WEEKDAYS).let { it.repeatSummaryJa() to it.repeatCode() })
        assertEquals("週末" to "weekends", entry(AlarmEntry.WEEKENDS).let { it.repeatSummaryJa() to it.repeatCode() })
        val custom = entry(setOf(DayOfWeek.FRIDAY, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY))
        assertEquals("月・水・金", custom.repeatSummaryJa())
        assertEquals("mon,wed,fri", custom.repeatCode())
        assertEquals("月・土・日", entry(setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.SATURDAY)).repeatSummaryJa())

        assertEquals(emptySet<DayOfWeek>(), AlarmEntry.parseRepeatCode("none"))
        assertEquals(DayOfWeek.entries.toSet(), AlarmEntry.parseRepeatCode("DAILY"))
        assertEquals(AlarmEntry.WEEKDAYS, AlarmEntry.parseRepeatCode(" weekdays "))
        assertEquals(AlarmEntry.WEEKENDS, AlarmEntry.parseRepeatCode("weekends"))
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), AlarmEntry.parseRepeatCode("Mon, WED"))
        assertNull(AlarmEntry.parseRepeatCode("monday"))
        assertNull(AlarmEntry.parseRepeatCode("mon,xyz"))
        assertNull(AlarmEntry.parseRepeatCode("mon,,wed"))
        assertNull(AlarmEntry.parseRepeatCode("everyday"))

        // JSON round trip + rejection of corrupted repeat tokens.
        val roundTrip = AlarmEntry.fromJson(custom.toJson())
        assertEquals(custom, roundTrip)
        val bad = custom.toJson().put("repeat_days", org.json.JSONArray().put("mon").put("funday"))
        assertNull(AlarmEntry.fromJson(bad))
        assertNull(AlarmEntry.fromJson(custom.toJson().put("hour", 24)))
    }

    @Test
    fun dstGapsAndOverlapsResolveToLocalWallClock() {
        // America/New_York springs forward 2027-03-14 02:00 -> 03:00.
        val satNoon = at(NEW_YORK, 2027, 3, 13, 12, 0)
        val daily = DayOfWeek.entries.toSet()

        val seven = AlarmEntry.computeNextTriggerEpochMs(7, 0, daily, satNoon, NEW_YORK)
        assertEquals(7, local(seven, NEW_YORK).hour)
        assertEquals(14, local(seven, NEW_YORK).dayOfMonth)
        val sevenMon = AlarmEntry.computeNextTriggerEpochMs(7, 0, daily, seven, NEW_YORK)
        assertEquals(7, local(sevenMon, NEW_YORK).hour)
        assertEquals(15, local(sevenMon, NEW_YORK).dayOfMonth)
        // Sat 07:00 EST -> Sun 07:00 EDT is only 23h apart; Sun -> Mon is 24h: wall clock is kept.
        assertEquals(24 * 3_600_000L, sevenMon - seven)

        // 02:30 does not exist on the transition day; java.time shifts it forward to 03:30 EDT.
        val gap = AlarmEntry.computeNextTriggerEpochMs(2, 30, daily, satNoon, NEW_YORK)
        assertEquals(ZonedDateTime.of(2027, 3, 14, 3, 30, 0, 0, NEW_YORK).toInstant().toEpochMilli(), gap)
        assertTrue(gap > satNoon)

        // Fall back 2027-11-07: 01:30 occurs twice; the earlier (EDT) instant is chosen, once.
        val fallSat = at(NEW_YORK, 2027, 11, 6, 12, 0)
        val overlap = AlarmEntry.computeNextTriggerEpochMs(1, 30, daily, fallSat, NEW_YORK)
        assertEquals(ZonedDateTime.of(2027, 11, 7, 1, 30, 0, 0, NEW_YORK).withEarlierOffsetAtOverlap().toInstant().toEpochMilli(), overlap)
        val afterOverlap = AlarmEntry.computeNextTriggerEpochMs(1, 30, daily, overlap, NEW_YORK)
        assertEquals(8, local(afterOverlap, NEW_YORK).dayOfMonth)
    }

    @Test
    fun firingRepeatingAlarmAdvancesScheduleAndDismissDoesNotCancelRepeats() {
        val clock = FakeClock()
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, clock, sequentialIds())
        val set = engine.setAlarm(7, 0, "起床", DayOfWeek.entries.toSet())
        val alarmId = set.alarm!!.id

        clock.advanceTo(jst(12, 20, 6, 59))
        assertTrue(engine.tick().isEmpty())
        assertEquals(60_000L, engine.nextWakeupDelayMs())

        clock.advanceTo(jst(12, 20, 7, 0))
        val fired = engine.tick()
        assertEquals(1, fired.size)
        val occ = fired.first()
        assertEquals(AlertKind.ALARM, occ.kind)
        assertEquals(alarmId, occ.sourceId)
        assertEquals("起床", occ.title)
        assertEquals("07:00 のアラーム（毎日）", occ.body)
        assertTrue(occ.ringing)
        assertEquals(AlertEngine.DEFAULT_ALARM_SNOOZE_MIN, occ.snoozeMinutesDefault)
        assertEquals(occ, engine.snapshot().primaryAlert)

        // Schedule stays and advances to the next occurrence (persisted too).
        assertEquals(1, engine.listAlarms().size)
        assertEquals(jst(12, 21, 7, 0), engine.listAlarms().first().nextTriggerEpochMs)
        assertEquals(jst(12, 21, 7, 0), store.loadAlarms().first().nextTriggerEpochMs)

        // Dismissing the occurrence does not touch the schedule.
        assertEquals(1, engine.dismiss(occ.occurrenceId).size)
        assertEquals(1, engine.listAlarms().size)
        assertEquals(alarmId, engine.listAlarms().first().id)
        assertTrue(engine.tick().isEmpty())

        clock.advanceTo(jst(12, 21, 7, 0))
        val again = engine.tick()
        assertEquals(1, again.size)
        assertNotEquals(occ.occurrenceId, again.first().occurrenceId)
        assertEquals(jst(12, 22, 7, 0), engine.listAlarms().first().nextTriggerEpochMs)
    }

    @Test
    fun firingOneShotAlarmRemovesItFromPendingList() {
        val clock = FakeClock()
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, clock, sequentialIds())
        engine.setAlarm(23, 30, "寝る準備")

        clock.advanceMs(30 * 60_000L)
        val fired = engine.tick()
        assertEquals(1, fired.size)
        assertEquals("23:30 のアラーム（1回のみ）", fired.first().body)
        assertTrue(engine.listAlarms().isEmpty())
        assertTrue(store.loadAlarms().isEmpty())
        assertNull(engine.nextAlarmEpochMs())
        assertTrue(engine.snapshot().hasRingingAlert)
    }

    @Test
    fun snoozingAlarmCreatesAlarmKindFollowUpThatRingsBackAsAlarm() {
        val clock = FakeClock()
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, clock, sequentialIds())
        engine.setAlarm(23, 5, "起床")
        clock.advanceMs(5 * 60_000L)
        val occ = engine.tick().single()

        val snoozed = engine.snooze() // default minutes from the occurrence (9)
        assertTrue(snoozed.ok)
        assertEquals(occ, snoozed.snoozedAlert)
        assertEquals(AlertKind.ALARM, snoozed.timer!!.alertKind)
        assertEquals(9 * 60, snoozed.timer!!.durationSec)
        assertEquals("「起床」を9分後に再通知します", snoozed.confirmJa)
        assertEquals(AlertKind.ALARM, store.loadTimers().single().alertKind)
        assertFalse(engine.snapshot().hasRingingAlert)

        clock.advanceMs(9 * 60_000L)
        val back = engine.tick().single()
        assertEquals(AlertKind.ALARM, back.kind)
        assertEquals("起床", back.title)
        assertEquals(AlertEngine.DEFAULT_ALARM_SNOOZE_MIN, back.snoozeMinutesDefault)

        // Plain timers keep TIMER kind and the 1-minute default.
        engine.dismiss()
        engine.startTimer(10, "パスタ")
        clock.advanceMs(10_000L)
        val timerOcc = engine.tick().single()
        assertEquals(AlertKind.TIMER, timerOcc.kind)
        val timerSnooze = engine.snooze()
        assertEquals(AlertKind.TIMER, timerSnooze.timer!!.alertKind)
        assertEquals(60, timerSnooze.timer!!.durationSec)
    }

    @Test
    fun snoozedAlarmKindSurvivesProcessRestartViaFileStore() {
        val dir = Files.createTempDirectory("echomuse-alarm-snooze").toFile()
        try {
            val clock = FakeClock(currentBootId = "boot-same")
            val engine1 = AlertEngine(FileAlertStore(dir), clock, sequentialIds())
            engine1.setAlarm(23, 1, "起床")
            clock.advanceMs(60_000L)
            engine1.tick()
            assertTrue(engine1.snooze().ok)

            clock.advanceMs(9 * 60_000L)
            val engine2 = AlertEngine(FileAlertStore(dir), clock, sequentialIds())
            val fired = engine2.restoreFromStore()
            assertEquals(1, fired.size)
            assertEquals(AlertKind.ALARM, fired.first().kind)
            assertEquals(9, fired.first().snoozeMinutesDefault)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ringingAlarmIsPrimaryOverRingingTimer() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        engine.setAlarm(23, 1, "起床")
        engine.startTimer(120, "お湯")
        clock.advanceMs(60_000L)
        assertEquals(AlertKind.ALARM, engine.tick().single().kind)
        clock.advanceMs(60_000L)
        assertEquals(AlertKind.TIMER, engine.tick().single().kind)

        // Timer is newest, but the ringing alarm stays primary.
        val snap = engine.snapshot()
        assertEquals(AlertKind.TIMER, snap.activeAlerts.first().kind)
        assertEquals(AlertKind.ALARM, snap.primaryAlert?.kind)
        // snooze() without an id targets the same primary alert.
        assertEquals(AlertKind.ALARM, engine.snooze().snoozedAlert?.kind)
        assertEquals(AlertKind.TIMER, engine.snapshot().primaryAlert?.kind)
    }

    @Test
    fun nextWakeupDelayCombinesMonotonicTimersAndWallClockAlarms() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        assertNull(engine.nextWakeupDelayMs())
        engine.startTimer(600)
        assertEquals(600_000L, engine.nextWakeupDelayMs())
        engine.setAlarm(23, 5)
        assertEquals(300_000L, engine.nextWakeupDelayMs())
        assertEquals(600_000L, engine.nextTriggerDelayMs())
        assertEquals(jst(12, 19, 23, 5), engine.nextAlarmEpochMs())
    }

    @Test
    fun rebootRestoreFiresRecentDiscardsStaleAndAdvancesRepeats() {
        val dir = Files.createTempDirectory("echomuse-alarm-reboot").toFile()
        try {
            val clock1 = FakeClock(currentBootId = "boot-1")
            val engine1 = AlertEngine(FileAlertStore(dir), clock1, sequentialIds())
            engine1.setAlarm(23, 5, "古い単発") // 25 min overdue -> discarded
            engine1.setAlarm(23, 20, "直前の単発") // 10 min overdue -> fires, removed
            engine1.setAlarm(23, 10, "毎日の古い", DayOfWeek.entries.toSet()) // 20 min overdue -> no ring, advances
            engine1.setAlarm(23, 25, "土曜の直前", setOf(DayOfWeek.SATURDAY)) // 5 min overdue -> fires, advances
            engine1.setAlarm(7, 0, "明日の朝") // future -> untouched

            val clock2 = FakeClock(nowEpochMs = jst(12, 19, 23, 30), nowElapsedMs = 4_000L, currentBootId = "boot-2")
            val engine2 = AlertEngine(FileAlertStore(dir), clock2, sequentialIds())
            val fired = engine2.restoreFromStore()

            assertEquals(setOf("直前の単発", "土曜の直前"), fired.map { it.title }.toSet())
            assertTrue(fired.all { it.kind == AlertKind.ALARM && it.ringing })

            val byLabel = engine2.listAlarms().associateBy { it.label }
            assertEquals(setOf("毎日の古い", "土曜の直前", "明日の朝"), byLabel.keys)
            assertEquals(jst(12, 20, 23, 10), byLabel.getValue("毎日の古い").nextTriggerEpochMs)
            assertEquals(jst(12, 26, 23, 25), byLabel.getValue("土曜の直前").nextTriggerEpochMs)
            assertEquals(jst(12, 20, 7, 0), byLabel.getValue("明日の朝").nextTriggerEpochMs)
            engine2.listAlarms().forEach { assertTrue(it.nextTriggerEpochMs > clock2.nowEpochMs) }

            // Advanced schedule was persisted, so a further restart does not re-ring anything.
            val engine3 = AlertEngine(FileAlertStore(dir), clock2, sequentialIds())
            assertTrue(engine3.restoreFromStore().isEmpty())
            assertEquals(3, engine3.listAlarms().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun persistenceFailureRollsBackSetCancelAndNeverDropsFiringAlarm() {
        val clock = FakeClock()
        val store = FlakyStore()
        val engine = AlertEngine(store, clock, sequentialIds())
        assertTrue(engine.setAlarm(23, 10, "起床").ok)

        store.failSaves = true
        val failedSet = engine.setAlarm(6, 0, "失敗するはず")
        assertFalse(failedSet.ok)
        assertEquals(1, engine.listAlarms().size)
        val failedCancel = engine.cancelAlarm(label = "起床")
        assertFalse(failedCancel.ok)
        assertEquals(1, engine.listAlarms().size)

        clock.advanceMs(10 * 60_000L)
        val fired = engine.tick()
        assertEquals(1, fired.size)
        assertTrue(engine.snapshot().hasRingingAlert)
        assertTrue(engine.listAlarms().isEmpty())
        // Disk still has the stale alarm until the dirty retry succeeds.
        assertEquals(1, store.loadAlarms().size)

        store.failSaves = false
        engine.tick()
        assertTrue(store.loadAlarms().isEmpty())
    }

    @Test
    fun cancelAlarmMatchingIsStrictAboutAmbiguity() {
        val clock = FakeClock()
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, clock, sequentialIds())
        assertTrue(engine.cancelAlarm().ok) // nothing set: idempotent

        val a = engine.setAlarm(7, 0, "起床1").alarm!!
        engine.setAlarm(7, 0, "起床2", AlarmEntry.WEEKDAYS)
        engine.setAlarm(6, 30, "ゴミ出し")

        val noArgs = engine.cancelAlarm()
        assertFalse(noArgs.ok)
        assertEquals(3, noArgs.ambiguousMatches.size)

        val byTime = engine.cancelAlarm(hour = 7, minute = 0)
        assertFalse(byTime.ok)
        assertEquals(2, byTime.ambiguousMatches.size)

        val byLabelSubstring = engine.cancelAlarm(label = "起床")
        assertFalse(byLabelSubstring.ok)
        assertEquals(2, byLabelSubstring.ambiguousMatches.size)
        assertEquals(3, engine.listAlarms().size)

        assertFalse(engine.cancelAlarm(hour = 7).ok) // hour without minute
        assertFalse(engine.cancelAlarm(id = "alm_missing").ok)

        val timeAndLabel = engine.cancelAlarm(hour = 7, minute = 0, label = "起床2")
        assertTrue(timeAndLabel.ok)
        assertEquals("07:00のアラーム「起床2」（平日）を解除しました", timeAndLabel.confirmJa)

        val byId = engine.cancelAlarm(id = a.id)
        assertTrue(byId.ok)
        assertEquals(listOf("ゴミ出し"), engine.listAlarms().map { it.label })

        engine.setAlarm(5, 0)
        val all = engine.cancelAlarm(cancelAll = true)
        assertTrue(all.ok)
        assertEquals(2, all.cancelled.size)
        assertEquals("セット中のアラーム2件をすべて解除しました", all.confirmJa)
        assertTrue(engine.listAlarms().isEmpty())
        assertTrue(store.loadAlarms().isEmpty())
    }

    @Test
    fun setAlarmValidatesRangeAndMaximum() {
        val engine = AlertEngine(InMemoryAlertStore(), FakeClock(), sequentialIds())
        assertFalse(engine.setAlarm(24, 0).ok)
        assertFalse(engine.setAlarm(-1, 0).ok)
        assertFalse(engine.setAlarm(7, 60).ok)
        repeat(AlertEngine.MAX_ALARMS) { i -> assertTrue(engine.setAlarm(i % 24, i).ok) }
        assertFalse(engine.setAlarm(8, 0).ok)
        assertEquals(AlertEngine.MAX_ALARMS, engine.listAlarms().size)
    }

    @Test
    fun timezoneChangeReanchorsFutureAlarmsWithoutFiring() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        engine.setAlarm(7, 0, "起床", DayOfWeek.entries.toSet())
        assertEquals(jst(12, 20, 7, 0), engine.nextAlarmEpochMs())

        // Same instant, but the device moves to UTC (Sat 14:00 UTC).
        clock.zone = ZoneId.of("UTC")
        assertTrue(engine.recalculateAlarmsForClockChange())
        assertEquals(at(ZoneId.of("UTC"), 2026, 12, 20, 7, 0), engine.nextAlarmEpochMs())
        assertTrue(engine.tick().isEmpty())
        assertFalse(engine.recalculateAlarmsForClockChange()) // idempotent
    }

    @Test
    fun clockSetBackwardAfterRingingDoesNotRingSameOccurrenceTwice() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        engine.setAlarm(7, 0, "起床", DayOfWeek.entries.toSet())
        clock.advanceTo(jst(12, 20, 7, 0))
        assertEquals(1, engine.tick().size)
        engine.dismiss()

        // User/NTP sets the wall clock back 30 seconds.
        clock.nowEpochMs -= 30_000L
        engine.recalculateAlarmsForClockChange()
        assertEquals(jst(12, 21, 7, 0), engine.nextAlarmEpochMs())
        clock.advanceMs(30_000L)
        assertTrue(engine.tick().isEmpty())
    }

    @Test
    fun largeForwardClockJumpSkipsStaleOccurrenceButKeepsRepeats() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        engine.setAlarm(7, 0, "起床", DayOfWeek.entries.toSet())
        engine.setAlarm(7, 30, "単発")

        clock.nowEpochMs = jst(12, 20, 9, 0) // wall clock jumps 10 hours forward
        engine.recalculateAlarmsForClockChange()
        assertTrue(engine.tick().isEmpty())
        assertEquals(listOf("起床"), engine.listAlarms().map { it.label })
        assertEquals(jst(12, 21, 7, 0), engine.nextAlarmEpochMs())

        // A small forward jump within the grace window still rings.
        engine.setAlarm(9, 5, "ギリギリ")
        clock.nowEpochMs = jst(12, 20, 9, 10)
        assertEquals("ギリギリ", engine.tick().single().title)
    }

    @Test
    fun clearAllWipesAlarmsOnUnpair() {
        val store = InMemoryAlertStore()
        val engine = AlertEngine(store, FakeClock(), sequentialIds())
        engine.setAlarm(7, 0, "秘密のアラーム", AlarmEntry.WEEKDAYS)
        engine.postAlarmPreview()
        engine.clearAll()
        assertTrue(engine.listAlarms().isEmpty())
        assertNull(engine.snapshot().nextAlarm)
        assertTrue(engine.snapshot().activeAlerts.isEmpty())
        assertTrue(store.loadAlarms().isEmpty())
    }

    @Test
    fun legacyV2AlertsFileLoadsWithoutAlarmsAndUpgradesToV3() {
        val dir = Files.createTempDirectory("echomuse-alarm-legacy").toFile()
        try {
            val clock = FakeClock(currentBootId = "boot-legacy")
            val legacy = """
                {"version":2,"timers":[{"id":"tmr_old","label":"レガシー","duration_sec":300,
                "created_at_epoch_ms":${clock.nowEpochMs},"trigger_at_epoch_ms":${clock.nowEpochMs + 300_000L},
                "trigger_at_elapsed_ms":${clock.nowElapsedMs + 300_000L},"boot_id":"boot-legacy"}]}
            """.trimIndent()
            File(dir, "alerts.json").writeText(legacy)

            val store = FileAlertStore(dir)
            val loaded = store.load()
            assertEquals(AlertKind.TIMER, loaded.timers.single().alertKind)
            assertTrue(loaded.alarms.isEmpty())

            val engine = AlertEngine(store, clock, sequentialIds())
            assertTrue(engine.restoreFromStore().isEmpty())
            assertEquals("レガシー", engine.listTimers().single().entry.label)
            assertTrue(engine.setAlarm(7, 0, "起床").ok)

            val root = JSONObject(File(dir, "alerts.json").readText())
            assertEquals(3, root.getInt("version"))
            assertEquals(1, root.getJSONArray("alarms").length())
            assertEquals("TIMER", root.getJSONArray("timers").getJSONObject(0).getString("alert_kind"))
            assertEquals(1, FileAlertStore(dir).loadAlarms().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun alarmCommandsParseStrictlyAndReportMatches() {
        val clock = FakeClock()
        val engine = AlertEngine(InMemoryAlertStore(), clock, sequentialIds())
        var changes = 0
        val handler = AlertCommandHandler(engine = engine, clock = clock, onStateChanged = { changes += 1 })

        for (name in listOf("alarm.set", "alarm.list", "alarm.cancel")) {
            assertTrue(AlertCommandHandler.handles(name))
        }

        fun set(params: JSONObject) = handler.execute("alarm.set", params)
        fun refusal(name: String, params: JSONObject) =
            assertThrows(CommandFailure::class.java) { handler.execute(name, params) }
        for (bad in listOf("25:00", "24:00", "7:5", "07:60", "0700", "07:00:00", "", "７:00")) {
            assertEquals("time '$bad'", "invalid_params", refusal("alarm.set", JSONObject().put("time", bad)).code)
        }
        for (bad in listOf(
            JSONObject().put("time", 700),
            JSONObject(),
            JSONObject().put("time", "07:00").put("repeat", "monday"),
            JSONObject().put("time", "07:00").put("repeat", "mon,xyz"),
            JSONObject().put("time", "07:00").put("repeat", 5),
        )) {
            assertEquals("$bad", "invalid_params", refusal("alarm.set", bad).code)
        }
        assertEquals(0, changes)
        assertTrue(engine.listAlarms().isEmpty())

        val payload = set(JSONObject().put("time", "7:05").put("label", "起床").put("repeat", "WEEKDAYS"))
        assertEquals("07:05", payload.getString("time"))
        assertEquals("weekdays", payload.getString("repeat"))
        assertEquals("平日", payload.getString("repeat_ja"))
        assertEquals("平日 07:05 にアラーム「起床」をセットしました", payload.getString("confirm_ja"))
        assertTrue(payload.getString("next_trigger_iso").startsWith("2026-12-21T07:05"))
        assertEquals(1, changes)

        val custom = set(JSONObject().put("time", "07:05").put("label", "ゴミ出し").put("repeat", "Mon,Wed,fri"))
        assertEquals("mon,wed,fri", custom.getString("repeat"))
        set(JSONObject().put("time", "23:30"))

        val list = handler.execute("alarm.list", JSONObject())
        assertEquals(3, list.getInt("count"))
        assertTrue(list.getString("confirm_ja").startsWith("セット中のアラームは3件です。"))

        // Ambiguous time match returns matches and cancels nothing.
        val ambig = refusal("alarm.cancel", JSONObject().put("time", "07:05"))
        assertEquals("ambiguous", ambig.code)
        assertEquals(2, ambig.payload!!.getJSONArray("matches").length())
        assertEquals(3, engine.listAlarms().size)

        assertEquals("invalid_params", refusal("alarm.cancel", JSONObject().put("time", "25:00")).code)
        assertEquals("invalid_params", refusal("alarm.cancel", JSONObject().put("all", "yes")).code)
        assertEquals("ambiguous", refusal("alarm.cancel", JSONObject()).code)
        assertEquals("not_found", refusal("alarm.cancel", JSONObject().put("id", "alm_missing")).code)

        val narrowed = handler.execute("alarm.cancel", JSONObject().put("time", "07:05").put("label", "ゴミ出し"))
        assertEquals(1, narrowed.getInt("cancelled_count"))

        val all = handler.execute("alarm.cancel", JSONObject().put("all", true))
        assertEquals(2, all.getInt("cancelled_count"))
        assertTrue(engine.listAlarms().isEmpty())

        val empty = handler.execute("alarm.list", JSONObject())
        assertEquals("セット中のアラームはありません", empty.getString("confirm_ja"))
    }

    @Test
    fun alarmPreviewRingsAsAlarmWithoutTouchingSchedules() {
        val engine = AlertEngine(InMemoryAlertStore(), FakeClock(), sequentialIds())
        val preview = engine.postAlarmPreview("起床")
        assertEquals(AlertKind.ALARM, preview.kind)
        assertTrue(preview.ringing)
        assertEquals("23:00 のアラーム（平日）", preview.body)
        assertTrue(engine.listAlarms().isEmpty())
        assertNotNull(engine.snapshot().primaryAlert)
    }
}

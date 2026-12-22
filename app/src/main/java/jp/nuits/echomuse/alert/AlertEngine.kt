package jp.nuits.echomuse.alert

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

interface AlertClock {
    fun epochMs(): Long
    fun elapsedMs(): Long
    fun zoneId(): ZoneId
    fun bootId(): String
}

/** Why the engine refused, as told to Muse. The accompanying `error` text explains it. */
enum class AlertErrorCode(val wire: String) {
    INVALID_PARAMS("invalid_params"),
    LIMIT_REACHED("limit_reached"),
    NOT_FOUND("not_found"),
    AMBIGUOUS("ambiguous"),
    FAILED("failed"),
}

data class TimerView(
    val entry: TimerEntry,
    val remainingSec: Int,
)

data class TimerStartResult(
    val ok: Boolean,
    val timer: TimerEntry? = null,
    val confirmJa: String = "",
    val error: String? = null,
    val errorCode: AlertErrorCode? = null,
)

data class TimerCancelResult(
    val ok: Boolean,
    val cancelled: List<TimerEntry> = emptyList(),
    val ambiguousMatches: List<TimerEntry> = emptyList(),
    val confirmJa: String = "",
    val error: String? = null,
    val errorCode: AlertErrorCode? = null,
)

data class AlarmSetResult(
    val ok: Boolean,
    val alarm: AlarmEntry? = null,
    val confirmJa: String = "",
    val error: String? = null,
    val errorCode: AlertErrorCode? = null,
)

data class AlarmCancelResult(
    val ok: Boolean,
    val cancelled: List<AlarmEntry> = emptyList(),
    val ambiguousMatches: List<AlarmEntry> = emptyList(),
    val confirmJa: String = "",
    val error: String? = null,
    val errorCode: AlertErrorCode? = null,
)

data class SnoozeResult(
    val ok: Boolean,
    val snoozedAlert: ActiveAlert? = null,
    val timer: TimerEntry? = null,
    val confirmJa: String = "",
    val error: String? = null,
    val errorCode: AlertErrorCode? = null,
)

/**
 * Pure-Kotlin state machine for local timers, wall-clock alarms, and Muse-pushed reminder
 * notifications (`alert.notify`). Timer ordering and countdown calculations use the monotonic
 * clock (`triggerAtElapsedMs`) within a boot, while persisting both boot-id + monotonic deadline
 * (for same-boot process restarts) and wall-clock deadline (for actual device reboots).
 *
 * Alarms are anchored to local wall-clock time (`hour:minute` in [AlertClock.zoneId]). An alarm
 * *schedule* ([AlarmEntry]) is separate from each ringing *occurrence* ([ActiveAlert]):
 * dismissing an occurrence never cancels future repeats.
 */
class AlertEngine(
    private val store: AlertPersistence,
    private val clock: AlertClock,
    private val idGenerator: () -> String = { UUID.randomUUID().toString().replace("-", "").take(8) },
) {
    companion object {
        const val MIN_TIMER_SECONDS = 1
        const val MAX_TIMER_SECONDS = 86_400
        const val MAX_ACTIVE_TIMERS = 12
        const val MAX_ACTIVE_ALERTS = 24
        const val STALE_AFTER_REBOOT_GRACE_MS = 15 * 60_000L
        const val DEFAULT_REMINDER_SNOOZE_MIN = 5
        const val DEFAULT_TIMER_SNOOZE_MIN = 1
        const val MIN_SNOOZE_MIN = 1
        const val MAX_SNOOZE_MIN = 120
        const val MAX_ALARMS = 16
        const val DEFAULT_ALARM_SNOOZE_MIN = 9

        private val MONTH_DAY_JA = DateTimeFormatter.ofPattern("M月d日")
        private val ALARM_ORDER: Comparator<AlarmEntry> =
            compareByDescending<AlarmEntry> { it.enabled }.thenBy { it.nextTriggerEpochMs }
    }

    private val lock = Any()
    private val timers = mutableListOf<TimerEntry>()
    private val alarms = mutableListOf<AlarmEntry>()
    private val activeAlerts = mutableListOf<ActiveAlert>()
    private var persistenceDirty: Boolean = false

    /**
     * In-memory record of the trigger instant each alarm last rang for, so a backwards wall-clock
     * adjustment right after ringing cannot make [recalculateAlarmsForClockChange] re-schedule
     * (and re-ring) the very same occurrence.
     */
    private val lastFiredTriggerByAlarmId = mutableMapOf<String, Long>()

    /**
     * Restores persisted timers on service start / process restart / device reboot.
     * - Same boot (`record.bootId == clock.bootId()` and `triggerAtElapsedMs != null`):
     *   restores directly from the monotonic deadline so NTP jumps cannot drop active timers (H2).
     * - Different boot (actual reboot): re-anchors from `triggerAtEpochMs`, firing timers
     *   within [STALE_AFTER_REBOOT_GRACE_MS] and discarding older stale ones.
     * - Alarms due while the process/device was down ring now if overdue by at most
     *   [STALE_AFTER_REBOOT_GRACE_MS]; repeating alarms always advance to their next future
     *   occurrence and stale one-shot alarms are discarded.
     */
    fun restoreFromStore(): List<ActiveAlert> = synchronized(lock) {
        val nowEpoch = clock.epochMs()
        val nowElapsed = clock.elapsedMs()
        val currentBootId = clock.bootId()
        val loadedState = try {
            store.load()
        } catch (_: Exception) {
            PersistedAlertState()
        }
        val loaded = loadedState.timers
        val restored = mutableListOf<TimerEntry>()
        val fired = mutableListOf<ActiveAlert>()
        var dirty = false

        for (rec in loaded) {
            val sameBoot = currentBootId.isNotEmpty() &&
                rec.bootId == currentBootId &&
                rec.triggerAtElapsedMs != null
            val deltaMs = if (sameBoot) {
                rec.triggerAtElapsedMs!! - nowElapsed
            } else {
                rec.triggerAtEpochMs - nowEpoch
            }
            val anchoredElapsed = if (sameBoot) {
                rec.triggerAtElapsedMs!!
            } else {
                nowElapsed + deltaMs
            }
            val entry = TimerEntry(
                id = rec.id,
                label = rec.label,
                durationSec = rec.durationSec,
                createdAtEpochMs = rec.createdAtEpochMs,
                triggerAtEpochMs = if (sameBoot) nowEpoch + deltaMs.coerceAtLeast(0L) else rec.triggerAtEpochMs,
                triggerAtElapsedMs = anchoredElapsed,
                bootId = currentBootId,
                alertKind = rec.alertKind,
            )
            if (deltaMs > 0L) {
                restored.add(entry)
                if (!sameBoot && currentBootId.isNotEmpty()) {
                    dirty = true
                }
            } else {
                dirty = true
                val overdueMs = -deltaMs
                if (overdueMs <= STALE_AFTER_REBOOT_GRACE_MS) {
                    val alert = createTimerAlert(entry, nowEpoch, nowElapsed)
                    prependAlertLocked(alert)
                    fired.add(alert)
                }
            }
        }

        timers.clear()
        timers.addAll(restored.sortedBy { it.triggerAtElapsedMs })

        alarms.clear()
        alarms.addAll(loadedState.alarms.distinctBy { it.id }.sortedWith(ALARM_ORDER))
        lastFiredTriggerByAlarmId.clear()
        val (firedAlarms, alarmsChanged) = processDueAlarmsLocked(nowEpoch, nowElapsed)
        fired.addAll(firedAlarms)
        if (alarmsChanged) dirty = true

        if (dirty) {
            persistBestEffortLocked()
        }
        fired
    }

    fun startTimer(seconds: Int, rawLabel: String = ""): TimerStartResult = synchronized(lock) {
        if (seconds < MIN_TIMER_SECONDS || seconds > MAX_TIMER_SECONDS) {
            return TimerStartResult(
                ok = false,
                error = "seconds must be between $MIN_TIMER_SECONDS and $MAX_TIMER_SECONDS",
                errorCode = AlertErrorCode.INVALID_PARAMS,
            )
        }
        if (timers.size >= MAX_ACTIVE_TIMERS) {
            return TimerStartResult(
                ok = false,
                error = "maximum of $MAX_ACTIVE_TIMERS active timers reached",
                errorCode = AlertErrorCode.LIMIT_REACHED,
            )
        }
        val label = AlertFormatters.sanitizeLabel(rawLabel)
        val nowEpoch = clock.epochMs()
        val nowElapsed = clock.elapsedMs()
        val deltaMs = seconds * 1000L
        val entry = TimerEntry(
            id = "tmr_${idGenerator()}",
            label = label,
            durationSec = seconds,
            createdAtEpochMs = nowEpoch,
            triggerAtEpochMs = nowEpoch + deltaMs,
            triggerAtElapsedMs = nowElapsed + deltaMs,
            bootId = clock.bootId(),
        )
        val candidate = (timers + entry).sortedBy { it.triggerAtElapsedMs }
        if (!persistStrictLocked(candidate, alarms)) {
            return TimerStartResult(
                ok = false,
                error = "failed to persist timer to storage",
                errorCode = AlertErrorCode.FAILED,
            )
        }
        timers.clear()
        timers.addAll(candidate)

        val durJa = AlertFormatters.formatDurationJa(seconds)
        val confirm = if (label.isNotEmpty()) {
            "${durJa}のタイマー「${label}」を開始しました"
        } else {
            "${durJa}のタイマーを開始しました"
        }
        TimerStartResult(ok = true, timer = entry, confirmJa = confirm)
    }

    fun listTimers(): List<TimerView> = synchronized(lock) {
        val nowElapsed = clock.elapsedMs()
        timers.map { t ->
            val remMs = t.remainingMs(nowElapsed)
            TimerView(
                entry = t,
                remainingSec = ((remMs + 999L) / 1000L).toInt(),
            )
        }
    }

    fun cancelTimer(
        id: String? = null,
        label: String? = null,
        cancelAll: Boolean = false,
    ): TimerCancelResult = synchronized(lock) {
        if (timers.isEmpty()) {
            return TimerCancelResult(
                ok = true,
                cancelled = emptyList(),
                confirmJa = "稼働中のタイマーはありません",
            )
        }
        val cleanId = id?.trim().orEmpty()
        val cleanLabel = label?.trim().orEmpty()

        val targets: List<TimerEntry> = when {
            cancelAll -> timers.toList()
            cleanId.isNotEmpty() -> timers.filter { it.id == cleanId }
            cleanLabel.isNotEmpty() -> {
                val exact = timers.filter { it.label.equals(cleanLabel, ignoreCase = true) }
                val matched = if (exact.isNotEmpty()) {
                    exact
                } else {
                    timers.filter { it.label.contains(cleanLabel, ignoreCase = true) }
                }
                if (matched.size > 1) {
                    return TimerCancelResult(
                        ok = false,
                        ambiguousMatches = matched,
                        error = "multiple timers match label '$cleanLabel'; specify id or all=true",
                        errorCode = AlertErrorCode.AMBIGUOUS,
                    )
                }
                matched
            }
            timers.size == 1 -> timers.toList()
            else -> {
                return TimerCancelResult(
                    ok = false,
                    ambiguousMatches = timers.toList(),
                    error = "multiple timers active; specify id, label, or all=true",
                    errorCode = AlertErrorCode.AMBIGUOUS,
                )
            }
        }

        if (targets.isEmpty()) {
            return TimerCancelResult(
                ok = false,
                error = "matching timer not found",
                errorCode = AlertErrorCode.NOT_FOUND,
            )
        }

        val targetIds = targets.map { it.id }.toSet()
        val candidate = timers.filterNot { it.id in targetIds }
        if (!persistStrictLocked(candidate, alarms)) {
            return TimerCancelResult(
                ok = false,
                error = "failed to persist timer cancellation",
                errorCode = AlertErrorCode.FAILED,
            )
        }
        timers.clear()
        timers.addAll(candidate)

        val confirm = when {
            cancelAll && targets.size > 1 -> "稼働中のタイマー${targets.size}件をすべてキャンセルしました"
            targets.size == 1 -> {
                val t = targets.first()
                if (t.label.isNotEmpty()) {
                    "タイマー「${t.label}」をキャンセルしました"
                } else {
                    "${AlertFormatters.formatDurationJa(t.durationSec)}のタイマーをキャンセルしました"
                }
            }
            else -> "一致したタイマー${targets.size}件をキャンセルしました"
        }
        TimerCancelResult(ok = true, cancelled = targets, confirmJa = confirm)
    }

    /**
     * Checks whether any pending timers have reached their monotonic trigger time, or any alarms
     * their wall-clock trigger time, and promotes them to active ringing alerts. Expiration NEVER
     * drops alerts on storage failure (H4); failed writes are flagged dirty and retried on
     * subsequent ticks/mutations.
     */
    fun tick(): List<ActiveAlert> = synchronized(lock) {
        if (persistenceDirty) {
            persistBestEffortLocked()
        }
        if (timers.isEmpty() && alarms.isEmpty()) return emptyList()
        val nowElapsed = clock.elapsedMs()
        val nowEpoch = clock.epochMs()
        val fired = mutableListOf<ActiveAlert>()
        var changed = false

        val due = timers.filter { it.isDue(nowElapsed) }
        if (due.isNotEmpty()) {
            val dueIds = due.map { it.id }.toSet()
            timers.removeAll { it.id in dueIds }
            for (entry in due) {
                val alert = createTimerAlert(entry, nowEpoch, nowElapsed)
                prependAlertLocked(alert)
                fired.add(alert)
            }
            changed = true
        }

        val (firedAlarms, alarmsChanged) = processDueAlarmsLocked(nowEpoch, nowElapsed)
        fired.addAll(firedAlarms)
        if (alarmsChanged) changed = true

        if (changed) {
            persistBestEffortLocked()
        }
        fired
    }

    /** Monotonic delay until the next local timer fires (timers only). */
    fun nextTriggerDelayMs(): Long? = synchronized(lock) {
        val next = timers.firstOrNull() ?: return null
        next.remainingMs(clock.elapsedMs())
    }

    /** Wall-clock epoch of the earliest enabled alarm, for `AlarmManager.setAlarmClock()`. */
    fun nextAlarmEpochMs(): Long? = synchronized(lock) {
        nextAlarmEpochMsLocked()
    }

    /**
     * Minimum delay until either the next timer (monotonic) or the next alarm (wall clock) is due.
     * Used by the foreground-service ticker loop.
     */
    fun nextWakeupDelayMs(): Long? = synchronized(lock) {
        val timerDelay = timers.firstOrNull()?.remainingMs(clock.elapsedMs())
        val alarmDelay = nextAlarmEpochMsLocked()?.let { (it - clock.epochMs()).coerceAtLeast(0L) }
        listOfNotNull(timerDelay, alarmDelay).minOrNull()
    }

    fun setAlarm(
        hour: Int,
        minute: Int,
        rawLabel: String = "",
        repeatDays: Set<DayOfWeek> = emptySet(),
    ): AlarmSetResult = synchronized(lock) {
        if (hour !in 0..23 || minute !in 0..59) {
            return AlarmSetResult(ok = false, error = "time must be between 00:00 and 23:59", errorCode = AlertErrorCode.INVALID_PARAMS)
        }
        if (alarms.size >= MAX_ALARMS) {
            return AlarmSetResult(ok = false, error = "maximum of $MAX_ALARMS alarms reached", errorCode = AlertErrorCode.LIMIT_REACHED)
        }
        val label = AlertFormatters.sanitizeLabel(rawLabel)
        val nowEpoch = clock.epochMs()
        val zone = clock.zoneId()
        val entry = AlarmEntry(
            id = "alm_${idGenerator()}",
            label = label,
            hour = hour,
            minute = minute,
            repeatDays = repeatDays.toSet(),
            enabled = true,
            createdAtEpochMs = nowEpoch,
            nextTriggerEpochMs = AlarmEntry.computeNextTriggerEpochMs(hour, minute, repeatDays, nowEpoch, zone),
        )
        val candidate = (alarms + entry).sortedWith(ALARM_ORDER)
        if (!persistStrictLocked(timers, candidate)) {
            return AlarmSetResult(ok = false, error = "failed to persist alarm to storage", errorCode = AlertErrorCode.FAILED)
        }
        alarms.clear()
        alarms.addAll(candidate)

        val whenJa = if (entry.isRepeating) {
            entry.repeatSummaryJa()
        } else {
            relativeDayJa(entry.nextTriggerEpochMs, nowEpoch, zone)
        }
        val what = if (label.isNotEmpty()) "アラーム「${label}」" else "アラーム"
        AlarmSetResult(
            ok = true,
            alarm = entry,
            confirmJa = "$whenJa ${entry.timeText} に${what}をセットしました",
        )
    }

    fun listAlarms(): List<AlarmEntry> = synchronized(lock) { alarms.toList() }

    /**
     * Cancels alarm schedules. Matching order: `cancelAll` > exact `id` > `hour:minute` (optionally
     * narrowed by `label`) > `label` (exact, then substring) > the only alarm. More than one match
     * (without `cancelAll`) is rejected with [AlarmCancelResult.ambiguousMatches] so several alarms
     * are never deleted by accident.
     */
    fun cancelAlarm(
        id: String? = null,
        label: String? = null,
        hour: Int? = null,
        minute: Int? = null,
        cancelAll: Boolean = false,
    ): AlarmCancelResult = synchronized(lock) {
        if ((hour == null) != (minute == null)) {
            return AlarmCancelResult(ok = false, error = "hour and minute must be specified together", errorCode = AlertErrorCode.INVALID_PARAMS)
        }
        if (alarms.isEmpty()) {
            return AlarmCancelResult(
                ok = true,
                cancelled = emptyList(),
                confirmJa = "セット中のアラームはありません",
            )
        }
        val cleanId = id?.trim().orEmpty()
        val cleanLabel = label?.trim().orEmpty()

        fun narrowByLabel(pool: List<AlarmEntry>): List<AlarmEntry> {
            val exact = pool.filter { it.label.equals(cleanLabel, ignoreCase = true) }
            return exact.ifEmpty { pool.filter { it.label.contains(cleanLabel, ignoreCase = true) } }
        }

        val targets: List<AlarmEntry> = when {
            cancelAll -> alarms.toList()
            cleanId.isNotEmpty() -> alarms.filter { it.id == cleanId }
            hour != null && minute != null -> {
                val byTime = alarms.filter { it.hour == hour && it.minute == minute }
                val matched = if (cleanLabel.isNotEmpty()) narrowByLabel(byTime) else byTime
                if (matched.size > 1) {
                    return AlarmCancelResult(
                        ok = false,
                        ambiguousMatches = matched,
                        error = "multiple alarms match %02d:%02d; specify id or all=true".format(hour, minute),
                        errorCode = AlertErrorCode.AMBIGUOUS,
                    )
                }
                matched
            }
            cleanLabel.isNotEmpty() -> {
                val matched = narrowByLabel(alarms)
                if (matched.size > 1) {
                    return AlarmCancelResult(
                        ok = false,
                        ambiguousMatches = matched,
                        error = "multiple alarms match label '$cleanLabel'; specify id, time, or all=true",
                        errorCode = AlertErrorCode.AMBIGUOUS,
                    )
                }
                matched
            }
            alarms.size == 1 -> alarms.toList()
            else -> {
                return AlarmCancelResult(
                    ok = false,
                    ambiguousMatches = alarms.toList(),
                    error = "multiple alarms set; specify id, time, label, or all=true",
                    errorCode = AlertErrorCode.AMBIGUOUS,
                )
            }
        }

        if (targets.isEmpty()) {
            return AlarmCancelResult(ok = false, error = "matching alarm not found", errorCode = AlertErrorCode.NOT_FOUND)
        }

        val targetIds = targets.map { it.id }.toSet()
        val candidate = alarms.filterNot { it.id in targetIds }
        if (!persistStrictLocked(timers, candidate)) {
            return AlarmCancelResult(ok = false, error = "failed to persist alarm cancellation", errorCode = AlertErrorCode.FAILED)
        }
        alarms.clear()
        alarms.addAll(candidate)
        for (tid in targetIds) lastFiredTriggerByAlarmId.remove(tid)

        val confirm = when {
            cancelAll && targets.size > 1 -> "セット中のアラーム${targets.size}件をすべて解除しました"
            targets.size == 1 -> {
                val a = targets.first()
                if (a.label.isNotEmpty()) {
                    "${a.timeText}のアラーム「${a.label}」（${a.repeatSummaryJa()}）を解除しました"
                } else {
                    "${a.timeText}のアラーム（${a.repeatSummaryJa()}）を解除しました"
                }
            }
            else -> "一致したアラーム${targets.size}件を解除しました"
        }
        AlarmCancelResult(ok = true, cancelled = targets, confirmJa = confirm)
    }

    /**
     * Called when the wall clock is set or the timezone changes. Recomputes the next occurrence of
     * every enabled alarm that is still in the future so it matches local `hour:minute` in the
     * current zone. Alarms already overdue are left untouched for [tick], which rings them only
     * within [STALE_AFTER_REBOOT_GRACE_MS] (so a large forward jump never rings hours-old alarms).
     * Returns true if any schedule changed. Persists best-effort.
     */
    fun recalculateAlarmsForClockChange(): Boolean = synchronized(lock) {
        if (alarms.isEmpty()) return false
        val nowEpoch = clock.epochMs()
        val zone = clock.zoneId()
        var changed = false
        for (i in alarms.indices) {
            val a = alarms[i]
            if (!a.enabled || a.nextTriggerEpochMs <= nowEpoch) continue
            var next = AlarmEntry.computeNextTriggerEpochMs(a.hour, a.minute, a.repeatDays, nowEpoch, zone)
            if (next == lastFiredTriggerByAlarmId[a.id]) {
                // The clock went backwards past an occurrence that already rang; skip past it.
                next = AlarmEntry.computeNextTriggerEpochMs(a.hour, a.minute, a.repeatDays, next, zone)
            }
            if (next != a.nextTriggerEpochMs) {
                alarms[i] = a.copy(nextTriggerEpochMs = next)
                changed = true
            }
        }
        if (changed) {
            alarms.sortWith(ALARM_ORDER)
            persistBestEffortLocked()
        }
        changed
    }

    /**
     * Posts a Muse-driven reminder notification (`alert.notify`) to the Echo screen.
     */
    fun postNotification(
        rawTitle: String,
        rawBody: String = "",
        snoozeMinutes: Int = DEFAULT_REMINDER_SNOOZE_MIN,
        urgent: Boolean = false,
    ): ActiveAlert = synchronized(lock) {
        val title = AlertFormatters.sanitizeLabel(rawTitle, maxLen = 80).ifEmpty { "リマインダー" }
        val body = AlertFormatters.sanitizeBody(rawBody, maxLen = 200)
        val nowEpoch = clock.epochMs()
        val nowElapsed = clock.elapsedMs()
        val alert = ActiveAlert(
            occurrenceId = "occ_${idGenerator()}",
            kind = AlertKind.REMINDER_NOTIFY,
            sourceId = "notify_${idGenerator()}",
            title = title,
            body = body,
            startedAtEpochMs = nowEpoch,
            startedAtElapsedMs = nowElapsed,
            ringing = urgent,
            timedOut = false,
            snoozeMinutesDefault = snoozeMinutes.coerceIn(MIN_SNOOZE_MIN, MAX_SNOOZE_MIN),
        )
        prependAlertLocked(alert)
        alert
    }

    /**
     * Marks all currently ringing alerts as silenced after the 10-minute auto-timeout (M1),
     * keeping the visual card on screen while preventing accidental re-ringing on later syncs.
     */
    fun markRingingTimedOut(): Boolean = synchronized(lock) {
        var changed = false
        for (i in activeAlerts.indices) {
            val a = activeAlerts[i]
            if (a.ringing) {
                activeAlerts[i] = a.copy(ringing = false, timedOut = true)
                changed = true
            }
        }
        changed
    }

    /**
     * Dismisses active alerts/notifications. Idempotent: dismissing when nothing matches
     * returns an empty list rather than failing.
     */
    fun dismiss(
        occurrenceId: String? = null,
        ringingOnly: Boolean = false,
    ): List<ActiveAlert> = synchronized(lock) {
        if (activeAlerts.isEmpty()) return emptyList()
        val cleanId = occurrenceId?.trim().orEmpty()
        val removed = mutableListOf<ActiveAlert>()
        val iter = activeAlerts.iterator()
        while (iter.hasNext()) {
            val a = iter.next()
            val matchesId = cleanId.isEmpty() || a.occurrenceId == cleanId
            val matchesRinging = !ringingOnly || a.ringing
            if (matchesId && matchesRinging) {
                removed.add(a)
                iter.remove()
            }
        }
        removed
    }

    /**
     * Snoozes the primary (or specified) active alert by creating a short follow-up timer
     * with the same title and dismissing the current occurrence only after persistence succeeds (H4).
     */
    fun snooze(
        occurrenceId: String? = null,
        minutes: Int? = null,
    ): SnoozeResult = synchronized(lock) {
        val cleanId = occurrenceId?.trim().orEmpty()
        val target = if (cleanId.isNotEmpty()) {
            activeAlerts.firstOrNull { it.occurrenceId == cleanId }
        } else {
            AlertSnapshot.selectPrimary(activeAlerts)
        } ?: return SnoozeResult(ok = false, error = "no active alert to snooze", errorCode = AlertErrorCode.NOT_FOUND)

        val snoozeMin = minutes ?: target.snoozeMinutesDefault
        if (snoozeMin < MIN_SNOOZE_MIN || snoozeMin > MAX_SNOOZE_MIN) {
            return SnoozeResult(
                ok = false,
                error = "minutes must be between $MIN_SNOOZE_MIN and $MAX_SNOOZE_MIN",
                errorCode = AlertErrorCode.INVALID_PARAMS,
            )
        }
        if (timers.size >= MAX_ACTIVE_TIMERS) {
            return SnoozeResult(ok = false, error = "maximum of $MAX_ACTIVE_TIMERS active timers reached", errorCode = AlertErrorCode.LIMIT_REACHED)
        }

        val nowEpoch = clock.epochMs()
        val nowElapsed = clock.elapsedMs()
        val deltaMs = snoozeMin * 60_000L
        val followUp = TimerEntry(
            id = "tmr_${idGenerator()}",
            label = target.title,
            durationSec = snoozeMin * 60,
            createdAtEpochMs = nowEpoch,
            triggerAtEpochMs = nowEpoch + deltaMs,
            triggerAtElapsedMs = nowElapsed + deltaMs,
            bootId = clock.bootId(),
            alertKind = if (target.kind == AlertKind.ALARM) AlertKind.ALARM else AlertKind.TIMER,
        )
        val candidate = (timers + followUp).sortedBy { it.triggerAtElapsedMs }
        if (!persistStrictLocked(candidate, alarms)) {
            return SnoozeResult(ok = false, error = "failed to persist snooze timer", errorCode = AlertErrorCode.FAILED)
        }
        activeAlerts.remove(target)
        timers.clear()
        timers.addAll(candidate)

        SnoozeResult(
            ok = true,
            snoozedAlert = target,
            timer = followUp,
            confirmJa = "「${target.title}」を${snoozeMin}分後に再通知します",
        )
    }

    /**
     * Rings an ALARM-kind occurrence immediately without touching any alarm schedule
     * (used only by the on-device UI preview / ADB debugging).
     */
    fun postAlarmPreview(rawLabel: String = "起床"): ActiveAlert = synchronized(lock) {
        val nowEpoch = clock.epochMs()
        val nowElapsed = clock.elapsedMs()
        val local = Instant.ofEpochMilli(nowEpoch).atZone(clock.zoneId())
        val transient = AlarmEntry(
            id = "alm_preview",
            label = AlertFormatters.sanitizeLabel(rawLabel),
            hour = local.hour,
            minute = local.minute,
            repeatDays = AlarmEntry.WEEKDAYS,
            createdAtEpochMs = nowEpoch,
            nextTriggerEpochMs = nowEpoch,
        )
        val alert = createAlarmAlert(transient, nowEpoch, nowElapsed)
        prependAlertLocked(alert)
        alert
    }

    /**
     * Clears all timers, alarms and active alerts (e.g. when unpairing the device so a new account
     * cannot observe previous owner labels or notifications - M7).
     */
    fun clearAll() = synchronized(lock) {
        timers.clear()
        alarms.clear()
        lastFiredTriggerByAlarmId.clear()
        activeAlerts.clear()
        persistBestEffortLocked()
    }

    fun snapshot(): AlertSnapshot = synchronized(lock) {
        AlertSnapshot(
            timers = timers.toList(),
            activeAlerts = activeAlerts.toList(),
            alarms = alarms.toList(),
        )
    }

    private fun nextAlarmEpochMsLocked(): Long? =
        alarms.asSequence().filter { it.enabled && it.nextTriggerEpochMs > 0L }.minOfOrNull { it.nextTriggerEpochMs }

    /**
     * Promotes alarms whose wall-clock trigger has passed. Occurrences overdue by more than
     * [STALE_AFTER_REBOOT_GRACE_MS] (device off, or a large forward clock jump) are skipped
     * silently. Repeating alarms always advance to their next future occurrence; one-shot
     * alarms are removed once due. Caller persists when the second value is true.
     */
    private fun processDueAlarmsLocked(nowEpoch: Long, nowElapsed: Long): Pair<List<ActiveAlert>, Boolean> {
        if (alarms.none { it.enabled && it.nextTriggerEpochMs <= nowEpoch }) return emptyList<ActiveAlert>() to false
        val zone = clock.zoneId()
        val fired = mutableListOf<ActiveAlert>()
        val updated = mutableListOf<AlarmEntry>()
        for (a in alarms) {
            if (!a.enabled || a.nextTriggerEpochMs > nowEpoch) {
                updated.add(a)
                continue
            }
            val overdueMs = nowEpoch - a.nextTriggerEpochMs
            if (overdueMs <= STALE_AFTER_REBOOT_GRACE_MS) {
                val alert = createAlarmAlert(a, nowEpoch, nowElapsed)
                prependAlertLocked(alert)
                fired.add(alert)
                lastFiredTriggerByAlarmId[a.id] = a.nextTriggerEpochMs
            }
            if (a.isRepeating) {
                val next = AlarmEntry.computeNextTriggerEpochMs(a.hour, a.minute, a.repeatDays, nowEpoch, zone)
                updated.add(a.copy(nextTriggerEpochMs = next))
            } else {
                lastFiredTriggerByAlarmId.remove(a.id)
            }
        }
        alarms.clear()
        alarms.addAll(updated.sortedWith(ALARM_ORDER))
        return fired to true
    }

    private fun relativeDayJa(epochMs: Long, nowEpoch: Long, zone: ZoneId): String {
        val today = Instant.ofEpochMilli(nowEpoch).atZone(zone).toLocalDate()
        val target = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
        return when (target) {
            today -> "今日"
            today.plusDays(1) -> "明日"
            else -> target.format(MONTH_DAY_JA)
        }
    }

    private fun createAlarmAlert(alarm: AlarmEntry, nowEpoch: Long, nowElapsed: Long): ActiveAlert =
        ActiveAlert(
            occurrenceId = "occ_${idGenerator()}",
            kind = AlertKind.ALARM,
            sourceId = alarm.id,
            title = alarm.displayLabel,
            body = "${alarm.timeText} のアラーム（${alarm.repeatSummaryJa()}）",
            startedAtEpochMs = nowEpoch,
            startedAtElapsedMs = nowElapsed,
            ringing = true,
            timedOut = false,
            snoozeMinutesDefault = DEFAULT_ALARM_SNOOZE_MIN,
        )

    private fun createTimerAlert(entry: TimerEntry, nowEpoch: Long, nowElapsed: Long): ActiveAlert {
        val durJa = AlertFormatters.formatDurationJa(entry.durationSec)
        val title = entry.displayLabel
        val isAlarm = entry.alertKind == AlertKind.ALARM
        val body = when {
            isAlarm -> "スヌーズ（${durJa}）が終了しました"
            entry.label.isNotEmpty() -> "${durJa}のタイマーが終了しました"
            else -> "${durJa}経過しました"
        }
        return ActiveAlert(
            occurrenceId = "occ_${idGenerator()}",
            kind = entry.alertKind,
            sourceId = entry.id,
            title = title,
            body = body,
            startedAtEpochMs = nowEpoch,
            startedAtElapsedMs = nowElapsed,
            ringing = true,
            timedOut = false,
            snoozeMinutesDefault = if (isAlarm) DEFAULT_ALARM_SNOOZE_MIN else DEFAULT_TIMER_SNOOZE_MIN,
        )
    }

    private fun prependAlertLocked(alert: ActiveAlert) {
        activeAlerts.add(0, alert)
        // Evict oldest non-ringing REMINDER_NOTIFY first, then oldest non-ringing alert;
        // never evict an actively ringing timer/alert (M4).
        while (activeAlerts.size > MAX_ACTIVE_ALERTS) {
            val notifyIdx = activeAlerts.indexOfLast { !it.ringing && it.kind == AlertKind.REMINDER_NOTIFY }
            if (notifyIdx >= 0) {
                activeAlerts.removeAt(notifyIdx)
                continue
            }
            val nonRingingIdx = activeAlerts.indexOfLast { !it.ringing }
            if (nonRingingIdx >= 0) {
                activeAlerts.removeAt(nonRingingIdx)
                continue
            }
            break
        }
    }

    private fun persistStrictLocked(candidateTimers: List<TimerEntry>, candidateAlarms: List<AlarmEntry>): Boolean {
        return try {
            store.save(candidateTimers, candidateAlarms)
            persistenceDirty = false
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun persistBestEffortLocked() {
        try {
            store.save(timers, alarms)
            persistenceDirty = false
        } catch (_: Exception) {
            persistenceDirty = true
        }
    }
}

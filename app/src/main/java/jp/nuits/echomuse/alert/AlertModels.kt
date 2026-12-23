package jp.nuits.echomuse.alert

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

enum class AlertKind {
    TIMER,
    REMINDER_NOTIFY,
    ALARM,
    ;

    companion object {
        /** Lenient persisted-value parser: unknown/missing values fall back to [TIMER] (v1/v2 compat). */
        fun fromPersisted(raw: String?): AlertKind =
            entries.firstOrNull { it.name == raw?.trim()?.uppercase() } ?: TIMER
    }
}

data class TimerEntry(
    val id: String,
    val label: String,
    val durationSec: Int,
    val createdAtEpochMs: Long,
    val triggerAtEpochMs: Long,
    val triggerAtElapsedMs: Long,
    val bootId: String = "",
    /**
     * What kind of alert this countdown rings back as. Snoozing an [AlertKind.ALARM] creates a
     * follow-up timer with `alertKind = ALARM` so the snoozed alarm keeps the morning-alarm UX.
     */
    val alertKind: AlertKind = AlertKind.TIMER,
) {
    val displayLabel: String
        get() = label.ifBlank { if (alertKind == AlertKind.ALARM) "アラーム" else "タイマー" }

    /** Tells unnamed timers apart by what they were set for. */
    val listLabel: String
        get() = if (label.isBlank() && alertKind == AlertKind.TIMER) {
            "${AlertFormatters.formatDurationJa(durationSec)}タイマー"
        } else {
            displayLabel
        }

    fun remainingMs(nowElapsedMs: Long): Long =
        (triggerAtElapsedMs - nowElapsedMs).coerceAtLeast(0L)

    fun isDue(nowElapsedMs: Long): Boolean = nowElapsedMs >= triggerAtElapsedMs

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("duration_sec", durationSec)
        put("created_at_epoch_ms", createdAtEpochMs)
        put("trigger_at_epoch_ms", triggerAtEpochMs)
        put("trigger_at_elapsed_ms", triggerAtElapsedMs)
        if (bootId.isNotEmpty()) put("boot_id", bootId)
        put("alert_kind", alertKind.name)
    }

    companion object {
        fun fromJson(obj: JSONObject): PersistedTimerRecord? {
            val id = obj.optString("id", "").trim()
            val durationSec = obj.optInt("duration_sec", 0)
            val createdAt = obj.optLong("created_at_epoch_ms", 0L)
            val triggerAtEpoch = obj.optLong("trigger_at_epoch_ms", 0L)
            if (id.isEmpty() || durationSec <= 0 || triggerAtEpoch <= 0L) return null
            val triggerAtElapsed = if (obj.has("trigger_at_elapsed_ms") && !obj.isNull("trigger_at_elapsed_ms")) {
                obj.optLong("trigger_at_elapsed_ms", -1L).takeIf { it >= 0L }
            } else {
                null
            }
            return PersistedTimerRecord(
                id = id,
                label = obj.optString("label", "").trim(),
                durationSec = durationSec,
                createdAtEpochMs = createdAt,
                triggerAtEpochMs = triggerAtEpoch,
                triggerAtElapsedMs = triggerAtElapsed,
                bootId = obj.optString("boot_id", "").trim(),
                alertKind = AlertKind.fromPersisted(obj.optString("alert_kind", AlertKind.TIMER.name)),
            )
        }
    }
}

/**
 * Raw persisted timer record before re-anchoring to the current boot's monotonic clock.
 */
data class PersistedTimerRecord(
    val id: String,
    val label: String,
    val durationSec: Int,
    val createdAtEpochMs: Long,
    val triggerAtEpochMs: Long,
    val triggerAtElapsedMs: Long?,
    val bootId: String,
    val alertKind: AlertKind = AlertKind.TIMER,
)

/**
 * A wall-clock morning/bedside alarm ("07:00 毎日"). Unlike [TimerEntry] (monotonic countdown),
 * alarms are anchored to local wall-clock time in the device timezone and are DST-safe.
 * `repeatDays` empty means a one-shot alarm that is removed once it fires.
 */
data class AlarmEntry(
    val id: String,
    val label: String,
    val hour: Int,
    val minute: Int,
    val repeatDays: Set<DayOfWeek> = emptySet(),
    val enabled: Boolean = true,
    val createdAtEpochMs: Long,
    val nextTriggerEpochMs: Long,
) {
    val displayLabel: String
        get() = label.ifBlank { "アラーム" }

    val timeText: String
        get() = "%02d:%02d".format(hour, minute)

    val isRepeating: Boolean
        get() = repeatDays.isNotEmpty()

    fun repeatSummaryJa(): String = when {
        repeatDays.isEmpty() -> "1回のみ"
        repeatDays.size == 7 -> "毎日"
        repeatDays == WEEKDAYS -> "平日"
        repeatDays == WEEKENDS -> "週末"
        else -> repeatDays.sortedBy { it.value }.joinToString("・") { DAY_JA.getValue(it) }
    }

    fun repeatCode(): String = when {
        repeatDays.isEmpty() -> "none"
        repeatDays.size == 7 -> "daily"
        repeatDays == WEEKDAYS -> "weekdays"
        repeatDays == WEEKENDS -> "weekends"
        else -> repeatDays.sortedBy { it.value }.joinToString(",") { DAY_CODE.getValue(it) }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("hour", hour)
        put("minute", minute)
        val days = JSONArray()
        for (d in repeatDays.sortedBy { it.value }) days.put(DAY_CODE.getValue(d))
        put("repeat_days", days)
        put("enabled", enabled)
        put("created_at_epoch_ms", createdAtEpochMs)
        put("next_trigger_epoch_ms", nextTriggerEpochMs)
    }

    companion object {
        val WEEKDAYS: Set<DayOfWeek> = setOf(
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
        )
        val WEEKENDS: Set<DayOfWeek> = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

        private val DAY_JA: Map<DayOfWeek, String> = mapOf(
            DayOfWeek.MONDAY to "月",
            DayOfWeek.TUESDAY to "火",
            DayOfWeek.WEDNESDAY to "水",
            DayOfWeek.THURSDAY to "木",
            DayOfWeek.FRIDAY to "金",
            DayOfWeek.SATURDAY to "土",
            DayOfWeek.SUNDAY to "日",
        )
        private val DAY_CODE: Map<DayOfWeek, String> = mapOf(
            DayOfWeek.MONDAY to "mon",
            DayOfWeek.TUESDAY to "tue",
            DayOfWeek.WEDNESDAY to "wed",
            DayOfWeek.THURSDAY to "thu",
            DayOfWeek.FRIDAY to "fri",
            DayOfWeek.SATURDAY to "sat",
            DayOfWeek.SUNDAY to "sun",
        )
        private val CODE_DAY: Map<String, DayOfWeek> = DAY_CODE.entries.associate { (k, v) -> v to k }

        /**
         * Strictly parses a `repeat` value: `none`, `daily`, `weekdays`, `weekends`, or a CSV of
         * `mon`..`sun` (case-insensitive). Returns null for anything else so callers can reject it.
         */
        fun parseRepeatCode(raw: String): Set<DayOfWeek>? {
            val v = raw.trim().lowercase()
            return when (v) {
                "", "none" -> emptySet()
                "daily" -> DayOfWeek.entries.toSet()
                "weekdays" -> WEEKDAYS
                "weekends" -> WEEKENDS
                else -> {
                    val out = mutableSetOf<DayOfWeek>()
                    for (token in v.split(",")) {
                        val day = CODE_DAY[token.trim()] ?: return null
                        out.add(day)
                    }
                    out
                }
            }
        }

        /**
         * Next local wall-clock occurrence of `hour:minute:00` strictly after [nowEpochMs].
         * Uses [ZonedDateTime] so DST gaps/overlaps resolve per java.time rules (a time inside a
         * spring-forward gap shifts forward by the gap length; overlaps use the earlier offset).
         */
        fun computeNextTriggerEpochMs(
            hour: Int,
            minute: Int,
            repeatDays: Set<DayOfWeek>,
            nowEpochMs: Long,
            zoneId: ZoneId,
        ): Long {
            require(hour in 0..23) { "hour must be 0..23" }
            require(minute in 0..59) { "minute must be 0..59" }
            val time = LocalTime.of(hour, minute)
            val today = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
            for (offset in 0L..7L) {
                val date = today.plusDays(offset)
                if (repeatDays.isNotEmpty() && date.dayOfWeek !in repeatDays) continue
                val candidate = ZonedDateTime.of(date, time, zoneId).toInstant().toEpochMilli()
                if (candidate > nowEpochMs) return candidate
            }
            // Unreachable for valid inputs (day +7 always matches and is in the future); defensive fallback.
            return ZonedDateTime.of(today.plusDays(8), time, zoneId).toInstant().toEpochMilli()
        }

        fun fromJson(obj: JSONObject): AlarmEntry? {
            val id = obj.optString("id", "").trim()
            val hour = obj.optInt("hour", -1)
            val minute = obj.optInt("minute", -1)
            val next = obj.optLong("next_trigger_epoch_ms", 0L)
            if (id.isEmpty() || hour !in 0..23 || minute !in 0..59 || next <= 0L) return null
            val days = mutableSetOf<DayOfWeek>()
            val arr = obj.optJSONArray("repeat_days")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    // Reject the whole record on unknown tokens rather than silently turning a
                    // repeating alarm into a one-shot.
                    val day = CODE_DAY[arr.optString(i, "").trim().lowercase()] ?: return null
                    days.add(day)
                }
            }
            return AlarmEntry(
                id = id,
                label = AlertFormatters.sanitizeLabel(obj.optString("label", "")),
                hour = hour,
                minute = minute,
                repeatDays = days,
                enabled = obj.optBoolean("enabled", true),
                createdAtEpochMs = obj.optLong("created_at_epoch_ms", 0L),
                nextTriggerEpochMs = next,
            )
        }
    }
}

data class ActiveAlert(
    val occurrenceId: String,
    val kind: AlertKind,
    val sourceId: String,
    val title: String,
    val body: String,
    val startedAtEpochMs: Long,
    val startedAtElapsedMs: Long,
    val ringing: Boolean,
    val timedOut: Boolean = false,
    val snoozeMinutesDefault: Int,
)

data class AlertSnapshot(
    val timers: List<TimerEntry> = emptyList(),
    val activeAlerts: List<ActiveAlert> = emptyList(),
    /** Sorted by `enabled` desc, then `nextTriggerEpochMs` asc. */
    val alarms: List<AlarmEntry> = emptyList(),
) {
    val primaryAlert: ActiveAlert?
        get() = selectPrimary(activeAlerts)

    val hasRingingAlert: Boolean
        get() = activeAlerts.any { it.ringing }

    val nextTimer: TimerEntry?
        get() = timers.firstOrNull()

    val nextAlarm: AlarmEntry?
        get() = alarms.firstOrNull { it.enabled && it.nextTriggerEpochMs > 0L }

    companion object {
        /**
         * Ringing alerts first (ALARM, then TIMER, then any other ringing kind), otherwise the
         * newest active card. [alerts] is newest-first.
         */
        fun selectPrimary(alerts: List<ActiveAlert>): ActiveAlert? =
            alerts.firstOrNull { it.ringing && it.kind == AlertKind.ALARM }
                ?: alerts.firstOrNull { it.ringing && it.kind == AlertKind.TIMER }
                ?: alerts.firstOrNull { it.ringing }
                ?: alerts.firstOrNull()
    }
}

object AlertFormatters {
    private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")

    fun formatDurationJa(seconds: Int): String {
        val clamped = seconds.coerceAtLeast(0)
        val hours = clamped / 3600
        val mins = (clamped % 3600) / 60
        val secs = clamped % 60
        return buildString {
            if (hours > 0) append("${hours}時間")
            if (mins > 0) append("${mins}分")
            if (secs > 0 || isEmpty()) append("${secs}秒")
        }
    }

    fun formatCountdown(remainingMs: Long): String {
        val totalSec = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, mins, secs)
        } else {
            "%02d:%02d".format(mins, secs)
        }
    }

    fun formatOverdue(elapsedSinceFiredMs: Long): String {
        val totalSec = (elapsedSinceFiredMs.coerceAtLeast(0L) / 1000L).toInt()
        val mins = totalSec / 60
        val secs = totalSec % 60
        return "+%02d:%02d".format(mins, secs)
    }

    fun formatTriggerTime(epochMs: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).format(HH_MM)

    fun formatIso(epochMs: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    fun sanitizeLabel(raw: String, maxLen: Int = 60): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch.code >= 0x20) append(ch)
            }
        }.trim().take(maxLen)

    fun sanitizeBody(raw: String, maxLen: Int = 200): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\n' || ch.code >= 0x20) append(ch)
            }
        }.trim().take(maxLen)
}

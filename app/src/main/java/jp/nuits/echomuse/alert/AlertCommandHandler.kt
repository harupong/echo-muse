package jp.nuits.echomuse.alert

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Muse commands for local timers, wall-clock alarms, and Muse-driven reminder notifications
 * (`alert.notify`). [execute] returns the payload of a success and throws [CommandFailure] for
 * anything else, so that the SDK never reports a refusal as `ok`.
 */
class AlertCommandHandler(
    private val engine: AlertEngine,
    private val clock: AlertClock,
    private val onStateChanged: () -> Unit = {},
    private val onNotificationPosted: (alert: ActiveAlert, chime: Boolean) -> Unit = { _, _ -> },
) {
    companion object {
        const val INVALID_PARAMS = "invalid_params"

        private val TIME_REGEX = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$")

        private val NAMES = setOf(
            "timer.start", "timer.list", "timer.cancel",
            "alert.notify", "alert.dismiss", "alert.snooze",
            "alarm.set", "alarm.list", "alarm.cancel",
        )

        fun handles(name: String): Boolean = name in NAMES

        /** Texts the user wrote, which must not end up in the log. */
        private val PRIVATE_KEYS = setOf("label", "title", "body")

        /** The arguments or the result of a command for the log: private texts as lengths and lists as sizes. */
        fun summarize(json: JSONObject): String = json.keys().asSequence().filter { it != "confirm_ja" }.joinToString(" ") { key ->
            val value: Any = json.get(key)
            val shown = when {
                key in PRIVATE_KEYS -> "<${value.toString().length} chars>"
                value is JSONArray -> "[${value.length()}]"
                else -> value.toString().take(40)
            }
            "$key=$shown"
        }

        /** [CommandFailure.message] for the log. A label is quoted in it. */
        fun summarize(failure: CommandFailure): String =
            "${failure.code}: ${failure.message.orEmpty().replace(Regex("'.*'"), "'…'")}"

        private fun string(description: String) = Parameter(JsonType.STRING, description)
        private fun integer(description: String) = Parameter(JsonType.INTEGER, description)
        private fun boolean(description: String) = Parameter(JsonType.BOOLEAN, description)

        /** The commands to register, each of which calls [run] with its name and its checked arguments. */
        fun commands(run: suspend (name: String, params: JSONObject) -> JSONObject): List<Command> {
            fun command(
                name: String,
                description: String,
                required: Map<String, Parameter> = emptyMap(),
                optional: Map<String, Parameter> = emptyMap(),
            ) = Command(name, description, required, optional) { params -> run(name, params) }

            return listOf(
                command(
                    "timer.start",
                    "Start a local countdown timer on Echo Show 5 (runs offline and rings locally). Speak confirm_ja back briefly to the user.",
                    required = mapOf("seconds" to integer("Timer duration in whole seconds (1 to 86400).")),
                    optional = mapOf("label" to string("Short timer label such as カップラーメン or パスタ.")),
                ),
                command(
                    "timer.list",
                    "List active local timers on Echo Show 5 with remaining seconds and labels.",
                ),
                command(
                    "timer.cancel",
                    "Cancel a matching active local timer (or all timers with all=true) on Echo Show 5. " +
                        "Fails with ambiguous and payload.matches instead of cancelling several.",
                    optional = mapOf(
                        "id" to string("Timer ID from timer.list."),
                        "label" to string("Unique label of the timer to cancel."),
                        "all" to boolean("Set true to cancel all active timers."),
                    ),
                ),
                command(
                    "alert.notify",
                    "Display a full-screen reminder/notification card on Echo Show 5 with a chime. Call this when a Muse-managed scheduled reminder becomes due.",
                    required = mapOf("title" to string("Short reminder title such as 買い出し.")),
                    optional = mapOf(
                        "body" to string("Optional detail or scheduled time text."),
                        "chime" to boolean("Play one-shot notification chime when urgent=false (default true; ignored when urgent=true)."),
                        "snooze_minutes" to integer("Default snooze duration in minutes (1 to 120, default 5)."),
                        "urgent" to boolean("If true, ring intermittently until dismissed or 10-minute auto-silence regardless of chime (default false)."),
                    ),
                ),
                command(
                    "alert.dismiss",
                    "Stop ringing timers or dismiss active reminder cards on Echo Show 5. Safe and idempotent to call anytime.",
                    optional = mapOf(
                        "occurrence_id" to string("Specific occurrence_id to dismiss, or omit to dismiss all active alerts."),
                    ),
                ),
                command(
                    "alert.snooze",
                    "Snooze the active ringing timer or reminder card by scheduling a follow-up timer.",
                    optional = mapOf(
                        "occurrence_id" to string("Specific occurrence_id to snooze, or omit for current alert."),
                        "minutes" to integer("Snooze duration in whole minutes (1 to 120)."),
                    ),
                ),
                command(
                    "alarm.set",
                    "Set a local wall-clock alarm (e.g. morning wake-up) on Echo Show 5. Rings locally even offline at the device's local time. Use this for 'wake me at 7' style requests, not timer.start. Speak confirm_ja back briefly.",
                    required = mapOf("time" to string("Local 24-hour time HH:MM (e.g. 07:00 or 23:30).")),
                    optional = mapOf(
                        "label" to string("Short alarm label such as 起床 or ゴミ出し."),
                        "repeat" to string("none (default, one-shot), daily, weekdays, weekends, or comma-separated days from mon,tue,wed,thu,fri,sat,sun (e.g. mon,wed,fri)."),
                    ),
                ),
                command(
                    "alarm.list",
                    "List alarms set on Echo Show 5 with time, repeat pattern, label, and next ring time.",
                ),
                command(
                    "alarm.cancel",
                    "Cancel an alarm schedule on Echo Show 5 by id, time, or label (or all alarms with all=true). " +
                        "Fails with ambiguous and payload.matches instead of cancelling several.",
                    optional = mapOf(
                        "id" to string("Alarm ID from alarm.list."),
                        "time" to string("Alarm time HH:MM to cancel."),
                        "label" to string("Unique label of the alarm to cancel."),
                        "all" to boolean("Set true to cancel all alarms."),
                    ),
                ),
            )
        }

        private fun invalid(message: String) = CommandFailure(INVALID_PARAMS, message)

        private fun refused(code: AlertErrorCode?, message: String?, matches: JSONArray? = null) = CommandFailure(
            code = (code ?: AlertErrorCode.FAILED).wire,
            message = message ?: "command failed",
            payload = matches?.takeIf { it.length() > 0 }?.let { JSONObject().put("matches", it) },
        )
    }

    fun execute(name: String, params: JSONObject): JSONObject = when (name) {
        "timer.start" -> handleTimerStart(params)
        "timer.list" -> handleTimerList()
        "timer.cancel" -> handleTimerCancel(params)
        "alert.notify" -> handleAlertNotify(params)
        "alert.dismiss" -> handleAlertDismiss(params)
        "alert.snooze" -> handleAlertSnooze(params)
        "alarm.set" -> handleAlarmSet(params)
        "alarm.list" -> handleAlarmList()
        "alarm.cancel" -> handleAlarmCancel(params)
        else -> throw CommandFailure("unsupported", "unknown command: $name")
    }

    private fun handleTimerStart(params: JSONObject): JSONObject {
        val seconds = params.integer("seconds") ?: throw invalid("missing required parameter: seconds")
        val res = engine.startTimer(seconds = seconds, rawLabel = params.string("label").orEmpty())
        val timer = res.timer
        if (!res.ok || timer == null) throw refused(res.errorCode, res.error)
        onStateChanged()
        return JSONObject()
            .put("id", timer.id)
            .put("label", timer.label)
            .put("duration_sec", timer.durationSec)
            .put("trigger_at_iso", AlertFormatters.formatIso(timer.triggerAtEpochMs, clock.zoneId()))
            .put("confirm_ja", res.confirmJa)
    }

    private fun handleTimerList(): JSONObject {
        val list = engine.listTimers()
        val zone = clock.zoneId()
        val arr = JSONArray()
        for (tv in list) {
            arr.put(
                JSONObject()
                    .put("id", tv.entry.id)
                    .put("label", tv.entry.label)
                    .put("duration_sec", tv.entry.durationSec)
                    .put("remaining_sec", tv.remainingSec)
                    .put("remaining_ja", AlertFormatters.formatDurationJa(tv.remainingSec))
                    .put("trigger_at_iso", AlertFormatters.formatIso(tv.entry.triggerAtEpochMs, zone))
            )
        }
        val confirm = if (list.isEmpty()) {
            "稼働中のタイマーはありません"
        } else {
            val summary = list.joinToString("、") { tv ->
                val name = tv.entry.label.ifEmpty { "タイマー" }
                "${name}（残り${AlertFormatters.formatDurationJa(tv.remainingSec)}）"
            }
            "稼働中のタイマーは${list.size}件です。$summary"
        }
        return JSONObject()
            .put("count", list.size)
            .put("timers", arr)
            .put("confirm_ja", confirm)
    }

    private fun handleTimerCancel(params: JSONObject): JSONObject {
        val res = engine.cancelTimer(
            id = params.nonBlank("id"),
            label = params.nonBlank("label"),
            cancelAll = params.boolean("all") ?: false,
        )
        if (!res.ok) {
            val nowElapsed = clock.elapsedMs()
            val matches = JSONArray()
            for (m in res.ambiguousMatches) {
                matches.put(
                    JSONObject()
                        .put("id", m.id)
                        .put("label", m.label)
                        .put("remaining_sec", ((m.remainingMs(nowElapsed) + 999L) / 1000L).toInt())
                )
            }
            throw refused(res.errorCode, res.error, matches)
        }
        return cancelled(res.cancelled.map { it.id }, res.confirmJa)
    }

    private fun handleAlertNotify(params: JSONObject): JSONObject {
        val title = params.nonBlank("title")?.trim() ?: throw invalid("missing required parameter: title")
        val chime = params.boolean("chime") ?: true
        val urgent = params.boolean("urgent") ?: false
        val snoozeMin = params.integer("snooze_minutes") ?: AlertEngine.DEFAULT_REMINDER_SNOOZE_MIN
        if (snoozeMin !in AlertEngine.MIN_SNOOZE_MIN..AlertEngine.MAX_SNOOZE_MIN) {
            throw invalid("snooze_minutes must be between ${AlertEngine.MIN_SNOOZE_MIN} and ${AlertEngine.MAX_SNOOZE_MIN}")
        }
        val alert = engine.postNotification(
            rawTitle = title,
            rawBody = params.string("body").orEmpty(),
            snoozeMinutes = snoozeMin,
            urgent = urgent,
        )
        onStateChanged()
        onNotificationPosted(alert, chime)
        return JSONObject()
            .put("occurrence_id", alert.occurrenceId)
            .put("title", alert.title)
            .put("body", alert.body)
            .put("chime", chime)
            .put("urgent", urgent)
            .put("confirm_ja", "画面に「${alert.title}」を表示しました")
    }

    private fun handleAlertDismiss(params: JSONObject): JSONObject {
        val occId = params.nonBlank("occurrence_id")
        val removed = engine.dismiss(occurrenceId = occId)
        if (removed.isNotEmpty()) onStateChanged()
        val confirm = when {
            removed.isEmpty() && occId != null -> "指定された通知はすでに終了しています"
            removed.isEmpty() -> "鳴動中のタイマーや通知はありません"
            removed.size == 1 -> "「${removed.first().title}」を止めました"
            else -> "${removed.size}件の通知を止めました"
        }
        return JSONObject()
            .put("dismissed_count", removed.size)
            .put("confirm_ja", confirm)
    }

    private fun handleAlertSnooze(params: JSONObject): JSONObject {
        val res = engine.snooze(
            occurrenceId = params.nonBlank("occurrence_id"),
            minutes = params.integer("minutes"),
        )
        val timer = res.timer
        if (!res.ok || timer == null) throw refused(res.errorCode, res.error)
        onStateChanged()
        return JSONObject()
            .put("timer_id", timer.id)
            .put("trigger_at_iso", AlertFormatters.formatIso(timer.triggerAtEpochMs, clock.zoneId()))
            .put("confirm_ja", res.confirmJa)
    }

    private fun handleAlarmSet(params: JSONObject): JSONObject {
        val (hour, minute) = params.time("time") ?: throw invalid("missing required parameter: time")
        val repeat = params.string("repeat")
        val repeatDays = if (repeat == null) {
            emptySet()
        } else {
            AlarmEntry.parseRepeatCode(repeat)
                ?: throw invalid("invalid repeat value: '$repeat' (use none, daily, weekdays, weekends, or mon,tue,...)")
        }
        val res = engine.setAlarm(
            hour = hour,
            minute = minute,
            rawLabel = params.string("label").orEmpty(),
            repeatDays = repeatDays,
        )
        val alarm = res.alarm
        if (!res.ok || alarm == null) throw refused(res.errorCode, res.error)
        onStateChanged()
        return alarmJson(alarm).put("confirm_ja", res.confirmJa)
    }

    private fun handleAlarmList(): JSONObject {
        val list = engine.listAlarms()
        val arr = JSONArray()
        for (a in list) arr.put(alarmJson(a))
        val confirm = if (list.isEmpty()) {
            "セット中のアラームはありません"
        } else {
            val summary = list.joinToString("、") { a ->
                val name = if (a.label.isNotEmpty()) " ${a.label}" else ""
                "${a.timeText}$name（${a.repeatSummaryJa()}）"
            }
            "セット中のアラームは${list.size}件です。$summary"
        }
        return JSONObject()
            .put("count", list.size)
            .put("alarms", arr)
            .put("confirm_ja", confirm)
    }

    private fun handleAlarmCancel(params: JSONObject): JSONObject {
        val time = params.time("time")
        val res = engine.cancelAlarm(
            id = params.nonBlank("id"),
            label = params.nonBlank("label"),
            hour = time?.first,
            minute = time?.second,
            cancelAll = params.boolean("all") ?: false,
        )
        if (!res.ok) {
            val matches = JSONArray()
            for (m in res.ambiguousMatches) matches.put(alarmJson(m))
            throw refused(res.errorCode, res.error, matches)
        }
        return cancelled(res.cancelled.map { it.id }, res.confirmJa)
    }

    private fun cancelled(ids: List<String>, confirmJa: String): JSONObject {
        if (ids.isNotEmpty()) onStateChanged()
        return JSONObject()
            .put("cancelled_count", ids.size)
            .put("cancelled_ids", JSONArray(ids))
            .put("confirm_ja", confirmJa)
    }

    private fun alarmJson(a: AlarmEntry): JSONObject = JSONObject()
        .put("id", a.id)
        .put("label", a.label)
        .put("time", a.timeText)
        .put("repeat", a.repeatCode())
        .put("repeat_ja", a.repeatSummaryJa())
        .put("enabled", a.enabled)
        .put("next_trigger_iso", AlertFormatters.formatIso(a.nextTriggerEpochMs, clock.zoneId()))

    // The SDK already refuses wrong types and null. These read without coercion, as `opt...` would not.

    private inline fun <reified T : Any> JSONObject.typed(key: String, type: String): T? {
        if (!has(key)) return null
        return opt(key) as? T ?: throw invalid("$key must be $type")
    }

    private fun JSONObject.string(key: String): String? = typed<String>(key, "string")

    private fun JSONObject.nonBlank(key: String): String? = string(key)?.takeIf { it.isNotBlank() }

    private fun JSONObject.boolean(key: String): Boolean? = typed<Boolean>(key, "boolean")

    private fun JSONObject.integer(key: String): Int? = when (val value = typed<Number>(key, "integer")) {
        null -> null
        is Int -> value
        is Long -> value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: throw invalid("$key is out of range")
        is java.math.BigInteger -> throw invalid("$key is out of range")
        else -> throw invalid("$key must be integer")
    }

    /** Hour and minute of `H:MM` / `HH:MM` (00:00-23:59). */
    private fun JSONObject.time(key: String): Pair<Int, Int>? {
        val raw = string(key) ?: return null
        val m = TIME_REGEX.matchEntire(raw.trim()) ?: throw invalid("$key must be HH:MM (00:00-23:59)")
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }
}

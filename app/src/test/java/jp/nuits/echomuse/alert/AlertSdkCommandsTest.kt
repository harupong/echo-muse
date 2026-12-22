package jp.nuits.echomuse.alert

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs a command through the SDK, for the very response that goes back to Muse. */
internal fun runOverSdk(command: Command, params: String): JSONObject = runBlocking {
    suspendCoroutineUninterceptedOrReturn { SdkCommandBridge.execute(command, JSONObject(params), it) }
}

/** The alert commands as Muse sees them. */
class AlertSdkCommandsTest {
    private val engine = AlertEngine(InMemoryAlertStore(), SystemAlertClock)
    private val handler = AlertCommandHandler(engine, SystemAlertClock)
    private val commands = AlertCommandHandler.commands { name, params -> handler.execute(name, params) }
        .associateBy { it.name }

    private fun run(name: String, params: String = "{}") = runOverSdk(commands.getValue(name), params)

    private fun codeOf(name: String, params: String): String {
        val response = run(name, params)
        assertFalse("$name $params", response.getBoolean("ok"))
        return response.getJSONObject("error").getString("code")
    }

    @Test
    fun registersAllNineCommandsWithTheirTypes() {
        assertEquals(
            setOf(
                "timer.start", "timer.list", "timer.cancel", "alert.notify", "alert.dismiss",
                "alert.snooze", "alarm.set", "alarm.list", "alarm.cancel",
            ),
            commands.keys,
        )
        assertTrue(commands.keys.all { AlertCommandHandler.handles(it) })
        assertFalse(AlertCommandHandler.handles("echomuse.health"))
        val spec = SdkCommandBridge.spec(commands.getValue("alert.notify"))
        assertEquals(setOf("title"), spec.getJSONObject("required").keys().asSequence().toSet())
        assertEquals("boolean", spec.getJSONObject("optional").getJSONObject("chime").getString("type"))
        assertEquals("integer", spec.getJSONObject("optional").getJSONObject("snooze_minutes").getString("type"))
    }

    @Test
    fun aSuccessCarriesThePayloadOnce() {
        val started = run("timer.start", """{"seconds":180,"label":"麺"}""")
        assertTrue(started.getBoolean("ok"))
        assertFalse(started.has("error"))
        val payload = started.getJSONObject("payload")
        assertEquals(180, payload.getInt("duration_sec"))
        assertEquals("3分のタイマー「麺」を開始しました", payload.getString("confirm_ja"))
        assertFalse(payload.has("ok"))
        assertEquals(1, run("timer.list").getJSONObject("payload").getInt("count"))
    }

    @Test
    fun argumentsAreNotCoerced() {
        for (params in listOf(
            """{}""", """{"seconds":"180"}""", """{"seconds":180.0}""", """{"seconds":null}""",
            """{"seconds":180,"label":null}""", """{"seconds":180,"label":7}""", """{"seconds":99999999999}""",
        )) {
            assertEquals(params, "invalid_params", codeOf("timer.start", params))
        }
        assertEquals("invalid_params", codeOf("timer.cancel", """{"all":"true"}"""))
        assertEquals("invalid_params", codeOf("alarm.set", """{"time":700}"""))
        assertEquals("invalid_params", codeOf("alert.notify", """{"title":"t","urgent":1}"""))
        assertEquals("invalid_params", codeOf("alert.notify", """{"title":" "}"""))
        assertTrue(engine.listTimers().isEmpty() && engine.listAlarms().isEmpty())
    }

    @Test
    fun refusalsAreToldApart() {
        assertEquals("invalid_params", codeOf("timer.start", """{"seconds":0}"""))
        assertEquals("not_found", codeOf("alert.snooze", """{}"""))
        repeat(AlertEngine.MAX_ACTIVE_TIMERS) { assertTrue(run("timer.start", """{"seconds":60}""").getBoolean("ok")) }
        assertEquals("limit_reached", codeOf("timer.start", """{"seconds":60}"""))
        assertEquals("not_found", codeOf("timer.cancel", """{"id":"tmr_missing"}"""))
        assertEquals("ambiguous", codeOf("timer.cancel", """{}"""))
    }

    @Test
    fun aStorageFailureIsNotReportedAsSuccess() {
        val broken = object : AlertPersistence {
            override fun load() = PersistedAlertState()
            override fun save(timers: List<TimerEntry>, alarms: List<AlarmEntry>) = throw java.io.IOException("disk full")
        }
        val handler = AlertCommandHandler(AlertEngine(broken, SystemAlertClock), SystemAlertClock)
        val set = AlertCommandHandler.commands { name, params -> handler.execute(name, params) }.first { it.name == "alarm.set" }
        val response = runOverSdk(set, """{"time":"07:00"}""")
        assertFalse(response.getBoolean("ok"))
        assertEquals("failed", response.getJSONObject("error").getString("code"))
        assertEquals("failed to persist alarm to storage", response.getJSONObject("error").getString("message"))
    }

    @Test
    fun anAmbiguousCancelListsTheMatchesAndCancelsNothing() {
        run("alarm.set", """{"time":"07:00","label":"起床"}""")
        run("alarm.set", """{"time":"07:00","label":"ゴミ出し"}""")
        val response = run("alarm.cancel", """{"time":"07:00"}""")
        assertFalse(response.getBoolean("ok"))
        assertEquals("ambiguous", response.getJSONObject("error").getString("code"))
        val matches = response.getJSONObject("payload").getJSONArray("matches")
        assertEquals(setOf("起床", "ゴミ出し"), (0..1).map { matches.getJSONObject(it).getString("label") }.toSet())
        assertEquals(2, engine.listAlarms().size)

        val id = matches.getJSONObject(0).getString("id")
        assertTrue(run("alarm.cancel", """{"id":"$id"}""").getBoolean("ok"))
        assertEquals(1, engine.listAlarms().size)
    }

    @Test
    fun anUnknownNameIsRefused() {
        val failure = org.junit.Assert.assertThrows(CommandFailure::class.java) { handler.execute("alarm.x", JSONObject()) }
        assertEquals("unsupported", failure.code)
    }
}

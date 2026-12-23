package jp.nuits.echomuse.service

import java.io.Closeable
import java.io.File
import java.nio.file.Files
import jp.nuits.echomuse.alert.AlertCommandHandler
import jp.nuits.echomuse.alert.AlertEngine
import jp.nuits.echomuse.alert.InMemoryAlertStore
import jp.nuits.echomuse.alert.SystemAlertClock
import jp.nuits.echomuse.alert.runOverSdk
import jp.nuits.muse.audio.AndroidSoundPlayer
import jp.nuits.muse.audio.SoundPlayer
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.SavedPairing
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Who may command the alerts of [EchoMuseRuntime], what clears them, and who gets the speaker. */
class RuntimeAlertsTest {
    private val dir: File = Files.createTempDirectory("runtime-alerts").toFile()
    private val store = GadgetStateStore(dir)
    private val engine = AlertEngine(InMemoryAlertStore(), SystemAlertClock)
    private val players = mutableListOf<FakePlayer>()

    private class FakePlayer(val onPlay: () -> Unit = {}) : SoundPlayer, Closeable {
        override var state = SoundPlayer.State.IDLE
        override suspend fun play(mp3: ByteArray, limitMs: Int): Int {
            onPlay()
            if (state == SoundPlayer.State.CLOSED) throw CommandFailure("interrupted", "Sound was stopped")
            state = SoundPlayer.State.BUSY
            return mp3.size
        }

        override fun close() {
            state = SoundPlayer.State.CLOSED
        }
    }

    @Before fun setUp() {
        pair("owner")
        EchoMuseRuntime.attachStoreForTest(
            store,
            dir,
            EchoMuseUiState(hasSdkToken = true, isPaired = true, pairedOwnerKey = "owner"),
        )
        EchoMuseRuntime.attachAlertsForTest(engine)
        EchoMuseRuntime.soundPlayerFactory = { FakePlayer().also { players += it } }
    }

    @After fun tearDown() {
        EchoMuseRuntime.attachAlertsForTest(null)
        EchoMuseRuntime.attachStoreForTest(null, null, EchoMuseUiState())
        EchoMuseRuntime.soundPlayerFactory = ::AndroidSoundPlayer
        dir.deleteRecursively()
    }

    private fun pair(owner: String) = store.saveNewPairing(
        SavedPairing("access", "refresh", "device", owner, "", "", "", 0, "", "gadget-123456", pairingId = owner),
    )

    /** What Muse gets back for a command sent on [owner]'s link. */
    private fun send(owner: String, name: String, params: String = "{}"): JSONObject {
        val commands = EchoMuseRuntime.buildDeviceCommands(
            session = LinkSession("localhost", "vm", "token", EchoMuseRuntime.buildDeviceDescription("test")),
            ownerKey = owner,
            player = EchoMuseRuntime.runtimeSoundPlayer,
        )
        return runOverSdk(commands.first { it.name == name }, params)
    }

    private fun JSONObject.errorCode() = getJSONObject("error").getString("code")

    /** Also during a call, where Muse may be slow to say it. */
    @Test fun aTimerSetByMuseIsConfirmedOnScreen() {
        send("owner", "timer.start", """{"seconds":180}""")
        val notice = EchoMuseRuntime.state.value.notice
        assertEquals("3分のタイマーを開始しました", notice?.text)
        send("owner", "timer.list")
        send("owner", "timer.start", """{"seconds":0}""")
        send("other", "timer.start", """{"seconds":60}""")
        assertEquals("nothing else is confirmed", notice, EchoMuseRuntime.state.value.notice)
    }

    @Test fun theLogHoldsNoTextsOfTheUser() {
        val summary = AlertCommandHandler.summarize(
            JSONObject("""{"label":"薬の","seconds":180,"timers":[{"label":"薬"}],"confirm_ja":"薬"}"""),
        )
        for (part in listOf("label=<2 chars>", "seconds=180", "timers=[1]")) assertTrue(summary, part in summary)
        assertFalse(summary, "薬" in summary)
        assertEquals(
            "ambiguous: multiple timers match label '…'; specify id or all=true",
            AlertCommandHandler.summarize(CommandFailure("ambiguous", "multiple timers match label '薬's'; specify id or all=true")),
        )
    }

    private fun play() = runBlocking { EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(1, 2), 1_000) }

    private fun setLocalAlarmAndTimer() {
        assertTrue(send("owner", "alarm.set", """{"time":"07:00","label":"起床"}""").getBoolean("ok"))
        assertTrue(send("owner", "timer.start", """{"seconds":600}""").getBoolean("ok"))
        val shown = EchoMuseRuntime.state.value.alertSnapshot
        assertEquals(1, shown.alarms.size)
        assertEquals(1, shown.timers.size)
    }

    @Test fun onlyTheCurrentOwnerCommandsTheAlerts() {
        setLocalAlarmAndTimer()
        for (name in listOf("alarm.list", "timer.list", "alert.dismiss")) {
            assertEquals("unpaired", send("other", name).errorCode())
        }
        // The check within the lock holds even for a caller that skipped the first one.
        for (owner in listOf("other", null)) {
            val failure = assertThrows(CommandFailure::class.java) {
                EchoMuseRuntime.executeDeviceCommand("alarm.cancel", JSONObject().put("all", true), owner)
            }
            assertEquals("unpaired", failure.code)
        }
        assertEquals(1, engine.listAlarms().size)
    }

    @Test fun healthReportsTheAlerts() {
        setLocalAlarmAndTimer()
        val health = send("owner", "echomuse.health").getJSONObject("payload")
        assertEquals(1, health.getInt("active_timers_count"))
        assertEquals(1, health.getInt("active_alarms_count"))
        assertTrue(health.getString("next_alarm_iso").contains("T07:00"))
        assertTrue(health.getString("now_iso").isNotEmpty())
        assertFalse(health.has("ok"))
    }

    @Test fun aRemoteUnpairingKeepsTheLocalAlerts() {
        setLocalAlarmAndTimer()
        assertTrue(store.unpairIfOwner("owner"))
        EchoMuseRuntime.handleAuthUnpaired("remote_unpair", "解除されました")
        assertFalse(EchoMuseRuntime.state.value.isPaired)
        assertEquals(1, EchoMuseRuntime.state.value.alertSnapshot.alarms.size)
        assertEquals(1, engine.listTimers().size)
        assertEquals("unpaired", send("owner", "alarm.list").errorCode())
    }

    @Test fun aNewOwnerKeepsTheLocalAlerts() {
        setLocalAlarmAndTimer()
        pair("next")
        EchoMuseRuntime.handleProvisionCommitted()
        assertEquals("next", EchoMuseRuntime.state.value.pairedOwnerKey)
        assertEquals("unpaired", send("owner", "alarm.cancel", """{"all":true}""").errorCode())
        assertEquals(1, send("next", "alarm.list").getJSONObject("payload").getInt("count"))
        assertEquals(1, engine.listTimers().size)
    }

    @Test fun unpairingOnTheDeviceClearsThem() {
        setLocalAlarmAndTimer()
        EchoMuseRuntime.unpairDevice()
        assertTrue(engine.listAlarms().isEmpty() && engine.listTimers().isEmpty())
        assertTrue(EchoMuseRuntime.state.value.alertSnapshot.alarms.isEmpty())
    }

    @Test fun aRingingAlertTakesTheSpeakerFromSoundPlay() {
        assertEquals(2, play())
        assertEquals(SoundPlayer.State.BUSY, players.single().state)

        assertTrue(send("owner", "alert.notify", """{"title":"火の元","urgent":true}""").getBoolean("ok"))
        assertTrue(EchoMuseRuntime.audioCoordinator.isAlertRinging())
        assertEquals(SoundPlayer.State.CLOSED, players.single().state)
        assertEquals("busy", send("owner", "sound.play", """{"path":"a.mp3"}""").errorCode())
        assertEquals("busy", assertThrows(CommandFailure::class.java) { play() }.code)
        assertEquals("no player may be created meanwhile", 1, players.size)

        assertEquals(1, send("owner", "alert.dismiss").getJSONObject("payload").getInt("dismissed_count"))
        assertEquals(SoundPlayer.State.IDLE, EchoMuseRuntime.runtimeSoundPlayer.state)
        assertEquals(2, play())
        assertEquals(2, players.size)
    }

    @Test fun anAlertDuringThePreparationOfASoundWins() {
        EchoMuseRuntime.soundPlayerFactory = {
            FakePlayer(onPlay = { EchoMuseRuntime.postAlertNotification("火の元", urgent = true) })
        }
        assertEquals("busy", assertThrows(CommandFailure::class.java) { play() }.code)
    }

    @Test fun aSilentReminderLeavesSoundPlayAlone() {
        play()
        assertTrue(send("owner", "alert.notify", """{"title":"買い出し","chime":false}""").getBoolean("ok"))
        assertEquals(SoundPlayer.State.BUSY, players.single().state)
    }
}

package jp.nuits.echomuse.service

import java.io.File
import java.nio.file.Files
import jp.nuits.echomuse.wakeword.WakeWordSettings
import jp.nuits.echomuse.wakeword.WakeWordSettingsStore
import jp.nuits.echomuse.wakeword.museNameToKeep
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.SavedPairing
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long the name the Muse was last known by, which is the Japanese wake word, stays with [EchoMuseRuntime]. */
class RuntimeMuseNameTest {
    private val dir: File = Files.createTempDirectory("runtime-name").toFile()
    private val store = GadgetStateStore(dir)
    private val settings = WakeWordSettingsStore(dir)

    @After fun tearDown() {
        EchoMuseRuntime.attachStoreForTest(null, null, EchoMuseUiState())
        dir.deleteRecursively()
    }

    private fun pair(owner: String) = store.saveNewPairing(
        SavedPairing("access", "refresh", "device", owner, "", "", "", 0, "", "gadget-123456", pairingId = owner),
    )

    /** What a start of the app does: the state is new, the files are as they were left. */
    private fun restart() {
        EchoMuseRuntime.attachStoreForTest(store, dir, EchoMuseUiState())
        EchoMuseRuntime.refreshStateFromDisk()
    }

    private fun startPairedAs(owner: String) {
        pair(owner)
        settings.save(WakeWordSettings(customKana = "もも", lastSyncedMuseName = "きなこ"))
        restart()
    }

    private fun shown() = EchoMuseRuntime.state.value

    private fun assertForgotten() {
        assertEquals("Muse", shown().museName)
        assertEquals("", settings.load().lastSyncedMuseName)
        assertEquals("the user's own reading stays", "もも", settings.load().customKana)
    }

    @Test fun theNameSurvivesARestart() {
        startPairedAs("owner")
        assertEquals("きなこ", shown().museName)
        assertEquals("きなこ", shown().wakeWord.phrase)
        assertEquals("きなこ 接続待機中", shown().linkStatusText)
        EchoMuseRuntime.handleProvisionCommitted()
        restart()
        assertEquals("きなこ", shown().museName)
        assertEquals("きなこ", settings.load().lastSyncedMuseName)
    }

    @Test fun anotherOwnerDoesNotInheritTheName() {
        startPairedAs("owner")
        pair("next")
        EchoMuseRuntime.handleProvisionCommitted()
        assertEquals("next", shown().pairedOwnerKey)
        assertForgotten()
    }

    @Test fun unpairingForgetsTheName() {
        startPairedAs("owner")
        EchoMuseRuntime.unpairDevice()
        assertForgotten()
    }

    @Test fun aRemoteUnpairingForgetsTheName() {
        startPairedAs("owner")
        assertTrue(store.unpairIfOwner("owner"))
        EchoMuseRuntime.handleAuthUnpaired("remote_unpair", "解除されました")
        assertFalse(shown().isPaired)
        assertForgotten()
    }

    private fun registered(name: String?, owner: String = "owner") {
        val session = LinkSession("localhost", "vm", "token", EchoMuseRuntime.buildDeviceDescription("test"))
        openForTest(session)
        EchoMuseRuntime.handleControlRegistered(
            ownerKey = owner,
            pairingUsername = "",
            vmId = "vm",
            vmAuthToken = "token",
            noiseHost = "localhost",
            apiRoot = "http://localhost:1",
            session = session,
            resolvedMuseName = name,
            sessionSeq = ++seq,
        )
    }

    private var seq = 1_000L

    /** Only a server opens a link; the SDK has no other way in. */
    private fun openForTest(session: LinkSession) {
        fun field(name: String) = LinkSession::class.java.getDeclaredField(name).apply { isAccessible = true }
        field("transportActive").setBoolean(session, true)
        @Suppress("UNCHECKED_CAST")
        (field("transportReady").get(session) as CompletableDeferred<Unit>).complete(Unit)
        assertTrue(session.isReadyAndOpen)
    }

    @Test fun aLinkThatDoesNotKnowTheNameYetKeepsIt() {
        startPairedAs("owner")
        for (unknown in listOf(null, "", "  ")) {
            registered(unknown)
            assertTrue(shown().linkConnected)
            assertEquals("きなこ 接続済み", shown().linkStatusText)
            assertEquals("きなこ", shown().wakeWord.phrase)
            assertEquals("きなこ", settings.load().lastSyncedMuseName)
        }
        registered("さくら")
        assertEquals("さくら", shown().museName)
        assertEquals("さくら", shown().wakeWord.phrase)
        assertEquals("さくら", settings.load().lastSyncedMuseName)
    }

    @Test fun aLinkOfAFormerOwnerChangesNothing() {
        startPairedAs("owner")
        registered("さくら", owner = "former")
        assertEquals("きなこ", shown().museName)
        assertEquals("きなこ", settings.load().lastSyncedMuseName)
    }

    @Test fun whichNameToKeep() {
        assertEquals("さくら", museNameToKeep("きなこ", "owner", "owner", " さくら "))
        assertEquals("さくら", museNameToKeep("きなこ", "owner", "next", "さくら"))
        assertEquals("きなこ", museNameToKeep("きなこ", "owner", "owner", null))
        assertEquals("きなこ", museNameToKeep("きなこ", "", "owner", ""))
        assertEquals("", museNameToKeep("きなこ", "owner", "next", null))
        assertEquals("", museNameToKeep("きなこ", "owner", "", "さくら"))
    }
}

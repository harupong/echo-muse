package jp.nuits.echomuse.wakeword

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import jp.nuits.muse.protocol.GadgetStateStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordStorageTest {
    private val dir: File = Files.createTempDirectory("wakeword").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun defaults() {
        val settings = WakeWordSettingsStore(dir).load()
        assertEquals(WakeWordSettings(WakeWordEngineType.CHIBI_KANA, true, "", emptyList(), ""), settings)
    }

    @Test
    fun settingsSurviveARestart() {
        val saved = WakeWordSettings(WakeWordEngineType.HEY_MUSE, false, "きなこ", listOf("キナゴ", "ヒナコ"), "黄粉", KanaSensitivity.HIGH)
        WakeWordSettingsStore(dir).save(saved)
        assertEquals(saved, WakeWordSettingsStore(dir).load())
        assertEquals(listOf("wakeword_settings.json"), dir.list()!!.toList())
    }

    @Test
    fun damagedFilesGiveDefaults() {
        val file = File(dir, "wakeword_settings.json")
        file.writeText("{\"engine\":")
        assertEquals(WakeWordSettings(), WakeWordSettingsStore(dir).load())
        file.writeText("""{"engine":"other","lastSyncedMuseName":"きなこ"}""")
        assertEquals(WakeWordSettings(lastSyncedMuseName = "きなこ"), WakeWordSettingsStore(dir).load())
        file.writeText("""{"kanaSensitivity":"extreme","customKana":"もも"}""")
        assertEquals(WakeWordSettings(customKana = "もも"), WakeWordSettingsStore(dir).load())
    }

    @Test
    fun unpairingKeepsTheSettings() {
        val store = GadgetStateStore(dir)
        WakeWordSettingsStore(dir).save(WakeWordSettings(customKana = "もも"))
        store.unpair()
        assertEquals("もも", WakeWordSettingsStore(dir).load().customKana)
    }

    private val model = ByteArray(1_000) { it.toByte() }
    private val target get() = File(dir, "sub/model.gguf")

    @Test
    fun modelIsUnpackedOnce() {
        var opened = 0
        val open = { opened += 1; ByteArrayInputStream(model) }
        assertEquals(target, ChibiModelStore.ensure(target, 1_000, open))
        assertEquals(target, ChibiModelStore.ensure(target, 1_000, open))
        assertEquals(1, opened)
        assertArrayEquals(model, target.readBytes())
        assertEquals(1, target.parentFile!!.list()!!.size)
    }

    @Test
    fun modelOfAnotherSizeIsReplaced() {
        target.parentFile!!.mkdirs()
        target.writeBytes(ByteArray(10))
        ChibiModelStore.ensure(target, 1_000) { ByteArrayInputStream(model) }
        assertArrayEquals(model, target.readBytes())
    }

    @Test
    fun aPartialCopyNeverTakesItsPlace() {
        assertThrows(IOException::class.java) {
            ChibiModelStore.ensure(target, 1_000) { ByteArrayInputStream(model, 0, 600) }
        }
        assertFalse(target.exists())
        assertTrue(target.parentFile!!.list()!!.isEmpty())
    }

    @Test
    fun withoutABundledModelOneInPlaceIsUsed() {
        val open = { throw IOException("no asset") }
        assertNull(ChibiModelStore.ensure(target, null, open))
        target.parentFile!!.mkdirs()
        target.writeBytes(model)
        assertEquals(target, ChibiModelStore.ensure(target, null, open))
    }
}

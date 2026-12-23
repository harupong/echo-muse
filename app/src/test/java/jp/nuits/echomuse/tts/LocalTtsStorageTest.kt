package jp.nuits.echomuse.tts

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTtsStorageTest {
    private val dir: File = Files.createTempDirectory("tts").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun offUnlessSwitchedOn() {
        assertEquals(LocalTtsSettings(enabled = false, voice = ""), LocalTtsSettingsStore(dir).load())
        File(dir, "tts_settings.json").writeText("{\"enabled\":")
        assertFalse(LocalTtsSettingsStore(dir).load().enabled)
        LocalTtsSettingsStore(dir).save(LocalTtsSettings(true, "mio"))
        assertEquals(LocalTtsSettings(true, "mio"), LocalTtsSettingsStore(dir).load())
    }

    private fun bytes(name: String) = name.repeat(100).toByteArray()
    private fun asset(name: String) = TtsModelAsset(
        name, "https://models/$name", bytes(name).size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(bytes(name)).joinToString("") { "%02x".format(it) },
    )

    private val names = TtsModelStore.ASSETS.map { it.name }
    private val opened = mutableListOf<String>()
    private var served: (String) -> ByteArray = ::bytes
    private var voices: (File) -> List<String>? = { if (it.name == TtsModelStore.CUSTOM_VOICE) listOf("haha") else listOf("yamato", "mio") }
    private val store = TtsModelStore(dir, names.map(::asset), { voices(it) }) { url ->
        opened += url.substringAfterLast('/')
        ByteArrayInputStream(served(opened.last()))
    }

    @Test
    fun modelsAreFetchedOnceAndTellTheirVoices() {
        assertEquals(TtsModelState.Missing(names), store.inspect())
        val progress = mutableListOf<Int>()
        store.download(progress::add)
        assertEquals(100, progress.last())
        assertEquals(progress.sorted(), progress)
        assertEquals(names.toSet(), dir.list()!!.toSet())
        names.forEach { assertArrayEquals(bytes(it), File(dir, it).readBytes()) }
        val ready = store.inspect() as TtsModelState.Ready
        assertEquals(listOf("yamato", "mio"), ready.voices)
        store.download {}
        assertEquals(names, opened)
    }

    @Test
    fun aWrongFileIsNotKept() {
        for (wrong in listOf<(String) -> ByteArray>({ bytes(it).also { b -> b[5] = 0 } }, { bytes(it) + 1 }, { bytes(it).copyOf(10) })) {
            served = wrong
            assertThrows(IOException::class.java) { store.download {} }
            assertEquals(0, dir.list()!!.size)
        }
    }

    @Test
    fun halfACopyCountsAsMissing() {
        store.download {}
        File(dir, names[0]).writeBytes(ByteArray(3))
        assertEquals(TtsModelState.Missing(names.take(1)), store.inspect())
    }

    @Test
    fun aVoiceOfOnesOwnTakesThePlaceOfThePublishedOne() {
        store.download {}
        val custom = File(dir, TtsModelStore.CUSTOM_VOICE)
        custom.writeBytes(ByteArray(3))
        File(dir, TtsModelStore.VOICE.name).delete()
        val ready = store.inspect() as TtsModelState.Ready
        assertEquals(custom, ready.files.voice)
        assertTrue(ready.custom)
        // The voice chosen before is not in it.
        assertEquals("haha", LocalTtsStatus(LocalTtsSettings(true, "mio"), ready).voice)
        voices = { null }
        assertTrue(store.inspect() is TtsModelState.Failed)
    }

    @Test
    fun theChosenVoiceIsKeptWhileTheModelHasIt() {
        store.download {}
        val ready = store.inspect()
        assertEquals("mio", LocalTtsStatus(LocalTtsSettings(true, "mio"), ready).voice)
        assertEquals("yamato", LocalTtsStatus(LocalTtsSettings(true, ""), ready).voice)
        assertEquals("", LocalTtsStatus(LocalTtsSettings(true, "mio")).voice)
    }
}

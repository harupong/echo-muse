package jp.nuits.echomuse.tts

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VmTtsProbeTest {
    private val wav = "RIFF".toByteArray() + ByteArray(100)

    @Test
    fun uploadsTheTextAndAsksUntilTheWavIsThere() = runBlocking {
        var body = ""
        var asked = 0
        val probe = VmTtsProbe(newId = { "id-1" }) { method, path, type, bytes ->
            if (method == "POST") {
                assertEquals("/fs/upload", path)
                assertEquals("multipart/form-data; boundary=echo-muse-id-1", type)
                body = String(bytes)
                200 to ByteArray(0)
            } else {
                assertEquals("/fs/raw/workspace/japanese-tts-server/spool/out/id-1.wav", path)
                if (++asked < 3) 404 to ByteArray(0) else 200 to wav
            }
        }
        val timing = probe.synthesize("こんにちは")
        assertEquals(3, timing.polls)
        assertEquals(wav.size, timing.bytes)
        assertTrue(body.contains("name=\"path\"\r\n\r\nworkspace/japanese-tts-server/spool/in/id-1.json\r\n"))
        assertTrue(body.contains("\r\n\r\n{\"text\":\"こんにちは\"}\r\n--echo-muse-id-1--\r\n"))
    }

    @Test
    fun failsWhenTheUploadIsRefused() {
        val probe = VmTtsProbe { method, _, _, _ -> (if (method == "POST") 403 else 404) to ByteArray(0) }
        assertThrows(IOException::class.java) { runBlocking { probe.synthesize("あ") } }
    }
}

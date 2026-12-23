package jp.nuits.echomuse.tts

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Measures how long speech takes that the Muse VM synthesizes: the text goes up as a file with `POST /fs/upload`, a
 * service on the VM turns it into a WAV, and `GET /fs/raw/` is asked for that until it is there.
 */
class VmTtsProbe(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val request: suspend (method: String, path: String, contentType: String?, body: ByteArray) -> Pair<Int, ByteArray>,
) {
    /** [totalMs] is from before the upload until the whole WAV is here. */
    data class Timing(val uploadMs: Long, val totalMs: Long, val polls: Int, val bytes: Int)

    /** The time of one request for a file that does not exist. */
    suspend fun roundTrip(): Long {
        val start = nowMs()
        val status = request("GET", "/fs/raw/$OUT/${newId()}.wav", null, ByteArray(0)).first
        if (status != 404) throw IOException("a missing file: HTTP $status")
        return nowMs() - start
    }

    suspend fun synthesize(text: String): Timing = coroutineScope {
        val id = newId()
        val boundary = "echo-muse-$id"
        val body = uploadBody(boundary, "$IN/$id.json", JSONObject().put("text", text).toString().toByteArray())
        val start = nowMs()
        val upload = async {
            val status = request("POST", "/fs/upload", "multipart/form-data; boundary=$boundary", body).first
            if (status !in 200..299) throw IOException("upload: HTTP $status")
            nowMs() - start
        }
        var polls = 0
        val wav = withTimeout(TIMEOUT_MS) {
            while (true) {
                polls++
                val (status, bytes) = request("GET", "/fs/raw/$OUT/$id.wav", null, ByteArray(0))
                if (status == 200) return@withTimeout bytes
                if (status != 404) throw IOException("download: HTTP $status")
                delay(POLL_MS)
            }
            @Suppress("UNREACHABLE_CODE")
            ByteArray(0)
        }
        val totalMs = nowMs() - start
        if (wav.size <= WAV_HEADER_BYTES || String(wav, 0, 4, Charsets.US_ASCII) != "RIFF") throw IOException("not a WAV")
        Timing(upload.await(), totalMs, polls, wav.size)
    }

    companion object {
        private const val SPOOL = "workspace/japanese-tts-server/spool"
        private const val IN = "$SPOOL/in"
        private const val OUT = "$SPOOL/out"
        private const val POLL_MS = 20L
        private const val TIMEOUT_MS = 15_000L
        private const val WAV_HEADER_BYTES = 44

        internal fun uploadBody(boundary: String, path: String, file: ByteArray): ByteArray {
            fun field(name: String, value: String) =
                "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
            val head = field("path", path) + field("overwrite", "false") + field("create_parent", "false") +
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"data\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
            return head.toByteArray() + file + "\r\n--$boundary--\r\n".toByteArray()
        }
    }
}

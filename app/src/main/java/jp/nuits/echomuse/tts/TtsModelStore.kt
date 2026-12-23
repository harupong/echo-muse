package jp.nuits.echomuse.tts

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The files a call is spoken with. */
data class TtsModelFiles(val yomi: File, val voice: File, val words: File)

/** A published file, pinned to one revision. */
data class TtsModelAsset(val name: String, val url: String, val bytes: Long, val sha256: String)

/**
 * The models of the local voice in [dir], `files/musegadget/tts`. They are not in the APK: [download] fetches them, or
 * they are put there by hand. A voice model of one's own (chibi-tts's `add-voice`) goes beside them as [CUSTOM_VOICE]
 * and is used instead of the published one for as long as it is there.
 */
class TtsModelStore(
    private val dir: File,
    private val assets: List<TtsModelAsset> = ASSETS,
    private val listVoices: (File) -> List<String>? = ::voicesOf,
    private val open: (String) -> InputStream = ::openUrl,
) {
    private val custom = File(dir, CUSTOM_VOICE)

    /** Looks at the files, and reads the voices' names from the voice model. */
    fun inspect(): TtsModelState {
        val voice = custom.takeIf { it.length() > 0 }
        val missing = missing().map { it.name }
        if (missing.isNotEmpty()) return TtsModelState.Missing(missing)
        val files = TtsModelFiles(File(dir, YOMI.name), voice ?: File(dir, VOICE.name), File(dir, WORDS.name))
        val voices = listVoices(files.voice)
        if (voices.isNullOrEmpty()) return TtsModelState.Failed("${files.voice.name} を読み込めません", canDownload = false)
        return TtsModelState.Ready(files, voices, custom = voice != null)
    }

    /** Also those of another size, such as half a copy. */
    private fun missing(): List<TtsModelAsset> =
        assets.filter { File(dir, it.name).length() != it.bytes && !(it.name == VOICE.name && custom.length() > 0) }

    /** Fetches what is missing. A file takes its name only once it is complete and its SHA-256 right. */
    fun download(onProgress: (Int) -> Unit) {
        val wanted = missing()
        val total = wanted.sumOf { it.bytes }
        var before = 0L
        dir.mkdirs()
        for (asset in wanted) {
            fetch(asset) { onProgress(((before + it) * 100 / total).toInt()) }
            before += asset.bytes
        }
    }

    private fun fetch(asset: TtsModelAsset, onBytes: (Long) -> Unit) {
        val tmp = File(dir, ".${asset.name}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        try {
            FileOutputStream(tmp).use { out ->
                open(asset.url).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        count += read
                        if (count > asset.bytes) throw IOException("${asset.name} is larger than ${asset.bytes} bytes")
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                        onBytes(count)
                    }
                }
                out.fd.sync()
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha256 != asset.sha256) throw IOException("${asset.name}: $count bytes with SHA-256 $sha256, not ${asset.sha256}")
            if (!tmp.renameTo(File(dir, asset.name))) throw IOException("Could not rename $tmp")
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val TAG = "ChibiTts"
        private const val HUB = "https://huggingface.co/simulacra-inc"
        private const val YOMI_REVISION = "d76d99c3c193db5bdd3086cb1723e80fb70749fd"
        private const val VOICE_REVISION = "f1d97065f3bd87586e2af41aef24e9acc8569c95"

        const val CUSTOM_VOICE = "custom-voice.gguf"

        /** Reads Japanese text: its pronunciation and pitch accent. */
        val YOMI = TtsModelAsset(
            "chibi-yomi-int4.gguf",
            "$HUB/chibi-yomi/resolve/$YOMI_REVISION/chibi-runtime/chibi-yomi-int4.gguf",
            6_764_960,
            "a3257c28c7c8666c9918bcd59e9865098d94382af58bb515198816bade85a873",
        )

        /** Speaks what [YOMI] has read. */
        val VOICE = TtsModelAsset(
            "chibi-tts-int4.gguf",
            "$HUB/chibi-tts/resolve/$VOICE_REVISION/chibi-runtime/chibi-tts-int4.gguf",
            3_100_096,
            "1679d028b8a70e3fe5838b1b96be94ec3f97dd375dfd7122b038b9cdd1004fe2",
        )

        /** English words in kana, without which [YOMI] misreads many of them. */
        val WORDS = TtsModelAsset(
            "words.tsv",
            "$HUB/chibi-yomi/resolve/$YOMI_REVISION/words.tsv",
            193_974,
            "81fe65501b38d1428b8b23b721163d4cd80a2add9789f30fa1b66f799c0e5c3e",
        )
        val ASSETS = listOf(YOMI, VOICE, WORDS)

        private fun voicesOf(file: File): List<String>? = try {
            ChibiTtsNative.nativeListVoices(file.path)?.split('\n')?.filter { it.isNotBlank() }
        } catch (e: LinkageError) {
            Log.e(TAG, "libchibi_tts.so is unavailable", e)
            null
        }

        private fun openUrl(url: String): InputStream {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                connection.disconnect()
                throw IOException("HTTP $status")
            }
            return connection.inputStream
        }
    }
}

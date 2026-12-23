package jp.nuits.echomuse.tts

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.json.JSONObject

data class LocalTtsSettings(
    /** Voice calls are spoken by this device's own voice instead of Muse's. */
    val enabled: Boolean = false,
    /** A name from the voice model; empty for its first. */
    val voice: String = "",
)

/** Keeps [LocalTtsSettings] in `tts_settings.json`, beside the wake word's. */
class LocalTtsSettingsStore(private val dir: File) {
    private val file = File(dir, "tts_settings.json")

    /** The saved settings; defaults for whatever is missing or damaged. */
    @Synchronized
    fun load(): LocalTtsSettings {
        val obj = try {
            JSONObject(file.readText())
        } catch (_: Exception) {
            return LocalTtsSettings()
        }
        return LocalTtsSettings(enabled = obj.optBoolean("enabled", false), voice = obj.optString("voice", ""))
    }

    /** Replaces the file in one step, so that a power cut leaves either the old or the new settings. */
    @Synchronized
    fun save(settings: LocalTtsSettings) {
        val obj = JSONObject().put("enabled", settings.enabled).put("voice", settings.voice)
        dir.mkdirs()
        val tmp = File(dir, ".${file.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use {
                it.write(obj.toString(2).toByteArray())
                it.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }
}

/** What the settings screen shows and a call goes by. */
data class LocalTtsStatus(
    val settings: LocalTtsSettings = LocalTtsSettings(),
    val models: TtsModelState = TtsModelState.Unknown,
) {
    val voices: List<String>
        get() = (models as? TtsModelState.Ready)?.voices.orEmpty()

    /** The voice to speak with: the chosen one while the model has it. */
    val voice: String
        get() = settings.voice.takeIf { it in voices } ?: voices.firstOrNull().orEmpty()

    val canDownload: Boolean
        get() = models is TtsModelState.Missing || (models as? TtsModelState.Failed)?.canDownload == true

    fun describe(): String = when (models) {
        TtsModelState.Unknown -> "音声モデルを確認中…"
        is TtsModelState.Missing ->
            "⚠ 音声モデルがありません（${models.names.joinToString("、")}）。今は Muse の元の声で話します"
        is TtsModelState.Downloading -> "音声モデルをダウンロード中… ${models.percent}%"
        is TtsModelState.Failed -> "⚠ ${models.message}。今は Muse の元の声で話します"
        is TtsModelState.Ready ->
            (if (models.custom) "追加した音声モデルを使用" else "準備完了") + "（音声通話だけ・次の通話から）"
    }
}

sealed interface TtsModelState {
    /** Not looked at: nothing is while the local voice is off. */
    data object Unknown : TtsModelState

    data class Missing(val names: List<String>) : TtsModelState

    data class Downloading(val percent: Int) : TtsModelState

    data class Failed(val message: String, val canDownload: Boolean) : TtsModelState

    /** [custom] if the voices are those of a file put there by hand. */
    data class Ready(val files: TtsModelFiles, val voices: List<String>, val custom: Boolean) : TtsModelState
}

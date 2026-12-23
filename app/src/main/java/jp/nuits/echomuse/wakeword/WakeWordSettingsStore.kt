package jp.nuits.echomuse.wakeword

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Keeps [WakeWordSettings] in `wakeword_settings.json`, beside the pairing files of the SDK's `GadgetStateStore`. */
class WakeWordSettingsStore(private val dir: File) {
    private val file = File(dir, "wakeword_settings.json")

    /** The saved settings; defaults for whatever is missing or damaged. */
    @Synchronized
    fun load(): WakeWordSettings {
        val defaults = WakeWordSettings()
        val obj = try {
            JSONObject(file.readText())
        } catch (_: Exception) {
            return defaults
        }
        val aliases = obj.optJSONArray("customAliases")
        return WakeWordSettings(
            engine = WakeWordEngineType.fromCode(obj.optString("engine")) ?: defaults.engine,
            followMuseName = obj.optBoolean("followMuseName", defaults.followMuseName),
            customKana = obj.optString("customKana", ""),
            customAliases = (0 until (aliases?.length() ?: 0)).map { aliases!!.optString(it) }.filter { it.isNotBlank() },
            lastSyncedMuseName = obj.optString("lastSyncedMuseName", ""),
            kanaSensitivity = KanaSensitivity.fromCode(obj.optString("kanaSensitivity")) ?: defaults.kanaSensitivity,
        )
    }

    /** Replaces the file in one step, so that a power cut leaves either the old or the new settings. */
    @Synchronized
    fun save(settings: WakeWordSettings) {
        val obj = JSONObject()
            .put("engine", settings.engine.code)
            .put("followMuseName", settings.followMuseName)
            .put("customKana", settings.customKana)
            .put("customAliases", JSONArray(settings.customAliases))
            .put("lastSyncedMuseName", settings.lastSyncedMuseName)
            .put("kanaSensitivity", settings.kanaSensitivity.code)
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

/**
 * The Muse name to keep for [owner]. [savedOwner] is whose name [saved] is, empty when it was read from disk and
 * so belongs to whoever is paired. A [resolved] name wins; without one, only the same owner keeps the old name.
 */
internal fun museNameToKeep(saved: String, savedOwner: String, owner: String, resolved: String?): String {
    if (owner.isEmpty()) return ""
    val name = resolved?.trim().orEmpty()
    return when {
        name.isNotEmpty() -> name
        savedOwner.isEmpty() || savedOwner == owner -> saved
        else -> ""
    }
}

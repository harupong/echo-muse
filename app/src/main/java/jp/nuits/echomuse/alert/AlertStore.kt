package jp.nuits.echomuse.alert

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Raw persisted alert state: timers before re-anchoring to the current boot's monotonic clock,
 * plus wall-clock alarms.
 */
data class PersistedAlertState(
    val timers: List<PersistedTimerRecord> = emptyList(),
    val alarms: List<AlarmEntry> = emptyList(),
)

interface AlertPersistence {
    fun load(): PersistedAlertState

    /** Persists timers and alarms together in one atomic write. */
    fun save(timers: List<TimerEntry>, alarms: List<AlarmEntry>)

    fun loadTimers(): List<PersistedTimerRecord> = load().timers

    fun loadAlarms(): List<AlarmEntry> = load().alarms
}

internal fun TimerEntry.toPersistedRecord(): PersistedTimerRecord = PersistedTimerRecord(
    id = id,
    label = label,
    durationSec = durationSec,
    createdAtEpochMs = createdAtEpochMs,
    triggerAtEpochMs = triggerAtEpochMs,
    triggerAtElapsedMs = triggerAtElapsedMs,
    bootId = bootId,
    alertKind = alertKind,
)

class InMemoryAlertStore : AlertPersistence {
    private var state: PersistedAlertState = PersistedAlertState()

    override fun load(): PersistedAlertState = state

    override fun save(timers: List<TimerEntry>, alarms: List<AlarmEntry>) {
        state = PersistedAlertState(
            timers = timers.map { it.toPersistedRecord() },
            alarms = alarms.toList(),
        )
    }
}

/**
 * Stores `alerts.json` (version 3: `timers` + `alarms`). Files written by v1/v2 (timers only,
 * no `alarms` key, no `alert_kind`) still load: missing alarms mean none, missing kind means TIMER.
 */
class FileAlertStore(private val dir: File) : AlertPersistence {
    companion object {
        const val FORMAT_VERSION = 3
    }

    private val lock = Any()
    private val alertsFile = File(dir, "alerts.json")

    init {
        dir.mkdirs()
    }

    override fun load(): PersistedAlertState = synchronized(lock) {
        if (!alertsFile.isFile) return PersistedAlertState()
        return try {
            val root = JSONObject(alertsFile.readText(Charsets.UTF_8))
            val timers = root.optJSONArray("timers")?.let { arr ->
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        TimerEntry.fromJson(item)?.let { add(it) }
                    }
                }
            }.orEmpty()
            val alarms = root.optJSONArray("alarms")?.let { arr ->
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        AlarmEntry.fromJson(item)?.let { add(it) }
                    }
                }
            }.orEmpty()
            PersistedAlertState(timers = timers, alarms = alarms)
        } catch (_: Exception) {
            PersistedAlertState()
        }
    }

    override fun save(timers: List<TimerEntry>, alarms: List<AlarmEntry>) = synchronized(lock) {
        val timerArr = JSONArray()
        for (t in timers) {
            timerArr.put(t.toJson())
        }
        val alarmArr = JSONArray()
        for (a in alarms) {
            alarmArr.put(a.toJson())
        }
        val root = JSONObject()
            .put("version", FORMAT_VERSION)
            .put("timers", timerArr)
            .put("alarms", alarmArr)
        writeAtomic(alertsFile, root.toString(2))
    }

    private fun writeAtomic(target: File, content: String) {
        dir.mkdirs()
        val tmp = File(dir, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) {
                    throw IllegalStateException("Failed to move ${tmp.name} to ${target.name}")
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}

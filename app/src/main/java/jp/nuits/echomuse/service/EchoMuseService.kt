package jp.nuits.echomuse.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioRecord
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Surface
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import jp.nuits.echomuse.BuildConfig
import kotlinx.coroutines.withTimeoutOrNull
import jp.nuits.echomuse.alert.ActiveAlert
import jp.nuits.echomuse.alert.AlarmCancelResult
import jp.nuits.echomuse.alert.AlarmEntry
import jp.nuits.echomuse.alert.AlarmSetResult
import jp.nuits.echomuse.alert.AlertAlarmScheduler
import jp.nuits.echomuse.alert.AlertClock
import jp.nuits.echomuse.alert.AlertCommandHandler
import jp.nuits.echomuse.alert.AlertEngine
import jp.nuits.echomuse.alert.AlertErrorCode
import jp.nuits.echomuse.alert.AlertFormatters
import jp.nuits.echomuse.alert.AlertKind
import jp.nuits.echomuse.alert.AlertSnapshot
import jp.nuits.echomuse.alert.FileAlertStore
import jp.nuits.echomuse.alert.SnoozeResult
import jp.nuits.echomuse.alert.SystemAlertClock
import jp.nuits.echomuse.alert.TimerCancelResult
import jp.nuits.echomuse.alert.TimerStartResult
import jp.nuits.echomuse.audio.AlertSoundPlayer
import jp.nuits.echomuse.audio.AndroidMic24kCapture
import jp.nuits.echomuse.audio.CallAudioFocus
import jp.nuits.echomuse.audio.AudioCoordinator
import jp.nuits.echomuse.audio.EarconPlayer
import jp.nuits.echomuse.tts.ChibiSpeechSynthesizer
import jp.nuits.echomuse.tts.LocalTtsSettings
import jp.nuits.echomuse.tts.LocalTtsSettingsStore
import jp.nuits.echomuse.tts.LocalTtsStatus
import jp.nuits.echomuse.tts.TtsModelState
import jp.nuits.echomuse.tts.TtsModelStore
import jp.nuits.echomuse.tts.TtsVoiceSink
import jp.nuits.echomuse.audio.MicStream
import jp.nuits.echomuse.audio.StockAlexa
import jp.nuits.echomuse.ui.MainActivity
import jp.nuits.echomuse.wakeword.ChibiModelStore
import jp.nuits.echomuse.wakeword.ChibiWakeWordDetector
import jp.nuits.echomuse.wakeword.KanaSensitivity
import jp.nuits.echomuse.wakeword.LocalTimerCommand
import jp.nuits.echomuse.wakeword.MuseWakeWord
import jp.nuits.echomuse.wakeword.PreRollFrameBuffer
import jp.nuits.echomuse.wakeword.WakeFollowUpGate
import jp.nuits.echomuse.wakeword.WakeHandoff
import jp.nuits.echomuse.wakeword.WakeVadGate
import jp.nuits.echomuse.wakeword.WakeWordDetector
import jp.nuits.echomuse.wakeword.WakeWordEngineType
import jp.nuits.echomuse.wakeword.WakeWordKana
import jp.nuits.echomuse.wakeword.WakeWordSettings
import jp.nuits.echomuse.wakeword.WakeWordSettingsStore
import jp.nuits.echomuse.wakeword.WakeWordStatus
import jp.nuits.echomuse.wakeword.museNameToKeep
import jp.nuits.muse.audio.AndroidPcm24kTrack
import jp.nuits.muse.audio.AndroidSoundPlayer
import jp.nuits.muse.audio.SoundPlayer
import jp.nuits.muse.audio.soundPlayCommand
import jp.nuits.muse.ble.AndroidBlePairingServer
import jp.nuits.muse.protocol.AuthRejectionGate
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.AvatarSync
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.DeviceDescription
import jp.nuits.muse.protocol.GadgetIdentity
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkOutcome
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.MuseApi
import jp.nuits.muse.protocol.MuseVmEntry
import jp.nuits.muse.protocol.NoiseHeader
import jp.nuits.muse.protocol.Parameter
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.SavedPairing
import jp.nuits.muse.protocol.ServerHosts
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSource
import jp.nuits.muse.rtc.RealtimeVideoCall
import jp.nuits.muse.rtc.VideoCallEvent
import jp.nuits.muse.video.AndroidH264SurfaceDecoder
import jp.nuits.muse.wakeword.WakeSensitivity
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class ScreenStage {
    SETUP,
    STANDBY,
    CALL,
}

enum class CallPhase {
    IDLE,
    CONNECTING,
    WAKING_VM,
    LISTENING,
    THINKING,
    SPEAKING,
}

enum class ErrorSeverity {
    NONE,
    NETWORK_WARNING,
    AUTH_REQUIRED,
}

/** Something to show for a few seconds. [id] tells two notices of the same text apart. */
data class UiNotice(val id: Long, val text: String, val postedAtElapsedMs: Long)

data class EchoMuseUiState(
    val initialized: Boolean = false,
    val hasMicPermission: Boolean = false,
    val bleName: String = "MuseGadget------",
    val nodeId: String = "gadget-------",
    val hasSdkToken: Boolean = false,
    val sdkTokenFingerprint: String = "未設定",
    val sdkTokenMasked: String = "",
    val isPaired: Boolean = false,
    val pairedOwnerKey: String = "",
    val pairedUsername: String = "",
    val museName: String = "Muse",
    val linkConnected: Boolean = false,
    val suspendedVmId: String? = null,
    val linkStatusText: String = "未ペアリング",
    val pairingWindowOpen: Boolean = false,
    val pairingRemainingSec: Int = 0,
    val pairingStatusText: String = "",
    val wakeWordEnabled: Boolean = true,
    val wakeSensitivity: WakeSensitivity = WakeSensitivity.DEFAULT,
    val wakeWord: WakeWordStatus = WakeWordStatus.resolve(WakeWordSettings(), chibiAvailable = true),
    val localTts: LocalTtsStatus = LocalTtsStatus(),
    val wakeListeningActive: Boolean = false,
    /** The wake word was heard, and it is being decided what it leads to. */
    val wakeFollowUpActive: Boolean = false,
    val hardwareMicMuted: Boolean = false,
    val micRms: Int = 0,
    val lastWakeScore: Float = 0f,
    val callPhase: CallPhase = CallPhase.IDLE,
    val transcriptText: String = "",
    val hangupSeconds: Int = 0,
    val pinnedNotice: String = "",
    val nightDimEnabled: Boolean = false,
    val videoCallEnabled: Boolean = false,
    val avatarAssets: AvatarAssets = AvatarAssets(),
    val liveVideoActive: Boolean = false,
    val liveVideoWidth: Int = 0,
    val liveVideoHeight: Int = 0,
    val videoTransport: String = "",
    val errorSeverity: ErrorSeverity = ErrorSeverity.NONE,
    val errorMessage: String = "",
    val setupOverrideStep: Int? = null, // null = automatic, 1 = Token step, 2 = BLE Pairing step
    val postHangupGuardUntilElapsedMs: Long = 0L,
    val alertSnapshot: AlertSnapshot = AlertSnapshot(),
    val notice: UiNotice? = null,
    /** Stock Fire OS: the screen is Alexa's except while Muse is called. */
    val besideAlexa: Boolean = StockAlexa.isPresent,
) {
    internal fun observeVm(owner: String, vmId: String, suspended: Boolean): EchoMuseUiState {
        if (!isPaired || pairedOwnerKey != owner || linkConnected) return this
        // Keep the notice until the control link registers, even if the VM is already starting.
        if (suspendedVmId == vmId) return this
        if (!suspended) return copy(suspendedVmId = null)
        return copy(suspendedVmId = vmId, errorSeverity = ErrorSeverity.NONE, errorMessage = "")
    }

    val effectiveStage: ScreenStage
        get() = when {
            callPhase != CallPhase.IDLE -> ScreenStage.CALL
            setupOverrideStep != null -> ScreenStage.SETUP
            !hasSdkToken || !isPaired -> ScreenStage.SETUP
            else -> ScreenStage.STANDBY
        }

    val effectiveSetupStep: Int
        get() = setupOverrideStep ?: if (!hasSdkToken) 1 else if (!isPaired) 2 else 3
}

@SuppressLint("StaticFieldLeak")
object EchoMuseRuntime {
    private const val TAG = "EchoMuse"
    private val runtimeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled background coroutine exception", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + runtimeExceptionHandler)
    private val _state = MutableStateFlow(EchoMuseUiState())
    val state: StateFlow<EchoMuseUiState> = _state.asStateFlow()
    internal val commandPermissions = CommandPermissions()

    private var appContext: Context? = null
    private var store: GadgetStateStore? = null
    private var storeDir: File? = null
    private val soundPlayerLock = Any()
    private var soundPlayer: SoundPlayer? = null
    internal var soundPlayerFactory: () -> SoundPlayer = ::AndroidSoundPlayer
    private var bleServer: AndroidBlePairingServer? = null
    private var pairingCountdownJob: Job? = null
    private val nextControlSessionSeq = AtomicLong(0L)
    private data class OwnedControlSession(
        val ownerKey: String,
        val session: LinkSession,
        val seq: Long,
    )

    private fun GadgetStateStore.matchesPairing(pairingId: String): Boolean =
        loadPairing()?.pairingId == pairingId

    private fun ringingBusy() = CommandFailure("busy", "A timer or alarm is ringing on the device")

    /**
     * [syncAlertStateLocked] marks the alert as ringing before it closes the player, so that no player
     * outlives that: one is either refused here or closed there.
     */
    private fun obtainSoundPlayer(): SoundPlayer = synchronized(soundPlayerLock) {
        if (audioCoordinator.isAlertRinging()) throw ringingBusy()
        val current = soundPlayer
        if (current != null && current.state != SoundPlayer.State.CLOSED) {
            current
        } else {
            soundPlayerFactory().also { soundPlayer = it }
        }
    }

    internal val runtimeSoundPlayer: SoundPlayer = object : SoundPlayer {
        override val state: SoundPlayer.State
            get() = synchronized(soundPlayerLock) {
                // Refuses the command before the MP3 is downloaded.
                if (audioCoordinator.isAlertRinging()) return@synchronized SoundPlayer.State.BUSY
                soundPlayer?.state?.takeIf { it != SoundPlayer.State.CLOSED } ?: SoundPlayer.State.IDLE
            }

        override suspend fun play(mp3: ByteArray, limitMs: Int): Int =
            try {
                obtainSoundPlayer().play(mp3, limitMs)
            } catch (e: CommandFailure) {
                // An alert that starts while the MP3 is being prepared closes the player.
                throw if (audioCoordinator.isAlertRinging()) ringingBusy() else e
            }
    }

    internal fun closeSoundPlayer() {
        val current = synchronized(soundPlayerLock) {
            soundPlayer.also { soundPlayer = null }
        }
        try {
            (current as? Closeable)?.close()
        } catch (_: Exception) {
        }
    }

    private var linkLoopJob: Job? = null
    private var linkStopDeferred: CompletableDeferred<Unit>? = null
    private val activeControlLink = AtomicReference<OwnedControlSession?>(null)
    @Volatile
    private var activeLinkOwnerKey: String = ""
    @Volatile
    private var avatarSyncOwnerKey: String = ""
    private var tokenRotateJob: Job? = null
    private var audioLoopJob: Job? = null
    private var alertTickerJob: Job? = null
    private val alertWakeChannel = Channel<Unit>(Channel.CONFLATED)
    private val alertSyncLock = Any()

    val audioCoordinator = AudioCoordinator()

    /** Silences Alexa for a call, and gives way when Alexa is called during one. */
    private var callAudioFocus: CallAudioFocus? = null
    private val alertSoundPlayer = AlertSoundPlayer()
    private var alertEngine: AlertEngine? = null
    private var alertCommands: AlertCommandHandler? = null

    private data class AlertSyncEffects(
        val wakeScreen: Boolean = false,
        val preemptCall: Boolean = false,
    )

    private val callLock = Any()
    private var nextCallGen: Long = 0L
    @Volatile
    private var activeCallGen: Long = 0L
    @Volatile
    private var activeCallOwnerKey: String = ""
    private var activeCallJob: Job? = null
    private var activeCallTrack: AndroidPcm24kTrack? = null

    /** Speaks the active voice call in place of Muse's own audio, if the local voice is on. */
    @Volatile
    private var activeCallTts: TtsVoiceSink? = null

    private data class PendingEndCall(
        val ownerKey: String,
        val callId: String,
        val bodyBytes: ByteArray,
        val createdAtElapsedMs: Long,
        var attempts: Int = 0,
    )
    private val pendingEndCallsLock = Any()
    private val pendingEndCalls = ArrayDeque<PendingEndCall>()
    private val endCallFlushMutex = Mutex()

    private data class CachedVmTarget(
        val ownerKey: String,
        val vmId: String,
        val vmAuthToken: String,
        val noiseHost: String,
        val apiRoot: String,
        val cachedAtElapsedMs: Long,
    )

    private class PrewarmedVoiceLink(
        val target: CachedVmTarget,
        val session: LinkSession,
        val stopSignal: CompletableDeferred<Unit>,
        val job: Job,
        val createdAtElapsedMs: Long,
    )

    private const val VM_CACHE_MAX_AGE_MS = 25 * 60_000L
    private const val PREWARM_MAX_AGE_MS = 25 * 60_000L
    private const val POST_HANGUP_GUARD_MS = 1_000L
    private const val WAKE_CHIME_MUTE_MS = 340L
    private const val MIC_REOPEN_RETRY_MS = 5_000L
    private const val READY_CHIME_MUTE_MS = 190L

    /** Pauses within a request are shorter. */
    private const val SPEECH_PAUSE_MS = 700L
    private const val PENDING_END_CALL_TTL_MS = 10 * 60_000L
    private const val AVATAR_SYNC_INTERVAL_MS = 10_000L
    private const val CALL_AVATAR_SYNC_INTERVAL_MS = 2_000L

    private val prewarmLock = Any()
    @Volatile
    private var cachedVmTarget: CachedVmTarget? = null
    private var prewarmedVoiceLink: PrewarmedVoiceLink? = null
    private var prewarmLauncherJob: Job? = null

    @Volatile
    private var currentVoiceCall: RealtimeVoiceCall? = null
    @Volatile
    private var currentVideoCall: RealtimeVideoCall? = null
    private var avatarSyncJob: Job? = null
    private var avatarSyncLoopJob: Job? = null
    private val h264Decoder = AndroidH264SurfaceDecoder(
        onFirstFrameRendered = { w, h ->
            Log.i(TAG, "First live H.264 character frame rendered (${w}x${h})")
            _state.update { s ->
                if (isCallActive && s.callPhase != CallPhase.IDLE) {
                    s.copy(liveVideoActive = true, liveVideoWidth = w, liveVideoHeight = h)
                } else s
            }
        },
        onVideoSizeChanged = { w, h ->
            _state.update { s ->
                if (isCallActive && s.callPhase != CallPhase.IDLE) {
                    s.copy(liveVideoWidth = w, liveVideoHeight = h)
                } else s
            }
        },
    )

    /** 6 s: the wake word, the time to hear it, and [WakeFollowUpGate.MAX_WAIT_MS]. */
    private val preRollBuffer = PreRollFrameBuffer(maxPreRollFrames = 150)
    private val nextNoticeId = AtomicLong(0L)
    private val detectorResetRequested = AtomicBoolean(false)
    private val wakeWordLock = Any()
    private var wakeWordStore: WakeWordSettingsStore? = null

    /** Whose name `lastSyncedMuseName` is; empty while it is as read from disk. Guarded by [wakeWordLock]. */
    private var museNameOwnerKey = ""

    private val localTtsLock = Any()
    private var localTtsStore: LocalTtsSettingsStore? = null
    private var ttsModels: TtsModelStore? = null
    private var ttsModelJob: Job? = null

    /** The request came in one breath with the wake word. */
    @Volatile
    private var oneBreathCall = false
    @Volatile
    private var lastSpeechElapsedMs = 0L

    private val isCallActive: Boolean
        get() = activeCallGen != 0L

    private fun isCallGenActive(gen: Long): Boolean =
        gen != 0L && activeCallGen == gen

    private val DEVICE_GUIDE_OS =
        if (StockAlexa.isPresent) "Amazon's own Fire OS, sharing the device with Alexa," else "LineageOS 18.1"

    private val DEVICE_GUIDE_MD = """# Amazon Echo Show 5 (2nd Gen)

A bedside and desk smart display running Echo Muse on $DEVICE_GUIDE_OS with a 960x480 touchscreen, dual-microphone array, speaker, and local wake-word detection (your own Japanese name, or "Hey Muse").

- Supports hands-free realtime voice conversations and live captions on screen.
- Supports `echomuse.health` to inspect `sdk_version`, current local time (`now_iso`), timezone, uptime, memory, wake-word status (`wake_word_phrase`, `wake_word_engine`), active timers/alerts, and alarms (`active_alarms_count`, `next_alarm_iso`).
- Supports `display.card` to pin or clear a short ambient status note on the clock screen.
- Supports `sound.play` to play an MP3 file stored on this VM (up to 512 KiB and 30 seconds). It fails with `busy` while a timer or alarm rings.
- Use `audio.set_volume` for media volume and `display.set_brightness` for system brightness. Both take an integer percent (0-100).
- Use `media.play`, `media.pause`, `media.next`, `media.previous`, and `media.now_playing` for the active Android media player. Use pause for stop requests. These commands cannot launch a player.
- On permission_required, explain the requested access and ask the user to allow it and return to Echo Muse. On permission_pending, wait for the user. Do not repeat the command or claim success. The device retries once on return and displays the result locally.
- Arguments are type-checked: send integers and booleans as JSON numbers and booleans, never as strings, and omit optional arguments instead of sending null.
- Some timer requests spoken right after the wake word are carried out by the device itself, without a call. `timer.list` shows those timers too.
- Local timers: ALWAYS use `timer.start`, `timer.list`, and `timer.cancel` for countdown timers (e.g. cooking or 3-minute cup noodles). Timers run locally on Echo Show 5 and ring reliably even offline. Briefly repeat `confirm_ja` back to the user.
- Alarms (wake-up / bedside): ALWAYS use `alarm.set` (`time` "HH:MM" local 24h, optional `label`, optional `repeat`: none/daily/weekdays/weekends or e.g. "mon,wed,fri"), `alarm.list`, and `alarm.cancel` (`id`, `time`, `label`, or `all=true`) for clock-time alarms such as "明日7時に起こして" or "平日は毎朝6時半". Alarms ring locally at the device's local time even offline, with a gentle rising sound. Snoozing an alarm defaults to 9 minutes; dismissing one ringing occurrence never cancels future repeats. If `alarm.cancel` fails with `ambiguous`, ask the user which of `payload.matches` to cancel. Briefly repeat `confirm_ja` back to the user.
- Date/time reminders: Manage scheduled reminders (e.g. "12/22 10時に買い出し") in Muse's own reminder/schedule system (do NOT use `timer.start` or `alarm.set` for calendar reminders). When the reminder becomes due, call `alert.notify` on Echo Show 5 to chime and show a full-screen reminder card.
- Active alerts: Use `alert.dismiss` to stop ringing timers/alarms or close reminder cards, and `alert.snooze` to snooze."""

    private fun installAlerts(engine: AlertEngine, clock: AlertClock) {
        alertEngine = engine
        alertCommands = AlertCommandHandler(
            engine = engine,
            clock = clock,
            onNotificationPosted = { alert, chime -> scheduleNotificationChime(alert, chime) },
        )
    }

    /** Null detaches the engine again and silences whatever rings. */
    internal fun attachAlertsForTest(engine: AlertEngine?, clock: AlertClock = SystemAlertClock) {
        synchronized(alertSyncLock) {
            alertSoundPlayer.cancelNotificationChimes()
            alertSoundPlayer.stopRinging()
            audioCoordinator.onAlertRingingStopped()
            if (engine != null) {
                installAlerts(engine, clock)
                syncAlertStateLocked(wakeScreenIfRinging = false)
            } else {
                alertEngine = null
                alertCommands = null
                _state.update { it.copy(alertSnapshot = AlertSnapshot()) }
            }
        }
    }

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        var freshlyInitializedAlerts = false
        synchronized(this) {
            if (appContext == null) {
                appContext = ctx
                if (StockAlexa.isPresent) {
                    callAudioFocus = ctx.getSystemService(AudioManager::class.java)?.let(::CallAudioFocus)
                }
                val dir = File(ctx.filesDir, "musegadget")
                storeDir = dir
                store = GadgetStateStore(dir)
                loadWakeWordSettings(dir)
                loadLocalTtsSettings(dir)
                installAlerts(AlertEngine(store = FileAlertStore(dir), clock = SystemAlertClock), SystemAlertClock)
                freshlyInitializedAlerts = true
            }
        }
        if (freshlyInitializedAlerts) {
            val effects = synchronized(alertSyncLock) {
                val fired = alertEngine?.restoreFromStore().orEmpty()
                syncAlertStateLocked(wakeScreenIfRinging = fired.isNotEmpty())
            }
            applyAlertEffects(effects)
        }
        refreshStateFromDisk()
        ensureBackgroundLoops()
    }

    fun refreshPermissions() {
        val ctx = appContext ?: return
        val hasMic = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        _state.update { it.copy(hasMicPermission = hasMic) }
        if (hasMic) {
            ensureAudioLoop()
        }
    }

    fun attachVideoSurface(surface: Surface?) {
        h264Decoder.attachSurface(surface)
        if (surface != null) {
            currentVideoCall?.requestKeyframe()
        }
    }

    fun toggleVideoCallMode() {
        _state.update { it.copy(videoCallEnabled = !it.videoCallEnabled) }
    }

    internal fun attachStoreForTest(
        testStore: GadgetStateStore?,
        testStoreDir: File? = null,
        initialState: EchoMuseUiState? = null,
    ) {
        closeSoundPlayer()
        linkStopDeferred?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        avatarSyncJob?.cancel()
        avatarSyncJob = null
        clearPrewarmedVoiceLink(clearVmCache = true)
        clearPendingEndCalls()
        activeControlLink.set(null)
        activeLinkOwnerKey = ""
        avatarSyncOwnerKey = ""
        activeCallOwnerKey = ""
        store = testStore
        storeDir = testStoreDir
        if (initialState != null) {
            _state.value = initialState
        }
        loadWakeWordSettings(testStoreDir)
        loadLocalTtsSettings(testStoreDir)
    }

    private fun loadWakeWordSettings(dir: File?) {
        synchronized(wakeWordLock) {
            val settingsStore = dir?.let { WakeWordSettingsStore(it) }
            wakeWordStore = settingsStore
            museNameOwnerKey = ""
            val settings = settingsStore?.load() ?: WakeWordSettings()
            _state.update { it.copy(wakeWord = WakeWordStatus.resolve(settings, chibiAvailable = true)) }
        }
    }

    /**
     * Ties the saved Muse name to [ownerKey]: a [resolvedName] replaces it, the name of another owner is
     * forgotten, and that of the same owner stays when the server has not told it (yet). A name read from disk
     * belongs to whoever is paired. Does nothing once [ownerKey] is no longer the paired owner.
     */
    private fun claimMuseName(ownerKey: String, resolvedName: String? = null) {
        synchronized(wakeWordLock) {
            val st = store
            if (st != null && (st.loadPairing()?.pairingId ?: "") != ownerKey) return
            val saved = _state.value.wakeWord.settings.lastSyncedMuseName
            val name = museNameToKeep(saved, museNameOwnerKey, ownerKey, resolvedName)
            museNameOwnerKey = ownerKey
            if (name != saved) updateWakeWordSettings { it.copy(lastSyncedMuseName = name) }
        }
    }

    fun refreshStateFromDisk() = refreshStateFromDiskInternal(null)

    internal fun refreshStateFromDiskInternal(
        onDuringDiskLoadForTest: (() -> Unit)? = null,
        onBeforeAvatarReconcileForTest: (() -> Unit)? = null,
    ) {
        val st = store ?: return
        val baseDir = storeDir
        val ident = st.loadOrCreateIdentity()
        val token = try { st.loadSdkToken() } catch (_: Exception) { null }
        val initialPairing = st.loadPairing()
        onBeforeAvatarReconcileForTest?.invoke()
        val (reconciledOwner, cachedAvatar) = if (baseDir != null) {
            AvatarSync.reconcileAndLoadCache(baseDir) {
                st.loadPairing()?.pairingId ?: ""
            }
        } else {
            (st.loadPairing()?.pairingId ?: "") to AvatarAssets()
        }
        val pairing = if ((initialPairing?.pairingId ?: "") == reconciledOwner) {
            initialPairing
        } else {
            st.loadPairing()
        }
        val ownerKey = pairing?.pairingId ?: ""
        val effectiveCachedAvatar = if (cachedAvatar.ownerKey == ownerKey) cachedAvatar else AvatarAssets()
        val hasMic = appContext?.let {
            it.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } ?: _state.value.hasMicPermission
        val masked = if (!token.isNullOrBlank() && token.length >= 16) {
            "${token.take(9)}••••${token.takeLast(4)}"
        } else {
            ""
        }
        onDuringDiskLoadForTest?.invoke()

        claimMuseName(ownerKey)
        _state.update { prev ->
            if ((st.loadPairing()?.pairingId ?: "") != ownerKey) {
                return@update prev
            }
            val sameOwner = ownerKey.isNotEmpty() && prev.pairedOwnerKey == ownerKey
            val hasLiveSession = ownerKey.isNotEmpty() && hasLiveControlSession(ownerKey)
            val effectiveConnected = sameOwner && hasLiveSession && prev.linkConnected
            val effectiveName = prev.wakeWord.settings.lastSyncedMuseName
                .ifBlank { if (sameOwner) prev.museName else "Muse" }
            prev.copy(
                initialized = true,
                hasMicPermission = hasMic,
                bleName = ident.bleName,
                nodeId = ident.nodeId,
                hasSdkToken = !token.isNullOrBlank(),
                sdkTokenFingerprint = GadgetStateStore.sdkTokenFingerprint(token),
                sdkTokenMasked = masked,
                isPaired = pairing != null,
                pairedOwnerKey = ownerKey,
                pairedUsername = pairing?.username ?: "",
                museName = effectiveName,
                linkConnected = effectiveConnected,
                suspendedVmId = if (sameOwner) prev.suspendedVmId else null,
                avatarAssets = if (!sameOwner) {
                    effectiveCachedAvatar
                } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                    prev.avatarAssets
                } else if (effectiveCachedAvatar.hasAnyMedia) {
                    effectiveCachedAvatar
                } else {
                    prev.avatarAssets
                },
                pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                transcriptText = if (sameOwner) prev.transcriptText else "",
                linkStatusText = if (pairing == null) {
                    "未ペアリング"
                } else if (effectiveConnected) {
                    "$effectiveName 接続済み"
                } else {
                    "$effectiveName 接続待機中"
                },
                errorSeverity = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) ErrorSeverity.NONE else prev.errorSeverity,
                errorMessage = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) "" else prev.errorMessage,
            )
        }
    }

    fun setSdkToken(rawToken: String): Result<Unit> {
        val st = store ?: return Result.failure(IllegalStateException("Not initialized"))
        return try {
            st.saveSdkToken(rawToken)
            refreshStateFromDisk()
            _state.update {
                it.copy(
                    setupOverrideStep = if (!it.isPaired) 2 else it.setupOverrideStep,
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun openSetupStep(step: Int?) {
        _state.update { it.copy(setupOverrideStep = step) }
        if (step == null && _state.value.pairingWindowOpen) {
            stopBlePairing()
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        _state.update { it.copy(wakeWordEnabled = enabled) }
        detectorResetRequested.set(true)
    }

    fun setWakeSensitivity(next: WakeSensitivity) {
        if (_state.value.wakeSensitivity == next) return
        _state.update { it.copy(wakeSensitivity = next) }
        restartAudioLoop()
    }

    /** Picks the wake-word engine. Picking the kana engine again retries one that failed to start. */
    fun setWakeWordEngine(engine: WakeWordEngineType) {
        updateWakeWordSettings(retryChibi = engine == WakeWordEngineType.CHIBI_KANA) { it.copy(engine = engine) }
    }

    /**
     * Applies [change] at once: the audio loop picks up a new name or sensitivity between two frames, and
     * another engine by replacing its detector.
     */
    fun updateWakeWordSettings(retryChibi: Boolean = false, change: (WakeWordSettings) -> WakeWordSettings) {
        synchronized(wakeWordLock) {
            val before = _state.value.wakeWord
            val settings = change(before.settings)
            if (settings != before.settings) {
                try {
                    wakeWordStore?.save(settings)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not save the wake-word settings: ${e.message}")
                }
            }
            setWakeWordStatusLocked(settings, before.chibiAvailable || retryChibi)
        }
    }

    private fun markChibiUnavailable() {
        synchronized(wakeWordLock) {
            Log.w(TAG, "The kana wake-word engine is unavailable; falling back to ${WakeWordStatus.HEY_MUSE_PHRASE}")
            setWakeWordStatusLocked(_state.value.wakeWord.settings, chibiAvailable = false)
        }
    }

    private fun setWakeWordStatusLocked(settings: WakeWordSettings, chibiAvailable: Boolean) {
        val next = WakeWordStatus.resolve(settings, chibiAvailable)
        if (next == _state.value.wakeWord) return
        _state.update { it.copy(wakeWord = next) }
        logWakeWord(next)
    }

    private fun logWakeWord(status: WakeWordStatus) {
        Log.i(
            TAG,
            "Wake word: engine=${status.engine} phrase=${status.phrase} museName=${status.settings.lastSyncedMuseName} " +
                "targetKana=${status.target.targetKana} candidates=${status.target.allCandidates} " +
                "follow=${status.settings.followMuseName} sensitivity=${status.settings.kanaSensitivity.code}",
        )
    }

    private fun loadLocalTtsSettings(dir: File?) {
        synchronized(localTtsLock) {
            localTtsStore = dir?.let { LocalTtsSettingsStore(it) }
            ttsModels = dir?.let { TtsModelStore(File(it, "tts")) }
            val settings = localTtsStore?.load() ?: LocalTtsSettings()
            _state.update { it.copy(localTts = LocalTtsStatus(settings)) }
        }
        refreshTtsModels()
    }

    /** Applies from the next call on. */
    fun updateLocalTtsSettings(change: (LocalTtsSettings) -> LocalTtsSettings) {
        synchronized(localTtsLock) {
            val before = _state.value.localTts.settings
            val settings = change(before)
            if (settings == before) return
            try {
                localTtsStore?.save(settings)
            } catch (e: Exception) {
                Log.w(TAG, "Could not save the local voice's settings: ${e.message}")
            }
            _state.update { it.copy(localTts = it.localTts.copy(settings = settings)) }
        }
        refreshTtsModels()
    }

    /** Looks at the model files again, which may have been put there by hand. Nothing is read or loaded while the voice is off. */
    fun refreshTtsModels() = runTtsModelJob { it.inspect() }

    fun downloadTtsModels() = runTtsModelJob { models ->
        try {
            setTtsModelState(TtsModelState.Downloading(0))
            var shown = 0
            models.download { percent ->
                if (percent != shown) {
                    shown = percent
                    setTtsModelState(TtsModelState.Downloading(percent))
                }
            }
            models.inspect()
        } catch (e: Exception) {
            Log.w(TAG, "The voice models could not be downloaded: ${e.message}")
            TtsModelState.Failed("音声モデルをダウンロードできませんでした", canDownload = true)
        }
    }

    /** One at a time: a look at the files during a download would only see it half done. */
    private fun runTtsModelJob(work: (TtsModelStore) -> TtsModelState) {
        synchronized(localTtsLock) {
            val models = ttsModels ?: return
            if (!_state.value.localTts.settings.enabled) return setTtsModelState(TtsModelState.Unknown)
            if (ttsModelJob?.isActive == true) return
            ttsModelJob = scope.launch(Dispatchers.IO) {
                val result = work(models)
                synchronized(localTtsLock) {
                    if (models === ttsModels) setTtsModelState(result)
                }
            }
        }
    }

    private fun setTtsModelState(models: TtsModelState) {
        _state.update { it.copy(localTts = it.localTts.copy(models = models)) }
    }

    /** The local voice on [track], or null if Muse's own is to be heard: when it is off or its models are not ready. */
    private fun openLocalVoice(track: AndroidPcm24kTrack): TtsVoiceSink? {
        val status = _state.value.localTts
        val ready = status.models as? TtsModelState.Ready
        if (!status.settings.enabled || ready == null) return null
        return TtsVoiceSink(track, ChibiSpeechSynthesizer(ready.files, status.voice)).also { it.start() }
    }

    /** Says [text] as a call's reply would be said, without a call. False if the local voice is not ready or a call is on. */
    fun tryLocalVoice(text: String): Boolean {
        if (isCallActive) return false
        val track = AndroidPcm24kTrack()
        val voice = openLocalVoice(track)
        if (voice == null) {
            track.close()
            return false
        }
        scope.launch {
            try {
                voice.onEvent(VoiceCallEvent.TranscriptDone("try", text))
                withTimeoutOrNull(60_000L) {
                    while (voice.queuedBytes > 0 && !isCallActive) delay(100L)
                }
            } finally {
                voice.close()
                track.close()
            }
        }
        return true
    }

    fun toggleNightDim() {
        _state.update { it.copy(nightDimEnabled = !it.nightDimEnabled) }
    }

    fun startBlePairing(timeoutSec: Int = 600) {
        val ctx = appContext ?: return
        val st = store ?: return
        stopBlePairing()

        val server = AndroidBlePairingServer(
            context = ctx,
            store = st,
            onStatusUpdate = { msg ->
                _state.update { it.copy(pairingStatusText = msg) }
            },
            onProvisionCommitted = {
                handleProvisionCommitted()
            },
            onPairedSuccess = { saved ->
                handlePairingCompleted(expectedOwnerKey = saved.pairingId)
            },
            onClosed = ::handleBleServerClosed,
        )
        try {
            val ident: GadgetIdentity = server.start(timeoutSec)
            bleServer = server
            _state.update {
                it.copy(
                    bleName = ident.bleName,
                    pairingWindowOpen = true,
                    pairingRemainingSec = timeoutSec,
                    pairingStatusText = "BLEアドバタイズ開始中...",
                )
            }
            pairingCountdownJob?.cancel()
            pairingCountdownJob = scope.launch {
                var rem = timeoutSec
                while (rem > 0 && isActive && _state.value.pairingWindowOpen) {
                    delay(1000L)
                    rem -= 1
                    _state.update { s -> if (s.pairingWindowOpen) s.copy(pairingRemainingSec = rem) else s }
                }
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    pairingWindowOpen = false,
                    pairingStatusText = "BLE開始エラー: ${e.message}",
                )
            }
        }
    }

    internal fun handleBleServerClosed(reason: String) {
        pairingCountdownJob?.cancel()
        _state.update {
            it.copy(
                pairingWindowOpen = false,
                pairingRemainingSec = 0,
                pairingStatusText = if (reason.isNotEmpty()) reason else it.pairingStatusText,
            )
        }
    }

    fun stopBlePairing() {
        pairingCountdownJob?.cancel()
        bleServer?.stop()
        bleServer = null
        _state.update { it.copy(pairingWindowOpen = false, pairingRemainingSec = 0) }
    }

    private fun prunePendingEndCallsLocked(now: Long = SystemClock.elapsedRealtime()): String {
        val st = store
        if (st != null) {
            val liveOwner = st.loadPairing()?.pairingId ?: ""
            if (liveOwner.isEmpty()) {
                pendingEndCalls.clear()
            } else {
                pendingEndCalls.removeIf {
                    now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS || it.ownerKey != liveOwner
                }
            }
            return liveOwner
        }
        pendingEndCalls.removeIf { now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS }
        return ""
    }

    internal fun pendingEndCallCountForTest(ownerKey: String? = null): Int =
        synchronized(pendingEndCallsLock) {
            if (ownerKey == null) pendingEndCalls.size
            else pendingEndCalls.count { it.ownerKey == ownerKey }
        }

    private fun evictStaleOwnerResources(newOwnerKey: String) {
        if (newOwnerKey.isEmpty() || (activeLinkOwnerKey.isNotEmpty() && activeLinkOwnerKey != newOwnerKey)) {
            closeSoundPlayer()
        }
        if (newOwnerKey.isEmpty() || (avatarSyncOwnerKey.isNotEmpty() && avatarSyncOwnerKey != newOwnerKey)) {
            avatarSyncJob?.cancel()
            avatarSyncJob = null
            avatarSyncOwnerKey = ""
        }
        if (isCallActive && activeCallOwnerKey != newOwnerKey) {
            hangupCall("owner_switched")
        }
        synchronized(pendingEndCallsLock) {
            if (store != null) {
                prunePendingEndCallsLocked()
            } else if (newOwnerKey.isEmpty()) {
                pendingEndCalls.clear()
            } else {
                pendingEndCalls.removeIf { it.ownerKey != newOwnerKey }
            }
        }
        val liveOwner = store?.loadPairing()?.pairingId ?: newOwnerKey
        val cachedOwner = cachedVmTarget?.ownerKey
        val prewarmOwner = synchronized(prewarmLock) { prewarmedVoiceLink?.target?.ownerKey }
        if (liveOwner.isEmpty() ||
            (cachedOwner != null && cachedOwner != liveOwner) ||
            (prewarmOwner != null && prewarmOwner != liveOwner)
        ) {
            clearPrewarmedVoiceLink(clearVmCache = true)
        }
    }

    private fun hasLiveControlSession(ownerKey: String? = null): Boolean {
        val cur = activeControlLink.get() ?: return false
        if (!cur.session.isReadyAndOpen) {
            activeControlLink.compareAndSet(cur, null)
            return false
        }
        return ownerKey == null || cur.ownerKey == ownerKey
    }

    internal fun handleProvisionCommitted() {
        val ownerKey = store?.loadPairing()?.pairingId ?: return
        evictStaleOwnerResources(ownerKey)
        activeControlLink.updateAndGet { cur ->
            val liveOwner = store?.loadPairing()?.pairingId ?: ""
            if (liveOwner.isNotEmpty() && cur?.ownerKey == liveOwner && cur.session.isReadyAndOpen) cur else null
        }
        refreshStateFromDisk()
        if (store?.matchesPairing(ownerKey) != true) return
        val alreadyConnected = hasLiveControlSession(ownerKey)
        if (!alreadyConnected && (activeLinkOwnerKey != ownerKey || linkLoopJob?.isActive != true)) {
            restartLinkLoop(forOwnerKey = ownerKey, clearVmCache = cachedVmTarget?.ownerKey != ownerKey)
        }
    }

    internal fun handlePairingCompleted(
        expectedOwnerKey: String? = null,
        onDuringDiskLoadForTest: (() -> Unit)? = null,
    ) {
        val st = store
        val current = st?.loadPairing() ?: return
        val ownerKey = current.pairingId
        if (ownerKey.isEmpty() || (expectedOwnerKey != null && expectedOwnerKey != ownerKey)) return
        evictStaleOwnerResources(ownerKey)
        activeControlLink.updateAndGet { cur ->
            val liveOwner = st.loadPairing()?.pairingId ?: ""
            if (liveOwner.isNotEmpty() && cur?.ownerKey == liveOwner && cur.session.isReadyAndOpen) cur else null
        }
        refreshStateFromDiskInternal(onDuringDiskLoadForTest)
        if (!st.matchesPairing(ownerKey)) return
        _state.update { prev ->
            if (!prev.isPaired || prev.pairedOwnerKey != ownerKey || !st.matchesPairing(ownerKey)) {
                prev
            } else {
                prev.copy(
                    pairingWindowOpen = false,
                    pairingRemainingSec = 0,
                    setupOverrideStep = 3,
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
        }
        if (!st.matchesPairing(ownerKey)) return
        val alreadyConnected = hasLiveControlSession(ownerKey)
        if (!alreadyConnected && (activeLinkOwnerKey != ownerKey || linkLoopJob?.isActive != true)) {
            restartLinkLoop(forOwnerKey = ownerKey, clearVmCache = cachedVmTarget?.ownerKey != ownerKey)
        }
    }

    fun unpairDevice() {
        hangupCall("unpair")
        stopBlePairing()
        closeSoundPlayer()
        activeControlLink.set(null)
        activeLinkOwnerKey = ""
        linkStopDeferred?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        avatarSyncJob?.cancel()
        avatarSyncJob = null
        avatarSyncOwnerKey = ""
        val st = store
        st?.unpair()
        // Only here, where the user asked for it on the device: alarms outlive a remote unpairing or a new owner.
        val clearEffects = synchronized(alertSyncLock) {
            alertSoundPlayer.cancelNotificationChimes()
            alertEngine?.clearAll()
            syncAlertStateLocked(wakeScreenIfRinging = false)
        }
        applyAlertEffects(clearEffects)
        val baseDir = storeDir ?: appContext?.let { File(it.filesDir, "musegadget") }
        if (st != null) {
            synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
            if (baseDir != null) {
                AvatarSync.reconcileAndLoadCache(baseDir) { st.loadPairing()?.pairingId ?: "" }
            }
        } else {
            clearPendingEndCalls()
            if (baseDir != null) AvatarSync.clearCache(baseDir)
        }
        clearPrewarmedVoiceLink(clearVmCache = true)
        refreshStateFromDisk()
        _state.update { prev ->
            if (st != null && st.loadPairing() != null) prev
            else prev.copy(
                isPaired = false,
                pairedOwnerKey = "",
                pairedUsername = "",
                linkConnected = false,
                suspendedVmId = null,
                linkStatusText = "未ペアリング",
                museName = "Muse",
                avatarAssets = AvatarAssets(),
                pinnedNotice = "",
                transcriptText = "",
                setupOverrideStep = 2,
            )
        }
    }

    fun reconnectNow() {
        _state.update { it.copy(errorSeverity = ErrorSeverity.NONE, errorMessage = "") }
        restartLinkLoop()
    }

    fun applyUiPreview(mode: String) {
        when (mode) {
            "standby" -> {
                hangupCall("ui_preview")
                _state.update {
                    it.copy(
                        hasSdkToken = true,
                        isPaired = true,
                        linkConnected = true,
                        linkStatusText = "Muse 接続済み",
                        wakeWordEnabled = true,
                        callPhase = CallPhase.IDLE,
                        hangupSeconds = 0,
                        setupOverrideStep = null,
                        errorSeverity = ErrorSeverity.NONE,
                    )
                }
            }
            "speaking" -> _state.update {
                it.copy(
                    callPhase = CallPhase.SPEAKING,
                    transcriptText = "おはようございます。今日の東京は晴れで最高気温は14度です。午前10時から設計レビューの予定が入っています。準備しておきたい資料や確認事項はありますか？",
                )
            }
            "listening" -> _state.update {
                it.copy(
                    callPhase = CallPhase.LISTENING,
                    transcriptText = "",
                    micRms = 1100,
                )
            }
            "timer_ringing" -> {
                hangupCall("ui_preview")
                postAlertNotification(
                    title = "カップラーメン",
                    body = "3分のタイマーが終了しました",
                    chime = false,
                    snoozeMinutes = 1,
                    urgent = true,
                )
            }
            "alarm_ringing" -> {
                hangupCall("ui_preview")
                val effects = synchronized(alertSyncLock) {
                    val engine = alertEngine ?: return
                    engine.postAlarmPreview("起床")
                    syncAlertStateLocked(wakeScreenIfRinging = true)
                }
                applyAlertEffects(effects)
            }
            "reminder_notify" -> {
                hangupCall("ui_preview")
                postAlertNotification(
                    title = "買い出し",
                    body = "12/22 10:00 のリマインダー",
                    chime = true,
                    snoozeMinutes = 5,
                    urgent = false,
                )
            }
            "reset" -> {
                hangupCall("ui_preview")
                dismissAlert()
                _state.update {
                    it.copy(
                        callPhase = CallPhase.IDLE,
                        hangupSeconds = 0,
                        transcriptText = "",
                        setupOverrideStep = null,
                        errorSeverity = ErrorSeverity.NONE,
                        errorMessage = "",
                    )
                }
                refreshStateFromDisk()
            }
        }
    }

    /**
     * Starts a call. With a [handoff] a request already followed the wake word: Muse gets the audio since then.
     * Else the wake chime asks for one, and what was said before it is not sent.
     * Returns whether this started a call.
     */
    fun startVoiceCall(handoff: WakeHandoff? = null): Boolean {
        if (_state.value.suspendedVmId != null) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed < _state.value.postHangupGuardUntilElapsedMs) {
            return false
        }
        val st = store ?: return false
        val pairing = st.loadPairing()
        if (pairing == null) {
            _state.update { it.copy(setupOverrideStep = if (it.hasSdkToken) 2 else 1) }
            return false
        }
        if (!_state.value.hasMicPermission) {
            _state.update {
                it.copy(
                    errorSeverity = ErrorSeverity.NETWORK_WARNING,
                    errorMessage = "マイク権限が許可されていません",
                )
            }
            return false
        }

        val callGen: Long
        synchronized(callLock) {
            if (activeCallGen != 0L) {
                return false
            }
            if (SystemClock.elapsedRealtime() < _state.value.postHangupGuardUntilElapsedMs) {
                return false
            }
            callGen = ++nextCallGen
            activeCallGen = callGen
            activeCallOwnerKey = pairing.pairingId
        }

        closeSoundPlayer()

        oneBreathCall = handoff != null
        if (handoff == null) {
            // Discard pre-wake audio so the spoken "Hey Muse" wake phrase (and local wake chime)
            // is never transmitted to Muse as a user chat utterance.
            preRollBuffer.startCapture(
                includePreRoll = false,
                muteUntilElapsedMs = SystemClock.elapsedRealtime() + WAKE_CHIME_MUTE_MS,
            )
        } else {
            preRollBuffer.startCapture(
                includePreRoll = true,
                preRollFromElapsedMs = handoff.wakeStartMs,
            )
        }
        detectorResetRequested.set(true)
        audioCoordinator.onCallStarted()
        wakeDisplayAndBringToFront()
        if (handoff == null) EarconPlayer.playWakeChime()

        _state.update { s ->
            if (isCallGenActive(callGen)) {
                s.copy(
                    callPhase = CallPhase.CONNECTING,
                    hangupSeconds = 0,
                    transcriptText = "",
                    liveVideoActive = false,
                    videoTransport = "",
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            } else s
        }
        // With callLock held here and where a call ends, no call can take or give up another one's focus. Only now, so that
        // Alexa cannot end the call before all of the above has begun it.
        synchronized(callLock) {
            if (isCallGenActive(callGen)) {
                callAudioFocus?.acquire { hangupCall("alexa_took_over", playEndChime = false, onlyGen = callGen) }
            }
        }

        val launchedJob = scope.launch {
            val pm = appContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "echomuse:voicecall")?.apply {
                acquire(310_000L)
            }
            @Suppress("DEPRECATION")
            val screenWl = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "echomuse:callscreen",
            )?.apply {
                acquire(310_000L)
            }
            var track: AndroidPcm24kTrack? = null
            var tts: TtsVoiceSink? = null
            var voiceLinkStop: CompletableDeferred<Unit>? = null
            val callStartMs = SystemClock.elapsedRealtime()
            try {
                val ownerKey = pairing.pairingId
                val apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2)
                flushPendingEndCalls(ownerKey)

                suspend fun openFreshVoiceSession(allowCache: Boolean): Pair<LinkSession, CompletableDeferred<Unit>>? {
                    if (!isCallGenActive(callGen)) return null
                    var targetVmId = ""
                    var targetToken = ""
                    var targetNoiseHost = ServerHosts.noiseHost(pairing.noiseHost)

                    val cached = cachedVmTarget
                    if (allowCache &&
                        cached != null &&
                        cached.ownerKey == ownerKey &&
                        (SystemClock.elapsedRealtime() - cached.cachedAtElapsedMs) < VM_CACHE_MAX_AGE_MS
                    ) {
                        targetVmId = cached.vmId
                        targetToken = cached.vmAuthToken
                        targetNoiseHost = cached.noiseHost
                        Log.i(TAG, "startVoiceCall: using cached VM target $targetVmId (skip GET /vms)")
                    } else {
                        var (vms, status) = MuseApi.fetchVmsWithStatus(pairing.accessToken, apiRoot)
                        if (!isCallGenActive(callGen)) return null
                        if (status == 401) {
                            val (updated, _) = rotateDeviceTokenWithStatus(pairing)
                            if (!isCallGenActive(callGen) || !st.matchesPairing(ownerKey)) return null
                            if (!updated) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen)) s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = "トークンを更新できませんでした。しばらくして再試行してください。",
                                    ) else s
                                }
                                return null
                            }
                            val refreshed = st.loadPairing()?.takeIf { it.pairingId == ownerKey } ?: return null
                            val retry = MuseApi.fetchVmsWithStatus(refreshed.accessToken, apiRoot)
                            vms = retry.first
                            status = retry.second
                        }
                        if (!isCallGenActive(callGen)) return null
                        if (vms.isEmpty()) {
                            _state.update { s ->
                                if (isCallGenActive(callGen)) {
                                    s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = if (isNetworkOnline()) "Muse VM一覧を取得できませんでした (HTTP ${status ?: "接続失敗"})" else "Wi-Fiが切断されています",
                                    )
                                } else s
                            }
                            return null
                        }
                        val targetVm: MuseVmEntry = MuseApi.selectVm(vms, pairing.preferredVmId) ?: vms.first()
                        targetVmId = MuseApi.vmSessionId(targetVm)
                        targetToken = targetVm.vmAuthToken
                        if (targetVmId.isEmpty()) {
                            _state.update { s ->
                                if (isCallGenActive(callGen)) {
                                    s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = "接続先Muse VM IDが解決できませんでした",
                                    )
                                } else s
                            }
                            return null
                        }
                        cacheVmTarget(ownerKey, targetVmId, targetToken, targetNoiseHost, apiRoot)
                    }

                    val dummyDesc = buildDeviceDescription(pairing.nodeId)
                    for (attempt in 1..2) {
                        if (!isCallGenActive(callGen)) return null
                        val stopDef = CompletableDeferred<Unit>()
                        val candidate = LinkSession(
                            noiseHost = targetNoiseHost,
                            vmId = targetVmId,
                            vmAuthToken = targetToken,
                            device = dummyDesc,
                            registerDevice = false,
                            appId = "hatch-web",
                            ownerGuard = { st.matchesPairing(ownerKey) },
                        )
                        val sessJob = launch {
                            val outcome = candidate.run(stopDef)
                            if (outcome == LinkOutcome.UNREACHABLE && attempt == 1 && isCallGenActive(callGen)) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                        s.copy(callPhase = CallPhase.WAKING_VM)
                                    } else s
                                }
                                st.wake(pairing, targetVmId)
                            }
                        }
                        try {
                            candidate.waitTransportReady(20_000L)
                            if (!isCallGenActive(callGen)) {
                                stopDef.complete(Unit)
                                sessJob.cancel()
                                return null
                            }
                            return candidate to stopDef
                        } catch (e: CancellationException) {
                            stopDef.complete(Unit)
                            sessJob.cancel()
                            throw e
                        } catch (_: Exception) {
                            stopDef.complete(Unit)
                            sessJob.join()
                            if (!isCallGenActive(callGen)) return null
                            if (attempt == 1) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                        s.copy(callPhase = CallPhase.WAKING_VM)
                                    } else s
                                }
                                delay(4000L)
                                if (!isCallGenActive(callGen)) return null
                                val latestAccess = st.loadPairing()?.takeIf { it.pairingId == ownerKey }?.accessToken ?: return null
                                val refreshedVms = MuseApi.fetchVmsWithStatus(latestAccess, apiRoot).first
                                val updated = MuseApi.selectVm(refreshedVms, targetVmId)
                                if (updated != null) {
                                    targetVmId = MuseApi.vmSessionId(updated).ifEmpty { targetVmId }
                                    targetToken = updated.vmAuthToken
                                    cacheVmTarget(ownerKey, targetVmId, targetToken, targetNoiseHost, apiRoot)
                                }
                            }
                        }
                    }
                    _state.update { s ->
                        if (isCallGenActive(callGen)) {
                            s.copy(
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = "Muse VMへの接続がタイムアウトしました。しばらくして再試行してください。",
                            )
                        } else s
                    }
                    return null
                }

                if (!isCallGenActive(callGen)) return@launch
                val createdTrack = AndroidPcm24kTrack()
                synchronized(callLock) {
                    if (!isCallGenActive(callGen)) {
                        createdTrack.close()
                        return@launch
                    }
                    track = createdTrack
                    activeCallTrack = createdTrack
                }

                val pcmSource = object : VoicePcmSource {
                    override suspend fun nextFrame(): ByteArray? {
                        while (isCallGenActive(callGen)) {
                            val frame = preRollBuffer.pollTriggeredFrame()
                            if (frame != null) return frame
                            delay(10L)
                        }
                        return null
                    }

                    override fun backlogBytes(): Int? {
                        val b = preRollBuffer.backlogBytes()
                        return if (b > RealtimeVoiceCall.FRAME_BYTES) b else null
                    }
                }

                val useVideoCall = _state.value.videoCallEnabled
                // Its models are loaded while the call connects, and stay for as long as it lasts.
                val localVoice = if (useVideoCall) null else openLocalVoice(createdTrack)
                synchronized(callLock) {
                    tts = localVoice
                    if (isCallGenActive(callGen)) activeCallTts = localVoice
                }
                val silenceTimer = CallSilenceTimer(
                    replyMs = if (useVideoCall) CallSilenceTimer.VIDEO_REPLY_MS else CallSilenceTimer.REPLY_MS,
                ) { seconds ->
                    if (isCallGenActive(callGen)) {
                        _state.update { if (isCallGenActive(callGen)) it.copy(hangupSeconds = seconds) else it }
                        Log.i(TAG, "Silence countdown: $seconds")
                    }
                }
                var activeRespId: String? = null
                val transcriptBuilder = StringBuilder()
                var readyReceived = false

                fun buildCall(session: LinkSession, usedPrewarmed: Boolean): RealtimeVoiceCall =
                    RealtimeVoiceCall(
                        session = session,
                        deviceId = pairing.nodeId,
                        screen = true,
                        halfDuplex = true,
                        silenceTimer = silenceTimer,
                        overallTimeoutSec = 300.0,
                        onRemoteCleanupFailed = { failedCallId, bodyBytes ->
                            enqueuePendingEndCall(ownerKey, failedCallId, bodyBytes)
                        },
                        onEvent = { ev ->
                            if (!isCallGenActive(callGen)) return@RealtimeVoiceCall
                            localVoice?.onEvent(ev)
                            when (ev) {
                                is VoiceCallEvent.Ready -> {
                                    readyReceived = true
                                    val elapsed = SystemClock.elapsedRealtime() - callStartMs
                                    Log.i(TAG, "VoiceCall READY in ${elapsed}ms (prewarmed=$usedPrewarmed)")
                                    signalReady()
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.LISTENING)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.WorkingChanged -> {
                                    _state.update { s ->
                                        if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                        else if (ev.working && s.callPhase != CallPhase.SPEAKING) s.copy(callPhase = CallPhase.THINKING)
                                        else if (!ev.working && s.callPhase == CallPhase.THINKING) s.copy(callPhase = CallPhase.LISTENING)
                                        else s
                                    }
                                }
                                is VoiceCallEvent.TranscriptDelta -> {
                                    val cleaned = sanitizeDisplayText(ev.text)
                                    if (ev.responseId != activeRespId) {
                                        activeRespId = ev.responseId
                                        if (transcriptBuilder.isNotEmpty()) transcriptBuilder.append("\n\n")
                                    }
                                    transcriptBuilder.append(cleaned)
                                    silenceTimer.reply(transcriptBuilder.takeLast(32).toString())
                                    val textNow = transcriptBuilder.toString().takeLast(2400)
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.SPEAKING, transcriptText = textNow)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.TranscriptDone -> {
                                    val cleaned = sanitizeDisplayText(ev.text)
                                    if (cleaned.isNotEmpty()) {
                                        silenceTimer.reply(cleaned)
                                        if (transcriptBuilder.isEmpty()) {
                                            transcriptBuilder.append(cleaned)
                                        }
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                                s.copy(transcriptText = transcriptBuilder.toString().takeLast(2400))
                                            } else s
                                        }
                                    }
                                }
                                is VoiceCallEvent.AudioLevel -> {
                                    _state.update { s ->
                                        if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                        else {
                                            val nextPhase = when {
                                                ev.speaking -> CallPhase.SPEAKING
                                                s.callPhase == CallPhase.SPEAKING -> CallPhase.LISTENING
                                                else -> s.callPhase
                                            }
                                            s.copy(micRms = ev.micRms, callPhase = nextPhase)
                                        }
                                    }
                                }
                                is VoiceCallEvent.PlaybackFlushed -> {
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.LISTENING)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.InputSuppressed -> Unit
                            }
                        },
                    )

                h264Decoder.resetSession()

                suspend fun runOnSession(session: LinkSession, usedPrewarmed: Boolean) {
                    if (!isCallGenActive(callGen)) return
                    if (useVideoCall) {
                        val vcall = RealtimeVideoCall(
                            session = session,
                            deviceId = pairing.nodeId,
                            videoSink = h264Decoder,
                            halfDuplex = true,
                            silenceTimer = silenceTimer,
                            overallTimeoutSec = 300.0,
                            onRemoteCleanupFailed = { failedCallId, bodyBytes ->
                                enqueuePendingEndCall(ownerKey, failedCallId, bodyBytes)
                            },
                            onEvent = { ev ->
                                if (!isCallGenActive(callGen)) return@RealtimeVideoCall
                                when (ev) {
                                    is VideoCallEvent.Connected -> {
                                        readyReceived = true
                                        val elapsed = SystemClock.elapsedRealtime() - callStartMs
                                        Log.i(TAG, "VideoCall READY in ${elapsed}ms via ${ev.transport} (prewarmed=$usedPrewarmed)")
                                        signalReady()
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                                s.copy(callPhase = CallPhase.LISTENING, videoTransport = ev.transport)
                                            } else s
                                        }
                                    }
                                    is VideoCallEvent.VideoFrame -> {
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) &&
                                                s.callPhase != CallPhase.IDLE &&
                                                (s.liveVideoWidth != ev.width || s.liveVideoHeight != ev.height)
                                            ) {
                                                s.copy(liveVideoWidth = ev.width, liveVideoHeight = ev.height)
                                            } else s
                                        }
                                    }
                                    is VideoCallEvent.AudioLevel -> {
                                        _state.update { s ->
                                            if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                            else {
                                                val nextPhase = if (ev.speaking) CallPhase.SPEAKING else CallPhase.LISTENING
                                                s.copy(micRms = ev.micRms, callPhase = nextPhase)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        synchronized(callLock) {
                            if (!isCallGenActive(callGen)) return
                            currentVideoCall = vcall
                        }
                        val reason = vcall.run(pcmSource, track!!)
                        Log.i(TAG, "Call finished: $reason")
                    } else {
                        val vcall = buildCall(session, usedPrewarmed)
                        synchronized(callLock) {
                            if (!isCallGenActive(callGen)) return
                            currentVoiceCall = vcall
                        }
                        val reason = vcall.run(pcmSource, localVoice ?: createdTrack)
                        Log.i(TAG, "Call finished: $reason")
                    }
                }

                val prewarmed = takePrewarmedVoiceLink(ownerKey)
                if (prewarmed != null) {
                    voiceLinkStop = prewarmed.stopSignal
                    Log.i(TAG, "startVoiceCall: fast-path prewarmed Noise session (${SystemClock.elapsedRealtime() - callStartMs}ms, video=$useVideoCall)")
                    try {
                        runOnSession(prewarmed.session, usedPrewarmed = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (readyReceived || !isCallGenActive(callGen)) throw e
                        Log.w(TAG, "Prewarmed session failed before Ready (${e.message}); retrying with fresh session")
                        synchronized(callLock) {
                            if (isCallGenActive(callGen)) {
                                currentVoiceCall = null
                                currentVideoCall = null
                            }
                        }
                        voiceLinkStop?.complete(Unit)
                        voiceLinkStop = null
                        cachedVmTarget = null
                        val fresh = openFreshVoiceSession(allowCache = false) ?: return@launch
                        voiceLinkStop = fresh.second
                        runOnSession(fresh.first, usedPrewarmed = false)
                    }
                } else {
                    val fresh = openFreshVoiceSession(allowCache = true) ?: return@launch
                    voiceLinkStop = fresh.second
                    Log.i(TAG, "startVoiceCall: fresh Noise transport ready in ${SystemClock.elapsedRealtime() - callStartMs}ms (video=$useVideoCall)")
                    runOnSession(fresh.first, usedPrewarmed = false)
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (isCallGenActive(callGen)) {
                    _state.update {
                        it.copy(
                            errorSeverity = ErrorSeverity.NETWORK_WARNING,
                            errorMessage = "通話エラー: ${e.message ?: "切断されました"}",
                        )
                    }
                }
            } finally {
                var endedAsActiveCall = false
                synchronized(callLock) {
                    if (activeCallGen == callGen) {
                        endedAsActiveCall = true
                        activeCallGen = 0L
                        activeCallOwnerKey = ""
                        activeCallJob = null
                        currentVoiceCall = null
                        currentVideoCall = null
                        activeCallTrack = null
                        activeCallTts = null
                        callAudioFocus?.release()
                    }
                }
                voiceLinkStop?.complete(Unit)
                tts?.close()
                try {
                    track?.close()
                } catch (_: Exception) {
                }
                if (endedAsActiveCall) {
                    audioCoordinator.onCallEnded()
                    h264Decoder.resetSession()
                    preRollBuffer.reset()
                    detectorResetRequested.set(true)
                    EarconPlayer.playEndChime()
                    _state.update {
                        it.copy(
                            callPhase = CallPhase.IDLE,
                            hangupSeconds = 0,
                            micRms = 0,
                            liveVideoActive = false,
                            videoTransport = "",
                            postHangupGuardUntilElapsedMs = SystemClock.elapsedRealtime() + POST_HANGUP_GUARD_MS,
                        )
                    }
                    if (_state.value.isPaired && _state.value.linkConnected) {
                        ensurePrewarmedVoiceLink(delayMs = 500L)
                        triggerAvatarSync(delayMs = 1_500L)
                    }
                }
                try {
                    if (screenWl?.isHeld == true) screenWl.release()
                } catch (_: Exception) {
                }
                try {
                    if (wl?.isHeld == true) wl.release()
                } catch (_: Exception) {
                }
            }
        }
        synchronized(callLock) {
            if (activeCallGen == callGen) {
                activeCallJob = launchedJob
            } else {
                launchedJob.cancel()
            }
        }
        return true
    }

    private fun wakeDisplayAndBringToFront() {
        val ctx = appContext ?: return
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val pulse = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "echomuse:wakeword_wakeup",
            )
            pulse?.acquire(10_000L)
        } catch (_: Exception) {
        }
        try {
            val launch = Intent(ctx, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            ctx.startActivity(launch)
        } catch (_: Exception) {
        }
    }

    fun bargeInCall() {
        val voice = currentVoiceCall
        val video = currentVideoCall
        if (voice == null && video == null) return
        // Before the SDK's flush, which alone does not tell the button from Muse going on to its next reply.
        val tts = activeCallTts
        scope.launch {
            try {
                tts?.bargeIn()
                voice?.bargeIn()
                video?.bargeIn()
            } catch (_: Exception) {
            }
        }
    }

    /** The chime for "speak now", unless the user already does. */
    private fun signalReady() {
        val now = SystemClock.elapsedRealtime()
        if (oneBreathCall && now - lastSpeechElapsedMs < SPEECH_PAUSE_MS) return
        preRollBuffer.muteUntil(now + READY_CHIME_MUTE_MS)
        EarconPlayer.playReadyChime()
    }

    /** Sets or stops a timer if that was the request, else hands over to Muse. */
    private fun settleWakeWord(decision: WakeFollowUpGate.Decision) {
        val handoff = when (decision) {
            WakeFollowUpGate.Decision.Pending -> return
            is WakeFollowUpGate.Decision.Timer -> {
                if (runLocalTimerCommand(decision.command)) return
                Log.i(TAG, "Wake word handoff: reason=timer_undecided")
                decision.handoff
            }
            is WakeFollowUpGate.Decision.Call -> {
                // Why it was no timer, never what was said.
                Log.i(TAG, "Wake word handoff: reason=${decision.reason.code}")
                decision.handoff
            }
        }
        if (_state.value.startsCallOnWakeWord) {
            startVoiceCall(handoff)
        } else {
            EarconPlayer.playEndChime()
            postNotice("Muse は休止中です。声で使えるのは「3分タイマー」などのタイマーだけです")
        }
    }

    /** Ends the call; with [onlyGen] nothing happens unless that one is still going on. */
    fun hangupCall(reason: String = "user_hangup", playEndChime: Boolean = true, onlyGen: Long? = null) {
        var jobToCancel: Job? = null
        var voiceToStop: RealtimeVoiceCall? = null
        var videoToStop: RealtimeVideoCall? = null
        var trackToRelease: AndroidPcm24kTrack? = null
        var wasActive = false
        val guardUntil = SystemClock.elapsedRealtime() + POST_HANGUP_GUARD_MS

        synchronized(callLock) {
            if (onlyGen != null && activeCallGen != onlyGen) return
            if (activeCallGen != 0L || _state.value.callPhase != CallPhase.IDLE) {
                wasActive = true
                callAudioFocus?.release()
                activeCallGen = 0L
                activeCallOwnerKey = ""
                jobToCancel = activeCallJob
                activeCallJob = null
                voiceToStop = currentVoiceCall
                currentVoiceCall = null
                videoToStop = currentVideoCall
                currentVideoCall = null
                trackToRelease = activeCallTrack
                activeCallTrack = null
                activeCallTts?.close()
                activeCallTts = null
            }
        }

        preRollBuffer.reset()
        detectorResetRequested.set(true)
        h264Decoder.resetSession()

        _state.update {
            it.copy(
                callPhase = CallPhase.IDLE,
                hangupSeconds = 0,
                micRms = 0,
                liveVideoActive = false,
                videoTransport = "",
                postHangupGuardUntilElapsedMs = guardUntil,
            )
        }

        if (wasActive) {
            Log.i(TAG, "Call ended locally: $reason")
            audioCoordinator.onCallEnded()
            if (playEndChime) {
                EarconPlayer.playEndChime()
            }
        }

        val tr = trackToRelease
        if (tr != null) {
            scope.launch {
                try {
                    tr.close()
                } catch (_: Exception) {
                }
            }
        }
        voiceToStop?.requestHangup(reason)
        videoToStop?.requestHangup(reason)
        jobToCancel?.cancel()

        if (wasActive && _state.value.isPaired && _state.value.linkConnected) {
            ensurePrewarmedVoiceLink(delayMs = 700L)
            triggerAvatarSync(delayMs = 1_500L)
        }
    }

    private fun clearPendingEndCalls() {
        synchronized(pendingEndCallsLock) {
            pendingEndCalls.clear()
        }
    }

    internal fun enqueuePendingEndCall(
        ownerKey: String,
        callId: String,
        bodyBytes: ByteArray,
        autoFlush: Boolean = true,
    ) {
        if (ownerKey.isEmpty()) return
        val st = store
        if (st != null && !st.matchesPairing(ownerKey)) return
        val now = SystemClock.elapsedRealtime()
        val queued = synchronized(pendingEndCallsLock) {
            if (st != null && !st.matchesPairing(ownerKey)) {
                pendingEndCalls.removeIf { it.ownerKey != (st.loadPairing()?.pairingId ?: "") }
                false
            } else {
                pendingEndCalls.removeIf {
                    now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS ||
                        it.ownerKey != ownerKey ||
                        it.callId == callId
                }
                while (pendingEndCalls.size >= 4) {
                    pendingEndCalls.removeFirst()
                }
                pendingEndCalls.addLast(
                    PendingEndCall(
                        ownerKey = ownerKey,
                        callId = callId,
                        bodyBytes = bodyBytes,
                        createdAtElapsedMs = now,
                    )
                )
                true
            }
        }
        if (!queued) return
        Log.w(TAG, "Queued fallback /voice/end-call cleanup for call_id=$callId")
        if (autoFlush) {
            scope.launch {
                flushPendingEndCalls(ownerKey)
            }
        }
    }

    internal suspend fun flushPendingEndCalls(
        ownerKey: String,
        onBeforeSnapshotLockForTest: (() -> Unit)? = null,
        requestTimeoutMs: Long = 5_000L,
    ) = endCallFlushMutex.withLock {
        if (ownerKey.isEmpty()) return@withLock
        val st = store
        if (st != null && !st.matchesPairing(ownerKey)) {
            synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
            return@withLock
        }
        val link = activeControlLink.get() ?: return@withLock
        if (link.ownerKey != ownerKey) return@withLock
        val ctrlSession = link.session
        if (!ctrlSession.isReadyAndOpen) return@withLock
        onBeforeSnapshotLockForTest?.invoke()
        val now = SystemClock.elapsedRealtime()
        val snapshot = synchronized(pendingEndCallsLock) {
            val liveOwner = prunePendingEndCallsLocked(now)
            if (st != null && liveOwner != ownerKey) {
                emptyList()
            } else {
                pendingEndCalls.filter { it.ownerKey == ownerKey }
            }
        }
        for (item in snapshot) {
            if (item.ownerKey != link.ownerKey) continue
            if (st != null && !st.matchesPairing(ownerKey)) break
            if (activeControlLink.get() !== link || !ctrlSession.isReadyAndOpen) break
            var done = false
            try {
                val (status, resp) = ctrlSession.request(
                    method = "POST",
                    path = "/voice/end-call",
                    body = item.bodyBytes,
                    headers = listOf(NoiseHeader("Content-Type", "application/json")),
                    timeoutMs = requestTimeoutMs,
                )
                if (status in 200..299) {
                    val json = runCatching { JSONObject(String(resp, Charsets.UTF_8)) }.getOrNull()
                    val res = json?.optJSONObject("result")
                    if (json?.optBoolean("ok", false) == true && res?.optBoolean("ok", false) == true) {
                        done = true
                        Log.i(TAG, "Fallback /voice/end-call acknowledged for call_id=${item.callId}")
                    }
                } else if (status in 400..499) {
                    done = true
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Fallback /voice/end-call timed out for call_id=${item.callId}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Fallback /voice/end-call retry failed for call_id=${item.callId}: ${e.message}")
            }
            synchronized(pendingEndCallsLock) {
                prunePendingEndCallsLocked()
                val match = pendingEndCalls.firstOrNull { it.callId == item.callId && it.ownerKey == ownerKey }
                if (match != null) {
                    if (done || match.attempts + 1 >= 3) {
                        pendingEndCalls.remove(match)
                    } else {
                        match.attempts += 1
                    }
                }
            }
        }
    }

    private fun sanitizeDisplayText(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\n' || ch == '\t' || ch.code >= 0x20) append(ch)
            }
        }

    private fun ensureBackgroundLoops() {
        ensureLinkLoop()
        ensureTokenRotationLoop()
        ensureAvatarSyncLoop()
        ensureAlertTickerLoop()
        if (_state.value.hasMicPermission) {
            ensureAudioLoop()
        }
    }

    private fun ensureAlertTickerLoop() {
        if (alertTickerJob?.isActive == true) return
        alertTickerJob = scope.launch {
            while (isActive) {
                try {
                    val engine = alertEngine
                    if (engine == null) {
                        delay(1000L)
                        continue
                    }
                    val (effects, nextDelay) = synchronized(alertSyncLock) {
                        val beforeSnap = _state.value.alertSnapshot
                        val fired = engine.tick()
                        val changed = fired.isNotEmpty() || engine.snapshot() != beforeSnap
                        val syncEffects = if (changed) {
                            syncAlertStateLocked(wakeScreenIfRinging = fired.isNotEmpty())
                        } else {
                            AlertSyncEffects()
                        }
                        syncEffects to engine.nextWakeupDelayMs()
                    }
                    applyAlertEffects(effects)

                    if (nextDelay == null) {
                        alertWakeChannel.receive()
                    } else {
                        val waitMs = when {
                            nextDelay <= 1_000L -> nextDelay.coerceAtLeast(50L)
                            nextDelay <= 30_000L -> 500L
                            else -> (nextDelay - 5_000L).coerceAtMost(30_000L)
                        }
                        withTimeoutOrNull(waitMs) {
                            alertWakeChannel.receive()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Alert ticker loop recovered from error: ${e.message}", e)
                    delay(1000L)
                }
            }
        }
    }

    fun onAlertAlarmWakeup() {
        val effects = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return
            val fired = engine.tick()
            syncAlertStateLocked(wakeScreenIfRinging = fired.isNotEmpty())
        }
        applyAlertEffects(effects)
    }

    /**
     * Wall clock was set or timezone changed (`ACTION_TIME_CHANGED` / `ACTION_TIMEZONE_CHANGED`):
     * re-anchor future alarm occurrences to local time and reschedule AlarmManager.
     */
    fun onClockOrTimezoneChanged() {
        val effects = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return
            engine.recalculateAlarmsForClockChange()
            val fired = engine.tick()
            syncAlertStateLocked(wakeScreenIfRinging = fired.isNotEmpty())
        }
        applyAlertEffects(effects)
    }

    fun setAlarmLocal(
        hour: Int,
        minute: Int,
        label: String = "",
        repeatDays: Set<java.time.DayOfWeek> = emptySet(),
    ): AlarmSetResult {
        val (res, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return AlarmSetResult(ok = false, error = "not initialized")
            val r = engine.setAlarm(hour = hour, minute = minute, rawLabel = label, repeatDays = repeatDays)
            val eff = if (r.ok) syncAlertStateLocked(wakeScreenIfRinging = false) else AlertSyncEffects()
            r to eff
        }
        applyAlertEffects(effects)
        return res
    }

    fun cancelAlarmLocal(
        id: String? = null,
        label: String? = null,
        hour: Int? = null,
        minute: Int? = null,
        cancelAll: Boolean = false,
    ): AlarmCancelResult {
        val (res, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return AlarmCancelResult(ok = false, error = "not initialized")
            val r = engine.cancelAlarm(id = id, label = label, hour = hour, minute = minute, cancelAll = cancelAll)
            val eff = if (r.ok && r.cancelled.isNotEmpty()) {
                syncAlertStateLocked(wakeScreenIfRinging = false)
            } else {
                AlertSyncEffects()
            }
            r to eff
        }
        applyAlertEffects(effects)
        return res
    }

    fun startTimerLocal(seconds: Int, label: String = ""): TimerStartResult {
        val (res, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return TimerStartResult(ok = false, error = "not initialized")
            val r = engine.startTimer(seconds = seconds, rawLabel = label)
            val eff = if (r.ok) syncAlertStateLocked(wakeScreenIfRinging = false) else AlertSyncEffects()
            r to eff
        }
        applyAlertEffects(effects)
        return res
    }

    fun cancelTimerLocal(id: String? = null, label: String? = null, cancelAll: Boolean = false): TimerCancelResult {
        val (res, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return TimerCancelResult(ok = false, error = "not initialized")
            val r = engine.cancelTimer(id = id, label = label, cancelAll = cancelAll)
            val eff = if (r.ok && r.cancelled.isNotEmpty()) {
                syncAlertStateLocked(wakeScreenIfRinging = false)
            } else {
                AlertSyncEffects()
            }
            r to eff
        }
        applyAlertEffects(effects)
        return res
    }

    /** Shows [text] over whatever is on screen for a few seconds. */
    private fun postNotice(text: String) {
        val notice = UiNotice(nextNoticeId.incrementAndGet(), text, SystemClock.elapsedRealtime())
        _state.update { it.copy(notice = notice) }
    }

    /**
     * Carries out a timer request made by voice or on screen without Muse, and confirms it by sound and on screen. False when only Muse can
     * settle which timer was meant.
     */
    internal fun runLocalTimerCommand(command: LocalTimerCommand): Boolean = when (command) {
        is LocalTimerCommand.Start -> {
            val res = startTimerLocal(command.seconds)
            Log.i(TAG, "Local timer start: ${command.seconds}s -> ${res.timer?.id ?: res.errorCode?.wire ?: res.error}")
            if (res.ok) {
                EarconPlayer.playConfirmChime()
                postNotice(res.confirmJa)
            } else {
                EarconPlayer.playEndChime()
                postNotice(describeTimerFailure(res))
            }
            true
        }
        is LocalTimerCommand.Cancel -> {
            val timers = _state.value.alertSnapshot.timers
            val named = command.seconds?.let { wanted -> timers.filter { it.durationSec == wanted } }
            val res = when {
                timers.isEmpty() || command.all -> cancelTimerLocal(cancelAll = true)
                named == null -> cancelTimerLocal()
                named.size == 1 -> cancelTimerLocal(id = named.single().id)
                else -> TimerCancelResult(ok = false, errorCode = AlertErrorCode.AMBIGUOUS)
            }
            Log.i(TAG, "Local timer cancel: $command of ${timers.size} -> ${res.errorCode?.wire ?: "${res.cancelled.size} cancelled"}")
            if (res.ok) {
                if (res.cancelled.isEmpty()) EarconPlayer.playEndChime() else EarconPlayer.playConfirmChime()
                postNotice(res.confirmJa)
            }
            res.ok
        }
    }

    internal fun describeTimerFailure(res: TimerStartResult): String = when (res.errorCode) {
        AlertErrorCode.LIMIT_REACHED -> "同時に使えるタイマーは${AlertEngine.MAX_ACTIVE_TIMERS}件までです"
        else -> "タイマーを開始できませんでした"
    }

    fun postAlertNotification(
        title: String,
        body: String = "",
        chime: Boolean = true,
        snoozeMinutes: Int = AlertEngine.DEFAULT_REMINDER_SNOOZE_MIN,
        urgent: Boolean = false,
    ): ActiveAlert? {
        val (alert, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return null
            val posted = engine.postNotification(
                rawTitle = title,
                rawBody = body,
                snoozeMinutes = snoozeMinutes,
                urgent = urgent,
            )
            val eff = syncAlertStateLocked(wakeScreenIfRinging = urgent)
            scheduleNotificationChime(posted, chime)
            posted to eff.copy(wakeScreen = true)
        }
        applyAlertEffects(effects)
        return alert
    }

    fun dismissAlert(occurrenceId: String? = null): Int {
        val (count, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return 0
            val removed = engine.dismiss(occurrenceId = occurrenceId, ringingOnly = false)
            if (engine.snapshot().activeAlerts.isEmpty()) {
                alertSoundPlayer.cancelNotificationChimes()
            }
            removed.size to syncAlertStateLocked(wakeScreenIfRinging = false)
        }
        applyAlertEffects(effects)
        return count
    }

    fun dismissRingingAlerts(): Boolean {
        val (stopped, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return false
            val removed = engine.dismiss(occurrenceId = null, ringingOnly = true)
            if (removed.isNotEmpty()) {
                // Stop audio synchronously under alertSyncLock before wake chime or call starts.
                true to syncAlertStateLocked(wakeScreenIfRinging = false)
            } else {
                false to AlertSyncEffects()
            }
        }
        applyAlertEffects(effects)
        return stopped
    }

    fun snoozeAlert(occurrenceId: String? = null, minutes: Int? = null): SnoozeResult {
        val (res, effects) = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return SnoozeResult(ok = false, error = "not initialized")
            val r = engine.snooze(occurrenceId = occurrenceId, minutes = minutes)
            val eff = if (r.ok) syncAlertStateLocked(wakeScreenIfRinging = false) else AlertSyncEffects()
            r to eff
        }
        applyAlertEffects(effects)
        return res
    }

    private fun onAlertRingAutoTimeout() {
        val effects = synchronized(alertSyncLock) {
            val engine = alertEngine ?: return
            engine.markRingingTimedOut()
            syncAlertStateLocked(wakeScreenIfRinging = false)
        }
        applyAlertEffects(effects)
    }

    private fun scheduleNotificationChime(alert: ActiveAlert, chime: Boolean) {
        if (!alert.ringing && chime) {
            alertSoundPlayer.playNotificationChime(
                acquirePolicy = { audioCoordinator.beginNotificationChime() },
                onFinished = { audioCoordinator.onNotificationChimeFinished() },
            )
        }
    }

    /**
     * Must be called while holding [alertSyncLock]. Keeps AlertEngine, UI StateFlow,
     * AlarmManager, AlertSoundPlayer, and AudioCoordinator strictly serialized (H3).
     */
    private fun syncAlertStateLocked(wakeScreenIfRinging: Boolean): AlertSyncEffects {
        val engine = alertEngine ?: return AlertSyncEffects()
        val snap = engine.snapshot()
        _state.update { it.copy(alertSnapshot = snap) }

        val ctx = appContext
        if (ctx != null) {
            val nextDelay = engine.nextTriggerDelayMs()
            if (nextDelay != null) {
                AlertAlarmScheduler.scheduleNextTimer(ctx, nextDelay)
            } else {
                AlertAlarmScheduler.cancelTimer(ctx)
            }
            val nextAlarmEpoch = engine.nextAlarmEpochMs()
            if (nextAlarmEpoch != null) {
                AlertAlarmScheduler.scheduleNextAlarm(ctx, nextAlarmEpoch)
            } else {
                AlertAlarmScheduler.cancelAlarm(ctx)
            }
        }
        alertWakeChannel.trySend(Unit)

        var shouldPreemptCall = false
        if (snap.hasRingingAlert) {
            shouldPreemptCall = isCallActive
            val isAlarm = snap.primaryAlert?.kind == AlertKind.ALARM
            if (!alertSoundPlayer.isRinging()) {
                audioCoordinator.onAlertRingingStarted()
                closeSoundPlayer()
                alertSoundPlayer.startRinging(isAlarm = isAlarm, onAutoTimeout = { onAlertRingAutoTimeout() })
            } else if (alertSoundPlayer.isRingingAlarmMotif() != isAlarm) {
                // Primary ringing alert switched kind (e.g. alarm fired during a ringing timer):
                // restart with the matching motif. AudioCoordinator already holds the ringing state.
                alertSoundPlayer.startRinging(isAlarm = isAlarm, onAutoTimeout = { onAlertRingAutoTimeout() })
            }
        } else if (alertSoundPlayer.isRinging() || audioCoordinator.isAlertRinging()) {
            alertSoundPlayer.stopRinging()
            audioCoordinator.onAlertRingingStopped()
        }
        if (snap.activeAlerts.isEmpty()) {
            alertSoundPlayer.cancelNotificationChimes()
        }
        return AlertSyncEffects(
            wakeScreen = wakeScreenIfRinging && snap.hasRingingAlert,
            preemptCall = shouldPreemptCall,
        )
    }

    private fun applyAlertEffects(effects: AlertSyncEffects) {
        if (effects.preemptCall) {
            hangupCall(reason = "alert_preempt", playEndChime = false)
        }
        if (effects.wakeScreen) {
            wakeDisplayAndBringToFront()
        }
    }

    private fun ensureAvatarSyncLoop() {
        if (avatarSyncLoopJob?.isActive == true) return
        avatarSyncLoopJob = scope.launch {
            // Interrupt the standby delay on call entry, not on every mic level or phase change.
            state.map { it.callPhase != CallPhase.IDLE }.distinctUntilChanged().collectLatest { inCall ->
                val interval = if (inCall) CALL_AVATAR_SYNC_INTERVAL_MS else AVATAR_SYNC_INTERVAL_MS
                while (isActive) {
                    delay(interval)
                    val current = state.value
                    if (current.isPaired && current.linkConnected) triggerAvatarSync()
                }
            }
        }
    }

    @Synchronized
    private fun triggerAvatarSync(delayMs: Long = 0L) {
        val st = store ?: return
        val baseDir = storeDir ?: return
        if (appContext == null) return
        if (avatarSyncJob?.isActive == true) return
        avatarSyncJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val pairing = st.loadPairing() ?: return@launch
            val link = activeControlLink.get() ?: return@launch
            val ownerKey = pairing.pairingId
            val session = link.session
            if (link.ownerKey != ownerKey || !session.isReadyAndOpen) return@launch
            avatarSyncOwnerKey = ownerKey
            val synced = AvatarSync.sync(session, baseDir, ownerKey) { updated ->
                if (st.matchesPairing(ownerKey)) {
                    _state.update { s ->
                        if (s.pairedOwnerKey == ownerKey || s.pairedOwnerKey.isEmpty()) s.copy(avatarAssets = updated) else s
                    }
                }
            }
            if (st.matchesPairing(ownerKey) && _state.value.avatarAssets != synced) {
                _state.update { s ->
                    if (s.pairedOwnerKey == ownerKey || s.pairedOwnerKey.isEmpty()) s.copy(avatarAssets = synced) else s
                }
            }
        }
    }

    private fun restartLinkLoop(forOwnerKey: String = store?.loadPairing()?.pairingId ?: "", clearVmCache: Boolean = false) {
        clearPrewarmedVoiceLink(clearVmCache = clearVmCache)
        val oldStop = linkStopDeferred
        linkStopDeferred = null
        oldStop?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        activeControlLink.set(null)
        _state.update { s ->
            if (s.isPaired && s.linkConnected) {
                s.copy(
                    linkConnected = false,
                    linkStatusText = "${s.museName} 再接続中...",
                )
            } else {
                s
            }
        }
        activeLinkOwnerKey = forOwnerKey
        ensureLinkLoop()
    }

    private fun cacheVmTarget(
        ownerKey: String,
        vmId: String,
        vmAuthToken: String,
        noiseHost: String,
        apiRoot: String,
    ) {
        cachedVmTarget = CachedVmTarget(
            ownerKey = ownerKey,
            vmId = vmId,
            vmAuthToken = vmAuthToken,
            noiseHost = noiseHost,
            apiRoot = apiRoot,
            cachedAtElapsedMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun clearPrewarmedVoiceLink(clearVmCache: Boolean) {
        synchronized(prewarmLock) {
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = null
            prewarmedVoiceLink?.let { link ->
                link.stopSignal.complete(Unit)
                link.job.cancel()
            }
            prewarmedVoiceLink = null
            if (clearVmCache) {
                cachedVmTarget = null
            }
        }
    }

    private fun takePrewarmedVoiceLink(ownerKey: String): PrewarmedVoiceLink? {
        synchronized(prewarmLock) {
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = null
            val existing = prewarmedVoiceLink ?: return null
            prewarmedVoiceLink = null
            val ageMs = SystemClock.elapsedRealtime() - existing.createdAtElapsedMs
            if (existing.target.ownerKey == ownerKey &&
                ageMs < PREWARM_MAX_AGE_MS &&
                existing.session.isReadyAndOpen
            ) {
                return existing
            }
            existing.stopSignal.complete(Unit)
            existing.job.cancel()
            return null
        }
    }

    private fun ensurePrewarmedVoiceLink(delayMs: Long = 0L) {
        val st = store ?: return
        val pairing = st.loadPairing() ?: return
        val target = cachedVmTarget ?: return
        if (isCallActive || !isNetworkOnline()) return
        if (target.ownerKey != pairing.pairingId) return

        synchronized(prewarmLock) {
            val existing = prewarmedVoiceLink
            if (existing != null &&
                existing.target.ownerKey == target.ownerKey &&
                existing.target.vmId == target.vmId &&
                existing.job.isActive &&
                (SystemClock.elapsedRealtime() - existing.createdAtElapsedMs) < PREWARM_MAX_AGE_MS
            ) {
                return
            }
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = scope.launch {
                if (delayMs > 0L) delay(delayMs)
                if (isCallActive || !isNetworkOnline()) return@launch
                val curTarget = cachedVmTarget ?: return@launch
                val curPairing = st.loadPairing() ?: return@launch
                val ownerKey = curPairing.pairingId
                if (curTarget.ownerKey != ownerKey) return@launch

                val stopDef = CompletableDeferred<Unit>()
                val candidate = LinkSession(
                    noiseHost = curTarget.noiseHost,
                    vmId = curTarget.vmId,
                    vmAuthToken = curTarget.vmAuthToken,
                    device = buildDeviceDescription(curPairing.nodeId),
                    registerDevice = false,
                    appId = "hatch-web",
                    ownerGuard = { st.matchesPairing(ownerKey) },
                )
                val startedAt = SystemClock.elapsedRealtime()
                lateinit var holder: PrewarmedVoiceLink
                val runJob = scope.launch(start = CoroutineStart.LAZY) {
                    val outcome = candidate.run(stopDef)
                    var shouldRewarm = false
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                            shouldRewarm = outcome == LinkOutcome.CLOSED &&
                                _state.value.linkConnected &&
                                !isCallActive &&
                                (SystemClock.elapsedRealtime() - startedAt) >= 15_000L
                        }
                    }
                    if (shouldRewarm) {
                        ensurePrewarmedVoiceLink(delayMs = 5_000L)
                    }
                }
                holder = PrewarmedVoiceLink(
                    target = curTarget,
                    session = candidate,
                    stopSignal = stopDef,
                    job = runJob,
                    createdAtElapsedMs = startedAt,
                )
                synchronized(prewarmLock) {
                    prewarmedVoiceLink?.let { prev ->
                        prev.stopSignal.complete(Unit)
                        prev.job.cancel()
                    }
                    prewarmedVoiceLink = holder
                }
                runJob.start()
                try {
                    candidate.waitTransportReady(20_000L)
                    Log.i(TAG, "Voice Noise session prewarmed in ${SystemClock.elapsedRealtime() - startedAt}ms (vm=${curTarget.vmId})")
                } catch (e: CancellationException) {
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                        }
                    }
                    stopDef.complete(Unit)
                    runJob.cancel()
                    throw e
                } catch (_: Exception) {
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                        }
                    }
                    stopDef.complete(Unit)
                    runJob.cancel()
                }
            }
        }
    }

    internal fun handleControlRegistered(
        ownerKey: String,
        pairingUsername: String,
        vmId: String,
        vmAuthToken: String,
        noiseHost: String,
        apiRoot: String,
        session: LinkSession,
        resolvedMuseName: String?,
        sessionSeq: Long = nextControlSessionSeq.incrementAndGet(),
    ) {
        val st = store
        if (ownerKey.isEmpty() || !session.isReadyAndOpen) return
        if (st != null && !st.matchesPairing(ownerKey)) return
        val link = activeControlLink.updateAndGet { cur ->
            when {
                cur == null -> OwnedControlSession(ownerKey, session, sessionSeq)
                cur.ownerKey == ownerKey && cur.session === session -> cur
                cur.ownerKey == ownerKey && cur.session.isReadyAndOpen && cur.seq > sessionSeq -> cur
                else -> OwnedControlSession(ownerKey, session, sessionSeq)
            }
        }
        if (link == null || link.session !== session || !session.isReadyAndOpen) {
            if (link?.session === session && !session.isReadyAndOpen) {
                activeControlLink.compareAndSet(link, null)
            }
            return
        }
        if (st != null && !st.matchesPairing(ownerKey)) {
            activeControlLink.compareAndSet(link, null)
            return
        }
        cacheVmTarget(ownerKey, vmId, vmAuthToken, noiseHost, apiRoot)
        val baseDir = storeDir
        val diskAvatar = if (st != null && baseDir != null) {
            val (liveOwner, loaded) = AvatarSync.reconcileAndLoadCache(baseDir) {
                st.loadPairing()?.pairingId ?: ""
            }
            if (liveOwner == ownerKey) loaded else return
        } else {
            AvatarAssets()
        }
        // Called before the name is known, too: the last one then still holds.
        claimMuseName(ownerKey, resolvedMuseName)
        _state.update { prev ->
            if (activeControlLink.get() !== link || !session.isReadyAndOpen || (st != null && !st.matchesPairing(ownerKey))) {
                prev
            } else {
                val sameOwner = prev.pairedOwnerKey == ownerKey
                val name = prev.wakeWord.settings.lastSyncedMuseName.ifBlank { "Muse" }
                prev.copy(
                    isPaired = true,
                    pairedOwnerKey = ownerKey,
                    pairedUsername = pairingUsername,
                    museName = name,
                    linkConnected = true,
                    linkStatusText = "$name 接続済み",
                    suspendedVmId = null,
                    avatarAssets = if (!sameOwner) {
                        diskAvatar
                    } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                        prev.avatarAssets
                    } else {
                        diskAvatar
                    },
                    pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                    transcriptText = if (sameOwner) prev.transcriptText else "",
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
        }
        val hasPendingEndCalls = synchronized(pendingEndCallsLock) {
            pendingEndCalls.any { it.ownerKey == ownerKey }
        }
        if (hasPendingEndCalls) {
            scope.launch {
                flushPendingEndCalls(ownerKey)
            }
        }
        if (!isCallActive) ensurePrewarmedVoiceLink()
        triggerAvatarSync()
    }

    private fun ensureLinkLoop() {
        if (appContext == null) return
        if (linkLoopJob?.isActive == true) return
        linkLoopJob = scope.launch {
            var backoffMs = 2000L
            val authGate = AuthRejectionGate()
            while (isActive) {
                val st = store
                val pairing = st?.loadPairing()
                if (st == null || pairing == null) {
                    activeLinkOwnerKey = ""
                    _state.update { it.copy(linkConnected = false, linkStatusText = "未ペアリング") }
                    delay(3000L)
                    continue
                }
                val ownerKey = pairing.pairingId
                activeLinkOwnerKey = ownerKey
                if (!isNetworkOnline()) {
                    if (st.matchesPairing(ownerKey)) {
                        _state.update {
                            it.copy(
                                linkConnected = false,
                                linkStatusText = "Wi-Fi未接続",
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = "Wi-Fiが切断されています",
                            )
                        }
                    }
                    delay(4000L)
                    continue
                }

                val apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2)
                val (vms, status) = MuseApi.fetchVmsWithStatus(pairing.accessToken, apiRoot)
                if (!isActive || !st.matchesPairing(ownerKey)) continue
                if (authGate.onFetchStatus(ownerKey, status)) {
                    val rotResult = rotateDeviceTokenWithStatus(pairing)
                    val waitMs = authGate.delayAfterRefreshMs(ownerKey, rotResult.first, rotResult.second)
                    if (isActive && waitMs > 0L && st.matchesPairing(ownerKey)) {
                        _state.update {
                            it.copy(
                                linkConnected = false,
                                linkStatusText = "認証更新待機中",
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = if (rotResult.first) {
                                    "サーバーでトークンが拒否されました。しばらくして再試行します。"
                                } else {
                                    "トークン更新に一時失敗しました。再試行します。"
                                },
                            )
                        }
                        delay(waitMs)
                    }
                    continue
                }
                val chosen = MuseApi.selectVm(vms, pairing.preferredVmId)
                val vmId = chosen?.let { MuseApi.vmSessionId(it) } ?: ""
                if (chosen == null || vmId.isEmpty()) {
                    if (st.matchesPairing(ownerKey)) {
                        _state.update { it.copy(linkConnected = false, linkStatusText = "VM取得待機中") }
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                    continue
                }

                _state.update { it.observeVm(ownerKey, vmId, chosen.suspended) }
                val stopDef = CompletableDeferred<Unit>()
                linkStopDeferred = stopDef
                val noiseHost = ServerHosts.noiseHost(pairing.noiseHost)
                val sessionStartMs = SystemClock.elapsedRealtime()
                val sessionSeq = nextControlSessionSeq.incrementAndGet()
                lateinit var session: LinkSession
                session = LinkSession(
                    noiseHost = noiseHost,
                    vmId = vmId,
                    vmAuthToken = chosen.vmAuthToken,
                    device = buildDeviceDescription(pairing.nodeId),
                    registerDevice = true,
                    ownerGuard = { st.matchesPairing(ownerKey) },
                    onRegistered = { resolvedMuseName ->
                        handleControlRegistered(
                            ownerKey = ownerKey,
                            pairingUsername = pairing.username,
                            vmId = vmId,
                            vmAuthToken = chosen.vmAuthToken,
                            noiseHost = noiseHost,
                            apiRoot = apiRoot,
                            session = session,
                            resolvedMuseName = resolvedMuseName,
                            sessionSeq = sessionSeq,
                        )
                    },
                    commands = { buildDeviceCommands(this, ownerKey, runtimeSoundPlayer) },
                    crashReports = st.crashReports,
                )

                val outcome = runControlSession(ownerKey, session, stopDef)
                if (!isActive) break
                if (!st.matchesPairing(ownerKey)) continue

                when (outcome) {
                    LinkOutcome.UNPAIRED -> {
                        if (st.unpairIfOwner(ownerKey)) {
                            handleAuthUnpaired("remote_unpair", "Muse側からペアリングが解除されました")
                        }
                    }
                    LinkOutcome.UNREACHABLE -> {
                        st.wake(pairing, vmId)
                        delay(5000L)
                    }
                    LinkOutcome.STOPPED -> delay(500L)
                    else -> {
                        val livedMs = SystemClock.elapsedRealtime() - sessionStartMs
                        backoffMs = if (livedMs >= 30_000L) 1500L else (backoffMs * 2).coerceAtMost(60_000L)
                        delay(backoffMs)
                    }
                }
            }
        }
    }

    private fun ensureTokenRotationLoop() {
        if (tokenRotateJob?.isActive == true) return
        tokenRotateJob = scope.launch {
            while (isActive) {
                delay(60_000L)
                val pairing = store?.loadPairing() ?: continue
                val ageSec = (System.currentTimeMillis() / 1000L) - pairing.accessTokenSavedAt
                if (ageSec >= 3 * 3600L && isNetworkOnline()) {
                    rotateDeviceTokenWithStatus(pairing)
                }
            }
        }
    }

    internal suspend fun runControlSession(
        ownerKey: String,
        session: LinkSession,
        stopDef: CompletableDeferred<Unit>,
    ): LinkOutcome {
        val st = store
        val outcome = try {
            session.run(stopDef)
        } finally {
            closeSoundPlayer()
            activeControlLink.updateAndGet { cur ->
                if (cur != null && (cur.session === session || !cur.session.isReadyAndOpen)) null else cur
            }
        }
        if (!currentCoroutineContext().isActive) return outcome
        if (st != null && !st.matchesPairing(ownerKey)) return outcome
        _state.update { s ->
            if (hasLiveControlSession(ownerKey)) s
            else s.copy(
                linkConnected = false,
                linkStatusText = if (s.isPaired) "${s.museName} 再接続中..." else "未ペアリング",
            )
        }
        return outcome
    }

    internal fun handleAuthUnpaired(hangupReason: String, message: String) {
        val st = store
        val stillPaired = st?.loadPairing() != null
        if (!stillPaired) {
            stopBlePairing()
            closeSoundPlayer()
            linkStopDeferred?.complete(Unit)
            activeControlLink.set(null)
            val baseDir = storeDir ?: appContext?.let { File(it.filesDir, "musegadget") }
            if (st != null) {
                synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
                if (baseDir != null) {
                    AvatarSync.reconcileAndLoadCache(baseDir) { st.loadPairing()?.pairingId ?: "" }
                }
            } else {
                clearPendingEndCalls()
                if (baseDir != null) AvatarSync.clearCache(baseDir)
            }
            clearPrewarmedVoiceLink(clearVmCache = true)
            avatarSyncJob?.cancel()
            avatarSyncJob = null
            avatarSyncOwnerKey = ""
            hangupCall(hangupReason)
        }
        refreshStateFromDisk()
        _state.update { s ->
            if (s.isPaired || st?.loadPairing() != null) s else s.copy(
                pairedOwnerKey = "",
                pairedUsername = "",
                linkConnected = false,
                linkStatusText = "未ペアリング",
                avatarAssets = AvatarAssets(),
                museName = "Muse",
                pinnedNotice = "",
                transcriptText = "",
                setupOverrideStep = if (s.hasSdkToken) 2 else 1,
                errorSeverity = ErrorSeverity.AUTH_REQUIRED,
                pairingStatusText = message,
                errorMessage = message,
            )
        }
    }

    private suspend fun rotateDeviceTokenWithStatus(pairing: SavedPairing): Pair<Boolean, Int?> {
        val st = store ?: return false to null
        val result = st.refresh(pairing)
        if (result.first || result.second == 401) clearPrewarmedVoiceLink(clearVmCache = true)
        if (result.second == 401 && st.loadPairing() == null) {
            handleAuthUnpaired("refresh_rejected", "デバイストークンが拒否されました。再ペアリングしてください。")
        }
        return result
    }

    internal fun levelForPercent(percent: Int, max: Int): Int = (percent * max / 100.0).roundToInt()

    internal fun buildDeviceDescription(nodeId: String): DeviceDescription =
        DeviceDescription(
            nodeId = nodeId,
            displayName = "Echo Show 5",
            version = MuseApi.APP_VERSION,
            modelId = "echo-show-5-cronos",
            modelName = "Amazon Echo Show 5 2nd Gen",
            guide = DEVICE_GUIDE_MD,
        )

    internal fun buildDeviceCommands(
        session: LinkSession,
        ownerKey: String,
        player: SoundPlayer,
    ): List<Command> {
        suspend fun invokeGuarded(cmdName: String, params: JSONObject): JSONObject {
            if (store?.matchesPairing(ownerKey) != true) {
                throw CommandFailure("unpaired", "unpaired")
            }
            return dispatchDeviceCommand(cmdName, params, ownerKey)
        }
        val percentParam = mapOf(
            "percent" to Parameter(JsonType.INTEGER, "Absolute percentage from 0 to 100 inclusive."),
        )
        return listOf(
            session.soundPlayCommand(player),
            Command(
                name = "echomuse.health",
                description = "Report muse-gadget-android sdk_version, current local time, uptime, free memory, wake-word status, active timers/alerts, and alarms on Echo Show 5.",
            ) { params -> invokeGuarded("echomuse.health", params) },
            Command(
                name = "display.card",
                description = "Show or clear a short text note on the Echo Show 5 ambient standby display.",
                required = mapOf(
                    "text" to Parameter(JsonType.STRING, "Note text to pin on screen, or empty string to clear."),
                ),
            ) { params -> invokeGuarded("display.card", params) },
            Command(
                name = "audio.set_volume",
                description = "Set media volume to the nearest supported step. Zero mutes playback.",
                required = percentParam,
            ) { params -> invokeGuarded("audio.set_volume", params) },
            Command(
                name = "display.set_brightness",
                description = "Set manual system brightness. Zero means minimum, not screen off. Night dim still overrides brightness outside calls.",
                required = percentParam,
            ) { params -> invokeGuarded("display.set_brightness", params) },
        ) + AlertCommandHandler.commands(::invokeGuarded) + MediaControls.descriptions.map { (name, description) ->
            Command(name = name, description = description) { params -> invokeGuarded(name, params) }
        }
    }

    /**
     * Runs one alert command with the engine, the UI state and the sound in step. The owner is checked again
     * under [alertSyncLock]: [unpairDevice] unpairs before it clears the alerts under the same lock, so that a
     * command either is refused here or has its effect cleared there.
     */
    private fun executeAlertCommand(name: String, params: JSONObject, ownerKey: String?): JSONObject {
        Log.i(TAG, "Alert command $name: ${AlertCommandHandler.summarize(params)}")
        val payload = try {
            runAlertCommand(name, params, ownerKey)
        } catch (e: CommandFailure) {
            Log.w(TAG, "Alert command $name refused: ${AlertCommandHandler.summarize(e)}")
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Alert command $name failed", e)
            throw e
        }
        Log.i(TAG, "Alert command $name done: ${AlertCommandHandler.summarize(payload)}")
        // Muse may say so late or not at all, so the screen confirms it, also during a call.
        if (name == "timer.start") postNotice(payload.getString("confirm_ja"))
        return payload
    }

    private fun runAlertCommand(name: String, params: JSONObject, ownerKey: String?): JSONObject {
        val (payload, effects) = synchronized(alertSyncLock) {
            if (ownerKey == null || store?.matchesPairing(ownerKey) != true) {
                throw CommandFailure("unpaired", "unpaired")
            }
            val handler = alertCommands ?: throw CommandFailure("unavailable", "device unavailable")
            val result = handler.execute(name, params)
            val shouldWake = name == "alert.notify"
            val syncEffects = if (name == "timer.list" || name == "alarm.list") {
                AlertSyncEffects()
            } else {
                syncAlertStateLocked(wakeScreenIfRinging = shouldWake)
            }
            result to syncEffects.copy(wakeScreen = syncEffects.wakeScreen || shouldWake)
        }
        applyAlertEffects(effects)
        return payload
    }

    internal suspend fun dispatchDeviceCommand(name: String, params: JSONObject, ownerKey: String): JSONObject {
        if (commandPermissions.isPending(name, ownerKey, SystemClock.elapsedRealtime())) {
            throw CommandPermissions.pendingError()
        }
        return try {
            executeDeviceCommand(name, params, ownerKey)
        } catch (e: CommandFailure) {
            if (e.code != CommandPermissions.REQUIRED) throw e
            val requested = withContext(Dispatchers.Main.immediate) {
                if (store?.matchesPairing(ownerKey) != true) {
                    CommandFailure("unpaired", "unpaired")
                } else {
                    commandPermissions.request(name, params, ownerKey, SystemClock.elapsedRealtime())
                }
            }
            throw requested
        }
    }

    internal fun executeDeviceCommand(
        name: String,
        params: JSONObject,
        ownerKey: String? = null,
        onBeforeStateUpdateForTest: (() -> Unit)? = null,
    ): JSONObject {
        if (AlertCommandHandler.handles(name)) return executeAlertCommand(name, params, ownerKey)
        return when (name) {
            in MediaControls.descriptions -> {
                if (ownerKey == null || store?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext ?: throw CommandFailure("unavailable", "device unavailable")
                if (!MediaControls.hasAccess(ctx)) throw CommandPermissions.missingAccess()
                MediaControls.execute(ctx, name)
            }
            "audio.set_volume", "display.set_brightness" -> {
                val value = (params.opt("percent") as? Number)?.toDouble()
                if (value == null || value !in 0.0..100.0 || value % 1.0 != 0.0) {
                    throw CommandFailure("invalid_params", "percent must be an integer from 0 to 100")
                }
                if (ownerKey == null || store?.matchesPairing(ownerKey) != true) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val ctx = appContext ?: throw CommandFailure("unavailable", "device unavailable")
                val payload = JSONObject()
                if (name == "audio.set_volume") {
                    val audio = ctx.getSystemService(AudioManager::class.java)
                        ?: throw CommandFailure("unavailable", "audio unavailable")
                    if (audio.isVolumeFixed) throw CommandFailure("unsupported", "volume is fixed")
                    val stream = AudioManager.STREAM_MUSIC
                    val max = audio.getStreamMaxVolume(stream)
                    audio.setStreamVolume(stream, levelForPercent(value.toInt(), max), 0)
                    val actual = audio.getStreamVolume(stream)
                    payload.put("percent", (actual * 100.0 / max).roundToInt())
                        .put("level", actual).put("max_level", max)
                } else {
                    if (!Settings.System.canWrite(ctx)) {
                        throw CommandPermissions.missingAccess()
                    }
                    val resolver = ctx.contentResolver
                    val level = levelForPercent(value.toInt(), 255).coerceAtLeast(1)
                    if (!Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, level) ||
                        !Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    ) throw CommandFailure("failed", "could not set manual brightness")
                    payload.put("percent", value.toInt()).put("level", level)
                        .put("night_dim_enabled", _state.value.nightDimEnabled)
                }
                payload
            }
            "echomuse.health" -> {
                val rt = Runtime.getRuntime()
                val s = _state.value
                val zone = SystemAlertClock.zoneId()
                val snap = s.alertSnapshot
                JSONObject()
                    .put("sdk_version", BuildConfig.MUSE_GADGET_SDK_VERSION)
                    .put("now_iso", AlertFormatters.formatIso(SystemAlertClock.epochMs(), zone))
                    .put("timezone", zone.id)
                    .put("uptime_seconds", SystemClock.elapsedRealtime() / 1000L)
                    .put("jvm_used_mb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
                    .put("wake_word_enabled", s.wakeWordEnabled)
                    .put("wake_word_engine", s.wakeWord.engine.code)
                    .put("wake_word_phrase", s.wakeWord.phrase)
                    .put("wake_listening_active", s.wakeListeningActive)
                    .put("hardware_mic_muted", s.hardwareMicMuted)
                    .put("active_timers_count", snap.timers.size)
                    .put("ringing_alert_count", snap.activeAlerts.count { it.ringing })
                    .put("active_alert_title", snap.primaryAlert?.title ?: "")
                    .put("active_alarms_count", snap.alarms.count { it.enabled })
                    .put(
                        "next_alarm_iso",
                        snap.nextAlarm?.let { AlertFormatters.formatIso(it.nextTriggerEpochMs, zone) } ?: "",
                    )
            }
            "display.card" -> {
                val st = store
                if (ownerKey != null && st != null && !st.matchesPairing(ownerKey)) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val text = sanitizeDisplayText(params.optString("text", "")).trim().take(200)
                onBeforeStateUpdateForTest?.invoke()
                var accepted = true
                _state.update { prev ->
                    val ownerValid = ownerKey == null ||
                        ((st == null || st.matchesPairing(ownerKey)) &&
                            (prev.pairedOwnerKey == ownerKey || (st == null && prev.pairedOwnerKey.isEmpty())))
                    if (!ownerValid) {
                        accepted = false
                        prev
                    } else {
                        prev.copy(pinnedNotice = text)
                    }
                }
                if (!accepted) {
                    throw CommandFailure("unpaired", "unpaired")
                } else {
                    JSONObject().put("pinned", text)
                }
            }
            else -> throw CommandFailure("unsupported", "unknown command: $name")
        }
    }

    private fun restartAudioLoop() {
        val prev = audioLoopJob
        audioLoopJob = null
        ensureAudioLoop(waitForPrevious = prev)
    }

    /** The detector for the engine in effect. The kana engine that does not start gives way to "Hey Muse". */
    private fun openWakeWordDetector(): WakeWordDetector {
        val status = _state.value.wakeWord
        if (status.engine == WakeWordEngineType.CHIBI_KANA) {
            val detector = appContext?.let { ChibiModelStore.prepare(it) }
                ?.let { ChibiWakeWordDetector.open(it, status.target, status.settings.kanaSensitivity) }
            if (detector != null) {
                logWakeWord(status)
                return detector
            }
            markChibiUnavailable()
        }
        return MuseWakeWord(_state.value.wakeSensitivity)
    }

    private fun ensureAudioLoop(waitForPrevious: Job? = null) {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            if (waitForPrevious != null) {
                try {
                    waitForPrevious.cancelAndJoin()
                } catch (_: Exception) {
                }
            }
            while (isActive) {
                if (!_state.value.hasMicPermission) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(2000L)
                    continue
                }
                var mic: MicStream? = null
                var detector: WakeWordDetector? = null
                try {
                    var wake = openWakeWordDetector()
                    detector = wake
                    val followUpGate = WakeFollowUpGate()
                    val capture = AndroidMic24kCapture()
                    var record = capture.openStarted(forCall = isCallActive)
                    mic = record

                    val frameShorts = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES) // 960 samples @ 24 kHz = 40 ms
                    var zeroFrames = 0
                    var consecutiveReadErrors = 0
                    var reopenAtMs = 0L

                    while (isActive && _state.value.hasMicPermission) {
                        if (capture.mustReopen(record, isCallActive) && SystemClock.elapsedRealtime() >= reopenAtMs) {
                            record = capture.switchOver(record, forCall = isCallActive)
                            mic = record
                            if (capture.mustReopen(record, isCallActive)) {
                                // It still hears, only with more echo or with gaps for Alexa.
                                Log.w(TAG, "Could not switch the microphone, trying again")
                                reopenAtMs = SystemClock.elapsedRealtime() + MIC_REOPEN_RETRY_MS
                            }
                        }
                        var readTotal = 0
                        var readErr = 0
                        while (readTotal < frameShorts.size && isActive) {
                            val n = record.read(frameShorts, readTotal, frameShorts.size - readTotal)
                            if (n < 0) {
                                readErr = n
                                break
                            }
                            if (n == 0) {
                                delay(10L)
                                break
                            }
                            readTotal += n
                        }
                        if (readErr < 0) {
                            consecutiveReadErrors += 1
                            if (consecutiveReadErrors >= 5 || readErr == AudioRecord.ERROR_DEAD_OBJECT) {
                                throw IllegalStateException("AudioRecord read failed ($readErr)")
                            }
                            delay(20L)
                            continue
                        }
                        consecutiveReadErrors = 0
                        if (readTotal <= 0) continue

                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (AndroidMic24kCapture.isPureDigitalSilence(frameShorts, readTotal)) {
                            zeroFrames = (zeroFrames + 1).coerceAtMost(1000)
                        } else {
                            zeroFrames = 0
                        }
                        val hwMuted = zeroFrames >= 15 // >= 0.6s pure zero samples from privacy FPGA gate

                        val callActive = isCallActive
                        if (callActive) {
                            val pcmBytes = AndroidMic24kCapture.shortsToLittleEndianBytes(frameShorts, readTotal)
                            preRollBuffer.pushFrame(pcmBytes, nowElapsed)
                        }

                        val wakeWord = _state.value.wakeWord
                        if (!wake.isAvailable() && wake is ChibiWakeWordDetector) markChibiUnavailable()
                        val wantsChibi = _state.value.wakeWord.engine == WakeWordEngineType.CHIBI_KANA
                        if (wantsChibi != (wake is ChibiWakeWordDetector)) {
                            wake.close()
                            wake = openWakeWordDetector()
                            detector = wake
                        }
                        val chibi = wake as? ChibiWakeWordDetector
                        chibi?.update(wakeWord.target, wakeWord.settings.kanaSensitivity)

                        if (detectorResetRequested.compareAndSet(true, false)) {
                            wake.reset()
                            followUpGate.cancel()
                        }

                        val curState = _state.value
                        val shouldDetect = curState.listensForWakeWord(callActive, hwMuted, nowElapsed)

                        var woke = false
                        if (shouldDetect) {
                            woke = wake.feed24k(frameShorts, 0, readTotal)
                        }
                        if (hwMuted) wake.onMicMuted()

                        if (chibi != null) {
                            val rms = WakeVadGate.rms(frameShorts, 0, readTotal)
                            if (followUpGate.observe(rms, nowElapsed)) lastSpeechElapsedMs = nowElapsed
                            if (!callActive && shouldDetect) {
                                preRollBuffer.pushFrame(
                                    AndroidMic24kCapture.shortsToLittleEndianBytes(frameShorts, readTotal),
                                    nowElapsed,
                                )
                            }
                        }

                        val cur = _state.value
                        if (woke || cur.wakeListeningActive != shouldDetect || cur.hardwareMicMuted != hwMuted) {
                            val score = if (woke) wake.takePeakScore() else 0f
                            _state.update { s ->
                                s.copy(
                                    wakeListeningActive = shouldDetect,
                                    hardwareMicMuted = hwMuted,
                                    lastWakeScore = if (score > 0f) score else s.lastWakeScore,
                                )
                            }
                        }

                        if (woke && !isCallActive) {
                            val handoff = wake.takeHandoff()
                            val stoppedRinging = dismissRingingAlerts()
                            // The audio since the wake word is full of the alarm or the sound that was playing.
                            val playingSound = runtimeSoundPlayer.state == SoundPlayer.State.BUSY
                            if (chibi != null && handoff != null && !stoppedRinging && !playingSound &&
                                _state.value.takesTimersAfterWakeWord
                            ) {
                                followUpGate.start(handoff, nowElapsed)
                                wakeDisplayAndBringToFront()
                            } else {
                                if (chibi != null) {
                                    Log.i(
                                        TAG,
                                        "Wake word handoff: reason=not_read stoppedRinging=$stoppedRinging " +
                                            "playingSound=$playingSound position=${handoff != null}",
                                    )
                                }
                                wake.reset()
                                if (_state.value.startsCallOnWakeWord) {
                                    startVoiceCall()
                                } else if (stoppedRinging) {
                                    EarconPlayer.playEndChime()
                                } else if (_state.value.showsSetupOnWakeWord) {
                                    EarconPlayer.playWakeChime()
                                    wakeDisplayAndBringToFront()
                                }
                            }
                        }

                        if (followUpGate.isPending) {
                            if (chibi == null || !shouldDetect || isCallActive || _state.value.alertSnapshot.hasRingingAlert) {
                                followUpGate.cancel()
                                wake.reset()
                            } else {
                                val decision = followUpGate.decide(chibi.followUp, nowElapsed)
                                if (decision != WakeFollowUpGate.Decision.Pending) {
                                    wake.reset()
                                    settleWakeWord(decision)
                                }
                            }
                        }
                        if (_state.value.wakeFollowUpActive != followUpGate.isPending) {
                            _state.update { it.copy(wakeFollowUpActive = followUpGate.isPending) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Audio capture loop restarting after error: ${e.message}")
                    _state.update { it.copy(wakeListeningActive = false, wakeFollowUpActive = false) }
                    delay(1500L)
                } finally {
                    mic?.close()
                    try {
                        detector?.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun isNetworkOnline(): Boolean {
        val ctx = appContext ?: return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

class EchoMuseService : Service() {
    companion object {
        const val CHANNEL_ID = "echomuse_resident"
        const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, EchoMuseService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private var clockChangeReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        EchoMuseRuntime.initialize(this)
        registerClockChangeReceiver()
    }

    override fun onDestroy() {
        EchoMuseRuntime.closeSoundPlayer()
        clockChangeReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        clockChangeReceiver = null
        super.onDestroy()
    }

    /**
     * `TIME_SET` / `TIMEZONE_CHANGED` cannot be declared in the manifest for modern targets, so the
     * resident foreground service listens dynamically and re-anchors alarm schedules.
     */
    private fun registerClockChangeReceiver() {
        if (clockChangeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    -> EchoMuseRuntime.onClockOrTimezoneChanged()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        clockChangeReceiver = receiver
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EchoMuseRuntime.initialize(this)
        EchoMuseRuntime.refreshPermissions()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Echo Muse 常駐サービス",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "ウェイクワード待受と Muse 接続を維持します"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        return builder
            .setContentTitle("Echo Muse")
            .setContentText("Muse スマートディスプレイ待受中")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}

class AdminCommandReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SET_TOKEN = "jp.nuits.echomuse.ACTION_SET_TOKEN"
        private const val PAIRING_START_WAIT_MS = 2_000L
        const val ACTION_START_PAIRING = "jp.nuits.echomuse.ACTION_START_PAIRING"
        const val ACTION_STOP_PAIRING = "jp.nuits.echomuse.ACTION_STOP_PAIRING"
        const val ACTION_START_CALL = "jp.nuits.echomuse.ACTION_START_CALL"
        const val ACTION_HANGUP = "jp.nuits.echomuse.ACTION_HANGUP"
        const val ACTION_TOGGLE_WAKEWORD = "jp.nuits.echomuse.ACTION_TOGGLE_WAKEWORD"
        const val ACTION_SET_WAKEWORD = "jp.nuits.echomuse.ACTION_SET_WAKEWORD"
        const val ACTION_SET_TTS = "jp.nuits.echomuse.ACTION_SET_TTS"
        const val ACTION_START_TIMER = "jp.nuits.echomuse.ACTION_START_TIMER"
        const val ACTION_NOTIFY_ALERT = "jp.nuits.echomuse.ACTION_NOTIFY_ALERT"
        const val ACTION_DISMISS_ALERT = "jp.nuits.echomuse.ACTION_DISMISS_ALERT"
        const val ACTION_SET_ALARM = "jp.nuits.echomuse.ACTION_SET_ALARM"
        const val ACTION_CANCEL_ALARM = "jp.nuits.echomuse.ACTION_CANCEL_ALARM"
        private val ADMIN_TIME_REGEX = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$")
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val act = intent?.action ?: return
        EchoMuseRuntime.initialize(context)
        when (act) {
            ACTION_SET_TOKEN -> {
                val tok = intent.getStringExtra("token") ?: ""
                val res = EchoMuseRuntime.setSdkToken(tok)
                resultCode = if (res.isSuccess) 0 else 1
                resultData = if (res.isSuccess) {
                    "OK: ${EchoMuseRuntime.state.value.sdkTokenFingerprint}"
                } else {
                    "ERROR: ${res.exceptionOrNull()?.message}"
                }
            }
            ACTION_START_PAIRING -> {
                EchoMuseRuntime.openSetupStep(2)
                EchoMuseRuntime.startBlePairing()
                // The Bluetooth stack tells only afterwards, and on this thread, whether the advertising has begun. If it
                // has not, the window is closed again.
                val pending = goAsync()
                Handler(Looper.getMainLooper()).postDelayed({
                    val st = EchoMuseRuntime.state.value
                    pending.setResult(
                        if (st.pairingWindowOpen) 0 else 1,
                        if (st.pairingWindowOpen) "OK: BLE advertising as ${st.bleName}" else "ERROR: ${st.pairingStatusText}",
                        null,
                    )
                    pending.finish()
                }, PAIRING_START_WAIT_MS)
            }
            ACTION_STOP_PAIRING -> {
                EchoMuseRuntime.stopBlePairing()
                resultCode = 0
                resultData = "OK: stopped"
            }
            ACTION_START_CALL -> {
                EchoMuseRuntime.startVoiceCall()
                resultCode = 0
                resultData = "OK: starting call"
            }
            ACTION_HANGUP -> {
                EchoMuseRuntime.hangupCall()
                resultCode = 0
                resultData = "OK: hangup"
            }
            ACTION_TOGGLE_WAKEWORD -> {
                val next = !EchoMuseRuntime.state.value.wakeWordEnabled
                EchoMuseRuntime.setWakeWordEnabled(next)
                resultCode = 0
                resultData = "OK: wakeWordEnabled=$next"
            }
            ACTION_SET_WAKEWORD -> {
                // adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_WAKEWORD [--es engine chibi|heymuse]
                //   [--ez follow true|false] [--es kana キナコ] [--es aliases キラコ,キナゴ] [--es sensitivity low|standard|high]
                val error = setWakeWord(intent)
                val status = EchoMuseRuntime.state.value.wakeWord
                resultCode = if (error == null) 0 else 1
                resultData = if (error != null) {
                    "ERROR: $error"
                } else {
                    "OK: engine=${status.engine.code} phrase=${status.phrase} candidates=${status.target.allCandidates} " +
                        "follow=${status.settings.followMuseName} sensitivity=${status.settings.kanaSensitivity.code} chibiAvailable=${status.chibiAvailable}"
                }
            }
            ACTION_SET_TTS -> {
                // adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_TTS -n jp.nuits.echomuse/.service.AdminCommandReceiver [--ez enabled true|false] [--es voice mio] [--es say こんにちは]
                EchoMuseRuntime.updateLocalTtsSettings {
                    it.copy(
                        enabled = intent.getBooleanExtra("enabled", it.enabled),
                        voice = intent.getStringExtra("voice") ?: it.voice,
                    )
                }
                val said = intent.getStringExtra("say")?.let { EchoMuseRuntime.tryLocalVoice(it) }
                if (said == null) EchoMuseRuntime.refreshTtsModels()
                val status = EchoMuseRuntime.state.value.localTts
                resultCode = if (said == false) 1 else 0
                resultData = (if (said == false) "ERROR: not ready, or in a call:" else "OK:") +
                    " enabled=${status.settings.enabled} voice=${status.voice} voices=${status.voices} models=${status.describe()}"
            }
            ACTION_START_TIMER -> {
                val seconds = intent.getIntExtra("seconds", 180)
                val label = intent.getStringExtra("label") ?: ""
                val res = EchoMuseRuntime.startTimerLocal(seconds, label)
                resultCode = if (res.ok) 0 else 1
                resultData = if (res.ok) "OK: ${res.confirmJa}" else "ERROR: ${res.error}"
            }
            ACTION_NOTIFY_ALERT -> {
                val title = intent.getStringExtra("title") ?: "リマインダー"
                val body = intent.getStringExtra("body") ?: ""
                val chime = intent.getBooleanExtra("chime", true)
                val urgent = intent.getBooleanExtra("urgent", false)
                val alert = EchoMuseRuntime.postAlertNotification(
                    title = title,
                    body = body,
                    chime = chime,
                    urgent = urgent,
                )
                resultCode = if (alert != null) 0 else 1
                resultData = if (alert != null) "OK: ${alert.occurrenceId}" else "ERROR: not initialized"
            }
            ACTION_SET_ALARM -> {
                // adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_ALARM --es time 07:00 --es label 起床 --es repeat weekdays
                val time = ADMIN_TIME_REGEX.matchEntire((intent.getStringExtra("time") ?: "").trim())
                val repeat = AlarmEntry.parseRepeatCode(intent.getStringExtra("repeat") ?: "none")
                if (time == null || repeat == null) {
                    resultCode = 1
                    resultData = "ERROR: time must be HH:MM and repeat none/daily/weekdays/weekends/mon,tue,..."
                } else {
                    val res = EchoMuseRuntime.setAlarmLocal(
                        hour = time.groupValues[1].toInt(),
                        minute = time.groupValues[2].toInt(),
                        label = intent.getStringExtra("label") ?: "",
                        repeatDays = repeat,
                    )
                    resultCode = if (res.ok) 0 else 1
                    resultData = if (res.ok) "OK: ${res.alarm?.id} ${res.confirmJa}" else "ERROR: ${res.error}"
                }
            }
            ACTION_CANCEL_ALARM -> {
                // adb shell am broadcast -a jp.nuits.echomuse.ACTION_CANCEL_ALARM [--es id alm_xxx] [--ez all true]
                val res = EchoMuseRuntime.cancelAlarmLocal(
                    id = intent.getStringExtra("id"),
                    label = intent.getStringExtra("label"),
                    cancelAll = intent.getBooleanExtra("all", false),
                )
                resultCode = if (res.ok) 0 else 1
                resultData = if (res.ok) "OK: ${res.confirmJa}" else "ERROR: ${res.error}"
            }
            ACTION_DISMISS_ALERT -> {
                val count = EchoMuseRuntime.dismissAlert()
                resultCode = 0
                resultData = "OK: dismissed=$count"
            }
            "jp.nuits.echomuse.ACTION_PREVIEW_UI" -> {
                val mode = intent.getStringExtra("mode") ?: "reset"
                EchoMuseRuntime.applyUiPreview(mode)
                resultCode = 0
                resultData = "OK: preview=$mode"
            }
        }
    }

    /** Null when done, else what was wrong with the extras; nothing is changed then. */
    private fun setWakeWord(intent: Intent): String? {
        val engine = intent.getStringExtra("engine")?.let {
            WakeWordEngineType.fromCode(it) ?: return "engine must be chibi or heymuse"
        }
        val kana = intent.getStringExtra("kana")?.trim()
        if (!kana.isNullOrEmpty() && WakeWordKana.readingOf(kana) == null) {
            return "kana must be at least ${WakeWordKana.MIN_KANA_LENGTH} hiragana or katakana"
        }
        val aliases = intent.getStringExtra("aliases")?.let { WakeWordKana.parseAliases(it) }
        aliases?.firstOrNull { WakeWordKana.readingOf(it) == null }?.let { return "alias is not kana: $it" }
        val sensitivity = intent.getStringExtra("sensitivity")?.let {
            KanaSensitivity.fromCode(it) ?: return "sensitivity must be low, standard or high"
        }
        // A reading is given to be used, unless said otherwise.
        val follow = if (intent.hasExtra("follow")) {
            intent.getBooleanExtra("follow", true)
        } else {
            false.takeIf { !kana.isNullOrEmpty() }
        }
        EchoMuseRuntime.updateWakeWordSettings(retryChibi = engine == WakeWordEngineType.CHIBI_KANA) {
            it.copy(
                engine = engine ?: it.engine,
                followMuseName = follow ?: it.followMuseName,
                customKana = kana ?: it.customKana,
                customAliases = aliases ?: it.customAliases,
                kanaSensitivity = sensitivity ?: it.kanaSensitivity,
            )
        }
        return null
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            EchoMuseService.start(context)
            if (StockAlexa.isPresent) return
            try {
                context.startActivity(
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
    }
}

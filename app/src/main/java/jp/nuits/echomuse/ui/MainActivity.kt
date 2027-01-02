package jp.nuits.echomuse.ui

import android.Manifest
import android.annotation.SuppressLint
import jp.nuits.echomuse.R
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import jp.nuits.echomuse.alert.ActiveAlert
import jp.nuits.echomuse.alert.AlarmEntry
import jp.nuits.echomuse.alert.AlertEngine
import jp.nuits.echomuse.alert.AlertFormatters
import jp.nuits.echomuse.alert.AlertKind
import jp.nuits.echomuse.alert.SystemAlertClock
import jp.nuits.echomuse.alert.TimerEntry
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.CommandPermissions
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.MediaAccessService
import jp.nuits.echomuse.service.ReturnToAlexa
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.echomuse.service.allowsStandbyMotion
import jp.nuits.echomuse.wakeword.LocalTimerCommand
import jp.nuits.echomuse.service.showsSuspendedNotice
import jp.nuits.echomuse.tts.TtsModelState
import jp.nuits.echomuse.wakeword.KanaSensitivity
import jp.nuits.echomuse.wakeword.WakeWordEngineType
import jp.nuits.echomuse.wakeword.WakeWordKana
import jp.nuits.echomuse.wakeword.WakeWordStatus
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.wakeword.WakeSensitivity
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

class PerimeterFrameView(context: android.content.Context) : View(context) {
    enum class SignalMode {
        OFF,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        WARNING,
        ERROR,
        ALERT,
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val strokeWidthPx = dp(9f)
    private var mode: SignalMode = SignalMode.OFF
    private var dimFactor: Float = 1f
    private var countdownEnd = 0L
    private val border = Path()
    private val remainingBorder = Path()
    private val measure = PathMeasure()
    private var phaseStartMs = System.currentTimeMillis()

    fun setCountdown(seconds: Int) {
        if (seconds == 0 && countdownEnd == 0L) return
        if (seconds > 0 && countdownEnd != 0L) return
        countdownEnd = if (seconds == 0) 0L else android.os.SystemClock.uptimeMillis() + seconds * 1000L
        invalidate()
    }

    fun setSignal(newMode: SignalMode, nightDim: Boolean) {
        val changed = mode != newMode || dimFactor != (if (nightDim) 0.55f else 1f)
        mode = newMode
        dimFactor = if (nightDim) 0.55f else 1f
        if (changed) {
            phaseStartMs = System.currentTimeMillis()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == SignalMode.OFF) return

        val now = System.currentTimeMillis()
        val t = (now - phaseStartMs) / 1000.0
        val half = strokeWidthPx / 2f
        rect.set(half, half, width - half, height - half)

        val baseColor = when (mode) {
            SignalMode.OFF -> return
            SignalMode.CONNECTING -> 0xFF38BDF8.toInt() // Sky Blue
            SignalMode.LISTENING -> 0xFF00D4FF.toInt() // Bright Cyan
            SignalMode.THINKING -> 0xFFA78BFA.toInt() // Violet
            SignalMode.SPEAKING -> 0xFF34D399.toInt() // Emerald
            SignalMode.WARNING -> 0xFFF59E0B.toInt() // Amber
            SignalMode.ERROR -> 0xFFEF4444.toInt() // Coral Red
            SignalMode.ALERT -> 0xFFF59E0B.toInt() // Pulsing Amber for active timer/reminder
        }

        val pulse = when (mode) {
            SignalMode.CONNECTING -> (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 2 * PI / 1.4))).toFloat()
            SignalMode.SPEAKING -> (0.65 + 0.35 * (0.5 + 0.5 * sin(t * 2 * PI / 0.9))).toFloat()
            SignalMode.ALERT -> (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 2 * PI / 0.75))).toFloat()
            SignalMode.THINKING -> 0.55f
            else -> 0.95f
        }
        val alpha = (255 * pulse * dimFactor).toInt().coerceIn(40, 255)
        strokePaint.strokeWidth = strokeWidthPx
        strokePaint.color = (baseColor and 0x00FFFFFF) or (alpha shl 24)
        if (countdownEnd != 0L && mode == SignalMode.LISTENING) {
            val fraction = ((countdownEnd - android.os.SystemClock.uptimeMillis()) / 5000f).coerceIn(0f, 1f)
            border.rewind()
            border.addRoundRect(rect, dp(10f), dp(10f), Path.Direction.CW)
            measure.setPath(border, true)
            remainingBorder.rewind()
            measure.getSegment(0f, measure.length * fraction, remainingBorder, true)
            strokePaint.color = 0x40FFD38A
            canvas.drawPath(border, strokePaint)
            strokePaint.color = 0xFFFFD38A.toInt()
            canvas.drawPath(remainingBorder, strokePaint)
            if (fraction > 0f) postInvalidateDelayed(33L)
            return
        }
        canvas.drawRoundRect(rect, dp(10f), dp(10f), strokePaint)

        if (mode == SignalMode.THINKING) {
            val cycle = ((t % 1.2) / 1.2).toFloat()
            val pos = if (cycle < 0.5f) cycle * 2f else (1f - cycle) * 2f
            val bandW = width * 0.28f
            val left = pos * (width - bandW)
            sweepPaint.color = (0xFFC4B5FD.toInt() and 0x00FFFFFF) or ((240 * dimFactor).toInt() shl 24)
            canvas.drawRoundRect(left, 0f, left + bandW, strokeWidthPx * 1.15f, dp(4f), dp(4f), sweepPaint)
        }

        if (mode == SignalMode.CONNECTING || mode == SignalMode.THINKING || mode == SignalMode.SPEAKING || mode == SignalMode.ALERT) {
            postInvalidateDelayed(33L)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class StageVisualizerView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase: CallPhase = CallPhase.LISTENING
    private var smoothedLevel = 0.15f

    fun updateState(callPhase: CallPhase, micRms: Int) {
        phase = callPhase
        val norm = (micRms / 1800f).coerceIn(0.08f, 1.0f)
        smoothedLevel = smoothedLevel * 0.55f + norm * 0.45f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val t = System.currentTimeMillis() / 1000.0

        when (phase) {
            CallPhase.LISTENING -> {
                paint.color = Color.WHITE
                val barW = dp(9f)
                val gap = dp(9f)
                val maxH = dp(112f).coerceAtMost(height * 0.78f)
                val minH = dp(22f)
                val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                val totalW = weights.size * barW + (weights.size - 1) * gap
                var x = cx - totalW / 2f
                for (i in weights.indices) {
                    val wave = (0.85 + 0.15 * sin(t * 7.0 + i * 0.9)).toFloat()
                    val h = (minH + (maxH - minH) * smoothedLevel * weights[i] * wave).coerceIn(minH, maxH)
                    canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
                    x += barW + gap
                }
                postInvalidateDelayed(40L)
            }
            CallPhase.THINKING -> {
                val r = dp(12f)
                val gap = dp(34f)
                for (i in -1..1) {
                    val pulse = (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 5.0 - i * 0.85))).toFloat()
                    val alpha = (255 * pulse).toInt().coerceIn(60, 255)
                    paint.color = (0xFFA78BFA.toInt() and 0x00FFFFFF) or (alpha shl 24)
                    val radius = r * (0.8f + 0.3f * pulse)
                    canvas.drawCircle(cx + i * gap, cy, radius, paint)
                }
                postInvalidateDelayed(40L)
            }
            else -> {
                val r = dp(24f)
                val pulse = (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.0))).toFloat()
                paint.color = (0xFF38BDF8.toInt() and 0x00FFFFFF) or ((220 * pulse).toInt() shl 24)
                canvas.drawCircle(cx, cy, r * (0.85f + 0.2f * pulse), paint)
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Pill button that fills left-to-right while it is being held (alarm "hold to stop").
 * The fill is drawn beneath the label so the text stays readable.
 */
class HoldProgressButton(context: android.content.Context) : TextView(context) {
    var cornerRadiusPx: Float = 44f
    var progress: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped != field) {
                field = clamped
                invalidate()
            }
        }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE6FA686D.toInt()
    }
    private val clipPath = Path()
    private val bounds = RectF()

    override fun onDraw(canvas: Canvas) {
        if (progress > 0f) {
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            clipPath.reset()
            clipPath.addRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawRect(0f, 0f, width * progress, height.toFloat(), fillPaint)
            canvas.restore()
        }
        super.onDraw(canvas)
    }
}

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clockJob: Job? = null

    private lateinit var rootFrame: FrameLayout
    private var commandBanner: TextView? = null
    private var shownNoticeId = 0L
    private lateinit var perimeterView: PerimeterFrameView
    private lateinit var dimScrimView: View

    // Mode containers
    private lateinit var standbyContainer: FrameLayout
    private lateinit var suspendedPanel: FrameLayout
    private lateinit var callContainer: FrameLayout
    private lateinit var setupContainer: FrameLayout
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var timerOverlay: FrameLayout
    private lateinit var timerListOverlay: FrameLayout
    private lateinit var alertOverlay: FrameLayout

    // Standby views
    private lateinit var micState: TextView
    private lateinit var talk: TextView
    private lateinit var walk: StandbyMotion
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var pinnedNoticeView: TextView
    private lateinit var standbyTimerChip: LinearLayout
    private lateinit var standbyTimerLabel: TextView
    private lateinit var standbyTimerCountdown: TextView
    private lateinit var standbyNightBtn: TextView
    private lateinit var standbyAlarmBadge: TextView

    // Timers outside the standby screen
    private lateinit var suspendedTimerBtn: TextView
    private lateinit var runningTimersBtn: TextView

    // Running timers, see [renderTimerList]
    private lateinit var timerListTitle: TextView
    private lateinit var timerListScroll: ScrollView
    private lateinit var timerListRows: LinearLayout
    private lateinit var cancelAllTimersBtn: TextView
    private val timerListCountdowns = LinkedHashMap<String, TextView>()
    private var timerListChangedAtMs = 0L

    // Alert / Reminder overlay views
    private lateinit var alertBadgeView: TextView
    private lateinit var alertTitleView: TextView
    private lateinit var alertSubtitleView: TextView
    private lateinit var alertPrimaryBtn: TextView
    private lateinit var alertSnoozeBtn: TextView
    private lateinit var alertTalkBtn: TextView
    private lateinit var alertHintView: TextView
    private lateinit var alertActionsRow: LinearLayout
    private lateinit var alarmActionsRow: LinearLayout
    private lateinit var alarmSnoozeBtn: TextView
    private lateinit var alarmHoldStopBtn: HoldProgressButton
    private var alarmHoldJob: Job? = null
    private var brightnessRampJob: Job? = null
    private var brightnessRampOccurrenceId: String? = null
    private var displayedAlert: ActiveAlert? = null
    private var displayedAlertRenderKey: String? = null
    private var activeDialog: AlertDialog? = null
    private lateinit var standbyPrimaryCard: FrameLayout
    private lateinit var standbyAvatarImage: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    private lateinit var standbyPrimaryTitle: TextView

    private lateinit var callHeaderText: TextView
    private lateinit var callLiveVideoView: TextureView
    private lateinit var callAvatarImage: ImageView
    private lateinit var stageVisualizer: StageVisualizerView
    private lateinit var captionScrollView: ScrollView
    private lateinit var captionTextView: TextView
    private lateinit var jumpLatestBtn: TextView
    private lateinit var bargeInBtn: TextView
    private lateinit var callName: TextView
    private lateinit var callMode: TextView

    // Avatar & live H.264 media state
    private var loadedStillKey: String? = null
    private var loadedStillBitmap: Bitmap? = null
    private lateinit var callAvatarVideo: TextureView
    private var clipPlayer: MediaPlayer? = null
    private var clipTarget: TextureView? = null
    private var playingClip: File? = null
    private var playingAssets: AvatarAssets? = null
    private var resumed = false
    private val returnToAlexa = ReturnToAlexa()
    private var callLiveSurface: Surface? = null
    private var lastLiveVideoW: Int = 0
    private var lastLiveVideoH: Int = 0

    // Setup views
    private lateinit var setupStepHeader: TextView
    private lateinit var setupCloseBtn: TextView
    private lateinit var setupTitle: TextView
    private lateinit var setupStatus: TextView
    private lateinit var setupPrimaryBtn: TextView
    private lateinit var setupSecondaryBtn: TextView
    private lateinit var setupHelpTitle: TextView
    private lateinit var setupHelp: TextView

    // Settings views
    private lateinit var tokenStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var wakeSwitch: android.widget.Switch
    private lateinit var wakeSwitchLabel: TextView
    private lateinit var wakeEngineButtons: Map<WakeWordEngineType, TextView>
    private lateinit var wakeWordStatus: TextView
    private lateinit var wakeFollowBtn: TextView
    private lateinit var sensitivityRow: View
    private lateinit var kanaSensitivityRow: View
    private lateinit var localTtsSwitch: android.widget.Switch
    private lateinit var localTtsRow: View
    private lateinit var localTtsStatus: TextView
    private lateinit var localTtsDownloadBtn: TextView
    private lateinit var showLocalVoices: (List<String>) -> Unit
    private var localVoiceButtons: Map<String, TextView> = emptyMap()
    private lateinit var kanaSensitivityButtons: Map<KanaSensitivity, TextView>
    private lateinit var modeButtons: List<TextView>
    private lateinit var sensitivityButtons: Map<WakeSensitivity, TextView>

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FMT = DateTimeFormatter.ofPattern("M月d日　EEEE", Locale.JAPANESE)
        private val ALARM_NEXT_FMT = DateTimeFormatter.ofPattern("M/d(E) HH:mm", Locale.JAPANESE)
        private const val REQ_PERMISSIONS = 2001
        private const val BANNER_MS = 5_000L

        /** Longer than between the two taps of a double tap. */
        private const val TIMER_LIST_SETTLE_MS = 500L
        private const val ALARM_HOLD_TO_STOP_MS = 1_000L
        private const val ALARM_RAMP_DURATION_MS = 8_000L
        private const val ALARM_RAMP_START_BRIGHTNESS = 0.05f
        private const val ALARM_RAMP_END_BRIGHTNESS = 0.85f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        buildLayout()
        applyImmersiveFullscreen()
        window.decorView.post { applyImmersiveFullscreen() }
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            EchoMuseRuntime.state.collect { st ->
                renderState(st)
            }
        }
        clockJob = uiScope.launch {
            while (isActive) {
                updateClockText()
                updateLiveAlertViews(EchoMuseRuntime.state.value)
                val st = EchoMuseRuntime.state.value
                walk.tick(
                    standbyContainer.isShown &&
                        hasWindowFocus() &&
                        settingsOverlay.visibility != View.VISIBLE &&
                        timerOverlay.visibility != View.VISIBLE &&
                        timerListOverlay.visibility != View.VISIBLE &&
                        alertOverlay.visibility != View.VISIBLE,
                    st.nightDimEnabled,
                )
                if (resumed) {
                    val due = returnToAlexa.isDue(st, SystemClock.elapsedRealtime())
                    // A dialog takes the focus, and the touches that onUserInteraction would tell of.
                    if (!hasWindowFocus()) returnToAlexa.onAttention(EchoMuseRuntime.state.value, SystemClock.elapsedRealtime())
                    else if (due) moveTaskToBack(true)
                }
                delay(1000L)
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ensureScreenUnlockedAndAwake()
        applyImmersiveFullscreen()
    }

    private fun ensureScreenUnlockedAndAwake() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        returnToAlexa.onAttention(EchoMuseRuntime.state.value, SystemClock.elapsedRealtime())
        renderState(EchoMuseRuntime.state.value)
        applyImmersiveFullscreen()
        EchoMuseRuntime.refreshPermissions()
        val permissions = EchoMuseRuntime.commandPermissions
        permissions.openSettings = ::openCommandSettings
        val command = permissions.takeOnReturn() ?: return
        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                command.retry(SystemClock.elapsedRealtime()) { name, params, owner ->
                    EchoMuseRuntime.executeDeviceCommand(name, params, owner)
                }
            }
            showCommandResult(message)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        returnToAlexa.onAttention(EchoMuseRuntime.state.value, SystemClock.elapsedRealtime())
    }

    private fun openCommandSettings(command: CommandPermissions.Pending): Boolean {
        val intent = if (command.brightness) {
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(this, MediaAccessService::class.java).flattenToString(),
            )
        }
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun hideCommandResult() {
        commandBanner?.let { rootFrame.removeView(it) }
        commandBanner = null
    }

    /** Shows a notice once, and not when it is left over from before this screen came up. */
    private fun renderNotice(st: EchoMuseUiState) {
        val notice = st.notice ?: return
        if (notice.id == shownNoticeId) return
        shownNoticeId = notice.id
        if (SystemClock.elapsedRealtime() - notice.postedAtElapsedMs > BANNER_MS) return
        // At the top, clear of the buttons of a call.
        showCommandResult(notice.text, Gravity.TOP)
    }

    private fun showCommandResult(message: String, edge: Int = Gravity.BOTTOM) {
        hideCommandResult()
        // Nothing may distract from the buttons that stop the ringing.
        if (EchoMuseRuntime.state.value.alertSnapshot.hasRingingAlert) return
        val banner = label(message, 23, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 25f)
            setPadding(24, 12, 24, 12)
            maxWidth = 864
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        commandBanner = banner
        val layout = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, edge or Gravity.CENTER_HORIZONTAL)
        layout.topMargin = 24
        layout.bottomMargin = 32
        // Above every screen, but below a reminder card.
        rootFrame.addView(banner, rootFrame.indexOfChild(alertOverlay), layout)
        banner.postDelayed({ if (commandBanner === banner) hideCommandResult() }, BANNER_MS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val active = displayedAlert
            if (active != null) {
                // Ignore auto-repeat so a held key cannot snooze/dismiss the next alert as well.
                if ((event?.repeatCount ?: 0) == 0) {
                    snoozeOrDismissFromQuickAction(active)
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /**
     * Quick actions (volume keys, Back, background tap): a ringing morning ALARM snoozes so a
     * half-asleep press never silences it for good; anything else is dismissed immediately.
     */
    private fun snoozeOrDismissFromQuickAction(active: ActiveAlert) {
        if (active.kind == AlertKind.ALARM && active.ringing) {
            snoozeDisplayedAlert(active)
        } else {
            EchoMuseRuntime.dismissAlert(active.occurrenceId)
        }
    }

    private fun snoozeDisplayedAlert(active: ActiveAlert) {
        cancelAlarmHold(showHint = false)
        val res = EchoMuseRuntime.snoozeAlert(active.occurrenceId, active.snoozeMinutesDefault)
        if (!res.ok && ::alertHintView.isInitialized) {
            alertHintView.setTextColor(0xFFFF949A.toInt())
            alertHintView.text = "スヌーズできませんでした（タイマー上限 ${AlertEngine.MAX_ACTIVE_TIMERS} 件または保存エラー）"
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val activeAlert = displayedAlert
        if (activeAlert != null) {
            snoozeOrDismissFromQuickAction(activeAlert)
            return
        }
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            settingsOverlay.visibility = View.GONE
            return
        }
        if (::timerListOverlay.isInitialized && timerListOverlay.visibility == View.VISIBLE) {
            timerListOverlay.visibility = View.GONE
            return
        }
        if (::timerOverlay.isInitialized && timerOverlay.visibility == View.VISIBLE) {
            timerOverlay.visibility = View.GONE
            return
        }
        val st = EchoMuseRuntime.state.value
        when (st.effectiveStage) {
            ScreenStage.CALL -> {
                EchoMuseRuntime.hangupCall("back_button")
                return
            }
            ScreenStage.SETUP -> {
                if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
                    EchoMuseRuntime.openSetupStep(null)
                    return
                }
            }
            ScreenStage.STANDBY -> {
                // Resident smart-display screen: ignore stray Back gestures so the UI stays visible.
                if (st.besideAlexa) moveTaskToBack(true)
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        EchoMuseRuntime.commandPermissions.openSettings = null
        resumed = false
        super.onPause()
        walk.stop()
        releaseClip()
        cancelAlarmHold(showHint = false)
        stopBrightnessRamp()
    }

    override fun onDestroy() {
        cancelAlarmHold(showHint = false)
        stopBrightnessRamp()
        dismissActiveDialog()
        releaseClip()
        EchoMuseRuntime.attachVideoSurface(null)
        callLiveSurface?.release()
        callLiveSurface = null
        clockJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            return
        }
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        val needed = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        EchoMuseRuntime.refreshPermissions()
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }

        standbyContainer = buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        suspendedPanel = buildSuspendedLayout()
        settingsOverlay = buildSettingsOverlay()
        timerOverlay = buildTimerOverlay()
        timerListOverlay = buildTimerListOverlay()
        alertOverlay = buildAlertOverlay()

        perimeterView = PerimeterFrameView(this)
        dimScrimView = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            isClickable = false
        }

        rootFrame.addView(standbyContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(callContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setupContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(suspendedPanel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(timerOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(timerListOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(alertOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(perimeterView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(dimScrimView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(rootFrame)
        updateClockText()
    }

    private val mint = 0xFF9AF4E3.toInt()
    private val ink = 0xFF072E36.toInt()
    private val amber = 0xFFFFC24B.toInt()

    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.icon(id: Int, size: Int, color: Int = Color.WHITE) {
        val image = getDrawable(id)!!.mutate()
        image.setTint(color)
        image.setBounds(0, 0, size, size)
        compoundDrawablePadding = 10
        setCompoundDrawables(image, null, null, null)
    }

    // Pixel coordinates match the fixed 960 x 480 Echo Show panel.
    private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
        addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun roundButton(id: Int, description: String, action: () -> Unit) = label("", 1).apply {
        background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
        icon(id, 26)
        setPadding(14, 0, 14, 0)
        contentDescription = description
        setOnClickListener { action() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) walk.touch(true)
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            walk.touch(false)
        }
        return handled
    }

    private fun buildSuspendedLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        addView(ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, MATCH_PARENT, MATCH_PARENT)
        addView(View(context).apply { setBackgroundColor(0xB509152D.toInt()) }, MATCH_PARENT, MATCH_PARENT)
        place(label("Echo Muse", 24, true).apply { icon(R.drawable.ic_wave, 34, mint) }, 36, 24, 180, 54)
        place(roundButton(R.drawable.ic_gear, "設定") {
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
            EchoMuseRuntime.refreshTtsModels()
        }, 866, 24, 54, 54)
        suspendedTimerBtn = label("タイマー", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
            icon(R.drawable.ic_timer, 26)
            setPadding(18, 0, 18, 0)
            maxLines = 1
            setOnClickListener { timerOverlay.visibility = View.VISIBLE }
        }
        place(suspendedTimerBtn, 676, 24, 174, 54)
        place(label("Muse は休止中です", 46, true), 0, 91, 960, 66)
        place(label("スマートフォンか PC で公式サイトを開いてください", 30), 0, 170, 960, 54)
        place(label("muse.ai", 88, true).apply { setTextColor(mint) }, 0, 230, 960, 114)
        place(label("同じアカウントでログインしてください。復帰後、自動で再接続します", 24), 0, 383, 960, 48)
    }

    private fun buildStandbyLayout() = FrameLayout(this).apply {
        val lake = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.FIT_XY
            translationX = 55f
        }
        place(lake, -67, -34, 1094, 548)
        val shade = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x000A1536, 0x9E0A1536.toInt(), 0xBB0B1639.toInt()))
            alpha = 0f
        }
        place(shade, 240, 0, 720, 480)
        val panel = FrameLayout(context).apply { clipChildren = false }
        addView(panel, MATCH_PARENT, MATCH_PARENT)
        val brand = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label("Echo Muse", 24, true).apply { icon(R.drawable.ic_wave, 34, mint) })
            micState = label("", 17, true).apply { setPadding(8, 0, 0, 0) }
            addView(micState)
        }
        panel.place(brand, 40, 28, 260, 54)
        standbyNightBtn = roundButton(R.drawable.ic_moon, "夜間モード") { EchoMuseRuntime.toggleNightDim() }
        panel.place(standbyNightBtn, 364, 28, 54, 54)
        val timerBtn = roundButton(R.drawable.ic_timer, "タイマーをセット") {
            walk.stop()
            timerOverlay.visibility = View.VISIBLE
        }
        panel.place(timerBtn, 304, 28, 54, 54)
        val gear = roundButton(R.drawable.ic_gear, "設定") {
            walk.stop()
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
            EchoMuseRuntime.refreshTtsModels()
        }
        panel.place(gear, 424, 28, 54, 54)
        val clock = FrameLayout(context).apply {
            clockTextView = label("", 144).apply {
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                letterSpacing = -0.04f
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            place(clockTextView, 0, 0, 420, 170)
            dateTextView = label("", 26).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                maxLines = 1
                // Leaves room for the alarm badge on the right; shrinks only if a long date would clip.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    setAutoSizeTextTypeUniformWithConfiguration(20, 26, 1, TypedValue.COMPLEX_UNIT_PX)
                }
            }
            place(dateTextView, 9, 157, 250, 42)
            val alarmBadgeHolder = FrameLayout(context)
            standbyAlarmBadge = label("", 20, true).apply {
                setTextColor(0xFFFFD8B5.toInt())
                background = roundedBg(0x26FB923C, 19f, 0x99FB923C.toInt(), 2)
                setPadding(16, 0, 16, 0)
                maxLines = 1
                maxWidth = 176
                ellipsize = TextUtils.TruncateAt.END
                visibility = View.GONE
                contentDescription = "アラーム"
                setOnClickListener { showAlarmListDialog() }
            }
            alarmBadgeHolder.addView(
                standbyAlarmBadge,
                FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL),
            )
            place(alarmBadgeHolder, 256, 159, 176, 38)
            pinnedNoticeView = label("", 17).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
            place(pinnedNoticeView, 9, 200, 426, 56)
            standbyTimerChip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(0xFF3A2600.toInt(), 24f, amber, 2)
                setPadding(18, 0, 18, 0)
                visibility = View.GONE
                setOnClickListener { showTimerList() }
                standbyTimerLabel = label("", 21, true).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    setTextColor(0xFFFFE4A3.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(standbyTimerLabel, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                standbyTimerCountdown = label("", 22, true).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    setTextColor(Color.WHITE)
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    maxLines = 1
                    setPadding(12, 0, 0, 0)
                }
                addView(standbyTimerCountdown, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            }
            place(standbyTimerChip, 6, 204, 426, 48)
        }
        panel.place(clock, 35, 105, 440, 256)
        clock.pivotY = 105f
        clock.pivotX = 172f
        val portrait = FrameLayout(context).apply {
            background = roundedBg(0x17FFFFFF, 224f)
        }
        panel.place(portrait, 496, 16, 448, 448)
        val rim = View(context).apply { background = roundedBg(0x75FFFFFF, 214f) }
        portrait.place(rim, 10, 10, 428, 428)
        standbyPrimaryCard = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    kotlin.math.hypot(event.x - width / 2f, event.y - height / 2f) > width / 2f) return false
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            background = roundedBg(Color.WHITE, 210f)
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
            contentDescription = "Muse と話す"
        }
        portrait.place(standbyPrimaryCard, 14, 14, 420, 420)
        standbyAvatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, 19, 38, 382, 382)
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, 19, 38, 382, 382)
        standbyPrimaryTitle = label("", 23, true).apply {
            setTextColor(ink)
            setPadding(44, 0, 44, 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, MATCH_PARENT, MATCH_PARENT)
        talk = label("", 25, true).apply {
            setTextColor(ink)
            setOnClickListener { standbyPrimaryCard.performClick() }
        }
        panel.place(talk, 40, 372, 438, 74)
        walk = StandbyMotion(panel, lake, shade, portrait, clock, talk, listOf(gear, standbyNightBtn, timerBtn, brand))
    }

    private fun buildCallLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setBackgroundColor(0xFF11172E.toInt())
        callName = label("", 24, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            icon(R.drawable.ic_wave, 34, mint)
        }
        place(callName, 484, 28, 276, 54)
        callMode = label("", 18).apply { setTextColor(0xFFB4C1DF.toInt()); gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        place(callMode, 768, 28, 152, 54)
        val orb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 396f
            setGradientCenter(.65f, .28f)
            colors = intArrayOf(0xFFD3FFF7.toInt(), 0xFF47C9D6.toInt(), 0xFF6158C7.toInt(), 0xFFFFABAF.toInt())
        }
        val callBodyFrame = FrameLayout(context).apply {
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
        }
        place(callBodyFrame, 30, 30, 420, 420)
        callLiveVideoView = TextureView(context).apply {
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    callLiveSurface?.release()
                    val surf = Surface(st)
                    callLiveSurface = surf
                    EchoMuseRuntime.attachVideoSurface(surf)
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    EchoMuseRuntime.attachVideoSurface(null)
                    callLiveSurface?.release()
                    callLiveSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        val videoBackdrop = View(context).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(videoBackdrop, MATCH_PARENT, MATCH_PARENT)
        callBodyFrame.place(callLiveVideoView, 35, 35, 350, 350)
        callAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        callBodyFrame.place(callAvatarImage, 19, 38, 382, 382)
        callAvatarVideo = avatarVideo()
        callBodyFrame.place(callAvatarVideo, 19, 38, 382, 382)
        stageVisualizer = StageVisualizerView(context).apply { background = orb }
        callBodyFrame.addView(stageVisualizer, MATCH_PARENT, MATCH_PARENT)
        callHeaderText = label("", 23, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(mint)
        }
        place(callHeaderText, 484, 88, 436, 58)
        captionScrollView = ScrollView(context).apply {
            setPadding(0, 6, 0, 6)
            isVerticalScrollBarEnabled = true
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_MOVE || ev.action == MotionEvent.ACTION_DOWN) {
                    userScrolledUp = true
                    jumpLatestBtn.visibility = View.VISIBLE
                    scheduleAutoScrollResume()
                }
                false
            }
            captionTextView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setLineSpacing(dp(6).toFloat(), 1.15f)
                setTextColor(0xFFFFFFFF.toInt())
            }
            addView(captionTextView, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        place(captionScrollView, 484, 146, 436, 220)
        jumpLatestBtn = TextView(context).apply {
            text = "↓ 最新へ"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF0B0E14.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = roundedBg(0xFF38BDF8.toInt(), dp(20).toFloat())
            visibility = View.GONE
            setOnClickListener {
                userScrolledUp = false
                visibility = View.GONE
                captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        place(jumpLatestBtn, 755, 308, 160, 54)
        bargeInBtn = label("割り込む", 22, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 32f)
            setOnClickListener {
                if (EchoMuseRuntime.state.value.callPhase == CallPhase.SPEAKING) EchoMuseRuntime.bargeInCall()
            }
        }
        place(bargeInBtn, 484, 382, 190, 64)
        val hangup = label("終了", 23, true).apply {
            background = roundedBg(0xFFFA686D.toInt(), 32f)
            setTextColor(0xFF240D14.toInt())
            icon(R.drawable.ic_phone, 26, 0xFF240D14.toInt())
            setPadding(33, 0, 33, 0)
            setOnClickListener { EchoMuseRuntime.hangupCall() }
        }
        place(hangup, 766, 382, 154, 64)
    }

    private fun buildSetupLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setupStepHeader = label("", 30, true).apply { gravity = Gravity.CENTER_VERTICAL }
        place(setupStepHeader, 40, 28, 750, 54)
        setupCloseBtn = roundButton(R.drawable.ic_close, "待機へ戻る") { EchoMuseRuntime.openSetupStep(null) }
        place(setupCloseBtn, 866, 28, 54, 54)
        setupTitle = label("", 26, true)
        place(setupTitle, 40, 94, 880, 44)
        setupStatus = label("", 20).apply { setTextColor(mint) }
        place(setupStatus, 40, 140, 880, 74)
        setupHelpTitle = label("", 20, true)
        place(setupHelpTitle, 40, 218, 880, 36)
        setupHelp = label("", 19).apply {
            setTextColor(0xFFD4DAEF.toInt())
            setLineSpacing(6f, 1f)
        }
        place(setupHelp, 40, 256, 880, 108)
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER }
        setupSecondaryBtn = label("", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 30f, 0x2BFFFFFF, 1)
            setPadding(26, 0, 26, 0)
        }
        actions.addView(setupSecondaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 60).apply { marginEnd = 16 })
        setupPrimaryBtn = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(30, 0, 30, 0)
        }
        actions.addView(setupPrimaryBtn, WRAP_CONTENT, 60)
        place(actions, 40, 380, 880, 60)
    }

    /** Presets start at a tap. Large and solid, to be read and hit from across the kitchen. */
    private fun buildTimerOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF0A0F1F.toInt())
        visibility = View.GONE
        isClickable = true
        place(label("タイマー", 36, true).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, 28, 16, 200, 72)
        place(label("", 1).apply {
            background = solidButton(0xFF243356.toInt(), 0xFF7B93C9.toInt())
            icon(R.drawable.ic_close, 40)
            setPadding(30, 0, 30, 0)
            contentDescription = "閉じる"
            setOnClickListener { overlay.visibility = View.GONE }
        }, 832, 16, 100, 72)
        runningTimersBtn = label("", 28, true).apply {
            setTextColor(0xFF1F1300.toInt())
            background = solidButton(amber, Color.WHITE)
            maxLines = 1
            visibility = View.GONE
            setOnClickListener { showTimerList() }
        }
        place(runningTimersBtn, 384, 16, 432, 72)

        fun start(minutes: Int) {
            overlay.visibility = View.GONE
            EchoMuseRuntime.runLocalTimerCommand(LocalTimerCommand.Start(minutes * 60))
        }
        QuickTimer.PRESETS.forEachIndexed { i, minutes ->
            place(label("${minutes}分", 58, true).apply {
                setTextColor(0xFF04161B.toInt())
                background = solidButton(mint, Color.WHITE, 3)
                contentDescription = "${minutes}分のタイマーを開始"
                setOnClickListener { start(minutes) }
            }, 28 + i * 184, 104, 168, 152)
        }

        place(label("時間を指定", 28, true).apply {
            setTextColor(0xFFF1F5F9.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }, 28, 268, 400, 44)
        var custom = QuickTimer.INITIAL_CUSTOM
        // Square corners and no fill of a button: it shows the value and is not to be tapped.
        val value = label("${custom}分", 54, true).apply {
            background = roundedBg(Color.BLACK, 8f, 0xFFF1F5F9.toInt(), 2)
        }
        place(value, 268, 320, 200, 136)
        for ((x, by) in listOf(28 to -5, 148 to -1, 480 to 1, 600 to 5)) {
            place(label(if (by < 0) "−${-by}" else "+$by", 46, true).apply {
                background = solidButton(0xFF243356.toInt(), 0xFF7B93C9.toInt())
                contentDescription = if (by < 0) "${-by}分減らす" else "${by}分増やす"
                setOnClickListener {
                    custom = QuickTimer.adjust(custom, by)
                    value.text = "${custom}分"
                }
            }, x, 320, 108, 136)
        }
        place(label("開始", 50, true).apply {
            setTextColor(0xFF1F1300.toInt())
            background = solidButton(amber, Color.WHITE, 3)
            contentDescription = "指定した時間のタイマーを開始"
            setOnClickListener { start(custom) }
        }, 724, 320, 208, 136)
    }

    /** Every running timer with a button of its own. Part of the screen, so that it follows the timers while open. */
    private fun buildTimerListOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF0A0F1F.toInt())
        visibility = View.GONE
        isClickable = true
        timerListTitle = label("", 36, true).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        place(timerListTitle, 28, 12, 904, 68)
        timerListRows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // Three rows fit. Wider than they are, which leaves the scroll bar beside the buttons.
        timerListScroll = ScrollView(context).apply {
            setPadding(0, 0, 20, 0)
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
            isScrollbarFadingEnabled = false
            addView(timerListRows)
        }
        place(timerListScroll, 28, 88, 924, 282)
        // Away from the rows' own buttons on the right.
        cancelAllTimersBtn = label("すべてキャンセル", 32, true).apply {
            setTextColor(0xFF1F1300.toInt())
            background = solidButton(amber, Color.WHITE)
            setOnClickListener {
                if (timerListSettled()) EchoMuseRuntime.cancelTimerLocal(cancelAll = true)
            }
        }
        place(cancelAllTimersBtn, 28, 384, 444, 80)
        place(label("閉じる", 32, true).apply {
            background = solidButton(0xFF243356.toInt(), 0xFF7B93C9.toInt())
            setOnClickListener { overlay.visibility = View.GONE }
        }, 488, 384, 444, 80)
    }

    private fun showTimerList() {
        val timers = EchoMuseRuntime.state.value.alertSnapshot.timers
        if (timers.isEmpty()) return
        timerListOverlay.visibility = View.VISIBLE
        timerListScroll.scrollTo(0, 0)
        renderTimerList(timers)
    }

    /** False right after the rows moved: a second tap would cancel the timer that took the place of the first. */
    private fun timerListSettled() = SystemClock.elapsedRealtime() - timerListChangedAtMs >= TIMER_LIST_SETTLE_MS

    /** Closes the list with the last timer. The rows are replaced only when other timers run, not every second. */
    private fun renderTimerList(timers: List<TimerEntry>) {
        if (timers.isEmpty()) {
            timerListOverlay.visibility = View.GONE
            return
        }
        if (timerListCountdowns.keys.toList() != timers.map { it.id }) {
            timerListChangedAtMs = SystemClock.elapsedRealtime()
            timerListCountdowns.clear()
            timerListRows.removeAllViews()
            timers.forEachIndexed { i, timer ->
                timerListRows.addView(
                    timerRow(timer),
                    LinearLayout.LayoutParams(MATCH_PARENT, 86).apply { if (i > 0) topMargin = 12 },
                )
            }
            timerListTitle.text = if (timers.size == 1) "動いているタイマー" else "動いているタイマー（${timers.size}件）"
            cancelAllTimersBtn.visibility = if (timers.size > 1) View.VISIBLE else View.GONE
        }
        val nowElapsed = SystemAlertClock.elapsedMs()
        for (timer in timers) {
            val text = "残り ${AlertFormatters.formatCountdown(timer.remainingMs(nowElapsed))}"
            timerListCountdowns[timer.id]?.let { if (it.text.toString() != text) it.text = text }
        }
    }

    private fun timerRow(timer: TimerEntry) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg(0xFF18223F.toInt(), 20f, 0xFF7B93C9.toInt(), 2)
        setPadding(24, 0, 10, 0)
        addView(label(timer.listLabel, 32, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        val countdown = label("", 34, true).apply {
            setTextColor(amber)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        timerListCountdowns[timer.id] = countdown
        addView(countdown, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginStart = 16 })
        addView(label("キャンセル", 30, true).apply {
            background = solidButton(0xFFB4232C.toInt(), Color.WHITE)
            contentDescription = "${timer.listLabel}をキャンセル"
            setOnClickListener {
                if (timerListSettled()) EchoMuseRuntime.cancelTimerLocal(id = timer.id)
            }
        }, LinearLayout.LayoutParams(204, 68).apply { marginStart = 20 })
    }

    private fun buildSettingsOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        place(label("設定", 30, true), 40, 28, 62, 54)
        place(roundButton(R.drawable.ic_close, "閉じる") { overlay.visibility = View.GONE }, 866, 28, 54, 54)
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // Wider than the rows, which leaves the scroll bar beside the buttons.
        place(ScrollView(context).apply {
            setPadding(0, 0, 16, 0)
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
            addView(rows)
        }, 40, 82, 896, 398)
        fun row(title: String, divided: Boolean = true): LinearLayout {
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(title, 22).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, 70, 1f))
            // The divider belongs to the row, so that it goes when the row is hidden.
            if (divided) {
                line.background = android.graphics.drawable.LayerDrawable(
                    arrayOf(android.graphics.drawable.ColorDrawable(0x21FFFFFF)),
                ).apply {
                    setLayerGravity(0, Gravity.TOP)
                    setLayerHeight(0, 1)
                }
            }
            rows.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, 74))
            return line
        }
        fun LinearLayout.option(name: String, action: () -> Unit): TextView {
            val button = label(name, 19, true).apply {
                setPadding(24, 0, 24, 0)
                background = roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, 48).apply { marginStart = 14 })
            return button
        }
        val modes = row("通話モード", divided = false)
        modeButtons = listOf("音声", "映像").mapIndexed { index, name ->
            modes.option(name) {
                if (EchoMuseRuntime.state.value.videoCallEnabled != (index == 1)) EchoMuseRuntime.toggleVideoCallMode()
            }
        }
        wakeSwitch = android.widget.Switch(context).apply {
            contentDescription = "ウェイクワードの音声待受"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setWakeWordEnabled(isChecked) }
        }
        row("声で呼び出す").let {
            wakeSwitchLabel = it.getChildAt(0) as TextView
            it.addView(wakeSwitch, 80, 60)
        }
        val engines = row("ウェイクワード")
        wakeEngineButtons = mapOf(
            WakeWordEngineType.CHIBI_KANA to "カスタム日本語（自動追従）",
            WakeWordEngineType.HEY_MUSE to WakeWordStatus.HEY_MUSE_PHRASE,
        ).mapValues { (engine, name) -> engines.option(name) { EchoMuseRuntime.setWakeWordEngine(engine) } }
        val reading = row("")
        wakeWordStatus = (reading.getChildAt(0) as TextView).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
            setTextColor(0xFFB4C1DF.toInt())
            maxLines = 2
        }
        wakeFollowBtn = reading.option("自動追従に戻す") {
            EchoMuseRuntime.updateWakeWordSettings { it.copy(followMuseName = true) }
        }
        reading.option("読みを編集") { showWakeReadingDialog() }
        val sensitivity = row("Hey Muse の感度")
        sensitivityRow = sensitivity
        sensitivityButtons = mapOf(WakeSensitivity.LOW to "低", WakeSensitivity.DEFAULT to "標準",
            WakeSensitivity.HIGH to "高").mapValues { (level, name) ->
            sensitivity.option(name) { EchoMuseRuntime.setWakeSensitivity(level) }
        }
        // The options of the two engines differ, so each has a row of its own and only one of them shows.
        val kanaSensitivity = row("日本語ウェイクワードの感度")
        kanaSensitivityRow = kanaSensitivity
        kanaSensitivityButtons = mapOf(KanaSensitivity.LOW to "低", KanaSensitivity.STANDARD to "標準",
            KanaSensitivity.HIGH to "高").mapValues { (level, name) ->
            kanaSensitivity.option(name) {
                EchoMuseRuntime.updateWakeWordSettings { it.copy(kanaSensitivity = level) }
            }
        }
        localTtsSwitch = android.widget.Switch(context).apply {
            contentDescription = "Muse の声を本体の声に替える"
            thumbTintList = wakeSwitch.thumbTintList
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.updateLocalTtsSettings { it.copy(enabled = isChecked) } }
        }
        row("Muse の声を本体の声に替える（音声通話）").addView(localTtsSwitch, 80, 60)
        val voices = row("")
        localTtsRow = voices
        localTtsStatus = (voices.getChildAt(0) as TextView).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
            setTextColor(0xFFB4C1DF.toInt())
            maxLines = 3
        }
        localTtsDownloadBtn = voices.option("ダウンロード（約10MB）") { EchoMuseRuntime.downloadTtsModels() }
        // The voices are those of the model in place, so their buttons come and go with it.
        showLocalVoices = { names ->
            localVoiceButtons.values.forEach(voices::removeView)
            localVoiceButtons = names.associateWith { name ->
                voices.option(name) { EchoMuseRuntime.updateLocalTtsSettings { it.copy(voice = name) } }
            }
        }
        val pairing = row("Bluetooth ペアリング")
        pairStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        pairing.addView(pairStatus)
        pairing.option("再ペアリング") {
            overlay.visibility = View.GONE
            EchoMuseRuntime.openSetupStep(2)
        }
        val token = row("SDKトークン")
        tokenStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        token.addView(tokenStatus)
        token.option("変更") {
            overlay.visibility = View.GONE
            showTokenInputDialog()
        }
    }

    private fun buildAlertOverlay() = FrameLayout(this).apply {
        visibility = View.GONE
        isClickable = true
        setBackgroundColor(0xF20D1428.toInt())
        setOnClickListener {
            val active = displayedAlert ?: return@setOnClickListener
            when {
                // Tapping anywhere on a ringing morning alarm snoozes; stopping needs the hold button.
                active.kind == AlertKind.ALARM && active.ringing -> snoozeDisplayedAlert(active)
                active.ringing || active.kind == AlertKind.TIMER || active.kind == AlertKind.ALARM ->
                    EchoMuseRuntime.dismissAlert(active.occurrenceId)
            }
        }

        alertBadgeView = label("", 22, true).apply {
            setPadding(26, 10, 26, 10)
            background = roundedBg(0x33F59E0B, 26f, 0xCCF59E0B.toInt(), 2)
            setTextColor(0xFFFFE4A3.toInt())
        }
        place(alertBadgeView, 280, 30, 400, 52)

        alertTitleView = label("", 54, true).apply {
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        place(alertTitleView, 56, 94, 848, 146)

        alertSubtitleView = label("", 26, false).apply {
            setTextColor(0xFFCBD5E1.toInt())
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        place(alertSubtitleView, 56, 244, 848, 92)

        val actions = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        alertActionsRow = actions
        alertPrimaryBtn = label("停止", 26, true).apply {
            setTextColor(0xFF240D14.toInt())
            background = roundedBg(0xFFFA686D.toInt(), 36f)
            setPadding(42, 0, 42, 0)
            setOnClickListener {
                val active = displayedAlert ?: return@setOnClickListener
                EchoMuseRuntime.dismissAlert(active.occurrenceId)
            }
        }
        actions.addView(alertPrimaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 72))

        alertSnoozeBtn = label("+1分", 23, true).apply {
            setTextColor(Color.WHITE)
            background = roundedBg(0x22FFFFFF, 36f, 0x55FFFFFF, 2)
            setPadding(32, 0, 32, 0)
            setOnClickListener {
                val active = displayedAlert ?: return@setOnClickListener
                snoozeDisplayedAlert(active)
            }
        }
        actions.addView(alertSnoozeBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 72).apply { marginStart = 18 })

        alertTalkBtn = label("Muse に話す", 23, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 36f)
            setPadding(30, 0, 30, 0)
            visibility = View.GONE
            setOnClickListener {
                val active = displayedAlert ?: return@setOnClickListener
                EchoMuseRuntime.dismissAlert(active.occurrenceId)
                EchoMuseRuntime.startVoiceCall()
            }
        }
        actions.addView(alertTalkBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 72).apply { marginStart = 18 })
        place(actions, 40, 344, 880, 76)

        // Morning alarm actions: wide one-tap snooze on the left, deliberate 1 s hold-to-stop on the right.
        alarmActionsRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        alarmSnoozeBtn = label("スヌーズ（9分）", 32, true).apply {
            setTextColor(0xFF3B1D06.toInt())
            background = roundedBg(0xFFFDBA74.toInt(), 44f)
            setOnClickListener {
                val active = displayedAlert ?: return@setOnClickListener
                snoozeDisplayedAlert(active)
            }
        }
        alarmActionsRow.addView(alarmSnoozeBtn, LinearLayout.LayoutParams(420, 88))
        alarmHoldStopBtn = HoldProgressButton(context).apply {
            text = "長押しで停止"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            cornerRadiusPx = 44f
            background = roundedBg(0x33FA686D, 44f, 0xCCFA686D.toInt(), 2)
            contentDescription = "1秒間長押しでアラームを停止"
        }
        bindAlarmHoldToStop(alarmHoldStopBtn)
        alarmActionsRow.addView(alarmHoldStopBtn, LinearLayout.LayoutParams(260, 88).apply { marginStart = 28 })
        place(alarmActionsRow, 40, 336, 880, 92)

        alertHintView = label("", 18).apply {
            setTextColor(0xFF94A3B8.toInt())
        }
        place(alertHintView, 40, 430, 880, 32)
    }

    private fun showManagedDialog(dialog: AlertDialog) {
        dismissActiveDialog()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
            }
        }
        dialog.show()
    }

    private fun dismissActiveDialog() {
        val dlg = activeDialog
        activeDialog = null
        try {
            if (dlg != null && dlg.isShowing) {
                dlg.dismiss()
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindAlarmHoldToStop(btn: HoldProgressButton) {
        btn.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> startAlarmHold()
                MotionEvent.ACTION_MOVE -> {
                    if (ev.x < 0f || ev.y < 0f || ev.x > v.width || ev.y > v.height) {
                        cancelAlarmHold(showHint = true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelAlarmHold(showHint = true)
            }
            // Consume everything so the overlay's tap-to-snooze never sees touches on this button.
            true
        }
    }

    private fun startAlarmHold() {
        val target = displayedAlert ?: return
        if (target.kind != AlertKind.ALARM || !target.ringing) return
        alarmHoldJob?.cancel()
        alarmHoldStopBtn.progress = 0f
        alertHintView.setTextColor(0xFF94A3B8.toInt())
        alertHintView.text = "そのまま押し続けると停止します…"
        val targetId = target.occurrenceId
        alarmHoldJob = uiScope.launch {
            val startedAt = SystemClock.uptimeMillis()
            while (isActive) {
                val p = (SystemClock.uptimeMillis() - startedAt).toFloat() / ALARM_HOLD_TO_STOP_MS
                if (p >= 1f) break
                alarmHoldStopBtn.progress = p
                delay(16L)
            }
            if (!isActive) return@launch
            alarmHoldStopBtn.progress = 1f
            alarmHoldJob = null
            // Bound to the occurrence the hold started on (M6): never stops a newer alert.
            if (displayedAlert?.occurrenceId == targetId) {
                EchoMuseRuntime.dismissAlert(targetId)
            }
        }
    }

    /** Cancels an in-progress hold. No-op once the hold completed or if none is running. */
    private fun cancelAlarmHold(showHint: Boolean) {
        val job = alarmHoldJob ?: return
        alarmHoldJob = null
        job.cancel()
        if (::alarmHoldStopBtn.isInitialized) alarmHoldStopBtn.progress = 0f
        if (showHint && ::alertHintView.isInitialized) {
            alertHintView.setTextColor(0xFFFFE4A3.toInt())
            alertHintView.text = "1秒間長押しすると停止します"
        }
    }

    /**
     * With night-dim on, a ringing alarm raises screen brightness gradually ("sunrise") instead of
     * jumping to full brightness. Idempotent per occurrence.
     */
    private fun startBrightnessRamp(occurrenceId: String) {
        if (brightnessRampOccurrenceId == occurrenceId) return
        brightnessRampJob?.cancel()
        brightnessRampOccurrenceId = occurrenceId
        brightnessRampJob = uiScope.launch {
            val startedAt = SystemClock.uptimeMillis()
            while (isActive) {
                val t = ((SystemClock.uptimeMillis() - startedAt).toFloat() / ALARM_RAMP_DURATION_MS).coerceIn(0f, 1f)
                val lp = window.attributes
                lp.screenBrightness = ALARM_RAMP_START_BRIGHTNESS + (ALARM_RAMP_END_BRIGHTNESS - ALARM_RAMP_START_BRIGHTNESS) * t
                window.attributes = lp
                if (t >= 1f) break
                delay(100L)
            }
        }
    }

    private fun stopBrightnessRamp() {
        brightnessRampJob?.cancel()
        brightnessRampJob = null
        if (brightnessRampOccurrenceId != null) {
            brightnessRampOccurrenceId = null
            // Force renderState to re-apply the normal / night-dim brightness.
            lastAppliedDimBrightness = null
        }
    }

    private fun describeAlarm(a: AlarmEntry): String {
        val name = if (a.label.isNotEmpty()) "　${a.label}" else ""
        val next = if (a.enabled) {
            "\n　次回 " + ALARM_NEXT_FMT.format(Instant.ofEpochMilli(a.nextTriggerEpochMs).atZone(SystemAlertClock.zoneId()))
        } else {
            "\n　（無効）"
        }
        return "${a.timeText}$name（${a.repeatSummaryJa()}）$next"
    }

    private fun showAlarmListDialog() {
        val alarms = EchoMuseRuntime.state.value.alertSnapshot.alarms
        if (alarms.isEmpty()) return
        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (alarms.size == 1) "アラーム" else "アラーム（${alarms.size}件）")
            .setNegativeButton("閉じる", null)
        if (alarms.size == 1) {
            val a = alarms.first()
            builder.setMessage(describeAlarm(a))
            builder.setPositiveButton("解除する") { _, _ ->
                EchoMuseRuntime.cancelAlarmLocal(id = a.id)
            }
        } else {
            builder.setItems(alarms.map { describeAlarm(it) }.toTypedArray()) { _, which ->
                alarms.getOrNull(which)?.let { showConfirmCancelAlarmDialog(it) }
            }
            builder.setPositiveButton("すべて解除") { _, _ ->
                showConfirmCancelAllAlarmsDialog(alarms.size)
            }
        }
        showManagedDialog(builder.create())
    }

    private fun showConfirmCancelAlarmDialog(a: AlarmEntry) {
        val name = if (a.label.isNotEmpty()) " ${a.label}" else ""
        val extra = if (a.isRepeating) "\n以降の繰り返しも鳴らなくなります。" else ""
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("アラームを解除")
            .setMessage("${a.timeText}$name（${a.repeatSummaryJa()}）を解除しますか？$extra")
            .setPositiveButton("解除する") { _, _ -> EchoMuseRuntime.cancelAlarmLocal(id = a.id) }
            .setNegativeButton("戻る") { _, _ -> showAlarmListDialog() }
            .create()
        showManagedDialog(dialog)
    }

    private fun showConfirmCancelAllAlarmsDialog(count: Int) {
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("すべてのアラームを解除")
            .setMessage("セット中のアラーム${count}件をすべて解除しますか？")
            .setPositiveButton("すべて解除") { _, _ -> EchoMuseRuntime.cancelAlarmLocal(cancelAll = true) }
            .setNegativeButton("戻る") { _, _ -> showAlarmListDialog() }
            .create()
        showManagedDialog(dialog)
    }

    private fun showTokenInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(this).apply {
            text = "0 / 48 文字（先頭 mgst_）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "mgst_..."
            setText("mgst_")
            setSelection(text.length)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString()?.trim() ?: ""
                    val ok = GadgetStateStore.isValidSdkToken(str)
                    counterText.text = if (ok) "${str.length} / 48 文字 ✓ 有効な形式" else "${str.length} / 48 文字"
                    counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
                }
            })
        }
        container.addView(counterText)
        container.addView(input)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Muse Gadget SDKトークンを入力")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val res = EchoMuseRuntime.setSdkToken(input.text.toString())
                if (res.isFailure) {
                    val errDlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("トークン形式エラー")
                        .setMessage(res.exceptionOrNull()?.message ?: "無効なトークンです")
                        .setPositiveButton("再入力") { _, _ -> showTokenInputDialog() }
                        .setNegativeButton("キャンセル", null)
                        .create()
                    showManagedDialog(errDlg)
                }
            }
            .setNegativeButton("キャンセル", null)
            .create()
        showManagedDialog(dialog)
    }

    /** For a name without a kana reading, or one that is misheard. LineageOS has no Japanese keyboard: romaji will do. */
    private fun showWakeReadingDialog() {
        val settings = EchoMuseRuntime.state.value.wakeWord.settings
        fun aliasesOf(text: String): List<Pair<String, String?>> =
            WakeWordKana.parseAliases(text).map { it to WakeWordKana.fromRomaji(it) }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(2))
        }
        val preview = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }
        fun field(hintText: String, value: String) = EditText(this).apply {
            hint = hintText
            setText(value)
            setSelection(text.length)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
        }
        val kanaInput = field("読み（かな・ローマ字） 例: kinako", settings.customKana)
        val aliasInput = field("聞き間違いの候補（カンマ区切り・省略可） 例: kirako", settings.customAliases.joinToString(","))

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ウェイクワードの読み")
            .setView(container.apply {
                addView(preview)
                addView(kanaInput)
                addView(aliasInput)
            })
            .setPositiveButton("保存") { _, _ ->
                val typed = kanaInput.text.toString().trim()
                val aliases = aliasesOf(aliasInput.text.toString()).mapNotNull { it.second }
                EchoMuseRuntime.updateWakeWordSettings(retryChibi = true) {
                    if (typed.isEmpty()) {
                        it.copy(customKana = "", customAliases = aliases, followMuseName = true)
                    } else {
                        // Kana is shown as typed; romaji as the katakana it stands for.
                        val kana = typed.takeIf { t -> WakeWordKana.readingOf(t) != null }
                            ?: WakeWordKana.fromRomaji(typed).orEmpty()
                        it.copy(
                            engine = WakeWordEngineType.CHIBI_KANA,
                            customKana = kana,
                            customAliases = aliases,
                            followMuseName = false,
                        )
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .create()

        fun refresh() {
            val typed = kanaInput.text.toString().trim()
            val kana = WakeWordKana.fromRomaji(typed)
            val aliases = aliasesOf(aliasInput.text.toString())
            val badAlias = aliases.firstOrNull { it.second == null }?.first
            val problem = when {
                typed.isNotEmpty() && kana == null -> "読みはかなかローマ字で2文字以上にしてください"
                badAlias != null -> "候補「$badAlias」を読めません"
                else -> null
            }
            preview.text = problem ?: buildString {
                append(if (typed.isEmpty()) "読みが空欄なら Muse の名前に自動追従します" else "聞き取る読み: $kana")
                if (aliases.isNotEmpty()) append(" ／ 候補: ${aliases.joinToString("、") { it.second.orEmpty() }}")
            }
            preview.setTextColor(if (problem == null) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = problem == null
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        }
        kanaInput.addTextChangedListener(watcher)
        aliasInput.addTextChangedListener(watcher)
        showManagedDialog(dialog)
        refresh()
    }

    private fun updateClockText() {
        if (!::clockTextView.isInitialized) return
        val now = LocalDateTime.now()
        val timeText = TIME_FMT.format(now)
        val dateText = DATE_FMT.format(now)
        if (clockTextView.text.toString() != timeText) {
            clockTextView.text = timeText
        }
        if (dateTextView.text.toString() != dateText) {
            dateTextView.text = dateText
        }
    }

    private fun scheduleAutoScrollResume() {
        lastAutoScrollResetJob?.cancel()
        lastAutoScrollResetJob = uiScope.launch {
            delay(4000L)
            userScrolledUp = false
            jumpLatestBtn.visibility = View.GONE
            captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private var lastAppliedDimBrightness: Boolean? = null
    private var lastRenderedStage: ScreenStage? = null

    private fun renderState(st: EchoMuseUiState) {
        val stage = st.effectiveStage
        if (stage != lastRenderedStage) {
            lastRenderedStage = stage
            applyImmersiveFullscreen()
            if (stage == ScreenStage.CALL) {
                // Always dismiss settings overlay when a call starts so the Hang-up button is never covered.
                settingsOverlay.visibility = View.GONE
                timerOverlay.visibility = View.GONE
                timerListOverlay.visibility = View.GONE
                userScrolledUp = false
                jumpLatestBtn.visibility = View.GONE
                lastLiveVideoW = 0
                lastLiveVideoH = 0
            }
        }
        val primaryAlert = st.alertSnapshot.primaryAlert
        val applyLowBrightness = st.nightDimEnabled &&
            stage != ScreenStage.CALL &&
            (primaryAlert == null || primaryAlert.timedOut)
        dimScrimView.visibility = if (applyLowBrightness) View.VISIBLE else View.GONE
        val rampAlarm = primaryAlert?.takeIf {
            st.nightDimEnabled && it.kind == AlertKind.ALARM && it.ringing
        }
        if (rampAlarm != null) {
            // Sunrise ramp owns window brightness while a night-time alarm rings.
            if (resumed) startBrightnessRamp(rampAlarm.occurrenceId)
            lastAppliedDimBrightness = null
        } else {
            stopBrightnessRamp()
            if (lastAppliedDimBrightness != applyLowBrightness) {
                lastAppliedDimBrightness = applyLowBrightness
                val lp = window.attributes
                lp.screenBrightness = if (applyLowBrightness) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }

        // Perimeter frame signal
        val sig = when {
            primaryAlert != null && primaryAlert.ringing ->
                PerimeterFrameView.SignalMode.ALERT
            st.callPhase == CallPhase.CONNECTING || st.callPhase == CallPhase.WAKING_VM ->
                PerimeterFrameView.SignalMode.CONNECTING
            st.callPhase == CallPhase.LISTENING || st.wakeFollowUpActive -> PerimeterFrameView.SignalMode.LISTENING
            st.callPhase == CallPhase.THINKING -> PerimeterFrameView.SignalMode.THINKING
            st.callPhase == CallPhase.SPEAKING -> PerimeterFrameView.SignalMode.SPEAKING
            st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> PerimeterFrameView.SignalMode.ERROR
            st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> PerimeterFrameView.SignalMode.WARNING
            else -> PerimeterFrameView.SignalMode.OFF
        }
        perimeterView.setSignal(sig, applyLowBrightness)
        perimeterView.setCountdown(if (sig == PerimeterFrameView.SignalMode.LISTENING) st.hangupSeconds else 0)

        val showSuspended = st.showsSuspendedNotice
        suspendedPanel.visibility = if (showSuspended) View.VISIBLE else View.GONE
        standbyContainer.visibility = if (stage == ScreenStage.STANDBY && !showSuspended) View.VISIBLE else View.GONE
        callContainer.visibility = if (stage == ScreenStage.CALL) View.VISIBLE else View.GONE
        setupContainer.visibility = if (stage == ScreenStage.SETUP) View.VISIBLE else View.GONE

        if (!st.allowsStandbyMotion) walk.stop()
        // The live H.264 decoder and local avatar clips share the hardware decoder.
        if (stage == ScreenStage.SETUP || (stage == ScreenStage.CALL && st.videoCallEnabled)) releaseClip()
        ensureStillBitmapLoaded(st.avatarAssets)

        when (stage) {
            ScreenStage.STANDBY -> if (!showSuspended) renderStandby(st) else releaseClip()
            ScreenStage.CALL -> renderCall(st)
            ScreenStage.SETUP -> renderSetup(st)
        }
        renderAlertOverlay(primaryAlert, st)
        updateLiveAlertViews(st)
        renderNotice(st)
        if (settingsOverlay.visibility == View.VISIBLE) renderSettings(st)
    }

    private fun renderAlertOverlay(alert: ActiveAlert?, st: EchoMuseUiState) {
        if (!::alertOverlay.isInitialized) return
        if (alert == null) {
            cancelAlarmHold(showHint = false)
            alertOverlay.visibility = View.GONE
            displayedAlert = null
            displayedAlertRenderKey = null
            return
        }
        dismissActiveDialog()
        if (alert.ringing) hideCommandResult()
        if (alertOverlay.visibility != View.VISIBLE) {
            settingsOverlay.visibility = View.GONE
            timerOverlay.visibility = View.GONE
            timerListOverlay.visibility = View.GONE
            alertOverlay.visibility = View.VISIBLE
        }
        displayedAlert = alert
        // What to say to stop it, while the device listens.
        val stopPhrase = st.wakeWord.phrase.takeIf { st.wakeWordEnabled && !st.hardwareMicMuted }
        val renderKey = "${alert.occurrenceId}:${alert.ringing}:${alert.timedOut}:$stopPhrase"
        if (displayedAlertRenderKey == renderKey) return
        displayedAlertRenderKey = renderKey
        cancelAlarmHold(showHint = false)
        alarmHoldStopBtn.progress = 0f

        alertHintView.setTextColor(0xFF94A3B8.toInt())
        val showAlarmActions = alert.kind == AlertKind.ALARM && alert.ringing
        alarmActionsRow.visibility = if (showAlarmActions) View.VISIBLE else View.GONE
        alertActionsRow.visibility = if (showAlarmActions) View.GONE else View.VISIBLE
        alertSnoozeBtn.visibility = View.VISIBLE

        val isTimerOrRinging = alert.kind == AlertKind.TIMER || alert.ringing
        if (alert.kind == AlertKind.ALARM) {
            alertBadgeView.text = if (alert.timedOut) "⏰ アラーム終了（自動消音）" else "⏰ アラーム"
            alertBadgeView.background = roundedBg(0x33FB923C, 26f, 0xCCFB923C.toInt(), 2)
            alertBadgeView.setTextColor(0xFFFFD8B5.toInt())
            alertTitleView.text = alert.title
            alertSubtitleView.text = alert.body
            alertTalkBtn.visibility = View.GONE
            if (alert.ringing) {
                alarmSnoozeBtn.text = "スヌーズ（${alert.snoozeMinutesDefault}分）"
                alertHintView.text = "画面タップ・音量ボタンでスヌーズ ／ 停止は右のボタンを1秒長押し" +
                    if (stopPhrase != null) "・または「$stopPhrase」" else ""
            } else {
                alertPrimaryBtn.text = "閉じる"
                alertPrimaryBtn.setTextColor(0xFF3B1D06.toInt())
                alertPrimaryBtn.background = roundedBg(0xFFFDBA74.toInt(), 36f)
                alertSnoozeBtn.text = "${alert.snoozeMinutesDefault}分後にもう一度"
                alertHintView.text = "画面タップまたは音量ボタンで閉じられます"
            }
        } else if (isTimerOrRinging) {
            alertBadgeView.text = when {
                alert.timedOut -> "⏱ タイマー終了（自動消音）"
                alert.kind == AlertKind.TIMER -> "⏱ タイマー終了"
                else -> "🔔 重要な通知"
            }
            alertBadgeView.background = roundedBg(0x33F59E0B, 26f, 0xCCF59E0B.toInt(), 2)
            alertBadgeView.setTextColor(0xFFFFE4A3.toInt())
            alertTitleView.text = alert.title
            alertPrimaryBtn.text = if (alert.ringing) "停止" else "閉じる"
            alertPrimaryBtn.setTextColor(0xFF240D14.toInt())
            alertPrimaryBtn.background = roundedBg(0xFFFA686D.toInt(), 36f)
            alertSnoozeBtn.text = "+${alert.snoozeMinutesDefault}分延長"
            alertTalkBtn.visibility = View.GONE
            alertHintView.text = if (alert.ringing) {
                if (stopPhrase != null) "画面のどこかをタップ・音量ボタン・または「$stopPhrase」で停止"
                else "画面のどこかをタップ・または音量ボタンで停止"
            } else {
                "画面タップまたは音量ボタンで閉じられます"
            }
        } else {
            alertBadgeView.text = "🔔 リマインダー"
            alertBadgeView.background = roundedBg(0x2B9AF4E3, 26f, 0xBB9AF4E3.toInt(), 2)
            alertBadgeView.setTextColor(mint)
            alertTitleView.text = alert.title
            alertSubtitleView.text = alert.body.ifEmpty {
                AlertFormatters.formatTriggerTime(alert.startedAtEpochMs, SystemAlertClock.zoneId())
            }
            alertPrimaryBtn.text = "OK（閉じる）"
            alertPrimaryBtn.setTextColor(ink)
            alertPrimaryBtn.background = roundedBg(mint, 36f)
            alertSnoozeBtn.text = "${alert.snoozeMinutesDefault}分後に再通知"
            alertTalkBtn.visibility = View.VISIBLE
            alertHintView.text = "音量ボタンでも閉じられます"
        }
    }

    private fun updateLiveAlertViews(st: EchoMuseUiState) {
        val nowElapsed = SystemAlertClock.elapsedMs()
        val timers = st.alertSnapshot.timers
        if (::standbyTimerChip.isInitialized) {
            val next = timers.firstOrNull()
            if (next != null) {
                val rem = AlertFormatters.formatCountdown(next.remainingMs(nowElapsed))
                val extra = if (timers.size > 1) " +${timers.size - 1}" else ""
                standbyTimerLabel.text = "⏱ ${next.displayLabel}"
                standbyTimerCountdown.text = "$rem$extra"
                standbyTimerChip.visibility = View.VISIBLE
                pinnedNoticeView.visibility = View.GONE
            } else {
                standbyTimerChip.visibility = View.GONE
                pinnedNoticeView.visibility = View.VISIBLE
            }
        }
        if (::runningTimersBtn.isInitialized) {
            val next = timers.firstOrNull()
            val rem = next?.let { AlertFormatters.formatCountdown(it.remainingMs(nowElapsed)) }
            val extra = if (timers.size > 1) " +${timers.size - 1}" else ""
            suspendedTimerBtn.text = if (rem == null) "タイマー" else "$rem$extra"
            runningTimersBtn.text = if (rem == null) "" else "残り $rem$extra　取り消す"
            runningTimersBtn.visibility = if (rem == null) View.GONE else View.VISIBLE
        }
        if (::timerListOverlay.isInitialized && timerListOverlay.visibility == View.VISIBLE) renderTimerList(timers)
        if (::standbyAlarmBadge.isInitialized) {
            val next = st.alertSnapshot.nextAlarm
            if (next != null) {
                val enabledCount = st.alertSnapshot.alarms.count { it.enabled }
                val extra = if (enabledCount > 1) " +${enabledCount - 1}" else ""
                val text = "⏰ ${next.timeText}$extra"
                if (standbyAlarmBadge.text.toString() != text) {
                    standbyAlarmBadge.text = text
                    standbyAlarmBadge.contentDescription =
                        "次のアラーム ${next.timeText}（${next.repeatSummaryJa()}）。タップで一覧"
                }
                standbyAlarmBadge.visibility = View.VISIBLE
            } else {
                standbyAlarmBadge.visibility = View.GONE
            }
        }
        val active = displayedAlert
        if (::alertSubtitleView.isInitialized && active != null &&
            (active.kind == AlertKind.TIMER || active.kind == AlertKind.ALARM || active.ringing)
        ) {
            val overdue = AlertFormatters.formatOverdue(nowElapsed - active.startedAtElapsedMs)
            val base = active.body.ifEmpty { "時間になりました" }
            alertSubtitleView.text = "$base   $overdue"
        }
    }

    private fun renderStandby(st: EchoMuseUiState) {
        val muted = st.hardwareMicMuted
        val blocked = muted && st.errorSeverity == ErrorSeverity.NONE
        standbyPrimaryCard.isEnabled = !blocked
        talk.isEnabled = !blocked
        val action = when (st.errorSeverity) {
            ErrorSeverity.AUTH_REQUIRED -> "再ペアリングを開始"
            ErrorSeverity.NETWORK_WARNING -> "再接続"
            else -> if (blocked) "本体上部のボタンでマイクをON" else "タップして話す"
        }
        if (talk.text != action) {
            talk.text = action
            val inset = if (blocked || st.errorSeverity != ErrorSeverity.NONE) 0 else 109
            talk.setPadding(inset, 0, inset, 0)
            talk.background = roundedBg(if (blocked) 0x20FFFFFF else mint, 37f)
            talk.setTextColor(if (blocked) Color.WHITE else ink)
            if (blocked || st.errorSeverity != ErrorSeverity.NONE) talk.setCompoundDrawables(null, null, null, null)
            else talk.icon(R.drawable.ic_mic, 30, ink)
        }
        if (micState.tag != muted) {
            micState.tag = muted
            micState.text = if (muted) "OFF" else ""
            micState.contentDescription = if (muted) "マイクOFF" else "マイクON"
            micState.setTextColor(0xFFFF949A.toInt())
            micState.icon(if (muted) R.drawable.ic_muted else R.drawable.ic_mic, 25,
                if (muted) 0xFFFF949A.toInt() else mint)
        }
        if (standbyNightBtn.tag != st.nightDimEnabled) {
            standbyNightBtn.tag = st.nightDimEnabled
            standbyNightBtn.icon(if (st.nightDimEnabled) R.drawable.ic_sun else R.drawable.ic_moon, 26)
            standbyNightBtn.contentDescription = if (st.nightDimEnabled) "通常の明るさ" else "夜間モード"
        }
        pinnedNoticeView.text = when {
            st.pinnedNotice.isNotEmpty() -> st.pinnedNotice
            !st.linkConnected -> st.linkStatusText
            st.wakeWordEnabled && !muted -> "「${st.wakeWord.phrase}」と話しかけてください"
            else -> ""
        }
        val hasAvatar = st.errorSeverity == ErrorSeverity.NONE && st.avatarAssets.hasAnyMedia
        standbyPrimaryTitle.visibility = if (hasAvatar) View.GONE else View.VISIBLE
        if (hasAvatar) {
            if (loadedStillBitmap != null) {
                standbyAvatarImage.setImageBitmap(loadedStillBitmap)
                standbyAvatarImage.visibility = View.VISIBLE
            } else {
                standbyAvatarImage.visibility = View.GONE
            }
            showClip(standbyAvatarVideo, st.avatarAssets.idleClip, st.avatarAssets)
            standbyPrimaryCard.setOnClickListener {
                EchoMuseRuntime.startVoiceCall()
            }
            standbyPrimaryCard.setOnLongClickListener(null)
        } else {
            releaseClip()
            standbyAvatarVideo.visibility = View.GONE
            standbyAvatarImage.visibility = View.GONE
            standbyPrimaryTitle.text = st.errorMessage.ifEmpty { st.museName } +
                if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) "\n長押しでWi-Fi設定" else ""
            standbyPrimaryCard.setOnClickListener {
                when (st.errorSeverity) {
                    ErrorSeverity.AUTH_REQUIRED -> EchoMuseRuntime.openSetupStep(2)
                    ErrorSeverity.NETWORK_WARNING -> EchoMuseRuntime.reconnectNow()
                    else -> EchoMuseRuntime.startVoiceCall()
                }
            }
            standbyPrimaryCard.setOnLongClickListener(null)
            if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) {
                standbyPrimaryCard.setOnLongClickListener {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    true
                }
            }
        }
    }

    private fun renderCall(st: EchoMuseUiState) {
        callName.text = st.museName
        callMode.text = when {
            !st.videoCallEnabled -> "音声通話"
            st.liveVideoActive -> "映像通話  •  LIVE"
            else -> "映像通話"
        }
        val countdown = st.callPhase == CallPhase.LISTENING && st.hangupSeconds > 0
        callHeaderText.setTextColor(if (countdown) 0xFFFFD38A.toInt() else mint)
        callHeaderText.text = when (st.callPhase) {
            CallPhase.CONNECTING -> "接続中"
            CallPhase.WAKING_VM -> "起動しています（通常5〜15秒）"
            CallPhase.LISTENING -> if (countdown) "あと${st.hangupSeconds}秒で終了　話すと続きます" else "聞いています"
            CallPhase.THINKING -> "考えています"
            CallPhase.SPEAKING -> "${st.museName} が話しています"
            CallPhase.IDLE -> ""
        }
        // Keep the surface attached while waiting for the first live frame.
        val live = st.videoCallEnabled && st.liveVideoActive
        callLiveVideoView.visibility = when {
            live -> View.VISIBLE
            st.videoCallEnabled -> View.INVISIBLE
            else -> View.GONE
        }
        if (live && st.liveVideoWidth > 0 && st.liveVideoHeight > 0 &&
            (st.liveVideoWidth != lastLiveVideoW || st.liveVideoHeight != lastLiveVideoH)) {
            lastLiveVideoW = st.liveVideoWidth
            lastLiveVideoH = st.liveVideoHeight
            applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
        }
        val assets = st.avatarAssets
        val clip = if (st.videoCallEnabled) null else when (st.callPhase) {
            CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip
            CallPhase.THINKING -> assets.workingClip
            else -> assets.idleClip
        }
        showClip(callAvatarVideo, clip, assets)
        val still = !live && loadedStillBitmap != null
        if (still) callAvatarImage.setImageBitmap(loadedStillBitmap)
        callAvatarImage.visibility = if (still) View.VISIBLE else View.GONE
        val visualize = !live && !still && clip == null
        stageVisualizer.visibility = if (visualize) View.VISIBLE else View.GONE
        if (visualize) stageVisualizer.updateState(st.callPhase, st.micRms)
        val transcript = st.transcriptText.ifBlank {
            if (st.callPhase == CallPhase.LISTENING) "どうぞ、お話しください。" else ""
        }
        if (transcript != lastRenderedTranscript) {
            lastRenderedTranscript = transcript
            captionTextView.text = transcript
            if (!userScrolledUp) captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
        bargeInBtn.visibility = if (st.callPhase == CallPhase.SPEAKING) View.VISIBLE else View.GONE
    }

    private fun renderSetup(st: EchoMuseUiState) {
        val step = st.effectiveSetupStep
        setupCloseBtn.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE

        setupPrimaryBtn.background = roundedBg(if (step == 2 && st.pairingWindowOpen) 0xFFF59E0B.toInt() else mint, 30f)
        when (step) {
            1 -> {
                setupStepHeader.text = "SDKトークン"
                setupTitle.text = "トークンの登録"
                setupStatus.text = if (st.hasSdkToken) {
                    "登録済み: ${st.sdkTokenMasked}\n(${st.sdkTokenFingerprint})"
                } else {
                    "gadgets.muse.ai の Settings > SDK tokens で発行した 48文字のトークン（mgst_...）を登録してください。"
                }
                if (st.hasSdkToken) {
                    setupPrimaryBtn.text = "次へ：ペアリング ▶"
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(2) }
                    setupSecondaryBtn.visibility = View.VISIBLE
                    setupSecondaryBtn.text = "変更"
                    setupSecondaryBtn.setOnClickListener { showTokenInputDialog() }
                } else {
                    setupPrimaryBtn.text = "画面でトークンを入力"
                    setupPrimaryBtn.setOnClickListener { showTokenInputDialog() }
                    setupSecondaryBtn.visibility = View.GONE
                }

                setupHelpTitle.text = "PCから登録する場合"
                setupHelp.text = "USBで接続し、リポジトリ直下で次のコマンドを実行します。\npwsh scripts/set-sdk-token.ps1 mgst_..."
            }
            2 -> {
                setupStepHeader.text = "Bluetooth ペアリング"
                setupTitle.text = "${st.bleName}"
                if (st.pairingWindowOpen) {
                    val mm = st.pairingRemainingSec / 60
                    val ss = st.pairingRemainingSec % 60
                    setupStatus.text = "📡 受付中（残り %02d:%02d）\n%s".format(mm, ss, st.pairingStatusText)
                    setupPrimaryBtn.text = "受付を停止"

                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.stopBlePairing() }
                } else {
                    setupStatus.text = st.pairingStatusText.ifEmpty { "受付を開始すると、10分間接続できます。" }
                    setupPrimaryBtn.text = "受付を開始（10分間）"
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.startBlePairing() }
                }
                setupSecondaryBtn.visibility = View.VISIBLE
                setupSecondaryBtn.text = "◀ トークン"
                setupSecondaryBtn.setOnClickListener {
                    EchoMuseRuntime.stopBlePairing()
                    EchoMuseRuntime.openSetupStep(1)
                }

                setupHelpTitle.text = "スマホの Muse アプリで接続"
                setupHelp.text = "Settings → Devices → Developer mode で「Allow community devices」を有効にします。\n" +
                    "「Add Device」から上のデバイスを選び、表示されたWi-Fiに接続してください。"
            }
            else -> {
                setupStepHeader.text = "接続完了"
                setupTitle.text = "✓ ${st.museName} とペアリング完了"
                setupStatus.text = "ノードID: ${st.nodeId}\n状態: ${st.linkStatusText}"
                setupPrimaryBtn.text = "スマートディスプレイを開始 ▶"

                setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(null) }
                setupSecondaryBtn.visibility = View.GONE

                setupHelpTitle.text = "使い方"
                setupHelp.text = "・「${st.wakeWord.phrase}」と話しかけるか、待機画面の「タップして話す」を押すとリアルタイム音声対話が始まります。\n" +
                    "・「さようなら」と言うか右下の「終了」を押すと待機時計に戻ります。"
            }
        }
    }

    private fun renderSettings(st: EchoMuseUiState) {
        fun TextView.selectOption(selected: Boolean) {
            if (tag == selected) return
            tag = selected
            isSelected = selected
            setTextColor(if (selected) ink else Color.WHITE)
            background = if (selected) roundedBg(mint, 24f) else roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
        }
        wakeSwitch.isChecked = st.wakeWordEnabled
        wakeSwitchLabel.text = "「${st.wakeWord.phrase}」で呼び出す"
        wakeEngineButtons.forEach { (engine, button) -> button.selectOption(engine == st.wakeWord.settings.engine) }
        wakeWordStatus.text = describeWakeWord(st.wakeWord)
        wakeWordStatus.setTextColor(
            if (st.wakeWord.settings.engine == st.wakeWord.engine) 0xFFB4C1DF.toInt() else 0xFFFBBF24.toInt(),
        )
        val follow = st.wakeWord.settings.followMuseName
        wakeFollowBtn.visibility = if (follow) View.GONE else View.VISIBLE
        sensitivityRow.visibility = if (st.wakeWord.engine == WakeWordEngineType.HEY_MUSE) View.VISIBLE else View.GONE
        sensitivityButtons.forEach { (level, button) -> button.selectOption(level == st.wakeSensitivity) }
        kanaSensitivityRow.visibility = if (st.wakeWord.engine == WakeWordEngineType.CHIBI_KANA) View.VISIBLE else View.GONE
        kanaSensitivityButtons.forEach { (level, button) ->
            button.selectOption(level == st.wakeWord.settings.kanaSensitivity)
        }
        val tts = st.localTts
        localTtsSwitch.isChecked = tts.settings.enabled
        localTtsRow.visibility = if (tts.settings.enabled) View.VISIBLE else View.GONE
        localTtsStatus.text = tts.describe()
        localTtsStatus.setTextColor(if (tts.models is TtsModelState.Missing || tts.models is TtsModelState.Failed) 0xFFFBBF24.toInt() else 0xFFB4C1DF.toInt())
        localTtsDownloadBtn.visibility = if (tts.canDownload) View.VISIBLE else View.GONE
        if (localVoiceButtons.keys.toList() != tts.voices) showLocalVoices(tts.voices)
        localVoiceButtons.forEach { (name, button) -> button.selectOption(name == tts.voice) }
        modeButtons.forEachIndexed { i, button -> button.selectOption((i == 1) == st.videoCallEnabled) }
        tokenStatus.text = if (st.hasSdkToken) "登録済み" else "未登録"
        pairStatus.text = st.bleName + " ・ " + if (st.isPaired) st.linkStatusText else "未接続"
    }

    private fun describeWakeWord(status: WakeWordStatus): String {
        val target = status.target
        val museName = status.settings.lastSyncedMuseName
        return when {
            status.settings.engine == WakeWordEngineType.HEY_MUSE -> "現在: ${WakeWordStatus.HEY_MUSE_PHRASE}（内蔵モデル）"
            target.needsManualReading && museName.isEmpty() ->
                "Muse名を未取得のため ${WakeWordStatus.HEY_MUSE_PHRASE} で待受中"
            target.needsManualReading ->
                "⚠ Muse名「$museName」の読みを設定してください。今は ${WakeWordStatus.HEY_MUSE_PHRASE} で待受中"
            !status.chibiAvailable -> "⚠ 日本語モデルを使えないため ${WakeWordStatus.HEY_MUSE_PHRASE} で待受中"
            target.fromMuseName -> "現在: ${target.targetKana}（Muse名「$museName」に自動追従）"
            else -> "現在: ${target.targetKana}（手動設定）"
        }
    }

    private fun stillCacheKey(assets: AvatarAssets): String? {
        val file = assets.stillFile?.takeIf { it.isFile } ?: return null
        return "${assets.ownerKey}|${file.absolutePath}|${assets.revision}|${assets.stillVersion}|${file.lastModified()}|${file.length()}"
    }

    private fun ensureStillBitmapLoaded(assets: AvatarAssets) {
        val key = stillCacheKey(assets)
        if (key == loadedStillKey) return
        loadedStillKey = key
        val path = assets.stillFile?.takeIf { it.isFile }?.absolutePath
        loadedStillBitmap = if (path != null) {
            try {
                BitmapFactory.decodeFile(path)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun avatarVideo() = TextureView(this).apply {
        visibility = View.GONE
        isOpaque = false
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (resumed && view.isShown) renderState(EchoMuseRuntime.state.value)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                if (view === clipTarget) clipPlayer?.let { applyAspectFitMatrix(view, it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (view === clipTarget) releaseClip()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun showClip(view: TextureView, file: File?, assets: AvatarAssets) {
        view.visibility = if (file == null) View.GONE else View.VISIBLE
        if (view === clipTarget && playingClip == file && playingAssets == assets) return
        releaseClip()
        if (!resumed || file == null) return
        val texture = view.surfaceTexture ?: return
        val player = MediaPlayer()
        clipPlayer = player
        clipTarget = view
        playingClip = file
        playingAssets = assets
        try {
            player.setDataSource(file.absolutePath)
            val surface = Surface(texture)
            try {
                player.setSurface(surface)
            } finally {
                surface.release()
            }
            player.setVolume(0f, 0f)
            player.isLooping = true
            player.setOnVideoSizeChangedListener { mp, w, h ->
                if (mp === clipPlayer) applyAspectFitMatrix(view, w, h)
            }
            player.setOnPreparedListener { if (it === clipPlayer) it.start() }
            player.setOnErrorListener { mp, _, _ ->
                if (mp === clipPlayer) releaseClip()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            releaseClip()
        }
    }

    private fun releaseClip() {
        val player = clipPlayer
        clipPlayer = null
        clipTarget = null
        playingClip = null
        playingAssets = null
        player?.release()
    }

    private fun applyAspectFitMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = vw / vh
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(m)
    }

    private fun roundedOutline(radiusPx: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = 0,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    /** An opaque button that brightens under the finger. */
    private fun solidButton(fillColor: Int, strokeColor: Int, strokeWidthPx: Int = 2) = RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x66FFFFFF),
        roundedBg(fillColor, 24f, strokeColor, strokeWidthPx),
        null,
    )

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}

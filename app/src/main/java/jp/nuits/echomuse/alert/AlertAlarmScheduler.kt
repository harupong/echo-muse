package jp.nuits.echomuse.alert

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.ui.MainActivity
import java.io.File
import java.time.ZoneId

object SystemAlertClock : AlertClock {
    private val cachedBootId: String by lazy {
        try {
            File("/proc/sys/kernel/random/boot_id").readText(Charsets.UTF_8).trim()
        } catch (_: Exception) {
            ""
        }
    }

    override fun epochMs(): Long = System.currentTimeMillis()
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun zoneId(): ZoneId = ZoneId.systemDefault()
    override fun bootId(): String = cachedBootId
}

/**
 * Two independent AlarmManager slots:
 * - Timers (request code 4101): `ELAPSED_REALTIME_WAKEUP` + `setExactAndAllowWhileIdle`, immune
 *   to wall-clock changes.
 * - Wall-clock alarms (request code 4102): `setAlarmClock()`, which is exempt from Doze, shows the
 *   system "next alarm" indicator, and fires at the exact RTC instant.
 */
object AlertAlarmScheduler {
    private const val ACTION_ALERT_WAKEUP = "jp.nuits.echomuse.ACTION_ALERT_WAKEUP"
    private const val ACTION_ALARM_CLOCK_WAKEUP = "jp.nuits.echomuse.ACTION_ALARM_CLOCK_WAKEUP"
    private const val TIMER_REQUEST_CODE = 4101
    private const val ALARM_REQUEST_CODE = 4102
    private const val SHOW_ALARM_REQUEST_CODE = 4103

    private fun buildWakeupPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, AlertAlarmReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun buildShowPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            SHOW_ALARM_REQUEST_CODE,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun scheduleNextTimer(context: Context, delayMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildWakeupPendingIntent(context, ACTION_ALERT_WAKEUP, TIMER_REQUEST_CODE)
        val triggerAtElapsed = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(250L)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
        }
    }

    fun cancelTimer(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(buildWakeupPendingIntent(context, ACTION_ALERT_WAKEUP, TIMER_REQUEST_CODE))
    }

    fun scheduleNextAlarm(context: Context, triggerEpochMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildWakeupPendingIntent(context, ACTION_ALARM_CLOCK_WAKEUP, ALARM_REQUEST_CODE)
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerEpochMs, buildShowPendingIntent(context)), pi)
        } catch (_: SecurityException) {
            // Exact-alarm permission revoked (API 31+): fall back to the best available RTC wakeup.
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerEpochMs, pi)
        }
    }

    fun cancelAlarm(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(buildWakeupPendingIntent(context, ACTION_ALARM_CLOCK_WAKEUP, ALARM_REQUEST_CODE))
    }
}

class AlertAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "echomuse:alert_wakeup")
        try {
            wl?.acquire(15_000L)
            EchoMuseService.start(context)
            EchoMuseRuntime.initialize(context)
            EchoMuseRuntime.onAlertAlarmWakeup()
        } finally {
            try {
                if (wl?.isHeld == true) wl.release()
            } catch (_: Exception) {
            }
        }
    }
}

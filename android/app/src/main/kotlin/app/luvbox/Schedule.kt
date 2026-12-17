package app.luvbox

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.util.Log
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * What the daily save did last, kept in a small file both processes can reach:
 * the screen's process writes a wait or a skip, the engine's process the result.
 */
data class ScheduleState(
    val at: Long = 0,
    val text: String = "",
    val bad: Boolean = false,
    /** The phone held the save back or ran it late; the screen offers the battery setting. */
    val hint: Boolean = false,
    /** A save was started and has not reported back yet. */
    val started: Boolean = false,
) {
    companion object {
        private fun file(context: Context) = File(context.filesDir, "schedule-state.json")

        fun read(context: Context): ScheduleState = try {
            val row = JSONObject(file(context).readText())
            ScheduleState(
                row.optLong("at"), FolderRules.current(row.optString("text")), row.optBoolean("bad"), row.optBoolean("hint"),
                row.optBoolean("started")
            )
        } catch (_: java.io.IOException) {
            ScheduleState()
        } catch (_: JSONException) {
            ScheduleState()
        }

        /** ``hint`` left out keeps what was noted before. */
        fun write(context: Context, text: String, bad: Boolean = false, hint: Boolean? = null, started: Boolean = false) {
            val target = file(context)
            // Each process its own, so two writers never share a half-written file.
            val temporary = File(target.path + "." + android.os.Process.myPid() + ".tmp")
            try {
                temporary.writeText(
                    JSONObject().put("at", System.currentTimeMillis()).put("text", text).put("bad", bad)
                        .put("hint", hint ?: read(context).hint).put("started", started).toString()
                )
                if (!temporary.renameTo(target)) temporary.delete()
            } catch (_: java.io.IOException) {
                // The screen then shows the result before this one.
                temporary.delete()
            }
        }
    }
}

/** The daily save: one alarm at a time, set again each time it goes off. */
object Schedule {
    const val ACTION_FIRE = "app.luvbox.action.SCHEDULE_FIRE"
    const val BUSY = "다른 저장이 진행 중이어서 건너뛰었습니다."
    const val REFUSED = "폰이 자동 실행을 막아 저장하지 못했습니다."
    const val LOST = "저장이 끝나기 전에 멈췄습니다. 다음 자동 저장 때 이어서 받습니다."
    const val TIME_LIMIT = "오늘은 더 저장할 수 없어 멈췄습니다. 다음 자동 저장 때 이어서 받습니다."
    const val WIFI_LOST = "와이파이가 끊겨 멈췄습니다. 다음 자동 저장 때 이어서 받습니다."
    private const val TAG = "LuvBoxSchedule"
    private const val CHANNEL = "schedule"
    private const val NOTIFICATION_ID = 2
    private const val LATE_MS = 15 * 60_000L

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 10, Intent(context, ScheduleReceiver::class.java).setAction(ACTION_FIRE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun arm(context: Context, prefs: Prefs, at: ZonedDateTime) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val millis = at.toInstant().toEpochMilli()
        prefs.scheduleNext = millis
        try {
            // An exact alarm is also what lets the save start while the app is closed.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, alarm(context))
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, alarm(context))
            }
        } catch (error: SecurityException) {
            Log.e(TAG, "alarm refused", error)
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, alarm(context))
        }
    }

    private fun arm(context: Context, prefs: Prefs, plan: ScheduleRules.Plan) {
        prefs.scheduleAttempt = plan.attempt
        arm(context, prefs, plan.at)
    }

    private fun planned(prefs: Prefs): ZonedDateTime? =
        prefs.scheduleNext.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }

    /** After the person changed the schedule. ``timeChanged``: switched on, or another time chosen. */
    fun apply(context: Context, timeChanged: Boolean) {
        val prefs = Prefs(context)
        if (prefs.scheduleOn) {
            arm(
                context, prefs,
                ScheduleRules.afterChange(
                    ZonedDateTime.now(), planned(prefs), prefs.scheduleAttempt, prefs.scheduleMinute, timeChanged
                )
            )
        } else {
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarm(context))
            prefs.scheduleNext = 0
            prefs.scheduleAttempt = 0
        }
    }

    /**
     * Alarms do not outlive a restart, an update or a forced stop. ``clockChanged``: the
     * clock or the time zone moved.
     */
    fun restore(context: Context, clockChanged: Boolean = false) {
        val prefs = Prefs(context)
        if (!prefs.scheduleOn) return
        settle(context, prefs)
        arm(
            context, prefs,
            ScheduleRules.afterRestart(
                ZonedDateTime.now(), planned(prefs), prefs.scheduleAttempt, prefs.scheduleMinute, clockChanged
            )
        )
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
    }

    /** A save that was started and whose process went away without a word is noted as not finished. */
    fun settle(context: Context, prefs: Prefs = Prefs(context)) {
        val state = ScheduleState.read(context)
        if (!ScheduleRules.lost(state.started, RunState.engineAlive(context), System.currentTimeMillis() - state.at)) return
        ScheduleState.write(context, LOST, bad = true)
        notify(context, LOST)
    }

    /** Whether the phone lets this app set an alarm for an exact time (a setting on Android 12). */
    fun exactAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()

    /** The alarm went off. */
    fun fire(context: Context) {
        val prefs = Prefs(context)
        if (!prefs.scheduleOn) return
        val now = ZonedDateTime.now()
        try {
            look(context, prefs, now)
        } catch (error: RuntimeException) {
            // Whatever went wrong, the schedule itself must go on.
            Log.e(TAG, "look failed", error)
            arm(context, prefs, ScheduleRules.Plan(ScheduleRules.nextRun(now, prefs.scheduleMinute), 0))
        }
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
    }

    private fun look(context: Context, prefs: Prefs, now: ZonedDateTime) {
        settle(context, prefs)
        val planned = prefs.scheduleNext
        // Once noted, the hint stays (the screen shows it only while the phone still limits the app).
        val hint = true.takeIf { planned > 0 && now.toInstant().toEpochMilli() - planned > LATE_MS && restricted(context) }
        val blockers = ScheduleRules.blockers(
            prefs.scheduleCharging, prefs.scheduleWifi, charging = charging(context), wifi = wifi(context)
        )
        val tomorrow = ScheduleRules.Plan(ScheduleRules.nextRun(now, prefs.scheduleMinute), 0)
        when (ScheduleRules.step(prefs.scheduleAttempt, blockers)) {
            ScheduleRules.Step.LATER -> {
                arm(
                    context, prefs,
                    ScheduleRules.Plan(now.plusMinutes(ScheduleRules.RETRY_MINUTES.toLong()), prefs.scheduleAttempt + 1)
                )
                ScheduleState.write(context, ScheduleRules.waitingText(blockers), hint = hint)
            }
            ScheduleRules.Step.SKIP -> {
                arm(context, prefs, tomorrow)
                val text = ScheduleRules.skippedText(blockers)
                ScheduleState.write(context, text, hint = hint)
                if (ScheduleRules.notifiesSkipped(prefs.scheduleNotify)) notify(context, text)
            }
            ScheduleRules.Step.RUN -> {
                arm(context, prefs, tomorrow)
                start(context, prefs, hint)
            }
        }
    }

    private fun start(context: Context, prefs: Prefs, hint: Boolean?) {
        val policy = prefs.scheduleNotify
        val unreachable = Folders.problem(prefs.outputFolder())
        when {
            prefs.handle.isEmpty() -> {
                val text = "X 계정에 로그인되어 있지 않아 저장하지 못했습니다."
                ScheduleState.write(context, text, bad = true, hint = hint)
                notify(context, text)
            }
            !storageAllowed(context) -> {
                val text = "저장 권한이 없어 저장하지 못했습니다. 앱을 열어 권한을 허용해 주세요."
                ScheduleState.write(context, text, bad = true, hint = hint)
                notify(context, text)
            }
            unreachable != null -> {
                val text = unreachable
                ScheduleState.write(context, text, bad = true, hint = hint)
                notify(context, text)
            }
            // The save pressed by hand goes on; this day's run is the one left out.
            RunState.engineAlive(context) -> {
                ScheduleState.write(context, BUSY, hint = hint)
                if (ScheduleRules.notifiesSkipped(policy)) notify(context, BUSY)
            }
            else -> try {
                ScheduleState.write(context, "저장을 시작했습니다.", hint = hint, started = true)
                // The alarm keeps the phone awake only until this returns; the service takes over.
                (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "luvbox:schedule-start").acquire(60_000)
                EngineService.start(
                    context, EngineService.ACTION_RUN,
                    Bundle().apply {
                        putString(EngineService.EXTRA_SETTINGS, prefs.jobSettings())
                        putString(EngineService.EXTRA_ORIGIN, EngineService.ORIGIN_SCHEDULED)
                        putString(EngineService.EXTRA_NOTIFY, policy)
                        putBoolean(EngineService.EXTRA_WIFI_ONLY, prefs.scheduleWifi)
                    }
                )
            } catch (error: RuntimeException) {
                // The phone did not let the save start from the background.
                Log.e(TAG, "start refused", error)
                ScheduleState.write(context, REFUSED, bad = true, hint = restricted(context))
                notify(context, REFUSED)
            }
        }
    }

    fun storageAllowed(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** Plugged in, whether or not the battery is taking charge right now (a full or capped one is not). */
    private fun charging(context: Context): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    private fun wifi(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /** The phone still limits what this app does in the background. */
    fun restricted(context: Context): Boolean =
        !(context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)

    /** Tells the person what the daily save did. Either process may call this. */
    fun notify(context: Context, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "자동 저장 결과", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            context, 0, MainActivity.resume(context), PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .setContentTitle("LuvBox 자동 저장")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_stat_luvbox)
                .setColor(context.getColor(R.color.accent))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    /** Sent inside the app when the daily save's state changed, so an open screen reads it again. */
    const val ACTION_CHANGED = "app.luvbox.SCHEDULE_CHANGED"
}

/** Receives the alarm, and the moments after which the alarm has to be set again. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            when (intent.action) {
                Schedule.ACTION_FIRE -> Schedule.fire(context.applicationContext)
                Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, EXACT_ALARM_CHANGED ->
                    Schedule.restore(context.applicationContext)
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                    Schedule.restore(context.applicationContext, clockChanged = true)
            }
        } catch (error: RuntimeException) {
            Log.e("LuvBoxSchedule", "receiver failed", error)
        }
    }

    private companion object {
        // The person allowed exact alarms again (Android 12): the alarm has to be set anew.
        const val EXACT_ALARM_CHANGED = "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}

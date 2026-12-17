package app.luvbox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * Runs the save engine in its own process behind a notification.
 * One job per process: when a job ends, the process ends with it.
 * A request that arrives while a job runs is reported as busy and dropped.
 */
class EngineService : Service() {
    private var saved = 0
    private var skipped = 0
    private var currentName = ""
    private var downloaded = 0L
    private var total = 0L
    private var lastShown = 0L

    @Volatile
    private var auth = ""

    /** This save was started by the daily schedule; its result goes to the schedule's own note. */
    @Volatile
    private var scheduled = false
    private var notifyPolicy = ""
    private val stopRequest by lazy { File(filesDir, "stop-request") }

    /** The engine calls this for every event it reports. */
    inner class Listener {
        fun onEvent(json: String) {
            val event = try {
                JSONObject(json)
            } catch (_: JSONException) {
                return
            }
            when (event.optString("type")) {
                "saved" -> {
                    saved++
                    currentName = File(event.optString("path")).name
                    downloaded = 0
                    total = 0
                    showInGallery(event.optString("path"))
                    progress(force = false)
                }
                "skipped" -> {
                    skipped++
                    // A file saved earlier whose source was recorded just now was swapped
                    // for a rewritten copy; the gallery has to look at it again.
                    if (event.optBoolean("rescan")) showInGallery(event.optString("path"))
                    progress(force = false)
                }
                "progress" -> {
                    currentName = File(event.optString("path")).name
                    downloaded = event.optLong("downloaded")
                    total = event.optLong("total")
                    progress(force = false)
                }
                "authentication" -> {
                    auth = event.optString("auth_state")
                    EngineEvents.send(this@EngineService, json)
                }
                "finished" -> {
                    if (event.has("auth_state")) auth = event.optString("auth_state")
                    RunState.write(
                        this@EngineService,
                        RunState(
                            false, event.optInt("saved", saved), event.optInt("skipped", skipped),
                            event.optString("status"), event.optString("message"), auth = auth,
                            repair = event.optBoolean("catalog_damaged")
                        )
                    )
                    if (scheduled) {
                        scheduleResult(
                            event.optString("status"), event.optInt("saved", saved), event.optInt("skipped", skipped),
                            event.optString("message")
                        )
                    }
                    EngineEvents.send(this@EngineService, json)
                }
                // Lines, login state and anything else are few; pass them on as they are.
                else -> EngineEvents.send(this@EngineService, json)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            // Arrives as a plain start (from the screen or the notification's button).
            if (busy && saving) {
                stopRequest.createNewFile()
                try {
                    showNotification("중지하는 중입니다.", withStop = false)
                } catch (error: RuntimeException) {
                    // After the day's time limit the phone takes no more of these; the save stops all the same.
                    Log.w(TAG, "no notification for the stop", error)
                }
                report("stopping", "")
            } else if (!busy) {
                stopSelf()
            }
            return START_NOT_STICKY
        }
        try {
            if (busy) {
                // The job under way keeps its own notification, with its ‘중지’.
                showNotification(shownText, shownStop)
            } else {
                showNotification(
                    when (action) {
                        ACTION_REPAIR -> "기록을 복구하는 중입니다."
                        ACTION_FOLDER -> "저장 폴더를 바꾸는 중입니다."
                        ACTION_SHARE -> ShareRules.working(intent.getStringExtra(EXTRA_KIND) ?: "")
                        else -> "준비하는 중입니다."
                    },
                    withStop = false
                )
            }
        } catch (error: RuntimeException) {
            // The phone did not let work start from the background (or today's allowance is used up).
            Log.e(TAG, "foreground refused", error)
            if (action == ACTION_RUN && intent.getStringExtra(EXTRA_ORIGIN) == ORIGIN_SCHEDULED && !busy) {
                ScheduleState.write(this, Schedule.REFUSED, bad = true, hint = Schedule.restricted(this))
                Schedule.notify(this, Schedule.REFUSED)
                sendBroadcast(Intent(Schedule.ACTION_CHANGED).setPackage(packageName))
            }
            if (busy) {
                // The job under way goes on; whoever pressed a button is not left waiting.
                if (intent?.getStringExtra(EXTRA_ORIGIN) != ORIGIN_SCHEDULED) report("busy", "")
            } else {
                report("error", FAILED)
                stopSelf()
                Process.killProcess(Process.myPid())
            }
            return START_NOT_STICKY
        }
        if (busy || action == null) {
            if (busy && action == ACTION_RUN && intent.getStringExtra(EXTRA_ORIGIN) == ORIGIN_SCHEDULED) {
                // The job already running goes on; the day's own run is the one left out.
                ScheduleState.write(this, Schedule.BUSY)
                if (ScheduleRules.notifiesSkipped(intent.getStringExtra(EXTRA_NOTIFY) ?: "")) {
                    Schedule.notify(this, Schedule.BUSY)
                }
                sendBroadcast(Intent(Schedule.ACTION_CHANGED).setPackage(packageName))
            } else if (busy) {
                // Only someone who pressed a button is told; the daily save says it in its own note.
                report("busy", "")
            }
            if (!busy) stopSelf()
            return START_NOT_STICKY
        }
        busy = true
        if (action == ACTION_RUN) {
            // Here, on the thread where a stop request also arrives: from this
            // point on a stop is for this save and is never lost or cleared.
            stopRequest.delete()
            saving = true
            RunState.write(this, RunState(running = true))
        }
        val extras = intent.extras ?: Bundle()
        scheduled = action == ACTION_RUN && extras.getString(EXTRA_ORIGIN) == ORIGIN_SCHEDULED
        if (action == ACTION_RUN) {
            // A phone with its screen off sleeps; a save must not crawl through that. The lock
            // goes with the process, which ends with the job, and has a limit of its own.
            (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "luvbox:save").acquire(7 * 60 * 60_000L)
        }
        notifyPolicy = extras.getString(EXTRA_NOTIFY, "")
        if (scheduled && extras.getBoolean(EXTRA_WIFI_ONLY)) stopWithoutWifi()
        thread(name = "engine") {
            try {
                val bridge = PythonRuntime.module(applicationContext, "luvbox_android.bridge")
                when (action) {
                    ACTION_RUN -> {
                        progress(force = true)
                        val code = bridge.callAttr(
                            "run", extras.getString(EXTRA_SETTINGS, "{}"), stopRequest.absolutePath, Listener(),
                            if (scheduled) ORIGIN_SCHEDULED else "manual"
                        ).toInt()
                        report("done", code.toString())
                    }
                    ACTION_LOGIN -> report(
                        "login",
                        bridge.callAttr(
                            "save_login", extras.getString(EXTRA_TOKEN, ""),
                            extras.getString(EXTRA_USER_ID, ""), extras.getString(EXTRA_HANDLE, "")
                        ).toString()
                    )
                    ACTION_LOGOUT -> report("logout", bridge.callAttr("logout").toString())
                    // Here and not in the screen's process: no save can run while this job does.
                    ACTION_REPAIR -> report(
                        "repair",
                        PythonRuntime.module(applicationContext, "luvbox_android.records")
                            .callAttr("repair", extras.getString(EXTRA_SETTINGS, "{}")).toString()
                    )
                    // The records follow the folder; like a repair, never beside a save.
                    ACTION_FOLDER -> report(
                        "folder",
                        PythonRuntime.module(applicationContext, "luvbox_android.folders")
                            .callAttr("change", extras.getString(EXTRA_SETTINGS, "{}")).toString()
                    )
                    // ‘기록 내보내기’ and ‘기록 가져오기’ hold the locks a save holds; never beside one.
                    ACTION_SHARE -> report(
                        "share",
                        bridge.callAttr(
                            ShareRules.call(extras.getString(EXTRA_KIND, "")), extras.getString(EXTRA_SETTINGS, "{}")
                        ).toString()
                    )
                    ACTION_CHECK -> {
                        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
                            report("error", FAILED)
                        } else {
                            val shared = File(getExternalFilesDir(null), "check").absolutePath
                            val pictures = File(
                                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                                "LuvBox-check"
                            ).absolutePath
                            report("check", bridge.callAttr("check", shared, pictures).toString())
                        }
                    }
                    else -> report("error", FAILED)
                }
            } catch (error: Throwable) {
                Log.e(TAG, "job failed", error)
                if (saving) {
                    RunState.write(this, RunState(false, saved, skipped, "error", FAILED, auth = auth))
                    if (scheduled) scheduleResult("error", saved, skipped, FAILED)
                }
                report("error", FAILED)
            } finally {
                // Finish on the main thread, where new starts also arrive, so a
                // start cannot slip in between "not busy" and the stop. The
                // process then ends: the engine keeps process-wide state and
                // must never run a second job in the same process. `busy`
                // stays true until then, so a late start is told "busy".
                Handler(mainLooper).post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    Process.killProcess(Process.myPid())
                }
            }
        }
        return START_NOT_STICKY
    }

    /** The system's daily time limit for this kind of work was reached: stop cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        // Said here: once the service is gone the process may not live to report its end.
        if (scheduled) ScheduleState.write(this, Schedule.TIME_LIMIT)
        // The screen says it for a save started by hand.
        if (saving) stopSave(if (scheduled) Schedule.TIME_LIMIT else "")
        report("timeout", "")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * ``why``: what the save's result says in place of the engine's plain words; a stop already
     * asked for keeps its own. False when there was one, or the save could not be told.
     */
    private fun stopSave(why: String): Boolean = try {
        if (stopRequest.exists()) {
            false
        } else {
            stopRequest.writeText(why)
            true
        }
    } catch (error: java.io.IOException) {
        Log.e(TAG, "the save could not be told to stop", error)
        false
    }

    /**
     * ‘와이파이일 때만’ holds for a daily save from its start to its end: once the phone goes out
     * another way (its own data plan, say) the save stops. A phone with no network at all uses
     * none; the engine waits a little for it to come back.
     */
    private fun stopWithoutWifi() {
        try {
            (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
                .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        val left = ScheduleRules.leftWifi(
                            wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                            mobile = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                            vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        )
                        if (!left) return
                        // Told once: the phone reports its other network again and again.
                        if (stopSave(Schedule.WIFI_LOST)) report("stopping", "")
                    }
                })
        } catch (error: RuntimeException) {
            // The save was started on Wi-Fi; only a later change goes unnoticed.
            Log.e(TAG, "the network cannot be watched", error)
        }
    }

    /** Notes what the daily save did and, by the person's choice, tells them. */
    private fun scheduleResult(status: String, saved: Int, skipped: Int, message: String) {
        val problem = ScheduleRules.problem(status, auth)
        val text = ScheduleRules.resultText(status, auth, saved, skipped, message, FAILED)
        ScheduleState.write(this, text, bad = problem)
        if (ScheduleRules.notifies(notifyPolicy, problem, saved)) Schedule.notify(this, text)
        sendBroadcast(Intent(Schedule.ACTION_CHANGED).setPackage(packageName))
    }

    private fun progress(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastShown < 500) return
        lastShown = now
        val state = RunState(true, saved, skipped, name = currentName, auth = auth)
        RunState.write(this, state)
        if (!stopRequest.exists()) {
            showNotification("저장 ${saved}개 · 건너뜀 ${skipped}개", withStop = true)
        }
        EngineEvents.send(
            this,
            JSONObject().put("type", "service").put("kind", "progress").put(
                "body", JSONObject(state.toJson()).put("downloaded", downloaded).put("total", total).toString()
            ).toString(),
            newestOnly = true
        )
    }

    private fun showInGallery(path: String) {
        if (path.isNotEmpty()) MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null, null)
    }

    private fun report(kind: String, body: String) {
        // Only the self-check's report goes to the device log; the build script reads it there.
        if (kind == "check") Log.i(TAG, "check $body")
        EngineEvents.send(this, JSONObject().put("type", "service").put("kind", kind).put("body", body).toString())
    }

    private fun showNotification(text: String, withStop: Boolean) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "저장 진행", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, MainActivity.resume(this), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setContentTitle("LuvBox")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_luvbox)
            .setColor(getColor(R.color.accent))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (withStop) {
            val stop = PendingIntent.getService(
                this, 1, Intent(this, EngineService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(Notification.Action.Builder(null as Icon?, "중지", stop).build())
        }
        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        shownText = text
        shownStop = withStop
    }

    companion object {
        // The process's and not one service's: past the day's time limit the service goes while the
        // save is still winding up, and a new service in the same process must find it at work.
        @Volatile
        private var busy = false

        @Volatile
        private var saving = false

        /** What the notification says now. */
        @Volatile
        private var shownText = "준비하는 중입니다."

        @Volatile
        private var shownStop = false

        const val ACTION_CHECK = "app.luvbox.action.CHECK"
        const val ACTION_RUN = "app.luvbox.action.RUN"
        const val ACTION_STOP = "app.luvbox.action.STOP"
        const val ACTION_LOGIN = "app.luvbox.action.LOGIN"
        const val ACTION_LOGOUT = "app.luvbox.action.LOGOUT"
        const val ACTION_REPAIR = "app.luvbox.action.REPAIR"
        const val ACTION_FOLDER = "app.luvbox.action.FOLDER"
        const val ACTION_SHARE = "app.luvbox.action.SHARE"
        const val EXTRA_SETTINGS = "settings"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_USER_ID = "user_id"
        const val EXTRA_HANDLE = "handle"
        const val EXTRA_ORIGIN = "origin"
        const val EXTRA_NOTIFY = "notify"
        /** For a daily save: it may only run while the phone is on Wi-Fi. */
        const val EXTRA_WIFI_ONLY = "wifi_only"
        /** For ``ACTION_SHARE``: ``ShareRules.EXPORT`` or ``ShareRules.IMPORT``. */
        const val EXTRA_KIND = "kind"
        const val ORIGIN_SCHEDULED = "scheduled"
        const val FAILED = "작업을 마치지 못했습니다. 잠시 후 다시 시도해 주세요."
        private const val TAG = "LuvBoxEngine"
        private const val CHANNEL = "engine"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, action: String, extras: Bundle? = null) {
            val intent = Intent(context, EngineService::class.java).setAction(action)
            extras?.let { intent.putExtras(it) }
            context.startForegroundService(intent)
        }

        fun requestStop(context: Context) {
            context.startService(Intent(context, EngineService::class.java).setAction(ACTION_STOP))
        }
    }
}

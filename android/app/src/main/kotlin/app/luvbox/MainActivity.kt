package app.luvbox

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The app's screens: the save itself, recent files, records, and the settings. */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var receiver: BroadcastReceiver? = null

    private var storageAllowed by mutableStateOf(false)
    private var handle by mutableStateOf("")
    private var loginExpired by mutableStateOf(false)
    private var accountBusy by mutableStateOf(false)
    /** The logout button was pressed and the question is on the screen. */
    private var askingLogout by mutableStateOf(false)
    /** While the account is busy: it is a logout, not a login. */
    private var loggingOut by mutableStateOf(false)
    private var run by mutableStateOf(RunState())
    /** The engine's note that this save goes through the whole list once, though only new likes were asked for. */
    private var fullCheck by mutableStateOf("")
    private var stopping by mutableStateOf(false)
    private var startedAt = 0L
    private var downloaded by mutableStateOf(0L)
    private var total by mutableStateOf(0L)
    private var folderMode by mutableStateOf("flat")
    private var scanMode by mutableStateOf("full")
    private var includeVideos by mutableStateOf(true)
    private var includeGifs by mutableStateOf(true)
    /** The open-source notices are on the screen; their paragraphs once read. */
    private var showingNotices by mutableStateOf(false)
    private var notices by mutableStateOf<List<String>?>(null)
    private var gifFormat by mutableStateOf("gif")
    private var gifSize by mutableStateOf("original")
    private var maxVideoMb by mutableStateOf("200")
    private val lines = mutableStateListOf<String>()
    /** The line that came in while another screen than the save screen was shown; it is shown there too. */
    private var heard by mutableStateOf("")
    private var tab by mutableIntStateOf(TAB_SAVE)
    /** The settings screen was opened to show the daily save; it scrolls there once. */
    private var showSchedule by mutableStateOf(false)
    /** Goes up whenever the lists of the other tabs should be read again. */
    private var refresh by mutableIntStateOf(0)
    private var repairing by mutableStateOf(false)
    /**
     * Where saves go, as shown; the app's folder chooser is open; the folder picked and waiting
     * for a yes; a change under way, and to where.
     */
    private var folderLabel by mutableStateOf("")
    private var folderIsDefault by mutableStateOf(true)
    private var choosingFolder by mutableStateOf(false)
    private var pickedFolder by mutableStateOf<String?>(null)
    private var folderBusy by mutableStateOf(false)
    private var pendingFolder by mutableStateOf("")
    /** ‘기록 내보내기’ or ‘기록 가져오기’ under way (``ShareRules.EXPORT`` or ``IMPORT``), or ""; the last one's line. */
    private var sharing by mutableStateOf("")
    private var shareNote by mutableStateOf("")
    private var shareOk by mutableStateOf(true)
    private var jobSettings by mutableStateOf("{}")
    private var scheduleOn by mutableStateOf(false)
    private var scheduleMinute by mutableIntStateOf(3 * 60)
    private var scheduleCharging by mutableStateOf(true)
    private var scheduleWifi by mutableStateOf(true)
    private var scheduleNotify by mutableStateOf("new")
    private var scheduleNext by mutableStateOf(0L)
    private var scheduleState by mutableStateOf(ScheduleState())
    private var scheduleRestricted by mutableStateOf(false)
    private var scheduleExact by mutableStateOf(true)
    private var pickingTime by mutableStateOf(false)
    /** The phone lets this app show notifications; the daily save tells its results only that way. */
    private var notificationsOn by mutableStateOf(true)
    private var scheduleReceiver: BroadcastReceiver? = null
    private val askScheduleNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn = NotificationManagerCompat.from(this).areNotificationsEnabled()
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn = NotificationManagerCompat.from(this).areNotificationsEnabled()
        startSave()
    }
    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        storageAllowed = hasStorageAccess()
        // Refused for good (Android 8 to 10): the phone no longer asks, so its own page for this app is the way.
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE)) openAppSettings()
    }
    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val extras = result.data?.extras
        if (result.resultCode == RESULT_OK && extras != null) {
            loggingOut = false
            accountBusy = true
            EngineService.start(this, EngineService.ACTION_LOGIN, extras)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The screens draw their own near-black behind the phone's bars.
        enableEdgeToEdge(SystemBarStyle.dark(AndroidColor.TRANSPARENT), SystemBarStyle.dark(AndroidColor.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (!isTaskRoot && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            // The app was already open under another screen of its own (the X login, say) and was
            // opened again by its icon or a notification: show what was there, not a second copy of this.
            finish()
            return
        }
        tab = (savedInstanceState?.getInt(STATE_TAB) ?: TAB_SAVE).coerceIn(TAB_SAVE, TAB_SETTINGS)
        prefs = Prefs(this)
        RunState.clearLeftovers(this)
        handle = prefs.handle
        folderMode = prefs.folderMode
        scanMode = prefs.scanMode
        includeVideos = prefs.includeVideos
        includeGifs = prefs.includeGifs
        gifFormat = prefs.gifFormat
        gifSize = prefs.gifSize
        maxVideoMb = prefs.maxVideoMb.toString()
        jobSettings = prefs.jobSettings()
        showFolder()
        receiver = EngineEvents.listen(this) { onEngineEvent(it) }
        scheduleOn = prefs.scheduleOn
        scheduleMinute = prefs.scheduleMinute
        scheduleCharging = prefs.scheduleCharging
        scheduleWifi = prefs.scheduleWifi
        scheduleNotify = prefs.scheduleNotify
        scheduleReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) = readSchedule()
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, scheduleReceiver, android.content.IntentFilter(Schedule.ACTION_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setContent { Screen() }
        testOrders(intent, restored = savedInstanceState != null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The screen was already open when it was started again: a test build still does what it was started for.
        testOrders(intent, restored = false)
    }

    /** What a test build is told to do by the computer that starts it. The app people install takes none of it. */
    private fun testOrders(intent: Intent, restored: Boolean) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        intent.getStringExtra("update_source")?.let { Updates.testSource = it }
        if (restored) return
        if (intent.getBooleanExtra("check", false)) EngineService.start(this, EngineService.ACTION_CHECK)
        // The login screen on request, so it can be looked at without logging out.
        if (intent.getBooleanExtra("login", false)) login.launch(Intent(this, LoginActivity::class.java))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab)
    }

    private fun installUpdate() {
        if (!UpdateSession.install(this)) UpdateSession.problem = Updates.NO_INSTALLER
    }

    private fun openPage(address: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "이 주소를 열 수 있는 앱을 찾지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        storageAllowed = hasStorageAccess()
        notificationsOn = NotificationManagerCompat.from(this).areNotificationsEnabled()
        refreshRun()
        // A forced stop clears the alarm; opening the app sets it again.
        Schedule.restore(this)
        readSchedule()
        UpdateSession.look(applicationContext)
    }

    private fun readSchedule() {
        scheduleNext = prefs.scheduleNext
        scheduleState = ScheduleState.read(this)
        scheduleRestricted = Schedule.restricted(this)
        scheduleExact = Schedule.exactAllowed(this)
    }

    /** The person changed the daily save: keep it and set the alarm to match. */
    private fun applySchedule(timeChanged: Boolean) {
        prefs.scheduleOn = scheduleOn
        prefs.scheduleMinute = scheduleMinute
        prefs.scheduleCharging = scheduleCharging
        prefs.scheduleWifi = scheduleWifi
        prefs.scheduleNotify = scheduleNotify
        // The daily save uses the save settings as they are kept.
        if (!run.running) saveSettings()
        Schedule.apply(this, timeChanged)
        readSchedule()
    }

    override fun onStop() {
        if (!run.running) saveSettings()
        super.onStop()
    }

    override fun onDestroy() {
        receiver?.let { unregisterReceiver(it) }
        scheduleReceiver?.let { unregisterReceiver(it) }
        super.onDestroy()
    }

    private fun refreshRun() {
        // A save just started here is not yet visible from outside: the engine is still starting.
        if (run.running && SystemClock.elapsedRealtime() - startedAt < START_GRACE_MS) return
        val wasRunning = run.running
        run = RunState.read(this)
        if (run.auth == "reconnect_required") loginExpired = true
        if (!run.running) {
            stopping = false
            fullCheck = ""
        }
        if (wasRunning != run.running) refresh++
    }

    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            )
        } catch (_: android.content.ActivityNotFoundException) {
            // Some phones have only the list of all apps for this, and a few not even that.
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(this, "폰 설정에서 LuvBox의 파일 접근을 허용해 주세요.", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The phone's page for this app's notifications, or its page for the app where that one is missing. */
    private fun openNotificationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (_: android.content.ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(this, "폰 설정에서 LuvBox의 알림을 켜 주세요.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "폰의 설정 앱에서 LuvBox의 저장공간 권한을 허용해 주세요.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showFolder() {
        folderLabel = Folders.label(prefs.outputFolder())
        folderIsDefault = prefs.outputFolder() == Prefs.defaultFolder()
    }

    /** The person said yes to another folder: the engine checks it and takes the records along. */
    private fun changeFolder(path: String) {
        if (run.running || repairing || accountBusy || folderBusy || sharing.isNotEmpty()) {
            // A save may have started while the question was open: nothing changes, and this says why.
            addLine(folderBlocked() ?: "다른 작업이 끝난 뒤에 바꿀 수 있습니다.")
            return
        }
        folderBusy = true
        pendingFolder = path
        EngineService.start(
            this, EngineService.ACTION_FOLDER,
            Bundle().apply { putString(EngineService.EXTRA_SETTINGS, prefs.folderSettings(path)) }
        )
    }

    private fun saveSettings() {
        prefs.folderMode = folderMode
        prefs.scanMode = scanMode
        prefs.includeVideos = includeVideos
        prefs.includeGifs = includeGifs
        prefs.gifFormat = gifFormat
        prefs.gifSize = gifSize
        prefs.maxVideoMb = maxVideoMb.toIntOrNull()?.coerceIn(0, 100_000) ?: 200
        maxVideoMb = prefs.maxVideoMb.toString()
        jobSettings = prefs.jobSettings()
    }

    private fun onStartPressed() {
        val needsAsk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        // The save runs either way; without the permission only its notification stays hidden.
        if (needsAsk) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) else startSave()
    }

    /** ``targets``: the media to try again; none for an ordinary save. */
    private fun startSave(targets: List<String> = emptyList()) {
        if (run.running || repairing || folderBusy || sharing.isNotEmpty() || handle.isEmpty() || !storageAllowed) return
        Folders.problem(prefs.outputFolder())?.let {
            // A card that was taken out: nothing is started, and nothing is made in its place.
            tab = TAB_SAVE
            addLine(it)
            return
        }
        saveSettings()
        tab = TAB_SAVE
        lines.clear()
        fullCheck = ""
        stopping = false
        downloaded = 0
        total = 0
        run = RunState(running = true)
        startedAt = SystemClock.elapsedRealtime()
        EngineService.start(
            this, EngineService.ACTION_RUN,
            Bundle().apply {
                putString(
                    EngineService.EXTRA_SETTINGS,
                    if (targets.isEmpty()) prefs.jobSettings() else prefs.retrySettings(targets)
                )
            }
        )
    }

    private fun startRepair() {
        if (run.running || repairing || accountBusy || folderBusy || sharing.isNotEmpty()) return
        repairing = true
        EngineService.start(
            this, EngineService.ACTION_REPAIR,
            Bundle().apply { putString(EngineService.EXTRA_SETTINGS, prefs.jobSettings()) }
        )
    }

    /** ‘기록 내보내기’ or ‘기록 가져오기’: the engine service does it, like a change of folder. */
    private fun startShare(kind: String) {
        if (handle.isEmpty()) {
            share(ShareRules.BEFORE_LOGIN, ok = false)
            return
        }
        if (run.running || repairing || accountBusy || folderBusy || sharing.isNotEmpty() || !storageAllowed) {
            // Pressed in the moment before the button was turned off.
            share("다른 작업이 끝난 뒤에 눌러 주세요.", ok = false)
            return
        }
        Folders.problem(prefs.outputFolder())?.let {
            share(it, ok = false)
            return
        }
        // The ‘폴더 구성’ just picked on this screen is the one the records are sent with.
        saveSettings()
        sharing = kind
        shareNote = ""
        EngineService.start(
            this, EngineService.ACTION_SHARE,
            Bundle().apply {
                putString(EngineService.EXTRA_SETTINGS, prefs.jobSettings())
                putString(EngineService.EXTRA_KIND, kind)
            }
        )
    }

    /** The share is over: its one line stays on the folder card. */
    private fun share(line: String, ok: Boolean) {
        sharing = ""
        shareNote = line
        shareOk = ok
    }

    /** The records turned out damaged: offer the repair on the save tab. */
    private fun needRepair() {
        if (run.running || run.repair) return
        run = run.copy(repair = true)
        RunState.write(this, run)
    }

    /** Hand a saved file to whichever app the phone uses for looking at it. */
    private fun openFile(path: String) {
        val type = when (path.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            else -> "*/*"
        }
        // The phone's media index gives the address other apps are allowed to open.
        MediaScannerConnection.scanFile(applicationContext, arrayOf(path), arrayOf(type)) { _, uri ->
            runOnUiThread {
                if (uri == null && !java.io.File(path).exists()) {
                    Toast.makeText(this, "파일을 찾지 못했습니다. 옮겼거나 지웠을 수 있습니다.", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                try {
                    if (uri == null) throw android.content.ActivityNotFoundException()
                    startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this, "이 파일을 열 수 있는 앱을 찾지 못했습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun onEngineEvent(json: String) {
        try {
            val event = JSONObject(json)
            when (event.optString("type")) {
                "service" -> onServiceEvent(event.optString("kind"), event.optString("body"))
                "log" -> {
                    val message = event.optString("message")
                    if (RunState.isFullCheckNote(message)) fullCheck = message
                    addLine(message)
                }
                "authentication" -> if (event.optString("auth_state") == "reconnect_required") loginExpired = true
                "finished" -> {
                    run = RunState(
                        false, event.optInt("saved"), event.optInt("skipped"),
                        event.optString("status"), event.optString("message"),
                        repair = event.optBoolean("catalog_damaged")
                    )
                    startedAt = 0
                    stopping = false
                    fullCheck = ""
                    refresh++
                    if (event.optString("auth_state") == "reconnect_required") loginExpired = true
                }
            }
        } catch (_: JSONException) {
            // A line this screen cannot read is left out.
        }
    }

    private fun onServiceEvent(kind: String, body: String) {
        when (kind) {
            "progress" -> {
                val row = JSONObject(body)
                startedAt = 0
                run = RunState.parse(body)
                downloaded = row.optLong("downloaded")
                total = row.optLong("total")
            }
            "stopping" -> stopping = true
            "done" -> {
                startedAt = 0
                refresh++
                refreshRun()
            }
            "timeout" -> addLine("오늘은 더 저장할 수 없어 멈췄습니다. 내일 다시 실행하면 이어서 저장합니다.")
            "busy" -> {
                accountBusy = false
                repairing = false
                folderBusy = false
                startedAt = 0
                val line = "다른 작업이 끝나는 중입니다. 잠시 후 다시 눌러 주세요."
                // A share's answer goes where its button is, on the settings tab.
                if (sharing.isNotEmpty()) share(line, ok = false) else addLine(line)
                refreshRun()
            }
            "login" -> {
                accountBusy = false
                val result = JSONObject(body)
                if (result.optBoolean("ok")) {
                    handle = result.optString("handle")
                    prefs.handle = handle
                    loginExpired = false
                    // A share's line was about the account as it was.
                    shareNote = ""
                    forgetExpiredLogin()
                    LoginActivity.forgetBrowserLogin(this@MainActivity)
                } else {
                    addLine(result.optString("message", EngineService.FAILED))
                }
            }
            "logout" -> {
                accountBusy = false
                if (JSONObject(body).optBoolean("ok")) {
                    handle = ""
                    prefs.handle = ""
                    loginExpired = false
                    // A share's line was about the account as it was.
                    shareNote = ""
                    forgetExpiredLogin()
                    LoginActivity.forgetBrowserLogin(this@MainActivity)
                } else {
                    addLine(JSONObject(body).optString("message", EngineService.FAILED))
                }
            }
            "repair" -> {
                repairing = false
                val result = JSONObject(body)
                if (result.optBoolean("ok")) {
                    run = RunState(status = REPAIRED, message = result.optString("message"))
                    RunState.write(this, run)
                    refresh++
                } else {
                    addLine(result.optString("message", EngineService.FAILED))
                }
            }
            "folder" -> {
                folderBusy = false
                val result = JSONObject(body)
                if (result.optBoolean("ok")) {
                    val chosen = result.optString("output_dir")
                    val remade = chosen == prefs.outputFolder().absolutePath
                    prefs.folder = if (chosen == Prefs.defaultFolder().absolutePath) "" else chosen
                    jobSettings = prefs.jobSettings()
                    showFolder()
                    // A share's line was about the folder as it was.
                    shareNote = ""
                    // The last save's result was about the folder as it was; what it said of the login stays.
                    val kept = RunState.read(this)
                    if (!kept.running) {
                        run = kept.copy(saved = 0, skipped = 0, status = "", message = "", name = "")
                        RunState.write(this, run)
                    }
                    refresh++
                    addLine(
                        if (remade) "저장 폴더를 다시 만들었습니다."
                        else "저장 폴더를 바꿨습니다. 이미 저장한 파일은 원래 자리에 그대로 있습니다."
                    )
                } else {
                    addLine(result.optString("message", EngineService.FAILED))
                }
            }
            "share" -> {
                val result = JSONObject(body)
                share(result.optString("message", EngineService.FAILED), result.optBoolean("ok"))
                // An import changes what the records tab lists.
                if (result.optBoolean("ok")) refresh++
            }
            "check" -> {
                val rows = JSONArray(body)
                var failed = 0
                for (index in 0 until rows.length()) {
                    val row = rows.getJSONObject(index)
                    if (!row.optBoolean("ok")) failed++
                    addLine((if (row.optBoolean("ok")) "통과  " else "실패  ") + row.optString("step") + ": " + row.optString("value"))
                }
                addLine(if (failed == 0) "점검 결과: 모두 통과 (${rows.length()}개)" else "점검 결과: 실패 ${failed}개")
            }
            "error" -> {
                accountBusy = false
                repairing = false
                folderBusy = false
                startedAt = 0
                val line = body.ifEmpty { EngineService.FAILED }
                if (sharing.isNotEmpty()) share(line, ok = false) else addLine(line)
                refreshRun()
            }
        }
    }

    /** The last save's "login expired" is answered by a new login, or by logging out: it is shown no longer. */
    private fun forgetExpiredLogin() {
        val kept = RunState.read(this)
        val answered = kept.loginAnswered()
        if (answered == kept) return
        RunState.write(this, answered)
        run = if (run.running) run.copy(auth = "") else answered
    }

    private fun logout() {
        if (accountBusy || run.running) return
        loggingOut = true
        accountBusy = true
        EngineService.start(this, EngineService.ACTION_LOGOUT)
    }

    /**
     * What the engine and the phone have to say is kept on the save screen. A line that
     * answers something done on another screen is shown on that screen as well.
     */
    private fun addLine(text: String) {
        if (text.isBlank()) return
        lines += text
        while (lines.size > 60) lines.removeAt(0)
        if (tab != TAB_SAVE) heard = text
    }

    @Composable
    private fun Screen() {
        // Kept here, above the folder chooser: back from it, the settings are where they were left.
        val settingsScroll = rememberScrollState()
        LuvTheme {
            Column(Modifier.fillMaxSize().luvWindow().safeDrawingPadding()) {
                if (choosingFolder) {
                    // A page of its own, in place of the tabs; it takes Back itself.
                    FolderChooser(
                        prefs.outputFolder().absolutePath, folderBlocked(),
                        onUse = { path ->
                            choosingFolder = false
                            if (path != prefs.outputFolder().absolutePath) pickedFolder = path
                        },
                        onClose = { choosingFolder = false }
                    )
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth().luvFadeTop()) {
                        Crossfade(tab, animationSpec = tween(140), label = "tab") { shown ->
                            when (shown) {
                                TAB_RECENT -> RecentScreen(jobSettings, refresh, onOpen = { openFile(it) }, onDamaged = { needRepair() })
                                TAB_RECORDS -> RecordsScreen(
                                    jobSettings, run.running, refresh,
                                    canRetry = !run.running && !repairing && !accountBusy && !folderBusy &&
                                        sharing.isEmpty() && handle.isNotEmpty() && storageAllowed,
                                    onRetry = { startSave(it) }
                                )
                                TAB_SETTINGS -> SettingsTab(settingsScroll)
                                else -> SaveTab()
                            }
                        }
                    }
                    // Under the page, not over it: nothing on the page is covered while it is read.
                    if (heard.isNotEmpty() && tab != TAB_SAVE) Heard(Modifier.align(Alignment.CenterHorizontally))
                    LuvBottomBar(TABS, TAB_ICONS, tab) { showTab(it) }
                }
            }
            // Back leaves the other screens for the save screen before it leaves the app.
            BackHandler(enabled = tab != TAB_SAVE && !choosingFolder) { showTab(TAB_SAVE) }
            pickedFolder?.let { path ->
                LuvDialog(
                    "저장 폴더 변경", onDismiss = { pickedFolder = null },
                    confirm = "변경", onConfirm = { pickedFolder = null; changeFolder(path) }, dismiss = "취소"
                ) {
                    Text(
                        "앞으로 ‘" + Folders.label(java.io.File(path)) + "’에 저장할까요?\n\n" +
                            "이미 저장한 파일은 옮기지 않고 그대로 둡니다. 이미 저장한 것을 다시 받지도 않습니다.",
                        color = Luv.textMuted
                    )
                }
            }
            if (showingNotices) {
                LuvDialog(
                    "오픈소스 라이선스", onDismiss = { showingNotices = false },
                    confirm = "닫기", onConfirm = { showingNotices = false }, confirmTone = Tone.Quiet
                ) {
                    val paragraphs = notices
                    if (paragraphs == null) {
                        Text("불러오는 중입니다.", color = Luv.textMuted)
                        Spacer(Modifier.height(Luv.gapSmall))
                        LuvProgress(null)
                    } else {
                        // Long: only the part on the screen is laid out, so the dialog opens at once.
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
                            items(paragraphs) { Text(it, style = Luv.caption, color = Luv.textMuted) }
                        }
                    }
                }
                LaunchedEffect(Unit) {
                    if (notices == null) {
                        notices = withContext(Dispatchers.IO) {
                            Notices.paragraphs(assets.open("open-source-notices.txt").bufferedReader().use { it.readText() })
                        }
                    }
                }
            }
            if (askingLogout) {
                LuvDialog(
                    "로그아웃할까요?", onDismiss = { askingLogout = false },
                    confirm = "로그아웃", onConfirm = { askingLogout = false; logout() },
                    dismiss = "취소", confirmTone = Tone.Danger
                ) {
                    Text(
                        "이 폰에 보관한 X 로그인을 지웁니다. 저장한 파일은 그대로 남고, " +
                            "기록은 같은 계정으로 다시 로그인하면 다시 보입니다." +
                            (if (scheduleOn) "\n\n다시 로그인할 때까지 자동 저장은 저장하지 못합니다." else ""),
                        color = Luv.textMuted
                    )
                }
            }
            if (pickingTime) TimeDialog()
        }
        // While a save runs, the other tabs follow it.
        LaunchedEffect(run.running, tab) {
            while (run.running && tab != TAB_SAVE) {
                delay(5000)
                refresh++
            }
        }
        // A repair whose answer never came.
        LaunchedEffect(repairing) {
            if (!repairing) return@LaunchedEffect
            delay(ACCOUNT_WAIT_MS)
            while (repairing) {
                if (!RunState.engineAlive(this@MainActivity)) {
                    repairing = false
                    addLine(EngineService.FAILED)
                }
                delay(2000)
            }
        }
        // A save the system closed sends no last word; notice it while this screen is open.
        LaunchedEffect(run.running) {
            while (run.running) {
                delay(3000)
                if (!RunState.engineAlive(this@MainActivity)) refreshRun()
            }
        }
        // A change of folder whose answer never came.
        LaunchedEffect(folderBusy) {
            if (!folderBusy) return@LaunchedEffect
            delay(ACCOUNT_WAIT_MS)
            while (folderBusy) {
                if (!RunState.engineAlive(this@MainActivity)) {
                    folderBusy = false
                    addLine(EngineService.FAILED)
                }
                delay(2000)
            }
        }
        // A share whose answer never came.
        LaunchedEffect(sharing) {
            if (sharing.isEmpty()) return@LaunchedEffect
            delay(ACCOUNT_WAIT_MS)
            while (sharing.isNotEmpty()) {
                if (!RunState.engineAlive(this@MainActivity)) share(EngineService.FAILED, ok = false)
                delay(2000)
            }
        }
        // The same for a login or logout whose answer never came.
        LaunchedEffect(accountBusy) {
            if (!accountBusy) return@LaunchedEffect
            delay(ACCOUNT_WAIT_MS)
            while (accountBusy) {
                if (!RunState.engineAlive(this@MainActivity)) {
                    accountBusy = false
                    addLine(EngineService.FAILED)
                }
                delay(2000)
            }
        }
    }

    private fun showTab(index: Int) {
        if (!run.running) saveSettings()
        heard = ""
        // A screen coming in reads its lists itself; a second tap on the one shown reads them again.
        if (index == tab) refresh++
        tab = index
    }

    /** The answer to what was just done on this screen, held above the bar until it is read. */
    @Composable
    private fun Heard(modifier: Modifier) {
        val shape = RoundedCornerShape(Luv.radiusControl)
        Row(
            modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth()
                .padding(horizontal = Luv.pageMargin, vertical = Luv.gapSmall)
                .clip(shape).background(Luv.raised).border(1.dp, Luv.lineStrong, shape)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(heard, Modifier.weight(1f).padding(vertical = 12.dp), style = Luv.small, color = Luv.text)
            LuvButton("확인", { heard = "" }, tone = Tone.Ghost, compact = true)
        }
    }

    /** One screen's cards in a column that scrolls; on a wide screen it keeps a width that reads well. */
    @Composable
    private fun Page(scroll: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().verticalScroll(scroll)
                    .padding(horizontal = Luv.pageMargin, vertical = Luv.gapLarge),
                verticalArrangement = Arrangement.spacedBy(Luv.gap),
                content = content
            )
        }
    }

    /** The save screen: what needs doing first, the save itself, and what the daily save is up to. */
    @Composable
    private fun SaveTab() = Page {
        Brand()
        UpdateSession.offer?.let { UpdateCard(it) }
        if (!storageAllowed) StorageCard()
        if (handle.isEmpty() || loginExpired) AccountCard()
        RunCard()
        ScheduleSummary()
        if (lines.isNotEmpty()) MessagesCard()
    }

    /** The settings screen: the account, how and where to save, the daily save, and about the app. */
    @Composable
    private fun SettingsTab(scroll: ScrollState) {
        var scheduleTop by remember { mutableIntStateOf(0) }
        Page(scroll) {
            LuvTitle("설정", note = if (run.running) "저장하는 중에는 저장 설정을 바꿀 수 없습니다." else null)
            AccountCard()
            SettingsCard()
            FolderCard()
            ScheduleCard(Modifier.onGloballyPositioned { scheduleTop = it.positionInParent().y.toInt() })
            AboutCard()
        }
        LaunchedEffect(showSchedule, scheduleTop) {
            if (showSchedule && scheduleTop > 0) {
                try {
                    scroll.animateScrollTo(scheduleTop)
                } finally {
                    // Also when a finger took the page over or the screen was left: it goes there once.
                    showSchedule = false
                }
            }
        }
    }

    /** The icon's heart and the name, as on the desktop's title bar. */
    @Composable
    private fun Brand() {
        Row(Modifier.padding(vertical = Luv.gapTiny), verticalAlignment = Alignment.CenterVertically) {
            val tile = RoundedCornerShape(10.dp)
            Box(
                Modifier.size(36.dp).clip(tile).background(Color(0xFF121212)).border(1.dp, Luv.line, tile),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(R.drawable.ic_heart), contentDescription = null,
                    tint = Luv.heart, modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(Luv.gap))
            LuvHeading("LuvBox", style = Luv.title)
        }
    }

    @Composable
    private fun UpdateCard(offer: UpdateRules.Offer) = LuvCard(glow = 0.1f) {
        LuvHeading("새 버전 " + offer.version)
        if (offer.notes.isNotEmpty()) Text(offer.notes, style = Luv.small, color = Luv.textMuted)
        when (UpdateSession.stage) {
            UpdateSession.FETCHING -> {
                Text("받는 중입니다. ${UpdateSession.percent}%")
                LuvProgress(UpdateSession.percent / 100f)
                LuvButton("받기 취소", { UpdateSession.cancel() }, tone = Tone.Ghost)
            }
            UpdateSession.READY -> {
                Text(
                    "새 버전을 받았습니다. ‘설치’를 누르면 폰의 설치 화면이 열립니다. " +
                        "폰이 이 앱에서의 설치를 허용할지 물으면 허용해 주세요. 설정과 기록은 그대로 남습니다.",
                    color = Luv.textMuted
                )
                // Worth noticing, beside the screen's own main action.
                LuvButton("설치", { installUpdate() }, tone = Tone.Soft, enabled = !run.running)
                if (run.running) Text("저장이 끝난 뒤 설치할 수 있습니다.", style = Luv.small, color = Luv.textFaint)
            }
            else -> {
                LuvButton("새 버전 받기", { UpdateSession.fetch(applicationContext) }, tone = Tone.Soft)
                Text("크기 약 ${(offer.size + 524_288) / 1_048_576}MB", style = Luv.small, color = Luv.textFaint)
            }
        }
        if (UpdateSession.problem.isNotEmpty()) {
            Text(UpdateSession.problem, color = Luv.error)
            LuvButton("받는 곳 열기", { openPage(UpdateRules.PAGE) }, tone = Tone.Ghost)
        }
    }

    @Composable
    private fun StorageCard() = LuvCard {
        LuvHeading("저장 권한")
        Text(
            "폰의 폴더에 저장하려면 파일 접근을 한 번 허용해 주세요. LuvBox는 고른 저장 폴더만 사용합니다.",
            color = Luv.textMuted
        )
        LuvButton("허용하러 가기", { requestStorageAccess() }, tone = Tone.Primary)
    }

    @Composable
    private fun AccountCard() = LuvCard {
        LuvHeading("X 계정")
        val free = !accountBusy && !run.running && sharing.isEmpty()
        // One line for every state: a screen reader tells a line that changes, not one that is new.
        Text(
            when {
                accountBusy && loggingOut -> "로그아웃하는 중입니다."
                accountBusy -> "로그인을 연결하는 중입니다."
                handle.isEmpty() -> "로그인하면 내 좋아요 목록을 읽어 저장할 수 있습니다."
                else -> "@$handle 계정으로 연결했습니다."
            },
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (handle.isEmpty()) Luv.textMuted else Luv.text
        )
        if (accountBusy) LuvProgress(null)
        if (handle.isEmpty()) {
            LuvButton(
                "X 로그인", { login.launch(Intent(this@MainActivity, LoginActivity::class.java)) },
                // Of the steps still to do, the first is the one lit.
                tone = if (storageAllowed) Tone.Primary else Tone.Soft, enabled = free
            )
        } else {
            if (loginExpired) Text("로그인이 만료됐습니다. 다시 로그인해 주세요.", color = Luv.error)
            Row(horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
                if (loginExpired) {
                    LuvButton(
                        "다시 로그인", { login.launch(Intent(this@MainActivity, LoginActivity::class.java)) },
                        tone = Tone.Primary, enabled = free
                    )
                }
                LuvButton("로그아웃", { askingLogout = true }, enabled = free)
            }
        }
    }

    @Composable
    private fun SettingsCard() = LuvCard(spacing = Luv.gapSmall) {
        val free = !run.running
        LuvHeading("저장 설정")
        LuvLabel("폴더 구성")
        LuvChoices(listOf("flat" to "한 폴더", "author" to "작성자별", "date" to "저장일별"), folderMode, free) { folderMode = it }
        LuvLabel("목록 확인 범위", Modifier.padding(top = Luv.gapSmall))
        LuvChoices(listOf("quick" to "새 좋아요만", "full" to "전체 목록"), scanMode, free) { scanMode = it }
        Spacer(Modifier.size(Luv.gapTiny))
        LuvToggle("동영상 저장", includeVideos, { includeVideos = it }, free)
        LuvToggle("움직이는 GIF 저장", includeGifs, { includeGifs = it }, free)
        if (includeGifs) {
            LuvLabel("움직이는 GIF 저장 형식")
            LuvChoices(listOf("gif" to "GIF", "mp4" to "원본 MP4"), gifFormat, free) { gifFormat = it }
            if (gifFormat == "gif") {
                LuvLabel("GIF 크기", Modifier.padding(top = Luv.gapSmall))
                LuvChoices(
                    listOf("original" to "원본 크기", "720" to "보통 크기", "480" to "작은 크기"), gifSize, free
                ) { gifSize = it }
            }
        }
        val limit = "동영상·GIF 크기 제한 (MB, 0은 제한 없음)"
        // Read out once, as the name of the field under it.
        LuvLabel(limit, Modifier.padding(top = Luv.gapSmall).clearAndSetSemantics {})
        val focus = LocalFocusManager.current
        OutlinedTextField(
            value = maxVideoMb,
            onValueChange = { text -> maxVideoMb = text.filter { it.isDigit() }.take(6) },
            enabled = free,
            singleLine = true,
            textStyle = Luv.body,
            shape = RoundedCornerShape(Luv.radiusControl),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            colors = luvFieldColors(),
            modifier = Modifier.width(180.dp).semantics { contentDescription = limit }
        )
    }

    /** Why no other folder can be taken now, or null. */
    private fun folderBlocked(): String? = when {
        !storageAllowed -> "폴더를 바꾸려면 먼저 저장 권한을 허용해 주세요."
        run.running -> "저장하는 중에는 폴더를 바꿀 수 없습니다."
        repairing || accountBusy || folderBusy || sharing.isNotEmpty() -> "다른 작업이 끝난 뒤에 바꿀 수 있습니다."
        else -> null
    }

    @Composable
    private fun FolderCard() = LuvCard {
        LuvHeading("저장 위치")
        if (folderBusy) {
            // The engine checks the folder and takes the records along: with many records that takes a while.
            Column(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(Luv.gapTiny)
            ) {
                val same = pendingFolder == prefs.outputFolder().absolutePath
                Text(if (same) "저장 폴더를 다시 만드는 중입니다." else "저장 폴더를 바꾸는 중입니다.")
                if (!same) Text(Folders.label(java.io.File(pendingFolder)), style = Luv.small, color = Luv.textMuted)
            }
            LuvProgress(null)
        } else {
            Text(folderLabel, color = Luv.textMuted)
        }
        val free = !run.running && !repairing && !accountBusy && !folderBusy && sharing.isEmpty() && storageAllowed
        Row(horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
            LuvButton("폴더 선택", { choosingFolder = true }, enabled = free)
            if (!folderIsDefault) {
                LuvButton(
                    "기본 폴더로", { pickedFolder = Prefs.defaultFolder().absolutePath }, tone = Tone.Ghost, enabled = free
                )
            }
        }
        if (!storageAllowed) {
            Text("폴더를 바꾸려면 먼저 저장 권한을 허용해 주세요.", style = Luv.small, color = Luv.textFaint)
        }
        // The same words as the PC's buttons: the records of the PC and the phone, through this folder.
        val canShare = free && handle.isNotEmpty()
        // With large letters the second button goes to a line of its own rather than breaking its name.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall), verticalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
            LuvButton("기록 내보내기", { startShare(ShareRules.EXPORT) }, tone = Tone.Ghost, enabled = canShare)
            LuvButton("기록 가져오기", { startShare(ShareRules.IMPORT) }, tone = Tone.Ghost, enabled = canShare)
        }
        when {
            sharing.isNotEmpty() -> {
                Text(
                    ShareRules.working(sharing), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = Luv.small, color = Luv.textMuted
                )
                LuvProgress(null)
            }
            shareNote.isNotEmpty() -> Text(
                shareNote, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = Luv.small, color = if (shareOk) Luv.textMuted else Luv.notice
            )
            handle.isEmpty() && storageAllowed -> Text(ShareRules.BEFORE_LOGIN, style = Luv.small, color = Luv.textFaint)
        }
    }

    /** The daily save in a few lines, on the save screen; a tap on the card opens its settings. */
    @Composable
    private fun ScheduleSummary() = LuvCard(
        spacing = Luv.gapSmall, clickLabel = "자동 저장 설정 열기",
        onClick = {
            showSchedule = true
            showTab(TAB_SETTINGS)
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LuvHeading("자동 저장", Modifier.weight(1f))
            Text(
                ScheduleRules.summary(scheduleOn, scheduleMinute), style = Luv.small, fontWeight = FontWeight.Bold,
                color = if (scheduleOn) Luv.accentText else Luv.textFaint
            )
            Text("›", Modifier.padding(start = Luv.gapSmall).clearAndSetSemantics {}, style = Luv.section, color = Luv.textFaint)
        }
        if (scheduleOn) {
            val conditions = ScheduleRules.conditions(scheduleCharging, scheduleWifi)
            if (conditions.isNotEmpty()) Text(conditions, style = Luv.small, color = Luv.textMuted)
            ScheduleStatus()
        } else {
            Text("매일 정한 시각에 알아서 저장합니다.", style = Luv.small, color = Luv.textMuted)
        }
    }

    @Composable
    private fun ScheduleCard(modifier: Modifier = Modifier) = LuvCard(modifier, spacing = Luv.gapSmall) {
        LuvHeading("자동 저장")
        LuvToggle("매일 자동 저장", scheduleOn, { on ->
            scheduleOn = on
            applySchedule(timeChanged = true)
            val needsAsk = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsAsk) askScheduleNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        })
        if (!scheduleOn) {
            Text("정한 시각에 위 저장 설정대로 저장합니다.", style = Luv.small, color = Luv.textMuted)
            return@LuvCard
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("시각", Modifier.weight(1f))
            LuvButton(ScheduleRules.clock(scheduleMinute), { pickingTime = true })
        }
        LuvToggle("충전 중일 때만", scheduleCharging, { scheduleCharging = it; applySchedule(timeChanged = false) })
        LuvToggle("와이파이일 때만", scheduleWifi, { scheduleWifi = it; applySchedule(timeChanged = false) })
        LuvLabel("결과 알림", Modifier.padding(top = Luv.gapTiny))
        // Only how a result is told; the alarm stays as it is.
        LuvChoices(listOf("new" to "새 파일·문제", "problems" to "문제만", "always" to "매번"), scheduleNotify) {
            scheduleNotify = it
            prefs.scheduleNotify = it
        }
        Spacer(Modifier.size(Luv.gapTiny))
        ScheduleStatus()
    }

    /** When the daily save looks next, what it did last, and what the phone holds it back with. */
    @Composable
    private fun ScheduleStatus() {
        if (!notificationsOn) {
            Text("알림이 꺼져 있어 결과 알림이 오지 않습니다.", style = Luv.small, color = Luv.notice)
            LuvButton("알림 허용", { openNotificationSettings() })
        }
        if (scheduleNext > 0) {
            Text(
                "다음 확인: " + ScheduleRules.moment(
                    java.time.Instant.ofEpochMilli(scheduleNext).atZone(java.time.ZoneId.systemDefault())
                ),
                style = Luv.small, color = Luv.textMuted
            )
        }
        if (scheduleState.at > 0) {
            Text(
                "마지막 결과: " + ScheduleRules.moment(
                    java.time.Instant.ofEpochMilli(scheduleState.at).atZone(java.time.ZoneId.systemDefault())
                ) + " · " + scheduleState.text,
                style = Luv.small, color = if (scheduleState.bad) Luv.error else Luv.textMuted
            )
        }
        if (!scheduleExact) {
            // Android 12 only: without this setting the phone neither keeps the time nor lets the save start.
            Text("폰 설정에서 LuvBox의 알람 사용이 꺼져 있어 제때 실행되지 않습니다.", style = Luv.small, color = Luv.error)
            LuvButton("알람 설정 열기", {
                try {
                    startActivity(
                        Intent("android.settings.REQUEST_SCHEDULE_EXACT_ALARM", Uri.parse("package:$packageName"))
                    )
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "폰의 설정 앱에서 LuvBox의 알람 항목을 열어 주세요.", Toast.LENGTH_LONG).show()
                }
            })
        } else if (scheduleState.hint && scheduleRestricted) {
            Text(
                "폰의 배터리 절약 기능이 자동 저장을 늦추거나 막았습니다. 배터리 설정에서 LuvBox의 사용 제한을 풀면 제때 실행됩니다.",
                style = Luv.small, color = Luv.notice
            )
            LuvButton("배터리 설정 열기", {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "폰의 설정 앱에서 배터리 항목을 열어 주세요.", Toast.LENGTH_LONG).show()
                }
            })
        }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Composable
    private fun TimeDialog() {
        val state = androidx.compose.material3.rememberTimePickerState(
            initialHour = scheduleMinute / 60, initialMinute = scheduleMinute % 60,
            // As the phone itself shows the time.
            is24Hour = android.text.format.DateFormat.is24HourFormat(this)
        )
        LuvDialog(
            "자동 저장 시각", onDismiss = { pickingTime = false },
            confirm = "확인",
            onConfirm = {
                scheduleMinute = state.hour * 60 + state.minute
                pickingTime = false
                applySchedule(timeChanged = true)
            },
            dismiss = "취소"
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                androidx.compose.material3.TimePicker(
                    state = state,
                    colors = androidx.compose.material3.TimePickerDefaults.colors(
                        clockDialColor = Luv.field,
                        clockDialSelectedContentColor = Color.White,
                        clockDialUnselectedContentColor = Luv.text,
                        selectorColor = Luv.accent,
                        containerColor = Color.Transparent,
                        periodSelectorBorderColor = Luv.line,
                        periodSelectorSelectedContainerColor = Luv.accentSoft,
                        periodSelectorUnselectedContainerColor = Color.Transparent,
                        periodSelectorSelectedContentColor = Luv.accentText,
                        periodSelectorUnselectedContentColor = Luv.textMuted,
                        timeSelectorSelectedContainerColor = Luv.accentSoft,
                        timeSelectorUnselectedContainerColor = Luv.field,
                        timeSelectorSelectedContentColor = Luv.accentText,
                        timeSelectorUnselectedContentColor = Luv.text,
                    )
                )
            }
        }
    }

    /** What was saved and what was passed over: the two numbers the card is about. */
    @Composable
    private fun Counts(saved: Int, skipped: Int) {
        Row(
            Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "저장 ${saved}개 · 건너뜀 ${skipped}개" },
            horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall)
        ) {
            for ((label, count) in listOf("저장" to saved, "건너뜀" to skipped)) {
                val well = RoundedCornerShape(Luv.radiusControl)
                Column(
                    Modifier.weight(1f).clip(well).background(Luv.well).border(1.dp, Luv.line, well)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(label, style = Luv.caption, color = Luv.textMuted)
                    // A long count is drawn smaller instead of losing its last digits.
                    BasicText(
                        "%,d".format(count), style = Luv.display.copy(color = Luv.text), maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = Luv.display.fontSize, stepSize = 1.sp)
                    )
                }
            }
        }
    }

    /** The save itself: where it stands while it runs, what the last one did, and the one button that starts it. */
    @Composable
    private fun RunCard() = LuvCard(glow = 0.14f, spacing = Luv.gap) {
        if (run.running) {
            Column {
                Text(
                    if (stopping) "중지하는 중입니다." else "저장하는 중입니다.",
                    Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = Luv.section
                )
                if (!stopping) Text("화면을 닫아도 계속됩니다.", style = Luv.small, color = Luv.textMuted)
            }
            // Why a save set to look at new likes only goes through the whole list this time.
            if (fullCheck.isNotEmpty() && !stopping) Text(fullCheck, style = Luv.small, color = Luv.notice)
            Counts(run.saved, run.skipped)
            LuvProgress(if (total > 0) downloaded.toFloat() / total else null)
            if (run.name.isNotEmpty()) {
                Text(
                    run.name, style = Luv.caption, color = Luv.textFaint,
                    maxLines = 1, overflow = TextOverflow.MiddleEllipsis
                )
            }
            LuvButton(
                "중지", { EngineService.requestStop(this@MainActivity) }, Modifier.fillMaxWidth(),
                enabled = !stopping, large = true
            )
            return@LuvCard
        }
        val ready = handle.isNotEmpty() && storageAllowed && !accountBusy && !repairing && !folderBusy && sharing.isEmpty()
        if (run.message.isNotEmpty()) {
            // A repair saves nothing; its result has no counts to show.
            if (run.status != REPAIRED) {
                Text("마지막 저장", style = Luv.small, color = Luv.textMuted)
                Counts(run.saved, run.skipped)
            }
            Text(
                run.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (run.status == "error") Luv.error else Luv.text
            )
        } else {
            Column {
                LuvHeading("저장")
                Text(
                    "좋아요한 사진과 동영상을 받아 옵니다. 이미 저장한 것은 다시 받지 않습니다.",
                    style = Luv.small, color = Luv.textMuted
                )
            }
        }
        if (run.repair || repairing) {
            if (repairing) {
                Text("기록을 복구하는 중입니다.", color = Luv.textMuted)
                LuvProgress(null)
            } else if (!run.message.contains("기록 복구")) {
                // The save's own message, shown above, says the same when the save found the damage.
                Text("저장 기록이 손상되어 복구가 필요합니다. 사진과 영상은 그대로 있습니다.", color = Luv.notice)
            }
            LuvButton(
                "기록 복구", { startRepair() }, tone = Tone.Soft,
                enabled = !repairing && !accountBusy && !folderBusy && sharing.isEmpty()
            )
        }
        if (FolderRules.asksToRemake(run.message, shareNote) && storageAllowed && !prefs.outputFolder().isDirectory) {
            // The folder was deleted, not moved: the same place can simply be made again.
            LuvButton(
                "폴더 다시 만들기", { changeFolder(prefs.outputFolder().absolutePath) },
                enabled = !accountBusy && !repairing && !folderBusy && sharing.isEmpty()
            )
        }
        LuvButton(
            "저장 시작", { onStartPressed() }, Modifier.fillMaxWidth(),
            tone = Tone.Primary, enabled = ready, large = true
        )
        // Why the button cannot be pressed yet. A repair says so above.
        val first = when {
            !storageAllowed -> "먼저 저장 권한을 허용해 주세요."
            accountBusy && loggingOut -> "로그아웃하는 중입니다."
            accountBusy -> "로그인을 연결하는 중입니다. 끝나면 저장할 수 있습니다."
            handle.isEmpty() -> "먼저 X에 로그인해 주세요."
            folderBusy && pendingFolder == prefs.outputFolder().absolutePath ->
                "저장 폴더를 다시 만드는 중입니다. 끝나면 저장할 수 있습니다."
            folderBusy -> "저장 폴더를 바꾸는 중입니다. 끝나면 저장할 수 있습니다."
            sharing.isNotEmpty() -> ShareRules.saveWaits(sharing)
            else -> null
        }
        if (first != null) {
            Text(first, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Luv.small, color = Luv.textMuted)
            // The folder is changed, and records shared, from the settings screen; this is the one sign of it here.
            if (folderBusy || sharing.isNotEmpty()) LuvProgress(null)
        } else if (handle.isNotEmpty()) {
            // Whose likes, and where they go: what matters of the settings, without opening them.
            Text(
                "@$handle · $folderLabel", style = Luv.caption, color = Luv.textFaint,
                maxLines = 1, overflow = TextOverflow.MiddleEllipsis
            )
        }
    }

    @Composable
    private fun MessagesCard() = LuvCard(spacing = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LuvHeading("안내", Modifier.weight(1f))
            // Not while a save runs: its lines are still coming in.
            LuvButton("지우기", { lines.clear() }, tone = Tone.Ghost, compact = true, enabled = !run.running)
        }
        for (line in lines.takeLast(12)) {
            Text(line, style = Luv.small, color = Luv.textMuted)
        }
    }

    @Composable
    private fun AboutCard() = LuvCard {
        LuvHeading("앱 정보")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("버전", Modifier.weight(1f), color = Luv.textMuted)
            Text(BuildConfig.VERSION_NAME)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
            LuvButton("사용 안내", { openPage(GUIDE) })
            LuvButton("오픈소스 라이선스", { showingNotices = true })
        }
    }

    companion object {
        private const val START_GRACE_MS = 15_000L
        private const val ACCOUNT_WAIT_MS = 8_000L
        private const val REPAIRED = "repaired"
        private const val GUIDE = "https://github.com/" + UpdateRules.REPOSITORY + "#readme"
        private const val STATE_TAB = "tab"
        private const val TAB_SAVE = 0
        private const val TAB_RECENT = 1
        private const val TAB_RECORDS = 2
        private const val TAB_SETTINGS = 3
        private val PAGE_WIDTH = 600.dp
        private val TABS = listOf("저장", "최근 저장", "기록", "설정")
        private val TAB_ICONS = listOf(
            R.drawable.ic_nav_save, R.drawable.ic_nav_recent, R.drawable.ic_nav_records, R.drawable.ic_nav_settings
        )

        /**
         * What a notification opens: the app as it was left, the way its icon does,
         * and never a second copy of this screen over the first.
         */
        fun resume(context: android.content.Context): Intent =
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }
}

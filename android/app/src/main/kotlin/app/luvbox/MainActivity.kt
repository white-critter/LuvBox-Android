package app.luvbox

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The app's screen: saving (access, login, settings, the save itself), recent files, and records. */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var receiver: BroadcastReceiver? = null

    private var storageAllowed by mutableStateOf(false)
    private var handle by mutableStateOf("")
    private var loginExpired by mutableStateOf(false)
    private var accountBusy by mutableStateOf(false)
    private var run by mutableStateOf(RunState())
    private var stopping by mutableStateOf(false)
    private var startedAt = 0L
    private var downloaded by mutableStateOf(0L)
    private var total by mutableStateOf(0L)
    private var folderMode by mutableStateOf("flat")
    private var scanMode by mutableStateOf("full")
    private var includeVideos by mutableStateOf(true)
    private var includeGifs by mutableStateOf(true)
    private var notices by mutableStateOf<String?>(null)
    private var gifFormat by mutableStateOf("gif")
    private var gifSize by mutableStateOf("original")
    private var maxVideoMb by mutableStateOf("200")
    private val lines = mutableStateListOf<String>()
    private var tab by mutableIntStateOf(0)
    /** Goes up whenever the lists of the other tabs should be read again. */
    private var refresh by mutableIntStateOf(0)
    private var repairing by mutableStateOf(false)
    /** Where saves go, as shown; the folder picked and waiting for a yes; a change under way. */
    private var folderLabel by mutableStateOf("")
    private var folderIsDefault by mutableStateOf(true)
    private var pickedFolder by mutableStateOf<String?>(null)
    private var folderBusy by mutableStateOf(false)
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
    private var scheduleReceiver: BroadcastReceiver? = null
    private val askScheduleNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        startSave()
    }
    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        storageAllowed = hasStorageAccess()
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@registerForActivityResult
        val path = Folders.picked(this, tree)
        when {
            path == null -> addLine(FolderRules.NOT_PICKABLE)
            path != prefs.outputFolder().absolutePath -> pickedFolder = path
        }
    }
    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val extras = result.data?.extras
        if (result.resultCode == RESULT_OK && extras != null) {
            accountBusy = true
            EngineService.start(this, EngineService.ACTION_LOGIN, extras)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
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
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && savedInstanceState == null && intent.getBooleanExtra("check", false)) {
            EngineService.start(this, EngineService.ACTION_CHECK)
        }
        if (debuggable) intent.getStringExtra("update_source")?.let { Updates.testSource = it }
    }

    private fun installUpdate() {
        if (!UpdateSession.install(this)) UpdateSession.problem = Updates.NO_INSTALLER
    }

    private fun openUpdatePage() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateRules.PAGE)))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "이 주소를 열 수 있는 앱을 찾지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        storageAllowed = hasStorageAccess()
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
        if (!run.running) stopping = false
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
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun showFolder() {
        folderLabel = Folders.label(prefs.outputFolder())
        folderIsDefault = prefs.outputFolder() == Prefs.defaultFolder()
    }

    /** The person said yes to another folder: the engine checks it and takes the records along. */
    private fun changeFolder(path: String) {
        if (run.running || repairing || accountBusy || folderBusy) return
        folderBusy = true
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
        if (run.running || repairing || folderBusy || handle.isEmpty() || !storageAllowed) return
        Folders.problem(prefs.outputFolder())?.let {
            // A card that was taken out: nothing is started, and nothing is made in its place.
            tab = 0
            addLine(it)
            return
        }
        saveSettings()
        tab = 0
        lines.clear()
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
        if (run.running || repairing || folderBusy) return
        repairing = true
        EngineService.start(
            this, EngineService.ACTION_REPAIR,
            Bundle().apply { putString(EngineService.EXTRA_SETTINGS, prefs.jobSettings()) }
        )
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
                "log" -> addLine(event.optString("message"))
                "authentication" -> if (event.optString("auth_state") == "reconnect_required") loginExpired = true
                "finished" -> {
                    run = RunState(
                        false, event.optInt("saved"), event.optInt("skipped"),
                        event.optString("status"), event.optString("message"),
                        repair = event.optBoolean("catalog_damaged")
                    )
                    startedAt = 0
                    stopping = false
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
                addLine("다른 작업이 끝나는 중입니다. 잠시 후 다시 눌러 주세요.")
                refreshRun()
            }
            "login" -> {
                accountBusy = false
                val result = JSONObject(body)
                if (result.optBoolean("ok")) {
                    handle = result.optString("handle")
                    prefs.handle = handle
                    loginExpired = false
                    // The last save's "login expired" note is answered by this login.
                    RunState.write(this, RunState.read(this).copy(auth = ""))
                    LoginActivity.forgetBrowserLogin()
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
                    LoginActivity.forgetBrowserLogin()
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
                addLine(body.ifEmpty { EngineService.FAILED })
                refreshRun()
            }
        }
    }

    private fun addLine(text: String) {
        if (text.isBlank()) return
        lines += text
        while (lines.size > 60) lines.removeAt(0)
    }

    @Composable
    private fun Screen() {
        MaterialTheme(colorScheme = Colors) {
            Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
                Column {
                    Text("LuvBox", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp))
                    TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
                        TABS.forEachIndexed { index, title ->
                            Tab(selected = tab == index, onClick = { showTab(index) }, text = { Text(title) })
                        }
                    }
                    when (tab) {
                        1 -> RecentScreen(jobSettings, refresh, onOpen = { openFile(it) }, onDamaged = { needRepair() })
                        2 -> RecordsScreen(
                            jobSettings, run.running, refresh,
                            canRetry = !run.running && !repairing && !accountBusy && !folderBusy &&
                                handle.isNotEmpty() && storageAllowed,
                            onRetry = { startSave(it) }
                        )
                        else -> SaveTab()
                    }
                }
                pickedFolder?.let { path ->
                    AlertDialog(
                        onDismissRequest = { pickedFolder = null },
                        title = { Text("저장 폴더 변경") },
                        text = {
                            Text(
                                "앞으로 ‘" + Folders.label(java.io.File(path)) + "’에 저장할까요?\n\n" +
                                    "이미 저장한 파일은 옮기지 않고 그대로 둡니다. 이미 저장한 것을 다시 받지도 않습니다."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { pickedFolder = null; changeFolder(path) }) { Text("변경") }
                        },
                        dismissButton = { TextButton(onClick = { pickedFolder = null }) { Text("취소") } },
                    )
                }
                notices?.let { text ->
                    AlertDialog(
                        onDismissRequest = { notices = null },
                        confirmButton = { TextButton(onClick = { notices = null }) { Text("닫기") } },
                        title = { Text("오픈소스 라이선스") },
                        text = {
                            Text(text, style = MaterialTheme.typography.bodySmall,
                                 modifier = Modifier.verticalScroll(rememberScrollState()))
                        },
                    )
                }
            }
        }
        // While a save runs, the other tabs follow it.
        LaunchedEffect(run.running, tab) {
            while (run.running && tab != 0) {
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
        if (index != 0 && !run.running) saveSettings()
        tab = index
        refresh++
    }

    @Composable
    private fun SaveTab() {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("X에서 좋아요한 사진과 동영상을 폰에 저장합니다.", style = MaterialTheme.typography.bodyMedium)
            UpdateSession.offer?.let { UpdateCard(it) }
            if (!storageAllowed) StorageCard()
            AccountCard()
            SettingsCard()
            ScheduleCard()
            RunCard()
            if (lines.isNotEmpty()) MessagesCard()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "버전 " + BuildConfig.VERSION_NAME, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = { notices = assets.open("open-source-notices.txt").bufferedReader().use { it.readText() } }) {
                    Text("오픈소스 라이선스")
                }
            }
        }
    }

    @Composable
    private fun Section(title: String, content: @Composable () -> Unit) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                content()
            }
        }
    }

    @Composable
    private fun UpdateCard(offer: UpdateRules.Offer) = Section("새 버전 " + offer.version) {
        if (offer.notes.isNotEmpty()) Text(offer.notes, style = MaterialTheme.typography.bodyMedium)
        when (UpdateSession.stage) {
            UpdateSession.FETCHING -> {
                Text("받는 중입니다. ${UpdateSession.percent}%")
                LinearProgressIndicator(progress = { UpdateSession.percent / 100f }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { UpdateSession.cancel() }) { Text("받기 취소") }
            }
            UpdateSession.READY -> {
                Text(
                    "새 버전을 받았습니다. ‘설치’를 누르면 폰의 설치 화면이 열립니다. " +
                        "폰이 이 앱에서의 설치를 허용할지 물으면 허용해 주세요. 설정과 기록은 그대로 남습니다."
                )
                Button(onClick = { installUpdate() }, enabled = !run.running, modifier = Modifier.fillMaxWidth()) {
                    Text("설치")
                }
                if (run.running) {
                    Text(
                        "저장이 끝난 뒤 설치할 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> {
                Button(onClick = { UpdateSession.fetch(applicationContext) }, modifier = Modifier.fillMaxWidth()) { Text("새 버전 받기") }
                Text(
                    "크기 약 ${(offer.size + 524_288) / 1_048_576}MB",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (UpdateSession.problem.isNotEmpty()) {
            Text(UpdateSession.problem, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { openUpdatePage() }) { Text("받는 곳 열기") }
        }
    }

    @Composable
    private fun StorageCard() = Section("저장 권한") {
        Text(
            "폰의 폴더에 저장하려면 ‘모든 파일에 대한 접근’을 한 번 허용해 주세요. " +
                "LuvBox는 고른 저장 폴더만 사용합니다."
        )
        Button(onClick = { requestStorageAccess() }) { Text("허용하러 가기") }
    }

    @Composable
    private fun AccountCard() = Section("X 계정") {
        if (handle.isEmpty()) {
            Text(if (accountBusy) "로그인을 연결하는 중입니다." else "로그인하면 내 좋아요 목록을 읽어 저장할 수 있습니다.")
            Button(
                onClick = { login.launch(Intent(this, LoginActivity::class.java)) },
                enabled = !accountBusy && !run.running
            ) { Text("X 로그인") }
        } else {
            Text("@$handle 계정으로 연결했습니다.")
            if (loginExpired) {
                Text("로그인이 만료됐습니다. 다시 로그인해 주세요.", color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loginExpired) {
                    Button(
                        onClick = { login.launch(Intent(this@MainActivity, LoginActivity::class.java)) },
                        enabled = !accountBusy && !run.running
                    ) { Text("다시 로그인") }
                }
                OutlinedButton(
                    onClick = {
                        accountBusy = true
                        EngineService.start(this@MainActivity, EngineService.ACTION_LOGOUT)
                    },
                    enabled = !accountBusy && !run.running
                ) { Text("로그아웃") }
            }
        }
    }

    @Composable
    private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
        FilterChip(selected = selected, onClick = onClick, enabled = !run.running, label = { Text(label) })
    }

    @Composable
    private fun SettingsCard() = Section("저장 설정") {
        Text("폴더 구성", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("한 폴더", folderMode == "flat") { folderMode = "flat" }
            Choice("작성자별", folderMode == "author") { folderMode = "author" }
            Choice("저장일별", folderMode == "date") { folderMode = "date" }
        }
        Text("목록 확인 범위", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("새 좋아요만", scanMode == "quick") { scanMode = "quick" }
            Choice("전체 목록", scanMode == "full") { scanMode = "full" }
        }
        Toggle("동영상 저장", includeVideos) { includeVideos = it }
        Toggle("움직이는 GIF 저장", includeGifs) { includeGifs = it }
        if (includeGifs) {
            Text("움직이는 GIF 저장 형식", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("GIF", gifFormat == "gif") { gifFormat = "gif" }
                Choice("원본 MP4", gifFormat == "mp4") { gifFormat = "mp4" }
            }
            if (gifFormat == "gif") {
                Text("GIF 크기", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("원본 크기", gifSize == "original") { gifSize = "original" }
                    Choice("최대 720px", gifSize == "720") { gifSize = "720" }
                    Choice("최대 480px", gifSize == "480") { gifSize = "480" }
                }
            }
        }
        OutlinedTextField(
            value = maxVideoMb,
            onValueChange = { text -> maxVideoMb = text.filter { it.isDigit() }.take(6) },
            enabled = !run.running,
            singleLine = true,
            label = { Text("동영상·GIF 크기 제한 (MB, 0은 제한 없음)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Text("저장 위치", style = MaterialTheme.typography.labelLarge)
        Text(if (folderBusy) "저장 폴더를 바꾸는 중입니다." else folderLabel, style = MaterialTheme.typography.bodyMedium)
        val free = !run.running && !repairing && !accountBusy && !folderBusy && storageAllowed
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = free) { Text("폴더 선택") }
            if (!folderIsDefault) {
                TextButton(
                    onClick = { pickedFolder = Prefs.defaultFolder().absolutePath }, enabled = free
                ) { Text("기본 폴더로") }
            }
        }
        if (!storageAllowed) {
            Text(
                "폴더를 바꾸려면 먼저 저장 권한을 허용해 주세요.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    @Composable
    private fun ScheduleCard() = Section("자동 저장") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("매일 자동 저장", Modifier.weight(1f))
            Switch(checked = scheduleOn, onCheckedChange = { on ->
                scheduleOn = on
                applySchedule(timeChanged = true)
                val needsAsk = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needsAsk) askScheduleNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            })
        }
        if (!scheduleOn) {
            Text(
                "정한 시각에 위 저장 설정대로 저장합니다.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Section
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("시각", Modifier.weight(1f))
            OutlinedButton(onClick = { pickingTime = true }) { Text(ScheduleRules.clock(scheduleMinute)) }
        }
        ScheduleToggle("충전 중일 때만", scheduleCharging) { scheduleCharging = it; applySchedule(timeChanged = false) }
        ScheduleToggle("와이파이일 때만", scheduleWifi) { scheduleWifi = it; applySchedule(timeChanged = false) }
        Text("결과 알림", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in listOf("new" to "새 파일·문제", "problems" to "문제만", "always" to "매번")) {
                FilterChip(
                    selected = scheduleNotify == value, // Only how a result is told; the alarm stays as it is.
                    onClick = { scheduleNotify = value; prefs.scheduleNotify = value },
                    label = { Text(label) }
                )
            }
        }
        if (scheduleNext > 0) {
            Text(
                "다음 확인: " + ScheduleRules.moment(
                    java.time.Instant.ofEpochMilli(scheduleNext).atZone(java.time.ZoneId.systemDefault())
                ),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (scheduleState.at > 0) {
            Text(
                "마지막 결과: " + ScheduleRules.moment(
                    java.time.Instant.ofEpochMilli(scheduleState.at).atZone(java.time.ZoneId.systemDefault())
                ) + " · " + scheduleState.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (scheduleState.bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!scheduleExact) {
            // Android 12 only: without this setting the phone neither keeps the time nor lets the save start.
            Text(
                "폰 설정에서 LuvBox의 알람 사용이 꺼져 있어 제때 실행되지 않습니다.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
            OutlinedButton(onClick = {
                try {
                    startActivity(
                        Intent("android.settings.REQUEST_SCHEDULE_EXACT_ALARM", Uri.parse("package:$packageName"))
                    )
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "폰의 설정 앱에서 LuvBox의 알람 항목을 열어 주세요.", Toast.LENGTH_LONG).show()
                }
            }) { Text("알람 설정 열기") }
        } else if (scheduleState.hint && scheduleRestricted) {
            Text(
                "폰의 배터리 절약 기능이 자동 저장을 늦추거나 막았습니다. 배터리 설정에서 LuvBox의 사용 제한을 풀면 제때 실행됩니다.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "폰의 설정 앱에서 배터리 항목을 열어 주세요.", Toast.LENGTH_LONG).show()
                }
            }) { Text("배터리 설정 열기") }
        }
        if (pickingTime) TimeDialog()
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Composable
    private fun TimeDialog() {
        val state = androidx.compose.material3.rememberTimePickerState(
            initialHour = scheduleMinute / 60, initialMinute = scheduleMinute % 60, is24Hour = false
        )
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("자동 저장 시각") },
            text = { androidx.compose.material3.TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    scheduleMinute = state.hour * 60 + state.minute
                    pickingTime = false
                    applySchedule(timeChanged = true)
                }) { Text("확인") }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("취소") } }
        )
    }

    @Composable
    private fun ScheduleToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }

    @Composable
    private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = onChange, enabled = !run.running)
        }
    }

    @Composable
    private fun RunCard() = Section("저장") {
        if (run.running) {
            Text(if (stopping) "중지하는 중입니다." else "저장하는 중입니다. 화면을 닫아도 계속됩니다.")
            Text("저장 ${run.saved}개 · 건너뜀 ${run.skipped}개", fontWeight = FontWeight.SemiBold)
            if (run.name.isNotEmpty()) {
                Text(run.name, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            if (total > 0) {
                LinearProgressIndicator(
                    progress = { (downloaded.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            OutlinedButton(onClick = { EngineService.requestStop(this@MainActivity) }, enabled = !stopping) {
                Text("중지")
            }
        } else {
            if (run.message.isNotEmpty()) {
                // A repair saves nothing; its result has no counts to show.
                if (run.status != REPAIRED) {
                    Text("저장 ${run.saved}개 · 건너뜀 ${run.skipped}개", fontWeight = FontWeight.SemiBold)
                }
                Text(
                    run.message,
                    color = if (run.status == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
            }
            if (run.repair || repairing) {
                if (repairing) {
                    Text("기록을 복구하는 중입니다.")
                } else if (!run.message.contains("기록 복구")) {
                    // The save's own message, shown above, says the same when the save found the damage.
                    Text("저장 기록이 손상되어 복구가 필요합니다. 사진과 영상은 그대로 있습니다.")
                }
                OutlinedButton(onClick = { startRepair() }, enabled = !repairing, modifier = Modifier.fillMaxWidth()) {
                    Text("기록 복구")
                }
            }
            val ready = handle.isNotEmpty() && storageAllowed && !accountBusy && !repairing && !folderBusy
            if (run.message.startsWith(MISSING_FOLDER) && storageAllowed && !prefs.outputFolder().isDirectory) {
                // The folder was deleted, not moved: the same place can simply be made again.
                OutlinedButton(
                    onClick = { changeFolder(prefs.outputFolder().absolutePath) },
                    enabled = !accountBusy && !repairing && !folderBusy, modifier = Modifier.fillMaxWidth()
                ) { Text("폴더 다시 만들기") }
            }
            Button(onClick = { onStartPressed() }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                Text("저장 시작")
            }
            if (!ready && !accountBusy) {
                Text(
                    if (!storageAllowed) "먼저 저장 권한을 허용해 주세요." else "먼저 X에 로그인해 주세요.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun MessagesCard() = Section("안내") {
        for (line in lines.takeLast(12)) {
            Text(line, style = MaterialTheme.typography.bodySmall)
        }
        if (!run.running) {
            Row {
                Spacer(Modifier.width(0.dp).weight(1f))
                TextButton(onClick = { lines.clear() }) { Text("지우기") }
            }
        }
    }

    companion object {
        private const val START_GRACE_MS = 15_000L
        private const val ACCOUNT_WAIT_MS = 8_000L
        private const val REPAIRED = "repaired"
        private const val MISSING_FOLDER = "저장 폴더를 찾을 수 없습니다"
        private val TABS = listOf("저장", "최근 저장", "기록")
        private val Colors = lightColorScheme(
            primary = Color(0xFFD6336C),
            onPrimary = Color.White,
            secondaryContainer = Color(0xFFFFE3EC),
            onSecondaryContainer = Color(0xFF5C1230),
            background = Color(0xFFFFF7F9),
            surface = Color.White,
            surfaceVariant = Color(0xFFFBEAF0),
            error = Color(0xFFB3261E),
        )
    }
}

package app.luvbox

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray?.rows(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

/**
 * Pages are read one after another while a save may be adding rows, so a row can
 * slide from one page into the next; a list must not show (or key) it twice.
 */
private fun List<JSONObject>.once(): List<JSONObject> = distinctBy { it.optString("key") }

/** The files saved last, as small pictures; a tap opens one in the phone's own viewer. */
@Composable
fun RecentScreen(settings: String, refresh: Int, onOpen: (String) -> Unit, onDamaged: () -> Unit) {
    val context = LocalContext.current
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(settings, refresh) {
        val found = Records.read(context, "recent", settings, 90)
        rows = found.optJSONArray("rows").rows()
        error = found.optString("error")
        if (found.optBoolean("damaged")) onDamaged()
    }
    val shown = rows
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (error.isNotEmpty() || shown == null || shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    when {
                        error.isNotEmpty() -> error
                        shown == null -> "불러오는 중입니다."
                        else -> "아직 저장한 파일이 없습니다. ‘저장’에서 ‘저장 시작’을 눌러 보세요."
                    },
                    color = if (error.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(shown ?: emptyList(), key = { it.optString("path") }) { row ->
            val path = row.optString("path")
            val kind = row.optString("kind")
            val picture by produceState<Bitmap?>(null, path) { value = Thumbs.load(path) }
            Box(
                Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onOpen(path) }
            ) {
                picture?.let {
                    Image(
                        it.asImageBitmap(), contentDescription = row.optString("author") + " " + row.optString("when"),
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                    )
                }
                val badge = when (kind) {
                    "video" -> "영상"
                    "animated_gif" -> "GIF"
                    else -> ""
                }
                if (badge.isNotEmpty()) {
                    Text(
                        badge, color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                            .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

/** Media a save could not store (with another try) and the list of past saves. */
@Composable
fun RecordsScreen(settings: String, saving: Boolean, refresh: Int, canRetry: Boolean, onRetry: (List<String>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var unsaved by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var unsavedInfo by remember { mutableStateOf(JSONObject()) }
    var runs by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var runsInfo by remember { mutableStateOf(JSONObject()) }
    var loaded by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    var asking by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var clearing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var noticeBad by remember { mutableStateOf(false) }

    // Takes rows off the list; the files and what a later save does stay as they are.
    fun forget(function: String, vararg arguments: Any) {
        if (removing) return
        removing = true
        scope.launch {
            val done = Records.read(context, function, settings, *arguments)
            noticeBad = done.optString("error").isNotEmpty()
            notice = if (noticeBad) done.optString("error") else "목록에서 지웠습니다. 저장된 파일에는 영향이 없습니다."
            removing = false
            reload++
        }
    }

    LaunchedEffect(settings, refresh, saving, reload) {
        // Read again as far as the lists were open, so "more" stays open after a refresh.
        val unsavedPages = unsavedInfo.optInt("page")
        val runPages = runsInfo.optInt("page")
        var info = Records.read(context, "unsaved", settings, 0)
        var rows = info.optJSONArray("rows").rows()
        for (page in 1..unsavedPages) {
            if (page >= info.optInt("pages")) break
            info = Records.read(context, "unsaved", settings, page)
            rows = rows + info.optJSONArray("rows").rows()
        }
        unsaved = rows.once()
        unsavedInfo = info
        info = Records.read(context, "runs", settings, 0, saving)
        rows = info.optJSONArray("rows").rows()
        for (page in 1..runPages) {
            if (page >= info.optInt("pages")) break
            info = Records.read(context, "runs", settings, page, saving)
            rows = rows + info.optJSONArray("rows").rows()
        }
        runs = rows
        runsInfo = info
        loaded = true
    }

    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("목록을 모두 지울까요?") },
            text = { Text("저장하지 못한 미디어 ${unsavedInfo.optInt("total")}개를 목록에서 지웁니다. 저장된 파일에는 영향이 없습니다.") },
            confirmButton = {
                TextButton(onClick = { clearing = false; forget("forget_all") }) { Text("모두 지우기") }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("취소") } }
        )
    }

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item { Heading("저장하지 못한 미디어", unsavedInfo.optInt("total")) }
        item {
            val retryable = unsavedInfo.optInt("retryable")
            when {
                unsavedInfo.optString("error").isNotEmpty() -> Note(unsavedInfo.optString("error"), bad = true)
                !loaded -> Note("불러오는 중입니다.")
                unsaved.isEmpty() -> Note("저장하지 못한 미디어가 없습니다.")
                // Only files over the size limit are listed, and the limit is as it was.
                retryable == 0 -> Note("‘저장’에서 크기 제한을 올리면 다시 저장할 수 있습니다.")
                else -> Button(
                    enabled = canRetry && retryable > 0 && !asking,
                    onClick = {
                        asking = true
                        scope.launch {
                            val keys = Records.read(context, "retry_targets", settings).optJSONArray("keys")
                            asking = false
                            if (keys != null && keys.length() > 0) onRetry((0 until keys.length()).map { keys.getString(it) })
                        }
                    }
                ) { Text("모두 다시 저장 (${retryable}개)") }
            }
        }
        if (notice.isNotEmpty()) item { Note(notice, bad = noticeBad) }
        if (unsaved.isNotEmpty()) {
            item {
                OutlinedButton(enabled = canRetry && !removing, onClick = { clearing = true }) { Text("모두 지우기") }
            }
        }
        items(unsaved, key = { "u" + it.optString("key") }) { row ->
            Entry {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            listOf(row.optString("kind"), row.optString("author")).filter { it.isNotEmpty() }.joinToString(" · "),
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            row.optString("reason") + " · " + row.optString("when"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (row.optString("detail").isNotEmpty()) {
                            Text(row.optString("detail"), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        if (row.optBoolean("retryable")) {
                            TextButton(enabled = canRetry, onClick = { onRetry(listOf(row.optString("key"))) }) {
                                Text("다시 저장")
                            }
                        }
                        // Not while a save runs: the save is writing this list.
                        TextButton(
                            enabled = canRetry && !removing,
                            onClick = { forget("forget", JSONArray().put(row.optString("key")).toString()) }
                        ) { Text("지우기") }
                    }
                }
            }
        }
        if (unsavedInfo.optInt("page") + 1 < unsavedInfo.optInt("pages")) {
            item {
                More(enabled = !loadingMore) {
                    loadingMore = true
                    scope.launch {
                        val info = Records.read(context, "unsaved", settings, unsavedInfo.optInt("page") + 1)
                        if (info.optString("error").isEmpty()) {
                            unsaved = (unsaved + info.optJSONArray("rows").rows()).once()
                            unsavedInfo = info
                        }
                        loadingMore = false
                    }
                }
            }
        }

        item { Heading("실행 기록", runsInfo.optInt("total")) }
        if (runsInfo.optString("error").isNotEmpty()) {
            item { Note(runsInfo.optString("error"), bad = true) }
        } else if (loaded && runs.isEmpty()) {
            item { Note("아직 저장한 적이 없습니다.") }
        }
        items(runs.size) { index ->
            val row = runs[index]
            Entry(onClick = if (row.optString("log").isNotEmpty()) ({ detail = row }) else null) {
                Row {
                    Text(
                        row.optString("status"), fontWeight = FontWeight.SemiBold,
                        color = when (row.optString("tone")) {
                            "ok" -> MaterialTheme.colorScheme.primary
                            "error" -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                    Text(
                        "  " + listOf(row.optString("when"), row.optString("origin")).filter { it.isNotEmpty() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                Text(row.optString("summary"), style = MaterialTheme.typography.bodyMedium)
                if (row.optString("message").isNotEmpty()) {
                    Text(row.optString("message"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (runsInfo.optInt("page") + 1 < runsInfo.optInt("pages")) {
            item {
                More(enabled = !loadingMore) {
                    loadingMore = true
                    scope.launch {
                        val info = Records.read(context, "runs", settings, runsInfo.optInt("page") + 1, saving)
                        if (info.optString("error").isEmpty()) {
                            runs = runs + info.optJSONArray("rows").rows()
                            runsInfo = info
                        }
                        loadingMore = false
                    }
                }
            }
        }
    }

    detail?.let { row ->
        AlertDialog(
            onDismissRequest = { detail = null },
            confirmButton = { TextButton(onClick = { detail = null }) { Text("닫기") } },
            title = { Text(row.optString("status") + " · " + row.optString("when")) },
            text = {
                Text(row.optString("log"), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState()))
            },
        )
    }
}

@Composable
private fun Heading(title: String, total: Int) {
    Text(
        if (total > 0) "$title ${total}개" else title,
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp)
    )
}

@Composable
private fun Note(text: String, bad: Boolean = false) {
    Text(text, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun More(enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("더 보기") }
}

@Composable
private fun Entry(onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Card(
        (if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
    }
}

package app.luvbox

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
        // Three across on a phone held upright, more where there is room.
        columns = GridCells.Adaptive(minSize = 104.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Luv.pageMargin, vertical = Luv.gapLarge),
        horizontalArrangement = Arrangement.spacedBy(Luv.gapTiny),
        verticalArrangement = Arrangement.spacedBy(Luv.gapTiny)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            LuvTitle(
                "최근 저장",
                Modifier.padding(bottom = Luv.gapSmall),
                if (shown.isNullOrEmpty()) null else "사진을 누르면 폰의 갤러리 앱에서 열립니다."
            )
        }
        if (error.isNotEmpty() || shown == null || shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    error.isNotEmpty() -> Text(error, color = Luv.error)
                    shown == null -> Loading()
                    else -> Text("아직 저장한 파일이 없습니다. ‘저장’에서 ‘저장 시작’을 눌러 보세요.", color = Luv.textMuted)
                }
            }
        }
        items(shown ?: emptyList(), key = { it.optString("path") }) { row ->
            val path = row.optString("path")
            val kind = row.optString("kind")
            val picture by produceState<Bitmap?>(null, path) { value = Thumbs.load(path) }
            val source = remember { MutableInteractionSource() }
            val tile = RoundedCornerShape(Luv.radiusSmall)
            val badge = when (kind) {
                "video" -> "영상"
                "animated_gif" -> "GIF"
                else -> ""
            }
            // The tile has its name from the start, not only once its picture has loaded;
            // the name says what the badge shows, since a named tile's own parts are not read.
            val named = listOf(badge, row.optString("author"), row.optString("when")).filter { it.isNotEmpty() }
                .joinToString(" ").ifEmpty { "저장한 파일" }
            Box(
                Modifier.aspectRatio(1f).clip(tile).background(Luv.well)
                    .luvFocusRing(source, tile)
                    .semantics { contentDescription = named }
                    .clickable(interactionSource = source, indication = ripple(), role = Role.Button) { onOpen(path) }
            ) {
                picture?.let {
                    Image(
                        it.asImageBitmap(), contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                    )
                }
                if (badge.isNotEmpty()) {
                    Text(
                        badge, color = Luv.text, style = Luv.caption, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                            .background(Luv.scrim, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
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
        LuvDialog(
            "목록을 모두 지울까요?", onDismiss = { clearing = false },
            confirm = "모두 지우기", onConfirm = { clearing = false; forget("forget_all") },
            dismiss = "취소", confirmTone = Tone.Danger
        ) {
            Text(
                "저장하지 못한 미디어 ${unsavedInfo.optInt("total")}개를 목록에서 지웁니다. 저장된 파일에는 영향이 없습니다.",
                color = Luv.textMuted
            )
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 600.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Luv.pageMargin, vertical = Luv.gapLarge),
            verticalArrangement = Arrangement.spacedBy(Luv.gapSmall)
        ) {
            item { LuvTitle("기록") }
            item { Heading("저장하지 못한 미디어", unsavedInfo.optInt("total")) }
            item {
                val retryable = unsavedInfo.optInt("retryable")
                when {
                    unsavedInfo.optString("error").isNotEmpty() -> Note(unsavedInfo.optString("error"), bad = true)
                    !loaded -> Loading()
                    unsaved.isEmpty() -> Note("저장하지 못한 미디어가 없습니다.")
                    // Only files over the size limit are listed, and the limit is as it was.
                    retryable == 0 -> Note("‘설정’에서 크기 제한을 올리면 다시 저장할 수 있습니다.")
                    else -> LuvButton(
                        "모두 다시 저장 (${retryable}개)",
                        {
                            asking = true
                            scope.launch {
                                val keys = Records.read(context, "retry_targets", settings).optJSONArray("keys")
                                asking = false
                                if (keys != null && keys.length() > 0) onRetry((0 until keys.length()).map { keys.getString(it) })
                            }
                        },
                        tone = Tone.Primary, enabled = canRetry && retryable > 0 && !asking
                    )
                }
            }
            if (notice.isNotEmpty()) item { Note(notice, bad = noticeBad) }
            if (unsaved.isNotEmpty()) {
                item {
                    LuvButton("모두 지우기", { clearing = true }, tone = Tone.Ghost, enabled = canRetry && !removing)
                }
            }
            items(unsaved, key = { "u" + it.optString("key") }) { row ->
                Entry {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                listOf(row.optString("kind"), row.optString("author")).filter { it.isNotEmpty() }.joinToString(" · "),
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                row.optString("reason") + " · " + row.optString("when"),
                                style = Luv.small, color = Luv.textMuted
                            )
                            if (row.optString("detail").isNotEmpty()) {
                                Text(row.optString("detail"), style = Luv.small, color = Luv.textFaint)
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            if (row.optBoolean("retryable")) {
                                LuvButton(
                                    "다시 저장", { onRetry(listOf(row.optString("key"))) },
                                    tone = Tone.Soft, compact = true, enabled = canRetry
                                )
                            }
                            // Not while a save runs: the save is writing this list.
                            LuvButton(
                                "지우기", { forget("forget", JSONArray().put(row.optString("key")).toString()) },
                                tone = Tone.Ghost, compact = true, enabled = canRetry && !removing
                            )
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

            item { Heading("실행 기록", runsInfo.optInt("total"), Modifier.padding(top = Luv.gap)) }
            if (runsInfo.optString("error").isNotEmpty()) {
                item { Note(runsInfo.optString("error"), bad = true) }
            } else if (loaded && runs.isEmpty()) {
                item { Note("아직 저장한 적이 없습니다.") }
            }
            items(runs.size) { index ->
                val row = runs[index]
                Entry(onClick = if (row.optString("log").isNotEmpty()) ({ detail = row }) else null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val tone = row.optString("tone")
                        Text(
                            row.optString("status"), style = Luv.small, fontWeight = FontWeight.Bold,
                            color = when (tone) {
                                "ok" -> Luv.good
                                "error" -> Luv.error
                                else -> Luv.textMuted
                            },
                            modifier = Modifier
                                .background(
                                    when (tone) {
                                        "ok" -> Luv.goodSoft
                                        "error" -> Luv.errorSoft
                                        else -> Luv.field
                                    },
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                        Text(
                            listOf(row.optString("when"), row.optString("origin")).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = Luv.small, color = Luv.textFaint,
                            // The room left over is this line's: large letters wrap it, not the word after it.
                            modifier = Modifier.weight(1f).padding(horizontal = Luv.gapSmall)
                        )
                        if (row.optString("log").isNotEmpty()) {
                            // The row opens what the save wrote down; this says so.
                            Text("자세히", style = Luv.caption, color = Luv.textFaint, maxLines = 1, softWrap = false)
                        }
                    }
                    Text(row.optString("summary"), modifier = Modifier.padding(top = 4.dp))
                    if (row.optString("message").isNotEmpty()) {
                        Text(row.optString("message"), style = Luv.small, color = Luv.textMuted)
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
    }

    detail?.let { row ->
        LuvDialog(
            row.optString("status") + " · " + row.optString("when"), onDismiss = { detail = null },
            confirm = "닫기", onConfirm = { detail = null }, confirmTone = Tone.Quiet
        ) {
            Text(
                row.optString("log"), style = Luv.caption, color = Luv.textMuted,
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        }
    }
}

@Composable
private fun Heading(title: String, total: Int, modifier: Modifier = Modifier) {
    Row(modifier.padding(top = Luv.gapTiny), verticalAlignment = Alignment.CenterVertically) {
        LuvHeading(title)
        if (total > 0) {
            Text("${total}개", style = Luv.small, color = Luv.accentText, modifier = Modifier.padding(start = Luv.gapSmall))
        }
    }
}

@Composable
private fun Note(text: String, bad: Boolean = false) {
    Text(text, color = if (bad) Luv.error else Luv.textMuted)
}

/** A list still on its way: with many records it takes a moment. */
@Composable
private fun Loading() {
    Column(verticalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
        Note("불러오는 중입니다.")
        LuvProgress(null)
    }
}

@Composable
private fun More(enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        LuvButton("더 보기", onClick, enabled = enabled)
    }
}

/** One row of a list, on a panel of its own. */
@Composable
private fun Entry(onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(Luv.radiusControl + 2.dp)
    val source = remember { MutableInteractionSource() }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Luv.card).border(1.dp, Luv.line, shape)
            .then(
                if (onClick != null) {
                    Modifier.luvFocusRing(source, shape)
                        .clickable(interactionSource = source, indication = ripple(), role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) { content() }
}

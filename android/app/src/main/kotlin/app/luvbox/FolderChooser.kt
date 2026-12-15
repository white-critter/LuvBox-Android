package app.luvbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.launch

/**
 * The app's own folder chooser, a page in place of the tabs: the phone's storage and its cards,
 * one folder at a time. It lists folders only, so a folder full of pictures still opens quickly.
 * ``blocked`` says why no folder can be taken right now; ``current`` is where saves go today.
 */
@Composable
fun FolderChooser(current: String, blocked: String?, onUse: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tops = remember { Folders.tops(context) }
    // null: the list of storages, above their tops.
    var place by remember { mutableStateOf<String?>(FolderRules.start(current, tops) { File(it).isDirectory }) }
    val visited = remember { mutableStateListOf<String?>() }
    var names by remember { mutableStateOf<List<String>?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var made by remember { mutableIntStateOf(0) }

    fun go(to: String?) {
        visited += place
        place = to
    }

    // Back retraces the places seen here, then closes the page; it never leaves the app from here.
    BackHandler { if (visited.isEmpty()) onClose() else place = visited.removeAt(visited.lastIndex) }

    LaunchedEffect(place, made) {
        names = null
        unreadable = false
        val at = place ?: return@LaunchedEffect
        val found = Folders.list(at)
        if (found == null) unreadable = true else names = FolderRules.shown(found, at in tops)
    }

    // Where the person is and the buttons that act on it.
    val where: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(start = Luv.pageMargin, end = Luv.gapSmall, bottom = Luv.gapSmall),
            verticalArrangement = Arrangement.spacedBy(Luv.gapTiny)
        ) {
            // Read out when it changes. One line, shortened in the middle: the folder's own name,
            // at the end, is what ‘이 폴더 사용’ takes.
            Text(
                place?.let { Folders.label(File(it)) } ?: "저장공간을 골라 주세요.",
                Modifier.padding(end = Luv.gapSmall).semantics { liveRegion = LiveRegionMode.Polite },
                style = Luv.small, color = Luv.textMuted, maxLines = 1, overflow = TextOverflow.MiddleEllipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall)) {
                val up = place?.let { FolderRules.parent(it, tops) }
                // Above a top is the list of storages, worth showing only when there is a card.
                LuvButton("위로", { go(up) }, compact = true, enabled = place != null && (up != null || tops.size > 1))
                LuvButton("새 폴더", { naming = true }, compact = true, enabled = place != null && names != null)
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // A low window (a phone on its side, a split screen): what is above the list scrolls with
        // it, so the list keeps room for more than a row.
        val low = maxHeight < 480.dp
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(
                    start = Luv.pageMargin, end = Luv.gapSmall, top = if (low) Luv.gapSmall else Luv.gapLarge,
                    bottom = Luv.gapTiny
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LuvHeading("저장 폴더 고르기", Modifier.weight(1f), style = Luv.title)
                LuvButton("닫기", onClose, tone = Tone.Ghost, compact = true)
            }
            if (!low) where()
            Box(Modifier.fillMaxWidth().height(1.dp).background(Luv.line))
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = Luv.gapSmall)) {
                if (low) item { where() }
                val at = place
                val listed = names
                when {
                    at == null -> items(tops) { top -> FolderRow(Folders.label(File(top))) { go(top) } }
                    unreadable -> item { Note("이 폴더를 읽을 수 없습니다.") }
                    listed == null -> item {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = Luv.pageMargin, vertical = Luv.gapSmall),
                            verticalArrangement = Arrangement.spacedBy(Luv.gapSmall)
                        ) {
                            Text("폴더를 읽는 중입니다.", style = Luv.small, color = Luv.textMuted)
                            LuvProgress(null)
                        }
                    }
                    listed.isEmpty() -> item { Note("안에 폴더가 없습니다.") }
                    else -> items(listed, key = { it }) { name -> FolderRow(name) { go("$at/$name") } }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Luv.line))
            Column(
                Modifier.fillMaxWidth().padding(if (low) Luv.gapSmall else Luv.pageMargin),
                verticalArrangement = Arrangement.spacedBy(Luv.gapSmall)
            ) {
                val at = place
                val hint = when {
                    at == null -> null
                    blocked != null -> blocked
                    !FolderRules.canUse(at, tops) -> "저장공간 맨 위에는 저장할 수 없습니다. 안의 폴더를 골라 주세요."
                    at == current -> "지금 저장하는 폴더입니다."
                    else -> null
                }
                // Read out when it appears: it says why ‘이 폴더 사용’ has just been switched off.
                if (hint != null) {
                    Text(
                        hint, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = Luv.small, color = Luv.textMuted
                    )
                }
                LuvButton(
                    "이 폴더 사용", { at?.let(onUse) }, Modifier.fillMaxWidth(),
                    tone = Tone.Primary, large = true, enabled = at != null && hint == null && !unreadable
                )
            }
        }
    }

    if (naming) {
        var text by remember { mutableStateOf("") }
        var problem by remember { mutableStateOf<String?>(null) }
        var making by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }

        fun make() {
            val at = place ?: return
            if (making) return
            problem = FolderRules.nameProblem(text, names.orEmpty())
            if (problem != null) return
            val name = text.trim()
            making = true
            scope.launch {
                val done = Folders.make(at, name)
                making = false
                if (done) {
                    naming = false
                    made++
                    go("$at/$name")
                } else {
                    problem = "폴더를 만들 수 없습니다."
                }
            }
        }

        LuvDialog("새 폴더", onDismiss = { naming = false }, confirm = "만들기", onConfirm = { make() }, dismiss = "취소") {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; problem = null },
                singleLine = true,
                textStyle = Luv.body,
                placeholder = { Text("폴더 이름", style = Luv.body, color = Luv.textFaint) },
                shape = RoundedCornerShape(Luv.radiusControl),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { make() }),
                colors = luvFieldColors(),
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
            problem?.let {
                Text(
                    it, Modifier.padding(top = Luv.gapSmall).semantics { liveRegion = LiveRegionMode.Polite },
                    style = Luv.small, color = Luv.error
                )
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

/** One folder of the list: its name, and a tap goes in. */
@Composable
private fun FolderRow(name: String, onOpen: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .luvFocusRing(source, RoundedCornerShape(Luv.radiusSmall))
            .clickable(interactionSource = source, indication = ripple(), role = Role.Button, onClick = onOpen)
            .padding(horizontal = Luv.pageMargin, vertical = Luv.gapSmall),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FolderGlyph()
        Spacer(Modifier.width(Luv.gap))
        Text(name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("›", Modifier.clearAndSetSemantics {}, style = Luv.section, color = Luv.textFaint)
    }
}

/** A plain folder shape, drawn here rather than taken from an icon set. */
@Composable
private fun FolderGlyph() {
    Canvas(Modifier.size(20.dp, 16.dp)) {
        val round = CornerRadius(2.dp.toPx())
        drawRoundRect(Luv.textMuted, size = Size(size.width * 0.45f, size.height * 0.4f), cornerRadius = round)
        drawRoundRect(
            Luv.textMuted, topLeft = Offset(0f, size.height * 0.2f),
            size = Size(size.width, size.height * 0.8f), cornerRadius = round
        )
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text, Modifier.padding(horizontal = Luv.pageMargin, vertical = Luv.gapSmall),
        style = Luv.small, color = Luv.textMuted
    )
}

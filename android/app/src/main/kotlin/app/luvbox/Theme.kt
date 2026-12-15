package app.luvbox

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.pow

/**
 * The look of the desktop program, sized for a phone: the one place for colors,
 * corners and type. The colors are the desktop's own; sizes are the phone's usual
 * ones, with room around every control for a finger.
 */
object Luv {
    // Surfaces, from the window up to what floats over it.
    val window = Color(0xFF0E0E0E)
    val windowTop = Color(0xFF151414)
    val card = Color(0xFF171717)
    val cardTop = Color(0xFF1F1E1E)
    val well = Color(0xFF131313)
    val field = Color(0xFF1E1E1E)
    val fieldDisabled = Color(0xFF161616)
    val raised = Color(0xFF272727)
    val raisedPressed = Color(0xFF1F1F1F)
    val dialog = Color(0xFF101010)
    val dialogTop = Color(0xFF1B1A1A)
    val edgeLight = Color(0x12FFFFFF)
    val line = Color(0xFF2A2A2A)
    val lineStrong = Color(0xFF3A3A3A)
    /** The edge of something to type into or switch: seen against a card without being read as text. */
    val edge = Color(0xFF746C6E)
    val scrim = Color(0xB3141414)

    val text = Color(0xFFF4F1F1)
    val textMuted = Color(0xFFB9AFB1)
    /** The quietest text; still plain to read on every surface it is put on. */
    val textFaint = Color(0xFF979092)
    val textDisabled = Color(0xFF776B6E)
    /** The ring around what a keyboard has reached. */
    val focus = text

    val accent = Color(0xFFD93645)
    val accentTop = Color(0xFFDF4352)
    val accentBase = Color(0xFFCD3040)
    val accentPressed = Color(0xFFB42332)
    val accentDisabled = Color(0x59D93645)
    val accentSoft = Color(0xFF2A1519)
    val accentLine = Color(0xFF7D2B35)
    val accentText = Color(0xFFFFB3BA)
    val glow = Color(0xFFE23A4C)
    val heart = Color(0xFFFF4D4F)
    val error = Color(0xFFFF8791)
    val notice = Color(0xFFE6BD79)
    val good = Color(0xFF8FD3A0)
    val goodSoft = Color(0xFF17251B)
    val errorSoft = Color(0xFF2F1A1C)
    val noticeSoft = Color(0xFF2D2616)

    val gapTiny = 4.dp
    val gapSmall = 8.dp
    val gap = 12.dp
    val gapLarge = 16.dp
    val pageMargin = 16.dp
    val cardPadding = 14.dp
    val radiusSmall = 8.dp
    val radiusControl = 10.dp
    val radiusCard = 16.dp
    val radiusDialog = 20.dp

    /** The desktop program's typeface. It ships in two weights; nothing here asks for another. */
    val family = FontFamily(
        Font(R.font.pretendard_regular, FontWeight.Normal),
        Font(R.font.pretendard_bold, FontWeight.Bold)
    )

    /**
     * A line of Korean ends between words, not inside one ("있습/니다"), whatever language
     * the phone is set to. Phones before Android 13 break as before.
     */
    private val wordLines = LineBreak(LineBreak.Strategy.Simple, LineBreak.Strictness.Default, LineBreak.WordBreak.Phrase)
    private val korean = LocaleList("ko-KR")

    private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
        fontFamily = family, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight,
        lineBreak = wordLines, localeList = korean
    )

    /** A big number that is the point of a card; its digits keep one width so it does not shake while counting. */
    val display = type(28, 34, FontWeight.Bold).copy(fontFeatureSettings = "tnum")
    val title = type(22, 28, FontWeight.Bold)
    val heading = type(18, 24, FontWeight.Bold)
    val section = type(16, 22, FontWeight.Bold)
    val body = type(14, 20)
    val small = type(12, 17)
    val caption = type(11, 15)
}

private val Scheme = darkColorScheme(
    primary = Luv.accent,
    onPrimary = Color.White,
    primaryContainer = Luv.accentSoft,
    onPrimaryContainer = Luv.accentText,
    secondary = Luv.accent,
    onSecondary = Color.White,
    secondaryContainer = Luv.accentSoft,
    onSecondaryContainer = Luv.accentText,
    tertiary = Luv.accentText,
    onTertiary = Luv.accentSoft,
    tertiaryContainer = Luv.accentSoft,
    onTertiaryContainer = Luv.accentText,
    background = Luv.window,
    onBackground = Luv.text,
    surface = Luv.card,
    onSurface = Luv.text,
    surfaceVariant = Luv.field,
    onSurfaceVariant = Luv.textMuted,
    surfaceContainerLowest = Luv.well,
    surfaceContainerLow = Luv.card,
    surfaceContainer = Luv.cardTop,
    surfaceContainerHigh = Luv.field,
    surfaceContainerHighest = Luv.raised,
    outline = Luv.lineStrong,
    outlineVariant = Luv.line,
    error = Luv.error,
    onError = Luv.errorSoft,
    errorContainer = Luv.errorSoft,
    onErrorContainer = Luv.error,
    scrim = Color.Black,
)

private val Type = Typography().let { base ->
    fun TextStyle.ours() = copy(fontFamily = Luv.family)
    Typography(
        displayLarge = base.displayLarge.ours(), displayMedium = base.displayMedium.ours(),
        displaySmall = base.displaySmall.ours(), headlineLarge = base.headlineLarge.ours(),
        headlineMedium = base.headlineMedium.ours(), headlineSmall = base.headlineSmall.ours(),
        titleLarge = base.titleLarge.ours(), titleMedium = base.titleMedium.ours(), titleSmall = base.titleSmall.ours(),
        bodyLarge = base.bodyLarge.ours(), bodyMedium = base.bodyMedium.ours(), bodySmall = base.bodySmall.ours(),
        labelLarge = base.labelLarge.ours(), labelMedium = base.labelMedium.ours(), labelSmall = base.labelSmall.ours(),
    )
}

@Composable
fun LuvTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type) {
        CompositionLocalProvider(LocalContentColor provides Luv.text, LocalTextStyle provides Luv.body, content = content)
    }
}

/** The red light of the desktop's startup screen: brightest at one point, gone at the rim. */
private fun glowStops(strength: Float): Array<Pair<Float, Color>> = Array(15) { step ->
    val t = step / 14f
    t to Luv.glow.copy(alpha = strength * (1 - t).pow(2.2f))
}

/** The window's ground: near-black, a touch lighter at the top, the red light falling in from above. */
fun Modifier.luvWindow(strength: Float = 0.2f): Modifier = drawWithCache {
    val ground = Brush.verticalGradient(listOf(Luv.windowTop, Luv.window), endY = size.height * 0.4f)
    val reach = size.width
    val top = Offset(size.width / 2, 0f)
    val light = Brush.radialGradient(*glowStops(strength), center = top, radius = reach)
    onDrawBehind {
        drawRect(ground)
        scale(1f, 0.62f, pivot = top) { drawCircle(light, reach, top) }
    }
}

/** What scrolls up out of a screen fades away at its top edge instead of being cut off under the status bar. */
fun Modifier.luvFadeTop(height: Dp = 14.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val reach = height.toPx()
            val fade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = reach)
            val band = Size(size.width, reach)
            onDrawWithContent {
                drawContent()
                drawRect(fade, size = band, blendMode = BlendMode.DstIn)
            }
        }

/** A clear ring around what a keyboard or a switch control has reached. A finger leaves none. */
@Composable
fun Modifier.luvFocusRing(source: InteractionSource, shape: Shape): Modifier {
    val focused by source.collectIsFocusedAsState()
    return if (focused) border(2.dp, Luv.focus, shape) else this
}

/** The name of a card or of a part of a screen. A screen reader can go from one to the next. */
@Composable
fun LuvHeading(text: String, modifier: Modifier = Modifier, style: TextStyle = Luv.section) {
    Text(text, modifier.semantics { heading() }, style = style, color = Luv.text)
}

/**
 * A raised panel, drawn like the desktop's: a shade lighter at the top than at the
 * bottom, a hairline around it and a faint lit upper edge. `glow` lets the red light in.
 */
@Composable
fun LuvCard(
    modifier: Modifier = Modifier,
    glow: Float = 0f,
    padding: Dp = Luv.cardPadding,
    spacing: Dp = 8.dp,
    onClick: (() -> Unit)? = null,
    /** What a tap on the card does, as a screen reader says it. */
    clickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(Luv.radiusCard)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .drawWithCache {
                val face = Brush.verticalGradient(listOf(Luv.cardTop, Luv.card))
                val corner = Luv.radiusCard.toPx()
                val half = size.width / 2
                val top = Offset(half, 0f)
                val depth = minOf(size.height, maxOf(120.dp.toPx(), size.width * 0.42f))
                val light = if (glow > 0f && half > 0f) Brush.radialGradient(*glowStops(glow), center = top, radius = half) else null
                val edge = 1.5.dp.toPx()
                onDrawBehind {
                    drawRect(face)
                    if (light != null) scale(1f, depth / half, pivot = top) { drawCircle(light, half, top) }
                    drawLine(Luv.edgeLight, Offset(corner, edge), Offset(size.width - corner, edge), 1.dp.toPx())
                }
            }
            .border(1.dp, Luv.line, shape)
            .then(
                if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
                else Modifier
            )
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content
    )
}

/**
 * How much a button stands out: the one main action of a screen, an ordinary
 * action, one that should recede, a destructive one, and one worth noticing
 * beside another main action.
 */
enum class Tone { Primary, Quiet, Ghost, Danger, Soft }

@Composable
fun LuvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Quiet,
    enabled: Boolean = true,
    large: Boolean = false,
    compact: Boolean = false,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val corner = if (large) 12.dp else Luv.radiusControl
    val shape = RoundedCornerShape(corner)
    val primary = tone == Tone.Primary
    val lit = primary && enabled
    // Switched off, every filled button is the same grey, so the red main action is never mistaken for one on.
    val boxed = tone != Tone.Ghost && tone != Tone.Danger
    val face: Brush = when {
        !enabled && boxed -> SolidColor(Luv.fieldDisabled)
        primary && pressed -> SolidColor(Luv.accentPressed)
        // The main action is lit from above, like the heart on the startup screen.
        primary -> Brush.verticalGradient(listOf(Luv.accentTop, Luv.accentBase))
        !boxed -> SolidColor(if (pressed && enabled) Luv.raisedPressed else Color.Transparent)
        tone == Tone.Soft -> SolidColor(Luv.accentSoft)
        pressed -> SolidColor(Luv.raisedPressed)
        else -> SolidColor(Luv.raised)
    }
    val ink = when {
        !enabled -> Luv.textDisabled
        primary -> Color.White
        tone == Tone.Danger -> Luv.error
        tone == Tone.Soft -> Luv.accentText
        tone == Tone.Ghost -> Luv.textMuted
        else -> Luv.text
    }
    Box(
        modifier
            .minimumInteractiveComponentSize()
            // Drawn this high; the touch area around it stays a finger's size.
            .defaultMinSize(minHeight = if (large) 48.dp else if (compact) 32.dp else 40.dp)
            .drawBehind {
                if (!lit) return@drawBehind
                // Two soft rings of red light around the main action.
                val step = 2.dp.toPx()
                for (ring in 1..2) {
                    val out = ring * step - step / 2
                    drawRoundRect(
                        Luv.glow.copy(alpha = 0.1f / ring),
                        topLeft = Offset(-out, -out),
                        size = Size(size.width + 2 * out, size.height + 2 * out),
                        cornerRadius = CornerRadius(corner.toPx() + out),
                        style = Stroke(step)
                    )
                }
            }
            .clip(shape)
            .background(face)
            .then(
                when {
                    !enabled && boxed -> Modifier.border(1.dp, Luv.line, shape)
                    tone == Tone.Soft -> Modifier.border(1.dp, Luv.accentLine, shape)
                    else -> Modifier
                }
            )
            .luvFocusRing(source, shape)
            .drawBehind {
                // The lit edge along the top of the main action.
                if (lit && !pressed) {
                    val inset = corner.toPx()
                    drawLine(Color(0x24FFFFFF), Offset(inset, 1.dp.toPx()), Offset(size.width - inset, 1.dp.toPx()), 1.dp.toPx())
                }
            }
            .clickable(interactionSource = source, indication = ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, color = ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = if (large) Luv.body.copy(fontSize = 15.sp) else if (compact) Luv.small else Luv.body,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal
        )
    }
}

/** The desktop's switch, drawn a size larger. It only shows; the row around it takes the tap. */
@Composable
fun LuvSwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val position by animateFloatAsState(if (checked) 1f else 0f, tween(140), label = "switch")
    val track = if (enabled) lerp(Luv.lineStrong, Luv.accent, position) else if (checked) Luv.accentDisabled else Luv.line
    val thumb = if (enabled) Color.White else Luv.textFaint
    Canvas(modifier.size(46.dp, 28.dp)) {
        drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
        if (enabled && position < 1f) {
            // Switched off, the track is close to the card's own grey; an edge keeps its shape in view.
            val stroke = 1.dp.toPx()
            drawRoundRect(
                Luv.edge.copy(alpha = 1f - position), topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = CornerRadius((size.height - stroke) / 2), style = Stroke(stroke)
            )
        }
        val middle = size.height / 2
        drawCircle(thumb, middle - 3.dp.toPx(), Offset(middle + (size.width - size.height) * position, middle))
    }
}

/** A setting that is on or off: the words on the left, the switch at the right edge, the whole row to tap. */
@Composable
fun LuvToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(Luv.radiusSmall)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .luvFocusRing(source, shape)
            .toggleable(
                checked, interactionSource = source, indication = ripple(), enabled = enabled,
                role = Role.Switch, onValueChange = onChange
            )
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f).padding(end = Luv.gap), color = if (enabled) Luv.text else Luv.textDisabled)
        LuvSwitch(checked, enabled = enabled)
    }
}

/** One choice of a few: a pill that glows red while it is the one chosen. */
@Composable
fun LuvChip(label: String, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(50)
    val dim = if (enabled) 1f else 0.55f
    val fill = when {
        selected -> Luv.accentSoft.copy(alpha = dim)
        !enabled -> Luv.fieldDisabled
        pressed -> Luv.raised
        else -> Luv.field
    }
    // The chosen one is told apart by more than its colour: a bright edge and heavier letters.
    val edge = if (selected) Luv.accent.copy(alpha = dim) else Luv.lineStrong
    val ink = if (selected) Luv.accentText.copy(alpha = dim) else if (enabled) Luv.text else Luv.textDisabled
    Box(
        // The pill is lower than a finger needs; the room above and below it takes the tap as well.
        Modifier
            .selectable(
                selected, interactionSource = source, indication = null, enabled = enabled,
                role = Role.RadioButton, onClick = onClick
            )
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            // Also what keeps two rows of chips apart, however tall large letters make the pill.
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .defaultMinSize(minHeight = 32.dp)
                .clip(shape)
                .background(fill)
                .border(1.dp, edge, shape)
                .luvFocusRing(source, shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(label, color = ink, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
        }
    }
}

/** A row of chips of which one is chosen; it wraps where the screen is narrow. */
@Composable
fun <T> LuvChoices(options: List<Pair<T, String>>, selected: T, enabled: Boolean = true, onSelect: (T) -> Unit) {
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall)
        // Each chip brings its own room above and below.
    ) {
        for ((value, label) in options) LuvChip(label, value == selected, { onSelect(value) }, enabled)
    }
}

/** The colors of a field to type into, on a card or in a dialog. */
@Composable
fun luvFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Luv.field, unfocusedContainerColor = Luv.field,
    disabledContainerColor = Luv.fieldDisabled,
    focusedBorderColor = Luv.accent, unfocusedBorderColor = Luv.edge, disabledBorderColor = Luv.line,
    focusedTextColor = Luv.text, unfocusedTextColor = Luv.text, disabledTextColor = Luv.textDisabled,
    cursorColor = Luv.accentText,
)

/** The small muted name above a control. */
@Composable
fun LuvLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = Luv.small, color = Luv.textMuted)
}

/** How far a piece of work is; `fraction` left out while that is not known. */
@Composable
fun LuvProgress(fraction: Float?, modifier: Modifier = Modifier) {
    val bar = modifier.fillMaxWidth().height(4.dp)
    if (fraction == null) Working(bar) else Filled(fraction.coerceIn(0f, 1f), bar)
}

@Composable
private fun Filled(fraction: Float, modifier: Modifier) {
    val shown = animateFloatAsState(fraction, label = "progress")
    // A screen reader is told the amount asked for; only the drawing follows the animation.
    Canvas(modifier.progressSemantics(fraction)) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(Luv.lineStrong, cornerRadius = round)
        val part = shown.value
        if (part > 0f) drawRoundRect(Luv.accent, size = Size(size.width * part, size.height), cornerRadius = round)
    }
}

@Composable
private fun Working(modifier: Modifier) {
    val slide = rememberInfiniteTransition(label = "working").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "working"
    )
    Canvas(modifier.progressSemantics()) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(Luv.lineStrong, cornerRadius = round)
        val piece = size.width * 0.3f
        // It starts inside the bar: on a phone with animations switched off it stands still and is still seen.
        val at = (slide.value + 0.35f) % 1f
        clipRect {
            drawRoundRect(
                Luv.accent, topLeft = Offset((size.width + piece) * at - piece, 0f),
                size = Size(piece, size.height), cornerRadius = round
            )
        }
    }
}

/** A question or a long text over the screen, on the desktop's dialog surface. */
@Composable
fun LuvDialog(
    title: String,
    onDismiss: () -> Unit,
    confirm: String,
    onConfirm: () -> Unit,
    dismiss: String? = null,
    confirmTone: Tone = Tone.Primary,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(Luv.radiusDialog)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Brush.verticalGradient(listOf(Luv.dialogTop, Luv.dialog)))
                .border(1.dp, Luv.line, shape)
                .padding(20.dp)
        ) {
            LuvHeading(title, style = Luv.heading)
            Spacer(Modifier.height(Luv.gap))
            Column(Modifier.weight(1f, fill = false), content = content)
            Spacer(Modifier.height(Luv.gapLarge))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Luv.gapSmall, Alignment.End)) {
                dismiss?.let { LuvButton(it, onDismiss, tone = Tone.Ghost) }
                LuvButton(confirm, onConfirm, tone = confirmTone)
            }
        }
    }
}

/** The screens of the app along the bottom edge; the one shown carries the desktop's short red light. */
@Composable
fun LuvBottomBar(labels: List<String>, icons: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Luv.line))
        // As high as its words need: with the phone's type set large the bar grows instead of squeezing its icons.
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup()) {
            labels.forEachIndexed { index, label ->
                val on = index == selected
                val source = remember { MutableInteractionSource() }
                Box(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 64.dp)
                        .luvFocusRing(source, RoundedCornerShape(Luv.radiusSmall))
                        .selectable(
                            on, interactionSource = source, indication = ripple(), role = Role.Tab,
                            onClick = { onSelect(index) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (on) {
                        Box(
                            Modifier.align(Alignment.TopCenter).size(32.dp, 2.dp)
                                .background(Luv.accent, RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp))
                        )
                    }
                    Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            painterResource(icons[index]), contentDescription = null,
                            tint = if (on) Luv.text else Luv.textFaint, modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.height(Luv.gapTiny))
                        Text(
                            label, style = Luv.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            color = if (on) Luv.text else Luv.textMuted
                        )
                    }
                }
            }
        }
    }
}

/** The name of a screen at its top, with a line under it where one helps. */
@Composable
fun LuvTitle(title: String, modifier: Modifier = Modifier, note: String? = null) {
    Column(modifier.padding(top = Luv.gapTiny, bottom = Luv.gapTiny)) {
        LuvHeading(title, style = Luv.title)
        if (note != null) Text(note, style = Luv.small, color = Luv.textMuted)
    }
}

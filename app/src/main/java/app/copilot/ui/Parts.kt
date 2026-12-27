package app.copilot.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.copilot.R
import app.copilot.core.Turn

val Night = Color(0xFF0F1012)
val Green = Color(0xFF34C274)
val Amber = Color(0xFFE5A023)

private val light = lightColorScheme(
    primary = Night, onPrimary = Color.White, background = Color(0xFFF5F5F7), onBackground = Night, surface = Color.White, onSurface = Night,
    onSurfaceVariant = Color(0xFF676B73), secondaryContainer = Color(0xFFE9EAEE), onSecondaryContainer = Night, outlineVariant = Color(0xFFE6E7EB), outline = Color(0xFFC9CBD1), error = Color(0xFFC9302C))
private val dark = darkColorScheme(
    primary = Color.White, onPrimary = Night, background = Color.Black, onBackground = Color(0xFFF5F5F7), surface = Color(0xFF1A1B1E), onSurface = Color(0xFFF5F5F7),
    onSurfaceVariant = Color(0xFF9DA0A8), secondaryContainer = Color(0xFF2B2C30), onSecondaryContainer = Color.White, outlineVariant = Color(0xFF2B2C30), outline = Color(0xFF4A4C52), error = Color(0xFFFF6B63))

@OptIn(ExperimentalTextApi::class)
private val inter = FontFamily(listOf(400, 500, 600, 700).map { Font(R.font.inter, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

/** One type scale for the whole app. Numbers keep a fixed width so a countdown doesn't wobble. */
private fun type(size: Int, line: Int, weight: Int, tracking: Double = 0.0) =
    TextStyle(fontFamily = inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), letterSpacing = tracking.sp, fontFeatureSettings = "tnum")

object T {
    val hero = type(56, 60, 600, -2.0)
    val title = type(32, 38, 700, -0.9)
    val head = type(20, 26, 600, -0.3)
    val body = type(16, 22, 400, -0.1)
    val strong = type(16, 22, 500, -0.1)
    val small = type(13, 18, 400)
    val label = type(13, 18, 500)
    val tab = type(11, 14, 500)
}

@Composable fun CopilotTheme(content: @Composable () -> Unit) = MaterialTheme(if (isSystemInDarkTheme()) dark else light) {
    CompositionLocalProvider(LocalTextStyle provides T.body, LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content)
}

val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable fun Page(title: String, onBack: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    if (onBack != null) BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        if (onBack != null) IconButton(onBack, Modifier.offset(x = (-14).dp).padding(top = 4.dp)) { Icon(painterResource(R.drawable.ic_back), "Back") } else Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 20.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = T.title)
            trailing()
        }
        Column(verticalArrangement = Arrangement.spacedBy(28.dp), content = content)
        Spacer(Modifier.height(40.dp))
    }
}

/** An inset list: quiet label above, rows split by hairlines, explanation below. */
@Composable fun Group(title: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth()) {
    if (title != null) Text(title, Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() }, style = T.label, color = muted)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface), content = content)
    if (footer != null) Text(footer, Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp), style = T.small, color = muted)
}

@Composable fun Line() = HorizontalDivider(Modifier.padding(start = 18.dp), 1.dp, MaterialTheme.colorScheme.outlineVariant)

@Composable fun Cell(title: String, detail: String? = null, value: String? = null, enabled: Boolean = true, danger: Boolean = false, chevron: Boolean = false, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val base = if (onClick != null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick) else Modifier
    Row(base.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = T.strong, color = if (!enabled) muted else if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (detail != null) Text(detail, Modifier.padding(top = 2.dp), style = T.small, color = muted)
        }
        if (value != null) Text(value, style = T.body, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
        if (chevron) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), MaterialTheme.colorScheme.outline)
    }
}

@Composable fun Toggle(title: String, on: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) = Cell(title, detail, onClick = { onChange(!on) }) {
    Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Green, checkedThumbColor = Color.White, uncheckedTrackColor = MaterialTheme.colorScheme.secondaryContainer, uncheckedThumbColor = Color.White, uncheckedBorderColor = Color.Transparent))
}

@Composable fun Choice(title: String, on: Boolean, detail: String? = null, onClick: () -> Unit) = Cell(title, detail, onClick = onClick) { if (on) Icon(painterResource(R.drawable.ic_check), "Selected", Modifier.size(20.dp)) }

@Composable fun Primary(text: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.height(54.dp), enabled, RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer, disabledContentColor = muted)) { Text(text, style = T.strong.copy(fontWeight = FontWeight(600))) }

@Composable fun Secondary(text: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.height(50.dp), enabled, RoundedCornerShape(14.dp), contentPadding = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .5f), muted)) { Text(text, style = T.strong, maxLines = 1) }

@Composable fun Field(value: String, hint: String, modifier: Modifier = Modifier, onGo: (() -> Unit)? = null, onChange: (String) -> Unit) = TextField(
    value, onChange, modifier.fillMaxWidth(), singleLine = true, textStyle = T.body, placeholder = { Text(hint, style = T.body) }, shape = RoundedCornerShape(16.dp),
    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = if (onGo != null) androidx.compose.ui.text.input.ImeAction.Go else androidx.compose.ui.text.input.ImeAction.Done),
    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { onGo?.invoke() }),
    colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, unfocusedPlaceholderColor = muted, focusedPlaceholderColor = muted))

@Composable fun Notice(text: String, onClose: () -> Unit) = Group { Cell(text, onClick = onClose) { Text("OK", style = T.strong) } }

@Composable fun Dot(color: Color) = Box(Modifier.size(8.dp).background(color, CircleShape))

private val shapes: Map<String, List<String>> = mapOf(
    "right" to listOf(".....#...", ".....##..", ".#######.", "#########", "########.", "##...##..", "##...#...", "##.......", "##......."),
    "slight" to listOf("...######", ".....####", "....#####", "...###.##", "..###...#", "..##.....", "..##.....", "..##.....", "..##....."),
    "up" to listOf("....#....", "...###...", "..#####..", ".#######.", "...###...", "...###...", "...###...", "...###...", "...###..."),
    "uturn" to listOf("..####...", ".######..", "##....##.", "##....##.", "##....##.", "##..######", "##...####", "##....##.", "##......."),
    "round" to listOf("....#....", "...###...", "..#####..", "...###...", "..#...#..", ".#.....#.", ".#.....#.", "..#...#..", "...###..."),
    "flag" to listOf("##.##.##.", "#.##.##.#", "##.##.##.", "#.##.##.#", "##.##.##.", "#........", "#........", "#........", "#........"),
    "none" to List(9) { "........." })

/** The cluster's own look: arrows built from square dots. The turn is always written beside it. */
@Composable fun PixelArrow(turn: Turn?, size: Dp, lit: Color = Color.White) {
    val n = turn?.name.orEmpty()
    val rows = shapes.getValue(when {
        turn == null || turn == Turn.UNKNOWN -> "none"
        turn == Turn.ARRIVE || turn == Turn.STOP -> "flag"
        turn == Turn.U_TURN || turn == Turn.ROUND_BACK -> "uturn"
        n.startsWith("ROUNDABOUT") -> "round"
        "SLIGHT" in n || "KEEP" in n || "MERGE" in n || "EXIT" in n -> "slight"
        "LEFT" in n || "RIGHT" in n -> "right"
        else -> "up"
    })
    val flip = "LEFT" in n
    Canvas(Modifier.size(size)) {
        val p = this.size.width / 9
        for (r in 0 until 9) for (c in 0 until 9) {
            val on = rows[r].getOrNull(if (flip) 8 - c else c) == '#'
            drawRect(if (on) lit else lit.copy(alpha = .07f), Offset(c * p, r * p), Size(p * .86f, p * .86f))
        }
    }
}

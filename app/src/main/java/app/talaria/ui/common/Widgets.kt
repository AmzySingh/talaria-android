package app.talaria.ui.common

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** True while the app lock covers the screen: dialogs and sheets (own windows) must not draw above it. */
val LocalLocked = androidx.compose.runtime.compositionLocalOf { false }

/** The lock screen lies over the app: as long as it is locked, and the moment after in which its wing opens (VIS-14). What is under it hasn't been seen. */
val LocalCovered = androidx.compose.runtime.compositionLocalOf { false }

val Label get() = TextStyle(fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.72.sp, color = T.text3)

/** [heading]: a screen reader can jump to it; false for the label above one box, which carries that name itself. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, heading: Boolean = true) =
    Text(text.uppercase(), style = Label, modifier = if (heading) modifier.semantics { heading() } else modifier)

/** Full-width gold primary button (New chat, Save). */
@Composable
fun GoldButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, height: Dp = 54.dp, leading: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = height).clip(T.pill)
            .background(if (enabled) T.gold else T.gold.copy(alpha = 0.4f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        if (leading != null) Spacer(Modifier.width(8.dp))
        Text(text, color = if (enabled || !T.palette.light) T.onGold else T.text, fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
fun PillButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    filled: Boolean = false, color: Color = T.text, border: Color = T.lineTap,
    fill: Color = T.text, height: Dp = 44.dp, shape: Shape = T.chip, enabled: Boolean = true,
    weight: FontWeight = FontWeight.Medium, fontSize: Float = 14f,
) {
    Box(
        modifier.heightIn(min = height).clip(shape)
            .then(if (filled) Modifier.background(if (enabled) fill else fill.copy(alpha = 0.35f)) else Modifier.border(1.dp, border.off(enabled), shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (filled) (if (!enabled && T.palette.light) T.text else if (fill == T.gold) T.onGold else T.bg) else if (!enabled && T.palette.light) T.text3 else color.copy(alpha = if (enabled) 1f else 0.5f), fontFamily = Inter,
            fontSize = fontSize.sp, fontWeight = if (filled) FontWeight.SemiBold else weight)
    }
}

/** The edge of what can't be tapped now: as faded as its words. In a light look it is faint already, and the words only turn grey. */
internal fun Color.off(enabled: Boolean) = if (enabled || T.palette.light) this else copy(alpha = 0.5f)

/**
 * A warning or a note: an amber sign and quiet words. Gold words can be tapped, or an agent is waiting for the owner; nothing else is gold (0.0.4).
 * Not [warns]: the same place with nothing wrong (how much is used), so that a screen reader hears it change.
 */
@Composable
fun Warning(text: String, modifier: Modifier = Modifier, fontSize: TextUnit = 13.sp, lineHeight: TextUnit = TextUnit.Unspecified, fontWeight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE, warns: Boolean = true) {
    val sign = rememberVectorPainter(Ico.alert); val amber = ColorFilter.tint(T.amber)
    Marked(text, if (warns) T.text2 else T.text3, if (warns) with(LocalDensity.current) { 14.sp.toDp() } else 0.dp, modifier, fontSize, lineHeight, fontWeight, maxLines) { with(sign) { draw(size, colorFilter = amber) } }
}

/** What is new: quiet words after a gold dot. */
@Composable
fun NewWords(text: String, modifier: Modifier = Modifier, fontSize: TextUnit = 13.sp) {
    val gold = T.gold
    Marked(text, T.text2, 6.dp, modifier, fontSize) { drawCircle(gold) }
}

/** Words with a mark, [side] wide, before their first line. The words draw it themselves: one stop for a screen reader. */
@Composable
private fun Marked(text: String, color: Color, side: Dp, modifier: Modifier, fontSize: TextUnit, lineHeight: TextUnit = TextUnit.Unspecified, fontWeight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE, mark: DrawScope.() -> Unit) {
    var middle by remember { mutableFloatStateOf(0f) } // of the first line's capitals
    val capitals = with(LocalDensity.current) { fontSize.toPx() } * 0.73f
    Text(text, color = color, fontFamily = Inter, fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight, maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        onTextLayout = { middle = it.firstBaseline - capitals / 2 },
        modifier = modifier.semantics { }.drawBehind {
            val px = side.toPx(); val left = if (layoutDirection == LayoutDirection.Rtl) size.width - px else 0f
            if (px > 0f) inset(left, middle - px / 2, size.width - left - px, size.height - middle - px / 2, mark)
        }.padding(start = if (side > 0.dp) side + 8.dp else 0.dp))
}

/** The words of a choice, bolder when it is the chosen one. There is always room for the bold ones: what is beside them never moves under a finger. */
@Composable
fun ChoiceText(
    text: String, on: Boolean, color: Color, fontSize: TextUnit, modifier: Modifier = Modifier, weight: FontWeight = FontWeight.Medium,
    maxLines: Int = 1, overflow: TextOverflow = TextOverflow.Clip, softWrap: Boolean = true,
) {
    val measurer = rememberTextMeasurer(); val bold = LocalTextStyle.current.merge(TextStyle(fontFamily = Inter, fontSize = fontSize, fontWeight = FontWeight.SemiBold))
    Text(text, color = color, fontFamily = Inter, fontSize = fontSize, fontWeight = if (on) FontWeight.SemiBold else weight, maxLines = maxLines, overflow = overflow, softWrap = softWrap,
        modifier = modifier.layout { words, c ->
            val room = measurer.measure(text, bold, overflow, softWrap, maxLines, constraints = c.copy(minWidth = 0, minHeight = 0)).size
            val p = words.measure(c.copy(minWidth = c.constrainWidth(room.width), minHeight = 0))
            // Where only the bold ones need another line, the others stand in the middle of its room.
            val h = c.constrainHeight(maxOf(room.height, p.height)); layout(p.width, h) { p.place(0, (h - p.height) / 2) }
        })
}

/** Selectable chip (filters, effort, steer/queue toggle): says whether it is the one chosen. A choice's row is a selectableGroup. [role]: a tab where it switches pages. */
@Composable
fun SelectChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp, fontSize: Float = 13f, maxLines: Int = Int.MAX_VALUE, role: Role = Role.RadioButton, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null) {
    Row(
        modifier.heightIn(min = height).clip(T.chip)
            .background(if (selected) T.goldTint else Color.Transparent)
            .border(1.dp, if (selected) T.gold else T.lineTap.off(enabled), T.chip)
            .selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        leading?.invoke()
        ChoiceText(
            text, selected, if (selected) T.text else if (enabled) T.text2 else T.text3, fontSize.sp,
            maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        )
    }
}

/** Buttons side by side where they fit, below each other where they don't: none is ever squeezed out. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ButtonRow(modifier: Modifier = Modifier, gap: Dp = 8.dp, content: @Composable () -> Unit) =
    androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) { content() }

/**
 * For a full view drawn over a screen that stays as it is underneath: every tap its own controls don't take ends here. Without it, one
 * beside a button reaches what lies under it (Send, Stop task, the picker).
 */
fun Modifier.coversTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/** For a window of its own, from inside it: the phone's bars in the app's colours. It keeps what it was dressed for when it opened, and the phone can turn dark while it's open. */
@Composable
private fun DressWindow() {
    val view = androidx.compose.ui.platform.LocalView.current; val light = T.palette.light
    androidx.compose.runtime.LaunchedEffect(light) {
        val w = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return@LaunchedEffect
        androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
    }
}

/**
 * A box with a field to type in. Its window is the whole screen and stays that size: only the box in it moves up for the keyboard, and
 * scrolls where it doesn't fit. In a window just as tall as the box, Android moves the window and tells it only the part of the keyboard
 * that lies over it, while the room the box leaves for that makes the window taller again: the two could come to rest with the buttons
 * under the keyboard (#216). [name]: what a screen reader calls it. [tapOutside]: a tap beside the box closes it too.
 */
@Composable
fun FieldDialog(name: String, onDismiss: () -> Unit, modifier: Modifier = Modifier, tapOutside: Boolean = true, content: @Composable ColumnScope.() -> Unit) =
    androidx.compose.ui.window.Dialog(onDismiss, androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = tapOutside, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DressWindow()
        Box(Modifier.fillMaxSize().then(if (tapOutside) Modifier.pointerInput(onDismiss) { detectTapGestures { onDismiss() } } else Modifier).safeDrawingPadding().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.shortMargin().then(modifier).semantics { paneTitle = name }.widthIn(max = 480.dp).fillMaxWidth().coversTaps().background(T.raised, T.card).border(1.dp, T.line, T.card).verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(name, color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.semantics { heading() })
                content()
            }
        }
    }

/** 16 dp above and below, less where the keyboard leaves little (a phone on its side): that room is the box's. */
private fun Modifier.shortMargin() = layout { box, room ->
    val margin = minOf(16.dp.roundToPx(), room.maxHeight / 16)
    val placed = box.measure(room.offset(vertical = -2 * margin))
    layout(placed.width, placed.height + 2 * margin) { placed.place(0, margin) }
}

/** Its two answers, at the end of the box. */
@Composable
fun ColumnScope.DialogAnswers(confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, enabled: Boolean = true) =
    ButtonRow(Modifier.align(Alignment.End)) {
        TextButton(onClick = onDismiss) { Text("Cancel", color = T.text2, fontFamily = Inter) }
        TextButton(onClick = onConfirm, enabled = enabled) { Text(confirm, color = T.gold, fontFamily = Inter, fontWeight = FontWeight.SemiBold) }
    }

/** [scrolls]: a menu, which can be taller than a short landscape screen or large text allows. Not for a sheet with a list of its own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, padding: PaddingValues = PaddingValues(start = 16.dp, end = 16.dp, bottom = 26.dp), scrolls: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    if (LocalLocked.current) return
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = T.surface,
        contentColor = T.text,
        scrimColor = T.scrim,
        shape = T.sheet,
        tonalElevation = 0.dp,
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 12.dp).size(40.dp, 4.dp).background(T.handle, RoundedCornerShape(2.dp)))
        },
    ) {
        DressWindow()
        LocalWaiting.current?.let { WaitingLine(it, onDismiss) }
        Column(Modifier.fillMaxWidth().then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(padding).navigationBarsPadding(), content = content)
    }
}

@Composable
fun SheetItem(text: String, color: Color = T.text, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(T.small).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) { if (icon != null) StrokeIcon(icon, T.text2, 20.dp); Text(text, color = color, fontFamily = Inter, fontSize = 15.5.sp) }
}

/** Labelled single-line field in the app's style. [name]: what a screen reader calls the box itself (the label is a line of its own). */
@Composable
fun Field(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "", secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, hint: String? = null, name: String = label,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel(label, Modifier.padding(horizontal = 4.dp), heading = false)
        Box(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) Text(placeholder, color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.clearAndSetSemantics { })
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text),
                cursorBrush = SolidColor(T.gold),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = name; if (value.isEmpty() && placeholder.isNotEmpty()) stateDescription = placeholder },
            )
        }
        if (hint != null) Text(hint, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/** The top of a screen with one name. [onBack]: null where there is nothing to go back to. */
@Composable
internal fun ScreenTop(title: String, onBack: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) } else Spacer(Modifier.size(12.dp))
        Text(title, color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
    }
}

/** A setting that is on or off: the whole row is the switch, and its words are its name. [tag] is on the row. */
@Composable
fun SwitchRow(title: String, words: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) = SwitchRow(title, words, checked, tag, null, onChange)

/** The same, with a [warning] under its words while there is one: why it does nothing now, whatever it says. */
@Composable
internal fun SwitchRow(title: String, words: String, checked: Boolean, tag: String, warning: String?, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).clip(T.row)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange).testTag(tag)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(words, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            if (warning != null) Warning(warning)
        }
        Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedThumbColor = T.onGold, checkedTrackColor = T.gold, uncheckedThumbColor = T.text3, uncheckedTrackColor = T.surface2, uncheckedBorderColor = T.lineTap),
        )
    }
}

/** A whole screen with a few things in its middle; it scrolls where they don't fit (a phone on its side, large text). */
@Composable
fun CentredPage(horizontal: Alignment.Horizontal = Alignment.Start, content: @Composable ColumnScope.() -> Unit) =
    BoxWithConstraints(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically), horizontalAlignment = horizontal, content = content,
        )
    }

@Composable
fun ConfirmDialog(
    title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = false, dismiss: String = "Cancel",
) {
    if (LocalLocked.current) return
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = T.raised, titleContentColor = T.text, textContentColor = T.text2,
        shape = T.card,
        title = { Text(title, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = { Text(text, fontFamily = Inter, fontSize = 15.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirm, color = if (destructive) T.fail else T.gold, fontFamily = Inter, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss, color = T.text2, fontFamily = Inter) } },
    )
}

@Composable
fun TextInputDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    if (LocalLocked.current) return
    val state = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(initial) }
    FieldDialog(title, onDismiss) {
        Field("", state.value, { state.value = it }, name = title)
        DialogAnswers(confirm, { onConfirm(state.value.trim()) }, onDismiss, enabled = state.value.isNotBlank())
    }
}

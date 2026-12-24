package app.talaria.ui.chat

// The message box and what sits in it.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import app.talaria.api.Prompt
import kotlinx.coroutines.delay
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun Composer(
    model: ChatModel, agentName: String, busy: Boolean, stopping: Boolean, focus: FocusRequester,
    onStop: () -> Unit, onAttach: () -> Unit, onMic: (Prompt?) -> Unit, onCommand: (String) -> Unit,
    writing: Writing = Writing.Closed, onWriting: (Writing) -> Unit = {}, waiting: Boolean = false,
) {
    // Which question the box answers (null = the ordinary message). Typing and Send below are tied to this
    // value, so a question closing at that very moment can't turn an answer into a message, or the reverse.
    val target = model.answering
    val draft = if (target != null) model.answerText(target) else model.draft
    val setText: (String) -> Unit = { if (target != null) model.setAnswer(target, it) else model.draft = it }
    // DEC-10: a question that takes the empty box by itself opens no keyboard, and closes none: the new field has the cursor if the old one was being typed in.
    val keyboardUp = WindowInsets.isImeVisible
    val hadCursor = remember(target) { model.boxInUse && keyboardUp }
    androidx.compose.runtime.DisposableEffect(model) { onDispose { model.boxInUse = false } }
    LaunchedEffect(target) { if (target != null && hadCursor) runCatching { focus.requestFocus() } }
    val answerFirst = model.answerFirst
    val toaster = app.talaria.ui.common.LocalToaster.current
    // The box just changed back under the owner's finger: ignore Send for a moment.
    // Second review: each reason to wait has its own flag, so the end of an older wait never ends a newer one (Done just after a
    // question closed still waits its whole moment).
    var questionHold by remember { mutableStateOf(false) }
    var doneHold by remember { mutableStateOf(false) }
    // #191: Stop comes up exactly where Send (or Undo) was. From a Send until a moment after the box has emptied, a tap on it is the
    // second half of a double tap: it doesn't stop the task just started or added to. Only this button; and only after a Send.
    var stopHold by remember { mutableStateOf(false) }
    var lastTarget by remember { mutableStateOf<Prompt?>(null) }
    LaunchedEffect(target) {
        val closed = lastTarget != null && target != lastTarget
        lastTarget = target
        // Send comes up where Stop was with an answer begun earlier: also not under a finger on its way.
        questionHold = closed || target != null && draft.isNotBlank() // also released when another question takes the box before the wait is over
        if (questionHold) { delay(800); questionHold = false }
    }
    val empty = draft.isBlank() && (target != null || model.files.isEmpty())
    LaunchedEffect(empty, stopHold) { if (empty && stopHold) { delay(800); stopHold = false } }
    val cmd = draft.trim().split(' ').first().let { w -> BUILT_INS.firstOrNull { it.equals(w, ignoreCase = true) } } // phone keyboards like a capital
    // DEC-10: something else has to be answered first. A command of the app's own isn't for the task.
    val sendOff = answerFirst && (target != null || cmd == null || cmd != "/title" && draft.trim().length != cmd.length)
    /** Send, from the button or Ctrl+Enter on a keyboard (#57). */
    val sendTap: () -> Unit = {
        if (questionHold || doneHold) Unit // read when tapped, not when drawn (re-check: a tap in the frame after Done)
        else if (sendOff) toaster.show("Answer $agentName first. Your words are kept.")
        else {
            stopHold = true
            if (target != null) model.sendAnswer(target)
            else if (cmd != null && draft.trim().length == cmd.length) { model.draft = ""; onCommand(cmd) }
            else if (cmd == "/title") onCommand(cmd + " " + draft.trim().drop(cmd.length).trim().replace(Regex("\\s+"), " ")) // the name after it: the screen empties the box if it can be used
            else model.send()
        }
    }
    val placeholder = when {
        answerFirst -> "Answer $agentName first…"
        target != null -> if (target.choices.isEmpty()) "Type your answer…" else "Or type your own answer…"
        busy && model.mode == ComposeMode.Steer && !stopping -> "Add to the current task…"
        busy -> "Send after it finishes…"
        else -> "Ask $agentName…"
    }
    // #117 the writing desk: the same box pulled up, the same text and cursor (no copy). Open, it can't send: Done gives the
    // ordinary box back. It belongs to what is being written (the screen keys it): a question that closes closes it too.
    val holding = model.holding // #57: Send tapped, waiting to go: the box can't change until it goes or is taken back
    val open = writing != Writing.Closed
    if (open) androidx.activity.compose.BackHandler(enabled = !app.talaria.ui.common.LocalLocked.current) { onWriting(Writing.Closed) }
    LaunchedEffect(open) { if (open) runCatching { focus.requestFocus() } }
    // #117 review: Done and Send are near each other; the box just closed under the owner's finger: Send waits a moment, as when
    // a question closes. The box doesn't animate its size, so nothing slides under the finger meanwhile.
    var wasOpen by remember { mutableStateOf(open) }
    LaunchedEffect(open) {
        val closed = wasOpen && !open
        wasOpen = open
        if (closed) { doneHold = true; delay(800); doneHold = false }
    }
    val shape = if (open) T.card else T.pill
    Box(
        Modifier.then(if (open) Modifier.fillMaxHeight(if (writing == Writing.Full) 1f else HALF) else Modifier)
            .pullSteps(writing, holding == null, onWriting).zIndex(-1f)
            .testTag("composerContainer").padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = if (WindowInsets.isImeVisible) 6.dp else 22.dp), // #191: on the keyboard it needs no gap
    ) {
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxWidth().then(if (open) Modifier.fillMaxHeight() else Modifier).testTag(if (open) "writingDesk" else "composerSurface").background(T.surface2, shape).border(1.dp, if (target != null) T.gold else T.line, shape),
        ) {
        if (open) Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (target != null) "Your answer" else "Message to $agentName", color = T.text2, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (writing == Writing.Full) IconTap(onClick = { onWriting(Writing.Half) }, label = "Half screen", modifier = Modifier.testTag("writingHalf")) { StrokeIcon(Ico.chevronDown, T.text2, 18.dp) }
            else IconTap(onClick = { onWriting(Writing.Full) }, label = "Full screen", modifier = Modifier.testTag("writingFull")) { StrokeIcon(Ico.expand, T.text2, 18.dp) }
            app.talaria.ui.common.PillButton("Done", { onWriting(Writing.Closed) }, filled = true, height = 48.dp, modifier = Modifier.testTag("writingDone"))
        }
        // #117 review: at full a question or approval that comes is out of sight: said here, one tap back to half to see it.
        if (writing == Writing.Full && waiting) Text("Waiting for you · tap to see", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp).heightIn(min = 48.dp).clip(T.chip)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onWriting(Writing.Half) }
                .wrapContentHeight().padding(horizontal = 6.dp).testTag("deskWaiting").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
        BoxWithConstraints(Modifier.fillMaxWidth().then(if (open) Modifier.weight(1f) else Modifier)) {
            // Leave the draft its own line where the controls would crowd it. The controls keep their full touch targets;
            // Undo can wrap too, rather than stealing the draft's width at large text sizes.
            val hasExpand = (draft.length > 80 || '\n' in draft) && holding == null
            val minRowWidth = if (hasExpand) 420.dp else 360.dp
            // #191: not at the first letter, but once the words need a second line; then it stays so until the box is empty.
            val style = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 22.sp, color = T.text)
            val measurer = rememberTextMeasurer(); val density = LocalDensity.current
            val beside = with(density) { (maxWidth - (if (target == null) 176.dp else 132.dp) - if (sendOff && busy) 52.dp else 0.dp).roundToPx() } // what +, voice, Send and the room between them leave of one row
            var twoRows by remember(target) { mutableStateOf(false) }
            if (empty) twoRows = false
            else if (!open && maxWidth < minRowWidth && !twoRows) twoRows = hasExpand || measurer.measure(draft, style, softWrap = false, maxLines = 1).size.width > beside
            val below = !open && ((!empty && (twoRows && maxWidth < 420.dp || density.fontScale >= 1.5f)) || holding != null)
            val undoWidth = (maxWidth - 64.dp).coerceAtLeast(48.dp)
            val stop: @Composable (wait: () -> Boolean) -> Unit = { wait ->
                IconTap(onClick = { if (!wait()) onStop() }, label = if (stopping) "Stopping" else "Stop task", background = T.text, enabled = !stopping, modifier = Modifier.testTag("stop")) {
                    if (stopping) Spinner(T.bg, 16.dp) else Box(Modifier.background(T.bg, androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).padding(6.5.dp))
                }
            }
            val actions: @Composable () -> Unit = {
                // DEC-10: with nothing to send, the task can still be stopped. First in the row: what was there stays where it was.
                if (sendOff && busy && !empty && holding == null) {
                    var came by remember { mutableStateOf(true) } // where the words were a moment ago: a finger on its way to them stops nothing
                    LaunchedEffect(Unit) { delay(800); came = false }
                    stop { came } // not [stopHold]: it isn't where Send was
                }
                if (hasExpand) IconTap(onClick = { onWriting(Writing.Half) }, label = "Larger writing space", modifier = Modifier.testTag("expand")) { StrokeIcon(Ico.expand, T.text2, 18.dp) }
                if (holding == null) IconTap(onClick = { onMic(target) }, label = "Voice input") { StrokeIcon(Ico.mic, T.text2, 21.dp) }
                when {
                    holding != null && target == null -> Row(
                        Modifier.testTag("undoSend").widthIn(max = undoWidth).heightIn(min = 48.dp).clip(T.pill).background(T.surface3).clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Undo send") { model.undoSend() }
                            // TalkBack says it once, not each second: the changing count isn't part of what it reads
                            .clearAndSetSemantics { contentDescription = "Sending in a few seconds. Undo."; liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite; role = androidx.compose.ui.semantics.Role.Button; onClick("Undo send") { model.undoSend(); true } }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Sending in ${(holding + 999) / 1000} s", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false))
                        Text("Undo", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    // Off, it still says why when it is tapped.
                    !empty -> IconTap(onClick = sendTap, label = "Send", background = if (sendOff) T.surface3 else T.gold,
                        modifier = Modifier.testTag("send").then(if (sendOff) Modifier.semantics { stateDescription = "Off. Answer $agentName first" } else Modifier)) { StrokeIcon(Ico.send, if (sendOff) T.text3 else T.onGold, 20.dp) }
                    busy -> stop { stopHold }
                    else -> Unit
                }
            }
            androidx.compose.foundation.layout.Column(Modifier.then(if (open) Modifier.fillMaxHeight() else Modifier)) {
                Row(
                    Modifier.fillMaxWidth().then(when {
                        open -> Modifier.weight(1f)
                        below -> Modifier.weight(1f, fill = false)
                        else -> Modifier.heightIn(min = 56.dp)
                    }).padding(6.dp),
                    verticalAlignment = if (open) Alignment.Top else Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (target == null && !open && !below) IconTap(onClick = onAttach, label = "Attach", enabled = holding == null) { StrokeIcon(Ico.plus, T.text2, 22.dp) }
                    Box(Modifier.weight(1f).then(if (open) Modifier.fillMaxHeight() else Modifier).padding(start = if (target == null && !open && !below) 4.dp else 12.dp, end = if (!open && !below) 4.dp else 12.dp)) {
                        key(target?.id, target?.generation) {
                            // Text set by the app (a picked skill, a restored answer) puts the cursor at the end.
                            var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(draft, androidx.compose.ui.text.TextRange(draft.length))) }
                            if (field.text != draft) field = androidx.compose.ui.text.input.TextFieldValue(draft, androidx.compose.ui.text.TextRange(draft.length))
                            BasicTextField(
                                value = field,
                                // The keyboard may report the same words once more after Send has emptied the box (only the cursor or its underline changed): nothing was written.
                                onValueChange = { if (it.text != field.text) { stopHold = false; setText(it.text) }; field = it }, readOnly = holding != null,
                                textStyle = style,
                                cursorBrush = SolidColor(T.gold), maxLines = if (open) Int.MAX_VALUE else 6,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                modifier = Modifier.fillMaxWidth().then(if (open) Modifier.fillMaxHeight() else Modifier).focusRequester(focus).onFocusChanged { model.boxInUse = it.isFocused }
                                    // #57: with a keyboard, Ctrl+Enter sends (Enter alone is a new line, as before)
                                    .onPreviewKeyEvent { e ->
                                        val ctrlEnter = e.isCtrlPressed && (e.key == androidx.compose.ui.input.key.Key.Enter || e.key == androidx.compose.ui.input.key.Key.NumPadEnter)
                                        if (ctrlEnter && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && !empty && !open && e.nativeKeyEvent.repeatCount == 0) sendTap()
                                        ctrlEnter // never a new line; held down, it sends once
                                    }
                                    .testTag("composer").semantics { contentDescription = if (target != null) "Your answer" else "Message" },
                                decorationBox = { inner ->
                                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = if (open) 8.dp else 4.dp),
                                        contentAlignment = if (open) Alignment.TopStart else Alignment.CenterStart,
                                    ) {
                                        if (draft.isEmpty()) Text(placeholder, color = T.placeholder, fontFamily = Inter, fontSize = 16.sp, maxLines = if (target != null && !answerFirst) 3 else 1, overflow = TextOverflow.Ellipsis,
                                            // Keep the hint readable on its own, without merging it into the editable draft.
                                            modifier = Modifier.testTag("composerPlaceholder").semantics(mergeDescendants = true) {})
                                        // DEC-10: begun, the box still says what it is, not only by its edge (the desk's title says it there).
                                        androidx.compose.foundation.layout.Column {
                                            if (target != null && draft.isNotEmpty() && !open) Text("Your answer", color = T.gold, fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, modifier = Modifier.testTag("answerCaption").clearAndSetSemantics {}) // the field's own label says it
                                            Box(Modifier.testTag("composerTextContent")) { inner() }
                                        }
                                    }
                                },
                            )
                        }
                    }
                    if (!open && !below) actions()
                }
                if (below) Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (target == null) IconTap(onClick = onAttach, label = "Attach", enabled = holding == null) { StrokeIcon(Ico.plus, T.text2, 22.dp) } // where it was
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(4.dp)) { actions() }
                }
            }
        }
        }
        // Center the 48dp target on the border without adding layout height. Behind the editor, it never steals
        // a tap meant for the draft. Its upper half stays close to the border, below the centers of controls above it.
        if (holding == null) {
            Box(
                Modifier.align(Alignment.TopCenter).offset(y = (-24).dp).size(width = 72.dp, height = 48.dp).zIndex(-1f).testTag("deskGrip")
                    .pullSteps(writing, true, onWriting)
                    .then(if (!open) Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Larger writing space") { onWriting(Writing.Half) }
                        .semantics { contentDescription = "Pull up for more room to write" } else Modifier),
            )
            Box(Modifier.align(Alignment.TopCenter).size(width = 36.dp, height = 4.dp).testTag("deskGripHandle").background(T.lineStrong, T.chip))
        }
    }
}

/** #117: how far the box is pulled up. Closed is the ordinary box; Half leaves the conversation above it; Full has the screen. */
enum class Writing { Closed, Half, Full }

/** The desk's share of the room above the keyboard (under the top bar) when half open. */
private const val HALF = 0.5f

/** #117: a slide up or down moves the desk one step, past [STEP_DP]; past [FAR_DP], two. Counted when the finger lifts (the box
 *  moving under a finger that is still down would count twice), so the desk settles at one of its two points. Only the view changes. */
private fun Modifier.pullSteps(now: Writing, enabled: Boolean, then: (Writing) -> Unit): Modifier = composed {
    val at by androidx.compose.runtime.rememberUpdatedState(now)
    val go by androidx.compose.runtime.rememberUpdatedState(then)
    if (!enabled) return@composed this
    pointerInput(Unit) {
        val step = STEP_DP.dp.toPx(); val far = FAR_DP.dp.toPx()
        var moved = 0f
        detectVerticalDragGestures(onDragStart = { moved = 0f }, onDragEnd = {
            val by = when { moved < -far -> 2; moved < -step -> 1; moved > far -> -2; moved > step -> -1; else -> 0 }
            val to = Writing.entries[(at.ordinal + by).coerceIn(0, Writing.entries.lastIndex)]
            if (to != at) go(to)
        }) { change, dy -> moved += dy; change.consume() }
    }
}
private const val STEP_DP = 40
private const val FAR_DP = 200

val BUILT_INS = listOf("/new", "/model", "/stop", "/retry", "/title", "/branch")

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
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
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
import app.talaria.chat.SendPlan
import app.talaria.chat.Goes
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.compose.runtime.key
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import app.talaria.api.Prompt
import kotlinx.coroutines.delay
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun Composer(
    model: ChatModel, agentName: String, busy: Boolean, stopping: Boolean, focus: FocusRequester,
    onStop: () -> Unit, onAttach: () -> Unit, onMic: (Prompt?) -> Unit, onCommand: (String) -> Unit,
    writing: Writing = Writing.Closed, onWriting: (Writing) -> Unit = {}, waiting: Boolean = false,
    /** WRITE-2: what Send does with a message now. */
    plan: SendPlan = SendPlan(Goes.Message),
    /** WRITE-1: the task Stop is for, while [busy]. */
    taskId: String? = null,
    /** 0.0.3: an agent works in this chat now ([atWork]): the edge is bright. Out of [sight] its light stands still. */
    working: Boolean = false, sight: Boolean = true,
    /** 0.0.5: what the newest reply suggests to type next ([ChatModel.suggestion]): only there while the box is empty. [staysPut]: see [keepsPlaceAbove]. */
    suggestion: String? = null, staysPut: Modifier = Modifier,
    /** HAND-13: a key the "/" menu takes for itself ([SlashKeys]). */
    menuKeys: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { false },
) {
    // Which question the box answers (null = the ordinary message). Typing and Send below are tied to this
    // value, so a question closing at that very moment can't turn an answer into a message, or the reverse.
    val target = model.answering
    val draft = if (target != null) model.ownWords.answerText(target) else model.draft
    val setText: (String) -> Unit = { if (target != null) model.ownWords.setAnswer(target, it) else model.draft = it }
    // The field's own words, one with the draft ([BoxText]). Another question, or the message again, is another field.
    val words = remember(target?.id, target?.generation) { BoxText(draft) }
    val view = LocalView.current
    val settle = {
        words.settle({ if (target != null) model.ownWords.answerText(target) else model.draft }, { setText(it) }, closed = model.holding != null) {
            if (model.ownWords.boxInUse) view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.restartInput(view)
        }
    }
    val shown by remember(words) { androidx.compose.runtime.derivedStateOf { words.field.text.toString() } }
    shown // changed in the field alone, it is taken in too
    androidx.compose.runtime.SideEffect(settle)
    // Another agent, and both boxes are empty: nothing is written, but what was typed for the one is no step of the other's.
    androidx.compose.runtime.DisposableEffect(words, model.agentId) { onDispose { words.field.undoState.clearHistory() } }
    // DEC-10: a question that takes the empty box by itself opens no keyboard, and closes none: the new field has the cursor if the old one was being typed in.
    val keyboardUp = WindowInsets.isImeVisible
    val hadCursor = remember(target) { model.ownWords.boxInUse && keyboardUp }
    androidx.compose.runtime.DisposableEffect(model) { onDispose { model.ownWords.boxInUse = false } }
    LaunchedEffect(target) { if (target != null && hadCursor) runCatching { focus.requestFocus() } }
    val answerFirst = model.ownWords.answerFirst
    val toaster = app.talaria.ui.common.LocalToaster.current
    // The box just changed back under the owner's finger: ignore Send for a moment.
    // Second review: each reason to wait has its own flag, so the end of an older wait never ends a newer one (Done just after a
    // question closed still waits its whole moment).
    var questionHold by remember { mutableStateOf(false) }
    var doneHold by remember { mutableStateOf(false) }
    // #191: for a moment after a Send, a tap on Stop doesn't stop the task just started or added to. Only this button.
    var stopHold by remember { mutableStateOf(false) }
    var sendTaps by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(sendTaps) { if (stopHold) { delay(800); stopHold = false } }
    // WRITE-1: Stop and + take turns at the left end. The one that has just come up (or Stop, now for another task) is under a finger that
    // was on its way to the one before it: for the same moment it does nothing. On from the very frame it is drawn in; not as the chat opens.
    val leftHold by pausedAfter(busy to taskId)
    var lastTarget by remember { mutableStateOf<Prompt?>(null) }
    LaunchedEffect(target) {
        val closed = lastTarget != null && target != lastTarget
        lastTarget = target
        // An answer begun earlier comes up by itself, with a Send that works: also not under a finger on its way.
        questionHold = closed || target != null && draft.isNotBlank() // also released when another question takes the box before the wait is over
        if (questionHold) { delay(800); questionHold = false }
    }
    val empty = draft.isBlank() && (target != null || model.files.isEmpty())
    // WRITE-2: what Send does with these words has changed by itself (its task was accepted, ended, failed to go, or is the next one).
    val goes = plan.goes
    val planHold by pausedAfter(goes to plan.task.takeIf { goes != Goes.Message }, own = model.plans.choices to empty, on = !empty && target == null)
    val cmd = draft.trim().split(' ').first().let { w -> BUILT_INS.firstOrNull { it.equals(w, ignoreCase = true) } } // phone keyboards like a capital
    // DEC-10: something else has to be answered first. A command of the app's own isn't for the task.
    val sendOff = answerFirst && (target != null || appCommand(draft) == null)
    /** What Send says of a message that doesn't go now: its clock, in words. (With something attached it doesn't go at all while a task runs.) */
    val waits = goes.words?.takeIf { !empty && !sendOff && target == null && appCommand(draft) == null && model.files.isEmpty() }
    val open = writing != Writing.Closed
    /** WRITE-6: sent from the large box: once the words have gone it makes room again. Not sent after all, it stays. */
    var sentOpen by remember { mutableStateOf(false) }
    /** Send, from the button or Ctrl+Enter on a keyboard (#57). */
    val sendTap: () -> Unit = {
        settle()
        if (questionHold || doneHold || planHold) Unit // read when tapped, not when drawn (re-check: a tap in the frame after Done)
        // WRITE-6: at full size what waits for the owner is out of sight: seen first, and nothing goes with that tap.
        else if (writing == Writing.Full && waiting) onWriting(Writing.Half)
        // The title says what Send does: a frame behind the task, it isn't true any more.
        else if (open && target == null && plan != model.plan()) Unit
        else if (sendOff) toaster.show("Answer $agentName first. Your words are kept.")
        else {
            stopHold = true; sendTaps++; sentOpen = open && model.cardWait == null // a card's words are on their way: this Send does nothing
            if (target != null) model.ownWords.sendAnswer(target)
            else if (cmd != null && draft.trim().length == cmd.length) { model.draft = ""; onCommand(cmd) }
            else if (cmd == "/title") onCommand(cmd + " " + draft.trim().drop(cmd.length).trim().replace(Regex("\\s+"), " ")) // the name after it: the screen empties the box if it can be used
            else model.send(plan)
        }
    }
    val placeholder = when {
        answerFirst -> "Answer $agentName first…"
        target != null -> if (target.choices.isEmpty()) "Type your answer…" else "Or type your own answer…"
        busy -> if (stopping) "Waits until it's done…" else "Add to the task…"
        else -> "Ask $agentName…"
    }
    // #117 the writing desk: the same box pulled up, the same text and cursor (no copy), with the same buttons in the same places (WRITE-6).
    // It belongs to what is being written (the screen keys it): a question that closes closes it too.
    val holding = model.holding // #57: Send tapped, waiting to go: the box can't change until it goes or is taken back
    if (open) androidx.activity.compose.BackHandler(enabled = !app.talaria.ui.common.LocalLocked.current) { onWriting(Writing.Closed) }
    LaunchedEffect(open) { if (open) runCatching { focus.requestFocus() } }
    val going = empty || holding != null
    LaunchedEffect(going, sentOpen) { if (going && sentOpen) { sentOpen = false; onWriting(Writing.Closed) } } // also while it waits for Undo: that gives the ordinary box back, with the words
    // #117 review: the box just got smaller under the owner's finger: Send waits a moment, as when a question closes. The box doesn't
    // animate its size, so nothing slides under the finger meanwhile.
    var wasSize by remember { mutableStateOf(writing) }
    LaunchedEffect(writing) {
        val smaller = writing < wasSize
        wasSize = writing
        if (smaller) doneHold = true
        if (doneHold) { // also when the box is pulled up again before the pause is over: that ends the wait begun here
            delay(800)
            doneHold = false
        }
    }
    val title = when {
        sendOff -> "Answer $agentName first"
        target != null -> "Your answer"
        appCommand(draft) != null -> appCommand(draft)!!
        goes == Goes.Message || model.files.isNotEmpty() -> "Message to $agentName"
        goes == Goes.Now -> "Adds to the running task"
        goes == Goes.IfOk -> "Waits until it succeeds"
        goes == Goes.Waiting -> "Adds to what's waiting"
        else -> "Waits until it's done"
    }
    // #117 review: at full a question or approval that comes is out of sight: said here, one tap back to half to see it.
    val lookFirst: @Composable (Modifier) -> Unit = { m ->
        Text("Waiting for you · tap to see", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = m.heightIn(min = 48.dp).clip(T.chip)
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onWriting(Writing.Half) }
            .wrapContentHeight().padding(horizontal = 6.dp).testTag("deskWaiting").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
    }
    val titled: @Composable (Modifier) -> Unit = { m ->
        Text(title, color = T.text2, fontFamily = Inter, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = m.testTag("deskTitle").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
    }
    val smaller: @Composable () -> Unit = {
        val to = if (writing == Writing.Full) Writing.Half else Writing.Closed
        IconTap(onClick = { onWriting(to) }, label = "Smaller writing space", modifier = Modifier.testTag("writing$to")) { StrokeIcon(Ico.shrink, T.text2, 18.dp) }
    }
    val under = if (WindowInsets.isImeVisible) 6.dp else 22.dp // #191: on the keyboard it needs no gap
    BoxWithConstraints(
        staysPut.then(when (writing) { Writing.Full -> Modifier.fillMaxHeight(); Writing.Half -> Modifier.half(); Writing.Closed -> Modifier })
            .pullSteps(writing, holding == null, onWriting).zIndex(-1f)
            .testTag("composerContainer").padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = under),
    ) {
        // Behind all that is in the box. Answering a question it has another edge (DEC-10): the light alone would say nothing.
        EdgeOfBox(if (target != null) BoxEdge.Answering else if (working && !stopping) BoxEdge.Working else BoxEdge.Quiet,
            moves = sight && !model.covered && !app.talaria.ui.common.LocalLocked.current && !app.talaria.ui.common.LocalCovered.current, radius = if (open) 18.dp else 28.dp, above = 8.dp, below = minOf(under, HALO), modifier = Modifier.matchParentSize().zIndex(-2f))
        val short = open && maxHeight < SHORT // sideways with the keyboard up: the title and its arrow share the line of the buttons, or no line of the words would show
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxWidth().then(if (open) Modifier.fillMaxHeight() else Modifier).testTag(if (open) "writingDesk" else "composerSurface"),
        ) {
        if (open && !short) Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            titled(Modifier.weight(1f)); smaller()
        }
        if (writing == Writing.Full && waiting && !short) lookFirst(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp))
        BoxWithConstraints(Modifier.fillMaxWidth().then(if (open) Modifier.weight(1f) else Modifier)) {
            // Leave the draft its own line where the controls would crowd it. The controls keep their full touch targets;
            // Undo can wrap too, rather than stealing the draft's width at large text sizes.
            val hasExpand = (draft.length > 80 || '\n' in draft) && holding == null
            val minRowWidth = if (hasExpand) 420.dp else 360.dp
            // #191: not at the first letter, but once the words need a second line; then it stays so until the box is empty.
            val style = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 22.sp, color = T.text)
            val measurer = rememberTextMeasurer(); val density = LocalDensity.current
            val beside = with(density) { (maxWidth - (if (target == null || busy) 176.dp else 132.dp)).roundToPx() } // what + or Stop, voice, Send and the room between them leave of one row
            var twoRows by remember(target) { mutableStateOf(false) }
            if (empty) twoRows = false
            else if (!open && maxWidth < minRowWidth && !twoRows) twoRows = hasExpand || measurer.measure(draft, style, softWrap = false, maxLines = 1).size.width > beside
            // 0.0.5: the suggestion, not in the writing desk. The box keeps the room it was given until it is empty without one: using it, or typing over it, changes no height.
            val offered = suggestion.takeIf { !open }
            // Come up by itself, its label is under a finger that was on its way to the box: for the usual moment that finger finds the box. Space isn't paused, nor is one that is back because the owner emptied the box.
            val useHold by pausedAfter(offered, own = empty to open)
            var roomFor by remember(model, target) { mutableStateOf<String?>(null) }
            if (offered != null) roomFor = offered else if (draft.isEmpty() || open) roomFor = null
            val low = LocalConfiguration.current.screenHeightDp < 480 // sideways: one line of it
            // How wide its words are on one line, and its label beside them.
            val wide = roomFor?.let { with(density) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width to (USE_GAP + 2.dp).roundToPx() + 2 * usePad(fontScale).roundToPx() + measurer.measure(USE, useStyle, softWrap = false, maxLines = 1).size.width } }
            // On a phone always a line of its own; where there is room for it and its label in the one row, that is all it needs.
            val inOneRow = wide != null && maxWidth >= 420.dp && (low || wide.first + wide.second <= beside)
            // WRITE-1: the controls stand along the lower edge either way, so none of them moves when this changes. Large text always gets its own line.
            val below = !open && (twoRows && maxWidth < 420.dp || density.fontScale >= 1.5f || holding != null || wide != null && !inOneRow)
            val lineRoom = if (below) with(density) { (maxWidth - 36.dp).roundToPx() } else beside
            val useBeside = wide != null && (!below || wide.first + wide.second <= lineRoom)
            val wordsHigh = roomFor?.takeIf { wide!!.first > lineRoom && !low }?.let { with(density) { measurer.measure(androidx.compose.ui.text.AnnotatedString(it), style, maxLines = 3, overflow = TextOverflow.Ellipsis, constraints = androidx.compose.ui.unit.Constraints(maxWidth = lineRoom)).size.height.toDp() } }
            val keyboard = LocalSoftwareKeyboardController.current
            val useIt: () -> Unit = { if (offered != null && model.useSuggestion(offered)) { runCatching { focus.requestFocus() }; keyboard?.show() } } // the words are the draft now, unsent
            val undoWidth = (maxWidth - 64.dp).coerceAtLeast(48.dp)
            // WRITE-1: the left end: Stop while a task runs (nothing can be attached to it), else +.
            val left: @Composable () -> Unit = {
                // A message that waits for Undo was for the task as it ran: stopped, the words stay in the box.
                if (busy) IconTap(onClick = { if (!stopHold && !leftHold) { model.undoSend(); onStop() } }, label = if (stopping) "Stopping" else "Stop task", background = T.text, enabled = !stopping, saysName = false, modifier = Modifier.testTag("stop")) {
                    if (stopping) Spinner(T.bg, 16.dp) else Box(Modifier.background(T.bg, androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).padding(6.5.dp))
                } else if (target == null) IconTap(onClick = { if (!leftHold) model.onItsWay()?.let { toaster.show(it) } ?: onAttach() }, label = "Attach", enabled = holding == null) { StrokeIcon(Ico.plus, T.text2, 22.dp) }
            }
            val hasLeft = busy || target == null
            val actions: @Composable () -> Unit = {
                if (hasExpand && !open) IconTap(onClick = { onWriting(Writing.Half) }, label = "Larger writing space", modifier = Modifier.testTag("expand")) { StrokeIcon(Ico.expand, T.text2, 18.dp) }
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
                    // WRITE-1: always there, faded with nothing to send. Off because something has to be answered first, it still says why when it is tapped.
                    else -> Box { IconTap(onClick = sendTap, label = "Send", background = if (sendOff || empty) T.surface3 else T.gold, enabled = !empty, saysName = false,
                        modifier = Modifier.testTag("send").then(if (sendOff) Modifier.semantics { stateDescription = "Off. Answer $agentName first" } else if (waits != null) Modifier.semantics { stateDescription = waits } else Modifier)) {
                        StrokeIcon(Ico.send, if (sendOff || empty) T.text3 else T.onGold, 20.dp) }
                        if (waits != null) Box(Modifier.align(Alignment.BottomEnd).size(20.dp).background(T.bg, androidx.compose.foundation.shape.CircleShape).testTag("sendsLater"), contentAlignment = Alignment.Center) { StrokeIcon(Ico.clock, T.gold, 14.dp) }
                    }
                }
            }
            androidx.compose.foundation.layout.Column(Modifier.then(if (open) Modifier.fillMaxHeight() else Modifier)) {
                Row(
                    Modifier.fillMaxWidth().then(when {
                        open -> Modifier.weight(1f)
                        below -> Modifier.weight(1f, fill = false)
                        else -> Modifier.heightIn(min = 56.dp)
                    }).padding(6.dp),
                    verticalAlignment = if (open) Alignment.Top else Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!open && !below) left()
                    Box(Modifier.weight(1f).then(if (open) Modifier.fillMaxHeight() else Modifier).padding(start = if (hasLeft && !open && !below) 4.dp else 12.dp, end = if (!open && !below) 4.dp else 12.dp)) {
                        key(target?.id, target?.generation) {
                            BasicTextField(
                                state = words.field,
                                inputTransformation = { words.typed(this, { if (target != null) model.ownWords.answerText(target) else model.draft }, { sentOpen = false; setText(it) }, closed = model.holding != null) { typed ->
                                    // One space alone, into the empty box: the words that are suggested there. Anything else is the owner's own, as typed.
                                    offered?.takeIf { typed == " " && model.useSuggestion(it) }
                                } }, readOnly = holding != null,
                                textStyle = style,
                                cursorBrush = SolidColor(T.gold), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = if (open) Int.MAX_VALUE else 6), scrollState = words.scroll,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                modifier = Modifier.fillMaxWidth().then(if (open) Modifier.fillMaxHeight() else Modifier).focusRequester(focus).onFocusChanged { model.ownWords.boxInUse = it.isFocused }
                                    .pullsFromWords(words.scroll, writing, holding == null, onWriting)
                                    // HAND-13: before the keyboard app sees the key: that one may take a real key for itself, and what it sends of its own never comes by here.
                                    .onPreInterceptKeyBeforeSoftKeyboard { e -> holding == null && menuKeys(e).also { if (it) settle() } } // what it picked is in the box before the next letter comes
                                    .takesPictures(model, answer = target != null, { toaster.show(it) }) // WRITE-13
                                    // #57: with a keyboard, Ctrl+Enter sends (Enter alone is a new line, as before)
                                    .onPreviewKeyEvent { e ->
                                        val ctrlEnter = e.isCtrlPressed && (e.key == androidx.compose.ui.input.key.Key.Enter || e.key == androidx.compose.ui.input.key.Key.NumPadEnter)
                                        if (ctrlEnter && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && !empty && e.nativeKeyEvent.repeatCount == 0) sendTap()
                                        ctrlEnter // never a new line; held down, it sends once
                                    }
                                    .testTag("composer").semantics { contentDescription = if (target != null) "Your answer" else "Message" },
                                decorator = { inner ->
                                    Box(Modifier.takesNoDrops().fillMaxWidth().heightIn(min = maxOf(48.dp, (wordsHigh ?: 0.dp) + 8.dp)).padding(vertical = if (open) 8.dp else 4.dp),
                                        contentAlignment = if (open || wordsHigh != null) Alignment.TopStart else Alignment.CenterStart,
                                    ) {
                                        if (draft.isEmpty() && offered == null) Text(placeholder, color = T.placeholder, fontFamily = Inter, fontSize = 16.sp, maxLines = if (target != null && !answerFirst) 3 else 1, overflow = TextOverflow.Ellipsis,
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
                        // Over the field, which takes every tap but the label's. The words are not the field's own: a screen reader hears them from the label.
                        if (offered != null) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = if (useBeside) 0.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(offered, style = style, color = T.placeholder, maxLines = if (low) 1 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).testTag("suggestion").clearAndSetSemantics {})
                            if (useBeside) UseLabel(offered, Modifier.padding(start = USE_GAP), useHold, useIt)
                        }
                    }
                    if (!open && !below) actions()
                }
                val useUnder = below && wide != null && !useBeside && holding == null
                if (below || open) Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp), verticalAlignment = if (useUnder) Alignment.Bottom else Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    left() // where it was
                    if (short) { val m = Modifier.weight(1f).padding(start = 6.dp); if (writing == Writing.Full && waiting) lookFirst(m) else titled(m); smaller(); actions() } else
                    {
                        if (useUnder) Box(Modifier.weight(1f).padding(start = 2.dp)) { UseLabel(offered, Modifier, useHold, useIt) } // used or typed over, it leaves its room
                        FlowRow(if (useUnder) Modifier else Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(4.dp)) { actions() }
                    }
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
                    .then(if (writing != Writing.Full) Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Larger writing space") { onWriting(if (open) Writing.Full else Writing.Half) }
                        .semantics { contentDescription = "Pull up for more room to write" } else Modifier),
            )
            // Drawn just inside the edge, so that it cuts no gap in the light, and above the words' first line.
            Box(Modifier.align(Alignment.TopCenter).padding(top = 5.dp).size(width = 36.dp, height = 4.dp).testTag("deskGripHandle").background(T.lineStrong, T.chip))
        }
    }
}

private const val USE = "Space to use" // 0.0.5, the label of the suggestion
private val USE_GAP = 10.dp
private val useStyle = TextStyle(fontFamily = Inter, fontSize = 13.sp, lineHeight = 15.sp)
private fun usePad(fontScale: Float) = (6 + 4 * fontScale).dp

/** 0.0.5: the label beside the suggested [words], with 48 dp to tap; null: only its room. [held]: a tap goes to what is under it. For a screen reader it is the suggestion, which the box's own text never is. */
@Composable
private fun UseLabel(words: String?, modifier: Modifier, held: Boolean, onUse: () -> Unit) {
    val taps = if (words == null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier.testTag("useSuggestion").clip(T.pill).then(if (held) Modifier else Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onUse))
        .clearAndSetSemantics { contentDescription = "Suggestion: $words"; role = androidx.compose.ui.semantics.Role.Button; onClick("Put it in the box") { onUse(); true } }
    Box(modifier.then(taps).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Text(USE, style = useStyle, color = T.text2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.border(1.dp, T.lineTap, T.pill).padding(horizontal = usePad(LocalDensity.current.fontScale), vertical = 6.dp))
    }
}

/**
 * What a finger may be on its way to has changed by itself: for a moment a tap there does nothing, from the very frame it is drawn in. [own]: what
 * the owner does; changed along with it, it is no surprise. Each such change starts the moment anew, and only its own time ends it.
 */
@Composable
internal fun pausedAfter(what: Any?, own: Any? = null, on: Boolean = true): androidx.compose.runtime.State<Boolean> {
    val was = remember { arrayOf(what, own) }
    val times = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val paused = remember { mutableStateOf(false) }
    if (on && what != was[0] && own == was[1]) { paused.value = true; times.intValue++ }
    was[0] = what; was[1] = own
    LaunchedEffect(times.intValue) { if (paused.value) { delay(800); paused.value = false } }
    return paused
}

/** #117: how far the box is pulled up. Closed is the ordinary box; Half leaves the conversation above it; Full has the screen. */
enum class Writing { Closed, Half, Full }

/** The desk's share of the room above the keyboard (under the top bar) when half open. */
private const val HALF = 0.5f
/** Half of that, but never too small for a line of words between its buttons. */
private fun Modifier.half() = layout { m, c ->
    val h = maxOf((c.maxHeight * HALF).toInt(), 150.dp.roundToPx()).coerceAtMost(c.maxHeight)
    val p = m.measure(c.copy(minHeight = h, maxHeight = h)); layout(p.width, p.height) { p.place(0, 0) }
}
private val SHORT = 200.dp

/**
 * 0.0.6: at full size the box starts under what the phone keeps for itself at the top, which is more than its status bar: a pull down that begins there
 * opens the notifications, and the grip lay in it. Where the room is short (sideways, the keyboard up) that would cost a line of the words: there it
 * stays, and is pulled by its title. After the status bar's own padding, which is taken off.
 */
@Composable
internal fun Modifier.belowThePhones(): Modifier {
    val phones = WindowInsets.mandatorySystemGestures; val bar = WindowInsets.statusBars
    return layout { m, c ->
        val more = (phones.getTop(this) - bar.getTop(this)).coerceAtLeast(0).takeIf { c.maxHeight - it >= (SHORT + 40.dp).roundToPx() } ?: 0
        val p = m.measure(c.copy(minHeight = (c.minHeight - more).coerceAtLeast(0), maxHeight = c.maxHeight - more))
        layout(p.width, p.height + more) { p.place(0, more) }
    }
}

/** #117: a slide up or down moves the desk one step, past [STEP_DP]; past [FAR_DP], two. Counted when the finger lifts (the box
 *  moving under a finger that is still down would count twice), so the desk settles at one of its two points. Only the view changes. */
private fun Modifier.pullSteps(now: Writing, enabled: Boolean, then: (Writing) -> Unit): Modifier = composed {
    val at by androidx.compose.runtime.rememberUpdatedState(now)
    val go by androidx.compose.runtime.rememberUpdatedState(then)
    if (!enabled) return@composed this
    pointerInput(Unit) {
        var moved = 0f
        detectVerticalDragGestures(onDragStart = { moved = 0f }, onDragEnd = {
            val to = at.pulled(moved, this); if (to != at) go(to)
        }) { change, dy -> moved += dy; change.consume() }
    }
}
/** Where a slide of [moved] pixels leaves it. */
internal fun Writing.pulled(moved: Float, d: androidx.compose.ui.unit.Density): Writing {
    val step = with(d) { STEP_DP.dp.toPx() }; val far = with(d) { FAR_DP.dp.toPx() }
    val by = when { moved < -far -> 2; moved < -step -> 1; moved > far -> -2; moved > step -> -1; else -> 0 }
    return Writing.entries[(ordinal + by).coerceIn(0, Writing.entries.lastIndex)]
}
private const val STEP_DP = 40
private const val FAR_DP = 200

/** The command of the app's own that [draft] is, whole (or a /title and its name). Other words with one in front are a message. */
internal fun appCommand(draft: String): String? = draft.trim().let { d -> BUILT_INS.firstOrNull { it.equals(d.substringBefore(' '), ignoreCase = true) }?.takeIf { it == "/title" || d.length == it.length } }

val BUILT_INS = listOf("/new", "/model", "/stop", "/retry", "/title", "/branch")

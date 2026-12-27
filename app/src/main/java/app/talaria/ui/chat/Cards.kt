package app.talaria.ui.chat

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.ApprovalDeadline
import app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
import app.talaria.api.Prompt
import app.talaria.api.approvalDeadline
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.chat.Goes
import app.talaria.run.ApprovalKind
import app.talaria.run.QuestionText
import app.talaria.run.Failure
import app.talaria.run.ModelLimit
import app.talaria.run.RunError
import app.talaria.run.Why
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.coversTaps
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val cardTitle get() = TextStyle(fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = T.text)
private val cardBody get() = TextStyle(fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, color = T.text2)

/** Everything pinned between the conversation and the composer (§5.3). */
@Composable
fun AboveComposer(model: ChatModel, tracker: RunTracker?, s: RunUi?, agentName: String, focus: FocusRequester, plan: ChatModel.Plan, modifier: Modifier = Modifier, closeFind: () -> Unit = {}, signature: (@Composable () -> Unit)? = null, writing: Writing = Writing.Closed, coveredBeside: Boolean = false, /** Nothing live is shown over the history. */ settled: Boolean = false, /** Find has the message box's place. */ boxHidden: Boolean = false, /** A prompt closed what was being typed in. */ typed: AfterTyping = remember { AfterTyping() }, versionNow: (suspend () -> String?)? = null) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val locked = androidx.compose.runtime.rememberUpdatedState(app.talaria.ui.common.LocalLocked.current)
    val underLock = app.talaria.ui.common.LocalCovered.current || locked.value
    // 1.10.0: a tap on the queued chip reads all of it, and can take it back into the box to change it. The task it waits
    // for is kept with it: if that task hands it over meanwhile, what is open stays, and Take back says it had already gone.
    var reading by remember { mutableStateOf<Triple<RunTracker, String, Boolean>?>(null) } // and whether it waits for a clean finish, as it was when opened
    var readingHeld by remember { mutableStateOf(false) }
    var combine by remember { mutableStateOf<RunTracker?>(null) }
    var readingUndelivered by remember(model.undelivered) { mutableStateOf(false) }
    fun takeBack(t: RunTracker) {
        reading = null; combine = null
        scope.launch {
            when (model.takeQueuedBack(t)) {
                ChatModel.TakenBack.Yes -> { toaster.show("Back in the message box. It won't be sent by itself."); runCatching { focus.requestFocus() } }
                ChatModel.TakenBack.AlreadySent -> toaster.show(ChatModel.ALREADY_SENT)
                ChatModel.TakenBack.Held -> toaster.show(ChatModel.KEPT_BELOW)
                ChatModel.TakenBack.NotSaved -> toaster.show("Couldn't save. Try again.")
            }
        }
    }
    reading?.let { (t, q, ifOk) -> QueuedSheet(q, onTakeBack = { if (model.draft.isNotBlank()) { reading = null; combine = t } else takeBack(t) }, onDismiss = { reading = null },
        title = queuedWords(ifOk)) }
    fun editHeld() { readingHeld = false; model.editHeld { m -> if (m == app.talaria.data.Drafts.Moved.Yes) runCatching { focus.requestFocus() } else if (m == app.talaria.data.Drafts.Moved.NotSaved) toaster.show("Couldn't save. Try again.") } }
    model.heldBack?.takeIf { readingHeld }?.let { q -> QueuedSheet(q, onTakeBack = ::editHeld, onDismiss = { readingHeld = false }, title = "Not sent: the task didn't succeed", action = "Edit in the message box") }
    model.undelivered?.takeIf { readingUndelivered }?.let { q -> QueuedSheet(q, onTakeBack = { readingUndelivered = false; model.sendUndelivered() }, onDismiss = { readingUndelivered = false }, title = "Didn't reach the agent in time", action = "Send now") }
    // These lie over the chat as its own sheets do: a waiting send is taken back, and a card under them waits a moment after they close.
    if (reading != null || combine != null || (readingHeld && model.heldBack != null) || (readingUndelivered && model.undelivered != null)) app.talaria.ui.common.CoversTheChat()
    // What is typed already isn't overwritten or quietly merged: asked first.
    combine?.let { t -> app.talaria.ui.common.ConfirmDialog("Add it to your message?", "There's already text in the message box. The queued message goes after it, and nothing is sent until you send it.", "Add it",
        onConfirm = { takeBack(t) }, onDismiss = { combine = null }) }
    // #117: an approval on the decision desk has the whole screen (the screen hides the rest): it scrolls in itself.
    val onDesk = deskPrompt(model, s) != null
    // WRITE-9: removed words that are back in the box, with the cursor after them. Not while Find or an approval on the full screen hides it.
    androidx.compose.runtime.DisposableEffect(model, boxHidden, onDesk) {
        val toBox = { scope.launch { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; if (!locked.value && !model.covered) runCatching { focus.requestFocus() } }; Unit }
        if (!boxHidden && !onDesk) model.toBox = toBox
        onDispose { if (model.toBox === toBox) model.toBox = null }
    }
    // DEC-2: where the approval's command and buttons stand, for the strip that says how much of it is cut off. Whether the command's
    // end has been on screen (SEC-1) is kept from the card to the desk and back. Both are of one exact prompt as it looks.
    val waiting = s?.prompts?.firstOrNull { it.kind == Prompt.Kind.Approval }
    val lookWaiting = waiting?.let { s?.localId to look(it) }
    // VIS-12: the approval or question comes into its place and leaves it gently. Until it has settled no finger on it counts, the command
    // isn't read (SEC-1), there is no strip, and the pause before an Allow works hasn't begun.
    val now = if (tracker == null) null else waiting ?: s?.prompts?.firstOrNull { it.kind == Prompt.Kind.Clarify }
    val arrival = rememberArrival()
    val coming = arrival.of(now?.let { s?.localId to asked(it) })
    val settledIn = coming?.settled != false
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val readToEnd = remember(lookWaiting) { mutableStateOf(false) }
    val scroll = androidx.compose.runtime.key(lookWaiting) { androidx.compose.foundation.rememberScrollState() } // and is read from its top
    val byHand = rememberByHand(scroll)
    val place = remember(lookWaiting, onDesk) { InView() }
    var viewTop by remember { mutableFloatStateOf(0f) }
    var viewBottom by remember { mutableFloatStateOf(0f) }
    var viewHeight by remember { mutableIntStateOf(0) }
    var stripHeight by remember { mutableIntStateOf(0) }
    // The strip stays while a finger is on it, so a tap that began on it counts though the card's buttons come into view under it meanwhile.
    val held = remember(lookWaiting) { mutableStateOf(false) }
    // On the full screen it is the same strip (a short screen, where all of it scrolls as one), over that card's lower edge.
    val under = with(LocalDensity.current) { if (onDesk) DESK_MARGIN.toPx() else 0f }
    val stripWanted by remember(place, onDesk, coming) { derivedStateOf { held.value || (coming?.settled != false && place.cutBy(viewBottom - under)) } }
    // Only where it fits whole, its Deny at its full size: with less room (a keyboard on a phone held sideways, a split screen) there is
    // none, and the card scrolls to its own Deny.
    val cutOff by remember(place, onDesk, coming) { derivedStateOf { stripWanted && stripHeight <= viewHeight - under } }
    // Down to where the card can be seen: the strip lies over the rest (not measured yet: nothing counts as seen).
    val clearTo: () -> Float = { if (!cutOff) Float.MAX_VALUE else if (stripHeight == 0) 0f else viewBottom - under - stripHeight }
    Box(modifier.afterTyping(typed).onGloballyPositioned { c -> viewTop = c.positionInWindow().y; viewBottom = viewTop + c.size.height; viewHeight = c.size.height }) {
    // Gets what the message box leaves over. A long command or question scrolls in it, so its buttons can always be reached.
    CardStack(Modifier.padding(horizontal = 12.dp).then(if (onDesk) Modifier.fillMaxSize().padding(vertical = DESK_MARGIN) else Modifier.byHand(byHand).verticalScroll(scroll)).standsIn(typed, "cards").testTag("aboveComposer"), gap = 8.dp) {
        if (!onDesk) Comes(tracker?.takeIf { s?.lost == true }?.let { it to s!!.finishedSteps }) { (t, steps) ->
            RestartNotice(agentName, steps, waiting = model.goingOn == t.localId) {
                closeFind() // it hides the box
                model.goOnAfterRestart(t) { if (!locked.value) runCatching { focus.requestFocus() } }
            }
        }
        if (onDesk) androidx.compose.runtime.SideEffect { arrival.nothing() } // the full screen comes and goes at once
        if (s != null && tracker != null) {
            // A prompt comes, or comes back, under a finger that was on its way to something else (the box, another prompt, the
            // second half of a double tap): for a moment only Deny works, so nothing is answered that nobody has read.
            // #115: an explanation that fills in later moves the buttons as much, so it counts as another look.
            val lookNow = now?.let { s.localId to look(it) }
            var armedFor by remember { mutableStateOf<Any?>(null) }
            LaunchedEffect(lookNow, settledIn) { armedFor = null; if (lookNow != null && settledIn) { delay(NEXT_PROMPT_MS); armedFor = lookNow } }
            // #117 review: the writing desk opening, closing or changing size moves the cards (at full they weren't seen at all):
            // for a moment only Deny works, as for another prompt.
            // Its own pause (second review): one ending never ends the other early, so a prompt that comes just after the desk
            // moved still waits its whole moment, and the other way round.
            var lastWriting by remember { mutableStateOf(writing) }
            var deskStill by remember { mutableStateOf(true) }
            LaunchedEffect(writing) { if (writing != lastWriting) { lastWriting = writing; deskStill = false; delay(NEXT_PROMPT_MS); deskStill = true } }
            // #117 review (Bird's-eye view): a card that was under the outline or a sheet is under the finger that closed it: for a
            // moment after, only Deny works. (The decision desk covers the chat with this card itself, so it doesn't count.)
            val hidden = (model.covered && !onDesk) || coveredBeside || underLock // the app lock too, until its screen has gone: what came behind it hasn't been seen
            var coverHold by remember { mutableStateOf(hidden) }
            LaunchedEffect(hidden) { if (hidden) coverHold = true else if (coverHold) { delay(NEXT_PROMPT_MS); coverHold = false } }
            // The strip goes when the card's own buttons come into view, maybe under a finger on its way to it (the keyboard closes): the same pause.
            var stripHold by remember { mutableStateOf(false) }
            LaunchedEffect(cutOff) { if (cutOff) stripHold = true else if (stripHold) { delay(NEXT_PROMPT_MS); stripHold = false } }
            // The screen can be a frame behind the task: a tap counts only for a prompt that still waits exactly as it is drawn (#192).
            val mayTap: (Prompt) -> Boolean = { p -> coming?.settled != false && !coverHold && deskStill && !cutOff && !stripHold && armedFor == (s.localId to look(p)) && tracker.state.value.prompts.any { look(it) == look(p) } }
            val approvals = s.prompts.filter { it.kind == Prompt.Kind.Approval }
            // #191: what was tapped on each prompt goes with it: nothing of one ever shows on another.
            LaunchedEffect(s.localId, s.prompts.map(::asked)) { model.answersOnlyFor(s.prompts.map { s.localId to asked(it) }) }
            fun answerTo(p: Prompt) = model.answerTo(s.localId to asked(p)) { tracker.onItsWay(p)?.let { buttonOf(p, it.answer) to it.came } }
            // #153: another prompt is what to answer now; the suggestions were for the one denied before it.
            LaunchedEffect(s.prompts.isNotEmpty()) { if (s.prompts.isNotEmpty()) model.deniedFollowUp = null }
            approvals.firstOrNull()?.let { p -> androidx.compose.runtime.key(s.localId) {
                val minutes = model.agent?.approvalTimeoutMinutes ?: DEFAULT_APPROVAL_TIMEOUT_MINUTES
                ApprovalCard(p, agentName, index = 1, total = s.prompts.size, mayTap = { mayTap(p) }, scrolled = byHand::far, signature = signature,
                    estimatedMinutes = minutes, next = approvals.drop(1).mapNotNull { it.approvalDeadline(minutes) }.minByOrNull { it.atElapsedMs },
                    readToEnd = readToEnd, place = place, clearTo = clearTo, unseen = hidden || !settledIn, viewTop = { viewTop },
                    elapsedMs = tracker::elapsedMs, answer = answerTo(p),
                    desk = onDesk, onDesk = { open -> model.desk = if (open) p.id to p.generation else null }, modifier = if (onDesk) Modifier.fillMaxHeight() else coming?.let { Modifier.arrives(arrival, it) } ?: Modifier) { choice, done ->
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        val r = told(model.appScope, done) { tracker.approve(p, choice, agentName) }
                        if (r == RunTracker.Result.Ok) haptics.performHapticFeedback(if (choice == "deny") HapticFeedbackType.Reject else HapticFeedbackType.Confirm) // VIS-12: the agent has it
                        if (r == RunTracker.Result.Ok && choice == "deny") offerFollowUps(model, tracker, p)
                        when (r) {
                            RunTracker.Result.Failed -> toaster.show("Couldn't reach $agentName. Try again.")
                            RunTracker.Result.Gone -> toaster.show("That was already answered")
                            RunTracker.Result.Busy -> toaster.show("Still sending your last answer.")
                            RunTracker.Result.Ok -> Unit
                        }
                    }
                }
            } }
            if (approvals.isEmpty()) s.prompts.firstOrNull { it.kind == Prompt.Kind.Clarify }?.let { p -> androidx.compose.runtime.key(s.localId, asked(p)) { // its own for each question: a finger resting on a choice of one never answers the next
                // Skip relies on what this version does with an empty answer, so it asks when the question comes up: an
                // earlier check may be of another machine or another version.
                var version by remember(p.id, p.generation) { mutableStateOf<String?>(null) }
                LaunchedEffect(p.id, p.generation, versionNow != null) { version = versionNow?.invoke() }
                QuestionCard(
                    p, agentName, picked = model.ticksFor(p), answeringHere = !boxHidden && model.answering?.let { it.id == p.id && it.generation == p.generation } == true, version = version, begun = model.answerText(p).isNotBlank(), mayTap = { mayTap(p) }, scrolled = byHand::far, sending = answerTo(p), modifier = coming?.let { Modifier.arrives(arrival, it) } ?: Modifier,
                    onAnswer = { answer, shown, done ->
                        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            val r = told(model.appScope, done) { tracker.answer(p, answer, shown) }
                            if (r == RunTracker.Result.Failed) toaster.show("Couldn't reach $agentName. Try again.")
                            if (r == RunTracker.Result.Busy) toaster.show("Still sending your last answer.")
                            // Answered elsewhere, or it ran out: this answer may be the one that was in time, or not.
                            if (r == RunTracker.Result.Gone) toaster.show("That question had closed. Your answer may not count.")
                        }
                    },
                    // DEC-10: only now does the box leave words meant for the task. The cursor follows once it is drawn for this question (and drawn at all: Find hides it).
                    onOwnWords = {
                        closeFind(); model.answerInOwnWords(p)
                        scope.launch { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; if (!locked.value) { runCatching { focus.requestFocus() }; keyboard?.show() } }
                    },
                )
            } }
        }
        if (now == null) Left(arrival)
        if (onDesk) return@CardStack
        Comes(s?.queued?.let { q -> tracker?.let { Triple(it, q, s.queuedIfOk) } }) { read ->
            val (t, q, ifOk) = read
            QueuedChip("${queuedWords(ifOk)}: ${q.replace("\n\n", " · ")}", onOpen = { reading = read }) { model.removeQueued(t, q) }
        }
        // #153: only after Hermes confirmed the Deny, and only while nothing else is asked.
        Comes(Unit.takeIf { model.deniedFollowUp != null && s?.prompts.isNullOrEmpty() && model.answering == null }) { DenyFollowUps(
            onUse = { t -> model.useFollowUp(t); if (!locked.value) runCatching { focus.requestFocus() } },
            // Find hides the box: it goes first, and the cursor follows once the box is drawn. The keyboard is asked for too: a box
            // that has the cursor already (its keyboard closed with Back) wouldn't bring it up again.
            onWrite = {
                model.deniedFollowUp = null; closeFind()
                scope.launch { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; if (!locked.value) { runCatching { focus.requestFocus() }; keyboard?.show() } }
            },
            onDismiss = { model.deniedFollowUp = null },
        ) }
        // Just re-attached after a restart: wait for the agent's word on which questions are still open.
        val closed = if (s == null || s.outcome != null || s.lastSeq >= 0 || s.generation != null || s.runId == null) model.closedAnswers(s?.prompts.orEmpty()) else emptyList()
        Comes(closed.firstOrNull()) { a -> ClosedAnswerCard(a.text, closed.size, onUse = { model.useAsMessage(a) }, onDiscard = { model.discardAnswer(a) }) }
        if (settled && s == null) LaunchedEffect(model.sessionId, model.history) { model.readMissed() }
        Comes(model.missed?.takeIf { settled && s == null }) { (m, n) ->
            MissedCard(m.command, n, onAsk = { closeFind(); model.askAgain(); if (!locked.value) runCatching { focus.requestFocus() } }, onDismiss = { model.dismissMissed(m) })
        }
        Comes(model.undelivered) { text ->
            UndeliveredChip(text, onRead = { readingUndelivered = true }, onSend = { model.sendUndelivered() }, onDismiss = { model.dismissUndelivered() })
        }
        Comes(model.heldBack) { text -> HeldCard(text, onRead = { readingHeld = true }, onSend = { model.sendHeld() }, onEdit = ::editHeld, onDismiss = { model.dismissHeld() }) }
        // WRITE-2: now or later, one choice. "Now" is always there, off while the task can't take anything in, so the others keep their places. Not for a command of the app's own.
        // "Succeeds" is Hermes's `completed`, nothing else (#108). With something waiting already it goes with that, by that one's rule.
        val words = model.draft.isNotBlank() && model.answering == null && appCommand(model.draft) == null
        val choices = if (s != null && s.phase.active && !s.lost && s.error !is RunError.Compressing && s.prompts.isEmpty() && words) s else null
        val choicesHold by pausedAfter(choices?.let { it.localId to (it.queued != null) }, own = words)
        Comes(choices) { choices -> // VIS-12: it makes room for a question as gently as the question comes
            ButtonRow(Modifier.padding(horizontal = 4.dp).selectableGroup().testTag("queueWhen"), 6.dp) {
                @Composable fun choice(words: String, on: Goes, mode: ComposeMode, enabled: Boolean = true) = SelectChip(words, plan.goes == on, { if (!choicesHold) model.choose(mode, plan) }, height = 48.dp, fontSize = 13f, enabled = enabled)
                choice("Add now", Goes.Now, ComposeMode.Steer, model.canAdd(choices))
                if (choices.queued != null) choice(Goes.Waiting.words!!, Goes.Waiting, if (choices.queuedIfOk) ComposeMode.IfOk else ComposeMode.Queue)
                else {
                    choice(Goes.Done.words!!, Goes.Done, ComposeMode.Queue)
                    choice(Goes.IfOk.words!!, Goes.IfOk, ComposeMode.IfOk)
                }
            }
        }
    }
    // Over the card, not under it: it takes no room of its own, so its coming and going never moves what it is about.
    val room = with(LocalDensity.current) { ROOM_FOR_LINES.toPx() * fontScale }
    // Its own for each prompt as it looks: a finger already down on its Deny when another one comes lifts from nothing.
    if (stripWanted && s != null && waiting != null) androidx.compose.runtime.key(lookWaiting) { androidx.compose.ui.layout.Layout(
        { CutStrip(place, onDesk, { if (viewHeight >= room) place.linesBelow(viewBottom - under - stripHeight) else 0 }, model.answerTo(s.localId to asked(waiting)) { null }, "deny" in waiting.choices,
            Modifier.pointerInput(Unit) {
                try { awaitPointerEventScope { while (true) held.value = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.any { it.pressed } } } finally { held.value = false }
            }) },
        Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = if (onDesk) DESK_MARGIN else 0.dp),
    ) { (strip), c ->
        // As tall as it needs to be, never squeezed; and not placed at all (nothing to see, to touch or to hear) where that doesn't fit.
        val p = strip.measure(c.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)); stripHeight = p.height
        if (p.height > c.maxHeight) layout(0, 0) { } else layout(p.width, p.height) { p.place(0, 0) }
    } }
    }
}

/**
 * DEC-2, SEC-1: where the parts of an approval stand in the window, as they were laid out last. A new one for each prompt as it looks,
 * and for the card and the desk, so nothing measured of one is ever taken for another.
 */
class InView {
    /** The end of the command shows in whatever it scrolls in, and where it is. */
    internal var endShows by mutableStateOf(false)
    internal var endAt by mutableFloatStateOf(Float.MAX_VALUE)
    /** The bottom of what has to be in view of the card's own buttons. Null: it has none (now). */
    internal var buttons by mutableStateOf<Float?>(null)
    /** Each piece of the command: its top, and its lines. */
    internal val tops = mutableStateMapOf<Int, Float>()
    internal val laid = mutableStateMapOf<Int, androidx.compose.ui.text.TextLayoutResult>()
    /** What the strip's two buttons do: the card's own, under its own rules. [toEnd]: on the full screen, down to the command's end and the buttons. */
    internal var deny: () -> Unit = {}
    internal var open: () -> Unit = {}
    internal var toEnd: () -> Unit = {}

    internal fun cutBy(bottom: Float) = buttons?.let { it > bottom + 1f } == true
    /** The command's end can be seen now, with nothing of ours over it. */
    internal fun endIn(clearTo: Float) = endShows && endAt <= clearTo
    /** How many lines of the command, as they are drawn, aren't whole above [y]. */
    internal fun linesBelow(y: Float) = laid.entries.sumOf { (n, l) -> val top = tops[n]; if (top == null) 0 else (0 until l.lineCount).count { top + l.getLineBottom(it) > y + 1f } }
}

/** DEC-2: the card's own buttons are below the edge: how much more there is, the way to all of it (or, on the full screen, to its end), and Deny. Never an Allow. */
@Composable
private fun CutStrip(place: InView, onDesk: Boolean, below: () -> Int, answer: Answering, deny: Boolean, modifier: Modifier) = Column(
    modifier.testTag("cutStrip").fillMaxWidth().background(T.bg).background(T.surface3, STRIP).border(1.5.dp, T.askBorder, STRIP).coversTaps().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 14.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    val lines by remember(place) { derivedStateOf(below) }
    if (lines > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        StrokeIcon(Ico.down, T.text2, 15.dp)
        Text(if (lines == 1) "1 more line" else "$lines more lines", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("cutLines"))
    }
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onDesk) AnswerButton("read", "Go to the end", answer, Modifier.weight(1.7f).fillMaxHeight(), tag = "stripEnd") { place.toEnd() }
        else AnswerButton("read", "Read it all and decide", answer, Modifier.weight(1.7f).fillMaxHeight(), tag = "stripRead") { place.open() }
        if (deny) AnswerButton("deny", "Deny", answer, Modifier.weight(1f).fillMaxHeight(), color = T.fail, tag = "stripDeny") { place.deny() }
    }
}
private val STRIP = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
/** With less than this the strip has only its buttons. */
private val ROOM_FOR_LINES = 170.dp

/** #117: the approval open on the decision desk while it still waits: answered, expired or replaced, there is none. */
fun deskPrompt(model: ChatModel, s: RunUi?): Prompt? =
    model.desk?.let { d -> s?.prompts?.firstOrNull { it.kind == Prompt.Kind.Approval }?.takeIf { (it.id to it.generation) == d } }

/** #192: what an approval's buttons are about: this once ([First]), the kind it was flagged as ([Wider]), or that kind for good ([Always]). */
private enum class Step { First, Wider, Always }

/** §7.6: Allow once and Deny in front, the wider choices a step behind them, quiet countdown, one prompt at a time. */
@Composable
fun ApprovalCard(
    p: Prompt, agentName: String, index: Int, total: Int, mayTap: () -> Boolean = { true },
    /** #117: the agent's mark, before its name. */
    signature: (@Composable () -> Unit)? = null,
    /**
     * #117, the decision desk: [desk] lays the same card out over the whole chat (the agent pinned at the top, the command
     * scrolling, the buttons at the bottom); [onDesk] opens or closes it. Only the view changes: every answer is still a tap
     * on a button below, under the same rules. No [onDesk], no desk.
     */
    desk: Boolean = false, onDesk: ((open: Boolean) -> Unit)? = null, modifier: Modifier = Modifier,
    estimatedMinutes: Int = DEFAULT_APPROVAL_TIMEOUT_MINUTES,
    elapsedMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    answer: Answering = remember(asked(p)) { Answering() },
    /** DEC-14: of the approvals behind this one, the first to run out. [total] counts the questions behind it too. */
    next: ApprovalDeadline? = null,
    /**
     * SEC-1: the end of this exact prompt's command has been on screen; no Allow of any kind works before that. [place] says whether
     * it shows, [clearTo] down to where nothing lies over it, and while [unseen] (a sheet, the app lock) nothing counts.
     */
    readToEnd: androidx.compose.runtime.MutableState<Boolean> = remember(look(p)) { mutableStateOf(false) },
    place: InView = remember(look(p), desk) { InView() }, clearTo: () -> Float = { Float.MAX_VALUE }, unseen: Boolean = false,
    /** The upper edge of what can be seen: a command that ends above it is read by scrolling up. */
    viewTop: () -> Float = { 0f },
    /** How far a finger has scrolled what the card stands in. */
    scrolled: () -> Int = { 0 },
    onChoice: (choice: String, done: (ok: Boolean?) -> Unit) -> Unit,
) {
    // Bound to this exact prompt as it looks: a settled, expired or replaced one, another command under it or an explanation
    // that moved it (#115) takes its half-made decision with it, so a wider answer is only ever about what it was opened on.
    val shown = look(p)
    var step by remember(shown) { mutableStateOf(Step.First) }
    val deadline = p.approvalDeadline(estimatedMinutes)
    val now = remember(shown, deadline) { mutableLongStateOf(elapsedMs()) }
    val expired by remember(now, deadline) { derivedStateOf { deadline?.expired(now.longValue) == true } }
    LaunchedEffect(now, deadline, next) {
        val end = maxOf(deadline?.atElapsedMs ?: 0, next?.atElapsedMs ?: 0)
        while (now.longValue < end) {
            delay(minOf(1000, listOfNotNull(deadline, next).map { it.atElapsedMs - now.longValue }.filter { it > 0 }.min()))
            now.longValue = elapsedMs()
        }
    }
    LaunchedEffect(place, unseen) { if (!unseen) { androidx.compose.runtime.snapshotFlow { place.endIn(clearTo()) }.first { it }; readToEnd.value = true } }
    // Not in the first frame, before anything is measured: a command that fits would blink.
    val unread by remember(place, readToEnd) { derivedStateOf {
        if (readToEnd.value || place.endAt == Float.MAX_VALUE || place.endIn(clearTo())) null else if (place.endAt <= viewTop()) END_ABOVE else MORE_BELOW
    } }
    LaunchedEffect(expired) { if (expired) step = Step.First }
    val canAnswer = { deadline?.expired(elapsedMs()) != true }
    val countdown: @Composable () -> Unit = { Countdown(deadline, now.longValue) }
    // #117: opening or closing the desk moves every button: for a moment only Deny works, as when another prompt comes. Each move
    // is counted, and the pause ends only for the last one: one that was running already never lets a newer one's buttons work.
    var moved by remember { mutableIntStateOf(0) }
    var settled by remember { mutableIntStateOf(0) }
    LaunchedEffect(moved) { val m = moved; if (m > 0) delay(NEXT_PROMPT_MS); settled = m }
    AfterAFailure(answer)
    // Whatever else moves the buttons (a line in the header about what waits behind, a card below that goes): Deny may be about to be tapped just where an Allow is now.
    val standing = rememberStanding()
    val outer = androidx.compose.runtime.key(shown, desk) { androidx.compose.foundation.rememberScrollState() } // of the full screen, where it scrolls as one
    val outerByHand = rememberByHand(outer)
    val may: () -> Boolean = { mayTap() && settled == moved && !answer.moved && standing.mayTap() }
    val view: (Boolean) -> Unit = { open -> if (onDesk != null) { moved++; onDesk(open) } }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // #192: another step swaps the buttons, so it gets that pause too, from the tap itself: no frame goes by with a new Allow
    // working. What the step says comes into view (a small screen, large text).
    var steps by remember { mutableIntStateOf(0) }
    val stepInView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val stepTop = with(LocalDensity.current) { androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 48.dp.toPx()) } // taller than the screen: at least where it starts
    LaunchedEffect(steps) { if (steps > 0) { androidx.compose.runtime.withFrameNanos { }; stepInView.bringIntoView(); stepInView.bringIntoView(stepTop) } }
    val go: (Step) -> Unit = { to -> moved++; steps++; step = to }
    val choose: (String) -> Unit = { c -> if (answer.tap(c, haptics)) onChoice(c) { ok -> answer.done(ok); if (ok != true && step == Step.Always) go(Step.Wider) } }
    val free = { answer.tapped == null && canAnswer() }
    // An Allow counts only in the step it stands in.
    val allow: (String, Step) -> Unit = { c, at -> if (free() && may() && readToEnd.value && step == at) choose(c) }
    androidx.compose.runtime.SideEffect { place.deny = { if (free()) choose("deny") }; place.open = { view(true) } }
    val kind = remember(p.command, p.description) { ApprovalKind.of(p.command, p.description) }
    val decision: @Composable () -> Unit = decision@{
        if (expired) return@decision
        // Buttons of their own for each prompt as it looks: a finger already down when it changes lifts from nothing, however long it rested.
        androidx.compose.runtime.key(shown) { Column(Modifier.fillMaxWidth().standsOn(standing, step) { if (desk) outerByHand.far else scrolled() }.bringIntoViewRequester(stepInView), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.runtime.DisposableEffect(place) { onDispose { place.buttons = null } }
            answer.failed?.let { NotReached("Your “${approvalLabel(it, step, agentName)}”", agentName) }
            // Only what Hermes offers has a button (it refuses the rest). A choice Talaria doesn't know has none: it couldn't say what it allows.
            @Composable fun Deny(m: Modifier) { if ("deny" in p.choices) AnswerButton("deny", "Deny", answer, m, color = T.fail) { if (free()) choose("deny") } }
            @Composable fun Back(to: Step, m: Modifier) = AnswerButton("back", "Back", answer, m, tag = "stepBack") { if (answer.tapped == null) go(to) }
            when (step) {
                Step.First -> {
                    // Both as tall as the taller one (large text): with Deny whole in view, the strip isn't over it for the other's sake.
                    Row(Modifier.buttonsOf(place).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if ("once" in p.choices) AnswerButton("once", "Allow once", answer, Modifier.weight(1f).fillMaxHeight(), primary = true, unread = unread) { allow("once", Step.First) }
                        Deny(Modifier.weight(1f).fillMaxHeight())
                    }
                    if (WIDER.any { it in p.choices }) StopAsking(answer) { if (free() && may()) go(Step.Wider) }
                }
                Step.Wider -> {
                    StepSays(buildAnnotatedString { append(kind.flagged); if (kind.named) append(kindOf(p)) }, kind.allows(agentName), Modifier.buttonsOf(place, 48).testTag("widerSays"))
                    if ("session" in p.choices) AnswerButton("session", "In this chat only", answer, Modifier.fillMaxWidth(), unread = unread) { allow("session", Step.Wider) }
                    if ("always" in p.choices) AnswerButton("always", alwaysLabel(agentName), answer, Modifier.fillMaxWidth(), unread = unread) { if (free() && may() && readToEnd.value && step == Step.Wider) go(Step.Always) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Back(Step.First, Modifier.weight(1f)); Deny(Modifier.weight(1f)) }
                }
                Step.Always -> {
                    StepSays(AnnotatedString(kind.always(agentName)), "Talaria can't undo this. It has to be changed on $agentName itself.", Modifier.buttonsOf(place, 48).testTag("alwaysConfirm"))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Back(Step.Wider, Modifier.weight(1f))
                        AnswerButton("always", "Yes, always allow", answer, Modifier.weight(1f), primary = true, enabled = settled == moved, unread = unread, tag = "confirmAlways") { allow("always", Step.Always) }
                    }
                    Deny(Modifier.fillMaxWidth()) // not in the picture: Deny is one tap away in every step, and the bottom right stays Deny
                }
            }
        } }
    }
    if (!desk) Column(
        modifier.fillMaxWidth().standing(standing).background(T.raised, T.card).border(1.5.dp, T.askBorder, T.card).padding(14.dp).testTag("approvalCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // #117: pulled up by its header, or the button beside the countdown (for a screen reader, or a tap).
        ApprovalHeader(p, agentName, total - index, next, now.longValue, signature, withDescription = true, expired = expired, countdown = countdown,
            modifier = if (onDesk != null) Modifier.pull(up = true) { view(true) } else Modifier,
            open = if (onDesk != null) ({ view(true) }) else null)
        p.explanation?.let { ExplanationRows(it, agentName) }
        androidx.compose.runtime.key(shown) { CommandBox(p, place) }
        decision()
    } else {
        androidx.activity.compose.BackHandler(enabled = !app.talaria.ui.common.LocalLocked.current) { view(false) }
        // Pinned top and bottom when they leave the command room; on a short screen (sideways, a large font, the wider
        // choices open) all of it scrolls as one, as the card does, so the command and every button can still be reached.
        val scrolling = rememberCoroutineScope(); val still = app.talaria.ui.common.reduceMotion()
        androidx.compose.runtime.SideEffect { place.toEnd = { scrolling.launch { if (still) outer.scrollTo(outer.maxValue) else outer.animateScrollTo(outer.maxValue) } } }
        // Pinned or one column, as last laid out. A switch (the wider choices opened or closed) moves every button: the same
        // pause as opening the desk, from the layout itself, so no frame goes by with the buttons moved and working.
        val laid = remember { arrayOfNulls<Int>(1) }
        androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxSize().standing(standing).background(T.raised, T.card).border(1.5.dp, T.askBorder, T.card)
            .semantics { paneTitle = "Review approval" }.testTag("approvalDesk")) {
            val room = maxHeight; val roomPx = constraints.maxHeight
            androidx.compose.ui.layout.Layout(
                contents = listOf<@Composable () -> Unit>(
                    {
                        // Pinned: who asks, and how long is left. Pulled down, or Back, it is a card again.
                        Column(Modifier.fillMaxWidth().pull(up = false) { view(false) }.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp).testTag("deskTop")) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f).padding(start = 48.dp), contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(width = 36.dp, height = 4.dp).background(T.lineStrong, RoundedCornerShape(2.dp)))
                                }
                                Text("Back to chat", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp,
                                    modifier = Modifier.heightIn(min = 48.dp).clip(T.chip).clickable(role = Role.Button) { view(false) }.wrapContentHeight().padding(horizontal = 6.dp).testTag("deskClose"))
                            }
                            ApprovalHeader(p, agentName, total - index, next, now.longValue, signature, withDescription = false, expired = expired, countdown = countdown)
                        }
                    },
                    {
                        // The whole of it, as long as it is; while some of it is out of sight below, that is said over the buttons.
                        // Another command (or an explanation above it) is read from its top, not from where the last one was left.
                        val read = androidx.compose.runtime.key(shown) { androidx.compose.foundation.rememberScrollState() }
                        val scope = rememberCoroutineScope(); val jump = app.talaria.ui.common.reduceMotion()
                        Column(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.weight(1f).fillMaxWidth().verticalScroll(read).padding(horizontal = 14.dp).testTag("deskMiddle"),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                AskedBecause(p)
                                p.explanation?.let { ExplanationRows(it, agentName, full = true) }
                                androidx.compose.runtime.key(shown) { CommandBox(p, place) }
                            }
                            // (Not measured yet, its end isn't known. With only the box's edge below, there is no more of the command.)
                            if (read.canScrollForward && read.maxValue != Int.MAX_VALUE && !place.endShows) Text(MORE_BELOW, color = T.gold, fontFamily = Inter, fontSize = MORE_SIZE, lineHeight = MORE_LINE, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Scroll down") {
                                    val page = read.viewportSize * 0.8f
                                    scope.launch { if (jump) read.scrollBy(page) else read.animateScrollBy(page) }
                                }.wrapContentHeight().padding(horizontal = 14.dp).testTag("deskMore"))
                        }
                    },
                    {
                        // In thumb reach, whatever scrolls above.
                        Column(Modifier.fillMaxWidth().padding(14.dp).testTag("deskButtons"), verticalArrangement = Arrangement.spacedBy(10.dp)) { decision() }
                    },
                ),
                modifier = Modifier.fillMaxWidth().byHand(outerByHand).verticalScroll(outer),
            ) { (top, middle, bottom), c ->
                val loose = c.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)
                val t = top.first().measure(loose); val b = bottom.first().measure(loose)
                val left = roomPx - t.height - b.height
                // Pinned only with a tall enough screen and room left for the command; else its whole height, in the one scroll.
                // The line that says there is more takes its room on top of the command's.
                val all = middle.first().maxIntrinsicHeight(c.maxWidth)
                val more = if (all > left) maxOf(48.dp.roundToPx(), (MORE_SIZE.toPx() * (MORE_LINE.value / MORE_SIZE.value) * 2).toInt() + 2) else 0
                val pin = room >= DESK_PINNED_MIN && left >= DESK_MIDDLE_MIN.roundToPx() + more
                val shape = if (pin) 0 else 1
                if (laid[0] != null && laid[0] != shape) moved++
                laid[0] = shape
                val h = if (pin) left else all
                val m = middle.first().measure(androidx.compose.ui.unit.Constraints(c.minWidth, c.maxWidth, h, h))
                layout(c.maxWidth, t.height + h + b.height) { t.place(0, 0); m.place(0, t.height); b.place(0, t.height + h) }
            }
        }
    }
}

@Composable
private fun ApprovalHeader(p: Prompt, agentName: String, after: Int, next: ApprovalDeadline?, now: Long, signature: (@Composable () -> Unit)?, withDescription: Boolean, expired: Boolean,
    countdown: @Composable () -> Unit, modifier: Modifier = Modifier, open: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                signature?.invoke()
                Text(if (expired) "Approval expired" else "$agentName wants to run this", style = cardTitle, modifier = Modifier.semantics { heading() }.testTag("approvalAgent"))
            }
            if (!expired) countdown()
            // DEC-14: what waits behind this one, and its time when that is nearly over.
            if (after > 0) {
                val left = next?.let { (it.atElapsedMs - now - 1) / 1000 + 1 }?.takeIf { it in 1..59 }
                Text("$after more after this" + if (left == null) "" else " · Next one: ${if (next?.estimated == true) "about " else ""}${left}s left", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.keepsHeight().testTag("moreAfter"))
            }
            if (withDescription) AskedBecause(p)
        }
        if (open != null) IconTap(onClick = open, label = "Review on the full screen", modifier = Modifier.padding(start = 2.dp).testTag("deskOpen")) { StrokeIcon(Ico.expand, T.text3, 16.dp) }
    }
}

/** DEC-6: why it was held, in the agent's own words: the label says that they are the reason, and nothing here judges it. */
@Composable
private fun AskedBecause(p: Prompt) {
    if (p.description.isNotBlank()) Text(androidx.compose.ui.text.buildAnnotatedString {
        append("Asked because: "); addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold, color = T.text), 0, length); append(described(p))
    }, style = cardBody, modifier = Modifier.testTag("askedBecause"))
}

/** #117: a slide of the finger up (or down) past [PULL_DP] calls [then], once. Only a view changes with it. */
private fun Modifier.pull(up: Boolean, then: () -> Unit): Modifier = composed {
    val now by androidx.compose.runtime.rememberUpdatedState(then)
    pointerInput(up) {
        val far = PULL_DP.dp.toPx()
        var moved = 0f; var done = false
        detectVerticalDragGestures(onDragStart = { moved = 0f; done = false }) { change, dy ->
            moved += dy; change.consume()
            if (!done && (if (up) moved < -far else moved > far)) { done = true; now() }
        }
    }
}

/** What the agent says about the command: what can't be seen in it, and is part of no word, is shown as in the command. */
private fun described(p: Prompt) = p.description.replace("\r\n", "\n").let { d -> withMarks(app.talaria.chat.Hidden.marked(d, command = false), d) }

/** [shown] with its marks in bold red, if it is another text than [real]: marks the agent wrote itself aren't marks. */
private fun withMarks(shown: String, real: String) = androidx.compose.ui.text.buildAnnotatedString {
    append(shown)
    if (shown != real) app.talaria.chat.Hidden.mark.findAll(shown).forEach { m -> addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold, color = T.fail), m.range.first, m.range.last + 1) }
}

/** The exact command, a piece per line. A long one-liner a piece per line, risky words in bold; only for reading: Copy gives the command exactly. */
@Composable
private fun CommandBox(p: Prompt, place: InView) {
    if (p.command.isBlank()) return Text("The agent didn't send a command.", style = cardBody.copy(color = T.fail), modifier = Modifier.endOf(place).testTag("noCommand"))
    val toaster = LocalToaster.current
    val copy = app.talaria.ui.chat.rememberGuardedCopy { toaster.show("Copied") }
    if (app.talaria.chat.Hidden.marked(p.command) != p.command) Text("This command has hidden characters, shown here in ⟨ ⟩.", style = cardBody.copy(color = T.fail), modifier = Modifier.testTag("hiddenInCommand"))
    // Named for a screen reader, so where the explanation ends and the command begins is said (#115). DEC-7: Copy in the corner, beside
    // the text and never over it; it is still read after the command.
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).semantics { contentDescription = "Exact command"; isTraversalGroup = true }.testTag("command")) {
        CommandText(p.command, Modifier.padding(start = 12.dp, end = 48.dp, top = 10.dp, bottom = 10.dp), place)
        IconTap(onClick = { copy(p.command) }, label = "Copy the command", modifier = Modifier.align(Alignment.TopEnd).semantics { traversalIndex = 1f }.testTag("copyCommand")) { app.talaria.ui.common.CopyIcon() }
    }
}

private const val MISSED_LINES = 6
private fun pieces(marked: String) = app.talaria.chat.CommandLines.split(marked) ?: listOf(marked)

/** [command] to read: characters that can't be seen could make it look like another one, so each is shown as its number. [maxLines]: only its start (a request that is over). */
@Composable
private fun CommandText(command: String, modifier: Modifier, place: InView? = null, maxLines: Int = Int.MAX_VALUE, onCut: () -> Unit = {}) {
    val marked = remember(command) { app.talaria.chat.Hidden.marked(command) }
    val lines = remember(marked, maxLines) { pieces(marked).take(maxLines) }
    val styled = remember(lines, T.palette) { lines.map(app.talaria.chat.Hidden::inOrder).let { drawn ->
        val bold = app.talaria.chat.CommandLines.risky(drawn)
        drawn.mapIndexed { n, line -> androidx.compose.ui.text.buildAnnotatedString {
            append(if (marked != command) withMarks(line, "") else androidx.compose.ui.text.AnnotatedString(line))
            bold[n].forEach { r -> addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold), r.first, r.last + 1) }
        } }
    } }
    Column(modifier) {
        styled.forEachIndexed { n, line ->
            Text(
                line, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 19.sp, color = T.text, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                onTextLayout = { if (place != null) place.laid[n] = it; if (it.hasVisualOverflow) onCut() },
                modifier = Modifier.padding(start = if (n == 0) 0.dp else 14.dp).then(if (place == null) Modifier else Modifier.onGloballyPositioned { place.tops[n] = it.positionInWindow().y }.then(if (n == styled.lastIndex) Modifier.endOf(place) else Modifier)),
            )
        }
    }
}

/** This is the command's last piece: says when its last line shows, whole, in all that it scrolls in. */
private fun Modifier.endOf(place: InView) = composed {
    val line = with(LocalDensity.current) { 8.dp.toPx() } // enough of the line to have read it
    onGloballyPositioned { c ->
        val end = c.positionInWindow().y + c.size.height; val seen = c.boundsInWindow()
        place.endAt = end
        place.endShows = seen.height >= minOf(line, c.size.height.toFloat()) && seen.height > 0f && seen.bottom >= end - 1f
    }
}

/**
 * The card's own buttons, or the first [dp] of what opened in their place: once this is in view, the strip has nothing to add. A hair of
 * their edge may still be cut: buttons that look whole aren't covered (a tap on their Deny would land on the strip).
 */
private fun Modifier.buttonsOf(place: InView, dp: Int? = null) = composed {
    val density = LocalDensity.current; val most = with(density) { dp?.dp?.roundToPx() } ?: Int.MAX_VALUE; val edge = with(density) { 4.dp.toPx() }
    onGloballyPositioned { c -> place.buttons = c.positionInWindow().y + minOf(c.size.height, most) - edge }
}

/**
 * #115: a second AI's reading of the command, above it; the command underneath stays what is decided on. Plain text only:
 * it is outside words about a command, so nothing in it is read as markdown or a link. Set apart and quieter than the
 * command, each row at most three lines (the command must stay near the buttons). It opens by saying whose words they are
 * and that they may be wrong, and Risk is always there: one not given says so, never reads as "no risk". Each row is one
 * stop for a screen reader, its label first. DEC-7: the label stands beside its words, above them with large text.
 */
@Composable
private fun ExplanationRows(e: app.talaria.api.Explanation, agentName: String, full: Boolean = false) {
    val above = LocalDensity.current.fontScale >= 1.3f
    Column(
        Modifier.fillMaxWidth().background(T.surface3, T.small).padding(horizontal = 10.dp, vertical = 8.dp).testTag("explanation"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("$agentName's AI says (it may be wrong):", color = T.text3, fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp,
            modifier = Modifier.semantics { heading() }.testTag("explainCaption"))
        listOf("Does" to e.summary, "Risk" to e.risk.ifBlank { "Not given" }, "Why" to e.why).filter { it.second.isNotBlank() }.forEach { (label, words) ->
            val name: @Composable (Modifier) -> Unit = { m -> Text(label, color = T.text3, fontFamily = Inter, fontSize = 12.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, modifier = m) }
            val said: @Composable (Modifier) -> Unit = { m -> Text(words, style = cardBody, maxLines = if (full) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis, modifier = m) } // #117: the desk has room for all of it
            val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("explainRow")
            if (above) Column(row, verticalArrangement = Arrangement.spacedBy(1.dp)) { name(Modifier); said(Modifier) }
            else Row(row, horizontalArrangement = Arrangement.spacedBy(8.dp)) { name(Modifier.widthIn(min = 38.dp)); said(Modifier.weight(1f)) }
        }
    }
}

/** One of an approval's buttons: [what] it answers (or "back"). While that is on its way it says so, and the others wait (#191). */
@Composable
private fun AnswerButton(what: String, label: String, answer: Answering, modifier: Modifier, primary: Boolean = false, color: Color = T.text, enabled: Boolean = true, /** SEC-1: the command's end hasn't been on screen, so it doesn't work, and says why. */ unread: String? = null, tag: String = "choice-$what", onClick: () -> Unit) = Box(
    modifier.waits(answer, what).then(if (unread != null) Modifier.alpha(0.45f).semantics { stateDescription = unread } else Modifier).heightIn(min = 48.dp).clip(T.small)
        .then(if (primary) Modifier.background(T.gold) else Modifier.border(1.dp, T.lineTap, T.small))
        .clickable(enabled = enabled && unread == null && answer.tapped == null, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 2.dp).testTag(tag),
    contentAlignment = Alignment.Center,
) {
    val ink = if (primary) T.onGold else color
    if (answer.tapped == what) OnItsWay(what, ink)
    else Text(label, fontFamily = Inter, fontSize = 14.sp, fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal, color = ink, textAlign = TextAlign.Center)
}

/** The quiet way to the wider choices. It allows nothing itself; a wider answer still on its way after the card was drawn again says so here. */
@Composable
private fun StopAsking(answer: Answering, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().waits(answer, answer.tapped?.takeIf { it in WIDER } ?: "stopAsking").heightIn(min = 48.dp).clip(T.small)
        .clickable(enabled = answer.tapped == null, role = Role.Button, onClickLabel = "See what that would allow", onClick = onOpen).padding(horizontal = 8.dp).testTag("stopAsking"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
) {
    answer.tapped?.takeIf { it in WIDER }?.let { OnItsWay(it, T.text2) } ?: run {
        Text(STOP_ASKING, fontFamily = Inter, fontSize = 14.sp, color = T.text2, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false))
        StrokeIcon(Ico.chevronDown, T.text2, 14.dp)
    }
}

/** What the buttons under it would allow. One stop for a screen reader, said when it opens. A very long kind ends in "…": the whole of it stands at the top of the card. */
@Composable
private fun StepSays(title: AnnotatedString, body: String, modifier: Modifier) = Column(
    Modifier.fillMaxWidth().background(T.goldTint, T.small).border(1.dp, T.goldBorder, T.small).padding(12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.then(modifier),
    verticalArrangement = Arrangement.spacedBy(2.dp),
) {
    Text(title, style = cardBody.copy(color = T.text, fontWeight = FontWeight.SemiBold), maxLines = 8, overflow = TextOverflow.Ellipsis)
    Text(body, style = cardBody.copy(color = T.text))
}

/** The kind's name as Hermes sent it, with what can't be seen shown as in the command. On one line: a line of its own could pass for Talaria's words. */
private fun kindOf(p: Prompt): AnnotatedString = p.description.replace(Regex("[\\r\\n\\t]+"), " ").trim(' ').let { d -> app.talaria.chat.Hidden.marked(d).let { m -> withMarks(app.talaria.chat.Hidden.inOrder(m), if (m == d) app.talaria.chat.Hidden.inOrder(m) else "") } }

// ---- #191: what became of the answer that was tapped, in one place for every layout of a prompt's buttons ----

/**
 * [tapped]: the button whose answer is on its way: it says so, and the others wait. [failed]: the one that may not have arrived:
 * that stays said until the prompt ends, and every button works again. One for each exact prompt ([asked]), kept by the chat:
 * the card and the desk show the same, and it is there after another screen.
 */
class Answering(onItsWay: String? = null) {
    var tapped by mutableStateOf(onItsWay)
        private set
    var failed by mutableStateOf<String?>(null)
        private set
    /** The line about a failure has just moved the buttons: for a moment only Deny works, as whenever they move. */
    var moved by mutableStateOf(false)
        internal set

    /** False: another answer is on its way (tapped in the same frame, say), so this one must not be sent. */
    fun tap(what: String, haptics: HapticFeedback): Boolean {
        if (tapped != null) return false
        tapped = what; haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); return true
    }
    /**
     * [ok]: taken, or the prompt was over: it goes, and this with it (should it still be there after all, its buttons work).
     * Null: never sent, as another answer is still on its way; a line about that one stays.
     */
    fun done(ok: Boolean?) { if (ok == false) { failed = tapped; moved = true }; tapped = null }
}

/** The exact prompt an answer is for: another one, or another command under it, starts afresh. */
internal fun asked(p: Prompt): List<Any?> = listOf(p.id, p.generation, p.command)

/** The button an answer on its way was tapped on, for a screen that opens meanwhile; own words have none, and every button waits for them. */
private fun buttonOf(p: Prompt, answer: String): String = when {
    p.kind == Prompt.Kind.Approval -> answer
    answer.isEmpty() -> "skip"
    p.multiSelect -> "submit"
    else -> p.choices.indexOf(answer).let { if (it >= 0) "choice-$it" else "ownWords" }
}

/**
 * Sends an answer and says what came of it, in the app's own scope ([app]): another screen over the chat neither ends it nor makes
 * it look failed. Back in the chat it still says "Allowing…", or what became of it. Started at once (UNDISPATCHED): a screen that
 * goes in the very frame of the tap would else leave the buttons waiting for ever.
 */
private suspend fun told(app: kotlinx.coroutines.CoroutineScope, done: (ok: Boolean?) -> Unit, send: suspend () -> RunTracker.Result): RunTracker.Result = app.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
    var ok: Boolean? = false
    try { send().also { ok = when (it) { RunTracker.Result.Failed -> false; RunTracker.Result.Busy -> null; else -> true } } } finally { done(ok) }
}.await()

/** Felt as something else than the tick of a Deny that arrived (VIS-12). Not a long press: on Android 10 a Deny is felt as one. */
@Composable
private fun AfterAFailure(a: Answering) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(a, a.moved) { if (a.moved) { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); delay(NEXT_PROMPT_MS); a.moved = false } }
}

/** The other buttons step back while one answer is on its way. */
private fun Modifier.waits(a: Answering, what: String) = alpha(if (a.tapped == null || a.tapped == what) 1f else 0.45f)

/** In the tapped button, at once. */
@Composable
private fun OnItsWay(what: String, color: Color) = ButtonRow(gap = 8.dp) {
    Box(Modifier.heightIn(min = 20.dp), contentAlignment = Alignment.Center) { Spinner(color, 14.dp) }
    Text(when (what) { "deny" -> "Denying…"; "once", "session", "always" -> "Allowing…"; else -> "Sending…" }, color = color, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.testTag("onItsWay").semantics { liveRegion = LiveRegionMode.Polite })
}

/** Never "not sent": the agent may have it. It takes one answer, so tapping again is safe. */
@Composable
private fun NotReached(what: String, agentName: String) = Text("$what may not have reached $agentName. Tap again: it can't count twice.", style = cardBody.copy(color = T.fail),
    modifier = Modifier.fillMaxWidth().testTag("answerFailed").semantics { liveRegion = LiveRegionMode.Polite })

/** What a prompt looks like on screen, for the pause before its buttons work: another one, or the same one moved. */
private fun look(p: Prompt): List<Any?> = listOf(p.id, p.generation, p.command, p.description, p.choices, p.explanation != null)

internal const val NEXT_PROMPT_MS = 600L
private const val PULL_DP = 40
private val DESK_MARGIN = 8.dp
/** #117: below this, or with less than [DESK_MIDDLE_MIN] left for the command, the desk scrolls as one. */
private val DESK_PINNED_MIN = 420.dp
private val DESK_MIDDLE_MIN = 100.dp // of the command itself: a few lines at twice the font on a small phone
private const val MORE_BELOW = "More of the command below"
private const val END_ABOVE = "The end of the command is above"
private val MORE_SIZE = 13.5.sp
private val MORE_LINE = 18.sp // "More of the command below" can take two. Android enlarges small text more than large, so a line is worked out from its letters' size

/** The answers that let more through than this one command. */
private val WIDER = listOf("session", "always")

/** For the line that says an answer may not have arrived: the words on its button, or on the one that leads to it from this [step]. */
private fun approvalLabel(choice: String, step: Step, agentName: String) = when {
    choice in WIDER && step == Step.First -> STOP_ASKING
    choice == "always" -> if (step == Step.Always) "Yes, always allow" else alwaysLabel(agentName)
    choice == "session" -> "In this chat only"
    choice == "once" -> "Allow once"
    else -> "Deny"
}
private const val STOP_ASKING = "Stop asking about this kind"
private fun alwaysLabel(agentName: String) = "Always, everywhere on $agentName"

/** As high as it has been in this width: with large letters a line that counts down wraps now in two lines, now in one, and would move the buttons each time. */
private fun Modifier.keepsHeight(): Modifier = composed {
    val most = remember(LocalDensity.current) { intArrayOf(0, 0) } // its width, its height
    layout { line, room ->
        val p = line.measure(room)
        if (most[0] != room.maxWidth) { most[0] = room.maxWidth; most[1] = 0 }
        most[1] = maxOf(most[1], p.height)
        layout(p.width, most[1]) { p.placeRelative(0, 0) }
    }
}

/** DEC-9: how long is left, and that no answer is a no. The last minute counts seconds and stands out: gold and bold. No known limit: no number. */
@Composable
private fun Countdown(deadline: ApprovalDeadline?, now: Long) {
    if (deadline == null || deadline.atElapsedMs <= now) {
        val label = if (deadline == null) "Time left unknown" else "May have run out"
        Text(label, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        return
    }
    val left = (deadline.atElapsedMs - now - 1) / 1000 + 1
    val last = left < 60
    fun many(n: Long, what: String) = if (n == 1L) "1 $what" else "$n ${what}s"
    val about = if (deadline.estimated) "About " else ""
    val then = " left, then it's denied"
    val color = if (last) T.gold else T.text3
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.keepsHeight().semantics(mergeDescendants = true) { contentDescription = about + (if (last) many(left, "second") else many(left / 60, "minute")) + then }.testTag("timeLeft")) {
        StrokeIcon(Ico.clock, color, 13.dp)
        Text(about + (if (last) many(left, "second") else "${left / 60} min") + then, color = color, fontFamily = Inter, fontSize = 13.sp, fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/**
 * §7.7: one button per choice, or checkboxes + Submit for multi-select; its own words are typed in the message box (DEC-10).
 * [answeringHere]: the box is this question's now. Else a tap on the card gives it to it ([onOwnWords]).
 */
@Composable
fun QuestionCard(p: Prompt, agentName: String, answeringHere: Boolean, onAnswer: (answer: String, shown: String, done: (ok: Boolean?) -> Unit) -> Unit, onOwnWords: () -> Unit, version: String? = null, /** Its answer was begun earlier. */ begun: Boolean = false, mayTap: () -> Boolean = { true }, /** How far a finger has scrolled what the card stands in. */ scrolled: () -> Int = { 0 },
    /** What is ticked: the screen keeps it, so a card that steps aside for an approval comes back as it was left. */
    picked: androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean> = remember(p.id, p.generation) { mutableStateMapOf() },
    sending: Answering = remember(asked(p)) { Answering() }, modifier: Modifier = Modifier) {
    val sent = sending.tapped != null
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    AfterAFailure(sending)
    val standing = rememberStanding() // Skip comes once the agent's version is known, and the line for own words goes: neither may take a tap meant for what stood there
    val may = { mayTap() && !sending.moved && sending.tapped == null && standing.mayTap() }
    val tapped by androidx.compose.runtime.rememberUpdatedState(mayTap); val ownWords by androidx.compose.runtime.rememberUpdatedState(onOwnWords)
    val send: (String, String, String) -> Unit = { what, answer, shown -> if (sending.tap(what, haptics)) onAnswer(answer, shown) { ok -> sending.done(ok) } }
    Column(
        modifier.fillMaxWidth().standing(standing).background(T.raised, T.card).border(1.dp, T.logRule, T.card)
            .pointerInput(answeringHere) { if (!answeringHere) detectTapGestures { if (tapped()) ownWords() } } // for a finger; TalkBack has the line below
            .padding(14.dp).testTag("questionCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("$agentName is asking".uppercase(), color = T.text3, fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.72.sp, modifier = Modifier.semantics { heading() })
            Text(QuestionText.question(p), color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        if (sending.failed != null) NotReached("Your answer", agentName)
        p.choices.forEachIndexed { i, c ->
            val on = picked[c] == true
            val (label, recommended) = QuestionText.choice(p, i)
            Row(
                Modifier.fillMaxWidth().standsOn(standing, "choice-$i", scrolled).waits(sending, "choice-$i").heightIn(min = 44.dp).clip(T.small).background(if (on) T.goldTint else T.surface)
                    .border(1.dp, if (on) T.gold else T.lineTap, T.small)
                    .clickable(enabled = !sent, role = if (p.multiSelect) Role.Checkbox else Role.Button) {
                        if (!may()) return@clickable
                        if (p.multiSelect) picked[c] = !on else send("choice-$i", c, label)
                    }
                    .then(if (p.multiSelect) Modifier.semantics { toggleableState = ToggleableState(on) } else Modifier)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (p.multiSelect) {
                    Box(Modifier.size(18.dp).border(1.5.dp, if (on) T.gold else T.text3, RoundedCornerShape(4.dp)).background(if (on) T.gold else Color.Transparent, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                        if (on) StrokeIcon(Ico.check, T.onGold, 13.dp)
                    }
                }
                ButtonRow(Modifier.weight(1f), 8.dp) {
                    Text(label, color = T.text, fontFamily = Inter, fontSize = 14.5.sp)
                    if (recommended) Text("Recommended", color = T.text2, fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.border(1.dp, T.line, T.chip).padding(horizontal = 8.dp, vertical = 1.dp).testTag("recommended"))
                }
                if (sending.tapped == "choice-$i") OnItsWay("choice", T.text2)
            }
        }
        if (p.multiSelect && p.choices.isNotEmpty()) {
            PillButton(if (sending.tapped == "submit") "Sending…" else "Submit", onClick = submit@{
                if (!may()) return@submit
                val on = p.choices.indices.filter { picked[p.choices[it]] == true }
                send("submit", QuestionText.several(on.map { p.choices[it] }), on.joinToString(", ") { QuestionText.choice(p, it).first })
            },
                filled = true, fill = T.gold, enabled = !sent && picked.values.any { it }, modifier = Modifier.standsOn(standing, "submit", scrolled).testTag("submitAnswer"))
        }
        // DEC-10: the box says itself that it is the answer. This is for when it still holds something else, or isn't there.
        if (!answeringHere) QuietLine(if (begun) "Go on with your answer" else "Type your own answer", T.text2, Modifier.testTag("ownWords")) { if (mayTap()) onOwnWords() }
        // Only where an empty answer is known to mean "skipped". The agent then carries on without an answer.
        if (QuestionText.canSkip(p, version)) QuietLine(if (sending.tapped == "skip") "Sending…" else "Skip, let $agentName decide", T.text3, Modifier.standsOn(standing, "skip", scrolled).waits(sending, "skip").testTag("skipQuestion"), enabled = !sent) { if (may()) send("skip", "", "") }
    }
}

/** A choice that is only words, with a whole finger's room. */
@Composable
private fun QuietLine(text: String, color: Color, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) = Text(text, color = color, fontFamily = Inter, fontSize = 14.sp,
    modifier = modifier.heightIn(min = 48.dp).clip(T.small).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 6.dp).wrapContentHeight())

@Composable
fun QueuedChip(text: String, onOpen: () -> Unit = {}, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).heightIn(min = 40.dp).testTag("queuedChip"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Read the queued message", onClick = onOpen).padding(start = 12.dp).testTag("queuedOpen"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrokeIcon(Ico.clock, T.text3, 15.dp)
            Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconTap(onClick = onRemove, label = "Remove queued message", size = 48.dp) { StrokeIcon(Ico.cross, T.text3, 14.dp) }
    }
}

/** #108: what happens to everything queued: it goes as one message, so all of it waits for the same thing. */
fun queuedWords(ifOk: Boolean) = (if (ifOk) Goes.IfOk else Goes.Done).words!!

/** 1.10.0: the whole queued message, and the way to take it back into the box. */
@Composable
fun QueuedSheet(text: String, onTakeBack: () -> Unit, onDismiss: () -> Unit, title: String = queuedWords(false), action: String = "Take back and edit") {
    app.talaria.ui.common.Sheet(onDismiss) {
        Text(title, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
        androidx.compose.foundation.text.selection.SelectionContainer(Modifier.weight(1f, fill = false).heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            Text(text, color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.padding(4.dp).testTag("queuedText"))
        }
        PillButton(action, onTakeBack, height = 48.dp, modifier = Modifier.padding(top = 12.dp).testTag("queuedTakeBack"))
    }
}

/** Words that may have reached the task. Nothing here sends them again, and they go back nowhere by themselves. */
@Composable
fun MaybeAdded(a: app.talaria.data.Addition, onCopied: () -> Unit, onDismiss: () -> Unit) {
    val copy = rememberGuardedCopy(onCopied)
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("maybeAdded"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("This may have been added to the task. Check its answer.", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        Text(a.words, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
        ButtonRow(gap = 8.dp) {
            PillButton("Copy", { copy(a.words) }, height = 44.dp)
            PillButton("Dismiss", onDismiss, height = 44.dp, modifier = Modifier.testTag("dismissAdded"))
        }
    }
}

@Composable
private fun UndeliveredChip(text: String, onRead: () -> Unit, onSend: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("undeliveredChip"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Didn't reach the agent in time. Send now?", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Read the whole message", onClick = onRead).wrapContentHeight(Alignment.CenterVertically).testTag("undeliveredOpen"))
        ButtonRow(gap = 8.dp) {
            PillButton("Send now", onSend, filled = true, fill = T.gold, height = 44.dp)
            PillButton("Dismiss", onDismiss, height = 44.dp)
        }
    }
}

/**
 * #108: a follow-up queued "If it succeeds" whose task didn't. Never sent by itself: read it in full, send it
 * as it is, edit it in the box, or let it go. Its words are the owner's own, shown as plain text.
 */
@Composable
private fun HeldCard(text: String, onRead: () -> Unit, onSend: () -> Unit, onEdit: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("heldCard"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Not sent: the task didn't succeed", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Read your follow-up", onClick = onRead).wrapContentHeight(Alignment.CenterVertically).testTag("heldOpen"))
        ButtonRow(gap = 8.dp) {
            // #191: the owner asked for it not to go after a failure: sending it is possible, not the button that stands out.
            PillButton("Edit", onEdit, height = 48.dp, modifier = Modifier.testTag("heldEdit"))
            PillButton("Send anyway", onSend, height = 48.dp, modifier = Modifier.testTag("heldSend"))
            PillButton("Dismiss", onDismiss, height = 48.dp, modifier = Modifier.testTag("heldDismiss"))
        }
    }
}

/** §7.7: the question closed before this answer was confirmed. Never sent by itself. */
@Composable
private fun ClosedAnswerCard(text: String, total: Int, onUse: () -> Unit, onDiscard: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("closedAnswer"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("That question has closed. Your answer wasn't confirmed:" + if (total > 1) " (1 of $total)" else "", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        ButtonRow(gap = 8.dp) {
            PillButton("Use as new message", onUse, filled = true, height = 44.dp, modifier = Modifier.testTag("useAnswer"))
            PillButton("Discard", onDiscard, height = 44.dp, modifier = Modifier.testTag("discardAnswer"))
        }
    }
}

/** DEC-8: the agent restarted under the task, which never goes on by itself. [steps]: finished before that, as far as the phone saw. [waiting]: tapped, and the agent is being asked. */
@Composable
private fun RestartNotice(agentName: String, steps: Int, waiting: Boolean, onContinue: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.raised, T.card).border(1.dp, T.lineStrong, T.card).padding(14.dp).testTag("restartNotice"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("$agentName restarted, and this task stopped", style = cardTitle, modifier = Modifier.semantics { heading() })
        Text((if (steps == 0) "" else if (steps == 1) "It had finished 1 step. It isn't undone.\n" else "It had finished $steps steps. They aren't undone.\n") + "It won't go on by itself.", style = cardBody)
        PillButton("Continue from here", onContinue, filled = true, fill = T.gold, height = 48.dp, shape = T.small, enabled = !waiting, modifier = Modifier.fillMaxWidth().testTag("continue"))
    }
}

/** CMP-1: an approval ran out while nobody was there, by Hermes's own word on that step. [more]: how many like it, this one included. A tap only fills the box. */
@Composable
private fun MissedCard(command: String, more: Int, onAsk: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.raised, T.card).border(1.dp, T.lineStrong, T.card).padding(14.dp).testTag("missedCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("You missed this request. It wasn't run." + if (more > 1) " (1 of $more)" else "", style = cardTitle, modifier = Modifier.semantics { heading() })
        if (command.isNotBlank()) {
            // Only its start: what isn't shown is said, and it is never called exact.
            var cut by remember(command) { mutableStateOf(false) }
            val all = remember(command) { pieces(app.talaria.chat.Hidden.marked(command)).size }
            Column(Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).semantics { contentDescription = if (cut || all > MISSED_LINES) "Start of the command" else "The command" }.testTag("missedCommand").padding(horizontal = 12.dp, vertical = 10.dp)) {
                CommandText(command, Modifier, maxLines = MISSED_LINES) { cut = true }
                if (all > MISSED_LINES) Text("+${all - MISSED_LINES} more", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("missedMore"))
            }
        }
        ButtonRow(gap = 8.dp) {
            PillButton("Ask me again", onAsk, height = 48.dp, shape = T.small, modifier = Modifier.testTag("askAgain"))
            Text("Dismiss", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Dismiss the missed request", onClick = onDismiss)
                .padding(horizontal = 14.dp).wrapContentHeight().testTag("dismissMissed"))
        }
    }
}

/** What one tap does about it. One per message. */
enum class Fix(val label: String) { Retry("Try again"), SendAgain("Send again"), ChooseModel("Choose another model"), ChangeText("Change the text"), NewChat("New chat with this"), EditAgent("Edit agent"), Continue("Continue from here"),
    /** DEC-4: another model, for a task that had steps done. */ ContinueElsewhere("Choose another model"), Cancel("Cancel"), None("") }

fun fixFor(e: RunError, limit: ModelLimit? = null): Fix = when (e) {
    RunError.KeyRejected -> Fix.EditAgent
    RunError.ReadOnly -> Fix.None
    is RunError.Unfinished -> Fix.Continue
    is RunError.Compressing -> Fix.Cancel
    is RunError.Failed -> when {
        limitOver(e, limit) -> Fix.SendAgain
        // Hermes 0.23.5 tries its main route first: another model doesn't help, and nothing else does until it resets.
        e.otherModel && e.why == Why.Limit -> Fix.None
        else -> when (e.why) {
        Why.Limit, Why.Credit, Why.Plan, Why.Gone, Why.BadKey -> Fix.ChooseModel
        Why.Refused -> Fix.ChangeText
        Why.TooLong -> Fix.NewChat
        Why.Compressing -> Fix.SendAgain
        else -> Fix.SendAgain
        }
    }
    else -> Fix.Retry
}

/** The limit that stopped it should be over by now, by the time that came with the failure, and the agent reports no later one for that service. */
private fun limitOver(e: RunError.Failed, limit: ModelLimit?): Boolean {
    val now = System.currentTimeMillis()
    val later = limit?.takeIf { l -> Failure.named(e.reason).let { it == null || it == l.provider } }?.resetsAtMs
    return e.why == Why.Limit && e.untilMs != null && e.untilMs <= now && (later == null || later <= now)
}

/**
 * DEC-4: a task that failed after steps that are done goes on from there: the whole request sent again would do them a second time. [e] fails and its
 * fix is of that kind; null: as [fixFor] says. Not one the model refused or a chat that is too long: those need other words, or another chat.
 */
private fun goesOn(e: RunError, limit: ModelLimit?): Fix? = when (fixFor(e, limit).takeIf { e is RunError.Failed }) { Fix.SendAgain -> Fix.Continue; Fix.ChooseModel -> Fix.ContinueElsewhere; Fix.None -> Fix.None; else -> null }

/** §7.11: plain words and one fix. Raw codes never appear. [steps]: done before it failed ([app.talaria.run.finishedSteps]), of a question the agent has in its history; [placed] false: whether it has isn't known yet, so there is no button. [waiting]: a prompt is open, so the agent isn't working (DEC-12). [limit]: what the agent reports about the model's limit, if anything. [onFix] does what [fixFor] says; null hides the button. */
@Composable
fun ErrorCard(e: RunError, agentName: String, limit: ModelLimit? = null, accepted: Boolean = true, maybe: Boolean = true, pictures: Boolean = false, waiting: Boolean = false, steps: Int = 0, placed: Boolean = true,
    /** A message that didn't go out ([accepted] false): sends it again, under the same key (null: too long ago to be sure), and puts it back in the box. */
    again: (() -> Unit)? = null, putBack: (() -> Unit)? = null, onFix: ((Fix) -> Unit)?) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val offline = remember(e) { e == RunError.Unreachable && phoneOffline(ctx) }
    val noTailscale = remember(e) { e == RunError.Unreachable && !offline && app.talaria.Tailscale.off(ctx) }
    val toaster = app.talaria.ui.common.LocalToaster.current
    // A picture a provider refuses comes back with every later message of the chat. Nobody can say that it was the picture, or that it was seen.
    val maybePicture = pictures && e is RunError.Failed && (e.why == Why.Unknown || e.why == Why.Refused)
    val goOn = if (steps > 0 && accepted && !maybePicture) goesOn(e, limit) else null
    val (named, usual) = errorWords(e, agentName, limit, offline, noTailscale)
    val words = if (goOn == null) usual else when ((e as RunError.Failed).why) { // "send it again" would be the whole request
        Why.PerMinute -> "Wait a minute, then continue."
        Why.SignIn -> "Sign in again on $agentName, then continue."
        Why.Compressing -> "Wait a moment, then continue."
        else -> usual
    }
    val title = if (e == RunError.NotSent && maybe) "It may have arrived." else named
    // DEC-13: what became of the message, never "it keeps working" about a task the agent may not even have.
    val kept = listOfNotNull("It may have arrived.".takeIf { maybe && title != it }, if (!maybe) "Your message is kept here." else if (again != null) "Trying again can't send it twice." else "Check the chat.").joinToString(" ")
    val body = if (!accepted) (if (e == RunError.Unreachable || e == RunError.NotSent) kept else listOfNotNull(words, kept).joinToString(" "))
        else if (e == RunError.Unreachable && waiting) "$agentName was waiting for you when the connection dropped." else words
    val fix = if (maybePicture) Fix.NewChat else if (goOn != null) goOn.takeIf { placed } ?: Fix.None else fixFor(e, limit)
    // One place for each thing a message that didn't go out can do: sending it again is [again]'s button, whatever else helps.
    val resends = !accepted && (fix == Fix.Retry || fix == Fix.SendAgain || fix == Fix.None)
    // What the service itself said, cleaned (Failure.plain), so the owner can see it (not where it already is the body, or when redundant).
    val said = (e as? RunError.Failed)?.takeUnless { it.why == Why.Compressing }?.reason?.let { Failure.plain(it) }?.takeIf { it != body && it != title }
    val calm = e is RunError.Compressing; val edge = if (calm) T.lineTap else T.errorTap // its buttons'
    Column(
        Modifier.fillMaxWidth()
            .background(if (calm) T.surface else T.errorBg, T.card)
            .border(1.dp, if (calm) T.lineStrong else T.errorBorder, T.card)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(if (calm) "compressingCard" else "errorCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (calm) Box(Modifier.padding(top = 3.dp)) { app.talaria.ui.common.Spinner(T.gold, 16.dp) }
            else StrokeIcon(Ico.alert, T.fail, 18.dp, Modifier.padding(top = 2.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (maybePicture) Text("It may be the picture: it goes along again with every message in this chat. A new chat without it gets around that.", color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                if (body != null) Text(body, color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                if (said != null) Text(said, color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 2.dp).testTag("errorSaid"))
                if (goOn != null) Text(if (steps == 1) "1 step was finished before this. It isn't undone." else "$steps steps were finished before this. They aren't undone.", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("stepsDone"))
            }
        }
        if (noTailscale || again != null || putBack != null || (onFix != null && fix != Fix.None)) ButtonRow(gap = 8.dp) {
            if (noTailscale) PillButton(app.talaria.Tailscale.OPEN, { app.talaria.Tailscale.openOr(ctx, toaster) }, filled = true, modifier = Modifier.testTag("openTailscale"))
            if (onFix != null && fix != Fix.None && !resends)
                PillButton(
                    fix.label,
                    { onFix(fix) },
                    border = edge,
                    height = 48.dp,
                    modifier = Modifier
                        .testTag(if (fix == Fix.Cancel) "cancelRetry" else "fix")
                        .then(if (fix == Fix.Cancel) Modifier.semantics { contentDescription = "Cancel automatic retry" } else Modifier),
                )
            if (again != null) PillButton("Try again", again, border = edge, height = 48.dp, modifier = Modifier.testTag(if (resends) "fix" else "sendAgain"))
            if (putBack != null) PillButton("Put it back in the box", putBack, border = edge, height = 48.dp, modifier = Modifier.testTag("takeBack"))
        }
    }
}

/** No network at all: the only case the phone can be sure of. */
fun phoneOffline(ctx: android.content.Context): Boolean =
    runCatching { ctx.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork == null }.getOrDefault(false)

fun errorWords(e: RunError, agent: String, limit: ModelLimit? = null, phoneOffline: Boolean = false, tailscaleOff: Boolean = false): Pair<String, String?> = when (e) {
    RunError.Unreachable -> if (phoneOffline) "Your phone has no internet." to "Nothing was lost. $agent keeps working."
        else if (tailscaleOff) app.talaria.Tailscale.words(agent) to "Nothing was lost. The agent keeps working while you're away."
        else "Can't reach $agent. Is Tailscale on?" to "Nothing was lost. The agent keeps working while you're away."
    RunError.KeyRejected -> "$agent rejected the key." to "Check the API key in the agent's settings."
    RunError.KeyUnreadable -> "Couldn't read $agent's key on this phone." to "Try again in a moment."
    is RunError.RateLimited -> "$agent is limiting requests." to (e.retryAtMs?.let { "Best after ${hhmm(it)}." } ?: "Try again in a few minutes.")
    is RunError.Restarting -> "$agent is restarting." to (if (e.retryAtMs != null) "It will try again by itself in a moment." else "It's taking a while. Try again in a minute.")
    is RunError.Compressing -> "Shortening this chat — retrying in a moment…" to "Your message will send automatically when ready."
    RunError.Busy -> "$agent is busy with other tasks." to "Try again in a moment."
    is RunError.Failed -> failedWords(e, agent, limit)
    RunError.ReadOnly -> "This chat belongs to another Hermes app and is read-only here." to null
    RunError.NotSent -> "Not sent." to null
    is RunError.Unfinished -> "Unfinished" to unfinishedWhy(e) + " What it did is kept."
}

/**
 * OUT-6: why a task couldn't finish, for its notice, in the words that head its card in the chat ([ErrorCard]), without the full stop.
 * One that ran out of rounds or budget is headed only "Unfinished": the reason under it. Null, so nothing is added, when nobody
 * knows why: the agent's own error never goes on a notice.
 */
fun failureLine(e: RunError?, agent: String, limit: ModelLimit? = null): String? = when {
    e == null || (e is RunError.Failed && e.why == Why.Unknown) -> null
    e is RunError.Unfinished -> unfinishedWhy(e)
    else -> errorWords(e, agent, limit).first
}?.removeSuffix(".")

/** #193: why a task couldn't finish, in one line for its chat's row. Null: nobody said. */
fun failedReason(s: RunUi, agent: String): String? = when (val e = s.error) {
    null -> null
    is RunError.Unfinished -> unfinishedWhy(e)
    is RunError.Failed -> if (e.why == Why.Unknown) Failure.plain(e.reason) else failedWords(e, agent, null).first
    else -> errorWords(e, agent).first
}

/** #108: Hermes's reason in plain words. Its labels are matched, never shown. */
fun unfinishedWhy(e: RunError.Unfinished): String {
    val r = e.exitReason
    return when {
        r.startsWith("max_iterations_reached") -> Regex("""/(\d{1,6})\)""").find(r)?.groupValues?.get(1)?.let { "It reached its limit of $it rounds of work before it could finish." }
            ?: "It reached its limit of rounds of work before it could finish."
        r == "budget_exhausted" || r == "review_input_budget_exhausted" -> "It used up its budget for this task before it could finish."
        r == "guardrail_halt" -> "A safety check on the agent stopped it partway."
        else -> "It stopped before it could finish."
    }
}

private fun failedWords(e: RunError.Failed, agent: String, limit: ModelLimit?): Pair<String, String?> = when (e.why) {
    Why.Limit -> {
        // The service the error names first (the chat's choice now may be another); the agent's report only if it's that one's.
        val named = Failure.named(e.reason)
        val known = limit?.takeIf { named == null || it.provider == named }
        val who = named ?: known?.provider ?: "The model"
        // When it can be used again: as the provider said with the failure, else as the agent reports it.
        val until = e.untilMs?.takeIf { it > System.currentTimeMillis() }
        val over = limitOver(e, limit)
        val title = if (over) "$who's allowance was used up." else if (until != null) "$who's allowance is used up until ${Failure.moment(until)}." else "$who's limit is reached."
        val reset = if (over) "It should have reset ${Failure.moment(e.untilMs!!)}." else if (until != null) null else known?.resetsAtMs?.let { "It resets ${Failure.moment(it)}." } ?: "$agent doesn't know when it resets."
        // Hermes 0.23.5 tries its main route first: another model, from another provider, fails the same way.
        title to listOfNotNull(reset, "On this Hermes version, picking another model doesn't get round it.".takeIf { e.otherModel && !over }).joinToString(" ").ifBlank { null }
    }
    Why.PerMinute -> "Too many requests to the model just now." to "Wait a minute, then send it again."
    Why.Throttled -> "The model's service is refusing requests right now." to null
    Why.Credit -> "The model's account is out of credit." to null
    Why.SignIn -> "$agent is signed out of its model." to "Sign in again on $agent, then send this again."
    Why.BadKey -> "The model service rejected $agent's key." to "Check that key on $agent, or use another model."
    Why.Plan -> "This model isn't in the plan." to null
    Why.Gone -> "This model isn't available." to null
    Why.Refused -> "The model refused this request." to "Other wording may work."
    Why.Compressing -> (if (e.retried) "Still shortening this chat." else "Shortening this chat.") to "Wait a moment, then send again."
    Why.TooLong -> "This chat is too long for the model." to "Go on in a new chat."
    Why.CutOff -> "The reply was cut off." to "What arrived is kept."
    Why.Down -> "The model isn't answering." to (limit?.let { l -> "${l.provider} reports a limit" + (l.resetsAtMs?.let { " until ${Failure.moment(it)}" } ?: "") + "." } ?: "$agent itself is fine. Try again in a while.")
    Why.Restarted -> "$agent restarted before it finished." to null
    Why.Empty -> "The model sent an empty reply." to null
    Why.Unknown -> "$agent couldn't finish this." to Failure.plain(e.reason)
}

fun hhmm(ms: Long): String = DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/**
 * #153: offered once Hermes has confirmed a Deny. Fixed words, made on the phone: nothing is asked of Hermes or any model, and
 * nothing is read from the command (no host, no risk). A tap only puts one in the box, after anything there; it sends nothing.
 */
val DENY_FOLLOW_UPS = listOf(
    "Don't run that. Explain what it would do and why it's needed, then wait for me.",
    "Don't run that. Find another way to do this that doesn't need it.",
    "Stop here and tell me what you've done so far.",
)

/** #153: Hermes confirmed this Deny (not failed, settled elsewhere or timed out) and nothing else is asked now. */
private fun offerFollowUps(model: ChatModel, tracker: RunTracker, p: Prompt) {
    if (tracker.state.value.prompts.isEmpty()) model.deniedFollowUp = p.id to p.generation
}

/** #153: the suggestions, each shown whole. A tap puts it in the message box; nothing is sent, allowed or worked out from it. */
@Composable
private fun DenyFollowUps(onUse: (String) -> Unit, onWrite: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("denyFollowUps"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Denied. Say what to do instead?", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        Text("A tap puts it in the message box for you to check. Nothing is sent.", color = T.text2, fontFamily = Inter, fontSize = 12.5.sp)
        DENY_FOLLOW_UPS.forEachIndexed { i, t ->
            Text(t, color = T.text, fontFamily = Inter, fontSize = 13.5.sp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).border(1.dp, T.lineTap, T.small)
                    .clickable(role = Role.Button, onClickLabel = "Put in the message box") { onUse(t) }
                    .padding(horizontal = 12.dp, vertical = 8.dp).wrapContentHeight(Alignment.CenterVertically).testTag("denyFollowUp-$i"))
        }
        ButtonRow(gap = 8.dp) {
            PillButton("Write it myself", onWrite, height = 48.dp, modifier = Modifier.testTag("denyFollowUpWrite"))
            PillButton("Dismiss", onDismiss, height = 48.dp, modifier = Modifier.semantics { contentDescription = "Dismiss suggestions" }.testTag("denyFollowUpDismiss"))
        }
    }
}

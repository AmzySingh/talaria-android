package app.talaria.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
import app.talaria.api.Prompt
import app.talaria.api.approvalDeadline
import app.talaria.chat.ChatModel
import app.talaria.chat.SendPlan
import app.talaria.chat.ComposeMode
import app.talaria.chat.Goes
import app.talaria.data.Drafts
import app.talaria.run.RunError
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.CoversTheChat
import app.talaria.ui.common.LocalCovered
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.SelectChip
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Everything pinned between the conversation and the composer (§5.3). */
@Composable
fun AboveComposer(
    model: ChatModel, tracker: RunTracker?, s: RunUi?, agentName: String, focus: FocusRequester, plan: SendPlan, modifier: Modifier, closeFind: () -> Unit,
    signature: @Composable () -> Unit, writing: Writing, coveredBeside: Boolean,
    /** Nothing live is shown over the history. */
    settled: Boolean,
    /** Find has the message box's place. */
    boxHidden: Boolean,
    /** A prompt closed what was being typed in. */
    typed: AfterTyping,
    versionNow: suspend () -> String?,
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val keyboard = LocalSoftwareKeyboardController.current
    val locked = rememberUpdatedState(LocalLocked.current)
    val underLock = LocalCovered.current || locked.value
    fun toBoxNow() { if (!locked.value) runCatching { focus.requestFocus() } }
    /** The cursor in the box once that is drawn, and the keyboard too: a box that has the cursor already (its keyboard closed with Back) wouldn't bring it up again. */
    fun toBoxOnceDrawn() { scope.launch { repeat(2) { withFrameNanos { } }; if (!locked.value) { runCatching { focus.requestFocus() }; keyboard?.show() } } }
    // A tap on the queued chip reads all of it, and can take it back into the box to change it. The task it waits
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
    fun editHeld() {
        readingHeld = false
        model.editHeld { m ->
            if (m == Drafts.Moved.Yes) runCatching { focus.requestFocus() }
            else if (m == Drafts.Moved.NotSaved) toaster.show("Couldn't save. Try again.")
        }
    }
    model.heldBack?.takeIf { readingHeld }?.let { q -> QueuedSheet(q, onTakeBack = ::editHeld, onDismiss = { readingHeld = false }, title = "Not sent: the task didn't succeed", action = "Edit in the message box") }
    model.undelivered?.takeIf { readingUndelivered }?.let { q -> QueuedSheet(q, onTakeBack = { readingUndelivered = false; model.sendUndelivered() }, onDismiss = { readingUndelivered = false }, title = "Didn't reach the agent in time", action = "Send now") }
    // These lie over the chat as its own sheets do: a waiting send is taken back, and a card under them waits a moment after they close.
    if (reading != null || combine != null || (readingHeld && model.heldBack != null) || (readingUndelivered && model.undelivered != null)) CoversTheChat()
    // What is typed already isn't overwritten or quietly merged: asked first.
    combine?.let { t -> ConfirmDialog("Add it to your message?", "There's already text in the message box. The queued message goes after it, and nothing is sent until you send it.", "Add it",
        onConfirm = { takeBack(t) }, onDismiss = { combine = null }) }
    // #117: an approval on the decision desk has the whole screen (the screen hides the rest): it scrolls in itself.
    val onDesk = deskPrompt(model, s) != null
    // WRITE-9: removed words that are back in the box, with the cursor after them. Not while Find or an approval on the full screen hides it.
    DisposableEffect(model, boxHidden, onDesk) {
        val toBox = { scope.launch { repeat(2) { withFrameNanos { } }; if (!locked.value && !model.covered) runCatching { focus.requestFocus() } }; Unit }
        if (!boxHidden && !onDesk) model.toBox = toBox
        onDispose { if (model.toBox === toBox) model.toBox = null }
    }
    // Where the approval's command and buttons stand, for the strip that says how much of it is cut off. Whether the command's
    // end has been on screen is kept from the card to the desk and back. Both are of one exact prompt as it looks.
    val waiting = s?.prompts?.firstOrNull { it.kind == Prompt.Kind.Approval }
    val lookWaiting = waiting?.let { s?.localId to look(it) }
    // VIS-12: the approval or question comes into its place and leaves it gently. Until it has settled no finger on it counts, the command
    // isn't read, there is no strip, and the pause before an Allow works hasn't begun.
    val now = if (tracker == null) null else waiting ?: s?.prompts?.firstOrNull { it.kind == Prompt.Kind.Clarify }
    val arrival = rememberArrival()
    val coming = arrival.of(now?.let { s?.localId to asked(it) })
    val settledIn = coming?.settled != false
    val haptics = LocalHapticFeedback.current
    val readToEnd = remember(lookWaiting) { mutableStateOf(false) }
    val scroll = key(lookWaiting) { rememberScrollState() } // and is read from its top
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
                model.goOnAfterRestart(t) { toBoxNow() }
            }
        }
        if (onDesk) SideEffect { arrival.nothing() } // the full screen comes and goes at once
        if (s != null && tracker != null) {
            val hidden = (model.covered && !onDesk) || coveredBeside || underLock // the app lock too, until its screen has gone: what came behind it hasn't been seen
            val mayTap = rememberMayTap(tracker, s, now, coming, writing, hidden) { cutOff }
            val approvals = s.prompts.filter { it.kind == Prompt.Kind.Approval }
            // #191: what was tapped on each prompt goes with it: nothing of one ever shows on another.
            LaunchedEffect(s.localId, s.prompts.map(::asked)) { model.answersOnlyFor(s.prompts.map { s.localId to asked(it) }) }
            fun answerTo(p: Prompt) = model.answerTo(s.localId to asked(p)) { tracker.onItsWay(p)?.let { buttonOf(p, it.answer) to it.came } }
            // #153: another prompt is what to answer now; the suggestions were for the one denied before it.
            LaunchedEffect(s.prompts.isNotEmpty()) { if (s.prompts.isNotEmpty()) model.deniedFollowUp = null }
            approvals.firstOrNull()?.let { p -> key(s.localId) {
                val minutes = model.agent?.approvalTimeoutMinutes ?: DEFAULT_APPROVAL_TIMEOUT_MINUTES
                ApprovalCard(p, agentName, index = 1, total = s.prompts.size, mayTap = { mayTap(p) }, scrolled = byHand::far, signature = signature,
                    estimatedMinutes = minutes, next = approvals.drop(1).mapNotNull { it.approvalDeadline(minutes) }.minByOrNull { it.atElapsedMs },
                    readToEnd = readToEnd, place = place, clearTo = clearTo, unseen = hidden || !settledIn, viewTop = { viewTop },
                    elapsedMs = tracker::elapsedMs, answer = answerTo(p),
                    desk = onDesk, onDesk = { open -> model.desk = if (open) p.id to p.generation else null }, modifier = if (onDesk) Modifier.fillMaxHeight() else coming?.let { Modifier.arrives(arrival, it) } ?: Modifier) { choice, done ->
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
            if (approvals.isEmpty()) s.prompts.firstOrNull { it.kind == Prompt.Kind.Clarify }?.let { p -> key(s.localId, asked(p)) { // its own for each question: a finger resting on a choice of one never answers the next
                // Skip relies on what this version does with an empty answer, so it asks when the question comes up: an
                // earlier check may be of another machine or another version.
                var version by remember(p.id, p.generation) { mutableStateOf<String?>(null) }
                LaunchedEffect(p.id, p.generation) { version = versionNow() }
                QuestionCard(
                    p, agentName, picked = model.ticksFor(p),
                    answeringHere = !boxHidden && model.answering?.let { it.id == p.id && it.generation == p.generation } == true,
                    version = version, begun = model.ownWords.answerText(p).isNotBlank(), mayTap = { mayTap(p) }, scrolled = byHand::far, sending = answerTo(p), modifier = coming?.let { Modifier.arrives(arrival, it) } ?: Modifier,
                    onAnswer = { answer, shown, done ->
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            val r = told(model.appScope, done) { tracker.answer(p, answer, shown) }
                            if (r == RunTracker.Result.Failed) toaster.show("Couldn't reach $agentName. Try again.")
                            if (r == RunTracker.Result.Busy) toaster.show("Still sending your last answer.")
                            // Answered elsewhere, or it ran out: this answer may be the one that was in time, or not.
                            if (r == RunTracker.Result.Gone) toaster.show("That question had closed. Your answer may not count.")
                        }
                    },
                    // Only now does the box leave words meant for the task. The cursor follows once it is drawn for this question (and drawn at all: Find hides it).
                    onOwnWords = {
                        closeFind(); model.ownWords.answerInOwnWords(p)
                        toBoxOnceDrawn()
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
            onUse = { t -> model.useFollowUp(t); toBoxNow() },
            // Find hides the box: it goes first, and the cursor follows once the box is drawn.
            onWrite = {
                model.deniedFollowUp = null; closeFind()
                toBoxOnceDrawn()
            },
            onDismiss = { model.deniedFollowUp = null },
        ) }
        // Just re-attached after a restart: wait for the agent's word on which questions are still open.
        val closed = if (s == null || s.outcome != null || s.lastSeq >= 0 || s.generation != null || s.runId == null) model.ownWords.closedAnswers(s?.prompts.orEmpty()) else emptyList()
        Comes(closed.firstOrNull()) { a -> ClosedAnswerCard(a.text, closed.size, onUse = { model.ownWords.useAsMessage(a) }, onDiscard = { model.ownWords.discardAnswer(a) }) }
        if (settled && s == null) LaunchedEffect(model.sessionId, model.history) { model.missed.read() }
        Comes(model.missed.first?.takeIf { settled && s == null }) { (m, n) ->
            MissedCard(m.command, n, onAsk = { closeFind(); model.askAgain(); toBoxNow() }, onDismiss = { model.missed.dismiss(m) })
        }
        Comes(model.undelivered) { text ->
            UndeliveredChip(text, onRead = { readingUndelivered = true }, onSend = { model.sendUndelivered() }, onDismiss = { model.dismissUndelivered() })
        }
        Comes(model.heldBack) { text -> HeldCard(text, onRead = { readingHeld = true }, onSend = { model.sendHeld() }, onEdit = ::editHeld, onDismiss = { model.dismissHeld() }) }
        SendWhen(model, s, plan)
    }
    val room = with(LocalDensity.current) { ROOM_FOR_LINES.toPx() * fontScale }
    // Its own for each prompt as it looks: a finger already down on its Deny when another one comes lifts from nothing.
    if (stripWanted && s != null && waiting != null) key(lookWaiting) {
        CutStrip(place, onDesk, below = { if (viewHeight >= room) place.linesBelow(viewBottom - under - stripHeight) else 0 },
            model.answerTo(s.localId to asked(waiting)) { null }, deny = "deny" in waiting.choices, held, onHeight = { stripHeight = it },
            Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = if (onDesk) DESK_MARGIN else 0.dp))
    }
    }
}

/**
 * Whether a tap on a prompt's buttons counts now: false for a moment after anything has moved them, so nothing is answered that nobody has read
 * (Deny doesn't ask this). [hidden]: the cards are out of sight; [cutOff]: the strip is shown over their lower edge.
 */
@Composable
private fun rememberMayTap(tracker: RunTracker, s: RunUi, now: Prompt?, coming: Coming?, writing: Writing, hidden: Boolean, cutOff: () -> Boolean): (Prompt) -> Boolean {
    // A prompt comes, or comes back, under a finger that was on its way to something else (the box, another prompt, the
    // second half of a double tap).
    // #115: an explanation that fills in later moves the buttons as much, so it counts as another look.
    val lookNow = now?.let { s.localId to look(it) }
    val settledIn = coming?.settled != false
    var armedFor by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(lookNow, settledIn) { armedFor = null; if (lookNow != null && settledIn) { delay(NEXT_PROMPT_MS); armedFor = lookNow } }
    // #117: the writing desk opening, closing or changing size moves the cards (at full they weren't seen at all).
    // Its own pause: one ending never ends the other early, so a prompt that comes just after the desk
    // moved still waits its whole moment, and the other way round.
    var lastWriting by remember { mutableStateOf(writing) }
    var deskStill by remember { mutableStateOf(true) }
    LaunchedEffect(writing) { if (writing != lastWriting) { lastWriting = writing; deskStill = false; delay(NEXT_PROMPT_MS); deskStill = true } }
    // #117: a card that was under the outline or a sheet is under the finger that closed it.
    // (The decision desk covers the chat with this card itself, so it doesn't count.)
    var coverHold by remember { mutableStateOf(hidden) }
    LaunchedEffect(hidden) { if (hidden) coverHold = true else if (coverHold) { delay(NEXT_PROMPT_MS); coverHold = false } }
    // The strip goes when the card's own buttons come into view, maybe under a finger on its way to it (the keyboard closes).
    var stripHold by remember { mutableStateOf(false) }
    val cut = cutOff()
    LaunchedEffect(cut) { if (cut) stripHold = true else if (stripHold) { delay(NEXT_PROMPT_MS); stripHold = false } }
    // The screen can be a frame behind the task: a tap counts only for a prompt that still waits exactly as it is drawn (#192).
    return { p ->
        coming?.settled != false && !coverHold && deskStill && !cutOff() && !stripHold && armedFor == (s.localId to look(p)) &&
            tracker.state.value.prompts.any { look(it) == look(p) }
    }
}

/**
 * WRITE-2: now or later, one choice. "Now" is always there, off while the task can't take anything in, so the others keep their places. Not for a command of the app's own.
 * "Succeeds" is Hermes's `completed`, nothing else (#108). With something waiting already it goes with that, by that one's rule.
 */
@Composable
private fun SendWhen(model: ChatModel, s: RunUi?, plan: SendPlan) {
    val words = model.draft.isNotBlank() && model.answering == null && appCommand(model.draft) == null
    val choices = if (s != null && s.phase.active && !s.lost && s.error !is RunError.Compressing && s.prompts.isEmpty() && words) s else null
    val choicesHold by pausedAfter(choices?.let { it.localId to (it.queued != null) }, own = words)
    Comes(choices) { choices -> // VIS-12: it makes room for a question as gently as the question comes
        ButtonRow(Modifier.padding(horizontal = 4.dp).selectableGroup().testTag("queueWhen"), 6.dp) {
            @Composable fun choice(words: String, on: Goes, mode: ComposeMode, enabled: Boolean = true) =
                SelectChip(words, plan.goes == on, { if (!choicesHold) model.plans.choose(mode, plan) }, height = 48.dp, fontSize = 13f, enabled = enabled)
            choice("Add now", Goes.Now, ComposeMode.Steer, model.plans.canAdd(choices))
            if (choices.queued != null) choice(Goes.Waiting.words!!, Goes.Waiting, if (choices.queuedIfOk) ComposeMode.IfOk else ComposeMode.Queue)
            else {
                choice(Goes.Done.words!!, Goes.Done, ComposeMode.Queue)
                choice(Goes.IfOk.words!!, Goes.IfOk, ComposeMode.IfOk)
            }
        }
    }
}

/** With less than this the strip has only its buttons. */
private val ROOM_FOR_LINES = 170.dp

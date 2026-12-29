package app.talaria.ui.chat

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ModelCatalog
import app.talaria.run.Conn
import app.talaria.run.RunTracker
import app.talaria.ui.ChatActions
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.SheetItem
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.TextInputDialog
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clip
import app.talaria.data.Drafts
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatRow
import app.talaria.ui.common.toastFloor
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    graph: AppGraph,
    model: ChatModel,
    onBack: () -> Unit,
    onNewChat: (agentId: String, prefill: String?) -> Unit,
    onEditAgent: (String) -> Unit,
    onOpenSession: (agentId: String, session: SessionDto) -> Unit,
    screen: app.talaria.ui.Screen.Chat? = null,
    list: ChatListModel? = null,
    onOpenRecent: (ChatRow) -> Unit = {},
    /** #57: beside the list, which shows the chats to pick up and what needs you: not repeated here. */
    besideList: Boolean = false,
    /** #57: something of the list's beside it is over this chat too (a waiting send is taken back). */
    coveredBeside: Boolean = false,
    /** 1.10.0: the bar of tasks was tapped: all of them, in a sheet. */
    onTasks: () -> Unit = {},
    /** 1.10.0: this chat was opened from that sheet over another one: "Return to “its title”", and the way back. */
    returnTo: String? = null,
    onReturn: () -> Unit = {},
    /** #110: beside the list on a tablet, the list can be hidden for room; null on a phone. */
    onToggleList: (() -> Unit)? = null,
    listHidden: Boolean = false,
    /** #118: an independent chat inside a local project goes back to that project list. */
    backLabel: String = "Back to chats",
    /** KEEP-1: a second opinion, or the question put to another agent: a new chat over this one, which is the way back. */
    onAskOther: (agentId: String, prefill: String?) -> Unit = onNewChat,
    /** KEEP-3: in a project: its other chat, where what is put to that chat's agent goes unless a new chat is chosen. */
    beside: ProjectBeside? = null,
    /** 0.0.9: the keyboard leaves little height ([rememberLowRoom]). */
    lowRoom: Boolean = rememberLowRoom(),
    /** #193: the next chat to read, offered at the end of this one, takes its place. Null: not offered (beside the list, in a project). */
    onNext: ((ChatRow) -> Unit)? = null,
) {
    val agents by graph.agents.collectAsState()
    val health by graph.health.status.collectAsState()
    val allTrackers by graph.runs.trackers.collectAsState()
    // Only this chat's tasks redraw the chat as they stream; the others only as they change state (the "needs you" bar).
    val otherStates by graph.runs.quietStates.collectAsState()
    val mine = model.trackers(allTrackers)
    // Each one's own state, collected: the steps, the card above the box and the rest all come from this one reading.
    val myStates = mine.map { t -> androidx.compose.runtime.key(t.localId) { t.state.collectAsState().value } }
    val myStateOf = mine.zip(myStates).associate { (t, s) -> t.localId to s }
    val toaster = LocalToaster.current
    val actions = remember { ChatActions(graph, toaster) }
    val scope = rememberCoroutineScope()
    val agent = agents.firstOrNull { it.id == model.agentId }
    val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
    val mark = agent?.let { marks[it.id] }
    // What covers the chat: one at a time, named, so a typo can't compile and "something is over the box" is one test.
    var overlay by remember { mutableStateOf<ChatOverlay?>(null) }
    // #118: the playbooks on this phone (null until read), and a launcher shortcut's, opened once on its new chat.
    val playbooksOrNull by graph.store.playbooks.collectAsState(initial = null)
    val playbooks = playbooksOrNull.orEmpty(); val playbooksRead = playbooksOrNull != null
    val lockOn = graph.store.settings.collectAsState(initial = null).value?.appLock == true
    LaunchedEffect(screen) { screen?.takeIf { it.playbook != null && !it.playbookOffered }?.let { it.playbookOffered = true; overlay = ChatOverlay.PlaybookOpen(it.playbook!!) } }
    /** #110: what Hermes records as branched from, or into, this chat; from the chats the list holds (nothing is asked for it). */
    fun related(): List<app.talaria.chat.Related.Link> {
        val me = model.session ?: return emptyList(); val a = agent ?: return emptyList()
        return app.talaria.chat.Related.of(list?.session(a.id, me.id) ?: me, list?.recent(a, Int.MAX_VALUE).orEmpty().map { it.session })
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // Closing a sheet must not bring the keyboard back by itself.
    LaunchedEffect(overlay) { if (overlay != null) focusManager.clearFocus() }
    // Back on the screen: what came meanwhile (a helper's result) shows. Never on a timer.
    // What was looked at is the model's: back from the app being away while another screen covered the chat counts too.
    val returned by graph.returns.collectAsState(); val hidden = app.talaria.ui.common.LocalLocked.current
    LaunchedEffect(returned, hidden, model.placing) { if (!hidden && !model.placing && returned > model.lookedAtReturns && model.liveRuns(graph.runs.trackers.value).none { !it.second.sendFailed && it.second.outcome == null }) { model.lookedAtReturns = returned; model.awaited(); model.refreshLatest() } }
    androidx.compose.runtime.DisposableEffect(model) { onDispose { graph.looking.remove(model) } }
    // A chat that couldn't be loaded tries again when it is shown again (its agent may have been fixed meanwhile).
    LaunchedEffect(Unit) { if (model.loadError != null) model.refreshLatest() }
    val focus = remember { FocusRequester() }
    val archiver = app.talaria.ui.rememberArchiver(graph)
    /** The owner's Stop, wherever it was tapped or typed: it says so when the task goes on, also once this screen was left. */
    fun stopTask(t: RunTracker) { val name = agent?.name ?: "the agent"; graph.scope.launch { if (t.stop() == RunTracker.Result.Failed) toaster.show("Couldn't reach $name. Try again.") } }

    val here = remember { mutableStateOf(true) } // stopping can take a while: don't go back from another screen
    // The model is closed when its screen leaves the stack (Navigator). Covered by another screen, a send waiting for
    // undo is taken back here: Undo can't be seen from there (#57).
    DisposableEffect(Unit) { onDispose { here.value = false; model.undoSend() } }

    val live = model.liveRuns(allTrackers) { t -> myStateOf[t.localId] ?: t.state.value }
    // #64: leaving the app with a task working keeps the steps it showed, for "N new steps since you looked" on return.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val liveNow by androidx.compose.runtime.rememberUpdatedState(live)
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) model.undoSend() // #57: not in front (the share sheet too): taken back
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) model.leftScreen(liveNow.map { it.second }, graph.locked.value) }
        lifecycle.addObserver(o); onDispose { lifecycle.removeObserver(o) }
    }
    val activeTracker = model.activeRun(allTrackers)
    val active = activeTracker?.let { t -> myStates.firstOrNull { it.localId == t.localId } }
    val plan = model.plan() // what Send does now, for the choices, the clock on it and the tap itself
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val saved = remember(model.history, live.map { it.second.localId to it.second.synced }, model.kept, model.savedRead, model.hiddenRows, model.addedRows) { model.shownTurns(live) }
    // #222: the helpers this chat sent off, looked at while it is on screen; and a report of theirs that Hermes never put in the chat, as if it had.
    val sent = rememberHelpers(graph, model, live.map { it.second }, quick = overlay is ChatOverlay.HelperSteps)
    val helpers = sent.seen; val sentOff = sent.steps; val whole = !model.hasOlder && model.history.isNotEmpty()
    val turns = remember(saved, sent, whole) { app.talaria.helpers.LateReports.into(saved, sent.open, helpers, whole) { id -> model.sessionId?.let { graph.helpers.lastRow(model.agentId, it, id) } } }
    ReadReports(graph, model, sent.ended, turns)
    val cards = LocalAnswerCards.current
    val conn = active?.conn ?: Conn.Live
    val modelOptions by graph.models.options.collectAsState()
    /** What an error's one button does. The text is always kept: in its bubble, and in the box where it has to be sent again by hand. */
    fun fix(words: String, files: Boolean, again: () -> Unit): (Fix) -> Unit = { f ->
        val text = if (files) app.talaria.attach.Parts.ownWords(words) else words
        // Accepted by the agent: the phone no longer has what was attached. Never sent again without it in silence.
        if (files && f in listOf(Fix.ChooseModel, Fix.ChangeText, Fix.NewChat)) toaster.explain("What you attached isn't included any more. Add it again if it's needed.")
        when (f) {
            Fix.Retry, Fix.SendAgain -> if (files) model.resendWithout(text) else again()
            Fix.ChooseModel -> { model.keepInBox(text); overlay = ChatOverlay.Picker }
            Fix.ChangeText -> { model.keepInBox(text); runCatching { focus.requestFocus() } }
            Fix.NewChat -> onNewChat(model.agentId, text)
            Fix.EditAgent -> agent?.let { onEditAgent(it.id) }
            Fix.Continue -> { model.continueFromHere(); runCatching { focus.requestFocus() } }
            Fix.ContinueElsewhere -> { model.continueFromHere(); overlay = ChatOverlay.Picker }
            Fix.Cancel, Fix.None -> Unit
        }
    }

    /** KEEP-3: this chat's questions with their replies, as shown: what can be put to another agent. */
    val asked by remember(model, turns, cards) { androidx.compose.runtime.derivedStateOf { turns.map { Opinions.of(it, model.meta[it.key], cards) } } }
    /** A finished task's reply is read once, not at each word of the next one's. */
    val read = remember(model, cards) { HashMap<String, Pair<app.talaria.run.RunUi, Asked>>() }
    fun asks(): List<Asked> = asked + live.map { (_, s) -> read[s.localId]?.takeIf { it.first === s }?.second ?: Opinions.of(s, cards).also { read[s.localId] = s to it } }

    // "Edit and ask again": a question that was answered goes back in the box. Nothing is sent, nothing is overwritten.
    fun edit(text: String, images: Int) {
        val words = if (images > 0) app.talaria.attach.Parts.ownWords(text) else text
        model.draft = Drafts.joined(model.draft, words)
        if (images > 0) toaster.explain((if (words.isEmpty()) "" else "The text is in the box. ") + "What was attached isn't included.")
        runCatching { focus.requestFocus() }
    }
    val editAgain: ((String, Int) -> Unit)? = if (activeTracker != null || model.answering != null) null
        else { text, images -> if (model.draft.isBlank()) { model.draft = ""; edit(text, images) } else overlay = ChatOverlay.EditAsk(text, images) }

    // For the finished turns: what they are given stays the same while a reply streams in, so they aren't drawn again at every word.
    val editNow by androidx.compose.runtime.rememberUpdatedState(editAgain)
    val fixNow by androidx.compose.runtime.rememberUpdatedState(::fix)

    val listState = rememberLazyListState()
    // #203: how this chat's agent is, on the new-chat screen and above the box. Never checked so far: it is, once.
    val reach = app.talaria.ui.agents.reachLine(agent, health[model.agentId])
    var reachAsked by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val fixReach: (app.talaria.ui.agents.ReachFix) -> Unit = { f ->
        if (f == app.talaria.ui.agents.ReachFix.OpenTailscale) app.talaria.Tailscale.openOr(graph.context, toaster)
        else { reachAsked++; graph.scope.launch { graph.health.refresh(listOf(model.agentId)) } }
    }
    val unchecked = agent != null && health[model.agentId] == null
    LaunchedEffect(model.agentId, unchecked) { if (unchecked) graph.health.refresh(listOf(model.agentId)) }
    app.talaria.ui.agents.WhenBack(graph, busy = model.refreshing || model.placing || live.any { (_, s) -> !s.sendFailed && s.outcome == null }, read = model::readAgain)
    // An error card, or the line about a chat that couldn't be loaded, says it already while it is on screen (a card is at its task's end).
    val offCards = live.mapNotNull { (_, s) -> "live-${s.localId}".takeIf { s.error == app.talaria.run.RunError.Unreachable } }
    val cardHeight = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.roundToPx() }
    val saidAbove by remember(offCards) { derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { (it.key in offCards && it.offset > -cardHeight) || it.key == "loadError" } } }
    val jumpImmediately = app.talaria.ui.common.reduceMotion()
    val nearTop by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= listState.layoutInfo.totalItemsCount - 3 } == true } }
    // Keyed on rows loaded (not turns): a page inside one long turn must still trigger the next page,
    // and keep going while the oldest turn is missing its question.
    val find = remember { FindState() }
    // READ-7: the words on the screen of Find and the outline. Kept when something that needs the owner closes it; leaving it lets them go.
    val seek = remember { mutableStateOf("") }
    LaunchedEffect(find.text, find.open) { seek.value = "" } // new words in the bar, or none: those kept are the older ones then
    fun openOutline() { if (seek.value.isBlank() && find.open) seek.value = find.text; overlay = ChatOverlay.Outline }
    // #57: a waiting send goes only while its Undo can be seen. Away (above), locked, Find or an answer in the box: taken back, in the box.
    val lockedNow = app.talaria.ui.common.LocalLocked.current
    // A sheet or dialog over the box (model.covered) hides it too.
    LaunchedEffect(lockedNow, find.open, model.answering, model.covered, coveredBeside) { if (lockedNow || find.open || model.answering != null || model.covered || coveredBeside) model.undoSend() }
    // Answer cards: whose buttons can be tapped, and what was said after each. One that waits goes on only while its button is there.
    val openCard = if (!cards || find.open || coveredBeside || model.answering != null) null else model.cardOpen(live, turns)
    // 0.0.5: faint in the empty box, from the frame the reply ends in. A new one waits until the chat stands still: the box grows for it, and the chat goes where the finger goes.
    val suggests by graph.suggestNext.collectAsState()
    val suggested = remember(model) { arrayOfNulls<String>(1) }
    val suggestion = (if (!suggests || find.open) null else model.suggestion(live, turns))?.takeIf { it == suggested[0] || !listState.isScrollInProgress }.also { suggested[0] = it }
    val cardWait = model.cardWait
    LaunchedEffect(openCard, cardWait) { if (cardWait != null && cardWait.reply != openCard) model.cardGone() }
    val next = if (cards) remember(turns, live.map { it.second.localId to it.second.userText }) { saidNext(turns, live.map { it.second }) { model.saidIn(it).firstOrNull()?.first } } else emptyMap()
    val undoSight = remember(model) { UndoSight() }
    /** At its full size from its first frame, at rest until its buttons may work; only a card something came after is an old one. */
    fun cardAt(key: String, newest: Boolean) = if (!cards) NoCard else if (!newest) CardState(chosen = next[key]) else if (openCard == null) CardState(rests = true) else CardState(live = cardWait == null, waits = cardWait?.words, sight = undoSight)
    val seeking by remember { derivedStateOf { overlay == ChatOverlay.Outline && seek.value.isNotBlank() } }
    LaunchedEffect(nearTop, model.history.size, model.hasOlder, model.loadingOlder, find.open, seeking) {
        if (find.open || seeking) return@LaunchedEffect // then older messages are loaded only when asked for
        val oldestHasQuestion = turns.firstOrNull()?.let { it.userText != null && !it.added || it.machine } == true // KEEP-3: words added to a task aren't its question
        if (model.hasOlder && !model.loadingOlder && !model.olderFailed && turns.isNotEmpty() && (nearTop || !oldestHasQuestion)) model.loadOlder()
    }
    // Scroll by itself only after the owner's own send, or while already at the bottom (§5.3).
    val newest = live.lastOrNull()?.second?.localId ?: turns.lastOrNull()?.key
    val atBottom = rememberAtBottom(listState)
    val held = KeepPlace(listState, atBottom)
    val under = rememberUnderChat(listState) // #193
    LaunchedEffect(newest) { if (atBottom.value && !model.landing) listState.scrollToItem(0) } // READ-1: landing, LandOnReply alone moves it
    LaunchedEffect(model.sends) { if (model.sends > model.sendsShown) { model.sendsShown = model.sends; model.readerMoved(); held.letGo(); atBottom.value = true; under.out = 0f; listState.animateScrollToItem(0) } }
    held.landing = { model.landing }
    held.moves = { model.moves }
    held.forgets = { task -> model.tookOver.values.remove(task) }
    val follows = remember(atBottom, model) { { atBottom.value || model.landing } }
    // And what the phone said of it meanwhile has been seen: its notices go, and it is read. Not while a tapped notice is about to show another chat.
    val inFront by graph.foreground.collectAsState(); val elsewhere by graph.elsewhere.collectAsState(initial = false)
    // Asked twice, a frame apart: a tapped notice that was just taken up has replaced this screen by then, and its chat wasn't looked at.
    // READ-1: a reply that came while the app was away starts at the top as well, for a reader who was at the end of the chat. Elsewhere they stay.
    // The app is put away: a landing is over, and what is on screen stays.
    val wasInFront = remember { booleanArrayOf(false) }
    LaunchedEffect(inFront) { if (wasInFront[0] && !inFront) model.landing = false; wasInFront[0] = inFront }
    LaunchedEffect(model, inFront, hidden, elsewhere, model.sessionId) { graph.looking.remove(model); model.sessionId?.let { if (inFront && !hidden && !graph.goingElsewhere()) {
        val key = app.talaria.data.chatKey(model.agentId, it)
        val new = graph.store.isNew(key)
        androidx.compose.runtime.withFrameNanos { }
        // Looked at only from here on, after both: the messages read on return mark it as read too, and one just left is still drawn until that frame.
        if (!graph.goingElsewhere()) { graph.looking[model] = key; graph.lookedAt(model.agentId, it); if (new && atBottom.value) model.land(back = true) }
    } } }
    // READ-1: the newest reply, for a chat opened on one not read yet. Nothing moves for one that failed, or while something is asked or at work.
    val rowMarks = remember(newest) { RowMarks() }
    val prompts = live.flatMap { it.second.prompts }.map { it.id to it.generation }
    val last = live.lastOrNull()?.second
    val lastTurn = turns.lastOrNull().takeIf { last == null }
    val newReply = last?.let { "live-${it.localId}" to it.finalText } ?: lastTurn?.let { "turn-${it.key}" to it.answer }
    LandOnReply(model, listState, atBottom, newReply?.takeIf { model.landing }?.let { (key, text) -> NewReply(key, text, outlineRow(key, model, live, turns, find.open) ?: 0) },
        asBefore = find.open || prompts.isNotEmpty() || live.any { (_, s) -> s.outcome == null || s.error != null } || lastTurn?.let { it.notice.isNotBlank() || model.meta[it.key]?.error != null } == true, rowMarks, under)
    // #222: opened on the news of a report that Hermes never put in the chat: it joins only after the landing, which went to a reply. Then the chat goes to it.
    val fetched = remember(turns) { turns.lastOrNull { app.talaria.helpers.LateReports.own(it) && graph.openHelpers.isNews(model.agentId, app.talaria.helpers.LateReports.step(it)) }?.key }
    val landingNow = model.landing
    LaunchedEffect(fetched) { if (fetched != null && landingNow) outlineRow("turn-$fetched", model, live, turns, find.open)?.let { row -> model.landing = false; atBottom.value = row == 0; under.out = 0f; listState.scrollToItem(row) } }
    // #117: the approval pulled up into the decision desk, while it still waits; answered, expired or replaced, the chat is back.
    val onDesk = deskPrompt(model, active) != null
    LaunchedEffect(onDesk) { if (!onDesk) model.desk = null }
    // #193: the next chat to read, under this one once nothing runs or waits here.
    val (touching, touched) = rememberTouched(listState)
    val fingerOnIt by remember { derivedStateOf { touched() && under.out > 0f } }
    val nextChat = if (onNext == null || list == null) null else rememberNextChat(graph, list, agents, otherStates, model.sessionId?.let { app.talaria.data.chatKey(model.agentId, it) },
        here = !find.open && !onDesk && model.restsHere(live), ended = model.endHere, held = fingerOnIt)
    val newestBefore = remember(model) { arrayOf(newest) }
    LaunchedEffect(newest) { // Something new here, and what was offered went with it: it doesn't leave its room open. A finished task that joins the history is no news.
        val same = newestBefore[0] == newest || newest != null && model.tookOver[newest.removePrefix("turn-")] == newestBefore[0]; newestBefore[0] = newest
        if (!same && nextChat == null && atBottom.value && !model.landing) under.out = 0f
    }
    androidx.compose.runtime.DisposableEffect(model) { onDispose { model.desk = null } } // left the chat: it opens as a card again
    // Second review: a table explored full screen from the conversation covers it as a sheet does.
    var tables by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val covering = remember { { open: Boolean -> tables += if (open) 1 else -1 } }
    val openTable = app.talaria.markdown.rememberOpenTable()
    val openPictures = rememberOpenPictures(graph.sent)
    /** KEEP-9: a saved answer (its agent, the copy) whose group and reminder are being given. */
    var pinning by remember { mutableStateOf<Pair<String, app.talaria.data.BoardPin>?>(null) }
    var boardsOpen by remember { mutableStateOf(false) }
    // The offer goes with the chat: from elsewhere "Add details" would open nothing.
    val offer = remember { longArrayOf(0) }
    DisposableEffect(Unit) { onDispose { toaster.dismiss(offer[0]) } }
    /** KEEP-9: saved at once, on the app's scope (leaving doesn't stop it), then said. Once, however often it is tapped. */
    fun saveNow(pin: app.talaria.data.BoardPin) {
        val agentId = model.agentId
        graph.scope.launch {
            val said = try {
                val there = graph.pins.save(agentId, pin, once = true)
                // The second half of a double tap finds what the first one just saved.
                val words = if (pin.savedAtMs - there.savedAtMs < 5_000) "Saved" else "Already saved"
                // Nor in the place of an Undo that still shows, which is worth more (its own offer it does replace).
                if (!here.value || toaster.pending.let { it != null && it.id != offer[0] }) return@launch toaster.show(words)
                toaster.show(words, "Add details") { pinning = agentId to there }
                offer[0] = toaster.pending?.id ?: 0
                return@launch
            } catch (e: java.io.IOException) { e.message } catch (e: IllegalArgumentException) { e.message }
            toaster.explain("Not saved. ${said.orEmpty()}".trim())
        }
    }
    // READ-12: the long questions the reader opened. Its row's top is kept still as one opens; as one closes the list keeps what is under it still by itself.
    val unfolding = remember(model, listState) { HashMap<String, Unfolded>() }
    fun unfolded(key: String) = unfolding.getOrPut(key) { Unfolded(model.stepOpen) { opening ->
        model.readerMoved()
        if (key.startsWith("live-")) atBottom.value = false
        if (opening) scope.holdTop(held, key) else { held.times++; held.opening = null }
    } }
    // #222: a report that never came: that helper's steps, and words to ask after it, below what is in the box. Nothing is sent.
    fun helperStep(id: String) = sentOff.firstOrNull { it.id == id || id in it.units }
    fun showHelper(step: app.talaria.history.SentOff) {
        fun found(all: List<app.talaria.helpers.Helper>) = all.filter { it.step == step.id }.let { l -> if (l.size == 1) ChatOverlay.HelperSteps(l[0], null) else if (l.isEmpty()) null else ChatOverlay.Helpers(step.id) }
        found(helpers.all)?.let { overlay = it; return }
        val sid = model.sessionId ?: return; val agentId = model.agentId
        scope.launch {
            val answered = graph.helpers.look(agentId, sid, listOf(step), app.talaria.history.HelperRows.ended(model.history))
            val o = found(graph.helpers.seen(agentId, sid).value.all)
            if (o != null && overlay == null) overlay = o else if (o == null) toaster.show(if (answered) helperGone(agent?.name ?: "The agent") else "Couldn't reach ${agent?.name}. Try again.")
        }
    }
    val helperActs = HelperActions(steps = { id -> helperStep(id)?.let { s -> { showHelper(s) } } },
        ask = if (model.answering != null || model.holding != null || find.open) null else { id -> model.draft = Drafts.joined(model.draft, howIsItGoing(helperStep(id))); runCatching { focus.requestFocus() } })
    fun pinFor(turn: String): ((String) -> Unit)? {
        val sid = model.sessionId ?: return null
        return { words ->
            if (words.length > 20_000) toaster.explain("Choose up to 20,000 characters to save.")
            else { overlay = null; saveNow(app.talaria.data.BoardPin(board = "", sessionId = sid, turn = turn, text = words, savedAtMs = System.currentTimeMillis())) }
        }
    }
    // KEEP-6: what is ticked in "Add from Saved", kept while one of its questions is open over it.
    val ticks = remember { mutableStateOf(app.talaria.ui.SavedTicks(graph.savedTab)) }
    val coveredNow = overlay != null || pinning != null || boardsOpen || onDesk || tables > 0 // read here, so a change draws the screen again
    androidx.compose.runtime.SideEffect { model.covered = coveredNow }
    // #117 the writing desk, for what the box writes now (a question that closes closes it); a send waiting closes it.
    var writing by androidx.compose.runtime.saveable.rememberSaveable(model.answering?.id, model.answering?.generation) { mutableStateOf(Writing.Closed) }
    val desk = if (model.holding != null || find.open || onDesk) Writing.Closed else writing
    // #117 Bird's-eye view: over the whole chat, which stays as it is underneath (so it is where it was when the outline goes).
    val outlineOpen = overlay == ChatOverlay.Outline && !onDesk
    val matches = remember(cards) { FindMatches(cards) }; val overMatches = remember(matches) { matches.beside() }
    // #222: the list of the helpers, or the steps of one, over the whole chat as well.
    val helpersOpen = !onDesk && (overlay is ChatOverlay.Helpers || overlay is ChatOverlay.HelperSteps)
    // #118: Save this question and a saved question's form cover the whole chat too.
    val playbookOpen = overlay is ChatOverlay.Reusable || overlay is ChatOverlay.PlaybookOpen || overlay == ChatOverlay.FromSaved // KEEP-6 too
    // An approval or a question that comes (or takes another's place) while it is open comes first: the outline goes, the card shows.
    // One already waiting when it was opened doesn't keep it shut.
    val promptsBefore = remember { arrayOf(prompts.toSet()) }
    // READ-7: with the keyboard up its fingers are still typing as the card takes the keys' place.
    val typed = remember { AfterTyping() }
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val keyboardUp by androidx.compose.runtime.rememberUpdatedState(androidx.compose.foundation.layout.WindowInsets.isImeVisible)
    val ime = androidx.compose.foundation.layout.WindowInsets.ime; val density = androidx.compose.ui.platform.LocalDensity.current
    val typing = { keyboardUp || ime.getBottom(density) > 0 }
    LaunchedEffect(typed) { typed.watch(typing) }
    LaunchedEffect(prompts) { val came = prompts.any { it !in promptsBefore[0] }; promptsBefore[0] = prompts.toSet(); if (came && (overlay == ChatOverlay.Outline || overlay is ChatOverlay.Helpers || overlay is ChatOverlay.HelperSteps)) { if (overlay == ChatOverlay.Outline && typing()) typed.begin(); overlay = null } }

    // What comes while a sheet covers the chat is said at the top of that sheet; what was waiting when it opened isn't.
    val waitingOver = remember { app.talaria.ui.common.Waiting().apply { onSee = { overlay = null } } }
    val atCover = remember(coveredNow) { prompts.toSet() }
    androidx.compose.runtime.SideEffect { waitingOver.line = coveredNow && prompts.any { it !in atCover } }

    // 0.0.9: typed in where the keyboard leaves no height for a chat over the box: the chat stands beside it. As before with anything that needs the width.
    val mayStandBeside = overlay == null && !find.open && prompts.isEmpty() && model.answering == null && !onDesk && desk != Writing.Full
    androidx.compose.runtime.SideEffect { model.mayStandBeside = mayStandBeside }
    val sideBySide = lowRoom && model.typedIn && mayStandBeside
    // The writing desk has the screen: the chat stays as it stood, out of sight ([LocalAway]). One that wasn't there yet comes when it is seen.
    val full = desk == Writing.Full; val stood = remember { BooleanArray(2) } // whether it was there, and beside the box
    if (!onDesk && !full) { stood[0] = true; stood[1] = sideBySide }
    held.away = full
    val inChat = remember { booleanArrayOf(false) } // a button or chosen words in the chat have the focus
    LaunchedEffect(full) { if (full) { if (inChat[0]) focusManager.clearFocus(); if (listState.isScrollInProgress && !atBottom.value) listState.stopScroll() } } // as when it was taken away: a fling ends

    val pickers = rememberPickers(onUris = model::attach, onPhoto = model::attachPhoto, onMissing = { toaster.show(it) })

    Box(Modifier.fillMaxSize().background(T.bg)) {
        ChatAndBox(sideBySide, Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().then(if (outlineOpen) Modifier else Modifier.imePadding()).then(if (desk == Writing.Full) Modifier.belowThePhones() else Modifier).then(if (outlineOpen || playbookOpen || helpersOpen) Modifier.clearAndSetSemantics {} else Modifier)) {
            // #117: an approval on the decision desk has the whole screen: no top bar, conversation or message box meanwhile.
            if (!onDesk && (!full || stood[0])) {
                // #191: sideways with the keyboard up there is no room for a bar and a whole message box: the bar and the lines under it
                // step aside, as a project's do. Back closes the keyboard, and they are there again. (Find has no message box.)
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                val bare = full || (sideBySide || androidx.compose.foundation.layout.WindowInsets.isImeVisible) && androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480 && !find.open && !outlineOpen
                // ---- top bar ----
                if (!bare) Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconTap(onClick = onBack, label = backLabel) { StrokeIcon(Ico.back, T.text, 22.dp) }
                    if (onToggleList != null) IconTap(onClick = onToggleList, label = if (listHidden) "Show chats" else "Hide chats", modifier = Modifier.testTag("toggleList")) { StrokeIcon(Ico.panel, if (listHidden) T.text3 else T.text, 20.dp) }
                    // #191: the model that answers, and the effort if one is chosen; the picker's own reading of the agent's list. Fast only if it would go along.
                    ChatNameAndAgent(model.session?.title, agent?.name ?: "Agent", mark?.takeIf { agent != null }, agent?.let { T.agent(it.color) } ?: T.grey,
                        if (model.choiceKnown) ModelCatalog.selected(modelOptions[model.agentId], model.choice.model, model.choice.provider).model else null,
                        unknown = if (model.choiceKnown) "Agent's own model" else "This chat's model", unknownShort = if (model.choiceKnown) "Own model" else "Its model", model.choice.effort.takeIf { model.choiceKnown }, fast = model.choiceKnown && model.sendChoice().fast,
                        modifier = Modifier.weight(1f)) { overlay = ChatOverlay.Picker }
                    val canFind = turns.isNotEmpty() || live.isNotEmpty()
                    IconTap(onClick = ::openOutline, label = FIND_HERE, enabled = canFind, modifier = Modifier.testTag("openFind")) { StrokeIcon(Ico.search, if (canFind) T.text2 else T.text3, 20.dp) } // READ-7
                    IconTap(onClick = { overlay = ChatOverlay.Menu }, label = "Chat options", enabled = model.sessionId != null) { StrokeIcon(Ico.dots, T.text, 20.dp) }
                }
                // 1.10.0: the chat this one was opened over, one tap away (Back goes there too).
                if (returnTo != null && !bare) Text(returnTo, color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 44.dp).clip(T.small).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onReturn)
                        .wrapContentHeight().padding(horizontal = 6.dp).testTag("returnTo"))
                val thisChat = model.sessionId?.let { app.talaria.data.chatKey(model.agentId, it) }
                // One that waits for the owner is always said: no notice comes while the app is open.
                if (!besideList && !full && (!bare || app.talaria.ui.common.needsYou(otherStates, thisChat) != null)) app.talaria.ui.common.TasksBar(otherStates, thisChat, "needsYou", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), onTasks)
                // #64's "new steps" lines of tasks no longer shown as working: the first rows of the list, before the live turns.
                val doneNewSince = newStepsLines(model, live)
                if (find.open) FindBar(find, matches.spots(live.map { it.second }, turns, find.text, above = doneNewSince.size), listState, model, countMessages(live.map { it.second }, turns),
                    onSummarised = { overlay = ChatOverlay.Whole(find.text) }, onPlaced = { under.out = 0f; atBottom.value = !listState.canScrollBackward })

                // ---- conversation ----
                Column(Modifier.piece(if (full) ChatPiece.Away else ChatPiece.Chat).fillMaxWidth().onFocusChanged { inChat[0] = it.hasFocus }.then(if (full) Modifier.outOfReach() else if (sideBySide) Modifier.semantics { isTraversalGroup = true } else Modifier)) {
                Box(Modifier.weight(1f).fillMaxWidth().pinch(onIn = { if (overlay == null) openOutline() })) {
                    if (model.isNew && live.isEmpty()) { if (!full) {
                        app.talaria.ui.agents.ShowsReach(graph, agents.map { it.id }) // the line, and the agent buttons
                        EmptyState(agent?.name ?: "Your agent", reach, fixReach, mark, agent?.let { T.agent(it.color) } ?: T.grey, agent?.takeIf { !besideList }?.let { a -> list?.recent(a, 1)?.firstOrNull() }, otherStates, onOpenRecent,
                            playbooks = playbooks.filter { it.agentId == model.agentId }, onPlaybook = { overlay = ChatOverlay.PlaybookOpen(it.id) }) }
                    } else {
                        // #55: selected words of a reply can be asked about (not while the box answers a question)
                        val waiting = model.holding != null // #57: the box can't change while a send waits
                        val ask: ((String) -> Unit)? = remember(model, model.answering, find.open, waiting) {
                            if (model.answering == null && !find.open && !waiting) { q -> model.askAbout(q); runCatching { focus.requestFocus() } } else null // Find hides the box
                        }
                        androidx.compose.runtime.CompositionLocalProvider(LocalAway provides full, app.talaria.markdown.LocalFindWords provides (if (find.open) find.text else ""), app.talaria.ui.common.LocalAsk provides ask, app.talaria.ui.common.LocalCovering provides covering, app.talaria.ui.common.LocalWaiting provides waitingOver, LocalClockFace provides rememberClockFace(), LocalHelperActions provides helperActs, app.talaria.markdown.LocalOpenTable provides openTable, LocalOpenPictures provides openPictures) { // #56: matches marked
                        FullScreenPictures(openPictures)
                        ChatTable(openTable, model, live.map { it.second }, turns) { toaster.show("Copied") }
                        val askOther = askWords(agents.filter { it.id != model.agentId }) // READ-6, KEEP-3
                        val offersNext: (@Composable () -> Unit)? = nextChat?.let { n -> { NextToRead(n, marks[n.row.agent.id], Modifier.padding(chatEdge().let { if (stood[1]) PaddingValues(start = it, end = 0.dp, bottom = 8.dp) else PaddingValues(start = it, end = it, bottom = 24.dp) })) { onNext?.invoke(n.row) } } }
                        ChatWithNext(under, listState, seen = !app.talaria.ui.common.LocalCovered.current && (turns.isNotEmpty() || live.isNotEmpty()), fits = { !model.landing || listState.layoutInfo.let { i -> i.visibleItemsInfo.firstOrNull { it.index == 0 }.let { r -> r != null && r.size + under.coming + i.beforeContentPadding + i.afterContentPadding <= i.viewportSize.height } } }, next = offersNext, modifier = touching) { LazyColumn(
                            state = listState, reverseLayout = true,
                            contentPadding = chatEdge().let { if (stood[1]) PaddingValues(start = it, end = 0.dp, top = 8.dp, bottom = 8.dp) else PaddingValues(start = it, end = it, top = 8.dp, bottom = 24.dp) },
                            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.Bottom),
                            modifier = Modifier.fillMaxSize().testTag(if (full) "conversationAway" else "conversation").endsLanding(model),
                        ) {
                            // reverseLayout: the first item sits at the bottom.
                            // What may have been added to a task, under that task; under none, at the bottom.
                            val unsure = if (find.open) emptyList() else model.maybeAdded() // Find counts the turns
                            val placeOf = { a: app.talaria.data.Addition -> addedPlace(a, live.map { it.second.localId }, turns) }
                            for (a in unsure.filter { placeOf(it) == null }.asReversed()) item(key = "added-${a.id}") { MaybeAdded(a, { toaster.show("Copied") }) { model.dismissAddition(a) } }
                            val loose = if (find.open) emptyList() else loosePlaces(model.looseAdded(live.map { it.second.localId }), live.map { it.second }, turns, model.hasOlder) // #223: added, and not in the chat (yet)
                            fun loose(at: String?) = loose.filter { it.second == at }.asReversed().forEach { (a, _) -> item(key = "unread-${a.id}") { AddedBubbles(listOf(a), { toaster.show("Copied") }, inTask = live.any { it.second.outcome == null && it.second.localId == a.task }) } }
                            loose(null)
                            // #64: at the bottom, under the task, even once a finished task has joined the history.
                            // A task no longer shown as working (finished and in the history): at the bottom, by name.
                            for (id in doneNewSince) item(key = "new-$id") {
                                NewSince(model, id, model.newSince(id, allTrackers), settled = true, name = model.doneText(id) ?: myStates.firstOrNull { it.localId == id }?.userText)
                            }
                            for ((t, s) in live.asReversed()) {
                                item(key = "live-${s.localId}") { val lines = remember { app.talaria.markdown.TextLines() }; Box(Modifier.keepsItsLine(listState, "live-${s.localId}", atBottom, held, lines).growsInPlace(listState, "live-${s.localId}", atBottom, held, held.stand(s.localId), over = s.outcome != null || s.lost).marksRow(rowMarks.takeIf { s.localId == newest })) {
                                    androidx.compose.runtime.CompositionLocalProvider(app.talaria.markdown.LocalTextLines provides lines, LocalPin provides pinFor(s.localId).takeIf { s.outcome != null }, LocalRowMarks provides rowMarks.takeIf { s.localId == newest }, LocalUnfolded provides unfolded("live-${s.localId}"), LocalStand provides held.stand(s.localId), LocalFollows provides follows) {
                                    LiveTurn(model, t, s, agent?.name ?: "The agent",
                                        onCopied = { toaster.show("Copied") }, onRetry = { model.retrySend(t) },
                                        limit = model.limitOf(s, modelOptions[model.agentId]), onFix = fix(s.userText, s.files.isNotEmpty()) { model.resend(s.userText, s.localId) }, onStop = { stopTask(t) }, onEdit = editAgain,
                                        onDetails = { overlay = ChatOverlay.Details(it) }, onSecondOpinion = if (s.outcome == null) null else asks().let { all -> Opinions.on(all, turns.size + live.indexOfFirst { it.second === s }) }?.let { a -> { overlay = ChatOverlay.Opinion(a) } }, onReusable = { q, a -> overlay = ChatOverlay.Reusable(q, a) }, askOther = askOther, onSteps = { a, f -> overlay = ChatOverlay.Steps(a, f) },
                                        onLog = { scope.holdTop(held, "live-${s.localId}") }, card = cardAt("live-${s.localId}", s.localId == newest))
                                    }
                                } }
                            }
                            var whole: String? = null // the task whose last turn, begun by words added to it, is under this one: this is a part of it too
                            for (turn in turns.asReversed()) {
                                for (a in unsure.filter { placeOf(it) == turn.key }.asReversed()) item(key = "added-${a.id}") { MaybeAdded(a, { toaster.show("Copied") }) { model.dismissAddition(a) } }
                                loose(turn.key)
                                val from = model.tookOver[turn.key]
                                val task = from ?: whole; whole = task.takeIf { turn.added }
                                item(key = "turn-${turn.key}") { val lines = remember { app.talaria.markdown.TextLines() }; Box(Modifier.keepsItsLine(listState, "turn-${turn.key}", atBottom, held, lines).then(if (task == null) Modifier else Modifier.growsInPlace(listState, "turn-${turn.key}", atBottom, held, held.stand(task), over = true, from = "live-$task", asked = !turn.added, part = from == null)).holdsItsTop(listState, "turn-${turn.key}", atBottom, held).marksRow(rowMarks.takeIf { turn.key == newest })) {
                                    val asItRan = remember { task != null && held.asItRan(listState, atBottom, "live-$task", added = from == null || turn.added) } // 0.0.9: as the row comes in, and until it is off the screen
                                    val pin = remember(turn.key, model.sessionId) { pinFor(turn.key) }
                                    val canEdit = editAgain != null
                                    // #223: a task is asked again with its question, not with what was added to it.
                                    val q = if (!turn.added) turn else remember(turn, turns) { turns.take(turns.indexOf(turn)).lastOrNull { !it.added } ?: turn }
                                    val onEdit = remember(turn, q, canEdit) { q.userText?.takeIf { canEdit && !turn.machine && turn.notice.isBlank() && !turn.cut }?.let { text -> { editNow?.invoke(text, q.userImages + q.userFiles.size); Unit } } }
                                    val onFix = remember(turn, q, model) { q.userText?.takeIf { !turn.machine }?.let { text -> { f: Fix -> fixNow(text, q.userImages > 0 || q.userFiles.isNotEmpty()) { model.resend(text, turn.key) }(f) } } }
                                    androidx.compose.runtime.CompositionLocalProvider(app.talaria.markdown.LocalTextLines provides lines, LocalPin provides pin, LocalRowMarks provides rowMarks.takeIf { turn.key == newest }, LocalUnfolded provides unfolded("turn-${turn.key}"), LocalStand provides from?.let(held::stand), LocalFollows provides follows) {
                                    val meta = model.meta[turn.key]
                                    val opinion = remember(turn, asked) { Opinions.on(asked, turns.indexOf(turn)) }
                                    HistoryTurn(model, turn, agent?.name ?: "The agent", onCopied = { toaster.show("Copied") }, onEdit = onEdit,
                                        limit = model.meta[turn.key]?.takeIf { it.error != null }?.let { ModelCatalog.limit(modelOptions[model.agentId], it.provider) }, onFix = onFix,
                                        chatLine = if (live.isEmpty() && turn.key == turns.last().key) chatLine(model.chatInfo) else null,
                                        onShowAll = { overlay = ChatOverlay.FullStep(it) }, last = live.isEmpty() && turn.key == turns.last().key,
                                        onDetails = { overlay = ChatOverlay.Details(it) }, onSecondOpinion = opinion?.let { a -> { overlay = ChatOverlay.Opinion(a) } }, onChanges = { overlay = ChatOverlay.Changes(it) },
                                        onShowInResults = { overlay = ChatOverlay.Results(it) }, onReusable = { q, a -> overlay = ChatOverlay.Reusable(q, a) },
                                        onLog = { model.readerMoved(); from?.let { held.stand(it).gone = true }; scope.holdTop(held, "turn-${turn.key}") }, askOther = askOther, question = q, onSteps = { a, f -> overlay = ChatOverlay.Steps(a, f) }, card = cardAt("turn-${turn.key}", live.isEmpty() && turn.key == newest), asItRan = asItRan)
                                    }
                                } }
                            }
                            loose(ABOVE_ALL)
                            if (model.loadingOlder || (model.loadingFirst && turns.isEmpty())) item("older") { SkeletonRow() }
                            else if (!model.hasOlder && model.compactedOffered) item("compacted") { // #56
                                Text("Show the whole chat, with summarised messages", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) { overlay = ChatOverlay.Whole() }.besideCards().padding(vertical = 12.dp).testTag("showCompacted"))
                            }
                            else if (model.olderFailed) item("olderFailed") {
                                Text("Couldn't load older messages. Tap to try again.", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button) { model.loadOlder(userAsked = true) }.besideCards().padding(vertical = 12.dp))
                            }
                            model.loadError?.let { err -> item("loadError") {
                                Column(Modifier.besideCards(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StatusLine(err)
                                    if (agent != null && err == app.talaria.Tailscale.words(agent.name)) app.talaria.ui.common.PillButton(app.talaria.Tailscale.OPEN, { app.talaria.Tailscale.openOr(graph.context, toaster) }, height = 44.dp, modifier = Modifier.testTag("openTailscale"))
                                }
                            } }
                        } } }
                    }
                    val away by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 400 } }
                    // The steps line under the task says it better than "Back online · caught up".
                    val noticeConn = if (conn is Conn.CaughtUp && model.lookedSteps.keys.any { model.newSince(it, allTrackers) > 0 }) Conn.Live else conn
                    if (!full) LatestNavigation(away && cardWait == null, active, // it would lie on a waiting card's Undo
                        prompts.isNotEmpty() || model.answering != null, find.open, noticeConn,
                        model.showingSaved, model.refreshing, model::refreshLatest, agentName = agent?.name ?: "The agent", onOutline = if (away && live.map { it.second }.let { l -> remember(turns, l) { Outline.worthIt(turns, l) } }) (::openOutline) else null, onJump = {
                        model.readerMoved(); held.letGo(); atBottom.value = true
                        scope.launch { if (jumpImmediately) listState.scrollToItem(0) else listState.animateScrollToItem(0) }
                    })
                }
                // #203: in the conversation's own room, so it can't push the cards, the box or Send off the screen.
                if (agent != null && health[model.agentId]?.reach == app.talaria.ui.agents.Reach.Unreachable && !(model.isNew && live.isEmpty()) && !find.open && (full || !bare)) { // out of sight it keeps its room: without it the list is higher there
                    if (!full) app.talaria.ui.agents.ShowsReach(graph, listOf(model.agentId)) // here, or in what says it above
                    if (!saidAbove) app.talaria.ui.agents.ReachStrip(reach, fixReach)
                }
                }
            }

            // ---- cards above the composer ----
            val runCommand: (String) -> Unit = { cmd ->
                if (cmd.startsWith("/title ")) { // renamed at once; refused, it is back in the box
                    val s = model.session; val typed = model.draft
                    if (s == null || agent == null) toaster.show("Send a message first")
                    else { model.draft = ""; actions.titleTyped(agent, s, cmd.drop(7), typed) }
                } else when (cmd) {
                    "/new" -> agent?.let { onNewChat(it.id, null) }
                    "/model" -> overlay = ChatOverlay.Picker
                    "/stop" -> if (activeTracker != null) stopTask(activeTracker) else toaster.show("Nothing is running")
                    "/retry" -> model.lastUserText()?.let { if (model.lastHadFiles()) model.resendWithout(it) else model.resend(it, model.lastTurn()) } ?: toaster.show("Nothing to send again")
                    "/title" -> if (model.sessionId != null) overlay = ChatOverlay.Rename else toaster.show("Send a message first")
                    "/branch" -> branch(graph, model, toaster, here, onOpenSession)
                }
            }
            val skills by graph.skills.skills.collectAsState()
            LaunchedEffect(model.agentId, agent?.baseUrl) { graph.skills.load(model.agentId) }
            // ---- the "/" menu (WRITE-12) ---- not over the open desk (#117 review)
            fun slashOpen() = slashWord(model.draft) != null && overlay == null && model.answering == null && !onDesk && desk == Writing.Closed
            // What surely can't work now isn't listed; while a task the phone knew of may still be read back, it may.
            val ready = graph.runs.restored.isCompleted
            val hidden = if (!slashOpen()) emptyMap() else buildMap {
                if (ready && activeTracker == null && model.sessionId?.let { graph.runs.running(model.agentId, it) } == null) put("/stop", "Nothing is running")
                if (model.sessionId == null) { put("/title", "Send a message first"); put("/branch", "Send a message first") }
                if ((ready || model.isNew) && model.nothingToRetry()) put("/retry", "Nothing to send again")
            }
            fun slashNow() = if (slashOpen()) slashList(model.draft, skills[model.agentId].orEmpty(), hidden) else null
            val slash = slashNow()
            // What comes or goes by itself moves the rows under a finger: for the usual moment no tap counts, nor Enter. Another list, or the same one somewhere else.
            val slashHeld by pausedAfter(slash?.items?.map { it.cmd } to slash?.reason, own = model.draft to (slash != null))
            val slashRows = remember(model) { RowsStand() }
            slashRows.Follow(slash?.draft)
            fun slashMoved() = slashHeld || slashRows.moved
            val slashKeys = remember(model) { SlashKeys() }
            slashKeys.onWords(model.draft)
            val pick: (SlashItem, Boolean) -> Unit = { item, byKey ->
                if (item.kind == "Skill") model.draft = item.cmd + " "
                else if (byKey && item.cmd == "/retry") model.draft = item.cmd // it would send at once, on what may be a half-typed word
                else { model.draft = ""; runCommand(item.cmd) }
            }
            slashKeys.look = ::slashNow; slashKeys.held = ::slashMoved; slashKeys.onPick = { pick(it, true) }
            // [ChatAndBox] measures the box and its controls first. A wrapped slash menu scrolls in the room left above them.
                if (slash != null && !slashKeys.isClosed(slash.draft)) {
                    Box(Modifier.piece(ChatPiece.Slash).then(if (sideBySide) Modifier.semantics { isTraversalGroup = true; traversalIndex = 1f } else Modifier).padding(start = 12.dp, end = 12.dp, bottom = 8.dp).onGloballyPositioned { slashRows.onPlace(it.positionInWindow().y.roundToInt(), it.size.height) }) {
                        SlashMenu(slash.items, slashKeys.marked(slash), slash.reason, slashMoved(), slashKeys.said(slash)) { if (!slashMoved()) pick(it, false) }
                    }
                }
                Box(Modifier.piece(ChatPiece.Floor).toastFloor())
                androidx.compose.runtime.CompositionLocalProvider(app.talaria.ui.common.LocalCovering provides covering, app.talaria.ui.common.LocalWaiting provides waitingOver) {
                AboveComposer(model, activeTracker, active, agent?.name ?: "The agent", focus, plan, Modifier.piece(ChatPiece.Above), closeFind = find::close, writing = desk, coveredBeside = coveredBeside, settled = live.isEmpty(), boxHidden = find.open, typed = typed,
                    signature = { app.talaria.ui.common.Signature(mark, agent?.let { T.agent(it.color) } ?: T.grey, 12.dp) }) { runCatching { graph.client(model.agentId)?.health()?.version }.getOrNull() }
                }

                val unsent = model.isNew && live.isEmpty()
                if (unsent && agents.size > 1) Box(Modifier.piece(ChatPiece.Strip)) { AgentChoice(agents, health, model.agentId) { model.pickAgent(it) } }
                // The owner's bug: nearly spent, it says so before anything is sent (a hint, never a block)
                if (!find.open && !onDesk) ModelCatalog.allowanceLine(modelOptions[model.agentId], model.choice.model, model.choice.provider)?.let { line ->
                    Text(line, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.piece(ChatPiece.Strip).padding(start = 24.dp, end = 24.dp, top = 4.dp).testTag("allowanceLine"))
                }

                // #222: over the box, not in the chat's own room: it is there however far up the reader is. Not where the keyboard leaves no room for it (#191).
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                val noRoom = (sideBySide || androidx.compose.foundation.layout.WindowInsets.isImeVisible) && androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480 && !outlineOpen
                if (!find.open && !onDesk && desk != Writing.Full && !noRoom) Box(Modifier.piece(ChatPiece.Strip)) { HelpersBar(helpers) { keyboard?.hide(); overlay = ChatOverlay.Helpers() } }

                // ---- composer ----
                // A new chat opens ready to type: once, and never behind the lock screen.
                val locked = app.talaria.ui.common.LocalLocked.current
                LaunchedEffect(Unit) {
                    if (!unsent || screen == null || screen.typingOffered) return@LaunchedEffect
                    screen.typingOffered = true
                    if (locked || screen.playbook != null) return@LaunchedEffect // #118: a shortcut's form opens first, without the keyboard
                    androidx.compose.runtime.withFrameNanos { }
                    runCatching { focus.requestFocus() }
                    keyboard?.show()
                }
                val voice = rememberVoiceTyping(onText = { target, text -> spoken(graph, model, target, text) }, onMissing = { toaster.show("No voice typing app. Try your keyboard's mic.") })
                if (!find.open && !onDesk && model.answering == null && (model.files.isNotEmpty() || model.attaching > 0)) Box(Modifier.piece(ChatPiece.Strip)) { AttachBar(model, busy = active != null && active.error !is app.talaria.run.RunError.Compressing) { keyboard?.hide(); overlay = ChatOverlay.PdfPages(it) } }
                val sharing = graph.shared.collectAsState().value != null // the root's own sheet, over the chat: only the box's light is told, nothing waits or is taken back for it
                if (!find.open && !onDesk) Composer(
                    model = model, agentName = agent?.name ?: "your agent", busy = active != null && active.phase.active && !active.lost && active.error !is app.talaria.run.RunError.Compressing,
                    stopping = active?.stopping == true, focus = focus,
                    onStop = { activeTracker?.let(::stopTask) },
                    onAttach = { overlay = ChatOverlay.Attach },
                    onMic = voice,
                    onCommand = runCommand,
                    writing = desk, onWriting = { writing = it },
                    // #117 review: at full the cards are out of sight; a prompt other than the one being answered is said in the desk
                    waiting = active?.prompts.orEmpty().any { p -> model.answering?.let { it.id == p.id && it.generation == p.generation } != true },
                    taskId = activeTracker?.localId, plan = plan,
                    working = atWork(active), sight = !coveredBeside && !sharing,
                    suggestion = suggestion, staysPut = Modifier.piece(ChatPiece.Box).then(if (sideBySide) Modifier.semantics { isTraversalGroup = true; traversalIndex = 2f } else Modifier).keepsPlaceAbove(listState, atBottom, held, suggestion, closed = desk == Writing.Closed && !sideBySide),
                    menuKeys = slashKeys::take,
                )
        }
        // The history's part is worked out once; only the live tasks again as they stream.
        if (outlineOpen) { val entries = remember(turns, model.meta.toMap()) { Outline.of(turns, emptyList(), model.meta) } + Outline.of(emptyList(), live.map { it.second })
        OutlineView(entries, here = remember { listState.readingKey() }, olderNotLoaded = model.hasOlder,
            onClose = { seek.value = ""; overlay = null }, onGo = { key, down ->
                seek.value = ""; overlay = null; model.readerMoved()
                outlineRow(key, model, live, turns, find.open)?.let { row -> atBottom.value = false; under.out = 0f; scope.launch { listState.showPassage(row, down) } }
            }, words = seek) { words ->
            val states = live.map { it.second }
            FoundList(words, overMatches.spots(states, turns, words), overMatches, entries, model, countMessages(states, turns),
                onSummarised = { overlay = ChatOverlay.Whole(words, from = ChatOverlay.Outline) }) { spot ->
                focusManager.clearFocus(); seek.value = ""; overlay = null; atBottom.value = false // the bar takes the chat there, and says where it stands then
                find.show(words, spot.key)
            }
        }
        }
        // #222: under a clock kept right, as the chat's own times are.
        if (helpersOpen) androidx.compose.runtime.CompositionLocalProvider(LocalClockFace provides rememberClockFace()) {
            val name = agent?.name ?: "the agent"
            (overlay as? ChatOverlay.Helpers)?.let { o ->
                HelpersView(helpers, o.step, name, model.session?.title?.ifBlank { null } ?: name, { app.talaria.ui.common.Signature(mark, agent?.let { T.agent(it.color) } ?: T.grey, 11.dp) }, onClose = { overlay = null }) { overlay = ChatOverlay.HelperSteps(it, o) }
            }
            (overlay as? ChatOverlay.HelperSteps)?.let { o ->
                HelperStepsView(helpers.all.firstOrNull { it.id == o.helper.id } ?: o.helper, helpers, name, remember(model.agentId, agent?.baseUrl) { graph.client(model.agentId) }, if (o.from == null) "Back to the chat" else "Back to the helpers",
                    onCopied = { toaster.show("Copied") }, onClose = { overlay = o.from })
            }
        }
        (overlay as? ChatOverlay.Reusable)?.let { o -> MakeReusableView(o.text, agent?.name ?: "the agent", o.attached, onClose = { overlay = null }) { name, marked, labels, others ->
            overlay = null
            val pb = app.talaria.chat.Playbooks.make(java.util.UUID.randomUUID().toString(), model.agentId, name, o.text, marked, { labels[it.first].orEmpty() }, { others[it.first].orEmpty() })
            graph.scope.launch {
                try { if (graph.store.savePlaybook(pb)) toaster.show("Saved. It's in ${agent?.name ?: "the agent"}'s new chats.") else toaster.show("Not saved: its agent has been removed.") }
                catch (_: java.io.IOException) { toaster.show("Couldn't save the question: the phone's storage is full.") }
            }
        } }
        (overlay as? ChatOverlay.PlaybookOpen)?.let { o ->
            val pb = playbooks.firstOrNull { it.id == o.id && (o.here || it.agentId == model.agentId) }
            val back = if (o.here) ChatOverlay.FromSaved else null
            if (pb == null) LaunchedEffect(o, playbooksRead) { if (playbooksRead) { overlay = back; toaster.show("That saved question isn't on this phone any more.") } }
            else PlaybookForm(pb, (if (o.here) agents.firstOrNull { it.id == pb.agentId } else agent)?.name ?: "the agent", onClose = { overlay = back }, here = o.here,
                onReview = { text -> if (o.here) {
                    // KEEP-6: opened from "Add from Saved": into this box, below what is there, once. Written for another agent's machine, its
                    // `@file:` is switched off, as in what is passed across. Something still ticked: back to it.
                    if (overlay == o) {
                        val safe = if (pb.agentId == model.agentId) text else app.talaria.Share.defuse(text)
                        app.talaria.ui.whyNot(listOf(app.talaria.ui.Pick(app.talaria.SharedText(safe))), emptyList(), 0, model.draft)?.let { return@PlaybookForm toaster.show(it) } // stays on the form
                        model.draft = Drafts.joined(model.draft, safe); if (safe != text) toaster.show(app.talaria.ui.SWITCHED_OFF)
                        overlay = if (ticks.value.ids.isEmpty()) null else back
                    }
                } else {
                    // As Edit and ask again (waits while a task works); text in the box: asked first, in a playbook's words (review r1).
                    overlay = null
                    when { editAgain == null -> toaster.show("Wait until ${agent?.name ?: "the agent"} has finished."); model.draft.isBlank() -> editAgain(text, 0); else -> overlay = ChatOverlay.EditAsk(text, 0, request = true) }
                } },
                lockOn = lockOn,
                onPin = { if (!app.talaria.chat.Playbooks.pin(graph.context, pb)) toaster.show("This phone's home screen can't add it.") },
                onDelete = {
                    overlay = back
                    graph.scope.launch {
                        try {
                            graph.store.deletePlaybook(pb.id); app.talaria.chat.Playbooks.unpin(graph.context, pb.id)
                            // Review r1: an Undo after its agent was removed saves nothing and leaves the shortcut greyed.
                            toaster.show("Question deleted", "Undo") { graph.scope.launch { runCatching { if (graph.store.savePlaybook(pb)) app.talaria.chat.Playbooks.repin(graph.context, pb) } } }
                        } catch (_: java.io.IOException) { toaster.show("Couldn't delete it: the phone's storage is full.") }
                    }
                })
        }
        if (overlay == ChatOverlay.FromSaved) androidx.compose.runtime.CompositionLocalProvider(app.talaria.ui.common.LocalWaiting provides waitingOver) {
            app.talaria.ui.FromSavedView(graph, model, ticks.value, onQuestion = { overlay = ChatOverlay.PlaybookOpen(it.id, here = true) }, onClose = { overlay = null })
        }
        Announcer(agent?.name ?: "The agent", mine, myStates, otherStates.filter { it.localId !in myStateOf }, quiet = desk == Writing.Full || waitingOver.sheets > 0, locked = lockedNow,
            off = health[model.agentId].let { if (it == null || it.rechecking) null else if (it.reach == app.talaria.ui.agents.Reach.Unreachable) reach.words else "" }, offAsked = reachAsked, added = model.addedStates())
    }

    androidx.compose.runtime.CompositionLocalProvider(app.talaria.ui.common.LocalWaiting provides waitingOver) { // every sheet from here on
    pinning?.let { (of, pin) -> PinDetailsSheet(graph.pins, of, pin) { pinning = null } }
    // Kept while one of its files is open: closing that goes back to the same place in the list.
    val changesAt = remember(overlay is ChatOverlay.Changes || overlay is ChatOverlay.Change) { androidx.compose.foundation.lazy.LazyListState() }
    if (boardsOpen) PinboardsSheet(graph.pins, model.agentId, onDismiss = { boardsOpen = false },
        onSource = { sid -> boardsOpen = false; if (sid != model.sessionId) onOpenSession(model.agentId, SessionDto(sid)) },
        onFollowUp = { text -> boardsOpen = false; onNewChat(model.agentId, text) })

    when (overlay) {
        is ChatOverlay.Whole -> { // #56
            val o = overlay as? ChatOverlay.Whole; val c = graph.client(model.agentId); val sid = model.sessionId
            if (c != null && sid != null) WholeChatSheet(c, sid, agent?.name ?: "The agent", find = o?.words.orEmpty()) { overlay = o?.from.takeIf { !waitingOver.line } /* not over what came for the owner meanwhile */ } else LaunchedEffect(Unit) { overlay = null }
        }
        ChatOverlay.Related -> RelatedSheet(related(), onOpen = { s -> overlay = null; onOpenSession(model.agentId, s) }, onDismiss = { overlay = null })
        ChatOverlay.Picker -> PickerSheet(graph, model, agents, health, onDismiss = { overlay = null }, onAskOther = { other ->
            // KEEP-3: seen and cleaned first. With no question to ask yet there is nothing to see: a new chat with that agent.
            val ask = Opinions.last(asks())
            overlay = if (ask == null || ask.question.isBlank() && ask.reply == null) null else ChatOverlay.Opinion(ask.copy(to = other))
            if (overlay == null) { onAskOther(other, null); if (ask?.hadFiles == true) toaster.explain(NOT_INCLUDED) }
        })
        ChatOverlay.Attach -> AttachSheet(onDismiss = { overlay = null }, onPhotos = { overlay = null; pickers.photos() }, onCamera = { overlay = null; pickers.camera() }, onFiles = { overlay = null; pickers.files() },
            onSaved = { ticks.value = app.talaria.ui.SavedTicks(graph.savedTab); overlay = ChatOverlay.FromSaved })
        is ChatOverlay.PdfPages -> (overlay as? ChatOverlay.PdfPages)?.let { PagesSheet(model, it.key) { overlay = null } }
        ChatOverlay.Menu -> Sheet(onDismiss = { overlay = null }, padding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 26.dp), scrolls = true) {
            val s = model.session
            SheetItem("Rename") { overlay = ChatOverlay.Rename }
            if (s != null && agent != null) app.talaria.chat.FirstTitle.of(s, model.firstWords())?.let { t -> SheetItem("Use my first message as the title") { overlay = null; graph.scope.launch { actions.titleFromFirst(agent, s, t) } } }
            SheetItem(if (s?.pinned == true) "Unpin" else "Pin") {
                overlay = null
                if (s != null && agent != null) graph.scope.launch { actions.setPinned(agent, s, !s.pinned) }
            }
            SheetItem("Saved answers") { overlay = null; boardsOpen = true }
            if (related().isNotEmpty()) SheetItem("Related chats") { overlay = ChatOverlay.Related }
            // #56: come back to it later: unread on the list, as a reply that came while away would be.
            model.sessionId?.let { sid -> SheetItem("Mark as unread") {
                overlay = null
                graph.scope.launch { runCatching { graph.store.setUnread(app.talaria.data.chatKey(model.agentId, sid), true, marked = true) } }
                onBack()
            } }
            SheetItem("Copy whole chat") {
                overlay = null
                val c = app.talaria.chat.WholeChat.forClipboard(turns, live.map { it.second }, agent?.name ?: "Agent", cards)
                fun messages(n: Int) = "$n ${if (n == 1) "message" else "messages"}"
                val older = if (model.hasOlder) " Older ones aren't loaded yet: scroll up to the start first to copy them too." else ""
                when {
                    c.of == 0 -> toaster.show("Nothing to copy yet.")
                    c.count == 0 -> toaster.explain("The newest message is too long to copy at once. Nothing was copied.") // the clipboard keeps what it had
                    runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(c.text)) }.isFailure -> toaster.show("Couldn't copy the chat.")
                    c.count < c.of -> toaster.explain("Copied the newest ${messages(c.count)} of the ${c.of} loaded on this phone: all of them are too long to copy at once.$older")
                    older.isNotEmpty() -> toaster.explain("Copied the ${messages(c.count)} loaded on this phone.$older")
                    else -> toaster.show("Copied ${messages(c.count)}")
                }
            }
            SheetItem("Archive") {
                overlay = null
                if (s != null && agent != null) ChatRow(agent, s).let { row ->
                    archiver.archive(agent, s, hide = { list?.hideLocal(row, it) }, done = { list?.archived(row); if (here.value) onBack() }, undone = { list?.hideLocal(row, false); list?.upsertLocal(agent.id, it) })
                }
            }
            SheetItem("Delete…", color = T.fail) {
                overlay = null
                if (s != null && graph.runs.running(model.agentId, s.id) != null) toaster.show(ChatActions.STOP_FIRST) else overlay = ChatOverlay.Delete
            }
        }
        else -> {} // a dialog: below
    }
    (overlay as? ChatOverlay.EditAsk)?.let { (text, images, request) ->
        if (editAgain == null) { overlay = null; return@let }
        ConfirmDialog("Add it to the box?", "There is text in the box that isn't sent. The ${if (request) "request" else "earlier message"} goes below it. Nothing is sent.", "Add it",
            onConfirm = { overlay = null; edit(text, images) }, onDismiss = { overlay = null })
    }
    (overlay as? ChatOverlay.Details)?.let { ReplyDetailsSheet(it.details) { overlay = null } }
    (overlay as? ChatOverlay.Changes)?.let { o -> ChangesSheet(o.changes, onOpen = { overlay = ChatOverlay.Change(it, o.changes) }, onDismiss = { overlay = null }, state = changesAt) }
    (overlay as? ChatOverlay.Change)?.let { o -> ChangeSheet(o.change, agent?.name ?: "the agent", onCopied = { toaster.show("Copied") }, onDismiss = { overlay = ChatOverlay.Changes(o.from) }, from = o.from, onGo = { overlay = ChatOverlay.Change(it, o.from) }) }
    (overlay as? ChatOverlay.Opinion)?.let { o ->
        /** Once, however fast it is tapped, and only to an agent that is still there. */
        fun once(to: String, go: () -> Unit) { if (overlay === o && !graph.locked.value && graph.agents.value.any { it.id == to }) { overlay = null; go() } }
        SecondOpinionSheet(o.ask, agents, agent, beside?.let { b -> ProjectBeside(b.name, b.chat) { text -> once(b.chat.agentId) { b.put(text) } } },
            onNew = { a, text, justQuestion -> once(a) { onAskOther(a, text); if (justQuestion && o.ask.hadFiles) toaster.explain(NOT_INCLUDED) } }, onDismiss = { overlay = null })
    }
    (overlay as? ChatOverlay.FullStep)?.let { o -> val step = o.step
        val (text, cutFrom) = remember(step, model.history) { model.stepOutput(step) }
        val row = remember(step, model.history) { model.stepRow(step) }
        StepOutputSheet(step, text, cutFrom, agent?.name ?: "the agent", onCopied = { toaster.show("Copied") }, onDismiss = { overlay = o.from }, row = row, find = (o.from as? ChatOverlay.Results)?.ask?.words.orEmpty().trim())
    }
    // READ-2: kept while one of its steps is open in full, as the list of changes is.
    val stepsAt = remember(overlay is ChatOverlay.Steps || (overlay as? ChatOverlay.FullStep)?.from is ChatOverlay.Steps) { androidx.compose.foundation.lazy.LazyListState() }
    (overlay as? ChatOverlay.Steps)?.let { o ->
        val now = stepsNow(model, turns, o.ask, last = live.isEmpty())
        StepsSheet(now, o.failedOnly, onFailedOnly = { overlay = o.copy(failedOnly = it) }, isStepOpen = { model.stepIsOpen(now.turn, it) }, onToggleStep = { model.toggleStep(now.turn, it) },
            onShowAll = { overlay = ChatOverlay.FullStep(it, o) }, onDismiss = { overlay = null }, state = stepsAt)
    }
    // #117 (7): the matching lines of that task's step results, from what the phone has; a step opens in full as from the log.
    (overlay as? ChatOverlay.Results)?.ask?.let { a ->
        MatchingResultsSheet(a, output = { model.stepOutput(it) }, onOpen = { overlay = ChatOverlay.FullStep(it, ChatOverlay.Results(a)) }, onDismiss = { overlay = null })
    }
    if (overlay == ChatOverlay.Rename) {
        TextInputDialog("Rename chat", model.session?.title.orEmpty(), "Save", onConfirm = { t ->
            overlay = null
            val s = model.session
            if (s != null && agent != null) graph.scope.launch { actions.rename(agent, s, t) }
        }, onDismiss = { overlay = null })
    }
    if (overlay == ChatOverlay.Delete) {
        ConfirmDialog("Delete this chat?", "It will be removed from ${agent?.name ?: "the agent"} for good. This can't be undone.${app.talaria.ui.project.projectsLostWith(graph, agent?.id, model.session?.id)}", "Delete", onConfirm = {
            overlay = null
            val s = model.session
            // Not the screen's scope: leaving while the agent deletes must not stop the phone forgetting the chat.
            if (s != null && agent != null) graph.scope.launch { if (actions.delete(agent, s)) { list?.hideLocal(ChatRow(agent, s), true); if (here.value) onBack() } }
        }, onDismiss = { overlay = null }, destructive = true)
    }
    }
}

/**
 * /branch: Hermes copies the chat and marks the original ended. #110: under an id of the phone's own ([app.talaria.chat.Forks]),
 * on the app's scope: leaving doesn't stop it, and the copy opens only if this chat is still the one shown.
 */
internal fun branch(graph: AppGraph, model: ChatModel, toaster: app.talaria.ui.common.Toaster, here: androidx.compose.runtime.State<Boolean>, open: (String, SessionDto) -> Unit) {
    val sid = model.sessionId ?: return toaster.show("Send a message first")
    val agent = model.agent ?: return
    val client = graph.client(agent.id) ?: return
    graph.scope.launch {
        when (val r = graph.forks.branch(client, agent.id, sid)) {
            is app.talaria.chat.Forks.Outcome.Made -> { graph.sent.branched(agent.id, sid, r.fork.id); toaster.show(if (r.earlier) "Found the copy made earlier." else "Chat copied. The original is marked ended."); if (here.value && model.sessionId == sid) open(agent.id, r.fork) }
            app.talaria.chat.Forks.Outcome.Busy -> toaster.show("A copy of this chat is already being made.")
            app.talaria.chat.Forks.Outcome.Unsaved -> toaster.show("Nothing was copied: the phone's storage is full.")
            app.talaria.chat.Forks.Outcome.Unread -> toaster.explain("A copy of this chat was made, but it couldn't be opened. Look for it in the list.")
            is app.talaria.chat.Forks.Outcome.Refused -> ChatActions.showError(graph.context, toaster, agent, r.e)
            // Not sent again by itself: the copy may still be on its way.
            is app.talaria.chat.Forks.Outcome.Unknown -> toaster.explain("The answer was lost. A copy of this chat may have been made: look in the list" +
                if (r.again) ", or use /branch again, which won't make a second copy." else " before you use /branch again.")
        }
    }
}

private const val NOT_INCLUDED = "What you attached isn't included. Add it again if it's needed."

/** [waitsFor]: the agent whose prompt is open: it waits, it isn't working (DEC-12). */
@Composable
fun ConnPill(conn: Conn, modifier: Modifier = Modifier, waitsFor: String? = null) {
    AnimatedVisibility(conn != Conn.Live, modifier, enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut()) {
        Row(
            Modifier.background(T.surface3, T.chip).border(1.dp, T.lineStrong, T.chip).padding(horizontal = 14.dp, vertical = 7.dp).testTag("connPill"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (conn) {
                is Conn.CaughtUp -> {
                    StrokeIcon(Ico.check, T.ok, 14.dp)
                    Text(if (conn.steps == 0) "Back online" else "Back online · caught up ${conn.steps} ${if (conn.steps == 1) "step" else "steps"}", color = T.text, fontFamily = Inter, fontSize = 13.sp)
                }
                else -> {
                    Spinner(T.text, 13.dp)
                    Text(if (waitsFor != null) "Reconnecting… $waitsFor was waiting for your answer" else "Reconnecting… the agent is still working", color = T.text, fontFamily = Inter, fontSize = 13.sp)
                }
            }
        }
    }
}

/** §7.3: the refresh failed and the messages shown came from the phone. */
@Composable
internal fun SavedPill(retrying: Boolean, modifier: Modifier, onRetry: () -> Unit) {
    Row(
        modifier.padding(horizontal = 12.dp).background(T.surface3, T.pill).border(1.dp, T.lineStrong, T.pill).padding(start = 14.dp, end = 4.dp).testTag("savedPill"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Showing saved messages.", color = T.text, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (retrying) Box(Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) { Spinner(T.text, 13.dp) }
        else Text("Retry", color = T.gold, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(T.chip).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onRetry).padding(horizontal = 10.dp, vertical = 13.dp).testTag("savedRetry"))
    }
}

/** What can cover a chat, one at a time. */
internal sealed interface ChatOverlay {
    data object Picker : ChatOverlay
    data object Menu : ChatOverlay
    data object Attach : ChatOverlay
    /** 0.0.10: the pages of a PDF above the box. */
    data class PdfPages(val key: String) : ChatOverlay
    /** KEEP-6: "Add from Saved", from the "+" sheet. */
    data object FromSaved : ChatOverlay
    /** #110: with Find's [words]; [from]: back to the list of matches when closed. */
    data class Whole(val words: String = "", val from: ChatOverlay? = null) : ChatOverlay
    data object Related : ChatOverlay
    data object Rename : ChatOverlay
    data object Delete : ChatOverlay
    /** #117 Bird's-eye view, and READ-7: Find's list of matches. */
    data object Outline : ChatOverlay
    /** #118: "Save this question"; and a saved question's form (by id; [here]: from "Add from Saved", for this box). */
    data class Reusable(val text: String, val attached: Boolean) : ChatOverlay
    data class PlaybookOpen(val id: String, val here: Boolean = false) : ChatOverlay
    /** Edit and ask again over words already in the box: asks first. */
    data class EditAsk(val text: String, val images: Int, val request: Boolean = false) : ChatOverlay
    data class FullStep(val step: app.talaria.run.LogItem.Tool, val from: ChatOverlay? = null) : ChatOverlay // READ-14: from the matches, or the steps: back to them when closed
    /** READ-2: a finished task's steps; [failedOnly]: only the ones that failed. */
    data class Steps(val ask: StepsAsk, val failedOnly: Boolean) : ChatOverlay
    data class Results(val ask: ResultsAsk) : ChatOverlay
    /** #222: the chat's helpers ([step]: only that step's), and one's steps ([from]: back to the list when closed). */
    data class Helpers(val step: String? = null) : ChatOverlay
    data class HelperSteps(val helper: app.talaria.helpers.Helper, val from: ChatOverlay?) : ChatOverlay
    data class Details(val details: app.talaria.chat.ReplyDetails) : ChatOverlay
    /** KEEP-3: what is put to another agent, from the picker or a reply's More. Nothing goes into any box from here but by its button. */
    data class Opinion(val ask: OpinionAsk) : ChatOverlay
    /** #109: a reply's Recorded changes, and one file of them (back to the list when closed). */
    data class Changes(val changes: List<app.talaria.history.FileChange>) : ChatOverlay
    data class Change(val change: app.talaria.history.FileChange, val from: List<app.talaria.history.FileChange>) : ChatOverlay
}

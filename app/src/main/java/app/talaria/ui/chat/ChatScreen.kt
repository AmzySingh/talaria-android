package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.Tailscale
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ModelCatalog
import app.talaria.data.chatKey
import app.talaria.helpers.LateReports
import app.talaria.markdown.LocalFindWords
import app.talaria.markdown.LocalOpenTable
import app.talaria.markdown.rememberOpenTable
import app.talaria.run.Conn
import app.talaria.run.RunError
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.ChatActions
import app.talaria.ui.FromSavedView
import app.talaria.ui.SavedTicks
import app.talaria.ui.Screen
import app.talaria.ui.agents.Reach
import app.talaria.ui.agents.ReachFix
import app.talaria.ui.agents.ReachStrip
import app.talaria.ui.agents.ShowsReach
import app.talaria.ui.agents.WhenBack
import app.talaria.ui.agents.reachLine
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.LocalAsk
import app.talaria.ui.common.LocalCovered
import app.talaria.ui.common.LocalCovering
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.LocalWaiting
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.TasksBar
import app.talaria.ui.common.Waiting
import app.talaria.ui.common.needsYou
import app.talaria.ui.common.reduceMotion
import app.talaria.ui.common.toastFloor
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatRow
import app.talaria.ui.rememberArchiver
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    graph: AppGraph,
    model: ChatModel,
    onBack: () -> Unit,
    onNewChat: (agentId: String, prefill: String?) -> Unit,
    onEditAgent: (String) -> Unit,
    onOpenSession: (agentId: String, session: SessionDto) -> Unit,
    screen: Screen.Chat? = null,
    list: ChatListModel? = null,
    onOpenRecent: (ChatRow) -> Unit = {},
    /** #57: beside the list, which shows the chats to pick up and what needs you: not repeated here. */
    besideList: Boolean = false,
    /** #57: something of the list's beside it is over this chat too (a waiting send is taken back). */
    coveredBeside: Boolean = false,
    /** The bar of tasks was tapped: all of them, in a sheet. */
    onTasks: () -> Unit = {},
    /** This chat was opened from that sheet over another one: "Return to “its title”", and the way back. */
    returnTo: String? = null,
    onReturn: () -> Unit = {},
    /** #110: beside the list on a tablet, the list can be hidden for room; null on a phone. */
    onToggleList: (() -> Unit)? = null,
    listHidden: Boolean = false,
    /** #118: an independent chat inside a local project goes back to that project list. */
    backLabel: String = "Back to chats",
    /** A second opinion, or the question put to another agent: a new chat over this one, which is the way back. */
    onAskOther: (agentId: String, prefill: String?) -> Unit = onNewChat,
    /** In a project: its other chat, where what is put to that chat's agent goes unless a new chat is chosen. */
    beside: ProjectBeside? = null,
    /** The keyboard leaves little height ([rememberLowRoom]). */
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
    val myStates = mine.map { t -> key(t.localId) { t.state.collectAsState().value } }
    val myStateOf = mine.zip(myStates).associate { (t, s) -> t.localId to s }
    val toaster = LocalToaster.current
    val actions = remember { ChatActions(graph, toaster) }
    val scope = rememberCoroutineScope()
    val agent = agents.firstOrNull { it.id == model.agentId }
    val marks = remember(agents) { Signatures.of(agents) }
    val mark = agent?.let { marks[it.id] }
    // What covers the chat: one at a time, named, so a typo can't compile and "something is over the box" is one test.
    val over = remember { mutableStateOf<ChatOverlay?>(null) }
    var overlay by over
    // #118: the playbooks on this phone (null until read), and a launcher shortcut's, opened once on its new chat.
    val playbooksOrNull by graph.store.playbooks.collectAsState(initial = null)
    val lockOn = graph.store.settings.collectAsState(initial = null).value?.appLock == true
    LaunchedEffect(screen) { screen?.takeIf { it.playbook != null && !it.playbookOffered }?.let { it.playbookOffered = true; overlay = ChatOverlay.PlaybookOpen(it.playbook!!) } }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // Closing a sheet must not bring the keyboard back by itself.
    LaunchedEffect(overlay) { if (overlay != null) focusManager.clearFocus() }
    val returned by graph.returns.collectAsState(); val hidden = LocalLocked.current
    LooksAgain(graph, model, returned, hidden)
    val focus = remember { FocusRequester() }
    val archiver = rememberArchiver(graph)
    /** The owner's Stop, wherever it was tapped or typed: it says so when the task goes on, also once this screen was left. */
    fun stopTask(t: RunTracker) { val name = agent?.name ?: "the agent"; graph.scope.launch { if (t.stop() == RunTracker.Result.Failed) toaster.show("Couldn't reach $name. Try again.") } }

    val here = remember { mutableStateOf(true) } // stopping can take a while: don't go back from another screen
    // The model is closed when its screen leaves the stack (Navigator). Covered by another screen, a send waiting for
    // undo is taken back here: Undo can't be seen from there (#57).
    DisposableEffect(Unit) { onDispose { here.value = false; model.undoSend() } }

    val live = model.liveRuns(allTrackers) { t -> myStateOf[t.localId] ?: t.state.value }
    LeavesTheApp(graph, model, live)
    val activeTracker = model.activeRun(allTrackers)
    val active = activeTracker?.let { t -> myStates.firstOrNull { it.localId == t.localId } }
    val plan = model.plan() // what Send does now, for the choices, the clock on it and the tap itself
    val saved = remember(model.history, live.map { it.second.localId to it.second.synced }, model.kept, model.savedRead, model.hiddenRows, model.added.rows) { model.shownTurns(live) }
    // #222: the helpers this chat sent off, looked at while it is on screen; and a report of theirs that Hermes never put in the chat, as if it had.
    val sent = rememberHelpers(graph, model, live.map { it.second }, quick = overlay is ChatOverlay.HelperSteps)
    val helpers = sent.seen; val whole = !model.hasOlder && model.history.isNotEmpty()
    val reported = remember(model) { HashSet<String>() } // the steps whose fetched report is on screen
    val turns = remember(saved, sent, whole) {
        LateReports.into(saved, sent.open, helpers, whole, reported) { id -> model.sessionId?.let { graph.helpers.lastRow(model.agentId, it, id) } }
            .also { all -> reported.clear(); all.filter(LateReports::own).mapTo(reported, LateReports::step) }
    }
    ReadReports(graph, model, sent.ended, turns)
    val cards = LocalAnswerCards.current
    val conn = active?.conn ?: Conn.Live
    val modelOptions by graph.models.options.collectAsState()
    val back = remember(model, toaster, focus, over, agent, onNewChat, onEditAgent) { BackInTheBox(model, toaster, focus, over, agent, onNewChat, onEditAgent) }
    /** This chat's questions with their replies, as shown: what can be put to another agent. */
    val asked = remember(model, turns, cards) { derivedStateOf { turns.map { Opinions.of(it, model.meta[it.key], cards) } } }
    /** A finished task's reply is read once, not at each word of the next one's. */
    val read = remember(model, cards) { HashMap<String, Pair<RunUi, Asked>>() }
    fun asks(): List<Asked> = asked.value + live.map { (_, s) -> read[s.localId]?.takeIf { it.first === s }?.second ?: Opinions.of(s, cards).also { read[s.localId] = s to it } }

    val editAgain: ((String, Int) -> Unit)? = if (activeTracker != null || model.answering != null) null else back::again

    val listState = rememberLazyListState()
    // #203: how this chat's agent is, on the new-chat screen and above the box. Never checked so far: it is, once.
    val reach = reachLine(agent, health[model.agentId])
    var reachAsked by remember { mutableIntStateOf(0) }
    val fixReach: (ReachFix) -> Unit = { f ->
        if (f == ReachFix.OpenTailscale) Tailscale.openOr(graph.context, toaster)
        else { reachAsked++; graph.scope.launch { graph.health.refresh(listOf(model.agentId)) } }
    }
    val unchecked = agent != null && health[model.agentId] == null
    LaunchedEffect(model.agentId, unchecked) { if (unchecked) graph.health.refresh(listOf(model.agentId)) }
    WhenBack(graph, busy = model.refreshing || model.placing || live.any { (_, s) -> !s.sendFailed && s.outcome == null }, read = model::readAgain)
    // An error card, or the line about a chat that couldn't be loaded, says it already while it is on screen (a card is at its task's end).
    val offCards = live.mapNotNull { (_, s) -> "live-${s.localId}".takeIf { s.error == RunError.Unreachable } }
    val cardHeight = with(LocalDensity.current) { 48.dp.roundToPx() }
    val saidAbove by remember(offCards) { derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { (it.row in offCards && it.offset > -cardHeight) || it.row == "loadError" } } }
    val jumpImmediately = reduceMotion()
    val nearTop by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= listState.layoutInfo.totalItemsCount - 3 } == true } }
    // Keyed on rows loaded (not turns): a page inside one long turn must still trigger the next page,
    // and keep going while the oldest turn is missing its question.
    val find = remember { FindState() }
    // The words on the screen of Find and the outline. Kept when something that needs the owner closes it; leaving it lets them go.
    val seek = remember { mutableStateOf("") }
    LaunchedEffect(find.text, find.open) { seek.value = "" } // new words in the bar, or none: those kept are the older ones then
    fun openOutline() { if (seek.value.isBlank() && find.open) seek.value = find.text; overlay = ChatOverlay.Outline }
    // #57: a waiting send goes only while its Undo can be seen. Away (above), locked, Find or an answer in the box: taken back, in the box.
    val lockedNow = LocalLocked.current
    // A sheet or dialog over the box (model.covered) hides it too.
    LaunchedEffect(lockedNow, find.open, model.answering, model.covered, coveredBeside) { if (lockedNow || find.open || model.answering != null || model.covered || coveredBeside) model.undoSend() }
    // Answer cards: whose buttons can be tapped, and what was said after each. One that waits goes on only while its button is there.
    val openCard = if (!cards || find.open || coveredBeside || model.answering != null) null else model.cardOpen(live, turns)
    // Faint in the empty box, from the frame the reply ends in. A new one waits until the chat stands still: the box grows for it, and the chat goes where the finger goes.
    val suggests by graph.suggestNext.collectAsState()
    val suggested = remember(model) { arrayOfNulls<String>(1) }
    val suggestion = (if (!suggests || find.open) null else model.suggestion(live, turns))?.takeIf { it == suggested[0] || !listState.isScrollInProgress }.also { suggested[0] = it }
    val cardWait = model.cardWait
    LaunchedEffect(openCard, cardWait) { if (cardWait != null && cardWait.reply != openCard) model.cardGone() }
    val next = if (cards) remember(turns, live.map { it.second.localId to it.second.userText }) { saidNext(turns, live.map { it.second }) { model.added.saidIn(it).firstOrNull()?.first } } else emptyMap()
    val undoSight = remember(model) { UndoSight() }
    /** At its full size from its first frame, at rest until its buttons may work; only a card something came after is an old one. */
    fun cardAt(key: String, newest: Boolean) = if (!cards) NoCard else if (!newest) CardState(chosen = next[key]) else if (openCard == null) CardState(rests = true) else CardState(live = cardWait == null, waits = cardWait?.words, sight = undoSight)
    val seeking by remember { derivedStateOf { overlay == ChatOverlay.Outline && seek.value.isNotBlank() } }
    LaunchedEffect(nearTop, model.history.size, model.hasOlder, model.loadingOlder, find.open, seeking) {
        if (find.open || seeking) return@LaunchedEffect // then older messages are loaded only when asked for
        val oldestHasQuestion = turns.firstOrNull { !LateReports.own(it) }?.let { it.userText != null && !it.added || it.machine } == true // words added to a task aren't its question
        if (model.hasOlder && !model.loadingOlder && !model.olderFailed && turns.isNotEmpty() && (nearTop || !oldestHasQuestion)) model.loadOlder()
    }
    // Scroll by itself only after the owner's own send, or while already at the bottom (§5.3).
    val newest = live.lastOrNull()?.second?.localId ?: turns.lastOrNull()?.key
    val atBottom = rememberAtBottom(listState)
    val held = KeepPlace(listState, atBottom)
    val under = rememberUnderChat(listState) // #193
    LaunchedEffect(newest) { if (atBottom.value && !model.landing) listState.scrollToItem(0) } // while it lands, LandOnReply alone moves it
    LaunchedEffect(model.sends) { if (model.sends > model.sendsShown) { model.sendsShown = model.sends; model.readerMoved(); held.letGo(); atBottom.value = true; under.out = 0f; listState.animateScrollToItem(0) } }
    held.landing = { model.landing }
    held.lookedAt = { graph.looking.containsKey(model) }
    held.moves = { model.moves }
    held.forgets = { task -> model.tookOver.values.remove(task) }
    val place = remember(model, listState, atBottom, held, under) { ReadingPlace(model, listState, atBottom, held, under, scope) }
    val inFront by graph.foreground.collectAsState(); val elsewhere by graph.elsewhere.collectAsState(initial = false)
    IsLookedAt(graph, model, inFront, hidden, elsewhere, atBottom)
    // The newest reply, for a chat opened on one not read yet. Nothing moves for one that failed, or while something is asked or at work.
    val rowMarks = remember(newest) { RowMarks() }
    val prompts = live.flatMap { it.second.prompts }.map { it.id to it.generation }
    val last = live.lastOrNull()?.second
    val lastTurn = turns.lastOrNull().takeIf { last == null }
    val newReply = last?.let { "live-${it.localId}" to it.finalText } ?: lastTurn?.let { "turn-${it.key}" to it.answer }
    LandOnReply(model, listState, atBottom, newReply?.takeIf { model.landing }?.let { (key, text) -> NewReply(key, text, outlineRow(key, model, live, turns, find.open) ?: 0) },
        asBefore = find.open || prompts.isNotEmpty() || live.any { (_, s) -> s.outcome == null || s.error != null } || lastTurn?.let { it.notice.isNotBlank() || model.meta[it.key]?.error != null } == true, rowMarks, under)
    // #222: opened on the news of a report that Hermes never put in the chat: it joins only after the landing, which went to a reply. Then the chat goes to it.
    val fetched = remember(turns) { turns.lastOrNull { LateReports.own(it) && graph.openHelpers.isNews(model.agentId, LateReports.step(it)) }?.key }
    val landingNow = model.landing
    LaunchedEffect(fetched) { if (fetched != null && landingNow) outlineRow("turn-$fetched", model, live, turns, find.open)?.let { row -> model.landing = false; atBottom.value = row == 0; under.out = 0f; listState.scrollToItem(row) } }
    // #117: the approval pulled up into the decision desk, while it still waits; answered, expired or replaced, the chat is back.
    val onDesk = deskPrompt(model, active) != null
    LaunchedEffect(onDesk) { if (!onDesk) model.desk = null }
    // #193: the next chat to read, under this one once nothing runs or waits here.
    val (touching, touched) = rememberTouched(listState)
    val fingerOnIt by remember { derivedStateOf { touched() && under.out > 0f } }
    val nextChat = if (onNext == null || list == null) null else rememberNextChat(graph, list, agents, otherStates, model.sessionId?.let { chatKey(model.agentId, it) },
        here = !find.open && !onDesk && model.restsHere(live), ended = model.endHere, held = fingerOnIt)
    val newestBefore = remember(model) { arrayOf(newest) }
    LaunchedEffect(newest) { // Something new here, and what was offered went with it: it doesn't leave its room open. A finished task that joins the history is no news.
        val same = newestBefore[0] == newest || newest != null && model.tookOver[newest.removePrefix("turn-")] == newestBefore[0]; newestBefore[0] = newest
        if (!same && nextChat == null && atBottom.value && !model.landing) under.out = 0f
    }
    DisposableEffect(model) { onDispose { model.desk = null } } // left the chat: it opens as a card again
    // A table explored full screen from the conversation covers it as a sheet does.
    var tables by remember { mutableIntStateOf(0) }
    val covering = remember { { open: Boolean -> tables += if (open) 1 else -1 } }
    val openTable = rememberOpenTable()
    val openPictures = rememberOpenPictures(graph.sent)
    var boardsOpen by remember { mutableStateOf(false) }
    val saves = rememberSavesReplies(graph, toaster, over, here)
    val helperActs = helperActions(graph, model, sent, agent?.name, canAsk = model.answering == null && model.holding == null && !find.open, focus, toaster, scope, over)
    // What is ticked in "Add from Saved", kept while one of its questions is open over it.
    val ticks = remember { mutableStateOf(SavedTicks(graph.savedTab)) }
    val coveredNow = overlay != null || saves.pinning != null || boardsOpen || onDesk || tables > 0 // read here, so a change draws the screen again
    SideEffect { model.covered = coveredNow }
    // #117 the writing desk, for what the box writes now (a question that closes closes it); a send waiting closes it.
    var writing by rememberSaveable(model.answering?.id, model.answering?.generation) { mutableStateOf(Writing.Closed) }
    val desk = if (model.holding != null || find.open || onDesk) Writing.Closed else writing
    // #117 Bird's-eye view: over the whole chat, which stays as it is underneath (so it is where it was when the outline goes).
    val outlineOpen = overlay == ChatOverlay.Outline && !onDesk
    val matches = remember(cards) { FindMatches(cards) }; val overMatches = remember(matches) { matches.beside() }
    // #222: the list of the helpers, or the steps of one, over the whole chat as well.
    val helpersOpen = !onDesk && (overlay is ChatOverlay.Helpers || overlay is ChatOverlay.HelperSteps)
    // #118: Save this question and a saved question's form cover the whole chat too.
    val playbookOpen = overlay is ChatOverlay.Reusable || overlay is ChatOverlay.PlaybookOpen || overlay == ChatOverlay.FromSaved
    // An approval or a question that comes (or takes another's place) while it is open comes first: the outline goes, the card shows.
    // One already waiting when it was opened doesn't keep it shut.
    val promptsBefore = remember { arrayOf(prompts.toSet()) }
    // With the keyboard up its fingers are still typing as the card takes the keys' place.
    val typed = remember { AfterTyping() }
    @OptIn(ExperimentalLayoutApi::class)
    val keyboardUp by rememberUpdatedState(WindowInsets.isImeVisible)
    val ime = WindowInsets.ime; val density = LocalDensity.current
    val typing = { keyboardUp || ime.getBottom(density) > 0 }
    LaunchedEffect(typed) { typed.watch(typing) }
    LaunchedEffect(prompts) { val came = prompts.any { it !in promptsBefore[0] }; promptsBefore[0] = prompts.toSet(); if (came && (overlay == ChatOverlay.Outline || overlay is ChatOverlay.Helpers || overlay is ChatOverlay.HelperSteps)) { if (overlay == ChatOverlay.Outline && typing()) typed.begin(); overlay = null } }

    // What comes while a sheet covers the chat is said at the top of that sheet; what was waiting when it opened isn't.
    val waitingOver = remember { Waiting().apply { onSee = { overlay = null } } }
    val atCover = remember(coveredNow) { prompts.toSet() }
    SideEffect { waitingOver.line = coveredNow && prompts.any { it !in atCover } }

    // Typed in where the keyboard leaves no height for a chat over the box: the chat stands beside it. As before with anything that needs the width.
    val mayStandBeside = overlay == null && !find.open && prompts.isEmpty() && model.answering == null && !onDesk && desk != Writing.Full
    SideEffect { model.mayStandBeside = mayStandBeside }
    val sideBySide = lowRoom && model.ownWords.typedIn && mayStandBeside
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
                @OptIn(ExperimentalLayoutApi::class)
                val bare = full || (sideBySide || WindowInsets.isImeVisible) && LocalConfiguration.current.screenHeightDp < 480 && !find.open && !outlineOpen
                // ---- top bar ----
                if (!bare) ChatTopBar(model, agent, mark, modelOptions[model.agentId], backLabel, onBack, onToggleList, listHidden, onPicker = { overlay = ChatOverlay.Picker },
                    canFind = turns.isNotEmpty() || live.isNotEmpty(), onFind = ::openOutline, onMenu = { overlay = ChatOverlay.Menu })
                if (returnTo != null && !bare) ReturnToChat(returnTo, onReturn)
                val thisChat = model.sessionId?.let { chatKey(model.agentId, it) }
                // One that waits for the owner is always said: no notice comes while the app is open.
                if (!besideList && !full && (!bare || needsYou(otherStates, thisChat) != null)) TasksBar(otherStates, thisChat, "needsYou", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), onTasks)
                // The "new steps" lines of tasks no longer shown as working: the first rows of the list, before the live turns.
                val doneNewSince = newStepsLines(model, live)
                if (find.open) FindBar(find, matches.spots(live.map { it.second }, turns, find.text, above = doneNewSince.size), listState, model, countMessages(live.map { it.second }, turns),
                    onSummarised = { overlay = ChatOverlay.Whole(find.text) }, onPlaced = { under.out = 0f; atBottom.value = !listState.canScrollBackward })

                // ---- conversation ----
                Column(Modifier.piece(if (full) ChatPiece.Away else ChatPiece.Chat).fillMaxWidth().onFocusChanged { inChat[0] = it.hasFocus }.then(if (full) Modifier.outOfReach() else if (sideBySide) Modifier.semantics { isTraversalGroup = true } else Modifier)) {
                Box(Modifier.weight(1f).fillMaxWidth().pinch(onIn = { if (overlay == null) openOutline() })) {
                    if (model.isNew && live.isEmpty()) { if (!full) {
                        ShowsReach(graph, agents.map { it.id }) // the line, and the agent buttons
                        EmptyState(agent?.name ?: "Your agent", reach, fixReach, mark, agent?.let { T.agent(it.color) } ?: T.grey, agent?.takeIf { !besideList }?.let { a -> list?.recent(a, 1)?.firstOrNull() }, otherStates, onOpenRecent,
                            playbooks = playbooksOrNull.orEmpty().filter { it.agentId == model.agentId }, onPlaybook = { overlay = ChatOverlay.PlaybookOpen(it.id) }) }
                    } else {
                        // #55: selected words of a reply can be asked about (not while the box answers a question)
                        val waiting = model.holding != null // #57: the box can't change while a send waits
                        val ask: ((String) -> Unit)? = remember(model, model.answering, find.open, waiting) {
                            if (model.answering == null && !find.open && !waiting) { q -> model.askAbout(q); runCatching { focus.requestFocus() } } else null // Find hides the box
                        }
                        CompositionLocalProvider(LocalAway provides full, LocalFindWords provides (if (find.open) find.text else ""), LocalAsk provides ask, LocalCovering provides covering, LocalWaiting provides waitingOver, LocalClockFace provides rememberClockFace(), LocalHelperActions provides helperActs, LocalOpenTable provides openTable, LocalOpenPictures provides openPictures) { // #56: matches marked
                        FullScreenPictures(openPictures)
                        ChatTable(openTable, model, live.map { it.second }, turns) { toaster.copied() }
                        val offersNext: (@Composable () -> Unit)? = nextChat?.let { n -> { NextToRead(n, marks[n.row.agent.id], Modifier.padding(chatEdge().let { if (stood[1]) PaddingValues(start = it, end = 0.dp, bottom = 8.dp) else PaddingValues(start = it, end = it, bottom = 24.dp) })) { onNext?.invoke(n.row) } } }
                        ChatWithNext(under, listState, seen = !LocalCovered.current && (turns.isNotEmpty() || live.isNotEmpty()), fits = { !model.landing || listState.layoutInfo.let { i -> i.visibleItemsInfo.firstOrNull { it.index == 0 }.let { r -> r != null && r.size + under.coming + i.beforeContentPadding + i.afterContentPadding <= i.viewportSize.height } } }, next = offersNext, modifier = touching) {
                            Conversation(graph, model, agent, live, turns, place, rowMarks,
                                ConversationActs(over, back, editAgain, saves, ::stopTask, ::cardAt, ::asks, asked, askOther = askWords(agents.filter { it.id != model.agentId })), // READ-6
                                newest, doneNewSince, allTrackers, myStates, modelOptions[model.agentId], find.open, away = full, beside = stood[1])
                        }
                        }
                    }
                    val away by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 400 } }
                    // The steps line under the task says it better than "Back online · caught up".
                    val noticeConn = if (conn is Conn.CaughtUp && model.away.lookedSteps.keys.any { model.away.newSince(it, allTrackers) > 0 }) Conn.Live else conn
                    if (!full) LatestNavigation(away && cardWait == null, active, // it would lie on a waiting card's Undo
                        prompts.isNotEmpty() || model.answering != null, find.open, noticeConn,
                        model.showingSaved, model.refreshing, model::refreshLatest, agentName = agent?.name ?: "The agent", onOutline = if (away && live.map { it.second }.let { l -> remember(turns, l) { Outline.worthIt(turns, l) } }) (::openOutline) else null,
                        onJump = { place.toLatest(immediately = jumpImmediately) })
                }
                // #203: in the conversation's own room, so it can't push the cards, the box or Send off the screen.
                if (agent != null && health[model.agentId]?.reach == Reach.Unreachable && !(model.isNew && live.isEmpty()) && !find.open && (full || !bare)) { // out of sight it keeps its room: without it the list is higher there
                    if (!full) ShowsReach(graph, listOf(model.agentId)) // here, or in what says it above
                    if (!saidAbove) ReachStrip(reach, fixReach)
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
            // ---- the "/" menu ---- not over the open desk (#117)
            fun slashOpen() = slashWord(model.draft) != null && overlay == null && model.answering == null && !onDesk && desk == Writing.Closed
            // What surely can't work now isn't listed; while a task the phone knew of may still be read back, it may.
            val ready = graph.runs.restored.isCompleted
            val hidden = if (!slashOpen()) emptyMap() else buildMap {
                if (ready && activeTracker == null && model.sessionId?.let { graph.runs.running(model.agentId, it) } == null) put("/stop", "Nothing is running")
                if (model.sessionId == null) { put("/title", "Send a message first"); put("/branch", "Send a message first") }
                if ((ready || model.isNew) && model.nothingToRetry()) put("/retry", "Nothing to send again")
            }
            fun slashNow() = if (slashOpen()) slashList(model.draft, skills[model.agentId].orEmpty(), hidden) else null
            val slashRows = remember(model) { RowsStand() }
            val slashKeys = remember(model) { SlashKeys() }
            val pick: (SlashItem, Boolean) -> Unit = { item, byKey ->
                if (item.kind == "Skill") model.draft = item.cmd + " "
                else if (byKey && item.cmd == "/retry") model.draft = item.cmd // it would send at once, on what may be a half-typed word
                else { model.draft = ""; runCommand(item.cmd) }
            }
            SlashOverBox(model.draft, ::slashNow, slashKeys, slashRows, Modifier.piece(ChatPiece.Slash).then(if (sideBySide) Modifier.semantics { isTraversalGroup = true; traversalIndex = 1f } else Modifier), pick)
            Box(Modifier.piece(ChatPiece.Floor).toastFloor())
            CompositionLocalProvider(LocalCovering provides covering, LocalWaiting provides waitingOver) {
            AboveComposer(model, activeTracker, active, agent?.name ?: "The agent", focus, plan, Modifier.piece(ChatPiece.Above), closeFind = find::close, writing = desk, coveredBeside = coveredBeside, settled = live.isEmpty(), boxHidden = find.open, typed = typed,
                signature = { Signature(mark, agent?.let { T.agent(it.color) } ?: T.grey, 12.dp) }) { runCatching { graph.client(model.agentId)?.health()?.version }.getOrNull() }
            }

            val unsent = model.isNew && live.isEmpty()
            if (unsent && agents.size > 1) Box(Modifier.piece(ChatPiece.Strip)) { AgentChoice(agents, health, model.agentId) { model.pickAgent(it) } }
            // Nearly spent, it says so before anything is sent (a hint, never a block)
            if (!find.open && !onDesk) ModelCatalog.allowanceLine(modelOptions[model.agentId], model.choice.model, model.choice.provider)?.let { line ->
                Text(line, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.piece(ChatPiece.Strip).padding(start = 24.dp, end = 24.dp, top = 4.dp).testTag("allowanceLine"))
            }

            // #222: over the box, not in the chat's own room: it is there however far up the reader is. Not where the keyboard leaves no room for it (#191).
            @OptIn(ExperimentalLayoutApi::class)
            val noRoom = (sideBySide || WindowInsets.isImeVisible) && LocalConfiguration.current.screenHeightDp < 480 && !outlineOpen
            if (!find.open && !onDesk && desk != Writing.Full && !noRoom) Box(Modifier.piece(ChatPiece.Strip)) { HelpersBar(helpers) { keyboard?.hide(); overlay = ChatOverlay.Helpers() } }

            // ---- composer ----
            // A new chat opens ready to type: once, and never behind the lock screen.
            val locked = LocalLocked.current
            LaunchedEffect(Unit) {
                if (!unsent || screen == null || screen.typingOffered) return@LaunchedEffect
                screen.typingOffered = true
                if (locked || screen.playbook != null) return@LaunchedEffect // #118: a shortcut's form opens first, without the keyboard
                withFrameNanos { }
                runCatching { focus.requestFocus() }
                keyboard?.show()
            }
            val voice = rememberVoiceTyping(onText = { target, text -> spoken(graph, model, target, text) }, onMissing = { toaster.show("No voice typing app. Try your keyboard's mic.") })
            if (!find.open && !onDesk && model.answering == null && (model.files.isNotEmpty() || model.attaching > 0)) Box(Modifier.piece(ChatPiece.Strip)) { AttachBar(model, busy = active != null && active.error !is RunError.Compressing) { keyboard?.hide(); overlay = ChatOverlay.PdfPages(it) } }
            val sharing = graph.shared.collectAsState().value != null // the root's own sheet, over the chat: only the box's light is told, nothing waits or is taken back for it
            if (!find.open && !onDesk) Composer(
                model = model, agentName = agent?.name ?: "your agent", busy = active != null && active.phase.active && !active.lost && active.error !is RunError.Compressing,
                stopping = active?.stopping == true, focus = focus,
                onStop = { activeTracker?.let(::stopTask) },
                onAttach = { overlay = ChatOverlay.Attach },
                onMic = voice,
                onCommand = runCommand,
                writing = desk, onWriting = { writing = it },
                // #117: at full the cards are out of sight; a prompt other than the one being answered is said in the desk
                waiting = active?.prompts.orEmpty().any { p -> model.answering?.let { it.id == p.id && it.generation == p.generation } != true },
                taskId = activeTracker?.localId, plan = plan,
                working = atWork(active), sight = !coveredBeside && !sharing,
                suggestion = suggestion, staysPut = Modifier.piece(ChatPiece.Box).then(if (sideBySide) Modifier.semantics { isTraversalGroup = true; traversalIndex = 2f } else Modifier).keepsPlaceAbove(listState, atBottom, held, suggestion, closed = desk == Writing.Closed && !sideBySide),
                menuKeys = slashKeys::take,
            )
        }
        if (outlineOpen) OutlineOverChat(model, live, turns, place, find, seek, overMatches, over)
        if (helpersOpen) HelpersOverChat(graph, model, agent, mark, helpers, over)
        (overlay as? ChatOverlay.Reusable)?.let { MakeReusableOverChat(graph, model, agent?.name ?: "the agent", it, over) }
        (overlay as? ChatOverlay.PlaybookOpen)?.let { PlaybookOverChat(graph, model, agents, agent, playbooksOrNull, it, ticks.value, lockOn, editAgain, over) }
        if (overlay == ChatOverlay.FromSaved) CompositionLocalProvider(LocalWaiting provides waitingOver) {
            FromSavedView(graph, model, ticks.value, onQuestion = { overlay = ChatOverlay.PlaybookOpen(it.id, here = true) }, onClose = { overlay = null })
        }
        Announcer(agent?.name ?: "The agent", mine, myStates, otherStates.filter { it.localId !in myStateOf }, quiet = desk == Writing.Full || waitingOver.sheets > 0, locked = lockedNow,
            off = health[model.agentId].let { if (it == null || it.rechecking) null else if (it.reach == Reach.Unreachable) reach.words else "" }, offAsked = reachAsked, added = model.added.states())
    }

    CompositionLocalProvider(LocalWaiting provides waitingOver) { // every sheet from here on
    saves.pinning?.let { (of, pin) -> PinDetailsSheet(graph.pins, of, pin) { saves.pinning = null } }
    if (boardsOpen) PinboardsSheet(graph.pins, model.agentId, onDismiss = { boardsOpen = false },
        onSource = { sid -> boardsOpen = false; if (sid != model.sessionId) onOpenSession(model.agentId, SessionDto(sid)) },
        onFollowUp = { text -> boardsOpen = false; onNewChat(model.agentId, text) })

    when (overlay) {
        is ChatOverlay.Whole -> { // #56
            val o = overlay as? ChatOverlay.Whole; val c = graph.client(model.agentId); val sid = model.sessionId
            if (c != null && sid != null) WholeChatSheet(c, sid, agent?.name ?: "The agent", find = o?.words.orEmpty()) { overlay = o?.from.takeIf { !waitingOver.line } /* not over what came for the owner meanwhile */ } else LaunchedEffect(Unit) { overlay = null }
        }
        ChatOverlay.Picker -> PickerSheet(graph, model, agents, health, onDismiss = { overlay = null }, onAskOther = { other ->
            // Seen and cleaned first. With no question to ask yet there is nothing to see: a new chat with that agent.
            val ask = Opinions.last(asks())
            overlay = if (ask == null || ask.question.isBlank() && ask.reply == null) null else ChatOverlay.Opinion(ask.copy(to = other))
            if (overlay == null) { onAskOther(other, null); if (ask?.hadFiles == true) toaster.explain(NOT_INCLUDED) }
        })
        ChatOverlay.Attach -> AttachSheet(onDismiss = { overlay = null }, onPhotos = { overlay = null; pickers.photos() }, onCamera = { overlay = null; pickers.camera() }, onFiles = { overlay = null; pickers.files() },
            onSaved = { ticks.value = SavedTicks(graph.savedTab); overlay = ChatOverlay.FromSaved })
        is ChatOverlay.PdfPages -> (overlay as? ChatOverlay.PdfPages)?.let { PagesSheet(model, it.key) { overlay = null } }
        else -> {} // below
    }
    (overlay as? ChatOverlay.EditAsk)?.let { (text, images, request) ->
        if (editAgain == null) { overlay = null; return@let }
        ConfirmDialog("Add it to the box?", "There is text in the box that isn't sent. The ${if (request) "request" else "earlier message"} goes below it. Nothing is sent.", "Add it",
            onConfirm = { overlay = null; back.edit(text, images) }, onDismiss = { overlay = null })
    }
    ReplySheets(graph, model, agents, agent, live, turns, beside, over, onAskOther)
    ChatMenu(graph, model, agent, list, live, turns, actions, archiver, over, here, onSaved = { boardsOpen = true }, onBack, onOpenSession)
    }
}

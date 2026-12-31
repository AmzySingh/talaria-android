package app.talaria.ui.list

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.composed
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.data.chatKey
import app.talaria.ui.ChatActions
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.Ico
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.SheetItem
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.TextInputDialog
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.customActions
import app.talaria.data.AgentConfig
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.toastFloor
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.lifecycle.compose.LifecycleStartEffect
import app.talaria.ui.chat.ClockFace
import app.talaria.ui.chat.rememberClockFace
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatListScreen(
    graph: AppGraph,
    model: ChatListModel,
    onOpen: (ChatRow) -> Unit,
    /** 0.0.12: a chat not started in Talaria, to read; [go]: and on to its copy ("Continue in Talaria"), as by that button there. */
    onOpenOther: (row: ChatRow, go: Boolean) -> Unit = { _, _ -> },
    onNewChat: () -> Unit,
    /** #117: a new chat with this agent, chosen by sliding up from New chat. */
    onNewChatWith: (agentId: String) -> Unit = {},
    /** The menu's Agents; [onAppSettings]: its App settings. */
    onSettings: () -> Unit,
    onAppSettings: () -> Unit = {},
    onJobs: (String) -> Unit = {},
    /** #151: one-tap Scheduled entry from Chats (opens All agents when 2+ agents exist). */
    onScheduled: () -> Unit = {},
    /** #57, side by side: a chat archived, deleted or marked unread here (the chat beside it closes if it's that one). */
    /** [removed]: archived or deleted, not only marked unread. */
    onGone: (row: ChatRow, removed: Boolean) -> Unit = { _, _ -> },
    /** #57, side by side: a sheet or dialog of the list's is open (over the chat beside it too). */
    onCovering: (Boolean) -> Unit = {},
    /** #57, side by side: the chat open beside the list ("needs you" isn't repeated for it). */
    openKey: String? = null,
    /** 1.10.0: the bar of tasks was tapped. */
    onTasks: () -> Unit = {},
    /** #118: opens local projects linking two independent chats. */
    onProjects: () -> Unit = {},
    /** 1.11.1 (#118): the Pocket inbox, called Saved. */
    onCollected: () -> Unit = {},
    /** #159: chats not started in Talaria: what scheduled jobs did ([jobs]), or those of other apps. */
    onOtherChats: (jobs: Boolean) -> Unit = {},
    /** An agent that rejected its key: to where it can be put right. */
    onEditAgent: (String) -> Unit = {},
    /** Kept by the app, not the screen: back from a chat, the list is where it was. */
    listState: LazyListState = rememberLazyListState(),
) {
    val agents by graph.agents.collectAsState()
    val health by graph.health.status.collectAsState()
    val runs by graph.runs.quietStates.collectAsState()
    // #193: a task that ended just now is on the list as such before storage has it, so its row takes one step, not two.
    val news by graph.news.collectAsState()
    val justEnded by graph.runs.justEnded.collectAsState()
    val unread = news.unread + justEnded.keys
    val endings = news.endings + justEnded
    val failedCount by graph.failedJobs.count.collectAsState(initial = 0)
    val toaster = LocalToaster.current
    val actions = remember { ChatActions(graph, toaster) }
    var statusFor by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<ChatRow?>(null) }
    var otherFor by remember { mutableStateOf<ChatRow?>(null) }
    var renameFor by remember { mutableStateOf<ChatRow?>(null) }
    var deleteFor by remember { mutableStateOf<ChatRow?>(null) }
    var busyFor by remember { mutableStateOf<ChatRow?>(null) }
    val archiver = app.talaria.ui.rememberArchiver(graph)
    val archive: (ChatRow) -> Unit = { row ->
        // The chat open beside the list closes once it is archived: not before an answer to "still running", nor if it fails.
        archiver.archive(row.agent, row.session, hide = { model.hideLocal(row, it) }, done = { model.archived(row); onGone(row, true) }, undone = { model.hideLocal(row, false); model.upsertLocal(row.agent.id, it) })
    }
    // Read here, not inside SideEffect: reads there don't recompose, and the archive question is drawn in its own scope.
    val covering = menuFor != null || otherFor != null || renameFor != null || deleteFor != null || busyFor != null || statusFor != null || archiver.asking
    androidx.compose.runtime.SideEffect { onCovering(covering) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onCovering(false); model.left() } } // gone (narrower now): covers nothing
    val askDelete: (ChatRow) -> Unit = { row -> if (graph.runs.running(row.agent.id, row.session.id) != null) busyFor = row else deleteFor = row }
    // The one row swiped open, by chat (never by position, so a reorder can't put the buttons on another chat).
    val swipe = remember { SwipeState() }

    LaunchedEffect(Unit) { model.refresh(withHealth = !model.loadedOnce || health.isEmpty()) }
    app.talaria.ui.agents.ShowsReach(graph, agents.map { it.id }) // #203
    app.talaria.ui.agents.WhenBack(graph, model.refreshing, model::readAgain)
    val returned by graph.returns.collectAsState(); var looked by remember { mutableStateOf(graph.returns.value) }; val hidden = LocalLocked.current
    LaunchedEffect(hidden) { model.askOthers(!hidden) }
    LaunchedEffect(returned, hidden) { if (!hidden && returned > looked) { looked = returned; model.refresh(withHealth = false, again = true) } }

    val liveByChat = runs.filter { it.sessionId != null && !it.synced && !it.sendFailed }.groupBy { chatKey(it.agentId, it.sessionId!!) }
    val about = { key: String -> Doing(app.talaria.run.rowTask(liveByChat[key].orEmpty()), endings[key]) }
    val rows = System.currentTimeMillis().let { now -> model.rows(agents) { about(it).now(now) != null } }
    val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
    val inView = model.filterOn(agents) // older chats are asked only of the agents looked at
    val face = rememberClockFace()
    val only = model.filterOn(agents)?.let { id -> agents.first { it.id == id } }
    val doing = { row: ChatRow -> if (row.from != null) Doing() else about(row.key) }

    // #193: no row changes places under a finger, while the list moves or a row is swiped open, nor just after.
    var fingerDown by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    var settling by remember { mutableStateOf(false) }
    val touching = fingerDown || listState.isScrollInProgress
    val moving = touching || swipe.openKey != null
    LaunchedEffect(moving, touches) { if (moving) settling = true else { delay(HOLD_MS); settling = false } }
    var touched by remember { mutableStateOf(false) } // as [settling], but for the finger alone
    LaunchedEffect(touching, touches) { if (touching) touched = true else { delay(HOLD_MS); touched = false } }
    val held = moving || settling
    val view = Triple(only?.id, model.search, agents.map { it.id })
    val placed = model.order.of(place(rows, doing, today = face.today), view, held, model.held(agents))

    // The list's rows, in order. A task with no row here (filtered away, further down, folded) is said by the bar, which gets room of its own.
    val tasks = app.talaria.ui.common.trackedTasks(runs.filter { r -> agents.any { it.id == r.agentId } }).map { chatKey(it.agentId, it.sessionId!!) }.filter { it != openKey }
    val inNow = placed.count { it.section == Section.Now }
    val folded = if (model.allNow || inNow <= NOW_ROWS) 0 else inNow - NOW_ROWS
    val shownRows = if (folded == 0) placed else placed.take(NOW_ROWS) + placed.drop(inNow)
    val unseen = steady(shownRows.mapTo(HashSet()) { it.key }.let { have -> tasks.any { it !in have } }, held, view)
    val offline = steady(model.failures().let { why -> agents.mapNotNull { a -> why[a.id]?.let { a to it } } }, held, view)
    // What the top says can make it a line taller: that waits as well.
    val failedJobs = steady(failedCount, held)
    val asked = only ?: agents.singleOrNull()
    val how = steady(asked?.let { health[it.id] }, held, asked?.id)
    val itsTasks = steady(only?.let { o -> app.talaria.ui.common.tasksWords(app.talaria.ui.common.trackedTasks(runs.filter { it.agentId == o.id })) }.orEmpty(), held, only?.id)
    val entries = buildList {
        if (unseen) add(Entry("barRoom"))
        if (offline.isNotEmpty()) add(Entry("offline"))
        shownRows.forEachIndexed { i, p ->
            if (i == 0 || shownRows[i - 1].section != p.section) add(Entry("h-${p.section.name}", header = p.section))
            add(Entry(p.key, chat = p))
            if (folded > 0 && i == NOW_ROWS - 1) add(Entry("nowMore"))
        }
    }
    val firstTask = entries.indexOfFirst { it.key in tasks }
    val past by remember(firstTask) { derivedStateOf { firstTask >= 0 && listState.firstVisibleItemIndex > firstTask } }
    // A row left swiped open can hold the list for long. What needs the owner then comes over it, with nobody's finger there: no row moves.
    val asking = runs.filter { app.talaria.run.asksOwner(it) && it.sessionId != null }.mapTo(HashSet()) { chatKey(it.agentId, it.sessionId!!) }.also { it.retainAll(tasks.toSet()) }
    val outOfSight by remember(asking) { derivedStateOf { listState.layoutInfo.let { l -> val seen = l.visibleItemsInfo.filter { it.offset >= l.viewportStartOffset && it.offset + it.size <= l.viewportEndOffset - l.afterContentPadding }.map { it.key }; asking.any { it !in seen || it == swipe.openKey } } } }
    val calls = remember(view) { Calls() }.of(swipe.openKey != null && !touching && !touched && outOfSight, held)
    androidx.compose.runtime.SideEffect {
        model.order.shown(placed, view)
        if (inNow == 0 && only == null && !model.searching) model.allNow = false
        val was = model.places; val now = entries.associate { it.key to (it.chat?.section to it.chat?.group) }
        if (was != now || was.keys.toList() != now.keys.toList()) { model.places = now; listState.keepPlace(was, now) }
    }
    val nearEnd by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= listState.layoutInfo.totalItemsCount - AHEAD } == true } }
    // Also once the first refresh ends, or another agent's page has come: the end may have been reached before. A search loads only when asked.
    val allShown = placed.size >= rows.size // held back, more of them wouldn't show either: the next page waits
    val byDate by rememberUpdatedState(shownRows.filter { it.section == Section.Today || it.section == Section.Earlier }.mapTo(HashSet()) { it.key })
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { i -> (i.key as? String)?.takeIf { it in byDate } } to (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) }
            .collect { (keys, top) -> model.look(keys, top) }
    }
    LaunchedEffect(nearEnd, rows.size, allShown, model.loadedOnce, model.searching, inView, model.loadingMore, model.end) { if (nearEnd && allShown && model.loadedOnce && !model.searching) model.loadMore(only = inView) }
    val locked = LocalLocked.current
    LaunchedEffect(model.filter, model.search, model.refreshing, locked) { swipe.close() }
    LaunchedEffect(listState) { snapshotFlow { listState.isScrollInProgress }.collect { if (it) swipe.close() } }
    LaunchedEffect(swipe.openKey, rows) { if (swipe.openKey != null && rows.none { it.key == swipe.openKey }) swipe.close() }
    BackHandler(enabled = model.searchOpen && !locked) { model.closeSearch() }
    BackHandler(enabled = swipe.openKey != null && !locked) { swipe.close() }

    var buttonRoom by remember { mutableIntStateOf(0) } // New chat and what is around it: the last chat can be scrolled clear of it
    Box(Modifier.fillMaxSize().background(T.bg).closeSwipeOnTouchOutside(swipe)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Column(Modifier.padding(top = 14.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (model.searchOpen) SearchLine(model)
                else TopLine(
                    scheduled = agents.isNotEmpty(), failedJobs = failedJobs,
                    menu = listOfNotNull(
                        MenuEntry("Projects", Ico.projects) { swipe.close(); onProjects() }.takeIf { agents.size > 1 },
                        MenuEntry("Saved", Ico.tray) { swipe.close(); onCollected() },
                        MenuEntry("Job results", Ico.clock) { swipe.close(); onOtherChats(true) },
                        MenuEntry("Other Hermes chats", Ico.opinion) { swipe.close(); onOtherChats(false) },
                        MenuEntry("Agents", Ico.person) { swipe.close(); onSettings() },
                        MenuEntry("App settings", Ico.gear) { swipe.close(); onAppSettings() },
                    ),
                    going = app.talaria.home.homeFace(runs, unread, agents.mapTo(HashSet()) { it.id }, lockOn = false).wingsOpen, // as on the widget
                    onScheduled = { swipe.close(); onScheduled() }, onSearch = { swipe.close(); model.openSearch() },
                )
                if (agents.size > 1) AgentChips(agents, marks, health, only?.id) { model.filter = it }
                else agents.singleOrNull()?.let { a -> OnlyAgent(a, marks[a.id], how, held) { swipe.close(); statusFor = a.id } }
                if (only != null && agents.size > 1) AgentLine(only, how, itsTasks) { swipe.close(); statusFor = only.id }
            }

            Box(Modifier.weight(1f)) {
            var barSize by remember { mutableIntStateOf(0) }
            val barHeight = steady(barSize, held && unseen)
            PullToRefreshBox(isRefreshing = model.refreshing && model.loadedOnce, onRefresh = { model.refresh(fresh = true); graph.scope.launch { graph.failedJobs.look() } }, modifier = Modifier.fillMaxSize()) {
                LazyColumn(state = listState, contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = maxOf(110.dp, with(LocalDensity.current) { buttonRoom.toDp() })), modifier = Modifier.fillMaxSize().testTag("chatList").pointerInput(Unit) {
                    // Only watching: the touch still scrolls, taps or pulls as usual.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        fingerDown = true; settling = true; touches++
                        try { while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit } finally { fingerDown = false }
                    }
                }) {
                    items(entries, key = { it.key }, contentType = { if (it.chat != null) (if (it.chat.row.from != null) 2 else 0) else if (it.header != null) 1 else it.key }) { e -> when {
                        e.chat != null -> {
                            val row = e.chat.row
                            if (row.from != null) OtherRowView(row, row.from, marks[row.agent.id], face, onClick = { swipe.close(); onOpenOther(row, false) }, onLongClick = { swipe.close(); otherFor = row })
                            else SwipeRow(row.key, swipe, onArchive = { archive(row) }, onDelete = { askDelete(row) }) {
                                ChatRowView(row, marks[row.agent.id], doing(row), face, rememberRipple(graph.runs.moments, row.key), held = held, unread = row.key in unread, draft = graph.drafts[row.key].unsent,
                                    onClick = { if (swipe.openKey == row.key) swipe.close() else { swipe.close(); onOpen(row) } },
                                    onLongClick = { swipe.close(); menuFor = row },
                                    onArchive = { swipe.close(); archive(row) }, onDelete = { swipe.close(); askDelete(row) }, elapsedMs = { graph.runs.boot().elapsedMs })
                            }
                        }
                        e.header != null -> Text(e.header.title, color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 18.dp, bottom = 4.dp).semantics { heading() })
                        e.key == "barRoom" -> Spacer(Modifier.height(with(LocalDensity.current) { barHeight.toDp() }))
                        e.key == "nowMore" -> Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.row).clickable(role = Role.Button) { model.allNow = true }.padding(horizontal = 36.dp, vertical = 8.dp).testTag("nowMore"), contentAlignment = Alignment.CenterStart) {
                            Text("Show $folded more", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                        else -> {
                        // Only those that gave no answer at all are unreachable; the others said why.
                        val (away, answered) = offline.partition { it.second.kind == ApiException.Kind.Network }.let { (a, b) -> a.map { it.first } to b }
                        val noTailscale = away.isNotEmpty() && remember(away.map { it.id }, model.refreshing) { app.talaria.Tailscale.off(graph.context) }
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            @Composable fun say(text: String, whose: List<AgentConfig>) = Text(
                                if (model.anyOf(whose.map { it.id })) "$text Showing saved chats."
                                else (if (whose.size == agents.size) "no chats are saved on this phone." else "none of ${if (whose.size == 1) "its" else "their"} chats are saved on this phone.")
                                    .let { if (whose === away) text.removeSuffix(".") + ", and " + it else text + " " + it.replaceFirstChar(Char::uppercase) },
                                color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                            )
                            if (away.isNotEmpty()) away.joinToString { it.name }.let { who -> say(if (noTailscale) "Tailscale is off, so $who can't be reached." else who + if (away.size == 1) " is unreachable." else " are unreachable.", away) }
                            for ((a, why) in answered) {
                                say(ChatListModel.listWords(a, why), listOf(a))
                                if (why.kind == ApiException.Kind.Unauthorized) app.talaria.ui.common.PillButton("Edit agent", { onEditAgent(a.id) }, height = 48.dp, modifier = Modifier.testTag("editAgent-${a.name}").semantics { contentDescription = "Edit agent ${a.name}" })
                            }
                            if (noTailscale) app.talaria.ui.common.PillButton(app.talaria.Tailscale.OPEN, { app.talaria.Tailscale.openOr(graph.context, toaster) }, height = 44.dp, modifier = Modifier.testTag("openTailscale"))
                        }
                        }
                    } }
                    // Nothing saved, and no agent has answered yet.
                    if (rows.isEmpty() && !model.loadedOnce && agents.isNotEmpty()) item("loading") {
                        Box(Modifier.fillMaxWidth().padding(24.dp).semantics { contentDescription = "Loading chats" }.testTag("listLoading"), contentAlignment = Alignment.Center) { Spinner(T.text3, 20.dp) }
                    }
                    // An agent whose chats couldn't be read isn't said to have none: the line above says what is known.
                    val unread = offline.map { it.first }.let { l -> if (only != null) only in l else l.size == agents.size && l.isNotEmpty() }
                    if (rows.isEmpty() && model.loadedOnce && !model.refreshing && (model.searching || !unread)) item("empty") {
                        Text(
                            if (model.searching) "No chats match so far." else if (only != null) "No chats with ${only.name} yet. Start one below." else "No chats yet. Start one below.",
                            color = T.text3, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 24.dp),
                        )
                    }
                    if (model.searching && model.loadedOnce && !model.refreshing) item("searched") {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(model.searched(agents) + " Titles and first messages only.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("searched").semantics { liveRegion = LiveRegionMode.Polite })
                            if (model.olderLeft(agents) && !model.loadingMore && !model.loadMoreFailed(inView))
                                app.talaria.ui.common.PillButton("Search older chats", { model.loadMore(userAsked = true, only = inView) }, height = 44.dp, modifier = Modifier.testTag("searchOlder"))
                        }
                    }
                    if (model.loadingMore) item("more") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { Spinner(T.text3, 16.dp) }
                    } else if (model.loadMoreFailed(inView)) item("moreFailed") {
                        Text("Couldn't load more chats. Tap to try again.", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { model.loadMore(userAsked = true, only = inView) }.padding(horizontal = 12.dp, vertical = 14.dp).testTag("moreFailed"))
                    }
                }
            }
            // Over the list, not above it: it comes and goes without moving a row.
            if (unseen || past || calls) Box(Modifier.fillMaxWidth().onSizeChanged { barSize = it.height }.background(T.bg).padding(horizontal = 16.dp, vertical = 4.dp).semantics { isTraversalGroup = true; traversalIndex = -1f }) {
                app.talaria.ui.common.TasksBar(runs.filter { r -> agents.any { it.id == r.agentId } }, openKey, "needsYouList", onOpen = onTasks)
            }
            }
        }

        Box(
            // statusBarsPadding: the choices above New chat never reach under the status bar (landscape, many agents)
            Modifier.align(Alignment.BottomCenter).statusBarsPadding().fillMaxWidth().onSizeChanged { buttonRoom = it.height }
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.3f to T.bg))
                .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp)
        ) {
            // Filtered on an agent it says whom the chat will be with, and that is the one it opens.
            NewChatButton(agents, marks, { if (only != null && agents.size > 1) onNewChatWith(only.id) else onNewChat() }, onNewChatWith, Modifier.toastFloor(), if (only != null && agents.size > 1) "New chat with ${only.name}" else "New chat")
        }
    }

    agents.firstOrNull { it.id == statusFor }?.let { a ->
        app.talaria.ui.agents.AgentSheet(graph, a, onJobs = { statusFor = null; onJobs(a.id) }, onEdit = { statusFor = null; onEditAgent(a.id) }, onDismiss = { statusFor = null })
    }
    otherFor?.let { row -> OtherSheet(row, row.from!!, onContinue = { otherFor = null; onOpenOther(row, true) }, onDismiss = { otherFor = null }) }
    menuFor?.let { row ->
        Sheet(onDismiss = { menuFor = null }, padding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 26.dp), scrolls = true) {
            Text(row.title, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            SheetItem("Rename") { menuFor = null; renameFor = row }
            app.talaria.chat.FirstTitle.of(row.session)?.let { t -> SheetItem("Use my first message as the title") { menuFor = null; graph.scope.launch { actions.titleFromFirst(row.agent, row.session, t) } } }
            SheetItem(if (row.session.pinned) "Unpin" else "Pin") {
                menuFor = null
                graph.scope.launch { actions.setPinned(row.agent, row.session, !row.session.pinned) }
            }
            if (row.key !in unread) SheetItem("Mark as unread") { menuFor = null; onGone(row, false); graph.scope.launch { runCatching { graph.store.setUnread(row.key, true, marked = true) } } } // #56
            else SheetItem("Mark as read") { menuFor = null; actions.markRead(row.agent.id, row.session.id) } // #193: the chat open beside the list stays
            SheetItem("Archive") { menuFor = null; archive(row) }
            SheetItem("Delete…", color = T.fail) { menuFor = null; askDelete(row) }
        }
    }
    renameFor?.let { row ->
        TextInputDialog("Rename chat", row.title, "Save", onConfirm = { t ->
            renameFor = null
            graph.scope.launch { actions.rename(row.agent, row.session, t) }
        }, onDismiss = { renameFor = null })
    }
    deleteFor?.let { row ->
        ConfirmDialog("Delete this chat?", "It will be removed from ${row.agent.name} for good. This can't be undone.${app.talaria.ui.project.projectsLostWith(graph, row.agent.id, row.session.id)}", "Delete", onConfirm = {
            deleteFor = null
            if (graph.runs.running(row.agent.id, row.session.id) != null) busyFor = row // one began meanwhile
            else graph.scope.launch { if (actions.delete(row.agent, row.session)) { model.hideLocal(row, true); onGone(row, true) } } // goes on if the list goes
        }, onDismiss = { deleteFor = null }, destructive = true)
    }
    // #193: Stop is in the chat, not here. The task may end while this is open: the chat opens all the same.
    busyFor?.let { row -> StillRunning(onOpen = { busyFor = null; onOpen(row) }, onDismiss = { busyFor = null }) }
}

@Composable
private fun StillRunning(onOpen: () -> Unit, onDismiss: () -> Unit) {
    if (LocalLocked.current) return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = T.raised, titleContentColor = T.text, textContentColor = T.text2, shape = T.card,
        title = { Text("This task is still running", fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = { Text("A chat can be deleted once its task has ended. Open it to stop the task, or wait until it is done.", fontFamily = Inter, fontSize = 15.sp) },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                app.talaria.ui.common.PillButton("Open the chat", onOpen, Modifier.fillMaxWidth().testTag("busyOpen"), filled = true, height = 48.dp)
                app.talaria.ui.common.PillButton("Cancel", onDismiss, Modifier.fillMaxWidth().testTag("busyCancel"), height = 48.dp)
            }
        },
    )
}

/** One line of the list: a chat, a section's name, or one of the others by its key. */
private class Entry(val key: String, val chat: Placed? = null, val header: Section? = null)

/** Once it is there it stays until the list moves again: the touch that closes the row may be the one on it. */
private class Calls { private var on = false; fun of(now: Boolean, held: Boolean): Boolean { on = held && (on || now); return on } }

/** From here on "You missed 2 approvals" needs a second line on a narrow phone. */
private const val LARGE_TEXT = 1.3f

/** How long after a touch or a scroll the rows still keep their places. */
private const val HOLD_MS = 700L
/** So many rows before the end of what is there the next ones are asked for. */
private const val AHEAD = 10

/**
 * The rows changed ([was] and [now]: what is in the list, and in which group). At its very top the list stays there, so what
 * comes first is seen. Further down what was on screen stays where it was: a chat that moved away isn't followed.
 */
private fun LazyListState.keepPlace(was: Map<String, Any?>, now: Map<String, Any?>) {
    if (isScrollInProgress) return
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return requestScrollToItem(0)
    val seen = layoutInfo.visibleItemsInfo
    val stays = seen.firstOrNull { it.key in now && it.key in was && was[it.key] == now[it.key] } ?: return
    if (stays !== seen.first()) requestScrollToItem(now.keys.indexOf(stays.key), -stays.offset)
}

/** [now], but as it was for as long as the list is [held]. Another [of] (filtered, searched) was asked for by the owner: at once. */
@Composable
private fun <T> steady(now: T, held: Boolean, of: Any? = null): T = remember(of) { Steady(now) }.of(now, held)

/** While [held], as high as it was: a row that has more to say pushes the ones under it only once the finger is up. */
private fun Modifier.heldHeight(held: Boolean): Modifier = composed {
    val was = remember { intArrayOf(0) }
    layout { row, room ->
        val p = row.measure(if (held && was[0] > 0) room.copy(minHeight = was[0], maxHeight = was[0]) else room)
        was[0] = p.height
        layout(p.width, p.height) { p.place(0, 0) }
    }
}

/** Whose chat it is, its mark says; a screen reader hears the name there, on every row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRowView(row: ChatRow, mark: app.talaria.ui.common.Mark?, doing: Doing, face: ClockFace, ring: app.talaria.ui.common.Movement, held: Boolean, unread: Boolean, draft: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onArchive: () -> Unit, onDelete: () -> Unit, elapsedMs: () -> Long) {
    val line = rowLine(doing, row.agent.name)
    val preview = row.session.preview?.replace('\n', ' ')?.trim().orEmpty().takeIf { row.session.title?.isNotBlank() == true }.orEmpty()
    val alone = line == null && preview.isEmpty() && !draft && !unread // its name is all there is: in the middle of a row as high as the others
    Row(
        Modifier.heldHeight(held).fillMaxWidth().clip(T.row).combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Chat options")
            .semantics { customActions = listOf(CustomAccessibilityAction("Archive") { onArchive(); true }, CustomAccessibilityAction("Delete") { onDelete(); true }) }
            .padding(horizontal = 12.dp, vertical = 10.dp).testTag("row-${row.session.id}")
            .then(if (alone) with(LocalDensity.current) { Modifier.heightIn(min = androidx.compose.material3.LocalTextStyle.current.lineHeight.toDp() * 2 + 2.dp) } else Modifier),
        horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = if (alone) Alignment.CenterVertically else Alignment.Top,
    ) {
        Box(Modifier.semantics { contentDescription = row.agent.name }.height(with(LocalDensity.current) { 25.sp.toDp() }), contentAlignment = Alignment.Center) { // beside the title, at any text size
            app.talaria.ui.common.Signature(mark, T.agent(row.agent.color), 10.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(row.title, color = T.text, fontFamily = Inter, fontSize = 16.sp, fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                RowTime(row, doing, face, elapsedMs)
            }
            if (!alone) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (line != null) {
                    val ink = when (line.kind) { RowLine.Kind.Failed -> T.fail; RowLine.Kind.Missed -> T.amber; RowLine.Kind.Finished -> T.ok; RowLine.Kind.Stopped -> T.text2; RowLine.Kind.Works -> if (line.fetching) T.gold else T.text3; RowLine.Kind.Asks -> T.gold }
                    when (line.kind) {
                        RowLine.Kind.Works -> if (line.fetching) Spinner(ink, 12.dp) else app.talaria.ui.chat.Wings(14.dp) // VIS-14: a wing is an agent working, a ring the phone fetching
                        RowLine.Kind.Asks -> StrokeIcon(Ico.alert, ink, 13.dp)
                        RowLine.Kind.Failed -> StrokeIcon(Ico.cross, ink, 13.dp)
                        RowLine.Kind.Missed -> StrokeIcon(Ico.clock, ink, 13.dp)
                        RowLine.Kind.Finished -> StrokeIcon(Ico.check, ink, 13.dp)
                        RowLine.Kind.Stopped -> StrokeIcon(Ico.stop, ink, 13.dp)
                    }
                    Text(buildAnnotatedString {
                        withStyle(SpanStyle(color = if (line.fetching) T.text3 else ink, fontWeight = FontWeight.SemiBold.takeIf { ink != T.text3 })) { append(line.state) }
                        line.detail?.let { append(" · $it") }
                    }, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, maxLines = if (line.kind == RowLine.Kind.Asks && line.detail == null || line.kind == RowLine.Kind.Missed && LocalDensity.current.fontScale > LARGE_TEXT) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("doing-${row.session.id}"))
                } else {
                    Text(preview, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
                if (draft && line?.kind != RowLine.Kind.Asks) Text("Draft", color = T.amber, fontFamily = Inter, fontSize = 12.sp, maxLines = 1, modifier = Modifier.testTag("draft-${row.session.id}"))
                if (unread) UnreadDot(ring)
            }
        }
    }
}

/** [ChatListModel.timeLabel] as the phone's clock is set. [face] says when the day or the clock changes; "now" ends by itself. */
@Composable
internal fun rememberTimeLabel(epoch: Double, face: ClockFace): String {
    var now by remember(epoch, face) { mutableStateOf(Instant.ofEpochMilli(ClockFace.now())) }
    val ago = now.epochSecond - epoch.toLong()
    if (ago in 0..59) {
        LaunchedEffect(epoch, face, now) { delay((60 - ago) * 1000); now = Instant.ofEpochMilli(ClockFace.now()) }
        // That wait stands still while the phone sleeps.
        LifecycleStartEffect(epoch, face) { now = Instant.ofEpochMilli(ClockFace.now()); onStopOrDispose { } }
    }
    return ChatListModel.timeLabel(epoch, now, face.zone, face.hours24)
}

/** One time for each row: how long is left to answer, how long it has worked, when it ended, else when the chat was last used. */
@Composable
private fun RowTime(row: ChatRow, doing: Doing, face: ClockFace, elapsedMs: () -> Long) {
    val run = doing.run?.takeIf { !doing.lost }
    val text = when {
        run == null -> rememberTimeLabel(if (doing.lost || doing.ending == null) row.session.activityEpoch else doing.ending.atMs / 1000.0, face)
        doing.asked -> app.talaria.ui.common.rememberTimeToAnswer(run, row.agent.approvalTimeoutMinutes, elapsedMs)
        run.startedAtMs <= 0 -> ""
        else -> app.talaria.ui.chat.clock(app.talaria.ui.chat.rememberNow(true) - run.startedAtMs) // only this Text is drawn again each second
    }
    Text(text, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = if (doing.asked) 2 else 1, overflow = TextOverflow.Ellipsis,
        modifier = if (doing.asked) Modifier.widthIn(max = 120.dp).testTag("timeToAnswer") else Modifier)
}

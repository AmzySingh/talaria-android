package app.talaria.ui

import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import app.talaria.AppGraph
import app.talaria.chat.ChatModel
import app.talaria.data.Drafts
import app.talaria.home.HomeTarget
import app.talaria.home.homeTarget
import app.talaria.ui.agents.AgentEditScreen
import app.talaria.ui.agents.AgentsScreen
import app.talaria.ui.agents.FirstRunScreen
import app.talaria.ui.chat.ChatScreen
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.ToastHost
import app.talaria.ui.common.Toaster
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatListScreen
import app.talaria.ui.settings.SettingsScreen
import app.talaria.ui.theme.T
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun TalariaRoot(
    graph: AppGraph,
    nav: Navigator = remember { Navigator(if (graph.agents.value.isEmpty()) Screen.FirstRun else Screen.List) },
    onUnlock: () -> Unit = {},
    /** Asks for the phone's own lock, then does it (nothing without one: a setting that weakens the lock waits for it). */
    onConfirm: (then: () -> Unit) -> Unit = {},
    toaster: Toaster = remember { Toaster() },
) {
    androidx.compose.runtime.DisposableEffect(nav) { onDispose { nav.closeAll() } }
    // What a chat's screen saves of itself (its place in the conversation) while another screen is over it.
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    androidx.compose.runtime.DisposableEffect(nav, saved) { nav.onGone = { saved.removeState(it.nonce) }; onDispose { nav.onGone = {} } }
    val locked by graph.locked.collectAsState()
    val lockKnown by graph.lock.known.collectAsState()
    val lockProblem by graph.lockProblem.collectAsState()
    val openRequest by graph.openRequest.collectAsState()
    // Ask for notification permission once, the first time a task runs (Android 13+).
    val trackers by graph.runs.trackers.collectAsState()
    val settings by graph.store.settings.collectAsState(initial = null)
    val permLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(trackers.isNotEmpty(), settings?.askedNotifications, locked) {
        if (locked) return@LaunchedEffect // nothing is asked, or written, from behind the lock screen
        val st = settings ?: return@LaunchedEffect
        if (trackers.isEmpty() || st.askedNotifications || android.os.Build.VERSION.SDK_INT < 33) return@LaunchedEffect
        if (app.talaria.notify.Notifier.canPost(graph.context)) return@LaunchedEffect
        try { graph.store.updateSettings { it.copy(askedNotifications = true) } } catch (_: java.io.IOException) { } // a full phone may ask again next time
        permLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val listScope = app.talaria.ui.common.rememberMainScope()
    val listModel = remember { ChatListModel(graph, listScope) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val agents by graph.agents.collectAsState()
    val lastAgentId by graph.store.lastAgentId.collectAsState(initial = null)

    // #57: a wide screen (a tablet, a phone on its side if wide enough) shows the list and the chat side by side.
    val wide = app.talaria.ui.common.isWide()
    /** The chat shown now is this one (also a new chat since it got its id). */
    fun isOpen(agentId: String, sessionId: String): Boolean = (nav.current as? Screen.Chat)?.isFor(agentId, sessionId) == true
    /** Opened over a chat (from the tasks sheet, or to ask another agent) that is still under it: that one is the way back. Once it has gone, it is a chat like any other. */
    fun overAChat(c: Screen.Chat) = nav.under(c) != null
    /** The half-typed agent form (its key can't be typed again from memory), if there is one, in front or under what was opened over it. */
    fun halfTyped() = nav.stack.lastOrNull { (it as? Screen.AgentEdit)?.form?.halfTyped == true }
    fun backTo(form: Screen) { while (nav.current !== form) nav.pop() }
    /** A chat goes over what is in front, and Back returns to that. The same chat under it goes: never open twice. */
    fun over(agentId: String, session: app.talaria.api.SessionDto) { nav.remove { it is Screen.Chat && it.isFor(agentId, session.id) }; nav.push(Screen.Chat(agentId, session)) }
    /** Side by side, a chat opened takes the open one's place, just above the list (Back goes to the list) or a half-typed agent form; the one open already stays as it is. */
    fun open(chat: Screen.Chat) {
        if (!wide) return nav.push(chat)
        if (chat.session?.id?.let { isOpen(chat.agentId, it) } == true) return
        val form = halfTyped()
        if (form == null) nav.reset(Screen.List) else { backTo(form); nav.remove { it is Screen.Chat && chat.session != null && it.isFor(chat.agentId, chat.session.id) } }
        nav.push(chat)
    }
    /**
     * IDEA-4: a chat known only by its id (a pin's, a related one) opens as the list or this phone last saw it, so it keeps its
     * own model. Read from the phone first, it opens only if nothing else was opened, or locked, meanwhile.
     */
    fun known(agentId: String, session: app.talaria.api.SessionDto, go: (app.talaria.api.SessionDto) -> Unit) {
        (if (session.model != null) session else listModel.session(agentId, session.id))?.let { return go(it) }
        val from = nav.current
        listScope.launch {
            val cached = kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.sessions(agentId) }?.firstOrNull { it.id == session.id }
            if (nav.current === from && !graph.locked.value && graph.agents.value.any { it.id == agentId }) go(cached ?: session)
        }
    }
    // AND-6: before the requests below, which a tap made since: what they open comes over it, or instead of it.
    val reopen = androidx.compose.runtime.saveable.rememberSaveable(saver = Reopen.Saver) { Reopen() }.also { it.nav = nav }
    LaunchedEffect(locked) {
        if (locked) return@LaunchedEffect // as a notice's chat: not loaded, not marked read, until it's unlocked
        val chat = reopen.waiting ?: return@LaunchedEffect
        // What was tapped since wins: this chat isn't opened, not even for a moment. A notice of this very chat opens it as it
        // was, so what it waits for (a photo) still finds it. The Capture tile is no other chat: Collected goes over this one.
        fun outdone(): Boolean {
            val asked = graph.openRequest.value
            if (asked != null && asked.agentId == chat.agentId && asked.sessionId == chat.sessionId) { graph.openRequest.compareAndSet(asked, null); return false }
            return asked != null || graph.playbookRequest.value != null || graph.newChatRequest.value != null || graph.shared.value != null || graph.tasksRequest.value != null || graph.homeRequest.value?.announced == true
        }
        if (outdone()) { reopen.waiting = null; return@LaunchedEffect }
        suspend fun screen(c: OpenChat, jumped: Boolean = false) = Screen.Chat(c.agentId, c.sessionId?.let { id -> listModel.session(c.agentId, id)
            ?: kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.sessions(c.agentId) }?.firstOrNull { it.id == id } ?: app.talaria.api.SessionDto(id) }, nonce = c.nonce, jumped = jumped, back = c)
        // The chat it was opened over comes back under it, unopened until it is gone back to (KEEP-1).
        val screens = listOfNotNull(chat.under?.let { screen(it) }, screen(chat, jumped = chat.under != null))
        if (graph.locked.value || reopen.waiting !== chat) return@LaunchedEffect // it still waits, or the widget went elsewhere meanwhile
        reopen.waiting = null
        val free = nav.stack.first() == Screen.List && nav.stack.drop(1).let { it.isEmpty() || it.singleOrNull() is Screen.Collected }
        if (!outdone() && free && graph.agents.value.any { it.id == chat.agentId }) nav.stack.addAll(1, screens.filter { s -> graph.agents.value.any { it.id == s.agentId } })
    }
    // 1.10.0: the sheet of all tasks: from the bar above a chat or the list, or the working notice for several tasks.
    val tasksOpen by graph.tasksOpen.collectAsState()
    androidx.compose.runtime.DisposableEffect(graph) { onDispose { graph.tasksOpen.value = false } }
    val tasksRequest by graph.tasksRequest.collectAsState()
    LaunchedEffect(tasksRequest, locked) {
        if (locked) return@LaunchedEffect // shown once unlocked, not behind the lock
        val request = tasksRequest ?: return@LaunchedEffect
        // Open first, then asked for no more: never a moment in which the chat under it counts as looked at.
        if (graph.tasksRequest.value === request) { graph.tasksOpen.value = true; graph.tasksRequest.compareAndSet(request, null) }
    }
    // OUT-4: the widget or the tasks tile: what it announces, as it is now. What is true is known only once the tasks of before
    // are listed again (the app may have just started for this tap). Counts that have gone since lead to the list, never nowhere.
    val homeRequest by graph.homeRequest.collectAsState()
    LaunchedEffect(homeRequest, locked) {
        if (locked) return@LaunchedEffect
        val request = homeRequest ?: return@LaunchedEffect
        val unread = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { // on the real clock
            kotlinx.coroutines.withTimeoutOrNull(HOME_WAIT_MS) { graph.runs.restored.await() }
            kotlinx.coroutines.withTimeoutOrNull(HOME_WAIT_MS) { app.talaria.data.AppStore.untilRead { graph.store.unread.first() } }.orEmpty()
        }
        if (graph.locked.value || graph.homeRequest.value !== request) return@LaunchedEffect
        val target = homeTarget(graph.runs.trackers.value.map { it.state.value }, unread, graph.agents.value.mapTo(HashSet()) { it.id }) ?: HomeTarget.List.takeIf { request.announced }
        if (target != null) reopen.waiting = null
        // Unlike a notice, it doesn't close a half-typed agent form: what it opens comes just over it.
        val form = halfTyped()
        when (target) {
            // In front already: it stays as it is, with what is open in it.
            is HomeTarget.Chat -> if (isOpen(target.agentId, target.sessionId)) graph.tasksOpen.value = false
                else if (form != null) { graph.tasksOpen.value = false; backTo(form); known(target.agentId, app.talaria.api.SessionDto(target.sessionId)) {
                    // Its Save may have got as far as saving meanwhile: then it isn't gone back to.
                    if (halfTyped() === form) over(target.agentId, it) else graph.openRequest.value = app.talaria.AppGraph.OpenRequest(target.agentId, target.sessionId)
                } }
                else graph.openRequest.value = app.talaria.AppGraph.OpenRequest(target.agentId, target.sessionId) // as a notice's
            HomeTarget.Tasks -> graph.tasksOpen.value = true
            HomeTarget.List -> if (graph.agents.value.isNotEmpty()) {
                graph.tasksOpen.value = false
                // All of them, from the top: not only those of the agent, or the words, last looked for.
                listModel.filter = null; listModel.closeSearch(); listState.requestScrollToItem(0)
                if (form != null) { backTo(form); nav.push(Screen.List) } else if (nav.stack.size > 1 || nav.current != Screen.List) nav.reset(Screen.List)
            }
            null -> { } // nothing now, and nothing was announced: the app as it was left
        }
        graph.homeRequest.compareAndSet(request, null) // last: never a moment in which the chat under it counts as looked at
    }
    // 1.11.1 (#118): the Quick note tile: Collected, ready to type, once unlocked (never behind the lock).
    val captureRequest by graph.captureRequest.collectAsState()
    LaunchedEffect(captureRequest, locked) {
        if (locked) return@LaunchedEffect
        val request = captureRequest ?: return@LaunchedEffect
        if (!graph.captureRequest.compareAndSet(request, null)) return@LaunchedEffect
        graph.tasksOpen.value = false // AND-10: what was asked for isn't left under the tasks sheet (here and below)
        // Review r1: already open (from the tray button, or the lock came and went): ready to type again, not a second one.
        (nav.current as? Screen.Collected)?.ask() ?: nav.push(Screen.Collected(capture = true))
    }
    // Review r1: Collected's camera belongs to the app, not to its screen: when the phone closes the app while the camera is
    // open, the app comes back to the list, and the photo still reaches Collected (then the file is deleted, as before).
    val collectedCamera = app.talaria.ui.chat.rememberPickers(onUris = { }, onPhoto = { f -> keepPhoto(graph, toaster, f) }, onMissing = { toaster.show(it) })
    /**
     * 1.10.0: a chat opened from the tasks sheet goes over the chat being read, which keeps its place: Back, or "Return
     * to", goes back to it. Only that one is kept: from a chat that was itself opened this way, the next one takes its place.
     */
    fun jump(agentId: String, session: app.talaria.api.SessionDto) {
        if (isOpen(agentId, session.id)) return
        // Over Collected a chat goes over it, so a note being typed is still there on Back; so does one over a half-typed agent form.
        if (nav.current is Screen.Collected || nav.current === halfTyped()) return over(agentId, session)
        // IDEA-6: a chat of the project in front, or under this one, is its tab there; another chat goes over the project, and Back returns to it.
        val room = nav.stack.lastOrNull { it is Screen.Project && (agentId to session.id) in it.chats } as? Screen.Project
        if (room != null) { while (nav.current !== room) nav.pop(); room.page = room.chats.indexOf(agentId to session.id); return }
        if (nav.current is Screen.Project) return nav.push(Screen.Chat(agentId, session))
        // From Settings, an agent or jobs (from the notice): from the list, as a notice's chat opens, so a chat is never open twice.
        val here = nav.current as? Screen.Chat ?: run { if (nav.current != Screen.List) nav.reset(Screen.List); return open(Screen.Chat(agentId, session)) }
        when {
            !overAChat(here) -> nav.push(Screen.Chat(agentId, session, jumped = true))
            (nav.stack.getOrNull(nav.stack.lastIndex - 1) as? Screen.Chat)?.isFor(agentId, session.id) == true -> nav.pop() // back to the one it interrupted
            else -> nav.replace(Screen.Chat(agentId, session, jumped = true))
        }
    }
    LaunchedEffect(openRequest, locked) {
        if (locked) return@LaunchedEffect // behind the lock nothing is opened: not loaded, not marked read, until it's unlocked
        val request = openRequest ?: return@LaunchedEffect
        val agentId = request.agentId; val sessionId = request.sessionId
        val cached = kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.sessions(agentId) }?.firstOrNull { it.id == sessionId } ?: app.talaria.api.SessionDto(sessionId)
        // Only now: the request is this effect's key, so clearing it before the read would cancel the read and lose the tap.
        // Locked meanwhile: it stays, and opens after the unlock. Never a newer one.
        if (graph.locked.value || !graph.openRequest.compareAndSet(request, null)) return@LaunchedEffect
        if (graph.agents.value.none { it.id == agentId }) return@LaunchedEffect // removed (also while it was read)
        graph.tasksOpen.value = false
        if (wide) { if (!isOpen(agentId, sessionId)) open(Screen.Chat(agentId, cached)); return@LaunchedEffect } // the one open beside the list stays
        if (nav.stack.isEmpty() || nav.current != Screen.List) nav.reset(Screen.List)
        nav.push(Screen.Chat(agentId, cached))
    }
    // #118: a playbook's launcher shortcut: its form over a new chat with its agent, only once unlocked (as a notification's chat).
    val playbookRequest by graph.playbookRequest.collectAsState()
    LaunchedEffect(playbookRequest, locked) {
        if (locked) return@LaunchedEffect
        val id = playbookRequest ?: return@LaunchedEffect
        val pb = app.talaria.data.AppStore.untilRead { graph.store.playbooksNow() }.firstOrNull { it.id == id }
        if (graph.locked.value || !graph.playbookRequest.compareAndSet(id, null)) return@LaunchedEffect
        if (pb == null || graph.agents.value.none { it.id == pb.agentId }) return@LaunchedEffect toaster.show("That saved question isn't on this phone any more.")
        graph.tasksOpen.value = false
        if (!wide && (nav.stack.isEmpty() || nav.current != Screen.List)) nav.reset(Screen.List)
        open(Screen.Chat(pb.agentId, null, playbook = pb.id))
    }
    // OUT-2: on opening the app and coming back to it, once unlocked: did a scheduled job fail? At most one request an agent in half an hour.
    val inFront by graph.foreground.collectAsState()
    LaunchedEffect(inFront, locked) { if (inFront && !locked) graph.scope.launch { graph.failedJobs.look() } }
    // Side by side the list isn't rebuilt on coming back to it: it looks again when a task ends, as a phone's does coming back
    // (not on opening a chat: that would drop older chats paged in and race a new chat's own row).
    val quiet by graph.runs.quietStates.collectAsState() // changes with a task's state, not with every word it streams
    val ended by graph.runs.endedCount.collectAsState() // counted, not looked for among the tasks: one can be let go of in the same moment (HLT-1)
    var endedSeen by remember { mutableStateOf(ended) }
    LaunchedEffect(wide, ended) {
        val more = ended != endedSeen; endedSeen = ended
        if (wide && more) listModel.refresh(withHealth = false, again = true) // after one already going, again
    }
    // A sheet or dialog of the list's is over the chat beside it too (an undo-send's Undo).
    var listCovering by remember { mutableStateOf(false) }
    // #110: side by side, the list can be hidden while a chat is open, for room. Only the list goes: the chat stays as it is.
    var listHidden by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    fun newChat(agentId: String? = null, prefill: String? = null) {
        val last = agents.firstOrNull { it.id == lastAgentId } ?: agents.firstOrNull() ?: return
        // An unsent new chat waiting on another agent wins over an empty one on the last agent.
        fun waiting(a: app.talaria.data.AgentConfig) = !graph.drafts[Drafts.newChat(a.id)].isEmpty || !graph.drafts[Drafts.newChat(a.id, prefilled = true)].isEmpty
        // Filtered on one agent: a new chat is with that agent, whatever else is waiting or was used last.
        val id = agentId ?: listModel.filterOn(agents) ?: (if (waiting(last)) last else agents.firstOrNull { waiting(it) } ?: last).id
        open(Screen.Chat(id, null, prefill))
    }
    // 1.12.0 (#159): "New chat with {agent}" on the app's icon, only once unlocked. Its agent has gone: it says so, and what is open stays.
    val newChatRequest by graph.newChatRequest.collectAsState()
    LaunchedEffect(newChatRequest, locked) {
        if (locked) return@LaunchedEffect
        val request = newChatRequest ?: return@LaunchedEffect
        val with = request.agentId ?: app.talaria.data.AppStore.untilRead { graph.store.lastAgentId.first() }?.takeIf { id -> graph.agents.value.any { it.id == id } }
        if (graph.locked.value || !graph.newChatRequest.compareAndSet(request, null)) return@LaunchedEffect
        if (with != null && graph.agents.value.none { it.id == with }) return@LaunchedEffect toaster.show("That agent isn't on this phone any more.")
        if (graph.agents.value.isEmpty()) return@LaunchedEffect // still the first start
        graph.tasksOpen.value = false
        if (!wide && nav.current != Screen.List) nav.reset(Screen.List)
        newChat(with)
    }

    // #159: a copy made of a chat not started here is in the list at once, whatever screen is in front; nothing is kept of an agent removed, or at another address or with another key since.
    LaunchedEffect(agents) { graph.forks.made.filter { (k, c) -> graph.client(k.substringBefore('/')) !== c.from }.keys.forEach { graph.forks.made.remove(it) } }
    LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { graph.forks.made.toMap() }.collect { all -> all.forEach { (k, c) -> val a = k.substringBefore('/'); if (listModel.listed(a) && listModel.session(a, c.session.id) == null && !graph.cache.gone(a, c.session.id)) listModel.upsertLocal(a, c.session) } } }

    BackHandler(enabled = nav.stack.size > 1 && !locked) { nav.pop() }
    // Back on the lock screen must not close the hidden chat: it leaves the app, as Home does (AND-14).
    val activity = androidx.activity.compose.LocalActivity.current
    BackHandler(enabled = locked) { activity?.moveTaskToBack(true) }

    val opening = app.talaria.ui.settings.rememberOpening(locked, lockKnown) // VIS-14: the lock screen a moment longer, for the eye only: nothing on it is read out or works any more
    CompositionLocalProvider(LocalToaster provides toaster, app.talaria.ui.common.LocalLocked provides locked, app.talaria.ui.common.LocalCovered provides (locked || opening), app.talaria.ui.chat.LocalAnswerCards provides graph.answerCards.collectAsState().value) {
        // In landscape a camera cutout is at a side: nothing is drawn under it (the screens pad only for the bars).
        Box(Modifier.fillMaxSize().background(T.bg).windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.displayCutout.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal))) {
            // While locked, the app stays composed (so drafts and the open chat survive) but is invisible,
            // untouchable and hidden from screen readers.
            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            LaunchedEffect(locked) { if (locked) focusManager.clearFocus(force = true) }
            Box(Modifier.fillMaxSize().then(if (locked) Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }
                .focusProperties { canFocus = false }.onPreviewKeyEvent { true } else Modifier)) {
            val listPane: @Composable () -> Unit = {
                ChatListScreen(
                    graph, listModel,
                    onOpen = { row -> open(Screen.Chat(row.agent.id, row.session)) },
                    onOpenOther = { row, go -> if (nav.current !is Screen.OtherChats) nav.push(Screen.OtherChats(jobs = false, alone = true).also { it.chat = app.talaria.chat.OtherChat(graph, row.agent, row.session).also { c -> c.goesOn = go } }) },
                    onNewChat = { newChat() },
                    onNewChatWith = { newChat(it) },
                    onSettings = { nav.push(Screen.Agents) },
                    onAppSettings = { nav.push(Screen.Settings) },
                    onProjects = { nav.push(Screen.Projects) },
                    onJobs = { nav.push(Screen.Jobs(it)) },
                    onScheduled = { nav.push(Screen.Jobs(null)) },
                    // Side by side: the chat beside it archived, deleted or marked unread from the list closes; its "needs you" isn't repeated.
                    // The chat shown goes: back to the one it was opened over, if any, else to the list. One under it (archived or
                    // deleted, not merely marked unread) goes from under it, and with it the way back.
                    onGone = { row, removed ->
                        val shown = nav.current as? Screen.Chat
                        if (shown != null && shown.isFor(row.agent.id, row.session.id)) { if (overAChat(shown)) nav.pop() else halfTyped()?.let { backTo(it); nav.push(Screen.List) } ?: nav.reset(Screen.List) }
                        else if (removed) nav.remove { it is Screen.Chat && it.isFor(row.agent.id, row.session.id) }
                    },
                    onCovering = { listCovering = it },
                    openKey = (nav.current as? Screen.Chat)?.let { c -> (c.opened?.second?.id ?: c.session?.id)?.let { app.talaria.data.chatKey(c.opened?.first ?: c.agentId, it) } },
                    onTasks = { graph.tasksOpen.value = true },
                    onCollected = { nav.push(Screen.Collected(first = graph.savedTab)) },
                    onOtherChats = { nav.push(Screen.OtherChats(it)) },
                    onEditAgent = { nav.push(Screen.AgentEdit(it)) },
                    listState = listState,
                )
            }
            // IDEA-2: a task waiting for the owner is said over the other screens too; the list, a chat and a project have their own bar.
            val waiting = quiet.filter { r -> agents.any { it.id == r.agentId } }
            val sayWaiting = nav.current.let { it != Screen.List && it != Screen.FirstRun && it !is Screen.Chat && it !is Screen.Project } && app.talaria.ui.common.needsYou(waiting, null) != null
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            if (sayWaiting) app.talaria.ui.common.TasksBar(waiting, null, "needsYouAbove", Modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = 48.dp)) { graph.tasksOpen.value = true }
            Box(Modifier.weight(1f).then(if (sayWaiting) Modifier.consumeWindowInsets(androidx.compose.foundation.layout.WindowInsets.statusBars) else Modifier)) {
            when (val s = nav.current) {
                Screen.FirstRun -> FirstRunScreen { nav.push(Screen.AgentEdit(null, firstRun = true)) }
                // One layout for both, so a width crossing 840 dp (turning, folding, resizing) only resizes: the chat and the list keep their state.
                Screen.List, is Screen.Chat -> androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
                    val chat = s as? Screen.Chat
                    val beside = wide && !(listHidden && chat != null)
                    // 0.0.9: typed in with little height, the chat stands beside its box and needs the width: the list steps aside, and is as it was after.
                    var shown by remember { mutableStateOf<ChatModel?>(null) }
                    val lowRoom = app.talaria.ui.chat.rememberLowRoom()
                    val aside = lowRoom && chat != null && shown?.let { it.ownWords.typedIn && it.mayStandBeside } == true
                    if (beside || chat == null) Box((if (aside) Modifier.stepsAside() else Modifier).then(if (wide) Modifier.width(380.dp).testTag("listPane") else Modifier.weight(1f)).fillMaxHeight().semantics { isTraversalGroup = true }) { listPane() }
                    if (beside && !aside) Box(Modifier.width(1.dp).fillMaxHeight().background(T.line))
                    if (wide || chat != null) Box(Modifier.weight(1f).fillMaxHeight().semantics { isTraversalGroup = true }, contentAlignment = Alignment.TopCenter) {
                        Box((if (wide && !aside) Modifier.widthIn(max = app.talaria.ui.common.READING_WIDTH) else Modifier).fillMaxSize()) {
                            // By its nonce, not the chat's record: what was saved is found by these keys, and a chat that comes back has a newer record (SEND-3).
                            if (chat == null) ChatPlaceholder() else key(chat.nonce) { saved.SaveableStateProvider(chat.nonce) {
                    val model = nav.modelFor(chat) { scope ->
                        ChatModel(graph, scope, toaster, chat.opened?.first ?: chat.agentId, chat.session ?: chat.opened?.second, prefilled = chat.prefilled, chosen = chat.back?.choice, chosenPicked = chat.back?.picked != false, unanswered = chat.back?.unanswered == true).also { m ->
                            m.onAdopted = { a, session -> chat.opened = a to session; listModel.upsertLocal(a, session) } // a new chat shows in the list (beside it, too)
                            m.onModel = listModel::modelChanged // opened again from its row, it starts from this one
                            if (chat.prefill != null) m.prefill(chat.prefill) // once: the model is made once per screen
                        }
                    }
                    androidx.compose.runtime.SideEffect { shown = model }
                    // A chat opened over another stays one when another takes its place (/new, /branch, Ask other, New chat
                    // with this): the chat it interrupted is still the one to go back to, and the only one kept. That very chat: back to it.
                    fun swap(next: Screen.Chat) {
                        val under = nav.stack.getOrNull(nav.stack.indexOf(chat) - 1) as? Screen.Chat
                        if (overAChat(chat) && next.session != null && under?.isFor(next.agentId, next.session.id) == true) nav.pop() else nav.replace(next.copy(jumped = overAChat(chat)))
                    }
                    // KEEP-1: a second opinion, or another agent asked: over this chat, which is the way back. Only one is kept: the one just left.
                    fun over(next: Screen.Chat) { nav.under(chat)?.let { u -> nav.remove { it === u } }; nav.push(next.copy(jumped = true)) }
                    ChatScreen(
                        graph, model, screen = chat, list = listModel, lowRoom = lowRoom,
                        // Replaces the new chat (its unsent text is kept), so Back goes to the list as usual.
                        onOpenRecent = { row -> swap(Screen.Chat(row.agent.id, row.session)) },
                        onNext = if (beside) null else ({ row -> swap(Screen.Chat(row.agent.id, row.session)) }),
                        onBack = { nav.pop(); listModel.refresh(withHealth = false) },
                        onNewChat = { a, p -> swap(Screen.Chat(a, null, p)) }, onAskOther = { a, p -> over(Screen.Chat(a, null, p)) },
                        onEditAgent = { nav.push(Screen.AgentEdit(it)) },
                        onOpenSession = { a, session -> known(a, session) { swap(Screen.Chat(a, it)) } },
                        besideList = beside && !aside, coveredBeside = (beside && listCovering) || tasksOpen,
                        onToggleList = if (wide) ({ listHidden = !listHidden }) else null, listHidden = !beside,
                        onTasks = { graph.tasksOpen.value = true },
                        returnTo = nav.under(chat)?.let { u ->
                            val sid = u.opened?.second?.id ?: u.session?.id
                            (sid?.let { listModel.session(u.opened?.first ?: u.agentId, it)?.title?.takeIf { t -> t.isNotBlank() } } ?: (u.opened?.second ?: u.session)?.title?.takeIf { it.isNotBlank() }) // the list's first: renamed since it was opened
                                ?.let { "Return to “$it”" } ?: "Return to your last chat"
                        },
                        onReturn = { nav.pop(); listModel.refresh(withHealth = false) },
                    ) }
                } } } }
                Screen.Projects -> app.talaria.ui.project.ProjectsScreen(graph, agents.flatMap { listModel.recent(it, Int.MAX_VALUE) }, onOpen = { id ->
                    if (nav.current is Screen.Project) nav.replace(Screen.Project(id)) else nav.push(Screen.Project(id))
                }, onBack = { nav.pop() })
                is Screen.Project -> key(s.id) {
                    app.talaria.ui.project.ProjectRoom(
                        graph, s,
                        // As a notice's chat opens: the list's own row, else the saved list, so the chat keeps its own model.
                        resolve = { a, sid -> listModel.session(a, sid) ?: kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.sessions(a) }?.firstOrNull { it.id == sid } },
                        onBack = { nav.pop() },
                        onChat = { a, session, text -> if (session == null) open(Screen.Chat(a, null, text)) else known(a, session) { open(Screen.Chat(a, it, text)) } },
                        onAgent = { nav.push(Screen.AgentEdit(it)) },
                        onTasks = { graph.tasksOpen.value = true },
                        onModel = listModel::modelChanged,
                    )
                }
                Screen.Agents -> AgentsScreen(graph, onBack = { nav.pop() }, onEdit = { nav.push(Screen.AgentEdit(it)) }, onJobs = { nav.push(Screen.Jobs(it)) })
                is Screen.Jobs -> key(s) {
                    // Back from the results, the list is where it was, with the same job open.
                    saved.SaveableStateProvider(s.place) {
                        app.talaria.ui.jobs.JobsScreen(
                            graph, s.agentId,
                            onAsk = { a, text -> open(Screen.Chat(a, null, text)) },
                            onResults = { a -> nav.push(Screen.OtherChats(jobs = true).also { it.only = a }) },
                            onEditAgent = { nav.push(Screen.AgentEdit(it)) },
                            onBack = { nav.pop() },
                        )
                    }
                    androidx.compose.runtime.DisposableEffect(s) { onDispose { if (nav.stack.none { it === s }) saved.removeState(s.place) } }
                }
                is Screen.AgentEdit -> key(s) {
                    AgentEditScreen(
                        graph, s.agentId, s.firstRun,
                        onDone = {
                            if (s.firstRun || graph.agents.value.isEmpty()) nav.reset(if (graph.agents.value.isEmpty()) Screen.FirstRun else Screen.List).also { listModel.refresh(fresh = true) }
                            // Removed: not back to one of its chats.
                            else if (s.agentId != null && graph.agents.value.none { it.id == s.agentId }) nav.reset(Screen.List).also { listModel.refresh(fresh = true) }
                            else nav.pop()
                        },
                        onBack = if (s.firstRun && nav.stack.size <= 1) null else ({ nav.pop() }), held = s,
                    )
                }
                // #159: a copy opens over it, on a wide screen too: Back returns to the original. Never the same chat open twice.
                is Screen.OtherChats -> key(s) { app.talaria.ui.list.OtherChatsScreen(graph, s,
                    copyOf = { a, sid -> agents.firstOrNull { it.id == a }?.let { listModel.recent(it, Int.MAX_VALUE) }?.firstOrNull { it.session.parent_session_id == sid }?.session },
                    onOpen = { a, session -> nav.remove { it is Screen.Chat && it.isFor(a, session.id) }; nav.push(Screen.Chat(a, session)) }, onEditAgent = { nav.push(Screen.AgentEdit(it)) }, onBack = { nav.pop() }) }
                Screen.Settings -> SettingsScreen(graph, onBack = { nav.pop() }, onColours = { nav.push(Screen.Colours) }, onGetMore = { nav.push(Screen.GetMore) }, onConfirm = onConfirm)
                Screen.GetMore -> app.talaria.ui.settings.GetMoreScreen(pickAgent = agents.size > 1, onBack = { nav.pop() })
                Screen.Colours -> app.talaria.ui.settings.ColoursScreen(graph, onBack = { nav.pop() })
                is Screen.Collected -> key(s) { CollectedScreen(graph, s, onPhoto = { collectedCamera.camera() }, onBack = { nav.pop() },
                    // #195: over Saved, which Back returns to; never the same chat, or two empty new chats, open twice.
                    onChat = { a, sid -> known(a, app.talaria.api.SessionDto(sid)) { jump(a, it) } },
                    onQuestion = { pb -> nav.remove { it is Screen.Chat && it.session == null && it.opened == null && !it.prefilled }; nav.push(Screen.Chat(pb.agentId, null, playbook = pb.id)) }) }
            }
            } }
            }
            // #55: also the chats last touched, from what the list holds (nothing is asked of the agents for it)
            val sharing = graph.shared.collectAsState().value != null
            val recentChats = if (!sharing) emptyList() else agents.flatMap { listModel.recent(it, RECENT_SHARE) }.sortedByDescending { it.session.activityEpoch }.take(RECENT_SHARE)
            ShareSheet(graph, recentChats, loaded = if (!sharing) emptyList() else agents.flatMap { listModel.recent(it, Int.MAX_VALUE) }, onOpen = { id ->
                if (nav.current != Screen.List) nav.reset(Screen.List)
                nav.push(Screen.Chat(id, null))
            }, onOpenChat = { row ->
                // That chat open already: it stays as it is (a task's state, the queue choice); the text is in its box.
                if (isOpen(row.agent.id, row.session.id)) return@ShareSheet
                if (nav.current != Screen.List) nav.reset(Screen.List)
                nav.push(Screen.Chat(row.agent.id, row.session))
            })
            if (tasksOpen) {
                val quietNow by graph.runs.quietStates.collectAsState()
                val unread by remember { graph.store.unread.catch { emit(emptySet()) } }.collectAsState(emptySet())
                val working = app.talaria.ui.common.trackedTasks(quietNow).mapTo(HashSet()) { app.talaria.data.chatKey(it.agentId, it.sessionId!!) }
                val toRead = agents.flatMap { a -> unread.filter { it.startsWith(app.talaria.data.chatKey(a.id, "")) && it !in working }.map { a.id to it.removePrefix(app.talaria.data.chatKey(a.id, "")) } }.filter { it.second.isNotEmpty() }
                // Their titles: as the list has them, else as this phone last saw them.
                val titles by androidx.compose.runtime.produceState(emptyMap<Pair<String, String>, String?>(), toRead) {
                    value = kotlinx.coroutines.withContext(graph.cacheIo) {
                        toRead.groupBy { it.first }.flatMap { (a, of) -> val known = graph.cache.sessions(a).orEmpty().associateBy { it.id }; of.map { it to known[it.second]?.let(::titleOf) } }.toMap()
                    }
                }
                app.talaria.ui.common.TasksSheet(quietNow.filter { r -> agents.any { it.id == r.agentId } }, agents,
                    title = { r -> listModel.session(r.agentId, r.sessionId!!)?.title },
                    // Closed only as the chat opens: the one under the sheet isn't shown in between.
                    onOpen = { r -> known(r.agentId, app.talaria.api.SessionDto(r.sessionId!!)) { graph.tasksOpen.value = false; jump(r.agentId, it) } },
                    ready = toRead.map { r -> app.talaria.ui.common.ReadyChat(r.first, r.second, listModel.session(r.first, r.second)?.let(::titleOf) ?: titles[r] ?: "Untitled chat") },
                    onReady = { r -> known(r.agentId, app.talaria.api.SessionDto(r.sessionId)) { graph.tasksOpen.value = false; jump(r.agentId, it) } },
                    onDismiss = { graph.tasksOpen.value = false }, elapsedMs = { graph.runs.boot().elapsedMs })
            }
            LaunchedEffect(toaster) { graph.importer.say = { toaster.explain(it) } }
            app.talaria.ui.agents.BackAgain(graph) { toaster.show(it) } // #203
            app.talaria.ui.chat.PdfPages(graph.importer)
            ToastHost(toaster)
            // The lock covers the app instead of replacing it, so an open chat (and its draft) survives unlocking.
            if (locked || opening) {
                Box(Modifier.fillMaxSize().background(T.bg).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                    .then(if (opening) Modifier.clearAndSetSemantics { } else Modifier.semantics { isTraversalGroup = true })) {
                    // Until the setting has been read, hide everything but don't ask for a fingerprint yet.
                    if (lockKnown) app.talaria.ui.settings.LockScreen(onUnlock, lockProblem, opening)
                }
            }
        }
    }
}

internal const val RECENT_SHARE = 3

/** It takes no room and shows nothing, and is still there: its search, its place and what is open in it are kept. */
private fun Modifier.stepsAside() = clearAndSetSemantics { }.layout { m, room -> val p = m.measure(room); layout(0, p.height) { } }

/** How long a tap on the widget waits for what is saved on the phone (its tasks, its unread chats) before going by what is known. */
private const val HOME_WAIT_MS = 5_000L

private fun titleOf(s: app.talaria.api.SessionDto): String? = s.title?.takeIf { it.isNotBlank() } ?: s.preview?.take(60)?.takeIf { it.isNotBlank() }

/** Side by side with nothing open yet. */
@Composable
private fun ChatPlaceholder() {
    Box(Modifier.fillMaxSize().background(T.bg).testTag("chatPlaceholder"), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Text("Choose a chat, or start a new one.", color = T.text3, fontFamily = app.talaria.ui.theme.Inter, fontSize = 15.sp)
    }
}

package app.talaria.ui.project

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.SecondOpinion
import app.talaria.data.LocalProject
import app.talaria.data.ProjectChat
import app.talaria.data.chatKey
import app.talaria.ui.Navigator
import app.talaria.ui.Screen
import app.talaria.ui.chat.ChatScreen
import app.talaria.ui.chat.ProjectBeside
import app.talaria.ui.chat.rememberLowRoom
import app.talaria.ui.common.*
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** [given]: the text as it was when it opened; anything else is the owner's own, not thrown away without asking. */
internal data class PassPreview(val target: ProjectChat, val name: String, val address: String, val text: String, val given: String = text)

/** What is open over a project and not saved: kept by [AppGraph.projectBoxes], so it is still there after something opened over the project, while the app runs. */
internal class ProjectBox {
    var decisions by mutableStateOf<String?>(null)
    /** The decisions as they were when the box was opened. */
    var before by mutableStateOf("")
    var pass by mutableStateOf<PassPreview?>(null)
    /** Something of the owner's own is in it. */
    val edited: Boolean get() = pass?.let { it.text != it.given } ?: (decisions != null && decisions != before)
    fun shut() { if (pass != null) pass = null else decisions = null }
}

/**
 * [resolve] finds a linked chat's full session as the phone last saw it (its own model included), as opening a chat from a
 * notice does; null: only the saved id and title are known.
 */
@Composable
internal fun ProjectRoom(
    graph: AppGraph, screen: Screen.Project, resolve: suspend (agentId: String, sessionId: String) -> SessionDto?,
    onBack: () -> Unit, onChat: (String, SessionDto?, String?) -> Unit, onAgent: (String) -> Unit, onTasks: () -> Unit,
    /** The agent took a model picked in one of its chats: for that chat's row. */
    onModel: (agentId: String, sessionId: String, model: String) -> Unit,
) {
    val id = screen.id
    var projects by remember { mutableStateOf<List<LocalProject>?>(null) }
    var damaged by remember { mutableStateOf(false) }
    var readError by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        try { graph.store.projectShelf.collect { projects = it.projects; damaged = id in it.unreadable } }
        catch (_: java.io.IOException) { readError = true }
    }
    val project = projects?.firstOrNull { it.id == id }
    // Each chat keeps its own model: the room's chats start from their full sessions, not a bare id (review r1, blocker 2).
    val sessions by produceState<List<SessionDto>?>(null, project?.id) {
        value = project?.chats?.map { c -> resolve(c.agentId, c.sessionId)?.let { s -> if (s.title.isNullOrBlank()) s.copy(title = c.title) else s } ?: SessionDto(c.sessionId, title = c.title) }
    }
    if (project == null || sessions == null) {
        Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton("Projects", onBack)
            ProjectText(if (readError || damaged) "The project couldn't be read. Go back and try again." else if (projects == null || project != null) "Loading project…" else "This project is no longer available.")
        }
        return
    }
    ProjectChats(graph, project, sessions!!, screen, onBack, onChat, onAgent, onTasks, onModel)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ProjectChats(graph: AppGraph, project: LocalProject, sessions: List<SessionDto>, screen: Screen.Project, onBack: () -> Unit, onChat: (String, SessionDto?, String?) -> Unit, onAgent: (String) -> Unit, onTasks: () -> Unit, onModel: (String, String, String) -> Unit) {
    val agents by graph.agents.collectAsState()
    // The tab in view is kept on the room's screen, so coming back from an agent's settings or another chat returns to it.
    val pager = rememberPagerState(initialPage = screen.page) { 2 }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { screen.page = it } }
    // A waiting task of the other tab, opened from the tasks sheet (IDEA-6).
    LaunchedEffect(pager) { screen.chats = project.chats.map { it.agentId to it.sessionId }; snapshotFlow { screen.page }.collectLatest { if (it != pager.currentPage) pager.animateScrollToPage(it) } }
    // The keyboard takes the room's bottom: the decisions strip steps aside so the message box sits on the keyboard (review r1).
    val typing = WindowInsets.isImeVisible
    // On short landscape screens, the project header and tabs also step aside while typing so the composer stays visible above the keyboard.
    val compactChrome = typing && LocalConfiguration.current.screenHeightDp < 500
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val locked = LocalLocked.current
    val box = remember(project.id) { graph.projectBoxes.getOrPut(project.id) { ProjectBox() } }
    DisposableEffect(box) { onDispose { if (!box.edited) { box.pass = null; box.decisions = null } } }
    val decisions = box.decisions
    val pass = box.pass
    var discarding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val modalOpen = !locked && (decisions != null || pass != null)
    // Both models belong to this room, so changing pages retains typing and in-progress work.
    val children = remember(project.id) { Navigator(Screen.List).also { nav -> project.chats.forEachIndexed { i, c -> nav.push(Screen.Chat(c.agentId, sessions[i])) } } }
    DisposableEffect(children) { onDispose { children.closeAll() } }
    fun preview(from: Int, text: String) {
        if (locked) return
        val target = project.chats[1 - from]
        val a = agents.firstOrNull { it.id == target.agentId } ?: return
        box.pass = PassPreview(target, a.name, a.baseUrl, SecondOpinion.neutral(text))
    }
    fun nameOf(page: Int) = agents.firstOrNull { it.id == project.chats[page].agentId }?.name ?: "the other agent"
    fun modelOf(page: Int) = (children.stack[page + 1] as Screen.Chat).let { c -> children.modelFor(c) { ChatModel(graph, it, toaster, c.agentId, c.session).also { m -> m.onModel = onModel } } }
    /** Into the box of the chat at [page], below what is there or behind an answer begun there (then said), and over to it. This only edits a local draft: no run or session is created, steered or queued. */
    fun put(page: Int, text: String) {
        val to = project.chats[page]; val key = chatKey(to.agentId, to.sessionId)
        val there = graph.drafts[key].unsent
        graph.drafts.update(key) { it.copy(text = if (it.text.isBlank()) text else it.text + "\n\n" + text) }
        // DEC-10: a begun answer keeps the box until its question is closed.
        if (modelOf(page).answering != null) toaster.explain("${if (there) "Added below your other words there. They show" else "It's in the box, and shows"} once ${nameOf(page)}'s question is answered.")
        else if (there) toaster.show("Added below what was already in the box.")
        scope.launch { pager.animateScrollToPage(page) }
    }
    fun shut() { discarding = false; box.shut() }
    /** Back and Cancel: what was typed goes only once the owner says so. */
    fun leave() { if (saving) return; if (box.edited) discarding = true else shut() }
    BackHandler(enabled = modalOpen) { leave() }
    Box(Modifier.fillMaxSize().background(T.bg)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
                .then(if (modalOpen) Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false } else Modifier)
        ) {
            if (!compactChrome) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Projects", onBack)
                    Text(project.name, color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("projectHeader"))
                }
                Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    project.chats.forEachIndexed { index, chat ->
                        SelectChip(agents.firstOrNull { it.id == chat.agentId }?.name ?: "Unavailable agent", pager.currentPage == index,
                            { scope.launch { pager.animateScrollToPage(index) } }, role = Role.Tab, modifier = Modifier.weight(1f).testTag("projectTab-$index"))
                    }
                }
            }
            val wide = isWide(); val lowRoom = rememberLowRoom()
            HorizontalPager(pager, modifier = Modifier.weight(1f).testTag("projectPager"), key = { project.chats[it].agentId }) { page ->
                val chat = children.stack[page + 1] as Screen.Chat
                val model = modelOf(page)
                CompositionLocalProvider(LocalPassAcross provides if (page == pager.currentPage) PassAcross(nameOf(1 - page)) { text -> preview(page, text) } else null) {
                    // As wide as beside the chat list. Typed in with little height, the chat stands beside its box and needs the width.
                    val aside = lowRoom && model.ownWords.typedIn && model.mayStandBeside
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box((if (wide && !aside) Modifier.widthIn(max = READING_WIDTH) else Modifier).fillMaxSize()) {
                            ChatScreen(graph, model, screen = chat, lowRoom = lowRoom, onBack = onBack, backLabel = "Back to projects", onTasks = onTasks,
                                onNewChat = { a, text -> onChat(a, null, text) }, onEditAgent = onAgent,
                                onOpenSession = { a, s -> onChat(a, s, null) },
                                beside = ProjectBeside(project.name, project.chats[1 - page]) { text -> put(1 - page, text) },
                                coveredBeside = page != pager.currentPage || pass != null || decisions != null || removing)
                        }
                    }
                }
            }
            if (!typing) Column(Modifier.fillMaxWidth().background(T.surface).padding(horizontal = 12.dp, vertical = 6.dp).testTag("projectStrip"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Owner decisions", { box.before = project.decisions; box.decisions = project.decisions }, modifier = Modifier.weight(1f).testTag("projectDecisions"))
                    PillButton("Send to ${nameOf(1 - pager.currentPage)}…", { preview(pager.currentPage, "") }, modifier = Modifier.weight(1f).testTag("projectPass"))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(project.decisions.ifBlank { "Your decisions stay on this phone." }, color = T.text2, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { removing = true }) { Text("Remove project", color = T.text3, fontFamily = Inter) }
                }
            }
        }
        if (!locked) {
            decisions?.let { text ->
                ProjectModal(
                    title = "Owner decisions",
                    onDismiss = ::leave, onBeside = { if (!saving && !box.edited) shut() },
                    confirmLabel = "Save decisions",
                    confirmEnabled = !saving,
                    onConfirm = {
                        saving = true
                        scope.launch {
                            try { graph.store.setProjectDecisions(project.id, text); if (box.decisions == text) box.decisions = null else box.before = text } // typed on meanwhile: it stays open
                            catch (_: java.io.IOException) { toaster.show("Couldn't save your decisions. Try again.") }
                            finally { saving = false }
                        }
                    },
                    dismissEnabled = !saving,
                ) {
                    Text("Only on this phone. Neither agent receives these decisions automatically.", color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                    ProjectField("Your decisions", text, { box.decisions = it }, limit = DECISION_CHARS, fieldTag = "projectDecisionEdit", minHeight = 96.dp)
                }
            }
            pass?.let { p ->
                // The preview names and pins the exact destination. Editing/removing an agent while it is open invalidates it.
                val target = agents.firstOrNull { it.id == p.target.agentId && it.baseUrl == p.address && it.name == p.name }
                ProjectModal(
                    title = "Send to ${p.name}",
                    onDismiss = ::leave, onBeside = { if (!box.edited) shut() },
                    confirmLabel = "Add to other chat",
                    confirmEnabled = target != null && p.text.isNotBlank(),
                    onConfirm = {
                        if (box.pass !== p || graph.locked.value || graph.agents.value.none { it.id == p.target.agentId && it.baseUrl == p.address && it.name == p.name }) return@ProjectModal
                        val idx = project.chats.indexOf(p.target)
                        if (idx < 0) return@ProjectModal
                        box.pass = null
                        put(idx, p.text)
                    },
                ) {
                    Text("To ${p.name} · ${p.target.title.ifBlank { "Untitled chat" }}\n${p.address}", color = T.text, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Review what may leave this chat. Only this text is added to the other chat's box. Attachments, steps and owner decisions are left out. Selected file and web references stay plain text. Send it there when ready.", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp)
                    ProjectField("Text to pass", p.text, { box.pass = p.copy(text = it) }, fieldTag = "projectPassEdit", minHeight = 96.dp)
                    if (target == null) Text("The destination changed. Cancel and review it again.", color = T.fail, fontFamily = Inter, fontSize = 13.5.sp)
                }
            }
        }
    }
    if (modalOpen && discarding) ConfirmDialog("Discard your changes?", "What you typed here isn't kept.", "Discard", onConfirm = ::shut, onDismiss = { discarding = false }, destructive = true, dismiss = "Keep writing")
    if (!locked && removing) ConfirmDialog("Remove this project?", "The local link and owner decisions will be removed. Both chats stay with their agents.", "Remove", onConfirm = {
        if (!saving) {
            saving = true
            scope.launch {
                try { graph.store.removeProject(project.id); graph.projectBoxes.remove(project.id); onBack() }
                catch (_: java.io.IOException) { toaster.show("Couldn't remove the project. Try again.") }
                finally { saving = false }
            }
        }
    }, onDismiss = { removing = false }, destructive = true)
}

/**
 * In-window modal overlay so project editors stay behind the app lock and keep MainActivity's test tags and keyboard insets.
 * [onBeside]: a tap beside it, for touch only: a screen reader finds Cancel, not two buttons without a name.
 */
@Composable
private fun ProjectModal(
    title: String,
    onDismiss: () -> Unit,
    onBeside: () -> Unit,
    confirmLabel: String,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    dismissEnabled: Boolean = true,
    body: @Composable ColumnScope.() -> Unit,
) {
    val beside by rememberUpdatedState(onBeside)
    Box(
        Modifier.fillMaxSize().background(T.scrim)
            .pointerInput(Unit) { detectTapGestures { beside() } }
            .statusBarsPadding().navigationBarsPadding().imePadding().padding(20.dp)
            .semantics { isTraversalGroup = true },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(T.card).background(T.raised).border(1.dp, T.line, T.card)
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { paneTitle = title }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.semantics { heading() })
            Column(Modifier.weight(1f, fill = false).heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(enabled = dismissEnabled, onClick = onDismiss) { Text("Cancel", color = T.text2, fontFamily = Inter) }
                TextButton(enabled = confirmEnabled, onClick = onConfirm) {
                    Text(confirmLabel, color = if (confirmEnabled) T.gold else T.text3, fontFamily = Inter, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

package app.talaria.ui.project

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.data.LocalProject
import app.talaria.data.ProjectChat
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.Ico
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.list.rememberTimeLabel
import app.talaria.ui.list.ChatRow
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

@Composable
internal fun ProjectsScreen(graph: AppGraph, rows: List<ChatRow>, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val agents by graph.agents.collectAsState()
    var projects by remember { mutableStateOf<List<LocalProject>?>(null) }
    var unreadable by remember { mutableStateOf<List<String>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var making by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<List<ChatRow>>(emptyList()) }
    /** A third agent's chat was tapped while two are chosen. */
    var over by remember { mutableStateOf(false) }
    /** Agents whose whole list is shown. */
    var allOf by remember { mutableStateOf<Set<String>>(emptySet()) }
    var saving by remember { mutableStateOf(false) }
    /** The way out that was asked for while something was typed or chosen: it goes only once the owner says so. */
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    var removing by remember { mutableStateOf(false) }
    /** Counted up to read the projects again. */
    var again by remember { mutableIntStateOf(0) }
    val marks = remember(agents) { Signatures.of(agents) }
    val scope = rememberCoroutineScope()
    fun leave(out: () -> Unit) { if (saving) return; if (name.isNotBlank() || chosen.isNotEmpty()) leaving = out else out() }
    LaunchedEffect(again) {
        try { graph.store.projectShelf.collect { projects = it.projects; unreadable = it.unreadable; if (it.unreadable.isEmpty()) { error = null; removing = false } } }
        catch (_: java.io.IOException) { error = "Saved projects couldn't be read. Go back and try again." }
    }
    androidx.activity.compose.BackHandler(making && !LocalLocked.current) { leave { making = false } }
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PillButton("Back to chats", { if (making) leave(onBack) else onBack() })
        ProjectText(if (making) "New project" else "Projects", heading = true)
        if (!making) ProjectText("Two independent chats. Links and owner decisions stay on this phone. Nothing is shared automatically.")
        error?.let { ProjectText(it) }
        if (making) {
            ProjectField("Project name", name, { name = it }, limit = PROJECT_NAME_CHARS, fieldTag = "projectName", singleLine = true)
            ProjectText("Choose two chats on different agents. Only chats loaded on this phone are listed.")
            val face = app.talaria.ui.chat.rememberClockFace()
            val byAgent = rows.distinctBy { it.key }.groupBy { it.agent.id }.values.toList()
            if (byAgent.size < 2) {
                ProjectText("Load at least one chat on two different saved agents to create a project.")
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (chats in byAgent) {
                    val agent = chats.first().agent
                    item(key = "agent:${agent.id}") {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp).semantics(mergeDescendants = true) { heading() }.testTag("projectAgent-${agent.id}"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Signature(marks[agent.id], T.agent(agent.color), 12.dp)
                            Text(agent.name, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    // The first few of each, so the next agent's are near too; a chosen one is always among them.
                    val shown = if (agent.id in allOf) chats else chats.filterIndexed { i, r -> i < FIRST_CHATS || chosen.any { it.key == r.key } }
                    items(shown, key = { it.key }) { row -> PickRow(row, face, chosen.any { it.key == row.key }) {
                        over = false
                        chosen = when {
                            chosen.any { it.key == row.key } -> chosen.filterNot { it.key == row.key }
                            chosen.any { it.agent.id == agent.id } -> chosen.map { if (it.agent.id == agent.id) row else it } // one chat of each agent: this one instead
                            chosen.size < 2 -> chosen + row
                            else -> chosen.also { over = true }
                        }
                    } }
                    if (shown.size < chats.size) item(key = "more:${agent.id}") { PillButton("Show all ${chats.size} chats", { allOf = allOf + agent.id }, height = 48.dp) }
                }
            }
            ProjectText(when {
                over -> "Two chats at most. Tap one to take it out."
                chosen.isEmpty() -> "Choose two chats, one on each agent."
                chosen.size == 1 -> "Choose one more chat, on another agent."
                name.isBlank() -> "Give the project a name."
                else -> "Ready to create."
            }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("projectHint"))
            PillButton("Create project", {
                if (saving) return@PillButton // a second tap would make it twice
                saving = true
                scope.launch {
                    try {
                        val project = LocalProject(java.util.UUID.randomUUID().toString(), name.trim(), chosen.map { ProjectChat(it.agent.id, it.session.id, it.session.title.orEmpty()) })
                        graph.store.saveProject(project)
                        making = false
                        onOpen(project.id)
                    } catch (_: java.io.IOException) { error = "Couldn't save the project. Nothing was linked." }
                    catch (_: IllegalArgumentException) { error = "Choose two saved agents and give the project a name." }
                    finally { saving = false }
                }
            }, enabled = !saving && name.isNotBlank() && chosen.size == 2, modifier = Modifier.fillMaxWidth())
            PillButton("Cancel", { leave { making = false } })
        } else {
            val full = (projects?.size ?: 0) + unreadable.size >= 40
            PillButton("New project", { making = true; name = ""; chosen = emptyList(); over = false; allOf = emptySet(); error = null }, enabled = projects != null && !full)
            if (full) ProjectText("At most 40 projects. Remove one to add another.")
            if (projects == null && error == null) ProjectText("Loading projects…")
            // One damaged record doesn't hide the others: it is counted and can be removed (its chats stay with their agents).
            if (unreadable.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProjectText(if (unreadable.size == 1) "1 project couldn't be read." else "${unreadable.size} projects couldn't be read.", modifier = Modifier.weight(1f))
                PillButton("Remove", { removing = true }, enabled = !saving, modifier = Modifier.testTag("projectsUnreadableRemove"))
            }
            // Saved in the order they were last changed: the newest first.
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(projects.orEmpty().asReversed(), key = { it.id }) { p ->
                    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open project", role = Role.Button) { onOpen(p.id) }.padding(vertical = 12.dp)) {
                        ProjectText(p.name, heading = true)
                        ProjectText(p.chats.joinToString(" / ") { c -> agents.firstOrNull { it.id == c.agentId }?.name ?: "Unavailable agent" })
                    }
                }
            }
        }
    }
    leaving?.let { out -> ConfirmDialog("Discard your changes?", "The name and the chats you chose aren't kept.", "Discard", onConfirm = { leaving = null; out() }, onDismiss = { leaving = null }, destructive = true, dismiss = "Keep them") }
    if (removing) ConfirmDialog(
        if (unreadable.size == 1) "Remove this project?" else "Remove these projects?",
        "Your phone tries once more to read ${if (unreadable.size == 1) "it" else "them"}. What it still can't read is removed for good, with its owner decisions. The chats stay with their agents.", "Remove",
        onConfirm = {
            removing = false
            val gone = unreadable.toSet()
            saving = true; error = null
            scope.launch {
                try { graph.store.removeProjects(gone) } catch (_: java.io.IOException) { error = "Your phone couldn't check that just now. Nothing was removed. Try again." }
                finally { saving = false; again++ }
            }
        }, onDismiss = { removing = false }, destructive = true)
}

/** One chat to choose: whose it is and what it is called on one line, when it was last used below. */
@Composable
private fun PickRow(row: ChatRow, face: app.talaria.ui.chat.ClockFace, on: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(T.row).background(if (on) T.goldTint else T.surface, T.row).border(1.dp, if (on) T.gold else T.lineSoft, T.row)
            .toggleable(on, role = Role.Checkbox) { onPick() }.padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("${row.agent.name} · ${row.title}", color = T.text, fontFamily = Inter, fontSize = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(rememberTimeLabel(row.session.activityEpoch, face), color = T.text3, fontFamily = Inter, fontSize = 12.5.sp)
        }
        if (on) StrokeIcon(Ico.check, T.gold, 18.dp)
    }
}

/** For the question before a chat is deleted: the projects that go with it, by name (one that can't be read has none), or nothing. */
@Composable
internal fun projectsLostWith(graph: AppGraph, agentId: String?, sessionId: String?): String {
    fun List<ProjectChat>.linked() = any { it.agentId == agentId && it.sessionId == sessionId }
    val words by produceState("", agentId, sessionId) {
        try {
            graph.store.projectShelf.collect { shelf ->
                val names = shelf.projects.filter { it.chats.linked() }.map { "“${it.name}”" }
                value = when (names.size) {
                    0 -> ""
                    1 -> " The project ${names[0]} and its decisions go too."
                    else -> " The projects ${names.dropLast(1).joinToString(", ")} and ${names.last()} and their decisions go too."
                } + if (shelf.unreadableChats.linked()) " A project your phone can't read just now goes too, with its decisions." else ""
            }
        } catch (_: java.io.IOException) { value = " Your phone can't read your projects just now: any with this chat goes too." }
    }
    return words
}

/** What [app.talaria.data.ProjectRecords] takes. */
internal const val PROJECT_NAME_CHARS = 120
internal const val DECISION_CHARS = 4000
/** How many chats of each agent are listed at first. */
private const val FIRST_CHATS = 3

/** [limit]: an edit that would go over it isn't taken (cutting would drop its end), and that is said; near it, how much is used. */
@Composable
internal fun ProjectField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    fieldTag: String,
    limit: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    minHeight: Dp = 50.dp,
    /** Anything but plain text isn't corrected as words either. */
    keyboard: androidx.compose.ui.text.input.KeyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
) {
    var over by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = T.text3, fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Box(
            Modifier.fillMaxWidth().heightIn(min = minHeight).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { over = it.length > limit; if (!over) onChange(it) },
                singleLine = singleLine,
                keyboardOptions = if (keyboard == androidx.compose.ui.text.input.KeyboardType.Text) androidx.compose.foundation.text.KeyboardOptions.Default
                    else androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                maxLines = if (singleLine) 1 else 7,
                textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text),
                cursorBrush = SolidColor(T.gold),
                modifier = Modifier.fillMaxWidth().heightIn(min = if (singleLine) 24.dp else 72.dp).semantics { contentDescription = label }.testTag(fieldTag),
            )
        }
        if (over || value.length > limit - limit / 10)
            app.talaria.ui.common.Warning(if (over) "That would go over ${"%,d".format(limit)} characters, so it wasn't added." else "${"%,d".format(value.length)} of ${"%,d".format(limit)} characters",
                warns = over,
                modifier = Modifier.semantics { if (over) liveRegion = LiveRegionMode.Polite }.testTag("$fieldTag-limit"))
    }
}

@Composable
internal fun ProjectText(text: String, heading: Boolean = false, modifier: Modifier = Modifier) {
    Text(text, color = if (heading) T.heading else T.text2, fontFamily = Inter, fontSize = if (heading) 18.sp else 14.sp,
        fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal, modifier = if (heading) modifier.semantics { heading() } else modifier)
}

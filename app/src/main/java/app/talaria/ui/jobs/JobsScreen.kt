package app.talaria.ui.jobs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.talaria.AppGraph
import app.talaria.jobs.Job
import app.talaria.jobs.JobAction
import app.talaria.jobs.JobsModel
import app.talaria.jobs.JobsProblem
import app.talaria.jobs.ScheduleWords
import app.talaria.data.AgentConfig
import app.talaria.jobs.JobPlaces
import app.talaria.jobs.ListedJob
import app.talaria.jobs.bad
import app.talaria.jobs.failed
import app.talaria.jobs.health
import app.talaria.jobs.nextBrief
import app.talaria.jobs.quiet
import app.talaria.jobs.worked
import app.talaria.jobs.yours
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.SelectChip
import androidx.compose.foundation.selection.selectableGroup
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.DialogAnswers
import app.talaria.ui.common.FieldDialog
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import java.time.Instant
import kotlinx.coroutines.launch

/** §5.8: scheduled jobs for one agent or all agents. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobsScreen(
    graph: AppGraph, agentId: String?, onAsk: (agentId: String, prefill: String) -> Unit = { _, _ -> },
    /** The results of an agent's jobs. */ onResults: (agentId: String) -> Unit = {},
    onEditAgent: (agentId: String) -> Unit = {}, onBack: () -> Unit,
) {
    val agents by graph.agents.collectAsState()
    val toaster = LocalToaster.current
    // #110 / #151: opened from Chats (agentId == null) starts on All agents when 2+ agents exist;
    // opened for a specific agent starts focused on that agent. Each agent keeps its own model.
    var selectedAgent by androidx.compose.runtime.saveable.rememberSaveable(agentId) { mutableStateOf(agentId) }
    val activeAgentId = when {
        agents.size == 1 -> agents.single().id
        selectedAgent != null && agents.any { it.id == selectedAgent } -> selectedAgent
        else -> null
    }
    val showAll = activeAgentId == null && agents.size > 1
    val focusedId = activeAgentId ?: agentId
    val name = agents.firstOrNull { it.id == focusedId }?.name ?: "The agent"
    // Shared: an action on its way is still known when the screen is left and opened again.
    val model = remember(focusedId, agents.firstOrNull { it.id == focusedId }) { focusedId?.let { graph.jobs(it) } }
    // Null: no usable address. Among all agents it is still said, not left out.
    val models: List<Pair<AgentConfig, JobsModel?>> = remember(agents, focusedId, model, showAll) {
        if (showAll) agents.map { a -> a to graph.jobs(a.id) }
        else listOfNotNull(agents.firstOrNull { it.id == focusedId }?.let { a -> model?.let { a to it } })
    }
    val inView = models.mapNotNull { it.second }
    /** The agent and job that may be deleted, as it was when asked. */
    var confirmDelete by remember(agentId) { mutableStateOf<Pair<String, Job>?>(null) }
    /** The agent and job whose Run now is being asked about. */
    var confirmRun by remember(agentId) { mutableStateOf<Pair<String, String>?>(null) }
    /** One more each time the owner refreshes: only then, and as the screen opens, are the jobs put in order again (OUT-8). */
    var round by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val refresh = { round++; inView.forEach { it.load() } }
    LifecycleResumeEffect(inView) {
        inView.forEach { m -> m.say = { toaster.show(it) }; m.explain = { toaster.explain(it) }; m.load() }
        onPauseOrDispose { }
    }
    /** Where each list was, while a job is written over it. */
    val kept = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // #159: the job being written stays in front until it's saved or let go, also after a task's notice led away from here.
    // One whose agent has been removed has nowhere to go.
    val form = graph.jobForms.open?.takeIf { f -> f.base == null && f.lostAt == null || agents.any { it.id == f.agentId } }
    if (form != null) { JobFormScreen(graph, form, onAway = onBack); return }
    // OUT-2: what is listed here has been seen: Chats no longer says it failed. Not from behind the lock. In the app's scope:
    // going back at once doesn't undo it.
    val locked = app.talaria.ui.common.LocalLocked.current
    val listed = models.map { it.first.id }
    LaunchedEffect(listed, locked) { if (!locked) graph.scope.launch { graph.failedJobs.opened(listed) } }
    models.forEach { (a, m) -> androidx.compose.runtime.key(a.id) { LaunchedEffect(m, m?.readAt, locked) { if (!locked && m?.readAt != null) m.jobs.orEmpty().let { graph.scope.launch { graph.failedJobs.shown(a.id, it) } } } } }
    if (!showAll && model == null && (agents.size < 2 || focusedId == null || agents.none { it.id == focusedId })) { // removed, or no usable address and nothing else to see
        Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().padding(8.dp)) {
            IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text(problemWords(JobsProblem.Offline, name), color = T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.padding(12.dp).testTag("jobsProblem"))
        }
        return
    }

    val newJob: () -> Unit = { graph.jobForms.new(if (showAll) null else focusedId, agents.map { it.id }) }
    val marks = remember(agents) { Signatures.of(agents) }
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("Scheduled", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                Text(if (showAll) "All agents" else name, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (inView.any(::canMake) && app.talaria.ui.roomAcross() >= 350) NewJob(newJob)
            if (inView.any { it.loading }) Box(Modifier.padding(14.dp)) { Spinner(T.text3, 16.dp) }
            else IconTap(onClick = refresh, label = "Refresh") { StrokeIcon(Ico.retry, T.text2, 19.dp) }
        }
        // Single-row horizontally scrollable filter strip so many or long agent names never squeeze the jobs list.
        if (agents.size > 1) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
                .padding(horizontal = 16.dp, vertical = 4.dp).testTag("jobsFilters"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (agentId != null) {
                val originName = agents.firstOrNull { it.id == agentId }?.name ?: name
                SelectChip(originName, !showAll, { selectedAgent = agentId }, height = 48.dp, leading = { agents.firstOrNull { it.id == agentId }?.let { Signature(marks[it.id], T.agent(it.color), 11.dp) } }, maxLines = 1, modifier = Modifier.widthIn(max = 240.dp).testTag("jobsOne"))
                SelectChip("All agents", showAll, { selectedAgent = null }, height = 48.dp, maxLines = 1, modifier = Modifier.testTag("jobsAll"))
            } else {
                SelectChip("All agents", showAll, { selectedAgent = null }, height = 48.dp, maxLines = 1, modifier = Modifier.testTag("jobsAll"))
                agents.forEach { a ->
                    SelectChip(a.name, activeAgentId == a.id, { selectedAgent = a.id }, height = 48.dp, leading = { Signature(marks[a.id], T.agent(a.color), 11.dp) }, maxLines = 1, modifier = Modifier.widthIn(max = 240.dp).testTag("jobsAgent-${a.id}"))
                }
            }
        }
        val lists: @Composable (List<Pair<Whose, JobsModel?>>) -> Unit = { of ->
            JobsList(of, showAll, round, refresh, onRun = { a, j -> confirmRun = a to j.id }, onNew = newJob, onEdit = graph.jobForms::edit, onDelete = { a, j -> confirmDelete = a to j }, onAsk = onAsk, onResults = onResults, onEditAgent = onEditAgent, modifier = Modifier.weight(1f))
        }
        if (showAll) kept.SaveableStateProvider("all") { lists(models.map { (a, m) -> Whose(a.id, a.name, marks[a.id], T.agent(a.color)) to m }) }
        else if (model != null && focusedId != null) kept.SaveableStateProvider("one:$focusedId") { lists(listOf(Whose(focusedId, name) to model)) }
        else Text(problemWords(JobsProblem.Offline, name), color = T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.padding(20.dp).testTag("jobsProblem"))
    }
    // The note lives here, not in the dialog: the app lock hides the dialog, and the note written before it must still be there after.
    val runNote = androidx.compose.runtime.saveable.rememberSaveable(confirmRun) { mutableStateOf("") }
    val writingNote = androidx.compose.runtime.saveable.rememberSaveable(confirmRun) { mutableStateOf(false) }
    confirmRun?.let { (aid, id) ->
        // What the list says now, not when the button was tapped; the model reads it once more before anything is sent.
        val m = models.firstOrNull { it.first.id == aid }?.second
        val j = m?.jobs?.firstOrNull { it.id == id }
        if (j == null || !m.canRun(j)) { confirmRun = null; return@let }
        RunNowDialog("Run “${j.name}” now?", "It starts on ${models.firstOrNull { it.first.id == aid }?.first?.name ?: name} within a minute and does real work. Its schedule doesn't change.",
            runNote, writingNote, onConfirm = { note -> confirmRun = null; m.act(j, JobAction.RunNow, note = note) }, onDismiss = { confirmRun = null })
    }
    confirmDelete?.let { (aid, j) ->
        val m = models.firstOrNull { it.first.id == aid }?.second
        val shown = m?.jobs?.firstOrNull { it.id == j.id }
        if (m == null || shown == null) { confirmDelete = null; return@let }
        ConfirmDialog("Delete this job?", "“${j.name}” and the results saved for it on ${models.first { it.first.id == aid }.first.name}'s computer are deleted for good. " +
            (if (shown.running) "It's running now, and that run is stopped. " else "") + (if (shown.queued) "A run of it is waiting, and won't start. " else "") + "This can't be undone.", "Delete",
            onConfirm = { confirmDelete = null; m.delete(j) }, onDismiss = { confirmDelete = null }, destructive = true)
    }
    inView.forEach { m ->
        m.confirmResume?.let { (id, due) ->
            val j = m.jobs?.firstOrNull { it.id == id } ?: return@let
            ConfirmDialog("Resume this job?", "“${j.name}” has a run waiting that was due ${ScheduleWords.moment(due)}. Resuming may start it on ${models.firstOrNull { it.second === m }?.first?.name ?: name} straight away.", "Resume",
                onConfirm = { m.act(j, JobAction.Resume, confirmedDue = due) }, onDismiss = { m.dismissResume() })
        }
    }
}

/** Whose jobs: [mark] and [color] tell it beside the name, among all agents. */
private class Whose(val id: String, val name: String, val mark: Mark? = null, val color: Color = Color.Unspecified)

/**
 * §5.8, OUT-3: the jobs of one agent, or of [all] of them, two lines each. First what couldn't be read (none of its jobs is
 * made up), then how many failed, are on and are paused, and when that was read; then the jobs, in the order and the places
 * [JobPlaces] gives them. Paused and finished ones are in a closed group at the end. Each row acts on its own agent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JobsList(
    models: List<Pair<Whose, JobsModel?>>, all: Boolean, round: Int, onRefresh: () -> Unit, onRun: (String, Job) -> Unit, onNew: () -> Unit,
    onEdit: (String, Job) -> Unit, onDelete: (String, Job) -> Unit, onAsk: (String, String) -> Unit, onResults: (String) -> Unit,
    onEditAgent: (String) -> Unit, modifier: Modifier,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current
    // Read again whenever an answer comes in.
    val noTailscale = remember(models.map { (_, m) -> m?.problem to m?.loading }) { models.any { (_, m) -> m?.problem == JobsProblem.Offline } && app.talaria.Tailscale.off(ctx) }
    val places = androidx.compose.runtime.saveable.rememberSaveable(saver = JobPlaces.Saver) { JobPlaces() }
    var groupOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val owners = models.associateBy { it.first.id }
    val entries = models.flatMap { (a, m) -> ListedJob.of(a.id, a.name, m?.jobs.orEmpty()) }
    val placed = places.arrange(entries, models.mapNotNull { (a, m) -> m?.let { a.id to it.readAt } }.toMap(), models.mapNotNullTo(HashSet()) { (a, m) -> a.id.takeIf { m?.acting == true } }, round)
    val quiet = placed.rest.filter { it.job.quiet }
    val read = models.mapNotNull { it.second }.filter { it.jobs != null }
    PullToRefreshBox(isRefreshing = read.any { it.loading }, onRefresh = onRefresh, modifier = modifier) {
        LazyColumn(Modifier.fillMaxSize().testTag("jobList"), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (read.any(::canMake)) item("new") { if (app.talaria.ui.roomAcross() < 350) NewJob(onNew, Modifier.padding(start = 20.dp, top = 6.dp)) }
            // One button for them all, above who can't be reached; each still says it.
            if (all && noTailscale) item("tailscale") { PillButton(app.talaria.Tailscale.OPEN, { app.talaria.Tailscale.openOr(ctx, toaster) }, height = 48.dp, filled = true, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).testTag("openTailscale")) }
            if (all) items(models.filter { (_, m) -> m == null || m.problem != null || m.readAt == null }.sortedBy { (_, m) -> m != null && m.problem == null }, key = { "status:${it.first.id}" }) { (a, m) ->
                val p = if (m == null) JobsProblem.Offline else m.problem
                Column(Modifier.padding(horizontal = 20.dp, vertical = 5.dp)) {
                    app.talaria.ui.common.Warning(if (p == null) "${a.name}: checking…" else problemWords(p, a.name, noTailscale && m != null) + (m?.readAt?.let { " Showing what it said ${ScheduleWords.moment(it)}." } ?: ""),
                        warns = p != null, fontSize = 13.5.sp, lineHeight = 19.sp,
                        modifier = Modifier.testTag("agentStatus-${a.id}").semantics { liveRegion = LiveRegionMode.Polite })
                    if (p == JobsProblem.KeyRejected) PillButton("Edit ${a.name}", { onEditAgent(a.id) }, height = 48.dp, modifier = Modifier.padding(top = 8.dp).testTag("editAgent-${a.id}"))
                }
            }
            else models.forEach { (a, model) -> model?.problem?.let { p ->
                item("problem") {
                    val jobs = model.jobs
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = if (jobs == null) 24.dp else 6.dp).testTag("jobsProblem"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (jobs == null) Text(problemWords(p, a.name, noTailscale), color = T.text2, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp)
                        else app.talaria.ui.common.Warning(problemWords(p, a.name, noTailscale), fontSize = 13.5.sp, lineHeight = 22.sp)
                        if (jobs != null) Text("Showing what it said ${model.readAt?.let { ScheduleWords.moment(it) }}.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                        if (noTailscale) PillButton(app.talaria.Tailscale.OPEN, { app.talaria.Tailscale.openOr(ctx, toaster) }, height = 48.dp, filled = true, modifier = Modifier.testTag("openTailscale"))
                        if (p == JobsProblem.KeyRejected) PillButton("Edit agent", { onEditAgent(a.id) }, height = 48.dp, filled = true, modifier = Modifier.testTag("editAgent-${a.id}"))
                        if (p != JobsProblem.NoScheduler) PillButton("Try again", { model.load() }, height = 48.dp)
                    }
                }
            } }
            if (read.any { it.notesUnreadable }) item("notes") {
                app.talaria.ui.common.Warning("Your phone couldn't read whether a run was asked for before, so Run now is off, and no new job is made. Refresh to try again.", Modifier.padding(horizontal = 20.dp, vertical = 6.dp).testTag("notesUnreadable"))
            }
            if (entries.isNotEmpty()) item("summary") { Summary(entries.map { it.job }, read) }
            else if (models.all { (_, m) -> m?.jobs != null } && (all || models.all { (_, m) -> m?.problem == null })) item("none") {
                Text(if (all) "No agent has scheduled jobs." else "${models.firstOrNull()?.first?.name ?: "The agent"} has no scheduled jobs.", color = T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp).testTag("noJobs"))
            } else if (!all && models.any { (_, m) -> m != null && m.jobs == null && m.problem == null }) item("loading") {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { Spinner(T.text3, 18.dp) }
            }
            fun rows(of: List<ListedJob>) = items(of, key = { "job:${it.key}" }) { e ->
                val (a, model) = owners.getValue(e.agentId); val j = e.job; val m = model!!
                Box(if (all) Modifier.testTag("allJob-${a.id}-${j.id}") else Modifier) {
                    JobRow(j, m, a, all, onPause = { m.act(j, JobAction.Pause) }, onResume = { m.act(j, JobAction.Resume) }, onRun = { onRun(a.id, j) },
                        onEdit = { onEdit(a.id, j) }, onDelete = { onDelete(a.id, j) }, onAsk = { text -> onAsk(a.id, text) }, onResults = { onResults(a.id) })
                }
            }
            rows(placed.main)
            if (quiet.isNotEmpty()) item("group") { QuietGroup(quiet.map { it.job }, groupOpen) { groupOpen = !groupOpen } }
            // One resumed while this is open keeps its place here, and isn't hidden with the rest.
            rows(if (groupOpen) placed.rest else placed.rest.filter { !it.job.quiet })
        }
    }
}

/** "1 failed · 5 on · 12 paused", and when that was read: the oldest answer among them. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Summary(jobs: List<Job>, read: List<JobsModel>) {
    val failed = jobs.count { it.bad }
    val rest = listOf("on" to jobs.count { !it.bad && !it.paused && !it.finished }, "paused" to jobs.count { !it.bad && it.paused }, "finished" to jobs.count { !it.bad && it.finished }).filter { it.second > 0 }.map { (w, n) -> "$n $w" }
    val counts = androidx.compose.ui.text.buildAnnotatedString {
        if (failed > 0) { pushStyle(androidx.compose.ui.text.SpanStyle(color = T.fail, fontWeight = FontWeight.SemiBold)); append("$failed failed"); pop(); if (rest.isNotEmpty()) append(" · ") }
        append(rest.joinToString(" · "))
    }
    val at = read.filter { it.problem == null }.mapNotNull { it.readAt }.minOrNull()
    val checking = read.any { it.loading && it.problem == null }
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("jobsSummary"),
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(counts, color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("jobsCounts"))
        // a list read earlier is never passed off as what the agent says now
        if (checking) Text("checking…", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.testTag("checking"))
        else if (at != null) Text("checked ${ScheduleWords.soon(at)}", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.testTag("jobsChecked"))
    }
}

/** "Paused (12)": the jobs that do nothing for now, closed until a tap. */
@Composable
private fun QuietGroup(jobs: List<Job>, open: Boolean, onToggle: () -> Unit) = Column {
    Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
    val words = if (jobs.all { it.finished }) "Finished" else if (jobs.any { it.finished }) "Paused and finished" else "Paused"
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClickLabel = if (open) "Hide them" else "Show them", onClick = onToggle)
        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.padding(horizontal = 20.dp, vertical = 12.dp).testTag("pausedGroup"), verticalAlignment = Alignment.CenterVertically) {
        Text("$words (${jobs.size})", color = T.text, fontFamily = Inter, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).testTag("pausedGroupName"))
        StrokeIcon(if (open) Ico.chevronDown else Ico.chevronRight, T.text3, 18.dp)
    }
}

/** Its scheduler has answered: a job can be made there. */
private fun canMake(m: JobsModel) = m.jobs != null && m.problem != JobsProblem.NoScheduler

/** In the top bar where there's room, else above the list. */
@Composable
private fun NewJob(onNew: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.heightIn(min = 48.dp).clip(T.chip).border(1.dp, T.lineTap, T.chip).clickable(role = Role.Button, onClick = onNew).padding(horizontal = 14.dp).testTag("newJob"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    StrokeIcon(Ico.plus, T.text2, 14.dp)
    Text("New job", color = T.text, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium)
}

fun problemWords(p: JobsProblem, agent: String, tailscaleOff: Boolean = false): String = when (p) {
    JobsProblem.NoScheduler -> "$agent has no scheduler. This Hermes doesn't offer scheduled jobs to the app."
    JobsProblem.Offline -> if (tailscaleOff) app.talaria.Tailscale.words(agent) else "Can't reach $agent. Is Tailscale on?"
    JobsProblem.KeyRejected -> "$agent rejected the key. Check it in the agent's settings."
    JobsProblem.KeyUnreadable -> "Couldn't read $agent's key on this phone. Try again."
    JobsProblem.Restarting -> "$agent is restarting. Try again in a moment."
    JobsProblem.Other -> "$agent couldn't list its jobs. Try again in a moment."
}

/** Two lines: its name and how it's doing, then when it runs. A tap opens the rest under it; nothing is done to the job by that. */
@Composable
private fun JobRow(
    j: Job, model: JobsModel, whose: Whose, all: Boolean, onPause: () -> Unit, onResume: () -> Unit, onRun: () -> Unit,
    onEdit: () -> Unit, onDelete: () -> Unit, onAsk: (String) -> Unit, onResults: () -> Unit,
) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val now = Instant.now()
    Column(Modifier.fillMaxWidth().testTag("job-${j.id}")) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
        Column(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Close it" else "Show its last run and what you can do", onClick = { open = !open })
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 12.dp).testTag("open-${j.id}"),
        ) {
            val health = j.health(now)
            val name = @Composable { m: Modifier -> Text(j.name, color = T.text, fontFamily = Inter, fontSize = 15.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = if (open) 6 else 2, overflow = TextOverflow.Ellipsis, modifier = m.testTag("name-${j.id}")) }
            val state = @Composable { m: Modifier -> Text(health.words, color = if (health.bad) T.fail else if (health.good) T.ok else if (j.running) T.text2 else T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium,
                textAlign = if (m === Modifier) androidx.compose.ui.text.style.TextAlign.Start else androidx.compose.ui.text.style.TextAlign.End, modifier = m.testTag("state-${j.id}")) }
            // Side by side only where both can be read; else the state goes below the name.
            if (app.talaria.ui.roomAcross() >= 340) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { name(Modifier.weight(1f)); state(Modifier.widthIn(max = 170.dp)) }
            else { name(Modifier); state(Modifier) }
            // Opened, its schedule and next run are said in full below.
            val sub = listOfNotNull(whose.name.takeIf { all }, j.scheduleBrief().takeIf { !open }, j.nextBrief(now)?.takeIf { !open }).joinToString(" · ")
            if (sub.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (all) Signature(whose.mark, whose.color, 10.dp, Modifier.padding(top = 5.dp))
                Text(sub, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 20.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("when-${j.id}"))
            }
        }
        // #54: why it failed is the agent's to say: a new chat with the question in the box, for the owner to send.
        question(j)?.let { q -> PillButton("Ask ${whose.name} why", { onAsk(q) }, height = 48.dp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp).testTag("ask-${j.id}")) }
        if (open) JobDetails(j, model, onPause, onResume, onRun, onEdit, onDelete, onResults)
    }
}

@Composable
private fun JobDetails(
    j: Job, model: JobsModel, onPause: () -> Unit, onResume: () -> Unit, onRun: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onResults: () -> Unit,
) {
    var full by remember(j.id) { mutableStateOf(false) }
    var all by remember(j.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 14.dp).testTag("details-${j.id}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(j.scheduleShown(), color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("schedule-${j.id}"))
        // #54: what it does, two lines until a tap.
        j.instructions?.let { what ->
            Text(what, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, maxLines = if (all) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(T.small).clickable(role = Role.Button, onClickLabel = if (all) "Show less" else "Show all of what it does") { all = !all }
                    .semantics { stateDescription = if (all) "Expanded" else "Collapsed" }.testTag("instructions-${j.id}"))
        }
        if (j.paused && j.missedRun(Instant.now())) Text("A run was due ${j.nextRun?.let { ScheduleWords.moment(it) }}. Resuming may start it.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        if (j.running && j.bad) Text("Running now", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp)
        Text(nextWords(j), color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.testTag("next-${j.id}"))
        Text(lastWords(j), color = if (j.failed) T.fail else T.text3, fontFamily = Inter, fontSize = 13.5.sp)
        // 1.10.0: "Last run": a tap shows when the run started and how it went, and its delivery apart from that.
        var receipt by remember(j.id) { mutableStateOf(false) }
        val receiptWords = j.receipt?.words()
        val started = j.receipt?.startedAt?.let { "Started ${ScheduleWords.moment(it)}" }
        if (receiptWords != null || started != null) {
            Text("Last run", color = T.gold, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.heightIn(min = 44.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = if (receipt) "Hide the last run" else "Show the last run") { receipt = !receipt }
                    .semantics { stateDescription = if (receipt) "Expanded" else "Collapsed" }.wrapContentHeight().padding(end = 12.dp).testTag("lastRun-${j.id}"))
            if (receipt) Column(Modifier.fillMaxWidth().background(T.bg, T.small).padding(10.dp).testTag("receipt-${j.id}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                started?.let { Text(it, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp) }
                receiptWords?.let { Text(it, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp) }
            }
        }
        (j.lastError ?: j.deliveryError?.let { "Couldn't deliver the result: $it" })?.takeIf { j.failed || j.deliveryError != null }?.let { e ->
            Text(e, color = T.text2, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, maxLines = if (full) 40 else 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(T.small).clickable(role = Role.Button, onClickLabel = if (full) "Show less" else "Show all of the error") { full = !full }
                    .semantics { stateDescription = if (full) "Expanded" else "Collapsed" }.background(T.errorBg, T.small).padding(10.dp).testTag("error-${j.id}"))
        }
        if (j.paused) j.pausedReason?.let { Text("Paused: $it", color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        if (model.holding(j.id) && model.busy(j.id) == null) app.talaria.ui.common.Warning("Run now was asked for just now. It's offered again in a few minutes.", Modifier.testTag("held-${j.id}"))
        else if (!j.paused && !j.finished && !j.running && !j.queued && j.dueSoon(Instant.now()) && !j.overdue(Instant.now())) Text("About to run by itself, so Run now is off.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        if (model.unsure(j.id) && model.busy(j.id) == null) app.talaria.ui.common.Warning("Not sure the last change went through. Refresh to see.", Modifier.testTag("unsure-${j.id}"))
        // All its agent's, not only this job's: Hermes doesn't say which job a run belongs to. It keeps no chat of a job that only runs a script.
        if (j.lastRun != null && !j.def.scriptOnly)
            PillButton("Job results", onResults, height = 48.dp, modifier = Modifier.padding(top = 4.dp).testTag("results-${j.id}"))
        if (j.actionable) ButtonRow(Modifier.padding(top = 4.dp), 8.dp) {
            val on = model.canAct(j)
            if (j.finished) Unit // over: it can only be deleted
            else if (j.paused) PillButton(if (model.busy(j.id) == JobAction.Resume) "Resuming…" else "Resume", onResume, height = 44.dp, enabled = on, modifier = Modifier.testTag("resume-${j.id}"))
            else PillButton(if (model.busy(j.id) == JobAction.Pause) "Pausing…" else "Pause", onPause, height = 44.dp, enabled = on, modifier = Modifier.testTag("pause-${j.id}"))
            // Not for a paused job: on these Hermes versions running it would also turn its schedule back on.
            if (!j.paused && !j.finished) PillButton(if (model.busy(j.id) == JobAction.RunNow) "Asking…" else "Run now", onRun, height = 44.dp, enabled = model.canRun(j), modifier = Modifier.testTag("run-${j.id}"))
            if (!j.finished) PillButton(if (model.busy(j.id) == JobAction.Save) "Saving…" else "Edit", onEdit, height = 48.dp, enabled = on, modifier = Modifier.testTag("edit-${j.id}"))
            PillButton(if (model.busy(j.id) == JobAction.Delete) "Deleting…" else "Delete", onDelete, height = 48.dp, enabled = on, modifier = Modifier.testTag("delete-${j.id}"))
        }
    }
}

private fun nextWords(j: Job) = when {
    j.finished -> "No next run"
    j.paused -> "No next run while paused"
    j.queued -> "A run was asked for; its schedule stays as it is"
    j.nextRun == null -> "Next run unknown"
    j.overdue(Instant.now()) -> "Was due ${ScheduleWords.near(j.nextRun)}${j.yours()}. It hasn't started, as far as this list shows, so Run now is off."
    else -> "Next: ${ScheduleWords.near(j.nextRun)}${j.yours()}"
}

/** An error longer than this goes in the question shortened: the agent can read its job's whole record. */
private const val ASK_ERROR_CHARS = 600

/**
 * #54: what to ask the agent about a job's last run, or nothing. Each outcome its own question, with its own error only:
 * failed (its run's error), ran but its result not delivered (the delivery's error), or not recorded at all.
 */
private fun question(j: Job): String? {
    // What the job said, and its name, are the outside world's words (a page it watched, what made the job): made safe for the box.
    fun said(e: String?) = e?.let { val cut = app.talaria.history.StepOutput.clip(it, ASK_ERROR_CHARS); " It said: $cut" + if (cut.length < it.length) "…" else "" } ?: ""
    val outcome = j.lastStatus
    return when {
        outcome == "delivery_failed" || ((outcome == null || j.worked) && j.deliveryError != null) ->
            "Why couldn't the result of the scheduled job “${j.name}” be delivered?" + said(j.deliveryError)
        outcome == "unknown" -> "What happened to the scheduled job “${j.name}”? Its last run's outcome wasn't recorded." + said(j.lastError)
        j.failed -> "Why did the scheduled job “${j.name}” fail?" + said(j.lastError) // any failure Hermes names
        else -> null
    }?.let { app.talaria.Share.defuse(it) } // last: nothing after it can put an `@` word together again
}

private fun lastWords(j: Job): String {
    val at = j.lastRun?.let { " " + ScheduleWords.moment(it) } ?: ""
    if (j.worked) return "Last:$at · worked"
    return when (j.lastStatus) {
        null -> if (j.lastRun == null) "Hasn't run yet" else "Last:$at"
        "delivery_failed" -> "Last:$at · ran, but its result couldn't be delivered"
        "delivery_queued" -> "Last:$at · ran, sending its result"
        "error", "failed" -> "Last:$at · failed"
        "cancelled" -> "Last:$at · stopped"
        "missed" -> "Last:$at · missed"
        "claimed", "running" -> "Last:$at · running"
        else -> "Last:$at · ${j.lastStatus.replace('_', ' ')}"
    }
}

/** "Run “…” now?", with an optional note for this one run (#54): it goes with the request, and the job's own words stay. */
@Composable
private fun RunNowDialog(title: String, text: String, noteState: MutableState<String>, writingState: MutableState<Boolean>, onConfirm: (note: String?) -> Unit, onDismiss: () -> Unit) {
    if (app.talaria.ui.common.LocalLocked.current) return
    var note by noteState
    var writing by writingState
    var over by remember { mutableStateOf(false) }
    // Not an AlertDialog: at large text the keyboard covered Run now there, and nothing in it could be moved (#216).
    FieldDialog(title, onDismiss) {
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 15.sp)
        // The field only when asked for: most runs need no note.
        if (!writing) Text("Add a note for this run", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.clip(T.small).clickable(role = Role.Button) { writing = true }.padding(vertical = 8.dp).testTag("addRunNote"))
        else Box(Modifier.fillMaxWidth().heightIn(min = 50.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (note.isEmpty()) Text("A note for this run (optional, up to 1,000 characters)", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp)
            androidx.compose.foundation.text.BasicTextField(
                // An edit that would go over the limit isn't taken: cutting would drop the note's end, which may be what matters most.
                note, { over = it.length > NOTE_CHARS; if (!over) note = it },
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = androidx.compose.ui.graphics.SolidColor(T.gold),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "A note for this run" }.testTag("runNote"),
            )
        }
        // Near the limit, how much is left; past it, why the last edit wasn't taken.
        if (writing && (over || note.length > NOTE_CHARS - 100))
            app.talaria.ui.common.Warning(if (over) "That would go over 1,000 characters, so it wasn't added." else "${String.format(java.util.Locale.US, "%,d", note.length)} of 1,000 characters",
                warns = over,
                modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }.testTag("runNoteLimit"))
        DialogAnswers("Run now", { onConfirm(note.trim().ifBlank { null }) }, onDismiss)
    }
}

/** A note longer than this isn't taken: Hermes checks a run's note as it checks a job's words. */
private const val NOTE_CHARS = 1000

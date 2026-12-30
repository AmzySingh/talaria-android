package app.talaria.ui.jobs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.jobs.Job
import app.talaria.jobs.JobDef
import app.talaria.jobs.JobForm
import app.talaria.jobs.JobText
import app.talaria.jobs.JobWhen
import app.talaria.jobs.ScheduleWords
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.project.ProjectField
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** §5.8 (#159): a new job, or [f]'s own. What is typed is the app's ([app.talaria.jobs.JobForms]). [onAway] leaves the screen with a save on its way. */
@Composable
internal fun JobFormScreen(graph: AppGraph, f: JobForm, onAway: () -> Unit) {
    val agents by graph.agents.collectAsState()
    val toaster = LocalToaster.current
    val agent = agents.firstOrNull { it.id == f.agentId }
    val model = remember(agent) { agent?.let { graph.jobs(it.id) } }
    val base = f.base; val t = f.text
    val who = agent?.name ?: "the agent"
    var leaving by remember(f) { mutableStateOf(false) }
    val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
    val scroll = rememberScrollState()
    fun edit(change: JobText.() -> JobText) { if (!f.saving) { f.text = f.text.change(); if (f.newer == null) f.clearProblem() } }
    fun leave() { if (f.saving) onAway() else if (f.dirty) leaving = true else graph.jobForms.open = null }
    DisposableEffect(f, model) {
        f.shown = true
        model?.let { m -> m.say = { toaster.show(it) }; m.explain = { toaster.explain(it) } }
        onDispose { f.shown = false }
    }
    BackHandler(enabled = !LocalLocked.current) { leave() }
    LaunchedEffect(f.problem) { if (f.problem != null) { withFrameNanos { }; scroll.scrollTo(Int.MAX_VALUE) } } // it is said above Save, at the end

    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = ::leave, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text(if (base == null) "New job" else "Edit job", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                if (agent != null) Text("On ${agent.name}", color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 24.dp).testTag("jobForm"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            f.lostAt?.let { Words("This may already have been made on ${f.lostOn}, ${ScheduleWords.moment(it)}. Look at the list before you save it again.", warns = true, tag = "jobMayExist") }
            // One that may have been made stays with its agent: on another it would be a second job.
            if (base == null && f.lostAt == null && (agents.size > 1 || agent == null)) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionLabel("Agent", Modifier.padding(horizontal = 4.dp))
                ButtonRow(Modifier.selectableGroup()) {
                    agents.forEach { a -> SelectChip(a.name, a.id == f.agentId, {
                        // Its skills are the other agent's: they go.
                        if (a.id != f.agentId) edit { f.agentId = a.id; copy(skills = emptyList()) }
                    }, height = 48.dp, leading = { app.talaria.ui.common.Signature(marks[a.id], T.agent(a.color), 11.dp) }, modifier = Modifier.testTag("formAgent-${a.id}")) }
                }
            }
            // Longer than Hermes takes from the app, made elsewhere: it can still be shortened.
            ProjectField("Name", t.name, { edit { copy(name = it) } }, "jobName", maxOf(JobText.NAME_CHARS, f.first.name.length), singleLine = true)
            if (base?.def?.scriptOnly == true) Words("It only runs a script${base.def.script?.let { " ($it)" } ?: ""}, so there is nothing to write here about what it should do.")
            else ProjectField("What it should do", t.prompt, { edit { copy(prompt = it) } }, "jobPrompt", maxOf(JobText.PROMPT_CHARS, f.first.prompt.length))
            When(t, who, base?.def?.timezone, moved = base == null || !t.sameWhen(f.first), ::edit)
            if (!t.oneOff) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ProjectField("How many times (optional)", t.times, { v -> edit { copy(times = v.filter(Char::isDigit)) } }, "jobTimes", 6, singleLine = true, keyboard = KeyboardType.Number)
                Words("Empty: it goes on until you stop it." + (base?.completed?.takeIf { it > 0 }?.let { " It has run ${JobText.ran(it)}, and those count." } ?: ""))
            }
            Skills(graph, f, who, ::edit)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel("Where the result goes", Modifier.padding(horizontal = 4.dp))
                Words(resultWords(base?.def, who), tag = "jobResult")
            }
            val held = base == null && model?.creating == true && !f.saving
            val missing = if (agent == null) "Choose the agent it runs on." else if (model == null) "$who's address can't be used. Check it in the agent's settings." else t.missing(f.first.takeIf { base != null }, base)
            f.problem?.let { Words(it, warns = true, tag = "jobProblem", live = true) }
            if (f.newer != null) {
                Words("You can open it as it is now. What you changed here isn't kept then.")
                PillButton("Open it as it is now", { f.newer?.let { j -> f.agentId?.let { graph.jobForms.edit(it, j) } } }, height = 48.dp, modifier = Modifier.testTag("jobReopen"))
            }
            if (held) Words("A job may have been made on $who just now. Look at the list first: Save is offered again in a few minutes.", warns = true, tag = "jobHeld")
            else if (f.problem == null && !f.saving && missing != null) Words(missing, tag = "jobMissing", live = true)
            GoldButton(if (f.saving) "Saving…" else "Save", { model?.save(f, graph.jobForms) }, Modifier.testTag("saveJob"), enabled = !f.saving && !held && f.newer == null && missing == null)
        }
    }
    if (leaving) ConfirmDialog(if (base == null) "Discard this job?" else "Discard your changes?", "What you typed isn't kept.", "Discard",
        onConfirm = { leaving = false; if (!f.saving) graph.jobForms.open = null }, onDismiss = { leaving = false }, destructive = true, dismiss = "Keep writing")
    if (f.twins.isNotEmpty()) ConfirmDialog("Make it a second time?", twinWords(f.twins, who), "Make another",
        onConfirm = { model?.save(f, graph.jobForms, twinOk = true) }, onDismiss = { f.twins = emptyList() })
}

/** What there is already, and only what is true of it: a paused one doesn't run beside the new one. */
private fun twinWords(twins: List<Job>, who: String): String {
    val one = twins.singleOrNull(); val on = twins.count { !it.paused }
    return if (one != null) "$who already has “${one.name}” (${one.scheduleShown()}). " + if (on == 1) "If you make this one too, both run." else "It's paused: you can also resume that one."
    else "$who already has ${twins.size} like it: ${twins.joinToString("; ") { "“${it.name}” (${it.scheduleShown()}${if (it.paused) ", paused" else ""})" }}. " + if (on > 0) "If you make this one too, it runs as well." else "You can also resume one of those."
}

/** When it runs: the choice, its time, how the list will say it, and whose clock that is. */
@Composable
private fun When(t: JobText, who: String, timezone: String?, moved: Boolean, edit: (JobText.() -> JobText) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SectionLabel("When", Modifier.padding(horizontal = 4.dp))
    ButtonRow(Modifier.selectableGroup()) {
        JobWhen.entries.forEach { k -> SelectChip(k.label, t.kind == k, { edit { copy(kind = k) } }, height = 48.dp, modifier = Modifier.testTag("when-${k.name}")) }
    }
    if (t.kind == JobWhen.Once) {
        val today = LocalDate.now()
        Text(DAY.format(t.day), color = T.text, fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("jobDay"))
        ButtonRow {
            listOf("Day earlier" to -1L, "Day later" to 1L, "Week earlier" to -7L, "Week later" to 7L).forEach { (words, days) ->
                PillButton(words, { edit { copy(day = day.plusDays(days)) } }, height = 48.dp, enabled = days > 0 || !t.day.plusDays(days).isBefore(today), modifier = Modifier.testTag("day$days"))
            }
        }
    }
    when (t.kind) {
        JobWhen.Hours -> ProjectField("Every how many hours", t.hours, { v -> edit { copy(hours = v.filter(Char::isDigit)) } }, "jobHours", 3, singleLine = true, keyboard = KeyboardType.Number)
        JobWhen.Custom -> {
            ProjectField("In Hermes' own words", t.custom, { edit { copy(custom = it) } }, "jobCustom", 200, singleLine = true, keyboard = KeyboardType.Ascii)
            Words("Such as “every 30m”, “every monday 9am”, “in 2h” (once) or “0 9 * * 1-5”.")
        }
        else -> ProjectField("Time, in 24 hours, such as 0900 or 09:00", t.time, { v -> edit { copy(time = v) } }, "jobTime", 5, singleLine = true, keyboard = KeyboardType.Number)
    }
    if (t.schedule() != null) Words(t.words(timezone)?.let { "In the list: $it" } ?: "Sent to $who as you wrote it. The list then shows how it was understood.", T.text, "jobWhenWords")
    if (t.kind != JobWhen.Hours || moved) Words(when (t.kind) {
        JobWhen.Once -> "The time is on this phone's clock."
        JobWhen.Hours -> "Counted from when you save it."
        else -> if (timezone != null) "The time is on the clock of $timezone" + if (timezone == ZoneId.systemDefault().id) ", as this phone's." else ", not this phone's." else "The time is on $who's own clock. If that isn't this phone's, the list shows the next run in your time."
    }, tag = "jobClock")
}

/** The skills it uses, and the agent's list once asked for. */
@Composable
private fun Skills(graph: AppGraph, f: JobForm, who: String, edit: (JobText.() -> JobText) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val chosen = f.text.skills
    var picking by remember(f.agentId) { mutableStateOf(false) }
    var reading by remember(f.agentId) { mutableStateOf(false) }
    var find by remember(f.agentId) { mutableStateOf("") }
    val all by graph.skills.skills.collectAsState()
    SectionLabel("Skills (optional)", Modifier.padding(horizontal = 4.dp))
    chosen.forEach { s ->
        ButtonRow(gap = 12.dp) {
            Text(s, color = T.text, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp))
            PillButton("Remove", { edit { copy(skills = skills - s) } }, height = 48.dp, modifier = Modifier.semantics { contentDescription = "Remove the skill $s" }.testTag("noSkill-$s"))
        }
    }
    val id = f.agentId ?: return@Column
    if (!picking) { PillButton("Add a skill", { picking = true }, height = 48.dp, modifier = Modifier.testTag("addSkill")); return@Column }
    LaunchedEffect(id) { reading = true; try { graph.skills.load(id) } finally { reading = false } }
    val left = all[id]?.map { it to it.name.trim() }?.filter { (_, n) -> n.isNotEmpty() && n !in chosen }
    when {
        left == null -> Words(if (reading) "Reading $who's skills…" else "$who couldn't list its skills. The job works without one.", tag = "skillsNone", live = true)
        left.isEmpty() -> Words("$who has no other skills.", tag = "skillsNone", live = true)
        else -> {
            if (left.size > SKILLS_SHOWN) ProjectField("Find a skill", find, { find = it }, "findSkill", singleLine = true)
            val hits = left.filter { (s, n) -> n.contains(find.trim(), ignoreCase = true) || s.description.orEmpty().contains(find.trim(), ignoreCase = true) }
            hits.take(SKILLS_SHOWN).forEach { (s, n) ->
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.row).background(T.surface).clickable(role = Role.Button, onClickLabel = "Add this skill") { edit { copy(skills = skills + n) }; picking = false; find = "" }
                    .padding(horizontal = 14.dp, vertical = 8.dp).testTag("skill-$n"), verticalArrangement = Arrangement.Center) {
                    Text(n, color = T.text, fontFamily = Inter, fontSize = 15.sp)
                    s.description?.takeIf { it.isNotBlank() }?.let { Text(it, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            }
            if (hits.size > SKILLS_SHOWN) Words("And ${hits.size - SKILLS_SHOWN} more. Type a part of the name to find one.") else if (hits.isEmpty()) Words("No skill has that in it.", live = true)
        }
    }
}

/**
 * Where a job's result ends up (`cron/scheduler_delivery.py`). Made by the app it is `local`: written to a file on the agent's
 * machine and sent to nobody; its chat is in Job results. A job that only runs a script has no chat: its file is all there is.
 * Any other place was set on Hermes; the app says so and never touches it.
 */
private fun resultWords(def: JobDef?, who: String): String = when (def?.deliver?.trim()?.lowercase()) {
    null, "", "local" -> {
        val failures = def?.failDeliver?.takeIf { it.trim().lowercase() != "local" }?.let { "Only a failure is sent on, as set on $who (${places(it)})." }
        if (def?.scriptOnly == true) "It's saved in a file on $who's computer. " + (failures?.let { "$it It isn't shown here:" } ?: "It isn't sent to you or shown here:") +
            " the list only says when it ran and whether it worked."
        else "You can read it in Job results, in the menu of the chat list. " + (failures ?: "It isn't sent to you.")
    }
    "origin" -> "It goes back to where this job was made, as set on $who. Saving here doesn't change that."
    else -> "It's sent on as set on $who (${places(def?.deliver.orEmpty())}). Saving here doesn't change that."
}
private fun places(deliver: String) = deliver.split(',').joinToString { it.trim().substringBefore(':') }

@Composable
private fun Words(text: String, color: Color = T.text2, tag: String? = null, live: Boolean = false, warns: Boolean = false) {
    val place = Modifier.padding(horizontal = 4.dp).then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier).then(if (tag != null) Modifier.testTag(tag) else Modifier)
    if (warns) app.talaria.ui.common.Warning(text, place, fontSize = 14.sp, lineHeight = 20.sp)
    else Text(text, color = color, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = place)
}

private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy")
/** So a long list of skills doesn't push Save away: the rest by name. */
private const val SKILLS_SHOWN = 6

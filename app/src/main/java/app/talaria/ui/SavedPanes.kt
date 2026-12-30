package app.talaria.ui

// 1.12.0 (#195): Saved's tabs, its Answers and Questions, and one saved answer opened in full. (Notes: CollectedScreen.)

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.Share
import app.talaria.chat.Playbook
import app.talaria.data.AgentConfig
import app.talaria.data.BoardPin
import app.talaria.data.PinStore
import app.talaria.markdown.InlineParser
import app.talaria.markdown.MarkdownView
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Mark
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.Toaster
import app.talaria.ui.common.readingWidth
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How much room the screen has for text of the owner's size, in dp at the usual size. */
@Composable internal fun roomAcross() = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale
@Composable internal fun roomDown() = LocalConfiguration.current.screenHeightDp / LocalDensity.current.fontScale

/** The three tabs, side by side where they fit, each saying how much is in it once that has been read. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavedTabs(shown: SavedTab, counts: List<Int?>, onPick: (SavedTab) -> Unit) {
    // Typing a note on a short screen (or in very large text), or under a tall keyboard: the room goes to the note and its buttons, as a project's tabs do.
    val typing = LocalDensity.current.let { WindowInsets.ime.getBottom(it) / it.density / it.fontScale }
    if (WindowInsets.isImeVisible && (roomDown() < 500 || roomDown() - typing < 360)) return
    val even = roomAcross() >= 380
    FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SavedTab.entries.forEachIndexed { i, t ->
            Choice(shown == t, { onPick(t) }, Modifier.then(if (even) Modifier.weight(1f) else Modifier).testTag("savedTab-${t.name}"), Role.Tab) { color, on ->
                app.talaria.ui.common.ChoiceText(t.name, on, color, 14.sp, softWrap = false)
                counts[i]?.let { app.talaria.ui.common.ChoiceText("$it", on, color, 13.sp, weight = FontWeight.Normal, softWrap = false) }
            }
        }
    }
}

/** One of a row of choices, as [app.talaria.ui.common.SelectChip], with more than a word in it. */
@Composable
private fun Choice(on: Boolean, onClick: () -> Unit, modifier: Modifier, role: Role, content: @Composable RowScope.(Color, Boolean) -> Unit) = Row(
    modifier.heightIn(min = 48.dp).clip(T.chip).background(if (on) T.goldTint else Color.Transparent).border(1.dp, if (on) T.gold else T.lineTap, T.chip)
        .selectable(on, role = role, onClick = onClick).padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
) { content(if (on) T.text else T.text2, on) }

// ---- Answers ----

/** One saved answer as shown: [pin] without the agents' own markers, a [title] from its first words, and whether another look is [due]. */
internal class SavedAnswer(val agent: AgentConfig, val pin: BoardPin, val title: String, val due: Boolean)

/** Every agent's, null until read; [damaged]: the agents some of whose couldn't be (they are kept). */
internal class SavedAnswers(val list: List<SavedAnswer>?, val damaged: List<AgentConfig>, val again: () -> Unit)

private class Shown(val pins: List<Pair<BoardPin, String>>, val damaged: Boolean)

/** Read from the phone only, off the main thread, and again as they change. Due for another look first, then the newest. */
@Composable
internal fun savedAnswers(graph: AppGraph, agents: List<AgentConfig>): SavedAnswers {
    var again by remember { mutableIntStateOf(0) }
    val ids = agents.map { it.id }
    val read by produceState<Map<String, Shown>?>(null, ids, again) {
        graph.pins.watchAll(ids).map { all -> all.mapValues { (_, s) -> Shown(s.pins.map { p -> p.shown().let { it to savedTitle(it.text) } }, s.damaged) } }
            .flowOn(Dispatchers.Default).collect { value = it }
    }
    // A date that comes while the screen is open: one wait for the next one, no clock ticking.
    val returns by graph.returns.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val now = remember(read, tick, returns) { System.currentTimeMillis() }
    LaunchedEffect(read, tick, returns) {
        val next = read?.values?.flatMap { s -> s.pins.mapNotNull { (p, _) -> p.dueAt(now) } }?.filter { it > now }?.minOrNull() ?: return@LaunchedEffect
        delay((next - System.currentTimeMillis()).coerceAtLeast(1_000)); tick += 1
    }
    return remember(read, agents, now) {
        SavedAnswers(read?.let { r -> agents.flatMap { a -> r[a.id]?.pins.orEmpty().map { (p, title) -> SavedAnswer(a, p, title, p.due(now)) } }
            .sortedWith(compareByDescending<SavedAnswer> { it.due }.thenByDescending { it.pin.savedAtMs }) }, agents.filter { read?.get(it.id)?.damaged == true }) { again += 1 }
    }
}

/** The first line with words in it, as plain text: no heading, list, table or code marks. */
internal fun savedTitle(text: String): String {
    val line = text.lineSequence().map { it.trim() }.firstOrNull { l -> !l.startsWith("```") && !l.startsWith("~~~") && l.any { it.isLetterOrDigit() } } ?: return text.trim().take(TITLE_MAX)
    val words = if (line.startsWith("|")) line.trim('|').split('|').joinToString(" · ") { it.trim() } else line.replace(MARKS, "")
    return InlineParser.plain(InlineParser.parse(words.take(4 * TITLE_MAX))).trim().ifEmpty { line }.take(TITLE_MAX)
}
private const val TITLE_MAX = 200
private val MARKS = Regex("^(?:>\\s*)*(?:#{1,6}\\s+|(?:[-*+]|\\d{1,3}[.)])\\s+(?:\\[[ xX]\\]\\s+)?)?")

@Composable
internal fun ColumnScope.AnswersPane(screen: Screen.Collected, agents: List<AgentConfig>, answers: SavedAnswers) {
    val list = answers.list ?: return
    val marks = remember(agents) { Signatures.of(agents) }
    val only = screen.only?.takeIf { id -> agents.any { it.id == id } } // its agent was removed: all again
    if (agents.size > 1 && list.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        fun pick(id: String?) { screen.only = id; screen.answersAt.requestScrollToItem(0) }
        Choice(only == null, { pick(null) }, Modifier.testTag("savedFrom-all"), Role.RadioButton) { color, on -> app.talaria.ui.common.ChoiceText("All", on, color, 14.sp) }
        agents.forEach { a ->
            Choice(only == a.id, { pick(a.id) }, Modifier.testTag("savedFrom-${a.id}"), Role.RadioButton) { color, on ->
                Signature(marks[a.id], T.agent(a.color), 12.dp)
                app.talaria.ui.common.ChoiceText(a.name, on, color, 14.sp, softWrap = false)
            }
        }
    }
    val unread = answers.damaged.filter { only == null || it.id == only }
    if (unread.isNotEmpty()) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(unreadFrom(unread), color = T.fail, fontFamily = Inter, fontSize = 13.sp)
        // One copy that can't be read stays so; a whole agent's may be the phone's key store, for a moment.
        if (unread.any { a -> list.none { it.agent.id == a.id } }) PillButton("Try again", answers.again, height = 48.dp, modifier = Modifier.testTag("savedAgain"))
    }
    val shown = list.filter { only == null || it.agent.id == only }
    if (shown.isEmpty()) {
        if (unread.isEmpty()) Empty(if (only != null && list.isNotEmpty()) "Nothing saved from ${agents.first { it.id == only }.name} yet." else NO_ANSWERS)
        return
    }
    CardList(screen.answersAt, shown, "savedAnswers", key = { "${it.agent.id}/${it.pin.id}" }) { a ->
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open it in full") { screen.answer = a.agent.id to a.pin.id }.heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag("savedAnswer-${a.pin.id}"), verticalArrangement = Arrangement.spacedBy(2.dp)) { AnswerLines(a, marks[a.agent.id]) }
    }
}

internal const val NO_ANSWERS = "No saved answers yet. Under an answer, tap More, then Save answer. Or select some words and choose Save."
internal const val NO_QUESTIONS = "No saved questions yet. Under an answer, tap More, then Save this question."
internal fun unreadFrom(agents: List<AgentConfig>) = "Some answers saved from ${agents.joinToString(" and ") { it.name }} couldn't be read. They have been kept."

/** An answer in a list: two or three lines in all. */
@Composable
internal fun AnswerLines(a: SavedAnswer, mark: Mark?) {
    Text(a.title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = if (a.due) 1 else 2, overflow = TextOverflow.Ellipsis)
    Source(mark, a.agent, a.pin.board, savedDay(a.pin.savedAtMs))
    if (a.due) DueLine()
}

/** Where it came from: the agent's mark and name, the group and the day; a long group is cut, never the day. [wraps]: where the days leave it no room, they go on under it. */
@Composable
private fun Source(mark: Mark?, agent: AgentConfig, group: String, day: String?, wraps: Boolean = false) {
    val from: @Composable (Modifier) -> Unit = {
        Text(listOf(agent.name, group).filter { it.isNotBlank() }.joinToString(" · "), color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = it.padding(start = 7.dp))
    }
    val line: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Signature(mark, T.agent(agent.color), 11.dp)
            from(Modifier.weight(1f, fill = false))
            if (day != null) Text(" · $day", color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, softWrap = false)
        }
    }
    if (!wraps || day == null) return line()
    val measurer = rememberTextMeasurer(); val density = LocalDensity.current
    val need = remember(day, density) { with(density) { measurer.measure(" · $day", TextStyle(fontFamily = Inter, fontSize = 13.sp)).size.width.toDp() + 18.dp + 60.sp.toDp() } }
    BoxWithConstraints {
        if (need <= maxWidth) line()
        else Column {
            Row(verticalAlignment = Alignment.CenterVertically) { Signature(mark, T.agent(agent.color), 11.dp); from(Modifier) }
            Text(day, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(start = 18.dp))
        }
    }
}

@Composable
private fun DueLine(modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
    StrokeIcon(Ico.clock, T.amber, 13.dp)
    Text("Time to check again", color = T.amber, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}

private val dayMonth = DateTimeFormatter.ofPattern("d MMM")
private val dayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy")
internal fun savedDay(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().let { d -> (if (d.year == LocalDate.now().year) dayMonth else dayMonthYear).format(d) }

/** The day a check falls due again: without its year, which it only says where that could be taken for another one's. */
internal fun dueDay(ms: Long, now: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().let { d -> (if (ms - now < 300 * BoardPin.DAY_MS) dayMonth else dayMonthYear).format(d) }
internal fun checkedWords(c: PinStore.Checked): String { val now = c.now.checkedAtMs ?: 0; return "Checked. Due again on ${dueDay(c.now.dueAt(now) ?: now, now)}" }
internal const val CHANGED_SINCE = "It has been changed since, so it stays as it is."

/** KEEP-8: said and written on the app's scope: leaving at once doesn't stop it. Undo stays offered while its write fails. */
private fun stillRight(graph: AppGraph, toaster: Toaster, a: SavedAnswer) {
    fun undo(c: PinStore.Checked) { graph.scope.launch {
        try { if (!graph.pins.undo(a.agent.id, c)) toaster.show(CHANGED_SINCE) } catch (e: java.io.IOException) { toaster.show(e.message ?: "Couldn't save that change.", "Undo") { undo(c) } }
    } }
    graph.scope.launch {
        try { graph.pins.stillRight(a.agent.id, a.pin)?.let { c -> toaster.show(checkedWords(c), "Undo") { undo(c) } } } catch (e: java.io.IOException) { toaster.show(e.message ?: "Couldn't save that change.") }
    }
}

/** Rows in one card, a line between them, scrolling inside it; only what is on screen is made. */
@Composable
private fun <A> ColumnScope.CardList(state: LazyListState, rows: List<A>, tag: String, key: (A) -> Any, row: @Composable (A) -> Unit) {
    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).clip(T.card).background(T.surface).border(1.dp, T.lineCard, T.card).testTag(tag), state = state) {
        itemsIndexed(rows, key = { _, r -> key(r) }) { i, r ->
            if (i > 0) Box(Modifier.fillMaxWidth().heightIn(min = 1.dp, max = 1.dp).background(T.lineSoft))
            row(r)
        }
    }
}

@Composable
private fun Empty(text: String) = Text(text, color = T.text3, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp))

/** A saved answer, whole, and what can be done with it. Nothing is sent from here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavedAnswerView(graph: AppGraph, a: SavedAnswer, onClose: () -> Unit, onChat: () -> Unit) {
    val toaster = LocalToaster.current
    var removing by remember { mutableStateOf(false) }
    BackHandler(enabled = !LocalLocked.current, onBack = onClose)
    val agents by graph.agents.collectAsState()
    val mark = remember(agents) { Signatures.of(agents) }[a.agent.id]
    val short = roomDown() < 500 // then the buttons scroll with the answer, or there would be no room left for it
    val buttons: @Composable () -> Unit = {
        Column(Modifier.readingWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GoldButton("Use in a chat", {
                // Into the box of the chat the owner picks, as a note goes, and theirs to change and send. Cleaned as a share is:
                // what an agent would carry out is switched off, and that is said; `root@web-1:` in a command stays as it is.
                graph.shared.value = Share.clean(a.pin.text).copy(collected = emptyList())
            }, height = 48.dp, modifier = Modifier.testTag("savedUse"))
            val even = roomAcross() >= 320
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val each = if (even) Modifier.weight(1f) else Modifier.fillMaxWidth()
                PillButton("Open its chat", onChat, each.testTag("savedOpenChat"), height = 48.dp)
                PillButton("Remove", { removing = true }, each.testTag("savedRemove"), height = 48.dp, color = T.fail)
            }
        }
    }
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().semantics { paneTitle = "Saved answer" }.testTag("savedAnswerView")) {
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onClose, label = "Back to Saved") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text("Saved answer", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Column(Modifier.readingWidth().fillMaxWidth().padding(horizontal = 16.dp).background(T.surface, T.card).border(1.dp, T.lineCard, T.card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Source(mark, a.agent, a.pin.board, listOfNotNull("saved ${savedDay(a.pin.savedAtMs)}", a.pin.checkedAtMs?.let { "checked ${savedDay(it)}" }).joinToString(" · "), wraps = true)
                MarkdownView(a.pin.text, onCopied = { toaster.show("Copied") })
                if (a.due) {
                    DueLine()
                    PillButton("Still right", { stillRight(graph, toaster, a) }, Modifier.fillMaxWidth().testTag("savedStillRight"), height = 48.dp)
                }
            }
            if (short) buttons()
        }
        if (!short) buttons()
    }
    if (removing) ConfirmDialog("Remove this saved answer?", "This saved copy goes for good. This can't be undone.", "Remove", destructive = true, onDismiss = { removing = false }, onConfirm = {
        removing = false
        // Not the screen's work: leaving at once still removes it. Gone from the list, this view closes by itself.
        graph.scope.launch { try { graph.pins.remove(a.agent.id, a.pin.id) } catch (e: java.io.IOException) { toaster.show(e.message ?: "Couldn't remove it.") } }
    })
}

// ---- Questions ----

/** The questions saved to ask again, every agent's, the newest first; a row opens its form in a new chat with its agent. */
@Composable
internal fun ColumnScope.QuestionsPane(agents: List<AgentConfig>, questions: List<Playbook>?, onOpen: (Playbook) -> Unit) {
    if (questions == null) return
    if (questions.isEmpty()) return Empty(NO_QUESTIONS)
    val marks = remember(agents) { Signatures.of(agents) }
    CardList(rememberLazyListState(), questions.asReversed(), "savedQuestions", key = { it.id }) { q ->
        val agent = agents.first { it.id == q.agentId }
        QuestionRow(q, agent, marks[agent.id]) { onOpen(q) }
    }
}

@Composable
internal fun QuestionRow(q: Playbook, agent: AgentConfig, mark: Mark?, onOpen: () -> Unit) =
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open its form", onClick = onOpen).heightIn(min = 56.dp)
        .padding(horizontal = 14.dp, vertical = 12.dp).testTag("savedQuestion-${q.id}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(q.name, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Source(mark, agent, "", null)
    }

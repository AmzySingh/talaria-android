package app.talaria.ui

// 1.12.1 (#195, KEEP-6): "Add from Saved", over a chat: what was saved goes in the box that is being written in. Nothing is sent from here.

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.Share
import app.talaria.SharedText
import app.talaria.attach.Attached
import app.talaria.attach.Limits
import app.talaria.attach.tooMuch
import app.talaria.chat.ChatModel
import app.talaria.chat.Playbook
import app.talaria.data.Captured
import app.talaria.data.Collected
import app.talaria.data.Drafts
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.LocalWaiting
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.WaitingLine
import app.talaria.ui.common.coversTaps
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** What is ticked, in the order it was, and the tab in view: the chat's, so both are still there after a question's form. */
internal class SavedTicks(tab: SavedTab) {
    var tab by mutableStateOf(tab)
    var ids by mutableStateOf(emptyList<String>())
}

/** One ticked thing: the [words] it puts in the box, or the note whose [photo] it attaches. */
internal class Pick(val words: SharedText? = null, val photo: String? = null)

/**
 * Why [picks] can't all go in a box that holds [inBox] and [files] and is still reading [reading] more; null: they can. The limits are a
 * share's (text, with what is in the box: review r1) and an attachment's (a photo counted at its largest: it is made small again on its way in). Nothing is ever cut.
 */
internal fun whyNot(picks: List<Pick>, files: List<Attached>, reading: Int, inBox: String = ""): String? {
    val words = picks.mapNotNull { it.words }
    val text = words.joinToString("\n\n") { it.text }
    if (words.any { it.cut } || text.length > Share.MAX) return "That's too much text for one message."
    if (words.isNotEmpty() && Drafts.joined(inBox, text).length > Share.MAX) return "That's too much text for one message, with what is in the box."
    val photos = picks.count { it.photo != null }
    return if (photos == 0) null else tooMuch(files + List(photos + reading) { Attached("", "", Attached.Kind.Picture, Limits.PICTURE_BYTES) })
}

internal const val SWITCHED_OFF = "It had commands for the agent in it, like @file:. They are switched off."

@Composable
internal fun FromSavedView(graph: AppGraph, model: ChatModel, ticks: SavedTicks, onQuestion: (Playbook) -> Unit, onClose: () -> Unit) {
    BackHandler(enabled = !LocalLocked.current, onBack = onClose)
    val toaster = LocalToaster.current
    val agents by graph.agents.collectAsState()
    val marks = remember(agents) { Signatures.of(agents) }
    val (items, now) = notesNow(graph)
    val notes = items.orEmpty().filter { now < it.atMs + Collected.KEEP_MS }
    val damaged by graph.collected.damaged.collectAsState()
    val answers = savedAnswers(graph, agents)
    val questions = savedQuestions(graph, agents)

    fun idOf(a: SavedAnswer) = "${a.agent.id}/${a.pin.id}"
    /** The notes oldest first, as "Use in a chat" puts them, then the answers, cleaned as they are there. */
    fun picks(ids: List<String>): List<Pick> =
        notes.filter { it.id in ids }.map { if (it.kind == Captured.Kind.Photo) Pick(photo = it.id) else Pick(SharedText(it.text)) } +
            answers.list.orEmpty().filter { idOf(it) in ids }.map { Pick(Share.clean(it.pin.text)) }
    val there = notes.mapTo(HashSet()) { it.id }.apply { answers.list?.forEach { add(idOf(it)) } }
    // Back from a question's form the answers are read again (review r1): until they are, what is ticked stays, and Add waits.
    val read = answers.list != null
    fun ticked() = ticks.ids.filter { !read || it in there } // what has gone meanwhile is no longer ticked
    val count = ticked().size

    /** What doesn't fit is said, and stays unticked. */
    fun tick(id: String, on: Boolean) {
        val next = ticked().filter { it != id } + listOfNotNull(id.takeIf { on })
        val why = if (on) whyNot(picks(next), model.files, model.attaching, model.draft) else null
        if (why == null) ticks.ids = next else toaster.show(why)
    }
    fun add() {
        val ids = ticked()
        if (ids.isEmpty() || !read) return // the second half of a double tap
        model.onItsWay()?.let { return toaster.show(it) } // as + itself; what is ticked stays
        // Something may have been attached or put back in the box since it was ticked.
        var why: String? = null
        val fit = ids.fold(emptyList<String>()) { ok, id -> whyNot(picks(ok + id), model.files, model.attaching, model.draft).let { if (it == null) ok + id else { why = it; ok } } }
        if (why != null) { ticks.ids = fit; toaster.show(if (fit.isEmpty()) "$why" else "$why The rest is still ticked."); return }
        val all = picks(ids)
        ticks.ids = emptyList()
        val words = all.mapNotNull { it.words?.text }.joinToString("\n\n")
        if (words.isNotEmpty()) model.draft = Drafts.joined(model.draft, words)
        all.forEach { p -> p.photo?.let(model::attachKept) }
        graph.scope.launch { runCatching { graph.drafts.flush() } }
        if (all.any { it.words?.defused == true }) toaster.show(SWITCHED_OFF)
        onClose()
    }

    val short = roomDown() < 500 // then the tabs scroll with the list, or there would be no room left for it
    val tabs: @Composable () -> Unit = { SavedTabs(ticks.tab, listOf(items?.let { notes.size }, answers.list?.size, questions?.size)) { ticks.tab = it } }
    Column(Modifier.fillMaxSize().background(T.bg).coversTaps().statusBarsPadding().navigationBarsPadding().semantics { paneTitle = "Add from Saved" }.testTag("fromSaved")) {
        LocalWaiting.current?.let { WaitingLine(it, onClose) }
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onClose, label = "Back to the chat") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text("Add from Saved", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        if (!short) tabs()
        key(ticks.tab) {
            LazyColumn(Modifier.weight(1f).testTag("fromSavedList"), state = rememberLazyListState(), contentPadding = PaddingValues(bottom = 8.dp)) {
                if (short) item { tabs() }
                when (ticks.tab) {
                    SavedTab.Notes -> {
                        if (damaged) item { Line("Some notes couldn't be read. They have been kept.", T.fail) }
                        if (items != null && notes.isEmpty() && !damaged) item { Line("No notes yet. Notes, photos and links you save for later show here.") }
                        items(notes.asReversed(), key = { it.id }) { c -> Column(Modifier.padding(horizontal = 8.dp)) { CollectedRow(graph, c, c.id in ticks.ids, now) { on -> tick(c.id, on) } } }
                    }
                    SavedTab.Answers -> {
                        if (answers.damaged.isNotEmpty()) item { Line(unreadFrom(answers.damaged), T.fail) }
                        if (answers.list?.isEmpty() == true && answers.damaged.isEmpty()) item { Line(NO_ANSWERS) }
                        items(answers.list.orEmpty(), key = ::idOf) { a ->
                            val on = idOf(a) in ticks.ids
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 56.dp).clip(T.small).background(if (on) T.goldTint else Color.Transparent)
                                    .toggleable(on, role = Role.Checkbox) { tick(idOf(a), it) }.padding(horizontal = 12.dp, vertical = 8.dp).testTag("fromSaved-${a.pin.id}"),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                TickBox(on)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { AnswerLines(a, marks[a.agent.id]) }
                            }
                        }
                    }
                    SavedTab.Questions -> {
                        if (questions?.isEmpty() == true) item { Line(NO_QUESTIONS) }
                        items(questions.orEmpty().asReversed(), key = { it.id }) { q -> Column(Modifier.padding(horizontal = 8.dp)) { QuestionRow(q, agents.first { it.id == q.agentId }, marks[q.agentId]) { onQuestion(q) } } }
                    }
                }
            }
        }
        if (count > 0) GoldButton("Add $count to this chat", ::add, enabled = read, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).testTag("fromSavedAdd"))
    }
}

@Composable
private fun Line(text: String, color: Color = T.text3) = Text(text, color = color, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

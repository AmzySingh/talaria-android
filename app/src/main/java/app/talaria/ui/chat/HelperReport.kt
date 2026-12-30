package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.history.SentOff
import app.talaria.history.Turn
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.CopyIcon
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.compose.runtime.MutableState
import androidx.compose.ui.focus.FocusRequester
import app.talaria.AppGraph
import app.talaria.chat.ChatModel
import app.talaria.data.Drafts
import app.talaria.helpers.Helper
import app.talaria.history.HelperRows
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** #222: what can be done about a report that never came. [steps]: null if the step that sent the helper isn't loaded; [ask]: null while the box is taken. */
internal class HelperActions(val steps: (String) -> (() -> Unit)? = { null }, val ask: ((String) -> Unit)? = null)
internal val LocalHelperActions = compositionLocalOf { HelperActions() }

/** What is put in the message box to ask after it: the task in the agent's own words, on one line, with nothing in it that would attach a file. */
internal fun howIsItGoing(step: SentOff?): String {
    val goals = step?.goals.orEmpty().map { app.talaria.chat.Hidden.removed(it).replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
    val what = if (goals.isEmpty()) "the work the helper was doing" else goals.joinToString("; ") { "\"" + (if (it.length > 200) app.talaria.history.StepOutput.clip(it, 200).trimEnd() + "…" else it) + "\"" }
    return app.talaria.Share.defuse("How is this going: $what? Check, and tell me what was done.")
}

/** What a helper sent back after the reply; or that nothing will come. Hermes's own words for the model aren't shown. */
@Composable
internal fun HelperReport(turn: Turn, agent: String, isOpen: (String) -> Boolean, onOpen: (String, Boolean) -> Unit, onCopied: () -> Unit) {
    val id = turn.report ?: turn.key
    if (turn.lost) {
        val words = "$agent restarted while this helper worked. Nobody knows if it finished."
        val act = LocalHelperActions.current; val steps = act.steps(id)
        return ReportCard(Ico.alert, T.amber, "No report", turn, "No report. $words", "Copy this", onCopied) {
            Text(words, color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 24.sp)
            if (steps != null || act.ask != null) ButtonRow(Modifier.padding(top = 4.dp), gap = 10.dp) {
                if (steps != null) PillButton("Show its steps", steps, height = 48.dp, modifier = Modifier.testTag("lostSteps"))
                if (act.ask != null) PillButton("Ask how it's going", { act.ask.invoke(id) }, height = 48.dp, modifier = Modifier.testTag("lostAsk"))
            }
        }
    }
    val text = app.talaria.history.AnswerCards.plain(turn.result, LocalAnswerCards.current)
    // By its step, not its row: opened, it stays so when the chat's own row takes the place of the one fetched from the helper.
    val key = "report-$id"; val long = text.length > 400; val start = app.talaria.history.StepOutput.clip(text, 300).trimEnd(); val find = app.talaria.markdown.LocalFindWords.current
    // Find's match in the part that isn't shown: open while it is looked for, as a long question is.
    val found = long && remember(text, find) { app.talaria.markdown.findPattern(find)?.let { p -> p.findAll(app.talaria.markdown.drawnWords(text)).count() > p.findAll(app.talaria.markdown.drawnWords(start)).count() } == true }
    val open = !long || found || isOpen(key)
    ReportCard(Ico.lines, T.text2, "Report from a helper", turn, text, "Copy the helper's report", onCopied) {
        if (open) Answer(text, 0, onCopied, complete = true)
        else Text(app.talaria.markdown.markMatches(AnnotatedString("$start…"), find, app.talaria.markdown.findMark()), color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp,
            modifier = Modifier.clip(T.small).clickable(role = Role.Button, onClickLabel = "Show all") { onOpen(key, true) })
        // #56: a long one can close again.
        if (long && open && !found) Text("Show less", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.heightIn(min = 44.dp).clip(T.small).clickable(role = Role.Button) { onOpen(key, false) }.padding(vertical = 12.dp).testTag("helperLess"))
        if (turn.fetched) Text("Fetched from the helper itself.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("helperFetched"))
    }
}

@Composable
private fun ReportCard(icon: ImageVector, tint: Color, title: String, turn: Turn, words: String, copyLabel: String, onCopied: () -> Unit, body: @Composable () -> Unit) {
    val copy = rememberGuardedCopy(onCopied)
    val time = messageTime(turn.startedAt?.let { (it * 1000).toLong() }, LocalClockFace.current ?: rememberClockFace())
    Column(Modifier.fillMaxWidth().background(T.surface, T.card).border(1.dp, T.lineCard, T.card).padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 14.dp).testTag("helperResult")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrokeIcon(icon, tint, 16.dp)
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = T.text2, fontWeight = FontWeight.SemiBold)) { append(title) }; if (time != null) append(" · $time")
            }, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.weight(1f).semantics { heading() })
            // #56: all of it, open or not.
            IconTap(onClick = { copy(words) }, label = copyLabel, modifier = Modifier.testTag("copyHelper")) { CopyIcon() }
        }
        Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { body() }
    }
}

/** A report that never came: that helper's steps, and words to ask after it, below what is in the box ([canAsk]: it is free for them). Nothing is sent. */
internal fun helperActions(
    graph: AppGraph, model: ChatModel, sent: ChatHelpers, agentName: String?, canAsk: Boolean, focus: FocusRequester, toaster: Toaster, scope: CoroutineScope, over: MutableState<ChatOverlay?>,
): HelperActions {
    fun step(id: String) = sent.steps.firstOrNull { it.id == id || id in it.units }
    fun show(step: SentOff) {
        fun found(all: List<Helper>) = all.filter { it.step == step.id }.let { l -> if (l.size == 1) ChatOverlay.HelperSteps(l[0], null) else if (l.isEmpty()) null else ChatOverlay.Helpers(step.id) }
        found(sent.seen.all)?.let { over.value = it; return }
        val sid = model.sessionId ?: return; val agentId = model.agentId
        scope.launch {
            val answered = graph.helpers.look(agentId, sid, listOf(step), HelperRows.ended(model.history))
            val o = found(graph.helpers.seen(agentId, sid).value.all)
            if (o != null && over.value == null) over.value = o else if (o == null) toaster.show(if (answered) helperGone(agentName ?: "The agent") else "Couldn't reach $agentName. Try again.")
        }
    }
    return HelperActions(steps = { id -> step(id)?.let { s -> { show(s) } } },
        ask = if (!canAsk) null else { id -> model.draft = Drafts.joined(model.draft, howIsItGoing(step(id))); runCatching { focus.requestFocus() } })
}

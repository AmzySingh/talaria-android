package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatModel
import app.talaria.chat.SecondOpinion
import app.talaria.chat.TurnMeta
import app.talaria.data.AgentConfig
import app.talaria.data.ProjectChat
import app.talaria.history.AnswerCards
import app.talaria.history.Turn
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * KEEP-3: what can be put to another agent: the owner's [question] ("" if it was only attachments) and the reply to it (null: none
 * that is whole). [to]: the agent asked for. [justQuestion]: what the sheet opens on, where there is a choice.
 */
data class OpinionAsk(val question: String, val reply: String?, val hadFiles: Boolean, val to: String? = null, val justQuestion: Boolean = false)

/** KEEP-3, in a project: its name, its other chat, and what puts words in that chat's box. */
class ProjectBeside(val name: String, val chat: ProjectChat, val put: (String) -> Unit)

/** One of a chat's questions with its reply. [question] null: nobody typed it. [follows]: it goes on with the task of the one before it. */
internal class Asked(val question: String?, val files: Boolean, val reply: String?, val follows: Boolean)

internal object Opinions {
    /** The app's own words for going on with a task, also with the owner's beside them (they join what is in the box): the question is the one before. */
    private fun goesOn(said: String?) = said != null && (ChatModel.CONTINUE in said || ChatModel.ASK_AGAIN in said)

    /** Whole: not failed, stopped, cut off or followed by Hermes's notice, and not a helper's. */
    fun of(t: Turn, m: TurnMeta?, cards: Boolean = false): Asked = (t.userImages > 0 || t.userFiles.isNotEmpty()).let { had ->
        Asked(t.userText?.takeIf { !t.machine && !t.fromHermes }?.let { SecondOpinion.question(it, had) }, had,
            t.answer.takeIf { it.isNotBlank() && m?.error == null && m?.stopped != true && t.notice.isBlank() && t.endsWithAnswer && !t.cut && !t.machine }?.let { AnswerCards.plain(it, cards) }, t.added || goesOn(t.userText))
    }

    fun of(s: RunUi, cards: Boolean = false): Asked = Asked(SecondOpinion.question(s.userText, s.files.isNotEmpty()), s.files.isNotEmpty(),
        s.finalText.takeIf { it.isNotBlank() && s.error == null && s.outcome == RunPhase.Done }?.let { AnswerCards.plain(it, cards) }, goesOn(s.userText))

    /** The place in [all] of the question that the reply at [at] is to. Null: it isn't the owner's, or isn't here. */
    private fun questionOf(all: List<Asked>, at: Int): Int? = (at downTo 0).firstOrNull { !all[it].follows }?.takeIf { all[it].question != null }

    /** On the whole reply at [at], with the question its task began with (#223). */
    fun on(all: List<Asked>, at: Int): OpinionAsk? {
        val reply = all.getOrNull(at)?.reply ?: return null
        return questionOf(all, at)?.let { OpinionAsk(all[it].question!!, reply, all[it].files) }
    }

    /** The question asked last. Null: none yet, or none to read. */
    fun last(all: List<Asked>): OpinionAsk? {
        val q = all.indices.lastOrNull { !all[it].follows && all[it].question != null } ?: return null
        return OpinionAsk(all[q].question!!, all[(q..all.lastIndex).last { questionOf(all, it) == q }].reply, all[q].files, justQuestion = true)
    }
}

/** The line of "More" that opens it, by who else there is to ask. */
internal fun askWords(others: List<AgentConfig>): String = when (others.size) {
    0 -> "Get a second opinion"
    1 -> "Ask ${others.single().name.ifBlank { "the other agent" }} about this"
    else -> "Ask another agent"
}

/**
 * KEEP-3 (#109): the one way to ask another agent: what goes, exactly as it will arrive, and where. Nothing is sent and nothing is in
 * any box until [onNew] or [ProjectBeside.put]; from there the owner sends it (or doesn't), and can follow up.
 */
@Composable
fun SecondOpinionSheet(ask: OpinionAsk, agents: List<AgentConfig>, from: AgentConfig?, beside: ProjectBeside? = null, onNew: (agentId: String, text: String, justQuestion: Boolean) -> Unit, onDismiss: () -> Unit) {
    val others = agents.filter { it.id != from?.id }
    // Of this question alone, never of one asked before it.
    var to by remember(ask) { mutableStateOf(ask.to ?: (others.firstOrNull() ?: from)?.id) }
    var justQuestion by remember(ask) { mutableStateOf(ask.reply == null || ask.justQuestion && ask.question.isNotBlank()) }
    var newChat by remember(ask) { mutableStateOf(false) }
    val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
    val target = agents.firstOrNull { it.id == to }
    // The project's chat of the agent that is asked; for any other agent there is only a new chat.
    val room = beside?.takeIf { it.chat.agentId == target?.id }
    val text = remember(ask, justQuestion) { if (justQuestion) SecondOpinion.just(ask.question) else SecondOpinion.text(ask.question, ask.reply.orEmpty(), ask.hadFiles) }
    Sheet(onDismiss) {
        Text(when (others.size) { 0 -> "Get a second opinion"; 1 -> "Ask ${others.single().name.ifBlank { "the other agent" }}"; else -> "Ask another agent" },
            color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() }.testTag("opinionTitle"))
        Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // This one can still be picked where there are several (a new chat, maybe with another model). The one picked removed meanwhile: pick again.
            if (others.size > 1 || target == null) ButtonRow(Modifier.padding(horizontal = 4.dp).selectableGroup().testTag("opinionAgents"), 6.dp) {
                agents.forEach { a -> SelectChip(a.name, a.id == to, { to = a.id }, height = 48.dp, leading = { app.talaria.ui.common.Signature(marks[a.id], T.agent(a.color), 11.dp) }) }
            }
            if (ask.reply != null && ask.question.isNotBlank()) Column(Modifier.selectableGroup()) {
                OneOf("My question and ${from?.name ?: "the agent"}’s answer, for a second opinion", !justQuestion, "opinionBoth") { justQuestion = false }
                OneOf("Just my question", justQuestion, "opinionQuestion") { justQuestion = true }
            }
            SelectionContainer(Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text(text, color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp).testTag("opinionPreview"))
            }
            // Across machines is said plainly (and read out when the pick changes): the owner decides whether this text may leave the one it is on.
            Text(listOfNotNull(if (from == null || target == null) null else elsewhere(from.baseUrl, target.baseUrl)?.let { "$it ${from.name}." }, "Attachments and steps are left out.").joinToString(" "),
                color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.padding(horizontal = 4.dp).testTag("opinionWhere").semantics { liveRegion = LiveRegionMode.Polite })
            if (room != null) Column(Modifier.selectableGroup().testTag("opinionGoesTo")) {
                Text("Goes to", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp).semantics { heading() })
                OneOf("New chat", newChat, "opinionNewChat") { newChat = true }
                OneOf("${room.name} project: “${room.chat.title.ifBlank { "Untitled chat" }}”", !newChat, "opinionProjectChat") { newChat = false }
            }
            PillButton("Put it in the box", { target?.let { if (room != null && !newChat) room.put(text) else onNew(it.id, text, justQuestion) } },
                filled = true, fill = T.gold, height = 48.dp, enabled = target != null && text.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag("opinionOpen"))
        }
    }
}

/** One of a few choices, each on a line of its own that wraps at large text sizes. */
@Composable
private fun OneOf(words: String, on: Boolean, tag: String, onPick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).selectable(on, role = Role.RadioButton, onClick = onPick).padding(horizontal = 4.dp, vertical = 7.dp).testTag(tag),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp),
) {
    Box(Modifier.size(20.dp).border(2.dp, if (on) T.gold else T.text3, CircleShape), contentAlignment = Alignment.Center) { if (on) Box(Modifier.size(10.dp).background(T.gold, CircleShape)) }
    Text(words, color = T.text, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
}

/**
 * How far apart two agents' addresses are, in words, or null for the same machine. Another host is another machine. The
 * phone's own address with another port can be a tunnel to anywhere (two SSH tunnels look alike): it may be.
 */
internal fun elsewhere(from: String, to: String): String? {
    fun at(url: String) = runCatching { java.net.URI(url.trim()).let { (it.host?.lowercase() ?: url.trim().lowercase()) to it.port } }.getOrNull() ?: (url.trim().lowercase() to -1)
    val (a, pa) = at(from); val (b, pb) = at(to)
    fun loop(h: String) = h == "localhost" || h.startsWith("127.") || h == "[::1]" || h == "::1"
    return when {
        a != b && !(loop(a) && loop(b)) -> "On another machine than"
        pa != pb && loop(a) -> "It may be on another machine than"
        else -> null
    }
}

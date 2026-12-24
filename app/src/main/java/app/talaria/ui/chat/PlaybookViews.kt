package app.talaria.ui.chat

// 1.11.1 (#118) Personal playbooks, "saved questions" on screen (#195): "Save this question" on one that was answered, and its one-thumb form.

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.Playbook
import app.talaria.chat.Playbooks
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.coversTaps
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** Over the whole chat, as the outline: a top line with Back and the title, then what scrolls. */
@Composable
private fun FullView(title: String, tag: String, onClose: () -> Unit, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    BackHandler(enabled = !LocalLocked.current, onBack = onClose)
    Column(Modifier.fillMaxSize().background(T.bg).coversTaps().statusBarsPadding().navigationBarsPadding().imePadding().semantics { paneTitle = title }.testTag(tag)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onClose, label = "Back to the chat", modifier = Modifier.testTag("${tag}Back")) { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text(title, color = T.text, fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() })
            action?.invoke()
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
    }
}

/**
 * One line to type in, its test tag on the field itself (so a test, or the phone's automation, types into it). [name]: what a
 * screen reader says the field is (review r1: the label above it is a separate line).
 */
@Composable
private fun LineField(label: String, value: String, onChange: (String) -> Unit, tag: String, placeholder: String = "", hint: String? = null, name: String = label) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label.isNotEmpty()) SectionLabel(label, Modifier.padding(horizontal = 4.dp), heading = false)
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().heightIn(min = 50.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.clearAndSetSemantics { })
            BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = name }.testTag(tag))
        }
        if (hint != null) Text(hint, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/**
 * "Save this question": the owner's own words of [question] as words to tap. Tapped words become a field (words next to each other,
 * one field), each with a name and other choices. Save keeps it on the phone for [agentName]'s new chats; nothing is sent.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MakeReusableView(question: String, agentName: String, attached: Boolean, onClose: () -> Unit, onSave: (name: String, marked: Set<Int>, labels: Map<Int, String>, others: Map<Int, String>) -> Unit) {
    val tokens = remember(question) { Playbooks.tokens(question) }
    val words = remember(tokens) { tokens.map { it.word } }
    var name by remember(question) { mutableStateOf(Playbooks.suggestedName(question)) }
    var marked by remember(question) { mutableStateOf(emptySet<Int>()) }
    val labels = remember(question) { mutableStateMapOf<Int, String>() } // by a field's first word
    val others = remember(question) { mutableStateMapOf<Int, String>() }
    val runs = Playbooks.runs(marked)
    /** Review r1: a field grown or shrunk at its first word keeps what was typed for it. */
    fun toggle(i: Int, on: Boolean) {
        val next = if (on) marked + i else marked - i
        val before = runs; val after = Playbooks.runs(next)
        for (m in listOf(labels, others)) { val kept = Playbooks.carried(before, after, m.toMap()); m.clear(); m.putAll(kept) }
        marked = next
    }
    FullView("Save this question", "reusable", onClose, action = {
        PillButton("Save", { onSave(name, marked, labels.toMap(), others.toMap()) }, filled = true, fill = T.gold, enabled = name.isNotBlank(), modifier = Modifier.padding(end = 8.dp).testTag("reusableSave"))
    }) {
        LineField("Name", name, { name = it }, "reusableName", name = "Question name")
        Text("A form for $agentName's new chats, kept on this phone only. Filled in, it goes in the box for you to read and send.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        if (attached) Text("What was attached isn't included.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("reusableAttached"))
        SectionLabel("Tap the words to change next time", Modifier.padding(horizontal = 4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("reusableWords")) {
            tokens.forEachIndexed { i, t ->
                val on = i in marked
                // Punctuation at either end stays text beside the word (review r1): it is kept as written, whatever is chosen.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (t.word.first > t.whole.first) Text(question.substring(t.whole.first, t.word.first), color = T.text2, fontFamily = Inter, fontSize = 15.sp)
                    Text(question.substring(t.word), color = if (on) T.gold else T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.heightIn(min = 44.dp).widthIn(min = 44.dp).clip(T.small).background(if (on) T.goldTint else T.surface).border(1.dp, if (on) T.gold else T.lineSoft, T.small)
                            .toggleable(on, role = Role.Checkbox) { toggle(i, it) }
                            .padding(horizontal = 8.dp, vertical = 11.dp).testTag("word-$i"))
                    if (t.word.last < t.whole.last) Text(question.substring(t.word.last + 1, t.whole.last + 1), color = T.text2, fontFamily = Inter, fontSize = 15.sp)
                }
            }
        }
        if (runs.isEmpty()) Text("No words marked: it is kept just as it was asked.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        runs.forEachIndexed { n, r ->
            val words0 = question.substring(words[r.first].first, words[r.last].last + 1)
            Column(Modifier.fillMaxWidth().clip(T.card).background(T.surface).border(1.dp, T.lineCard, T.card).padding(14.dp).testTag("reusableField-$n"),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Field ${n + 1}: “$words0”", color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
                LineField("Name", labels[r.first].orEmpty(), { labels[r.first] = it }, "fieldName-$n", placeholder = "Field ${n + 1}", name = "Name of field ${n + 1}, “$words0”")
                LineField("Other choices", others[r.first].orEmpty(), { others[r.first] = it }, "fieldChoices-$n", placeholder = "Separated by commas",
                    hint = "“$words0” is the first choice. Anything else can be typed in when you use it.", name = "Other choices for field ${n + 1}, “$words0”")
            }
        }
    }
}

/**
 * A playbook's form: one row of choices per field (its first chosen to start with), or Other to type. "Review request" gives the
 * request, filled in, to [onReview] (the box). [onPin]: a launcher shortcut; [onDelete]. [here]: opened from "Add from Saved", for the chat it is over.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybookForm(pb: Playbook, agentName: String, onReview: (String) -> Unit, onPin: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit, lockOn: Boolean = false, here: Boolean = false) {
    val fields = pb.fields
    val options = remember(pb) { fields.map { Playbooks.options(it) } } // review r1: a damaged field with no choices offers its words, or only Other
    val chosen = remember(pb) { mutableStateListOf(*Array(fields.size) { if (options[it].isEmpty()) -1 else 0 }) } // -1: Other
    val typed = remember(pb) { mutableStateListOf(*Array(fields.size) { "" }) }
    val toaster = app.talaria.ui.common.LocalToaster.current
    FullView(pb.name, "playbook", onClose) {
        Text("For $agentName", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("playbookAgent"))
        fields.forEachIndexed { k, f ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(f.label.orEmpty(), color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options[k].forEachIndexed { j, c -> SelectChip(c, chosen[k] == j, { chosen[k] = j }, Modifier.testTag("choice-$k-$j"), fontSize = 14f) }
                    SelectChip("Other", chosen[k] == -1, { chosen[k] = -1 }, Modifier.testTag("other-$k"), fontSize = 14f)
                }
                if (chosen[k] == -1) LineField("", typed[k], { typed[k] = it }, "otherText-$k", placeholder = f.label.orEmpty(), name = f.label.orEmpty())
            }
        }
        if (fields.isEmpty()) Text(Playbooks.assemble(pb, emptyList()), color = T.text2, fontFamily = Inter, fontSize = 15.sp)
        GoldButton("Review request", {
            val blank = fields.indices.firstOrNull { chosen[it] == -1 && typed[it].isBlank() }
            if (blank != null) toaster.show("Fill in “${fields[blank].label}” first.")
            else onReview(Playbooks.assemble(pb, fields.indices.map { k -> if (chosen[k] == -1) typed[k].trim() else options[k].getOrNull(chosen[k]) ?: fields[k].text }))
        }, modifier = Modifier.testTag("reviewRequest"))
        Text("It goes in ${if (here) "this chat's box" else "the box of a new chat with $agentName"}. Nothing is sent until you send it.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        app.talaria.ui.common.ButtonRow { // review r1: below each other where they don't fit side by side
            PillButton("Add to home screen", onPin, modifier = Modifier.testTag("pinPlaybook"))
            PillButton("Delete", onDelete, color = T.fail, modifier = Modifier.testTag("deletePlaybook"))
        }
        // Review r1: the launcher shows a shortcut's name; the app lock can't hide it.
        if (lockOn) Text("A home-screen shortcut shows this question's name even while Talaria is locked.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("pinLockNote"))
    }
}

/** #118: a new chat's playbooks for its agent, above "Pick up where you left off". */
@Composable
internal fun PlaybookRows(playbooks: List<Playbook>, onOpen: (Playbook) -> Unit) {
    if (playbooks.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("playbooks")) {
        Text("Your saved questions", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        playbooks.forEach { p ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.card).background(T.surface).border(1.dp, T.lineCard, T.card)
                .clickable(role = Role.Button, onClickLabel = "Open this question") { onOpen(p) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("playbook-${p.id}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StrokeIcon(Ico.playbook, T.text3, 15.dp)
                Text(p.name, color = T.text, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
    }
}

package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Skill
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.T

data class SlashItem(val cmd: String, val desc: String, val kind: String)

val BUILT_IN_ITEMS = listOf(
    SlashItem("/new", "Start a new chat", "Command"),
    SlashItem("/model", "Change agent or model", "Command"),
    SlashItem("/stop", "Stop the current task", "Command"),
    SlashItem("/retry", "Send your last message again", "Command"),
    SlashItem("/title", "Rename this chat", "Command"),
    SlashItem("/branch", "Copy chat, end this one", "Command"),
)

/** §7.9: built-ins first, then the agent's skills, filtered by what you've typed after "/". */
fun slashItems(draft: String, skills: List<Skill>): List<SlashItem> {
    if (!draft.startsWith("/") || draft.contains('\n')) return emptyList()
    val word = draft.substringBefore(' ')
    if (draft.contains(' ')) return emptyList() // a command with arguments is being typed: hide the menu
    val all = BUILT_IN_ITEMS + skills.filter { it.name.isNotBlank() }.map { SlashItem("/" + it.name, it.description?.lineSequence()?.firstOrNull().orEmpty(), "Skill") }
    // A skill is found by any part of its name too, after those that begin with it (one letter would match nearly all).
    val inside = if (word.length > 2) all.filter { it.kind == "Skill" && it.cmd.contains(word.drop(1), ignoreCase = true) } else emptyList()
    return (all.filter { it.cmd.startsWith(word, ignoreCase = true) } + inside).distinctBy { it.cmd }
}

@Composable
fun SlashMenu(items: List<SlashItem>, onPick: (SlashItem) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val nameLimit = (maxWidth - 12.dp) * 0.42f
        Column(
            Modifier.fillMaxWidth().heightIn(max = 300.dp).background(T.raised, T.card).border(1.dp, T.logRule, T.card)
                .verticalScroll(rememberScrollState()).padding(6.dp).testTag("slashMenu"),
        ) {
            if (items.isEmpty()) {
                Text("No matching command", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
            }
            items.groupBy { it.kind }.forEach { (kind, section) ->
                Text(if (kind == "Skill") "Skills" else "Commands", color = T.text3, fontFamily = Inter, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp).semantics { heading() })
                section.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { onPick(c) }
                            .padding(horizontal = 10.dp, vertical = 8.dp).testTag("slash-${c.cmd}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(c.cmd, style = TextStyle(fontFamily = Mono, fontSize = 13.5.sp, color = T.gold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = nameLimit))
                        Text(c.desc, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.SecondOpinion
import app.talaria.data.AgentConfig
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Sheet
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** #109: what a second opinion would send, before anything leaves this chat. */
data class OpinionAsk(val question: String, val reply: String, val hadFiles: Boolean)

/**
 * #109: pick the agent, read exactly what it will get, and open a new chat with it in the box. Nothing is sent from here:
 * the new chat sends it when the owner taps Send there (with any model of that agent's, from its picker), and they can follow up.
 */
@Composable
fun SecondOpinionSheet(ask: OpinionAsk, agents: List<AgentConfig>, from: AgentConfig?, onOpen: (agentId: String, text: String) -> Unit, onDismiss: () -> Unit) {
    // Another agent first: that is the point. This one can still be picked (a new chat, maybe with another model).
    var to by rememberSaveable { mutableStateOf(agents.firstOrNull { it.id != from?.id }?.id ?: from?.id) }
    val target = agents.firstOrNull { it.id == to }
    val text = remember(ask) { SecondOpinion.text(ask.question, ask.reply, ask.hadFiles) }
    Sheet(onDismiss) {
        Text("Get a second opinion", color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ButtonRow(Modifier.padding(horizontal = 4.dp).selectableGroup().testTag("opinionAgents"), 6.dp) {
                agents.forEach { a -> SelectChip(a.name, a.id == to, { to = a.id }, height = 48.dp, dot = T.agent(a.color)) }
            }
            if (target != null) {
                // Across machines is said plainly (and read out when the pick changes): the owner decides whether this text may leave the one it is on.
                Text(
                    "This goes to ${target.name}${from?.let { elsewhere(it.baseUrl, target.baseUrl)?.let { w -> ", $w ${it.name}" } }.orEmpty()}. " +
                        "Exactly this text, in a new chat. Nothing is sent until you tap Send there.",
                    color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp,
                    modifier = Modifier.padding(horizontal = 4.dp).testTag("opinionWhere").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                )
            }
            SelectionContainer(Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text(text, color = T.text, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(12.dp).testTag("opinionPreview"))
            }
            Text("Left out: what was attached, and the agent's steps and their output. References such as @file: are written so no agent acts on them.",
                color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 4.dp))
            PillButton("Open in a new chat", { target?.let { onOpen(it.id, text) } }, filled = true, fill = T.gold, height = 48.dp, enabled = target != null, modifier = Modifier.testTag("opinionOpen"))
        }
    }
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
        a != b && !(loop(a) && loop(b)) -> "on another machine than"
        pa != pb && loop(a) -> "which may be on another machine than"
        else -> null
    }
}

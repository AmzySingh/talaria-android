package app.talaria.ui.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.Tailscale
import app.talaria.data.AgentConfig
import app.talaria.ui.common.PillButton
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** What the one button beside [ReachLine.words] does. */
enum class ReachFix(val label: String) { OpenTailscale(Tailscale.OPEN), TryAgain("Try again") }

/** #203: how an agent is, in words: a whole line, and [short] under its name. */
data class ReachLine(val words: String, val short: String, val fix: ReachFix? = null)

/**
 * #203: the one place that says how an agent is, for the new chat, the agent buttons and the open chat. "Ready" is said of an
 * agent that answered, with nothing newer to be found out. Tailscale is only blamed for an agent reached through it.
 */
fun reachLine(agent: AgentConfig?, status: AgentStatus?): ReachLine {
    val name = agent?.name ?: "your agent"
    val short = statusWord(status)
    return when (status?.reach.takeUnless { agent == null || status?.rechecking == true }) {
        Reach.Online -> ReachLine("$name is ready", short)
        Reach.Unreachable -> if (status?.tailscaleOff == true && Tailscale.carries(agent!!.baseUrl)) ReachLine(Tailscale.words(name), "Tailscale is off", ReachFix.OpenTailscale)
            else ReachLine("Can't reach $name.", short, ReachFix.TryAgain)
        Reach.KeyRejected -> ReachLine("$name rejected the key.", short)
        Reach.KeyUnreadable -> ReachLine("Couldn't read $name's key on this phone.", short)
        Reach.Checking, null -> ReachLine("Checking $name…", "Checking…")
    }
}

/** #203: the line above the box of an open chat. Never more than half of the room the conversation has: the rest of it scrolls. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ReachStrip(line: ReachLine, onFix: (ReachFix) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().layout { m, c ->
            val p = m.measure(if (c.hasBoundedHeight) c.copy(minHeight = 0, maxHeight = maxOf(c.maxHeight / 2, 120.dp.roundToPx()).coerceAtMost(c.maxHeight)) else c)
            layout(p.width, p.height) { p.place(0, 0) }
        }.testTag("reachStrip").verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterVertically), itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(line.words, color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp).testTag("reachLine"))
        line.fix?.let { f -> PillButton(f.label, { onFix(f) }, height = 48.dp, modifier = Modifier.testTag("reachFix")) }
    }
}

/** #203: the screen it stands in shows how [ids] are: one shown as unreachable is told of when it is back. */
@Composable
fun ShowsReach(graph: AppGraph, ids: Collection<String>) {
    val status by graph.health.status.collectAsState()
    val front by graph.foreground.collectAsState()
    val locked = app.talaria.ui.common.LocalLocked.current
    val off = ids.filter { id -> status[id].let { it?.reach == Reach.Unreachable && !it.rechecking } }
    LaunchedEffect(off, front, locked) { if (front && !locked) graph.health.seenOff(off) }
}

/** #203: [read]: agents have become reachable, with the app in front and unlocked, and nothing is under way ([busy]). Reads what failed before; never sends. */
@Composable
internal fun WhenBack(graph: AppGraph, busy: Boolean, read: (Map<String, Int>) -> Unit) {
    val came by graph.health.cameBack.collectAsState()
    val front by graph.foreground.collectAsState()
    val locked = app.talaria.ui.common.LocalLocked.current
    LaunchedEffect(came, busy, front, locked) { if (front && !locked && !busy) read(came) }
}

/** #203: says once that agents the owner saw as unreachable are back. In the app only. */
@Composable
fun BackAgain(graph: AppGraph, say: (String) -> Unit) = LaunchedEffect(graph) {
    while (true) {
        val ids = graph.health.nextBack(graph.foreground, graph.locked)
        backWords(graph.agents.value.filter { it.id in ids }.map { it.name })?.let(say)
    }
}

internal fun backWords(names: List<String>): String? = when (names.size) {
    0 -> null
    1 -> "${names[0]} is available again."
    else -> names.dropLast(1).joinToString() + " and ${names.last()} are available again."
}

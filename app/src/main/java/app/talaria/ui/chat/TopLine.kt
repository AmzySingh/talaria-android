package app.talaria.ui.chat

// The top line of a chat: its name, and under it who answers and with which model.

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ModelCatalog
import app.talaria.ui.common.Dot
import app.talaria.ui.common.Ico
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Signature
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * The chat's name, and under it the agent's mark, agent, model and thinking level: one thing to tap, for the picker. A chat without a
 * name has the second line only, and so has a screen that is short for its text size: an approval's command and buttons need the room more
 * (#56). A screen reader hears the name there all the same. It grows with the text. [mark] null: the agent is gone.
 */
@Composable
internal fun ChatNameAndAgent(title: String?, agent: String, mark: Mark?, color: Color, model: String?, unknown: String, unknownShort: String, effort: String?, fast: Boolean, modifier: Modifier = Modifier, onPick: () -> Unit) {
    val name = title?.replace(SPACES, " ")?.trim()?.ifEmpty { null } // one line, also when its words came on several
    val shown = LocalConfiguration.current.screenHeightDp / LocalDensity.current.fontScale >= TITLE_ROOM_DP
    Column(
        modifier.clip(T.small).clickable(role = Role.Button, onClickLabel = "Change agent or model", onClick = onPick).testTag("picker")
            .semantics { if (name != null) heading() }.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        if (name != null && shown) Text(name, color = T.text, fontFamily = Inter, fontSize = 15.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("chatTitle"))
        val first = Modifier.height(with(LocalDensity.current) { LINE.toDp() }) // the mark and the arrow belong to the agent's line, also where more follow
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(if (name != null && !shown) first.semantics { text = AnnotatedString(name) } else first, contentAlignment = Alignment.Center) { if (mark != null) Signature(mark, color, if (name != null && shown) 8.dp else 9.dp) else Dot(T.grey, 8.dp) }
            Box(Modifier.weight(1f, fill = false)) { AgentAndModel(agent, model, unknown, unknownShort, effort, fast) }
            Box(first, contentAlignment = Alignment.Center) { StrokeIcon(Ico.chevronDown, T.text3, 12.dp) }
        }
    }
}

/**
 * #191: "Local · sonnet-5-5 · High · Fast" in the room there is; "claude-" is left out, here only. Without room for all of it the thinking level goes (it is in
 * the picker), then the model's middle, as its end is what differs, and at last the end of the agent's name. Fast
 * (#159, as chosen) is never cut: it goes on a line of its own where the names would have too little left beside it. Where they have too
 * little even so (a narrow phone with large text), the model is under the agent. [model] null: it isn't known (yet), and [unknown]
 * ([unknownShort]) says what is. A screen reader always gets all of it.
 */
@Composable
private fun AgentAndModel(agent: String, model: String?, unknown: String, unknownShort: String, effort: String?, fast: Boolean) = BoxWithConstraints {
    val style = TextStyle(fontFamily = Inter, fontSize = 12.sp, lineHeight = LINE)
    val measurer = rememberTextMeasurer(); val density = LocalDensity.current; val room = constraints.maxWidth
    val full = model?.let { ModelCatalog.shortName(it) } ?: unknown
    val level = effort?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercaseChar() }
    val line = remember(agent, full, unknownShort, level, fast, room, measurer, density) {
        fun wide(s: String) = measurer.measure(s, style, softWrap = false, maxLines = 1).size.width.toFloat()
        val px = room - with(density) { (GAP * 2 + 2.dp).toPx() } - wide("·")
        val short = if (model == null) unknownShort else full.removePrefix("claude-").ifEmpty { full }
        val sign = if (fast) " · Fast" else ""; val more = level?.let { " · $it" }.orEmpty()
        val usual = if (model == null) unknown else short
        listOf(usual + more, usual, short).firstOrNull { wide(agent) + wide(it + sign) <= px }?.let { return@remember Line(wide(agent), it + sign) }
        if (px < wide(LEAST)) return@remember (wide(short + sign) <= room).let { all -> Line(room.toFloat(), if (all) short + sign else cutMiddle(short, 0) { wide(it) <= room }, fastBelow = fast && !all, stacked = true) }
        val below = fast && px - wide(sign) < wide(LEAST)
        val left = if (below) px else px - wide(sign)
        // The model gives way first, down to nearly half of the room; then the agent's name.
        val name = minOf(wide(agent), left - minOf(wide(short), left * 0.45f)).coerceAtLeast(0f)
        Line(name, cutMiddle(short, 0) { wide(it) <= left - name } + if (below) "" else sign, fastBelow = below)
    }
    val who = @Composable { Text(agent, style = style, color = T.text3, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = with(density) { line.name.toDp() } + 1.dp)) }
    val which = @Composable {
        Text(line.model, style = style, color = T.text3, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("pickerModel").semantics { text = AnnotatedString(listOfNotNull(full, level?.let { "$it thinking" }, "Fast".takeIf { fast && !line.fastBelow }).joinToString(", ")) })
    }
    Column {
        if (line.stacked) { who(); which() }
        else Row(horizontalArrangement = Arrangement.spacedBy(GAP)) { who(); Text("·", style = style, color = T.text3); which() }
        if (line.fastBelow) Text("Fast", style = style, color = T.text3, maxLines = 1, modifier = Modifier.testTag("pickerFast"))
    }
}

/** What there is room for: the width of the agent's name, the words after it, whether Fast is under them, and whether the model is under the agent. */
private class Line(val name: Float, val model: String, val fastBelow: Boolean = false, val stacked: Boolean = false)

/** The height, in text at its size, a screen needs before the chat's name is shown. */
private const val TITLE_ROOM_DP = 480f
private val LINE = 17.sp
private val SPACES = Regex("\\s+")
private val GAP = 3.dp // as wide as a space
/** Two names cut shorter than this say nothing. */
private const val LEAST = "Agent… gemin…view"

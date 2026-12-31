package app.talaria.ui.list

// #193: the top of the chat list: the title with Scheduled, search and the menu, and one chip for each agent.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.data.AgentConfig
import app.talaria.ui.agents.AgentStatus
import app.talaria.ui.agents.Reach
import app.talaria.ui.agents.reachLine
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Signature
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay

private val titleStyle get() = TextStyle(fontFamily = Inter, fontSize = 25.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp)
private val pillStyle get() = TextStyle(fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium)

/** What the list's menu offers, in words. */
internal class MenuEntry(val words: String, val icon: ImageVector, val go: () -> Unit)

/**
 * "Chats", Scheduled (its clock, as the other icons), search and the menu on one line. "1 failed" always keeps its words; where that
 * doesn't fit (large text), Scheduled and the icons go on a line of their own.
 */
@Composable
internal fun TopLine(scheduled: Boolean, failedJobs: Int, menu: List<MenuEntry>, /** Something waits for the owner, or an agent works: the wing is open. */ going: Boolean, onScheduled: () -> Unit, onSearch: () -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun wide(text: String, style: TextStyle): Dp = with(density) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp() } + 1.dp
    val words = "$failedJobs failed"
    val title = MARK + MARK_GAP + wide("Chats", titleStyle)
    val roomy = maxOf(48.dp, wide(words, pillStyle) + PILL_PAD * 2 + PILL_ICON + 6.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp)) {
        val all = maxWidth
        val left = all - title - 96.dp - 8.dp
        val tight = roomy - 10.dp
        val oneLine = if (!scheduled) left >= 0.dp else left >= (if (failedJobs > 0) tight else 48.dp)
        val jobs: @Composable (Dp) -> Unit = { room ->
            if (scheduled && failedJobs > 0) FailedPill(words, pad = if (room >= roomy) PILL_PAD else PILL_PAD - 5.dp, onScheduled)
            else if (scheduled) IconTap(onClick = onScheduled, label = "Scheduled", modifier = Modifier.testTag("openScheduled")) { StrokeIcon(Ico.clock, T.text2, 20.dp) }
        }
        val icons: @Composable () -> Unit = {
            IconTap(onClick = onSearch, label = "Search chats", modifier = Modifier.testTag("openSearch")) { StrokeIcon(Ico.search, T.text2, 20.dp) }
            ListMenu(menu)
        }
        if (oneLine) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Title(going); Spacer(Modifier.weight(1f)); jobs(left); icons() }
        else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Title(going)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { jobs(all - 96.dp); Spacer(Modifier.weight(1f)); icons() }
        }
    }
}

private val PILL_PAD = 14.dp
private val PILL_ICON = 17.dp
private val MARK = 25.dp
private val MARK_GAP = 9.dp

@Composable
private fun Title(going: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    app.talaria.ui.chat.Wings(MARK, folded = !going, quiet = true) // never moves here (VIS-14)
    Spacer(Modifier.width(MARK_GAP))
    Text("Chats", modifier = Modifier.semantics { heading() }, maxLines = 1, softWrap = false, style = titleStyle, color = T.text)
}

/** Scheduled while a job has failed: said in words, by the red clock and to screen readers. */
@Composable
private fun FailedPill(words: String, pad: Dp, onClick: () -> Unit) = Row(
    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.pill).background(T.surface, T.pill).border(1.dp, T.fail, T.pill)
        .clickable(role = Role.Button, onClickLabel = "Open scheduled jobs", onClick = onClick).semantics { contentDescription = "Scheduled" }
        .padding(horizontal = pad, vertical = 10.dp).testTag("openScheduled"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
) {
    StrokeIcon(Ico.clock, T.fail, PILL_ICON)
    Text(words, color = T.fail, style = pillStyle, maxLines = 1, softWrap = false)
}

@Composable
private fun ListMenu(entries: List<MenuEntry>) {
    val locked = LocalLocked.current
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(locked) { if (locked) open = false }
    Box {
        IconTap(onClick = { open = true }, label = "Menu", modifier = Modifier.testTag("listMenu")) { StrokeIcon(Ico.dots, T.text2, 20.dp) }
        // Its own window: not drawn at all while the app is locked.
        if (!locked) DropdownMenu(open, onDismissRequest = { open = false }, containerColor = T.raised, shape = T.card, border = androidx.compose.foundation.BorderStroke(1.dp, T.line), tonalElevation = 0.dp) {
            entries.forEach { e ->
                DropdownMenuItem(
                    text = { Text(e.words, color = T.text, fontFamily = Inter, fontSize = 15.sp) }, onClick = { open = false; e.go() },
                    leadingIcon = { StrokeIcon(e.icon, T.text2, 19.dp) }, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), modifier = Modifier.widthIn(min = 176.dp).testTag("menu-${e.words}"),
                )
            }
        }
    }
}

/** The search box in the top line's place, with the keyboard up when it was just asked for. */
@Composable
internal fun SearchLine(model: ChatListModel) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (model.typeAtOnce) { model.typeAtOnce = false; focus.requestFocus(); keyboard?.show() } }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).background(T.surface, T.pill).border(1.dp, T.lineSoft, T.pill).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StrokeIcon(Ico.search, T.text3, 18.dp)
            Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                if (model.search.isEmpty()) Text("Search chats", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    model.search, { model.search = it }, singleLine = true,
                    textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("search").semantics { contentDescription = "Search chats" },
                )
            }
        }
        IconTap(onClick = { model.closeSearch() }, label = "Close search", modifier = Modifier.testTag("closeSearch")) { StrokeIcon(Ico.cross, T.text2, 16.dp) }
    }
}

/** An agent's trouble in a word or two, for its chip; null while all is well. "checking…" only once that has taken a moment. */
@Composable
private fun trouble(s: AgentStatus?): String? {
    var slow by remember { mutableStateOf(false) }
    val checking = s?.reach == Reach.Checking
    LaunchedEffect(checking) { slow = false; if (checking) { delay(CHECKING_MS); slow = true } }
    return when (s?.reach) {
        Reach.Unreachable -> "offline"
        Reach.KeyRejected -> "key rejected"
        Reach.KeyUnreadable -> "key can't be read"
        Reach.Checking -> "checking…".takeIf { slow }
        Reach.Online, null -> null
    }
}

private const val CHECKING_MS = 2_000L

/** All, then each agent with its mark: what the list shows. */
@Composable
internal fun AgentChips(agents: List<AgentConfig>, marks: Map<String, Mark>, health: Map<String, AgentStatus>, chosen: String?, onChoose: (String?) -> Unit) = LazyRow(
    Modifier.fillMaxWidth().selectableGroup(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
) {
    item { FilterChip("All", chosen == null, { onChoose(null) }) }
    items(agents, key = { it.id }) { a ->
        FilterChip(listOfNotNull(a.name, trouble(health[a.id])).joinToString(" · "), chosen == a.id, { onChoose(a.id) },
            Modifier.testTag("filter-${a.name}"), rememberFilterTint()) { Signature(marks[a.id], T.agent(a.color), 9.dp) }
    }
}

/** One filter: tinted when it is the one chosen, no outline. Drawn lower than the 48 dp it takes a tap on. */
@Composable
private fun FilterChip(
    text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    /** How its tint spreads; null: it is there at once. */ tint: FilterTint? = null, leading: (@Composable () -> Unit)? = null,
) = Row(
    modifier.heightIn(min = 48.dp).clip(T.chip).selectable(selected, role = Role.RadioButton, onClick = { if (!selected) tint?.tapped(); onClick() })
        .padding(vertical = 5.dp)
        .then(when {
            !selected -> Modifier
            tint == null -> Modifier.background(T.goldTint, T.chip)
            else -> Modifier.spreads(T.goldTint, T.chip, tint.move)
        })
        .heightIn(min = 38.dp).padding(horizontal = 15.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    leading?.invoke()
    app.talaria.ui.common.ChoiceText(text, selected, if (selected) T.text else T.text2, 14.sp, weight = FontWeight.Normal, overflow = TextOverflow.Ellipsis)
}

/** The only agent: nothing to choose, so its chip says who and how it is, and opens what is known of it. */
@Composable
internal fun OnlyAgent(a: AgentConfig, mark: Mark?, status: AgentStatus?, held: Boolean, onOpen: () -> Unit) = Row(
    Modifier.padding(horizontal = 20.dp).heightIn(min = 48.dp).clip(T.chip).border(1.dp, T.lineTap, T.chip)
        .clickable(role = Role.Button, onClickLabel = "Agent status", onClick = onOpen).testTag("status-${a.name}").semantics(mergeDescendants = true) { stateDescription = reachLine(a, status).short }.padding(horizontal = 14.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Signature(mark, T.agent(a.color), 12.dp)
    val wrong = trouble(status); val said = remember { Steady(wrong) }.of(wrong, held) // "checking…" comes by itself: not under a finger
    Text(listOfNotNull(a.name, said).joinToString(" · "), color = T.text2, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Medium)
}

/** "Cloud is online · 1 working" and Details, under the chips while the list shows one agent of several. */
@Composable
internal fun AgentLine(a: AgentConfig, status: AgentStatus?, tasks: String, onDetails: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val how = when (status?.reach) {
        Reach.Online -> "${a.name} is online"
        Reach.Unreachable -> "${a.name} can't be reached"
        Reach.KeyRejected -> "${a.name} rejected the key"
        Reach.KeyUnreadable -> "${a.name}'s key can't be read"
        Reach.Checking, null -> "Checking ${a.name}…"
    }
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = T.text, fontWeight = FontWeight.Medium)) { append(how) }
        if (tasks.isNotEmpty()) append(" · $tasks")
    }, color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(vertical = 4.dp).testTag("agentLine"))
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "What ${a.name} is doing", onClick = onDetails).padding(horizontal = 12.dp).testTag("agentDetails"),
        contentAlignment = Alignment.Center,
    ) { Text("Details", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
}

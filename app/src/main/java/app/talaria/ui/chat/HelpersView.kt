package app.talaria.ui.chat

// #222: what the agent sent off to work on after its reply: a bar over the message box, the list behind it, and one helper's steps.

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import app.talaria.chat.ChatModel
import app.talaria.helpers.Helper
import app.talaria.helpers.HelperState
import app.talaria.helpers.HelperWatch
import app.talaria.helpers.Helpers
import app.talaria.helpers.LateReports
import app.talaria.history.HelperRows
import app.talaria.history.SentOff
import app.talaria.history.StepOutput
import app.talaria.history.Transcript
import app.talaria.history.Turn
import app.talaria.run.LogItem
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.coversTaps
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The chat's helpers, looked at while the chat is on screen and unlocked, and only while one of them is open or has just ended.
 * [quick]: the steps of one at work are being read. Its report comes into the chat by itself, at a moment nobody is told of: that is looked for too.
 */
@Composable
internal fun rememberHelpers(graph: AppGraph, model: ChatModel, live: List<RunUi>, quick: Boolean): ChatHelpers {
    val sid = model.sessionId ?: return ChatHelpers()
    val agentId = model.agentId
    // Also those the phone has kept, first: Hermes may have summarised their rows away.
    val saved by graph.openHelpers.saved.collectAsState(); val kept = remember(saved, agentId, sid) { saved.of(agentId, sid).map { it.sent } }
    val steps = remember(model.history, kept) { HelperRows.sent(model.history).let { rows ->
        kept.filter { k -> rows.none { it.id == k.id } } + rows.map { r -> kept.firstOrNull { it.id == r.id }?.let { r.copy(helpers = it.helpers, count = it.count) } ?: r }
    } }
    val ended = remember(model.history) { HelperRows.ended(model.history) }
    val open = steps.filterNot { it.over(ended) }
    // A task at work now has sent some off: its step isn't in the history yet.
    val sentNow = live.firstNotNullOfOrNull { s -> s.log.count { it is LogItem.Tool && HelperRows.sendsOff(it) }.takeIf { it > 0 }?.let { s.startedAtMs / 1000.0 to it } }
    val watch = graph.helpers
    val seen by remember(agentId, sid) { watch.seen(agentId, sid) }.collectAsState()
    val locked = LocalLocked.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle; val front by graph.foreground.collectAsState()
    val still by rememberUpdatedState(live.isEmpty())
    LaunchedEffect(agentId, sid, open.map { it.id }, ended, sentNow, locked, front, quick) {
        if (locked || !front || open.isEmpty() && sentNow == null && watch.seen(agentId, sid).value.all.all { it.over }) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var looks = 0; var waited = 0; val atWork = HashSet<String>()
            while (true) {
                val answered = watch.look(agentId, sid, open, ended, sentNow?.first)
                looks++
                val h = watch.seen(agentId, sid).value; val now = h.atMs
                if (answered) graph.openHelpers.note(agentId, sid, open, h)
                // All of a step's helpers are over: Hermes puts their report in the chat within seconds, or some minutes later if the chat is busy.
                if (answered && still && open.any { s -> h.overAt(s).let { it != null && (now - it < Helpers.LATE_MS || atWork.remove(s.id)) } } && (waited++).let { it < 2 || it % 3 == 0 }) model.refreshLatest()
                if (answered && !h.goesOn(open, now) && (sentNow == null || looks > 2)) break
                h.all.forEach { if (!it.over) atWork += it.step }
                delay(if (!answered) 3 * HelperWatch.EVERY_MS else if (quick) HelperWatch.STEPS_EVERY_MS else HelperWatch.EVERY_MS)
            }
        }
    }
    // Hermes has shortened this chat: a step that sent helpers off may be gone with it before the phone knew of it. Asked once while the chat is open.
    var askedBack by remember(agentId, sid) { mutableStateOf(false) }
    LaunchedEffect(agentId, sid, model.compactedOffered, locked, front) { if (model.compactedOffered && !locked && front && !askedBack) { graph.openHelpers.lookBack(agentId, sid, steps); askedBack = true } }
    // Its report is in the chat: over, whatever the last look said.
    val over = ended + steps.filter { it.over(ended) }.map { it.id }
    return ChatHelpers(if (seen.all.any { !it.over && it.step in over }) seen.copy(all = seen.all.filter { it.over || it.step !in over }) else seen, steps, ended)
}

/** A chat's helpers as last looked at, the [steps] that sent them, and the names of the reports the chat has ([HelperRows.ended]). */
internal data class ChatHelpers(val seen: Helpers = Helpers(), val steps: List<SentOff> = emptyList(), val ended: Set<String> = emptySet()) {
    val open: List<SentOff> get() = steps.filterNot { it.over(ended) }
}

/** Read here, it is no news once the app is closed. [turns]: the chat as shown, with the reports that were fetched. */
@Composable
internal fun ReadReports(graph: AppGraph, model: ChatModel, ended: Set<String>, turns: List<Turn>) {
    val locked = LocalLocked.current; val front by graph.foreground.collectAsState(); val elsewhere by graph.elsewhere.collectAsState(initial = true)
    val late = remember(turns) { turns.filter(LateReports::own).mapTo(HashSet()) { LateReports.step(it) } }
    if (model.sessionId != null) LaunchedEffect(model.agentId, model.sessionId, ended, late, locked, front, elsewhere) { if (!locked && front && !elsewhere && (ended.isNotEmpty() || late.isNotEmpty())) graph.openHelpers.seen(model.agentId, ended, late) }
}

/** "under a minute", "4 min", "2 h 10 min". */
internal fun helperTime(ms: Long): String {
    val min = ms / 60_000
    return if (min < 1) "under a minute" else if (min < 60) "$min min" else if (min % 60 == 0L) "${min / 60} h" else "${min / 60} h ${min % 60} min"
}

/** How a helper is, in words: [state] stands out, [more] follows it. No [icon]: it works, and a circle turns. */
private class Said(val icon: ImageVector?, val color: Color, val state: String, val more: String)

@Composable
private fun said(h: Helper, seen: Helpers, agent: String): Said {
    val face = LocalClockFace.current ?: rememberClockFace()
    fun took(what: String) = if (h.startedAtMs == null || h.endedAtMs == null) "" else " · $what ${helperTime(h.endedAtMs - h.startedAtMs)}"
    return when (h.state) {
        HelperState.Working -> if (seen.old) Said(Ico.clock, T.text2, "Working", " · as of ${messageTime(seen.atMs, face)}") else Said(null, T.gold, "Working", h.startedAtMs?.let { " · " + helperTime(seen.atMs - it) }.orEmpty())
        HelperState.Silent -> Said(Ico.clock, T.amber, silentSince(h, face), messageTime(h.startedAtMs, face)?.let { " · started $it" }.orEmpty())
        HelperState.Restarted -> Said(Ico.alert, T.text2, "$agent restarted", " · nobody knows if it finished")
        HelperState.Finished -> Said(Ico.check, T.ok, "Finished", took("took"))
        HelperState.Unfinished -> Said(Ico.cross, T.fail, "Didn't finish", took("stopped after"))
    }
}
private fun silentSince(h: Helper, face: ClockFace) = "No sign of life since ${messageTime(h.lastSignMs ?: h.startedAtMs, face) ?: "it began"}"

@Composable
private fun StateIcon(s: Said, size: androidx.compose.ui.unit.Dp) = if (s.icon == null) Spinner(s.color, size) else StrokeIcon(s.icon, s.color, size)

@Composable
private fun StateLine(s: Said, color: Color, modifier: Modifier = Modifier) = Text(buildAnnotatedString {
    withStyle(SpanStyle(color = if (s.icon == null) T.text2 else s.color, fontWeight = FontWeight.SemiBold)) { append(s.state) }; append(s.more)
}, color = color, fontFamily = Inter, fontSize = 13.sp, lineHeight = 20.sp, modifier = modifier)

/** Over the message box, while a helper works or nobody knows whether one does: how many, and for how long. */
@Composable
internal fun HelpersBar(seen: Helpers, onOpen: () -> Unit) {
    val working = seen.working; val silent = seen.all.filter { it.state == HelperState.Silent }
    if (working.isEmpty() && silent.isEmpty()) return
    val face = LocalClockFace.current ?: rememberClockFace()
    fun many(n: Int) = if (n == 1) "1 helper" else "$n helpers"
    val doubt = working.isEmpty()
    val state = if (doubt) silentSince(silent.maxBy { it.lastSignMs ?: 0 }, face) else "${many(working.size)} working"
    val more = if (doubt) many(silent.size) else if (seen.old) "as of ${messageTime(seen.atMs, face)}" else working.mapNotNull { it.startedAtMs }.minOrNull()?.let { helperTime(seen.atMs - it) }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp).heightIn(min = 48.dp).clip(BAR).background(T.surface).border(1.dp, T.line, BAR)
            .clickable(role = Role.Button, onClickLabel = "Show helpers", onClick = onOpen).padding(horizontal = 13.dp, vertical = 8.dp).testTag("helpersBar"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (doubt || seen.old) StrokeIcon(Ico.clock, if (doubt && !seen.old) T.amber else T.text3, 15.dp) else Spinner(T.gold, 15.dp)
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = if (seen.old) T.text2 else T.text, fontWeight = FontWeight.SemiBold)) { append(state) }; if (more != null) append(" · $more")
        }, color = T.text3, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
        StrokeIcon(Ico.chevronRight, T.text3, 16.dp)
    }
}
private val BAR = RoundedCornerShape(14.dp)

/** A full view over the chat, with its own way back. */
@Composable
private fun Over(title: String, pane: String, back: String, onClose: () -> Unit, tag: String, under: @Composable () -> Unit, body: @Composable () -> Unit) {
    BackHandler(enabled = !LocalLocked.current, onBack = onClose)
    Column(Modifier.fillMaxSize().background(T.bg).coversTaps().statusBarsPadding().navigationBarsPadding().semantics { paneTitle = pane }.testTag(tag)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onClose, label = back, modifier = Modifier.testTag("${tag}Back")) { StrokeIcon(Ico.back, T.text, 22.dp) }
            Column(Modifier.weight(1f).padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp)) {
                Text(title, color = T.text, fontFamily = Inter, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) { under() }
            }
        }
        body()
    }
}

/** The chat's helpers: what each was asked, how it stands, how long. Those still open come first. [step]: only that step's. */
@Composable
internal fun HelpersView(seen: Helpers, step: String?, agent: String, chat: String, signature: @Composable () -> Unit, onClose: () -> Unit, onOpen: (Helper) -> Unit) {
    val order = remember(seen) { seen.all.map { it.step }.distinct().withIndex().associate { it.value to it.index } }
    val shown = seen.all.filter { step == null || it.step == step }.sortedWith(compareBy<Helper>({ it.over }, { -(order[it.step] ?: 0) }, { it.nth }))
    Over("Helpers", "Helpers", "Back to the chat", onClose, "helpers", under = {
        signature(); Text(chat, color = T.text2, fontFamily = Inter, fontSize = 13.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(shown, key = { it.id }) { h ->
                val s = said(h, seen, agent)
                Rule()
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Show its steps") { onOpen(h) }.padding(horizontal = 20.dp, vertical = 13.dp).testTag("helperRow"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.padding(top = 4.dp)) { StateIcon(s, 15.dp) }
                    Column(Modifier.weight(1f)) {
                        Text(h.task, color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        StateLine(s, T.text3)
                    }
                    StrokeIcon(Ico.chevronRight, T.text3, 16.dp, Modifier.align(Alignment.CenterVertically))
                }
            }
            if (shown.any { !it.over }) item { Rule(); Foot("To stop a helper, ask $agent in the chat.", "helpersFoot") }
        }
    }
}

@Composable private fun Rule() = Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
@Composable private fun Foot(text: String, tag: String) = Text(text, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).testTag(tag))

internal fun helperGone(agent: String) = "$agent doesn't have this helper's steps any more."

/** One helper's own chat, as far as it was read. Nothing of it is kept on the phone. */
private class HelperChat(private val client: HermesClient, private val id: String) {
    var rows by mutableStateOf<List<MessageDto>>(emptyList())
    var hasOlder by mutableStateOf(false)
    /** The last read got no answer; [gone]: the agent doesn't have it any more. */
    var failed by mutableStateOf(false)
    var gone by mutableStateOf(false)
    /** The older ones got no answer: said where they would be. */
    var olderFailed by mutableStateOf(false)
    private val oneAtATime = Mutex()

    private suspend fun page(offset: Int) = client.messages(id, PAGE, offset, toolPreviewChars = PREVIEW).data.map { it.markedShort() }
    /** False: no answer. */
    private suspend fun read(f: suspend () -> Unit): Boolean =
        try { f(); gone = false; true } catch (e: ApiException) { gone = e.kind == ApiException.Kind.NotFound; gone }
    /** What is new; after more than a page of it, from there on: what came before is loaded again on the way up. */
    suspend fun latest() {
        failed = !read {
            val page = page(0)
            if (rows.isEmpty() || !Transcript.overlaps(rows, page)) { rows = page; hasOlder = page.size >= PAGE } else rows = Transcript.merge(rows, page)
        }
    }
    /** One at a time. Begun again (scrolled away and back, a new step), it waits until the one that was cut short has ended. */
    suspend fun older() = oneAtATime.withLock {
        if (!hasOlder) return@withLock
        val top = rows.firstOrNull()?.key
        olderFailed = !read { val page = page(rows.size); if (rows.firstOrNull()?.key == top) { hasOlder = page.size >= PAGE; rows = Transcript.merge(page, rows) } }
    }
    /** A step's result, whole. */
    suspend fun whole(row: MessageDto): MessageDto = if (row.talaria_cut == null) row else client.message(id, row.key)

    companion object { const val PAGE = 30; const val PREVIEW = 200 }
}

/** What a helper was asked and what it does, as a chat; only to read. [client]: null once its agent is gone. */
@Composable
internal fun HelperStepsView(h: Helper, seen: Helpers, agent: String, client: HermesClient?, back: String, onCopied: () -> Unit, onClose: () -> Unit) {
    val s = said(h, seen, agent)
    val chat = remember(client, h.id) { client?.let { HelperChat(it, h.id) } }
    var again by remember(chat) { mutableStateOf(0) }
    val locked = LocalLocked.current
    LaunchedEffect(chat, h.messages, h.lastSignMs, h.over, again, locked) { if (!locked) chat?.latest() }
    val list = rememberLazyListState()
    val atBottom = rememberAtBottom(list)
    val rows = chat?.rows.orEmpty()
    val all = remember(rows, h.over) { HelperRows.steps(rows, working = !h.over) }
    val newest = all.lastOrNull()?.id
    LaunchedEffect(newest) { if (atBottom.value) list.scrollToItem(0) }
    val nearTop by remember(list) { derivedStateOf { list.layoutInfo.let { i -> (i.visibleItemsInfo.lastOrNull()?.index ?: 0) >= i.totalItemsCount - 4 } } }
    LaunchedEffect(chat, nearTop, rows.size, chat?.hasOlder, chat?.olderFailed, locked) { if (nearTop && chat?.hasOlder == true && !chat.olderFailed && !locked) chat.older() }
    val open = remember(chat) { mutableStateMapOf<String, Boolean>() }
    var whole by remember(chat) { mutableStateOf<LogItem.Tool?>(null) }
    // Its own first message; the list has only the start of a task it was given in another way.
    val first = rows.firstOrNull()?.takeIf { chat?.hasOlder == false && it.role == "user" && it.display_kind == null }?.let { HelperRows.asked(it.text) }?.ifBlank { null }
    Over(h.task, "Helper", back, onClose, "helperSteps", under = { StateIcon(s, 13.dp); StateLine(s, T.text2) }) {
        LazyColumn(Modifier.fillMaxSize(), list, reverseLayout = true, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Top)) {
            item("foot") {
                Column {
                    if (chat == null || chat.gone) Foot0(helperGone(agent), "helperGone")
                    else if (chat.failed) TryAgain("helperFailed") { again++; chat.failed = false }
                    Foot0(if (h.over) "Only to read." else "Only to read. New steps appear as they are done.", "helperFoot")
                }
            }
            items(all.asReversed(), key = { it.id }) { i ->
                when (i) {
                    is LogItem.You -> UserBubble(i.text, onCopied = onCopied)
                    is LogItem.Note -> Box(Modifier.padding(vertical = 8.dp).testTag("helperSays")) { Answer(app.talaria.history.AnswerCards.plain(i.text, LocalAnswerCards.current), 0, onCopied) }
                    else -> LogLine(Typeset.One(i), { open[it] == true }, { open[it] = open[it] != true }) { whole = it }
                }
            }
            if (chat != null && (chat.hasOlder && !chat.gone || rows.isEmpty() && !chat.failed && !chat.gone)) item("older") { if (chat.olderFailed) TryAgain("helperOlderFailed") { chat.olderFailed = false } else SkeletonRow() }
            else item("asked") {
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel("Asked by $agent", Modifier.padding(top = 14.dp))
                    UserBubble(first ?: h.task, onCopied = onCopied)
                }
            }
        }
    }
    val step = whole
    if (step != null && chat != null) {
        val row = step.fullKey?.let { k -> rows.firstOrNull { it.key == k } }
        // All of it is asked for only now.
        val full by androidx.compose.runtime.produceState(row?.takeIf { it.talaria_cut == null }, step) { if (value == null && row != null) value = try { chat.whole(row) } catch (_: ApiException) { row } }
        full?.let { m -> StepOutputSheet(step, if (m.talaria_cut == null) StepOutput.readable(m.text.trim()) else m.text, m.talaria_cut, agent, onCopied, onDismiss = { whole = null }, row = if (m.talaria_cut == null) (m.tool_name ?: step.tool) to m.text else null) }
        if (row == null) StepOutputSheet(step, step.output, null, agent, onCopied, onDismiss = { whole = null })
    }
}

@Composable private fun TryAgain(tag: String, onClick: () -> Unit) = Text("Couldn't load its steps. Tap to try again.", color = T.text2, fontFamily = Inter, fontSize = 13.5.sp,
    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClick = onClick).padding(vertical = 14.dp).testTag(tag))
@Composable private fun Foot0(text: String, tag: String) = Text(text, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.padding(vertical = 8.dp).testTag(tag))

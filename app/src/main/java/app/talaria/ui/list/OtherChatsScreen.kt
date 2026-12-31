package app.talaria.ui.list

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.SessionDto
import app.talaria.attach.Parts
import app.talaria.chat.ChatSource
import app.talaria.chat.OtherChat
import app.talaria.chat.OtherChats
import app.talaria.data.AgentConfig
import app.talaria.history.JobWords
import app.talaria.history.Transcript
import app.talaria.history.cardsAsWords
import app.talaria.markdown.MarkdownView
import app.talaria.ui.ChatActions
import app.talaria.ui.Screen
import app.talaria.ui.chat.ActionRow
import app.talaria.ui.chat.FooterAction
import app.talaria.ui.chat.MessageTime
import app.talaria.ui.chat.REACH
import app.talaria.ui.chat.RECEIVED
import app.talaria.ui.chat.SIDE
import app.talaria.ui.chat.UserBubble
import app.talaria.ui.chat.rememberClockFace
import app.talaria.ui.chat.rememberGuardedCopy
import app.talaria.ui.chat.shareText
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.readingWidth
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/**
 * #159, §5.8a: "Job results" and "Other Hermes chats", from the chat list's menu. [copyOf]: a copy of that chat the chat list
 * holds (agent, original's id). [onOpen]: a copy, as an ordinary chat.
 */
@Composable
fun OtherChatsScreen(graph: AppGraph, screen: Screen.OtherChats, copyOf: (String, String) -> SessionDto?, onOpen: (String, SessionDto) -> Unit, onEditAgent: (String) -> Unit, onBack: () -> Unit) {
    val agents by graph.agents.collectAsState()
    val locked = LocalLocked.current
    val model = remember(screen) { screen.held ?: OtherChats(graph, screen.jobs).also { screen.held = it } }
    LaunchedEffect(agents, locked) { if (!locked && !screen.alone) model.open(agents) } // nothing is asked from behind the lock
    // One whose agent was removed, or got another address or key, is no longer shown.
    val chat = screen.chat?.takeIf { c -> agents.any { it.id == c.agent.id } && c.valid() }
    if (chat != null) OtherChatView(graph, chat, copyOf(chat.agent.id, chat.session.id), onOpen) { if (screen.alone) onBack() else screen.chat = null }
    else if (screen.alone) LaunchedEffect(Unit) { onBack() }
    else OtherChatsList(graph, screen, model, agents, onEditAgent, onBack)
}

@Composable
private fun TopBar(title: String, under: String?, onBack: () -> Unit, end: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
        Column(Modifier.weight(1f).padding(start = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Text(title, color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("otherTitle").semantics { heading() })
            if (under != null) Text(under, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        end()
    }

@Composable
private fun Note(text: String, tag: String, says: Boolean = false) = Text(text, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp,
    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).testTag(tag).then(if (says) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OtherChatsList(graph: AppGraph, screen: Screen.OtherChats, model: OtherChats, agents: List<AgentConfig>, onEditAgent: (String) -> Unit, onBack: () -> Unit) {
    val health by graph.health.status.collectAsState()
    val marks = remember(agents) { Signatures.of(agents) }
    val only = agents.firstOrNull { it.id == screen.only }
    val shown = if (only != null) listOf(only) else agents
    val rows = model.rows(shown)
    val reading = model.reading(shown)
    val face = rememberClockFace()
    val what = if (screen.jobs) "job results" else "other chats"
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        TopBar(if (screen.jobs) "Job results" else "Other Hermes chats", null, onBack) {
            if (reading) Box(Modifier.padding(14.dp).semantics { contentDescription = "Loading" }) { Spinner(T.text3, 16.dp) }
            else IconTap(onClick = { model.refresh(shown) }, label = "Refresh", modifier = Modifier.testTag("otherRefresh")) { StrokeIcon(Ico.retry, T.text2, 19.dp) }
        }
        if (agents.size > 1) AgentChips(agents, marks, health, only?.id) { screen.only = it }
        PullToRefreshBox(isRefreshing = reading && rows.isNotEmpty(), onRefresh = { model.refresh(shown) }, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().testTag("otherList"), state = screen.at, contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 32.dp)) {
                item("about") { Note(if (screen.jobs) "What your scheduled jobs wrote, newest first. Read only." else "Chats you had with your agents outside Talaria, newest first. Read only.", "otherAbout") }
                items(shown.filter { model.problem(it) != null }, key = { "problem:${it.id}" }) { a -> Problem(graph, a, model.problem(a), rows.any { it.agent.id == a.id }, onTry = { model.tryAgain(a) }, onEdit = { onEditAgent(a.id) }) }
                items(rows, key = { it.key }) { r ->
                    val running = screen.jobs && r.session.ended_at == null
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.row).clickable(role = Role.Button, onClickLabel = "Read this chat") { screen.chat = OtherChat(graph, r.agent, r.session) }
                            .padding(12.dp).testTag("other-${r.session.id}"),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.semantics { contentDescription = r.agent.name }) { Signature(marks[r.agent.id], T.agent(r.agent.color), 12.dp, Modifier.padding(top = 5.dp)) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(r.title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(rememberTimeLabel(r.session.activityEpoch, face), color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = 1)
                            }
                            val under = listOfNotNull(r.agent.name.takeIf { agents.size > 1 && only == null }, ChatSource.of(r.session.source).name.takeIf { !screen.jobs }, if (running) "Not finished yet" else JobWords.NO_ANSWER.takeIf { r.session.end_reason == NO_OUTPUT })
                            if (under.isNotEmpty()) Text(under.joinToString(" · "), color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (rows.isEmpty() && !reading && shown.none { model.problem(it) != null }) item("none") { Note("No $what on ${only?.name ?: agents.singleOrNull()?.name ?: "your agents"}.", "otherNone") }
                if (model.moved(shown)) item("moved") { Note("The list has changed since you opened it. Refresh to see it whole.", "otherMoved", says = true) }
                when {
                    model.loadingMore -> item("loadingMore") { Box(Modifier.fillMaxWidth().padding(16.dp).semantics { contentDescription = "Loading" }, contentAlignment = Alignment.Center) { Spinner(T.text3, 16.dp) } }
                    model.hasMore(shown) -> item("more") { Box(Modifier.padding(12.dp)) { PillButton("Show more", { model.more(shown) }, height = 48.dp, modifier = Modifier.testTag("otherMore")) } }
                    // Hermes can't be asked which apps it has chats from: one it no longer uses isn't looked for.
                    !screen.jobs && rows.isNotEmpty() && !reading -> item("end") { Note("Older chats from an app an agent is no longer connected to may be missing.", "otherEnd") }
                }
            }
        }
    }
}

/** Why an agent couldn't be read, and the way out. [some]: chats of it are shown all the same. */
@Composable
private fun Problem(graph: AppGraph, a: AgentConfig, why: ApiException?, some: Boolean, onTry: () -> Unit, onEdit: () -> Unit) {
    if (why == null) return
    val toaster = LocalToaster.current
    val noTailscale = remember(why) { why.kind == ApiException.Kind.Network && app.talaria.Tailscale.off(graph.context) }
    val words = when (why.kind) {
        ApiException.Kind.Network, ApiException.Kind.Unauthorized, ApiException.Kind.Unavailable, ApiException.Kind.RateLimited -> ChatActions.errorText(a, why, noTailscale)
        else -> "${a.name} couldn't send these chats."
    }
    Column(Modifier.padding(bottom = 8.dp)) {
        Note(words + if (some) " Not all of its chats may be shown." else "", "otherProblem-${a.name}", says = true)
        app.talaria.ui.common.ButtonRow(Modifier.padding(horizontal = 12.dp)) {
            PillButton("Try again", onTry, height = 48.dp, modifier = Modifier.testTag("otherTry-${a.name}").semantics { contentDescription = "Try ${a.name} again" })
            if (why.kind == ApiException.Kind.Unauthorized) PillButton("Edit agent", onEdit, height = 48.dp, modifier = Modifier.semantics { contentDescription = "Edit agent ${a.name}" })
            if (noTailscale) PillButton(app.talaria.Tailscale.OPEN, { app.talaria.Tailscale.openOr(graph.context, toaster) }, height = 48.dp)
        }
    }
}

/** One of them: what was said, and "Continue in Talaria". No message box, no approvals, nothing that changes it without saying so. */
@Composable
private fun OtherChatView(graph: AppGraph, chat: OtherChat, listed: SessionDto?, onOpen: (String, SessionDto) -> Unit, onClose: () -> Unit) {
    val pages = chat.pages ?: return
    val locked = LocalLocked.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    BackHandler(enabled = !locked, onBack = onClose)
    DisposableEffect(chat) { chat.here = true; onDispose { chat.here = false; chat.toOpen = null } }
    LaunchedEffect(chat, pages, locked) { if (!locked && pages.rows.isEmpty() && !pages.failed) pages.loadMore() }
    // The copy opens once the app is unlocked, and only over this chat.
    val tasks by graph.tasksOpen.collectAsState() // nor under the tasks sheet
    LaunchedEffect(chat.toOpen, locked, tasks) { val to = chat.toOpen; if (to != null && !locked && !tasks) { chat.toOpen = null; onOpen(chat.agent.id, to) } }
    // Null until the phone has been read: nothing is offered before it is known whether there is a copy.
    val saved by produceState<Map<String, String>?>(null, chat) { graph.store.copies.collect { value = it } }
    // The one way on from here, by the button under the chat or already asked for on the chat list.
    val going = saved != null && !chat.busy
    val go = { chat.copyId(saved.orEmpty(), listed)?.let { chat.openCopy(toaster, it, listed) } ?: chat.continueHere(toaster) }
    LaunchedEffect(chat, chat.goesOn, going, locked) { if (chat.goesOn && going && !locked) { chat.goesOn = false; go() } }
    val face = rememberClockFace()
    val cards = app.talaria.ui.chat.LocalAnswerCards.current // its last reply's buttons can't be tapped here: words, as everywhere outside a chat
    val copy = rememberGuardedCopy { toaster.show("Copied") }
    val turns = remember(pages.rows, cards) { Transcript.turns(pages.rows).map { it.cardsAsWords(cards) } }
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        TopBar(OtherChats.titleOf(chat.session), listOf(chat.agent.name, chat.source.name, rememberTimeLabel(chat.session.activityEpoch, face)).filter { it.isNotBlank() }.joinToString(" · "), onClose)
        androidx.compose.runtime.CompositionLocalProvider(app.talaria.ui.chat.LocalClockFace provides face) { // one for all of them, as in a chat
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("otherChat"), reverseLayout = true, contentPadding = PaddingValues(start = MARGINS / 2, end = MARGINS / 2, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Under the last message, scrolling with it: large text or a short screen never loses the chat behind it.
            item("continue") { Continue(Modifier.readingWidth(MARGINS), chat, saved != null, chat.copyId(saved.orEmpty(), listed), { chat.lookAgain(toaster) }) { go() } }
            items(turns.asReversed(), key = { it.key }) { t ->
                Column(Modifier.readingWidth(MARGINS), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val with = Parts.line(t.userImages, t.userFiles)
                    if (t.machine) { if (t.result.isNotBlank()) MarkdownView(t.result) } else t.userText?.takeIf { it.isNotBlank() || with.isNotBlank() }?.let { UserBubble(it, with, sentAtMs = t.sentAtMs) }
                    val (mark, words) = if (chat.job && t.readable.isNotBlank()) JobWords.result(t.readable) else null to t.readable
                    if (words.isNotBlank()) MarkdownView(words)
                    // As under a reply in a chat, and only under an answer: not under what was said on the way to one. What is read is what is taken along.
                    if (words.isNotBlank() && t.answer.isNotBlank()) Box(Modifier.padding(top = REACH - 8.dp)) {
                        ActionRow({ MessageTime(RECEIVED, t.repliedAtMs, Modifier.padding(horizontal = SIDE)) }, timeAtEnd = true) {
                            FooterAction("Copy", "Copy answer", "copyAnswer") { copy(words) }
                            FooterAction("Share", "Share answer", "share") { shareText(context, words) }
                        }
                    }
                    // What went wrong, or that there was nothing to say: never just silence.
                    val how = t.notice.ifBlank { mark ?: when {
                        !chat.job || chat.running || t !== turns.last() || t.answer.isNotBlank() -> ""
                        chat.session.end_reason != NO_OUTPUT && t.endsWithAnswer -> JobWords.NOTHING
                        else -> JobWords.NO_ANSWER
                    } }
                    if (how.isNotBlank()) Text(how, color = T.text3, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("otherNotice"))
                }
            }
            item("older") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        pages.loading -> Box(Modifier.padding(16.dp).semantics { contentDescription = "Loading" }) { Spinner(T.text3, 16.dp) }
                        pages.failed -> PillButton("Couldn't load these messages. Try again", { scope.launch { pages.loadMore() } }, height = 48.dp, modifier = Modifier.testTag("otherOlder"))
                        pages.hasMore -> PillButton("Show older messages", { scope.launch { pages.loadMore() } }, height = 48.dp, modifier = Modifier.testTag("otherOlder"))
                        else -> Text(if (turns.isEmpty()) "No messages in this chat." else "The start of the chat", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                    }
                }
            }
        }
        }
    }
    if (chat.asking) ConfirmDialog(
        "End the original and continue here?",
        "This chat is still open ${chat.source.where}. Talaria gets a copy to carry on in, and the original is marked as ended: " +
            (if (chat.source.messaging) "your next message there starts a new chat. " else "your next message there may start a new chat. ") +
            "Nothing in it is deleted. If ${chat.agent.name} is working in it now, wait until that is done.",
        "Copy and end it", onConfirm = { chat.continueHere(toaster, told = true) }, onDismiss = { chat.asking = false })
}

@Composable
private fun Continue(modifier: Modifier, chat: OtherChat, read: Boolean, copy: String?, onLook: () -> Unit, onContinue: () -> Unit) =
    Column(modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(when {
            copy != null -> "You have a copy of this chat in Talaria."
            chat.running -> "This run hasn't finished yet. Once it has, you can continue it here."
            chat.stillOpen -> "Still open ${chat.source.where}. Continuing here makes a copy and marks the original as ended."
            else -> "Continuing makes a copy to carry on in. The original stays as it is."
        }, color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("continueNote").semantics { liveRegion = LiveRegionMode.Polite })
        when {
            copy != null -> GoldButton(if (chat.busy) "One moment…" else "Open the copy", onContinue, Modifier.testTag("openCopy"), enabled = !chat.busy)
            chat.running -> PillButton(if (chat.busy) "One moment…" else "Look again", onLook, height = 48.dp, modifier = Modifier.testTag("lookAgain"))
            else -> GoldButton(if (chat.busy) "One moment…" else "Continue in Talaria", onContinue, Modifier.testTag("continueHere"), enabled = read && !chat.busy)
        }
    }

/** Left and right of what is read, together. */
private val MARGINS = 32.dp

/** How Hermes books a job's run without a last answer (`cron/scheduler_bookkeeping.py`). */
private const val NO_OUTPUT = "cron_incomplete_no_output"

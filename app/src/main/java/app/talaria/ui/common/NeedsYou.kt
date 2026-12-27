package app.talaria.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.data.AgentConfig
import app.talaria.data.chatKey
import app.talaria.run.RunUi
import app.talaria.run.asksOwner
import app.talaria.run.waitsForOwner
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * #53: a task of a chat other than [except] that waits for the owner (an approval or a question): the one whose question
 * has waited longest.
 * Notices aren't shown while the app is open, so this is how the owner hears of it.
 */
fun needsYou(states: List<RunUi>, except: String?): RunUi? =
    states.filter { it.sessionId != null && it.outcome == null && asksOwner(it) && chatKey(it.agentId, it.sessionId) != except }.minByOrNull { s -> s.prompts.minOf { it.receivedAtMs } }

/**
 * 1.10.0: every task the app follows, those waiting for the owner first (longest waiting first), then the rest oldest
 * first. The order only changes when a task starts or stops waiting, never as it works, so a row stays under the finger.
 */
fun trackedTasks(states: List<RunUi>): List<RunUi> =
    states.filter { it.sessionId != null && it.outcome == null && !it.sendFailed }
        .sortedWith(compareBy<RunUi>({ if (asksOwner(it)) 0 else 1 }, { s -> if (asksOwner(s)) s.prompts.minOf { it.receivedAtMs } else s.startedAtMs }, { it.localId }))

/**
 * How many of [tasks] need the owner, work, and are to check: nobody knows how it stands with those until they are looked at
 * (given up in the background, lost in a restart of the agent, or waiting for the owner when the connection was lost).
 */
class TaskCounts(tasks: List<RunUi>) {
    val needYou = tasks.count(::asksOwner)
    val toCheck = tasks.count { !asksOwner(it) && (it.parked || it.phase == app.talaria.run.RunPhase.Unknown || waitsForOwner(it)) }
    val working = tasks.size - needYou - toCheck
}

/** HOME-9: "1 needs you · 2 working · 1 to check · 1 to read": the parts that aren't zero, for the bar, the sheet, the notice and the widget. */
fun countsWords(needYou: Int, working: Int, toCheck: Int, toRead: Int = 0): String = listOfNotNull(
    needYou.takeIf { it > 0 }?.let { if (it == 1) "1 needs you" else "$it need you" },
    working.takeIf { it > 0 }?.let { "$it working" },
    toCheck.takeIf { it > 0 }?.let { "$it to check" },
    toRead.takeIf { it > 0 }?.let { "$it to read" },
).joinToString(" · ")

fun tasksWords(tasks: List<RunUi>): String = TaskCounts(tasks).let { countsWords(it.needYou, it.working, it.toCheck) }

/**
 * 1.10.0: in place of the bar that named one chat, "M need you · N working" while a task of another chat than [except] is
 * followed; a tap shows them all. While one of them waits for the owner it is gold, outlined, with an icon and what needs the
 * owner in bold; otherwise a quiet line (VIS-3).
 */
@Composable
fun TasksBar(states: List<RunUi>, except: String?, tag: String, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val tasks = trackedTasks(states)
    if (tasks.none { chatKey(it.agentId, it.sessionId!!) != except }) return
    val waiting = tasks.any { asksOwner(it) && chatKey(it.agentId, it.sessionId!!) != except }
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).then(if (waiting) Modifier.background(T.goldTint).border(1.dp, T.goldBorder, T.small) else Modifier)
            .clickable(role = Role.Button, onClickLabel = "Show all tasks", onClick = onOpen).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (waiting) StrokeIcon(Ico.alert, T.gold, 16.dp) else app.talaria.ui.chat.Wings(16.dp, quiet = true)
        val words = tasksWords(tasks); val first = words.substringBefore(" · ") // what needs the owner, when there is any
        Text(buildAnnotatedString {
            if (waiting) { withStyle(SpanStyle(color = T.text, fontWeight = FontWeight.SemiBold)) { append(first) }; append(words.removePrefix(first)) } else append(words)
        }, color = T.text2, fontFamily = Inter, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (waiting) Text("Show", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        else StrokeIcon(Ico.chevronDown, T.text2, 16.dp, Modifier.rotate(-90f))
    }
}

/** What a chat without a known name is called: the start of its [message], without the agent's words quoted in it. */
fun firstWords(message: String): String = app.talaria.history.StepOutput.clip(app.talaria.history.ReplyQuote.split(message).second.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim(), 40)

/** A chat with something new to read, as the tasks sheet lists it. */
class ReadyChat(val agentId: String, val sessionId: String, val title: String)

/**
 * 1.10.0: all the tasks in one place: which agent, which chat, what it is doing, and how long: for one that waits, how long
 * is left to answer (HOME-5). A tap opens its chat; approving and stopping stay in the chat. [title]: the chat's, if the list
 * knows it. [elapsedMs]: the clock the approval cards read. [ready]: chats with something new to read and no task, last (OUT-4).
 */
@Composable
fun TasksSheet(states: List<RunUi>, agents: List<AgentConfig>, title: (RunUi) -> String?, onOpen: (RunUi) -> Unit, onDismiss: () -> Unit, elapsedMs: () -> Long = android.os.SystemClock::elapsedRealtime,
               ready: List<ReadyChat> = emptyList(), onReady: (ReadyChat) -> Unit = {}) {
    val tasks = trackedTasks(states)
    val now = app.talaria.ui.chat.rememberNow(tasks.any { !waitsForOwner(it) })
    val marks = remember(agents) { Signatures.of(agents) }
    Sheet(onDismiss) {
        Text(tasksWords(tasks).ifEmpty { "Nothing is running" }, color = T.text, fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp).semantics { heading() }.testTag("tasksTitle"))
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tasks.forEach { s ->
                val agent = agents.firstOrNull { it.id == s.agentId }
                val chat = title(s)?.takeIf { it.isNotBlank() } ?: firstWords(s.userText)
                val asks = asksOwner(s)
                val doing = if (asks) app.talaria.run.askWords(s) else if (waitsForOwner(s)) app.talaria.run.rowWords(s, "") else app.talaria.ui.chat.liveLineText(s)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(T.row).clickable(role = Role.Button, onClickLabel = "Open this chat") { onOpen(s) }
                        .padding(horizontal = 8.dp, vertical = 8.dp).semantics(mergeDescendants = true) {}.testTag("task-${s.localId}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (agent != null) Signature(marks[agent.id], T.agent(agent.color), 12.dp) else Dot(T.grey, 9.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(chat, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${agent?.name ?: "An agent"} · $doing", color = if (asks) T.gold else T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (waitsForOwner(s)) Text(rememberTimeToAnswer(s, agent?.approvalTimeoutMinutes ?: app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES, elapsedMs), color = if (asks) T.gold else T.text3, fontFamily = Inter, fontSize = 12.5.sp,
                        maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.widthIn(max = 120.dp).testTag("timeToAnswer"))
                    else if (s.startedAtMs > 0) Text(app.talaria.ui.chat.clock(now - s.startedAtMs), color = T.text3, fontFamily = Inter, fontSize = 12.5.sp)
                }
            }
            if (ready.isNotEmpty()) Text("Ready to read", color = T.text2, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 2.dp).semantics { heading() }.testTag("readyToRead"))
            ready.forEach { r ->
                val agent = agents.firstOrNull { it.id == r.agentId }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(T.row).clickable(role = Role.Button, onClickLabel = "Open this chat") { onReady(r) }
                        .padding(horizontal = 8.dp, vertical = 8.dp).testTag("ready-${r.sessionId}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (agent != null) Signature(marks[agent.id], T.agent(agent.color), 12.dp) else Dot(T.grey, 9.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(r.title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (agent != null) Text(agent.name, color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

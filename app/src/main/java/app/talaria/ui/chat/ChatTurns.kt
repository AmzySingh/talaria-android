package app.talaria.ui.chat

// The turns of a chat: from its history, and the one still working.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.input.key.key
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatModel
import app.talaria.chat.ModelCatalog
import app.talaria.history.Turn
import app.talaria.run.Conn
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.common.IconTap
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.draw.alpha
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.delay
/** What a helper sent back after the reply. Hermes's own words for the model aren't shown. */
@Composable
internal fun HelperResult(text: String, onCopied: () -> Unit) {
    val long = text.length > 400
    var open by androidx.compose.runtime.saveable.rememberSaveable(text) { mutableStateOf(!long) }
    val copy = rememberGuardedCopy(onCopied)
    Column(Modifier.fillMaxWidth().background(T.surface, T.card).border(1.dp, T.lineCard, T.card).padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 14.dp).testTag("helperResult"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Result from a helper", color = T.text2, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).semantics { heading() })
            // #56: all of it, open or not.
            IconTap(onClick = { copy(text) }, label = "Copy the helper's result", modifier = Modifier.testTag("copyHelper")) { app.talaria.ui.common.CopyIcon() }
        }
        Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (open) Answer(text, 0, onCopied, complete = true)
            else Text(app.talaria.markdown.markMatches(androidx.compose.ui.text.AnnotatedString(text.take(300).trimEnd() + "…"), app.talaria.markdown.LocalFindWords.current, app.talaria.markdown.findMark()), color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp,
                modifier = Modifier.clip(T.small).clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Show all") { open = true })
            // #56: a long one can close again.
            if (long && open) Text("Show less", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.heightIn(min = 44.dp).clip(T.small).clickable(role = androidx.compose.ui.semantics.Role.Button) { open = false }.padding(vertical = 12.dp).testTag("helperLess"))
        }
    }
}

/** A finished turn from history. */
@Composable
internal fun HistoryTurn(
    model: ChatModel, turn: Turn, agentName: String, onCopied: () -> Unit, onEdit: (() -> Unit)?,
    limit: app.talaria.run.ModelLimit?, onFix: ((Fix) -> Unit)?,
    chatLine: String?, onShowAll: (app.talaria.run.LogItem.Tool) -> Unit, last: Boolean = false,
    onDetails: (app.talaria.chat.ReplyDetails) -> Unit = {}, onSecondOpinion: ((OpinionAsk) -> Unit)? = null, onChanges: (List<app.talaria.history.FileChange>) -> Unit = {},
    onShowInResults: ((ResultsAsk) -> Unit)? = null,
    /** #118: (the question, whether something was attached to it). */
    onReusable: ((String, Boolean) -> Unit)? = null,
    /** Its work log is about to open or close (or to show other steps). */
    onLog: () -> Unit = {},
    /** READ-6: the one other agent there is, by name. */
    otherAgent: String? = null,
    /** #223: the turn with the question its task began with: another one than [turn] if that is what was added to it. */
    question: Turn = turn,
) {
    val meta = model.meta[turn.key]
    val details = model.details[turn.key]
    // Whether it went wrong, as this phone saw it end; otherwise only on real signs: a notice, a cut reply, or no answer in the chat's last turn (a turn after it may be the same task, steered).
    val endedBadly = turn.notice.isNotBlank() || if (meta != null) meta.stopped || meta.error != null else turn.cut || (!turn.endsWithAnswer && last)
    // Details outlive the in-memory turn metadata. Reopened replies keep their own summary, never clickable chat totals.
    val replyFooter = meta?.footer ?: details?.let { app.talaria.chat.Footer(it.model, it.fallback, it.usage?.tokens, it.usage?.cost, it.asked) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        val said = model.saidIn(turn)
        if (said.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            said.forEachIndexed { i, (words, at) ->
                UserBubble(words, if (i == 0) app.talaria.attach.Parts.line(turn.userImages, turn.userFiles) else "", onCopied = onCopied, sentAtMs = at ?: meta?.sentAtMs,
                    unread = MAY_STILL_GET.takeIf { turn.added && turn.unanswered }, modifier = if (i == 0) Modifier.marksQuestion() else Modifier)
            }
        }
        if (turn.machine) HelperResult(turn.result, onCopied)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            turn.plan?.let { PlanCard(it, stopped = endedBadly) }
            val log = remember(turn.log, meta?.liveLog, details) { (details?.timed(turn.log) ?: turn.log).ifEmpty { meta?.takeIf { !it.part }?.liveLog.orEmpty() } } // READ-9: with the times this phone saw
            if (log.isNotEmpty()) {
                val workedMs = meta?.workedMs ?: if (turn.startedAt != null && turn.endedAt != null) ((turn.endedAt - turn.startedAt) * 1000).toLong() else null
                WorkLog(
                    items = log, running = false,
                    title = if (meta?.restartedAfter != null) restartTitle(meta.restartedAfter) else doneTitle(workedMs, log.count { it is app.talaria.run.LogItem.Tool }, log.count { it is app.talaria.run.LogItem.Tool && it.status == app.talaria.run.StepStatus.Fail }, meta?.stopped == true),
                    liveLine = null, elapsed = null,
                    open = model.logOpen[turn.key] == true, onToggle = { onLog(); model.logOpen[turn.key] = model.logOpen[turn.key] != true },
                    isStepOpen = { model.stepOpen[it] == true }, onToggleStep = { model.stepOpen[it] = model.stepOpen[it] != true },
                    onShowAll = onShowAll,
                    failedOnly = model.failedOnly[turn.key] == true, onFailedOnly = { onLog(); model.failedOnly[turn.key] = it },
                    endedBadly = endedBadly,
                    foldRepeats = turn.log.isNotEmpty(), // 1.11.0 (#117): the saved history's own steps, never the live log kept in its place
                )
            }
            // A finished reply: its trailing sources become a button. Copy and Share keep the full original text.
            val cited = remember(turn.answer, turn.pages) { app.talaria.links.Sources.read(turn.answer, turn.pages) }
            // #117 (7): words chosen in the reply can be looked for in this reply's own step results (the steps only the stream gave are previews).
            val steps = remember(log) { log.filterIsInstance<app.talaria.run.LogItem.Tool>() }
            val results = remember(steps, turn.log.isEmpty(), onShowInResults) { onShowInResults?.takeIf { steps.isNotEmpty() }?.let { f -> { w: String -> f(ResultsAsk(w, steps, previews = turn.log.isEmpty())) } } }
            if (turn.answer.isBlank() && turn.answerImages == 0) { if (turn.readable.isNotBlank() && !turn.goesOn) Box(Modifier.testTag("lastNote")) { Answer(turn.readable, 0, onCopied, turn.pages) } }
            else androidx.compose.runtime.CompositionLocalProvider(app.talaria.markdown.LocalCodeWraps provides remember(model, turn.key) { app.talaria.markdown.CodeWraps(model.wrapped, turn.key) }, app.talaria.ui.common.LocalShowInResults provides results) {
                Answer(cited.text, turn.answerImages, onCopied, turn.pages)
            }
            val receivedAt = turn.repliedAtMs ?: meta?.repliedAtMs
            val shows = details?.takeIf { it.says }?.let { d -> { onDetails(d) } }
            // Its result comes as a row of its own, at a moment nobody is told of: when the chat is opened again it is there, or it was lost.
            if (turn.helperOut) Text("A helper is still working on this. Its result appears further down when you open this chat or come back to the app. It can get lost if the chat stays busy for a few minutes.", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("helperOut"))
            if (turn.answer.isNotBlank()) AnswerFooter(turn.answer, onCopied, onEdit?.takeIf { meta?.error == null }, chatLine, cited, shows,
                changes = turn.changes, onChanges = { onChanges(turn.changes) },
                // #109: a reply that is whole (not failed, stopped, cut off or followed by Hermes's notice), to the owner's own question.
                onSecondOpinion = onSecondOpinion?.takeIf { meta?.error == null && meta?.stopped != true && turn.notice.isBlank() && turn.endsWithAnswer && !turn.cut && !turn.machine }?.let { f -> question.userText?.let { q -> { (question.userImages > 0 || question.userFiles.isNotEmpty()).let { had -> f(OpinionAsk(if (had) app.talaria.attach.Parts.ownWords(q) else q, turn.answer, had)) } } } },
                // #118: a whole reply to the owner's own words.
                // Review r1: a reply that ended (as for a second opinion), and only the owner's own words, never a quote of the agent's.
                onReusable = onReusable?.takeIf { meta?.error == null && meta?.stopped != true && turn.notice.isBlank() && turn.endsWithAnswer && !turn.cut && !turn.machine }
                    ?.let { f -> question.userText?.let { app.talaria.chat.Playbooks.ownWords(it) }?.takeIf { it.isNotBlank() }?.let { q -> { f(q, question.userImages > 0 || question.userFiles.isNotEmpty()) } } },
                otherAgent = otherAgent, receivedAtMs = receivedAt)
            else if (turn.answerImages > 0) MessageTime(RECEIVED, receivedAt) // a picture alone: there is nothing to copy
            // Hermes's own words about it, unless the card says what happened.
            if (turn.notice.isNotBlank() && meta?.error == null) Text(turn.notice, color = T.text3, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("notice"))
            AnsweredBy(replyFooter, shows)
            meta?.error?.let {
                // DEC-4: of the saved steps and the ones this phone saw, whichever are more: words added to a task end its turn here.
                val done = if (app.talaria.run.ownSteps(turn.log).size >= app.talaria.run.ownSteps(meta.liveLog).size) turn.log else meta.liveLog
                ErrorCard(it, agentName, limit, pictures = model.picturesAbout(), steps = app.talaria.run.finishedSteps(done), onFix = onFix)
            }
        }
    }
}

/** DEC-8: no clock: when it stopped isn't known. */
private fun restartTitle(steps: Int) = "Stopped by a restart · $steps ${if (steps == 1) "step" else "steps"}"
/** READ-8: " · 1 step failed". */
internal fun failedWords(n: Int) = " · $n ${if (n == 1) "step" else "steps"} failed"

fun doneTitle(workedMs: Long?, steps: Int, failed: Int, stopped: Boolean): String {
    val stepWord = if (steps == 1) "step" else "steps"
    return buildString {
        append(if (workedMs != null && workedMs > 0) "Worked for ${worked(workedMs)}" else "Worked")
        append(" · $steps $stepWord")
        if (failed > 0) append(failedWords(failed))
        if (stopped) append(" · stopped")
    }
}

/** [loading]: #142, the label of a model the agent's switcher is loading; it takes the place of "Thinking…" while the stream is live. */
fun liveLineText(s: RunUi, loading: String? = null): String = when {
    s.conn == Conn.Reconnecting && !app.talaria.run.waitsForOwner(s) -> "Agent still working, reconnecting…"
    s.error is RunError.Compressing -> "Shortening this chat…"
    s.phase == RunPhase.Sending -> "Sending…"
    s.lost -> "Stopped by a restart"
    s.stopping -> "Stopping…" // before the two below: a prompt left open is no longer the owner's to answer
    s.phase == RunPhase.WaitingApproval -> "Waiting for your approval"
    s.phase == RunPhase.WaitingAnswer -> "Waiting for your answer"
    // While polling, the log is out of date: the status says which tool is open now.
    s.polling && s.statusTool != null -> "${app.talaria.run.doingFor(s.statusTool)} ${s.statusTool}"
    s.polling && s.statusProgress -> "Thinking…"
    s.currentStep != null -> s.currentStep!!.let { "${it.verb} ${it.label}" }
    s.answer.isNotBlank() -> "Writing the answer…"
    loading != null -> "Loading $loading…"
    else -> "Thinking…"
}

/** #142: how often a thinking task asks whether its model is still loading. */
const val LOAD_POLL_MS = 2_000L

/** 1.10.0: "Last update 42s ago" is said only after this long without a sign of progress. */
const val LAST_UPDATE_AFTER_MS = 15_000L

/**
 * 1.10.0: how long since this phone last saw the task make progress, once that is worth saying. Only "last update":
 * a quiet tool (a long build, a slow download) is never called stuck. Nothing while it waits for the owner, stops or
 * reconnects (the line says so), or before any sign came at all; nor while a step runs, which has a clock of its own (READ-10).
 */
fun lastUpdateText(s: RunUi, now: Long): String? {
    val at = s.lastSignMs ?: return null
    if (s.phase != RunPhase.Running || s.conn != Conn.Live || s.prompts.isNotEmpty() || s.stopping || s.outcome != null || s.currentStep != null || s.statusTool != null) return null
    val ms = now - at
    return if (ms < LAST_UPDATE_AFTER_MS) null else "Last update ${ago(ms)} ago"
}

/**
 * READ-10: how long the step the live line is about has run. Nothing for a line that isn't a step, nor when its start isn't
 * known (a poll names a step, not since when; the log is out of date then).
 */
fun stepClock(s: RunUi, now: Long): String? =
    s.currentStep?.takeIf { !s.polling && liveLineText(s) == "${it.verb} ${it.label}" }?.startedMs?.let { clock(now - it) }

/** "42s", "3m", "1h 5m". */
fun ago(ms: Long): String {
    val s = ms / 1000
    return when { s < 60 -> "${s}s"; s < 3600 -> "${s / 60}m"; else -> "${s / 3600}h ${(s % 3600) / 60}m" }
}

/**
 * #64: back in the app, "N new steps since you looked" under a task that was working when it was left: the steps on screen
 * now that weren't then, counted live so steps that are still catching up add to it. It goes a few seconds after the
 * screen is back and the task is live (or done); while it reconnects it waits.
 */
@Composable
internal fun NewSince(model: ChatModel, localId: String, n: Int, settled: Boolean, name: String? = null) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val locked = app.talaria.ui.common.LocalLocked.current // behind the lock nobody sees it: it waits
    // Scrolled out of view it isn't seen either: the time counts only while the line itself is on screen (with nothing to say, at once).
    var onScreen by remember(localId) { mutableStateOf(false) }
    val covered = model.covered // under a sheet or dialog it isn't seen either
    LaunchedEffect(localId, settled, locked, covered, onScreen || n == 0) {
        if (settled && !locked && !covered && (onScreen || n == 0)) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { kotlinx.coroutines.delay(NEW_SINCE_HOLD_MS); model.seenSince(localId) }
    }
    val which = name?.trim()?.lineSequence()?.firstOrNull()?.let { w -> " in “${if (w.length > 30) w.take(29).trimEnd() + "…" else w}”" }.orEmpty()
    if (n > 0) Text("$n new ${if (n == 1) "step" else "steps"}$which since you looked", color = T.gold, fontFamily = Inter, fontSize = 13.5.sp,
        modifier = Modifier.testTag("newSince").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
            .onGloballyPositioned { c -> onScreen = c.boundsInWindow().height >= c.size.height / 2f && c.size.height > 0 })
}

/** The height, in text at its size, a chat needs before its title line is shown under the top bar. */
internal const val TITLE_ROOM_DP = 480f

/** How long "N new steps since you looked" stays once the task is back and live. */
const val NEW_SINCE_HOLD_MS = 4_000L

/** Says so when a task has been silent for a while, and why if the agent reports it. Looks only while it's on screen. */
@Composable
internal fun Silence(model: ChatModel, s: RunUi, limit: app.talaria.run.ModelLimit?, onStop: () -> Unit) {
    // Anything that arrives, a step that runs, a question that waits or a lost connection ends the silence.
    val waiting = s.runId != null && s.conn == Conn.Live && s.prompts.isEmpty() && s.currentStep == null && s.statusTool == null && !s.stopping && s.phase == RunPhase.Running
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(s.localId, waiting, s.answer.length, s.log.size, s.toolCount) {
        model.endSilence(s.localId)
        if (waiting) owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { model.watchSilence(s.localId) }
    }
    val words = if (waiting) model.silenceWords(s.localId, limit) else null
    if (words != null) Row(Modifier.testTag("silence"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(words.first, color = T.gold, fontFamily = Inter, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f, fill = false))
        if (words.second) app.talaria.ui.common.PillButton("Stop", onStop, height = 44.dp, fontSize = 13f, modifier = Modifier.testTag("silenceStop"))
    }
}

/** The run that is live (or just ended and not yet merged into history). */
@Composable
internal fun LiveTurn(
    model: ChatModel, t: RunTracker, s: RunUi, agentName: String, onCopied: () -> Unit, onRetry: () -> Unit,
    limit: app.talaria.run.ModelLimit?, onFix: (Fix) -> Unit, onStop: () -> Unit, onEdit: ((String, Int) -> Unit)? = null,
    onDetails: (app.talaria.chat.ReplyDetails) -> Unit = {}, onSecondOpinion: ((OpinionAsk) -> Unit)? = null,
    onReusable: ((String, Boolean) -> Unit)? = null, otherAgent: String? = null,
) {
    val running = s.outcome == null && !s.sendFailed && !s.lost
    val now = rememberNow(running)
    val elapsed = ((s.endedAtMs ?: now) - s.startedAtMs).coerceAtLeast(0)
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        UserBubble(
            s.userText, app.talaria.attach.Parts.line(s.files),
            status = if (!s.sendFailed) null else if (!s.maybe) "Not sent" else "May have arrived",
            onCopied = onCopied, sentAtMs = s.sentAtMs,
        )
        if (s.sendFailed) {
            // DEC-13: one card says what became of it, with one button for each thing to do.
            ErrorCard(s.error ?: RunError.NotSent, agentName, limit, accepted = false, maybe = s.maybe, again = onRetry.takeIf { !s.tooOld }, putBack = { model.takeBack(t) }, onFix = onFix)
            return@Column
        }
        // #223: what the agent had done before it read what was added, the words, and then the rest.
        val parts = remember(s.log, s.added, s.commentary) { app.talaria.run.LiveParts.of(s) }
        for (p in parts.done) androidx.compose.runtime.key(p.key) {
            if (p.log.isNotEmpty()) model.logKey(s.localId, p.key).let { k ->
                val steps = p.log.filterIsInstance<app.talaria.run.LogItem.Tool>()
                WorkLog(items = p.log, running = false, title = doneTitle(null, steps.size, steps.count { it.status == app.talaria.run.StepStatus.Fail }, false), liveLine = null, elapsed = null,
                    open = model.logOpen[k] ?: model.logOpen[s.localId] == true, onToggle = { model.logOpen[k] = (model.logOpen[k] ?: model.logOpen[s.localId]) != true },
                    isStepOpen = { model.stepOpen[it] == true }, onToggleStep = { model.stepOpen[it] = model.stepOpen[it] != true },
                    failedOnly = model.failedOnly[k] == true, onFailedOnly = { model.failedOnly[k] = it })
            }
            if (p.said.isNotBlank()) Answer(p.said, 0, onCopied, complete = true)
            AddedBubbles(p.then, onCopied)
        }
        val logKey = model.logKey(s.localId, parts.key); val logOpen = model.logOpen[logKey] ?: model.logOpen[s.localId]
        val steps = parts.log.filterIsInstance<app.talaria.run.LogItem.Tool>()
        // #142: while it only thinks over a live stream, and the chat's provider has its own address, ask whether a model is loading.
        val thinking = running && s.conn == Conn.Live && !s.polling && liveLineText(s) == "Thinking…"
        val options by model.modelOptions.collectAsState()
        val switchable = app.talaria.chat.ModelCatalog.switchable(options[s.agentId], s.requestedProvider)
        var loading by remember(s.localId) { mutableStateOf<String?>(null) }
        val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        // Review r1: behind the lock, or under a sheet, the outline or a table (model.covered), nobody sees it: nothing is asked.
        val unseen = app.talaria.ui.common.LocalLocked.current || model.covered
        LaunchedEffect(s.localId, thinking, switchable, unseen) {
            loading = null
            if (thinking && switchable && !unseen) owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { model.watchLoad(s.requestedProvider) { loading = it } }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // #56: while it's only thinking, a word of ours in place of "Working"; a real step, a question or a lost connection shows as before.
            val lead = leadWord(s, elapsed, app.talaria.ui.common.reduceMotion())
            val waiting = running && app.talaria.run.waitsForOwner(s) // no clock: the card has the one that matters
            val title = if (s.cutShort) restartTitle(s.finishedSteps) else if (waiting) "Waiting for you · ${steps.size} ${if (steps.size == 1) "step" else "steps"}"
            else if (running) "${if (s.stopping) "Stopping" else lead ?: "Working"} · ${steps.size} ${if (steps.size == 1) "step" else "steps"} · ${clock(elapsed)}"
            else doneTitle(elapsed, steps.size, steps.count { it.status == app.talaria.run.StepStatus.Fail }, s.outcome == RunPhase.Cancelled)
            if (running || parts.done.isEmpty() || parts.log.isNotEmpty() || s.outcome != RunPhase.Done) WorkLog(
                items = if (s.lost) parts.log.map { if (it is app.talaria.run.LogItem.Tool && (it.status == app.talaria.run.StepStatus.Running || it.status == app.talaria.run.StepStatus.Waiting)) it.copy(status = app.talaria.run.StepStatus.Fail) else it } else parts.log,
                running = running, title = title,
                liveLine = liveLineText(s, loading.takeIf { thinking }), elapsed = stepClock(s, now),
                liveLineEnd = s.currentStep?.takeIf { liveLineText(s) == "${it.verb} ${it.label}" }?.let(::nameLength) ?: 0,
                open = logOpen == true, onToggle = { model.logOpen[logKey] = logOpen != true },
                isStepOpen = { model.stepOpen[it] == true }, onToggleStep = { model.stepOpen[it] = model.stepOpen[it] != true },
                lead = lead,
                failedOnly = model.failedOnly[logKey] == true, onFailedOnly = { model.failedOnly[logKey] = it },
                quiet = if (running) lastUpdateText(s, now) else null, waiting = waiting,
                endedBadly = s.outcome != RunPhase.Done || s.error != null,
            )
            if (running) DoneSoFar(doneSoFar(s.copy(log = parts.log, commentary = parts.commentary), logOpen == true))
            if (running) Silence(model, s, limit, onStop)
            // What was said before the current step stays readable, dimmed, until the task is over or there is nothing newer.
            // Another note in its place is another text: its blocks start unwrapped (keyed on it).
            if (parts.commentary.isNotBlank() && (running || s.finalText.isBlank())) Box(Modifier.alpha(if (s.finalText.isBlank()) 1f else T.palette.fade).testTag("commentary")) { androidx.compose.runtime.key(parts.commentary) { Answer(parts.commentary, 0, onCopied, complete = false) } }
            val text = s.finalText
            // Wrap is kept by the chat under the task's key: it follows the reply into the history (finishMerge).
            if (text.isNotBlank()) androidx.compose.runtime.CompositionLocalProvider(app.talaria.markdown.LocalCodeWraps provides remember(model, s.localId) { app.talaria.markdown.CodeWraps(model.wrapped, s.localId) }) {
                Answer(text, 0, onCopied, complete = !running)
            }
            if (!running && !s.lost && text.isNotBlank()) {
                val footer = model.footerOf(s)
                val details = remember(s, footer) { app.talaria.chat.ReplyDetails.of(s, footer) }?.let { d -> { onDetails(d) } }
                AnswerFooter(text, onCopied, onEdit = onEdit?.takeIf { s.error == null }?.let { f -> { f(s.userText, s.files.size) } }, onDetails = details,
                    onSecondOpinion = onSecondOpinion?.takeIf { s.error == null && s.outcome == RunPhase.Done }?.let { f -> { f(OpinionAsk(if (s.files.isEmpty()) s.userText else app.talaria.attach.Parts.ownWords(s.userText), text, s.files.isNotEmpty())) } },
                    onReusable = onReusable?.takeIf { s.error == null && s.outcome == RunPhase.Done }
                        ?.let { f -> s.userText.takeIf { it != app.talaria.attach.Parts.NO_WORDS }?.let { app.talaria.chat.Playbooks.ownWords(it) }?.takeIf { it.isNotBlank() }?.let { q -> { f(q, s.files.isNotEmpty()) } } },
                    otherAgent = otherAgent, receivedAtMs = s.repliedAtMs)
                AnsweredBy(footer, details)
            }
            s.error?.let { e ->
                // DEC-4: only once its question is in the agent's history can it be continued from there; one that isn't there is sent again. Not known: no button.
                ErrorCard(e, agentName, limit, pictures = model.picturesAbout(), waiting = waiting, steps = if (model.agentHas[t.localId] == false) 0 else s.finishedSteps, placed = model.merged[t.localId] == true && (model.liveKept[t.localId] != true || model.agentHas[t.localId] == true)) { f ->
                    when {
                        f == Fix.Cancel -> t.cancelRetry()
                        f == Fix.Retry && e !is RunError.RateLimited -> t.kick()
                        else -> onFix(f)
                    }
                }
            }
            // At the end of the task, where the newest of it is.
            if (s.localId in model.lookedSteps) NewSince(model, s.localId, model.newSince(s.localId, listOf(t)), settled = s.conn != Conn.Reconnecting)
        }
        AddedBubbles(parts.unread, onCopied) // where it was sent: at the end of what there is. Where the agent reads it is only known then
    }
}

/** #113: how many finished steps a quiet task needs before [DoneSoFar] shows its newest ones. */
const val DONE_SO_FAR_FROM = 3

/**
 * #113: a task that works for minutes and says nothing shows its last few finished steps under the closed log, so the owner
 * isn't left with a bare "Thinking…". Its own words (a progress note, the answer) take their place, and it never opens the log.
 */
fun doneSoFar(s: RunUi, logOpen: Boolean): List<app.talaria.run.LogItem.Tool> {
    if (logOpen || s.outcome != null || s.commentary.isNotBlank() || s.finalText.isNotBlank()) return emptyList()
    val done = s.log.filterIsInstance<app.talaria.run.LogItem.Tool>().filter { it.status == app.talaria.run.StepStatus.Ok || it.status == app.talaria.run.StepStatus.Fail }
    return if (done.size < DONE_SO_FAR_FROM) emptyList() else done.takeLast(3)
}

/** Quiet on purpose: small, dimmed, read once as one line by TalkBack, and never announced by itself (no live region). */
@Composable
internal fun DoneSoFar(steps: List<app.talaria.run.LogItem.Tool>) {
    if (steps.isEmpty()) return
    val said = "Done so far: " + steps.joinToString("; ") { "${it.verb} ${it.label}" + if (it.status == app.talaria.run.StepStatus.Fail) ", failed" else it.exit?.let { e -> ", $e" }.orEmpty() }
    Column(Modifier.padding(start = 12.dp).testTag("doneSoFar").clearAndSetSemantics { contentDescription = said }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        steps.forEach { t ->
            val failed = t.status == app.talaria.run.StepStatus.Fail
            // The label is the agent's text: one plain line, never markup.
            EndKept("${if (failed) "✗" else if (t.exit != null) "·" else "✓"} ${t.verb} ${t.label}" + t.exit?.let { " · $it" }.orEmpty(), if (t.exit != null) t.exit.length + 3 else nameLength(t), androidx.compose.material3.LocalTextStyle.current.merge(color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, lineHeight = 17.sp))
        }
    }
}

/** "Answered by X, not Y." when another model answered than the one asked (#15). READ-6: a sign with quiet words; a tap opens the reply's details. */
@Composable
internal fun AnsweredBy(footer: app.talaria.chat.Footer?, onDetails: (() -> Unit)? = null) {
    if (footer?.answeredInstead == null) return
    // Its words stand at the top of its 48 dp, which begin where those of the row above end. They reach into the gap below, as that row's do (REACH).
    Row(Modifier.layout { m, c -> val p = m.measure(c); val reach = if (onDetails != null) REACH.roundToPx() else 0; layout(p.width, p.height - reach) { p.place(0, 0) } }
        .then(if (onDetails != null) Modifier.heightIn(min = 48.dp).clip(T.small).clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Open reply details", onClick = onDetails).padding(bottom = REACH) else Modifier)
        .testTag("answeredBy"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Beside the first line, however large the words are.
        Box(Modifier.height(with(androidx.compose.ui.platform.LocalDensity.current) { 18.sp.toDp() }), contentAlignment = Alignment.Center) { app.talaria.ui.common.StrokeIcon(app.talaria.ui.common.Ico.alert, T.amber, 14.dp) }
        Text("Answered by ${app.talaria.chat.ModelCatalog.shortName(footer.model)}, not ${app.talaria.chat.ModelCatalog.shortName(footer.answeredInstead)}.", color = T.text2, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

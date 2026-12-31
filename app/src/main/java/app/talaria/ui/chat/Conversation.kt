package app.talaria.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.Tailscale
import app.talaria.api.ModelOptions
import app.talaria.chat.ChatModel
import app.talaria.chat.ModelCatalog
import app.talaria.data.Addition
import app.talaria.data.AgentConfig
import app.talaria.history.Turn
import app.talaria.markdown.LocalTextLines
import app.talaria.markdown.TextLines
import app.talaria.run.Moment
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.flow.Flow

/** What the rows of the conversation can do, and what of the whole chat they are drawn with. */
internal class ConversationActs(
    val over: MutableState<ChatOverlay?>, val back: BackInTheBox, /** Null while a task works, or the box holds an answer. */ val editAgain: ((String, Int) -> Unit)?,
    val saves: SavesReplies, val stop: (RunTracker) -> Unit, val card: (key: String, newest: Boolean) -> CardState,
    /** This chat's questions with their replies, as shown: what can be put to another agent. [finished]: those of [turns][Conversation] alone. */
    val asks: () -> List<Asked>, val finished: State<List<Asked>>, val askOther: String,
)

/**
 * The turns of a chat, the newest at the bottom: the tasks shown as they run ([live]), the history above them ([turns]), what was added to a task between them, and at
 * its beginning what there is of an older part. [away]: laid out, but out of sight ([LocalAway]); [beside]: the box stands beside it.
 */
@Composable
internal fun Conversation(
    graph: AppGraph, model: ChatModel, agent: AgentConfig?, live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, place: ReadingPlace, rowMarks: RowMarks, acts: ConversationActs,
    /** The newest row, live or not. */
    newest: String?,
    /** The tasks no longer shown as working that have new steps; and where those and their names are found. */
    doneNewSince: List<String>, allTrackers: List<RunTracker>, myStates: List<RunUi>,
    options: ModelOptions?, findOpen: Boolean, away: Boolean, beside: Boolean,
) {
    val toaster = LocalToaster.current
    val agentName = agent?.name ?: "The agent"
    // For the finished turns: what they are given stays the same while a reply streams in, so they aren't drawn again at every word.
    val actsNow = rememberUpdatedState(acts)
    val wing = rememberWingLanding(graph.runs.moments, away)
    LazyColumn(
        state = place.list, reverseLayout = true,
        contentPadding = chatEdge().let { if (beside) PaddingValues(start = it, end = 0.dp, top = 8.dp, bottom = 8.dp) else PaddingValues(start = it, end = it, top = 8.dp, bottom = 24.dp) },
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.Bottom),
        modifier = Modifier.fillMaxSize().testTag(if (away) "conversationAway" else "conversation").endsLanding(model),
    ) {
        // reverseLayout: the first item sits at the bottom.
        // What may have been added to a task, under that task; under none, at the bottom.
        val unsure = if (findOpen) emptyList() else model.added.maybeAdded() // Find counts the turns
        val placeOf = { a: Addition -> addedPlace(a, live.map { it.second.localId }, turns) }
        fun unsure(at: String?) = unsure.filter { placeOf(it) == at }.asReversed().forEach { a -> item(key = "added-${a.id}") { MaybeAdded(a, { toaster.show("Copied") }) { model.added.dismiss(a) } } }
        unsure(null)
        val loose = if (findOpen) emptyList() else loosePlaces(model.added.loose(live.map { it.second.localId }), live.map { it.second }, turns, model.hasOlder) // #223: added, and not in the chat (yet)
        fun loose(at: String?) = loose.filter { it.second == at }.asReversed().forEach { (a, _) -> item(key = "unread-${a.id}") { AddedBubbles(listOf(a), { toaster.show("Copied") }, inTask = live.any { it.second.outcome == null && it.second.localId == a.task }) } }
        loose(null)
        // At the bottom, under the task, even once a finished task has joined the history.
        // A task no longer shown as working (finished and in the history): at the bottom, by name.
        for (id in doneNewSince) item(key = "new-$id") {
            NewSince(model, id, model.away.newSince(id, allTrackers), settled = true, name = model.away.doneText(id) ?: myStates.firstOrNull { it.localId == id }?.userText)
        }
        for ((t, s) in live.asReversed()) item(key = "live-${s.localId}") {
            val stepsDone = rememberStepsDone(graph.runs.moments, s.localId)
            LiveRow(model, t, s, wing, stepsDone, agentName, place, rowMarks.takeIf { s.localId == newest }, acts, options,
                at = turns.size + live.indexOfFirst { it.second === s })
        }
        var whole: String? = null // the task whose last turn, begun by words added to it, is under this one: this is a part of it too
        for (turn in turns.asReversed()) {
            unsure(turn.key)
            loose(turn.key)
            val from = model.tookOver[turn.key]
            val task = from ?: whole; whole = task.takeIf { turn.added }
            item(key = "turn-${turn.key}") {
                TurnRow(model, turn, turns, agentName, place, rowMarks.takeIf { turn.key == newest }, acts, actsNow, options, last = live.isEmpty() && turn.key == turns.last().key,
                    isNewest = live.isEmpty() && turn.key == newest, from, task)
            }
        }
        loose(ABOVE_ALL)
        beginning(graph, model, agent, noTurns = turns.isEmpty(), toaster) { acts.over.value = ChatOverlay.Whole() }
    }
}

/** A task as it runs, or as it ended, until the history has it. [at]: its place among all of the chat's questions. */
@Composable
private fun LiveRow(
    model: ChatModel, t: RunTracker, s: RunUi, wing: WingLanding, stepsDone: Flow<Moment.StepDone>, agentName: String,
    place: ReadingPlace, marks: RowMarks?, acts: ConversationActs, options: ModelOptions?, at: Int,
) {
    val key = "live-${s.localId}"
    val over = acts.over
    val held = place.held
    val toaster = LocalToaster.current
    val lines = remember { TextLines() }
    Box(Modifier.keepsItsLine(place.list, key, place.atBottom, held, lines).growsInPlace(place.list, key, place.atBottom, held, held.stand(s.localId), over = s.outcome != null || s.lost).marksRow(marks)) {
        CompositionLocalProvider(
            LocalTextLines provides lines, LocalPin provides acts.saves.pinFor(model, s.localId).takeIf { s.outcome != null }, LocalRowMarks provides marks,
            LocalUnfolded provides place.unfolded(key), LocalStand provides held.stand(s.localId), LocalFollows provides place.follows,
            LocalWingLanding provides wing, LocalStepsDone provides stepsDone,
        ) {
            LiveTurn(model, t, s, agentName,
                onCopied = { toaster.show("Copied") }, onRetry = { model.retrySend(t) }, limit = ModelCatalog.limitOf(s, options),
                onFix = { f -> acts.back.fix(s.userText, s.files.isNotEmpty(), f) { model.resend(s.userText, s.localId) } }, onStop = { acts.stop(t) }, onEdit = acts.editAgain,
                onDetails = { over.value = ChatOverlay.Details(it) },
                onSecondOpinion = if (s.outcome == null) null else Opinions.on(acts.asks(), at)?.let { a -> { over.value = ChatOverlay.Opinion(a) } },
                onReusable = { q, a -> over.value = ChatOverlay.Reusable(q, a) }, askOther = acts.askOther, onSteps = { a, f -> over.value = ChatOverlay.Steps(a, f) },
                onLog = { place.holdTop(key) }, card = acts.card(key, marks != null))
        }
    }
}

/**
 * A turn of the history. [from]: the task whose live row it took the place of; [task]: that one, or the one it is a part of. What it hands to [HistoryTurn] stays the same
 * while a reply streams in ([actsNow] is only read by a tap), so that isn't drawn again at every word.
 */
@Composable
private fun TurnRow(
    model: ChatModel, turn: Turn, turns: List<Turn>, agentName: String, place: ReadingPlace, marks: RowMarks?, acts: ConversationActs, actsNow: State<ConversationActs>, options: ModelOptions?,
    last: Boolean, isNewest: Boolean, from: String?, task: String?,
) {
    val key = "turn-${turn.key}"
    val list = place.list
    val atBottom = place.atBottom
    val held = place.held
    val over = acts.over
    val toaster = LocalToaster.current
    val lines = remember { TextLines() }
    Box(Modifier.keepsItsLine(list, key, atBottom, held, lines)
        .then(if (task == null) Modifier else Modifier.growsInPlace(list, key, atBottom, held, held.stand(task), over = true, from = "live-$task", asked = !turn.added, part = from == null))
        .holdsItsTop(list, key, atBottom, held).marksRow(marks)) {
        val asItRan = remember { task != null && held.asItRan(list, atBottom, "live-$task", added = from == null || turn.added) } // as the row comes in, and until it is off the screen
        val pin = remember(turn.key, model.sessionId) { acts.saves.pinFor(model, turn.key) }
        val canEdit = acts.editAgain != null
        // #223: a task is asked again with its question, not with what was added to it.
        val q = if (!turn.added) turn else remember(turn, turns) { turns.take(turns.indexOf(turn)).lastOrNull { !it.added } ?: turn }
        val onEdit = remember(turn, q, canEdit) {
            q.userText?.takeIf { canEdit && !turn.machine && turn.notice.isBlank() && !turn.cut }?.let { text -> { actsNow.value.editAgain?.invoke(text, q.userImages + q.userFiles.size); Unit } }
        }
        val onFix = remember(turn, q, model) {
            q.userText?.takeIf { !turn.machine }?.let { text -> { f: Fix -> actsNow.value.back.fix(text, q.userImages > 0 || q.userFiles.isNotEmpty(), f) { model.resend(text, turn.key) } } }
        }
        CompositionLocalProvider(
            LocalTextLines provides lines, LocalPin provides pin, LocalRowMarks provides marks, LocalUnfolded provides place.unfolded(key), LocalStand provides from?.let(held::stand), LocalFollows provides place.follows,
        ) {
            val finished = acts.finished.value
            val opinion = remember(turn, finished) { Opinions.on(finished, turns.indexOf(turn)) }
            HistoryTurn(model, turn, agentName, onCopied = { toaster.show("Copied") }, onEdit = onEdit,
                limit = model.meta[turn.key]?.takeIf { it.error != null }?.let { ModelCatalog.limit(options, it.provider) }, onFix = onFix,
                chatLine = if (last) chatLine(model.chatInfo) else null,
                onShowAll = { over.value = ChatOverlay.FullStep(it) }, last = last,
                onDetails = { over.value = ChatOverlay.Details(it) }, onSecondOpinion = opinion?.let { a -> { over.value = ChatOverlay.Opinion(a) } }, onChanges = { over.value = ChatOverlay.Changes(it) },
                onShowInResults = { over.value = ChatOverlay.Results(it) }, onReusable = { q, a -> over.value = ChatOverlay.Reusable(q, a) },
                onLog = { model.readerMoved(); from?.let { held.stand(it).gone = true }; place.holdTop(key) }, askOther = acts.askOther, question = q,
                onSteps = { a, f -> over.value = ChatOverlay.Steps(a, f) }, card = acts.card(key, isNewest), asItRan = asItRan)
        }
    }
}

/** Above the oldest turn: that more is being loaded or couldn't be, that summarised messages can be shown, and why the chat isn't there. */
private fun LazyListScope.beginning(graph: AppGraph, model: ChatModel, agent: AgentConfig?, noTurns: Boolean, toaster: Toaster, onWhole: () -> Unit) {
    if (model.loadingOlder || (model.loadingFirst && noTurns)) item("older") { SkeletonRow() }
    else if (!model.hasOlder && model.compactedOffered) item("compacted") { // #56
        Text("Show the whole chat, with summarised messages", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onWhole).besideCards().padding(vertical = 12.dp).testTag("showCompacted"))
    }
    else if (model.olderFailed) item("olderFailed") {
        Text("Couldn't load older messages. Tap to try again.", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { model.loadOlder(userAsked = true) }.besideCards().padding(vertical = 12.dp))
    }
    model.loadError?.let { err -> item("loadError") {
        Column(Modifier.besideCards(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusLine(err)
            if (agent != null && err == Tailscale.words(agent.name)) PillButton(Tailscale.OPEN, { Tailscale.openOr(graph.context, toaster) }, height = 44.dp, modifier = Modifier.testTag("openTailscale"))
        }
    } }
}

package app.talaria.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.data.Addition
import app.talaria.history.ReplyQuote
import app.talaria.history.Turn
import app.talaria.markdown.InlineParser
import app.talaria.markdown.MarkdownParser
import app.talaria.markdown.MdBlock
import app.talaria.run.LogItem
import app.talaria.run.RunUi
import app.talaria.run.RunPhase
import app.talaria.run.RunError
import app.talaria.run.StepStatus
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * 1.11.0 (#117) Bird's-eye view: the chat as loaded, folded into an outline of the owner's questions, each reply's own
 * headings (its Markdown headings, the words as written) and how many steps each task took. Only a view: nothing is sent,
 * asked, stored or changed. The chat stays as it is underneath, so leaving without choosing finds it exactly where it was.
 */
object Outline {
    /** [down]: how far into its turn's words (question, then reply) the heading is, 0 to 1: where the chat is scrolled to. */
    data class Heading(val level: Int, val text: String, val down: Float)
    enum class Indicator(val words: String) { Changes("Recorded changes"), Plan("Plan"), FailedStep("Failed step"), Failure("Failure") }
    /** One turn. [key] is its conversation row; no [question] means a helper result or continuation. */
    data class Entry(val key: String, val question: String?, val helper: Boolean, val headings: List<Heading>, val steps: Int, val indicators: List<Indicator> = emptyList())

    // Only recorded facts: never infer an edit, plan or failure from the reply's words.
    private fun indicators(t: Turn, meta: app.talaria.chat.TurnMeta?): List<Indicator> = buildList {
        if (t.changes.isNotEmpty()) add(Indicator.Changes)
        if (t.plan != null) add(Indicator.Plan)
        // This local placeholder says only that the message is missing, not how the task ended.
        // A turn you stopped (or one cut at the round limit) can carry Hermes's saved "failed turn" note: not a failure (#152 r2).
        val notice = t.notice.isNotBlank() && t.notice != app.talaria.chat.KeptPlacement.MISSING &&
            meta?.stopped != true && meta?.error !is RunError.Unfinished
        val fallback = meta?.takeIf { !it.part && !it.stopped && it.error !is RunError.Unfinished && it.error !is RunError.Compressing }?.liveLog.orEmpty()
        if (notice || (meta?.stopped != true && taskError(meta?.error))) add(Indicator.Failure)
        else if (failedStep(t.log.ifEmpty { fallback })) add(Indicator.FailedStep)
    }
    private fun taskError(error: RunError?) = error != null && error !is RunError.Unfinished && error !is RunError.Compressing
    private fun failedStep(log: List<LogItem>) = log.any { it is LogItem.Tool && it.status == StepStatus.Fail && !it.noResult }

    /** Oldest first: the history, then the tasks still shown live. */
    fun of(turns: List<Turn>, live: List<RunUi>, metadata: Map<String, app.talaria.chat.TurnMeta> = emptyMap()): List<Entry> =
        turns.map { t ->
            val q = if (t.machine) null else t.userText?.let(::own)?.ifBlank { app.talaria.attach.Parts.line(t.userImages, t.userFiles).ifBlank { null } }
            Entry("turn-${t.key}", q, t.machine, headings(q.orEmpty(), t.readable), t.log.count { it is LogItem.Tool }, indicators(t, metadata[t.key]))
        } + live.map { r -> val q = own(r.userText).ifBlank { null }; Entry("live-${r.localId}", q, false, headings(q.orEmpty(), r.readable), r.toolCount,
            buildList {
                // Streaming tool output is only a preview. Saved plans/changes wait for the canonical history.
                if (r.outcome == RunPhase.Failed && r.error !is RunError.Unfinished && r.error !is RunError.Compressing) add(Indicator.Failure)
                else if (r.outcome != RunPhase.Cancelled && r.error !is RunError.Unfinished && r.error !is RunError.Compressing && failedStep(r.log)) add(Indicator.FailedStep)
            }) }

    /** Your own words, not a quote of the agent's at their start (#55): what the bubble shows. */
    private fun own(t: String) = ReplyQuote.split(t).second.trim()

    private val RAW = Regex("^[ \\t]*#{1,6}[ \\t]+(.*)$")

    /**
     * The reply's headings as the chat draws them (the app's own Markdown reading: none in code or quotes), each in the words
     * written on its line ("High: Disk full" too, which the chat shows as a badge), Markdown marks aside.
     */
    fun headings(question: String, reply: String): List<Heading> {
        // Re-check: each heading's own line, as the chat's Markdown reading found it (not looked for again: a code line with the
        // same ending, or a fence inside a list item, misled that).
        val lineOf = mutableListOf<Int>()
        val parsed = MarkdownParser.parse(reply) { lineOf += it }.filterIsInstance<MdBlock.Heading>()
        if (parsed.isEmpty()) return emptyList()
        val raw = reply.split('\n')
        val starts = raw.runningFold(0) { at, l -> at + l.length + 1 }
        val asked = shownLength(question)
        val whole = (asked + reply.length).coerceAtLeast(1)
        return parsed.mapIndexed { k, h ->
            val line = lineOf.getOrNull(k)
            val words = line?.let { RAW.matchEntire(raw[it].removeSuffix("\r"))?.let { m -> MarkdownParser.headingWords(m.groupValues[1]) } } ?: h.text
            Heading(h.level, InlineParser.plain(InlineParser.parse(words)).trim(), ((asked + (line?.let { starts[it] } ?: 0)).toFloat() / whole).coerceIn(0f, 1f))
        }
    }

    /**
     * The conversation's row of [key] ("turn-…" or "live-…"), newest at the bottom (row 0): [above] rows first (what may have
     * been added under no task, then the "new steps" lines), the [live] tasks newest first, then the history's [turns] newest
     * first, each after the additions placed under it ([addedUnder]). Both lists oldest first, as the chat holds them.
     */
    fun row(key: String, above: Int, live: List<String>, turns: List<String>, addedUnder: (String) -> Int = { 0 }): Int? {
        if (key.startsWith("live-")) return live.indexOf(key.removePrefix("live-")).takeIf { it >= 0 }?.let { above + live.size - 1 - it }
        if (!key.startsWith("turn-")) return null
        val k = key.removePrefix("turn-")
        var i = above + live.size
        for (t in turns.asReversed()) { i += addedUnder(t); if (t == k) return i; i++ }
        return null
    }

    /** HAND-6: whether there is anything to go to: more than one turn, or a heading. */
    fun worthIt(turns: List<Turn>, live: List<RunUi>): Boolean = turns.size + live.size > 1 || headings("", turns.firstOrNull()?.readable ?: live.firstOrNull()?.readable ?: "").isNotEmpty()

    const val PINCH_IN = 0.8f
    const val PINCH_OUT = 1.25f
}

/** Under which turn a message that may have been added to a task is shown; null: at the bottom. The chat and the outline agree on it. */
internal fun addedPlace(a: Addition, live: Collection<String>, turns: List<Turn>): String? =
    if (a.task in live) null else turns.indexOfLast { !it.added && it.userText?.trim() == a.taskText.trim() }.let { i -> if (i < 0) null else turns.drop(i + 1).takeWhile { it.added }.lastOrNull()?.key ?: turns[i].key }

/** #223: under which turn a message added to a task stands while it isn't in the chat's history: the newest one there was when it was sent. Null: that one isn't loaded. */
internal fun addedPlace(a: app.talaria.history.AddedWords, turns: List<Turn>): String? = turns.lastOrNull { (it.startedAt ?: 0.0) * 1000 <= a.sentAtMs + 2_000 }?.key

/**
 * #223: where each of [loose] stands; null: at the bottom, with its own task still shown there or no turn as old as it. One whose turn may just not be
 * loaded is [ABOVE_ALL]: the agent may have shortened the chat since, and then nothing that can be loaded would ever bring it back.
 */
internal fun loosePlaces(loose: List<app.talaria.history.AddedWords>, live: List<RunUi>, turns: List<Turn>, hasOlder: Boolean): List<Pair<app.talaria.history.AddedWords, String?>> = loose.map { a ->
    val own = live.any { it.localId == a.task && it.startedAtMs <= a.sentAtMs }
    a to if (own) null else addedPlace(a, turns) ?: ABOVE_ALL.takeIf { hasOlder }
}
/** Over the oldest turn that is loaded. No turn's key. */
internal const val ABOVE_ALL = ""

/** #64's "new steps" lines of tasks no longer shown as working: the chat's first rows, before the live turns. */
internal fun newStepsLines(model: app.talaria.chat.ChatModel, live: List<Pair<app.talaria.run.RunTracker, RunUi>>): List<String> =
    model.away.lookedSteps.keys.filter { id -> live.none { it.second.localId == id } }

/** The conversation's row of an outline entry, counted as the chat lays its rows out. */
internal fun outlineRow(key: String, model: app.talaria.chat.ChatModel, live: List<Pair<app.talaria.run.RunTracker, RunUi>>, turns: List<Turn>, findOpen: Boolean): Int? {
    val ids = live.map { it.second.localId }
    val unsure = if (findOpen) emptyList() else model.added.maybeAdded() // as the chat: Find shows none
    val under = (unsure.map { addedPlace(it, ids, turns) } + (if (findOpen) emptyList() else loosePlaces(model.added.loose(ids), live.map { it.second }, turns, model.hasOlder)).map { it.second }).groupingBy { it }.eachCount()
    return Outline.row(key, (under[null] ?: 0) + newStepsLines(model, live).size, ids, turns.map { it.key }) { under[it] ?: 0 }
}

/** The turn the reader has most of on screen: the outline starts there. */
internal fun LazyListState.readingKey(): String? {
    val info = layoutInfo
    return info.visibleItemsInfo.filter { (it.key as? String)?.let { k -> k.startsWith("turn-") || k.startsWith("live-") } == true }
        .maxByOrNull { minOf(it.offset + it.size, info.viewportEndOffset) - maxOf(it.offset, info.viewportStartOffset) }?.key as String?
}

/** The chat (newest at the bottom) scrolled to [row], with the part [down] into it a little under the top of the screen. */
internal suspend fun LazyListState.showPassage(row: Int, down: Float) {
    scrollToItem(row)
    val size = layoutInfo.visibleItemsInfo.firstOrNull { it.index == row }?.size ?: return
    val room = layoutInfo.viewportSize.height
    // Scrolled by o, the screen's bottom is o above the row's bottom (as Find's jump has it); its top, o + room.
    val o = (1 - down) * size - room + room / 8f
    scrollBy(o)
}

/** Two fingers pinching in or out, once per gesture. One finger is left alone (scrolling, tapping); two never scroll the list. */
@Composable
internal fun Modifier.pinch(onIn: (() -> Unit)? = null, onOut: (() -> Unit)? = null): Modifier {
    val pinchIn by rememberUpdatedState(onIn)
    val pinchOut by rememberUpdatedState(onOut)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zoom = 1f
            var done = false
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.changes.none { it.pressed }) break
                if (e.changes.count { it.pressed } < 2 && !done) continue
                if (!done) {
                    zoom *= e.calculateZoom()
                    val f = when { zoom < Outline.PINCH_IN -> pinchIn; zoom > Outline.PINCH_OUT -> pinchOut; else -> null }
                    if (f != null) { done = true; f() }
                }
                e.changes.forEach { it.consume() }
            }
        }
    }
}

/**
 * The outline, over the whole chat, with Find's box on top (READ-7). [here]: the turn the reader was on. A tap on a part goes there ([onGo]);
 * Back, the arrow or a pinch out goes back as it was. With words in the box, [found] is there in the outline's place. The keyboard comes
 * only when the box is tapped.
 */
@Composable
internal fun OutlineView(entries: List<Outline.Entry>, here: String?, olderNotLoaded: Boolean, onClose: () -> Unit, onGo: (key: String, down: Float) -> Unit,
    words: MutableState<String> = remember { mutableStateOf("") }, found: @Composable (words: String) -> Unit = {}) {
    BackHandler(enabled = !LocalLocked.current, onBack = onClose)
    val start = entries.indexOfFirst { it.key == here }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (start - 1).coerceAtLeast(0))
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().imePadding().pinch(onOut = onClose)
        .semantics { paneTitle = FIND_HERE }.testTag("outline")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onClose, label = "Back to the chat", modifier = Modifier.testTag("outlineBack")) { StrokeIcon(Ico.back, T.text, 22.dp) }
            FindField(words.value, { words.value = it }, FIND_HERE, FIND_HERE, "chatFind", "clearChatFind", Modifier.weight(1f))
        }
        if (words.value.isNotBlank()) return@Column found(words.value)
        if (olderNotLoaded) Text("Older messages aren't loaded yet, so they aren't here.", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 6.dp).testTag("outlineOlder"))
        if (entries.isEmpty()) Text("Nothing to outline yet.", color = T.text3, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.padding(24.dp))
        LazyColumn(state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp), modifier = Modifier.fillMaxSize()) {
            itemsIndexed(entries, key = { _, e -> e.key }) { i, e ->
                if (i > 0) Box(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 8.dp).height(1.dp).background(T.lineSoft))
                OutlineEntry(e, e.key == here, onGo)
            }
        }
    }
}

/** What the screen, its box and the button in the chat's top line are called. */
internal const val FIND_HERE = "Find in this chat"

/** A turn's question, in the outline and in the list of matches. */
@Composable
internal fun OutlineQuestion(question: AnnotatedString?, helper: Boolean, modifier: Modifier = Modifier) = Text(question ?: AnnotatedString(if (helper) "A helper's result" else "The agent went on"),
    color = if (question != null) T.text else T.text3, fontFamily = Inter, fontSize = 16.sp, lineHeight = 22.sp,
    fontWeight = if (question != null) FontWeight.SemiBold else FontWeight.Normal, maxLines = 3, overflow = TextOverflow.Ellipsis,
    modifier = modifier.semantics { heading() })

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutlineEntry(e: Outline.Entry, here: Boolean, onGo: (String, Float) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Go to this question") { onGo(e.key, 0f) }
                .padding(horizontal = 8.dp, vertical = 10.dp).semantics { if (here) stateDescription = "You were reading here" }.testTag("outlineQuestion"),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                if (here) Box(Modifier.padding(top = 3.dp, end = 10.dp).width(3.dp).height(16.dp).background(T.gold, T.chip).testTag("outlineHere"))
                OutlineQuestion(e.question?.let(::AnnotatedString), e.helper, Modifier.weight(1f))
                if (e.steps > 0) Text("${e.steps} ${if (e.steps == 1) "step" else "steps"}", color = T.text3, fontFamily = Inter, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 12.dp, top = 2.dp).testTag("outlineSteps"))
            }
            if (e.indicators.isNotEmpty()) FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (indicator in e.indicators) Text(indicator.words, color = T.text2, fontFamily = Inter, fontSize = 12.sp,
                    modifier = Modifier.width(IntrinsicSize.Max).background(T.surface, T.small).padding(horizontal = 6.dp, vertical = 3.dp))
            }
        }
        val top = e.headings.minOfOrNull { it.level } ?: 1
        for (h in e.headings) Text(h.text, color = if (h.level == top) T.text2 else T.text3, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Go to this part") { onGo(e.key, h.down) }
                .padding(start = 20.dp + 14.dp * (h.level - top).coerceAtMost(3), end = 8.dp, top = 11.dp, bottom = 11.dp).testTag("outlineHeading"))
    }
}

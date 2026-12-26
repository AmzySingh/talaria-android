package app.talaria.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatModel
import app.talaria.history.AnswerCards
import app.talaria.history.Turn
import app.talaria.links.Sources
import app.talaria.markdown.drawnWords
import app.talaria.markdown.findPattern
import app.talaria.run.LiveParts
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.MatchChevron
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** "Find in chat": only while the screen is open, over what it has loaded. Nothing is stored and the agent isn't asked. */
class FindState {
    var open by mutableStateOf(false)
    var text by mutableStateOf("")
    /** The match being shown, by its place in the chat, so that older messages loaded meanwhile don't move it. */
    var at by mutableStateOf<String?>(null)
    fun close() { open = false; text = ""; at = null }
}

/** A turn that matches: where it is in the list (newest first), and how far down in its text. */
data class FindSpot(val key: String, val index: Int, val down: Float)

/** Newest first, like the list. Looks at what was asked and what was replied, in the words shown, not at the steps in between. */
fun findSpots(live: List<RunUi>, turns: List<Turn>, text: String, above: Int = 0): List<FindSpot> = FindMatches().spots(live, turns, text, above)

/**
 * Find's matches, newest first. [above]: rows the list shows before the live turns (#64's "new steps" lines), so a spot's
 * index is its row's. What matched in the history is kept while the history and the words stay the same: a word streamed
 * into a live turn looks through the live turns again, not every turn before them.
 */
class FindMatches(/** Answer cards are on: one is looked through as words, without its options. */ private val cards: Boolean = false) {
    private var looked: List<Turn>? = null
    private var words = ""
    /** Indexed among the history turns alone. */
    private var inHistory: List<FindSpot> = emptyList()
    /** Each reply's words as they are drawn, by its row and what it was read from: worked out once. */
    private val drawn = HashMap<String, Pair<String, String>>()

    fun spots(live: List<RunUi>, turns: List<Turn>, text: String, above: Int = 0): List<FindSpot> {
        val q = text.trim()
        val pattern = findPattern(q) ?: return emptyList()
        if (looked !== turns || words != q) {
            looked = turns; words = q
            inHistory = turns.asReversed().mapIndexedNotNull { i, t ->
                val asked = t.userText?.let(::ownWords) ?: words("result-${t.key}", t.result) { drawnWords(AnswerCards.plain(it, cards)) }
                // A finished reply is shown without its trailing sources: those are behind their button.
                val reply = words("turn-${t.key}", t.readable) { found(it) { w -> if (t.answer.isBlank()) w else Sources.read(w, t.pages).text }.let { w -> drawnWords(w, t.pages) } }
                down(asked, reply, pattern)?.let { FindSpot("turn-${t.key}", i, it) }
            }
        }
        return live.asReversed().mapIndexedNotNull { i, r -> down(ownWords(r.userText), words("live-${r.localId}", liveWords(r, cards)) { drawnWords(it) }, pattern)?.let { FindSpot("live-${r.localId}", above + i, it) } } +
            inHistory.map { it.copy(index = above + live.size + it.index) }
    }

    /** A reply's own words as [shown], then its card's. */
    private fun found(reply: String, shown: (String) -> String): String = if (!cards) shown(reply) else AnswerCards.read(reply).let { it.copy(words = shown(it.words)).plain }

    private fun words(key: String, from: String, read: (String) -> String): String =
        (drawn[key]?.takeIf { it.first == from } ?: (from to read(from)).also { drawn[key] = it }).second

    /**
     * How far down the words are found, or null where they aren't. A match in the question is at its top, unless it is far into a
     * long one: that is open then. With the match in the reply, a long question is folded (READ-12).
     */
    private fun down(asked: String, reply: String, pattern: Regex): Float? {
        pattern.find(asked)?.let { m -> return if (m.range.first < shownLength(asked) / 2) 0f else m.range.first.toFloat() / (asked.length + 1 + reply.length) }
        val above = shownLength(asked) + 1
        return pattern.find(reply)?.let { (above + it.range.first).toFloat() / (above + reply.length) }
    }
}

/** Your own words only, not a quote of the agent's at their start (#55): that's what the bubble shows and marks. */
internal fun ownWords(t: String) = app.talaria.history.ReplyQuote.split(t).second

/** #223: a live reply with what was added to it, in the order it is drawn. */
private fun liveWords(r: RunUi, cards: Boolean): String = LiveParts.of(r).let { parts ->
    val reply = AnswerCards.plain(r.finalText.ifBlank { parts.commentary }, cards, arriving = r.outcome == null)
    (parts.done.flatMap { p -> listOf(AnswerCards.plain(p.said, cards)) + p.then.map { it.words } } + reply + parts.unread.map { it.words }).filter { it.isNotBlank() }.joinToString("\n\n")
}

/** Questions and replies that were looked through. */
fun countMessages(live: List<RunUi>, turns: List<Turn>): Int =
    live.sumOf { r -> 1 + r.added.count { it.row != null || it.state == app.talaria.history.AddedWords.State.Waiting } + LiveParts.of(r).done.count { it.said.isNotBlank() } + (if (r.finalText.isNotBlank()) 1 else 0) } + turns.sumOf { (if (it.userText != null || it.result.isNotBlank()) 1 else 0) + (if (it.readable.isNotBlank()) 1 else 0).toInt() }

/** Never "this chat" unless all of it was looked through. */
fun findWords(found: Int, at: Int, messages: Int, hasOlder: Boolean, saved: Boolean, loading: Boolean = false, failed: Boolean = false): String {
    if (messages == 0 && failed) return "This chat couldn't be loaded, so nothing was searched."
    if (messages == 0 && loading) return "Loading this chat…"
    val n = "$messages ${if (messages == 1) "message" else "messages"}"
    val where = when { loading || failed -> "the $n loaded so far"; saved -> "the $n saved on this phone"; hasOlder -> "the newest $n"; else -> "all $n" }
    return if (found == 0) "No match in $where." else "${at + 1} of $found in $where."
}

@Composable
fun FindBar(find: FindState, spots: List<FindSpot>, list: LazyListState, model: ChatModel, messages: Int, onSummarised: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val at = spots.indexOfFirst { it.key == find.at }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // Newest match first, until the owner steps on.
    LaunchedEffect(find.text, spots.isEmpty()) { find.at = spots.firstOrNull()?.key; spots.firstOrNull()?.let { model.readerMoved(); list.jumpTo(it) } }
    BackHandler(enabled = !LocalLocked.current) { find.close() }
    fun go(to: Int) { spots.getOrNull(to)?.let { find.at = it.key; model.readerMoved(); scope.launch { list.jumpTo(it) } } }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).background(T.surface, T.pill).border(1.dp, T.lineSoft, T.pill).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(end = if (find.text.isEmpty()) 14.dp else 0.dp, top = 8.dp, bottom = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (find.text.isEmpty()) Text("Find", color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, maxLines = 1)
                    BasicTextField(
                        find.text, { find.text = it }, singleLine = true,
                        textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("findText").semantics { contentDescription = "Find in chat" },
                    )
                }
                if (find.text.isNotEmpty()) IconTap(onClick = { find.text = ""; find.at = null }, label = "Clear search", modifier = Modifier.testTag("clearFind")) { StrokeIcon(Ico.cross, T.text3, 14.dp) }
            }
            IconTap(onClick = { go(at + 1) }, label = "Next match, older", enabled = at + 1 < spots.size, modifier = Modifier.testTag("findNext")) { MatchChevron(up = true, enabled = at + 1 < spots.size) }
            IconTap(onClick = { go(at - 1) }, label = "Previous match, newer", enabled = at > 0, modifier = Modifier.testTag("findPrevious")) { MatchChevron(up = false, enabled = at > 0) }
            IconTap(onClick = { find.close() }, label = "Close find", modifier = Modifier.testTag("findClose")) { StrokeIcon(Ico.cross, T.text2, 16.dp) }
        }
        if (find.text.isNotBlank()) Text(findWords(spots.size, at.coerceAtLeast(0), messages, model.hasOlder, model.showingSaved, model.refreshing, model.loadError != null), color = T.text3, fontFamily = Inter, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 4.dp).testTag("findWords").semantics { liveRegion = LiveRegionMode.Polite })
        if (model.loadingOlder) Spinner(T.text3, 14.dp)
        else if (model.hasOlder && find.text.isNotBlank()) PillButton(if (model.olderFailed) "Couldn't load. Try again" else "Search older messages", { model.loadOlder(userAsked = true) }, height = 48.dp, modifier = Modifier.testTag("findOlder"))
        // #110: every live message was looked through and a compaction summarised earlier ones: those are searched apart, on the agent.
        else if (model.compactedOffered && find.text.isNotBlank() && onSummarised != null) PillButton("Include summarised history", onSummarised, height = 48.dp, modifier = Modifier.testTag("findSummarised"))
    }
}

/** Shows that turn; in a long one, roughly the part that matches. */
private suspend fun LazyListState.jumpTo(spot: FindSpot) {
    scrollToItem(spot.index)
    val size = layoutInfo.visibleItemsInfo.firstOrNull { it.index == spot.index }?.size ?: return
    val room = layoutInfo.viewportSize.height
    if (size > room) scrollToItem(spot.index, ((1 - spot.down) * size - room / 2f).toInt().coerceIn(0, size - room))
}

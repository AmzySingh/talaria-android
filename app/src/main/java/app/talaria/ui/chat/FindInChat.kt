package app.talaria.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ChatModel
import app.talaria.history.AnswerCards
import app.talaria.history.Turn
import app.talaria.links.Sources
import app.talaria.markdown.drawnWords
import app.talaria.markdown.findMark
import app.talaria.markdown.findPattern
import app.talaria.markdown.markMatches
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Find's bar over the chat, opened at a match chosen from the list ([FoundList]), over what is loaded. Nothing is stored and the agent isn't asked. */
class FindState {
    var open by mutableStateOf(false)
    var text by mutableStateOf("")
    /** The match being shown, by its place in the chat, so that older messages loaded meanwhile don't move it. */
    var at by mutableStateOf<String?>(null)
    /** READ-7: how often a match was chosen from the list, and whether the chat has still to go to the last one. */
    var chosen by mutableIntStateOf(0); private set
    var going = false
    fun show(words: String, key: String) { text = words; at = key; open = true; going = true; chosen++ }
    fun close() { open = false; text = ""; at = null; going = false }
}

/** A turn that matches: where it is in the list (newest first), and how far down in its text. */
data class FindSpot(val key: String, val index: Int, val down: Float)

/**
 * Find's matches, newest first, like the list: in what was asked and what was replied, in the words shown, not in the steps in between. [above]: rows the list shows before the live turns (#64's "new steps" lines), so a spot's
 * index is its row's. What matched in the history is kept while the history and the words stay the same: a word streamed
 * into a live turn looks through the live turns again, not every turn before them.
 */
class FindMatches(
    /** Answer cards are on: one is looked through as words, without its options. */ private val cards: Boolean = false,
    /** Each reply's words as they are drawn, by its row and what it was read from: worked out once. */
    private val drawn: HashMap<String, Pair<String, String>> = HashMap(),
) {
    /** For other words at the same time (the list over the bar): what was read of the replies is shared. */
    fun beside() = FindMatches(cards, drawn)

    private var looked: List<Turn>? = null
    private var words = ""
    /** Indexed among the history turns alone. */
    private var inHistory: List<FindSpot> = emptyList()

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

    /** What [spots] looked through in that row beside the question: the reply, or a helper's result. */
    fun lookedThrough(key: String): List<String> = listOfNotNull(drawn[key]?.second, drawn["result-${key.removePrefix("turn-")}"]?.second)

    /** A reply's own words as [shown], then its card's. */
    private fun found(reply: String, shown: (String) -> String): String = AnswerCards.read(reply, cards).let { it.copy(words = shown(it.words)).plain }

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

/** Never "this chat" unless all of it was looked through. [at] null: the list, where none is the one shown. */
fun findWords(found: Int, at: Int?, messages: Int, hasOlder: Boolean, saved: Boolean, loading: Boolean = false, failed: Boolean = false): String {
    if (messages == 0 && failed) return "This chat couldn't be loaded, so nothing was searched."
    if (messages == 0 && loading) return "Loading this chat…"
    val n = "$messages ${if (messages == 1) "message" else "messages"}"
    val where = when { loading || failed -> "the $n loaded so far"; saved -> "the $n saved on this phone"; hasOlder -> "the newest $n"; else -> "all $n" }
    return if (found == 0) "No match in $where." else if (at == null) "$found found in $where." else "${at + 1} of $found in $where."
}

/** The bar over the chat: the words, the arrows and which match is shown. [onPlaced]: the list has gone to a match. */
@Composable
fun FindBar(find: FindState, spots: List<FindSpot>, list: LazyListState, model: ChatModel, messages: Int, onSummarised: (() -> Unit)? = null, onPlaced: () -> Unit = {}) {
    val scope = rememberCoroutineScope(); val now by rememberUpdatedState(spots)
    // Its turn can take another name (its question is loaded, or a live one joins the history): a history turn that wasn't among the
    // matches before, where it stood from the newest. Any other one there is another match: then none is the one shown.
    val before = remember { arrayOf<List<FindSpot>>(emptyList()) }
    val named = spots.indexOfFirst { it.key == find.at }
    val at = if (named >= 0) named else before[0].let { was -> was.indexOfFirst { it.key == find.at }.takeIf { i -> spots.getOrNull(i)?.key.let { k -> k != null && k.startsWith("turn-") && was.none { it.key == k } } } ?: -1 }
    SideEffect { before[0] = spots; if (named < 0 && at >= 0) find.at = spots[at].key }
    val keyboard = WindowInsets.ime; val density = LocalDensity.current
    // READ-7: to the match chosen from the list. Else the newest one for new words, until the owner steps on; one that is shown already stays.
    LaunchedEffect(find.text, spots.isEmpty(), find.chosen) {
        val chosen = find.going; find.going = false
        val shown = spots.firstOrNull { it.key == find.at }
        if (shown != null && !chosen) return@LaunchedEffect
        val to = shown ?: spots.firstOrNull()
        find.at = to?.key
        if (to == null) return@LaunchedEffect
        model.readerMoved(); list.jumpTo(to); onPlaced()
        if (!chosen) return@LaunchedEffect
        // Once more when the bar stands and the list's keyboard is gone: the chat has another height then. Not if the reader has moved on.
        val moves = model.moves
        withTimeoutOrNull(KEYBOARD_GONE_MS) { snapshotFlow { keyboard.getBottom(density) }.first { it == 0 } }
        withFrameNanos { }
        if (moves == model.moves && !list.isScrollInProgress) now.firstOrNull { it.key == to.key }?.let { list.jumpTo(it); onPlaced() } // rows may have come meanwhile
    }
    BackHandler(enabled = !LocalLocked.current) { find.close() }
    fun go(to: Int) { spots.getOrNull(to)?.let { find.at = it.key; model.readerMoved(); scope.launch { list.jumpTo(it); onPlaced() } } }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FindField(find.text, { if (it != find.text) { find.text = it; find.at = null } }, "Find in chat", "Find", "findText", "clearFind", Modifier.weight(1f))
            IconTap(onClick = { go(at + 1) }, label = "Next match, older", enabled = at + 1 < spots.size, modifier = Modifier.testTag("findNext")) { MatchChevron(up = true, enabled = at + 1 < spots.size) }
            IconTap(onClick = { go(at - 1) }, label = "Previous match, newer", enabled = at > 0, modifier = Modifier.testTag("findPrevious")) { MatchChevron(up = false, enabled = at > 0) }
            IconTap(onClick = { find.close() }, label = "Close find", modifier = Modifier.testTag("findClose")) { StrokeIcon(Ico.cross, T.text2, 16.dp) }
        }
        if (find.text.isNotBlank()) Counted(findWords(spots.size, at.coerceAtLeast(0), messages, model.hasOlder, model.showingSaved, model.refreshing, model.loadError != null), "findWords")
        FindFurther(model, find.text, onSummarised, "findOlder", "findSummarised")
    }
}
private const val KEYBOARD_GONE_MS = 700L

/** The box for the words, with its × once there are some. */
@Composable
internal fun FindField(text: String, onText: (String) -> Unit, label: String, placeholder: String, tag: String, clearTag: String, modifier: Modifier = Modifier, fill: androidx.compose.ui.graphics.Color = T.surface) {
    Row(modifier.testTag("${tag}Box").heightIn(min = 48.dp).background(fill, T.pill).border(1.dp, T.lineSoft, T.pill).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).padding(end = if (text.isEmpty()) 14.dp else 0.dp, top = 8.dp, bottom = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text(placeholder, color = T.placeholder, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics { }) // the box says it
            BasicTextField(
                text, onText, singleLine = true,
                textStyle = TextStyle(fontFamily = Inter, fontSize = 15.sp, color = T.text), cursorBrush = SolidColor(T.gold),
                modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label },
            )
        }
        if (text.isNotEmpty()) IconTap(onClick = { onText("") }, label = "Clear search", modifier = Modifier.testTag(clearTag)) { StrokeIcon(Ico.cross, T.text3, 14.dp) }
    }
}

@Composable
private fun Counted(words: String, tag: String) = Text(words, color = T.text3, fontFamily = Inter, fontSize = 13.sp,
    modifier = Modifier.padding(horizontal = 4.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

/** What wasn't looked through yet, a page at a time when asked. */
@Composable
private fun FindFurther(model: ChatModel, words: String, onSummarised: (() -> Unit)?, olderTag: String, summarisedTag: String) {
    if (model.loadingOlder) Spinner(T.text3, 14.dp)
    else if (model.hasOlder && words.isNotBlank()) PillButton(if (model.olderFailed) "Couldn't load. Try again" else "Search older messages", { model.loadOlder(userAsked = true) }, height = 48.dp, modifier = Modifier.testTag(olderTag))
    // #110: every live message was looked through and a compaction summarised earlier ones: those are searched apart, on the agent.
    else if (model.compactedOffered && words.isNotBlank() && onSummarised != null) PillButton("Include summarised history", onSummarised, height = 48.dp, modifier = Modifier.testTag(summarisedTag))
}

/**
 * READ-7: the matches for [words] in the outline's place, oldest first as the outline is: of each turn that matches, the question and a
 * piece of the reply around the match. [spots] are Find's own, of [matches]; [entries], the outline's, know the questions.
 */
@Composable
internal fun FoundList(words: String, spots: List<FindSpot>, matches: FindMatches, entries: List<Outline.Entry>, model: ChatModel, messages: Int, onSummarised: () -> Unit, onOpen: (FindSpot) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(words) { list.scrollToItem(0) }
    val asked = remember(entries) { entries.associateBy { it.key } }
    val shown = remember(spots) { spots.asReversed() }
    // The count goes along with the matches: with large text, or sideways over the keyboard, there is no room to keep it still.
    LazyColumn(state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), modifier = Modifier.fillMaxSize().testTag("foundList")) {
        item("count") {
            Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Counted(findWords(spots.size, null, messages, model.hasOlder, model.showingSaved, model.refreshing, model.loadError != null), "foundWords")
                FindFurther(model, words, onSummarised, "foundOlder", "foundSummarised")
            }
        }
        itemsIndexed(shown, key = { _, s -> s.key }) { i, spot ->
            if (i > 0) Box(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 8.dp).height(1.dp).background(T.lineSoft))
            FoundRow(asked[spot.key], matches.lookedThrough(spot.key), words) { onOpen(spot) }
        }
    }
}

@Composable
private fun FoundRow(turn: Outline.Entry?, reply: List<String>, words: String, onOpen: () -> Unit) {
    val mark = findMark().copy(color = T.text); val scale = LocalDensity.current.fontScale
    val question = turn?.question
    val title = remember(question, words, mark, scale) { question?.let { pieceAround(it, words, mark, scale) ?: AnnotatedString(it) } }
    val piece = remember(reply, words, mark, scale) { reply.firstNotNullOfOrNull { pieceAround(it, words, mark, scale) } }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Go to this match", onClick = onOpen)
            .padding(horizontal = 8.dp, vertical = 10.dp).testTag("foundMatch"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        OutlineQuestion(title, turn?.helper == true)
        if (piece != null) Text(piece, color = T.text2, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 21.sp, maxLines = if (scale > 1.3f) 3 else 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The part of [text] with the first match of [words], every match in it marked; null without one. It begins where the match's own paragraph
 * begins, or a few words before a match that is far into it: so the match is within the two or three lines there are, at any text size.
 */
internal fun pieceAround(text: String, words: String, mark: SpanStyle, scale: Float = 1f): AnnotatedString? {
    val match = findPattern(words)?.find(text)?.range ?: return null
    val start = text.lastIndexOf(PIECE, match.first) + 1
    var from = start
    if (match.last - start > NEAR / scale && match.first - start > LEAD / scale) {
        from = match.first - (LEAD / scale).toInt()
        from = (from until match.first).firstOrNull { text[it].isWhitespace() }?.plus(1) ?: from
        if (text[from].isLowSurrogate()) from++
    }
    var to = minOf(text.length, match.last + 1 + AFTER)
    if (to < text.length && text[to].isLowSurrogate()) to--
    return buildAnnotatedString {
        if (from > start) append("…")
        var last = ' '
        for (part in text.substring(from, to).split(PIECE)) {
            if (part.isBlank()) continue
            if (last != ' ') append(if (last.isLetterOrDigit()) ". " else " ")
            append(markMatches(AnnotatedString(part.replace('\n', ' ')), words, mark)) // each by itself, as Find looks: a match is never made of two
            last = part.last()
        }
        if (to < text.length) append("…")
    }
}
/** What [drawnWords] puts between two pieces. */
private const val PIECE = '\u0000'
private const val NEAR = 72
private const val LEAD = 32
private const val AFTER = 240

/** Shows that turn; in a long one, roughly the part that matches. */
private suspend fun LazyListState.jumpTo(spot: FindSpot) {
    scrollToItem(spot.index)
    val size = layoutInfo.visibleItemsInfo.firstOrNull { it.index == spot.index }?.size ?: return
    val room = room(this) // the row is this far from the bottom of what is seen, not of the edge under it: else a question over a long reply is cut off at the top
    if (size > room) scrollToItem(spot.index, ((1 - spot.down) * size - room / 2f).toInt().coerceIn(0, size - room))
}

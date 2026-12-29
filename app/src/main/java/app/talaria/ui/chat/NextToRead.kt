package app.talaria.ui.chat

// #193: at the end of a chat, the next one to read. It stands under the conversation, not in it: the list ends with the last reply as before, so all that
// keeps what is read where it is (ChatScroll, Landing, Find) knows nothing of it, and it can come, change and go without a line moving.

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.data.AgentConfig
import app.talaria.data.chatKey
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatRow
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The chat offered, and how many there are to read after it. [sure]: false while that isn't certain yet: then only its room is kept, and nobody sees or hears it. */
internal data class NextChat(val row: ChatRow, val after: Int, val sure: Boolean = true)

/**
 * How much of what stands under the conversation is in view. The chat's place is its list's, as ever, and then this: the list has to be at its end for
 * any of it to show ([out] 0: it is all below the edge). So the reader who goes on past the end comes to it, and one who goes back leaves it first.
 */
internal class UnderChat(kept: List<Float> = listOf(0f, 0f, 0f)) {
    /** In px, from the lower edge of the screen's part up. More than [high]: what was there has gone, and its room stays until the reader moves. */
    var out by mutableFloatStateOf(kept[0])
    var high by mutableIntStateOf(kept[1].toInt())
        private set
    /** The chat has been seen: from then on what comes stays below the edge. */
    var stands = kept[2] > 0f
        private set
    private var wide = -1
    /** Its height in this layout, for [laidOut]'s question whether all of it fits. */
    var coming = 0
        private set

    /** Laid out this high, before anything is placed. [seen]: the chat itself is there; [fits]: a new reply, its question and this too, or it isn't a new one. */
    fun laidOut(now: Int, across: Int, seen: Boolean, fits: () -> Boolean) {
        coming = now
        if (!seen) return
        val was = high; val all = was > 0 && out >= was
        if (!stands) { out = if (now > 0 && fits()) now.toFloat() else 0f; stands = true }
        else if (across != wide && out > 0f) out = if (all) now.toFloat() else minOf(out, now.toFloat()) // back on this screen, or every line wraps anew
        if (high != now) high = now
        wide = across
    }

    val scroll = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y <= 0f || out <= 0f) return Offset.Zero
            val takes = minOf(available.y, out); out -= takes; return Offset(0f, takes)
        }
        /** What the list leaves over at its end. */
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (available.y >= 0f || out >= high) return Offset.Zero
            val takes = minOf(-available.y, high - out); out += takes; return Offset(0f, -takes)
        }
    }

    companion object { val Saver = listSaver<UnderChat, Float>(save = { listOf(it.out, it.high.toFloat(), if (it.stands) 1f else 0f) }, restore = { UnderChat(it) }) }
}

@Composable
internal fun rememberUnderChat(list: LazyListState): UnderChat {
    val under = rememberSaveable(saver = UnderChat.Saver) { UnderChat() }
    // The list was moved from its end by something else than a finger (steps opened there grow and keep their top, a screen reader goes up): the reader
    // stays where they are, and the room in view under the list becomes the list's. A frame later: a new message has been gone to by then.
    LaunchedEffect(under, list) {
        snapshotFlow { under.out > 0f && list.canScrollBackward }.collect { off ->
            if (off) { withFrameNanos { }; if (under.out > 0f && list.canScrollBackward) under.out = (under.out + list.dispatchRawDelta(-under.out)).coerceAtLeast(0f) }
        }
    }
    return under
}

/** The conversation, and [next] under its end. Without one the list is measured and placed as if this weren't here. [seen], [fits]: see [UnderChat.laidOut]. */
@Composable
internal fun ChatWithNext(under: UnderChat, list: LazyListState, seen: Boolean, fits: () -> Boolean, next: (@Composable () -> Unit)?, modifier: Modifier = Modifier, chat: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    // As a page that scrolls, so that a screen reader and a keyboard get there as well. Only from the end of the list: before that the list is what scrolls.
    val pages = if (next == null) Modifier else Modifier.semantics {
        verticalScrollAxisRange = ScrollAxisRange({ under.out }, { if (list.canScrollBackward) under.out else maxOf(under.high.toFloat(), under.out) })
        scrollBy { _, y -> val to = (under.out + y).coerceIn(0f, maxOf(under.high.toFloat(), under.out)); (to != under.out && !list.canScrollBackward).also { if (it) under.out = to } }
    }
    Layout({
        chat()
        if (next != null) Box(Modifier.scrollable(list, Orientation.Vertical).onFocusChanged { if (it.hasFocus) scope.launch { if (list.canScrollBackward) list.scrollToItem(0); under.out = under.high.toFloat() } }) { next() }
    }, modifier.clipToBounds().nestedScroll(under.scroll).then(pages)) { parts, room ->
        val conversation = parts[0].measure(room)
        val card = parts.getOrNull(1)?.measure(Constraints(maxWidth = room.maxWidth))
        Snapshot.withoutReadObservation { under.laidOut(card?.height ?: 0, room.maxWidth, seen, fits) }
        layout(conversation.width, conversation.height) {
            val up = under.out.roundToInt()
            conversation.place(0, -up); card?.place(0, conversation.height - up)
        }
    }
}

/** What is offered, while a finger may be on it: never another chat under it. One that can't be offered any more goes all the same. */
internal class HeldNext {
    private var last: NextChat? = null
    fun of(now: List<ChatRow>, held: Boolean): NextChat? {
        if (!held) last = now.firstOrNull()?.let { NextChat(it, now.size - 1) } else if (now.none { it.key == last?.row?.key }) last = null
        return last
    }
}

/**
 * The next chat to read: unread because its task ended, in the order of the list's NOW, whatever the list is filtered on. Null: none, or [here] something
 * runs or waits. Its agent's list has to have been read since the app came to the front, so that none is offered that is gone: that is asked for once if
 * it wasn't (a chat opened from a notice). [ended]: this chat's history is here to its end. Behind the lock nothing is worked out: no name is anywhere.
 */
@Composable
internal fun rememberNextChat(graph: AppGraph, list: ChatListModel, agents: List<AgentConfig>, states: List<RunUi>, thisChat: String?, here: Boolean, ended: Boolean, held: Boolean): NextChat? {
    val news by graph.news.collectAsState()
    val justEnded by graph.runs.justEnded.collectAsState()
    val returned by graph.returns.collectAsState()
    var asked by remember { mutableIntStateOf(-1) }
    val last = remember { HeldNext() }
    val covered = app.talaria.ui.common.LocalCovered.current
    val all = if (!here || covered || thisChat == null) emptyList() else { // while a reply streams in, this runs with every piece of it
        val busy = states.filter { it.sessionId != null && !it.synced && !it.sendFailed }.mapTo(HashSet()) { chatKey(it.agentId, it.sessionId!!) }
        list.toRead(agents, news.unread + justEnded.keys, news.endings + justEnded, busy).filter { it.key != thisChat }
    }
    val unsure = all.filterNot { list.readSince(it.agent.id, returned) }.mapTo(HashSet()) { it.agent.id }
    val ask = unsure.isNotEmpty() && asked != returned
    LaunchedEffect(ask, returned) {
        if (!ask) return@LaunchedEffect
        list.refresh(withHealth = false, again = true, only = unsure)
        snapshotFlow { list.refreshing }.first { !it }
        asked = returned
    }
    val sure = all.filter { it.agent.id !in unsure }
    if (!here) { last.of(emptyList(), false); return null }
    if (ask) return NextChat(all.first(), all.size - 1, sure = false)
    return last.of(sure, held)?.copy(sure = ended)
}

/** A finger is on the chat, or it moves, or did until just now. */
@Composable
internal fun rememberTouched(list: LazyListState): Pair<Modifier, () -> Boolean> {
    var down by remember { mutableStateOf(false) }; var touched by remember { mutableStateOf(false) }; var times by remember { mutableIntStateOf(0) }
    LaunchedEffect(list) {
        snapshotFlow { (down || list.isScrollInProgress) to times }.collectLatest { (on, _) -> if (on) touched = true else if (touched) { delay(TOUCHED_MS); touched = false } }
    }
    return remember {
        Modifier.pointerInput(Unit) { // only watching
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                down = true; touched = true; times++
                try { while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit } finally { down = false }
            }
        } to { touched }
    }
}
/** As the chat list's rows. */
private const val TOUCHED_MS = 700L

@Composable
internal fun NextToRead(next: NextChat, mark: app.talaria.ui.common.Mark?, modifier: Modifier, onOpen: () -> Unit) {
    val more = if (next.after > 0) "${next.after} more after this" else null
    // Another name in its place, or one that just came: for the usual moment a tap was meant for what stood there.
    val paused by pausedAfter(next.row.key)
    val body = if (!next.sure) Modifier.alpha(0f).clearAndSetSemantics { }
        else Modifier.border(1.dp, T.lineTap, SHAPE).clip(SHAPE).clickable(role = Role.Button) { if (!paused) onOpen() }.testTag("nextToRead")
    Row(modifier.fillMaxWidth().then(body).heightIn(min = 56.dp).padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 9.dp), horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
        app.talaria.ui.common.Signature(mark, T.agent(next.row.agent.color), 11.dp)
        Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "Next to read: ${next.row.title}, with ${next.row.agent.name}." + more?.let { " $it." }.orEmpty() }) {
            Text(listOfNotNull("Next to read", more).joinToString(" · "), color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp)
            Text(next.row.title.replace('\n', ' '), color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        StrokeIcon(Ico.chevronRight, T.gold, 19.dp)
    }
}
private val SHAPE = RoundedCornerShape(16.dp)

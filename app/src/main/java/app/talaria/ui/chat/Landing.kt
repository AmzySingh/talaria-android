package app.talaria.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.talaria.chat.ChatModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** READ-1: where the parts of the newest reply's row are: its "Worked for…" line, and the question above it (for a reply without steps). */
internal class RowMarks {
    var row by mutableStateOf<LayoutCoordinates?>(null)
    var log by mutableStateOf<LayoutCoordinates?>(null)
    var question by mutableStateOf<LayoutCoordinates?>(null)

    /** How far down its row the reply starts: at its worked line, else under the question; 0 with neither. Null: not laid out yet. */
    fun start(gap: Int): Int? {
        val r = row?.takeIf { it.isAttached } ?: return null
        log?.takeIf { it.isAttached }?.let { return r.localPositionOf(it, Offset.Zero).y.toInt() }
        return question?.takeIf { it.isAttached }?.let { r.localPositionOf(it, Offset(0f, it.size.height.toFloat())).y.toInt() + gap } ?: 0
    }
}

internal fun Modifier.marksRow(m: RowMarks?): Modifier = if (m == null) this else onPlaced { m.row = it }

/** On the list: moved by a finger, a landing is over at once, before anything else can move it ([LandOnReply]). */
@Composable
internal fun Modifier.endsLanding(model: ChatModel): Modifier = nestedScroll(remember(model) {
    object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset { if (available.y != 0f) model.readerMoved(); return Offset.Zero }
    }
})

/** The marks of the row being drawn, for the newest row only. */
internal val LocalRowMarks = compositionLocalOf<RowMarks?> { null }

@Composable
internal fun Modifier.marksLog(): Modifier = LocalRowMarks.current.let { m -> if (m == null) this else onPlaced { m.log = it } }

@Composable
internal fun Modifier.marksQuestion(): Modifier = LocalRowMarks.current.let { m -> if (m == null) this else onPlaced { m.question = it } }

/** The newest reply: its row's key, its words (blank: it hasn't any) and the row's place in the list. */
internal data class NewReply(val key: String, val text: String, val index: Int)

/**
 * READ-1: a chat opened on a reply that wasn't read yet ([ChatModel.landing]), when that reply is taller than the screen: its
 * "Worked for…" line is at the top edge, its first line under it. It stays there while the history, older messages, a picture or
 * a table still change what is drawn, until the reader moves the list or something else does (a message sent, Find, a jump).
 * A reply that fits stays at the bottom, as before, also when the keyboard then takes some of its room. [asBefore]: something waits at the end, or a task is at work: nothing moves.
 */
@Composable
internal fun LandOnReply(model: ChatModel, list: LazyListState, atBottom: MutableState<Boolean>, reply: NewReply?, asBefore: Boolean, marks: RowMarks, under: UnderChat) {
    val newest by rememberUpdatedState(reply)
    val leave by rememberUpdatedState(asBefore)
    // Taken with the rows it is about: told on its own, it would be known a moment before they are.
    val whole by rememberUpdatedState(!model.refreshing && !model.showingSaved && model.loadError == null)
    val marked by rememberUpdatedState(marks)
    val gap = with(LocalDensity.current) { 18.dp.roundToPx() } // between a turn's question and what follows it
    LaunchedEffect(model, model.landing, gap) {
        if (!model.landing) return@LaunchedEffect
        var shape: Any? = null // what the list was last placed for
        var place: Pair<Int, Int>? = null // and where
        var on = "" // and on which row
        var wide = 0; var atEnd = false // how wide the list was then, and whether the reply's end was what it showed
        var fits = 0 // the most room it fitted in: only a reply that grew can stop fitting, not a room that shrank
        // Another scroll came first: that one counts. This effect ends with it, so the landing is over too.
        suspend fun go(row: Int, offset: Int = 0) = try { list.scrollToItem(row, offset) } catch (e: CancellationException) { if (currentCoroutineContext().isActive) model.landing = false; throw e }
        snapshotFlow {
            val now = newest
            val rows = list.layoutInfo.visibleItemsInfo
            val row = rows.firstOrNull { it.row == now?.key }
            Look(now, row?.size, marked.start(gap), room(list), list.layoutInfo.viewportSize.width, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset,
                inSight = rows.any { it.index == now?.index }, asBefore = leave, whole = whole)
        }.collect { l ->
            if (!model.landing) return@collect
            val r = l.reply
            val said = r?.text?.trim().orEmpty()
            // A finished reply taking its place in the history is the same one, however its words are spaced.
            val other = model.landedOn.let { it != null && it != said } && !(on.startsWith("live-") && r?.key?.startsWith("turn-") == true)
            val moved = place != null && shape == l.shape && place != l.at
            if (l.asBefore || moved || other || l.whole && said.isEmpty()) {
                if (atBottom.value && !moved) go(0) // the newest at the end, as without this
                model.landing = false; return@collect
            }
            if (r == null || said.isEmpty()) return@collect // its rows are still on their way
            if (l.whole) model.landedOn = said
            if (l.height == null) { // it comes by here again once it is laid out: in the place of the row that was there, or gone to
                shape = null
                if (!l.inSight) go(r.index)
                return@collect
            }
            val start = l.start ?: return@collect
            if (shape == l.shape) return@collect
            val tall = l.height - start
            if (tall <= l.room) fits = maxOf(fits, l.room)
            else if (place != null && l.wide != wide && atEnd) fits = Int.MAX_VALUE // 0.0.9: nor one that only wraps anew, beside the box: its end is what is read
            if (tall > maxOf(fits, l.room)) { atBottom.value = false; under.out = 0f; go(r.index, tall - l.room) } // its start at the top, what doesn't fit below the edge
            else {
                if (tall > maxOf(fits, l.room) - under.out) under.out = 0f // #193: it fits, but not with what is offered under it
                if (place != null) { atBottom.value = true; go(0) }
            }
            atEnd = tall <= maxOf(fits, l.room)
            shape = l.shape; on = r.key; wide = l.wide
            place = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }
    }
}

private data class Look(val reply: NewReply?, val height: Int?, val start: Int?, val room: Int, val wide: Int, val at: Pair<Int, Int>, val inSight: Boolean, val asBefore: Boolean, val whole: Boolean) {
    val shape: Any get() = listOf(reply?.key, reply?.index, height, start, room, wide)
}

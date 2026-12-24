package app.talaria.ui.chat

// Where the reader is in the conversation, and keeping it there.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.unit.Constraints
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Whether the reader is at the newest message. A new message arriving changes the list, not the reader's
 * place, so only scrolling can turn this off.
 */
@Composable
internal fun rememberAtBottom(state: LazyListState): MutableState<Boolean> {
    val atBottom = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) } // saved with the list's place: back under another screen, not "at the bottom"
    LaunchedEffect(state) {
        snapshotFlow { (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < BOTTOM_SLACK_PX) to state.isScrollInProgress }.collect { (bottom, scrolling) ->
            if (bottom) atBottom.value = true else if (scrolling) atBottom.value = false
        }
    }
    return atBottom
}

/** The live replies held at their start (#55): gone to its end, the rest of one is followed. Shared by [KeepPlace], [growsInPlace] and [holdsItsTop]. */
internal class Held {
    val keys = HashSet<Any>()
    /** The finished turn whose work log was just opened or closed: its top stays where it is ([holdsItsTop]). */
    var opening: Any? = null
    /** Its height changed since this was last asked (it opens and closes over several frames). */
    var moved = false
    /** That change is kept back until a scroll ends. */
    var waiting = false
    /** How often a log was opened or closed: only the last time's wait lets go. */
    var times = 0
    /** READ-1: the list is being kept at the start of a new reply: [LandOnReply] alone moves it. */
    var landing: () -> Boolean = { false }
}

/**
 * The list is anchored at its bottom edge, so a row that grows pushes what you're reading up: move along with it. A live reply's
 * own growth is [growsInPlace]'s: this keeps your place when a finished reply takes its row, and when an earlier one grows.
 */
@Composable
internal fun KeepPlace(state: LazyListState, atBottom: MutableState<Boolean>): Held {
    val held = remember { Held() }
    LaunchedEffect(state) {
        var last: Triple<Any, Int, Int>? = null
        var rows = 0
        snapshotFlow { state.layoutInfo.let { l -> l.visibleItemsInfo.firstOrNull()?.let { Triple(it.key, it.size, it.index) } to l.totalItemsCount } }.collect { (now, count) ->
            val before = last
            val gone = count < rows // a row was taken away and none came for it
            last = now
            rows = count
            if (now == null || before == null || held.landing()) return@collect
            if (now.first != before.first) {
                // The reply here finished and took its live row's place at the bottom, a different height: what you read stays
                // where it is. Not when scrolling moved another row to the bottom of the screen, nor when the live row was only taken away
                // ("Put it back in the box"): the turn there now is an older one.
                if (isLive(before.first) && before.third == 0 && now.third == 0 && (now.first as? String)?.startsWith("turn-") == true && !gone && !atBottom.value)
                    state.dispatchRawDelta((now.second - before.second).toFloat())
                return@collect
            }
            if (isLive(now.first) || now.first == held.opening) return@collect // growsInPlace, or holdsItsTop, has moved the list already
            val grown = now.second - before.second
            if (grown > 0 && !atBottom.value) state.dispatchRawDelta(grown.toFloat())
        }
    }
    return held
}

private fun isLive(k: Any?) = (k as? String)?.startsWith("live-") == true

/**
 * A live reply's row ([key], at the bottom of a list made by [rememberAtBottom] and [KeepPlace]). The list keeps a row's bottom
 * edge still, so each new line would push the whole reply up and the list would move it back a frame later: the text jumped up
 * and down as it came in. Instead, while you read (not at the bottom, or the reply held at its start), the row first gives the
 * list its old height and asks it to move by the growth; measured again at once, it gives its new height as the list moves. What
 * you read stays still. At the bottom it is followed at once, as a chat does: until its start reaches the top of the screen, which
 * is where it is held (#55, §5.3). While a finger or a fling scrolls the list, new words wait below the row's edge (asking would
 * stop the scroll) and are given when it ends.
 */
internal fun Modifier.growsInPlace(state: LazyListState, key: Any, atBottom: MutableState<Boolean>, held: Held): Modifier =
    this then GrowsInPlace(state, key, atBottom, held)

private data class GrowsInPlace(val state: LazyListState, val key: Any, val atBottom: MutableState<Boolean>, val held: Held) : ModifierNodeElement<GrowsInPlaceNode>() {
    override fun create() = GrowsInPlaceNode(this)
    override fun update(node: GrowsInPlaceNode) { node.at = this }
}

private class GrowsInPlaceNode(var at: GrowsInPlace) : Modifier.Node(), LayoutModifierNode {
    private var shown = -1 // the height the list was last given

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val (state, key, atBottom, held) = at
        val scrolling = state.isScrollInProgress // read: words kept back while scrolling are given when the scroll ends
        val p = measurable.measure(constraints)
        val h = p.height
        var ask = false
        var crosses = false
        val give = Snapshot.withoutReadObservation {
            val was = shown
            when {
                was < 0 || h <= was -> h // new, or shrank: nothing to move
                !firstRow(state, key) -> h // another row is the list's anchor: this one grows away from it, nothing moves
                else -> {
                    // Only as its start goes out of view: one whose start was already out of view is followed.
                    crosses = atBottom.value && was <= room(state) && h > room(state) && key !in held.keys
                    if (atBottom.value && !crosses) h
                    else { ask = !scrolling; was }
                }
            }
        }
        if (give == h) shown = h
        return layout(p.width, give) {
            p.place(0, 0)
            if (ask) Snapshot.withoutReadObservation {
                // Asked while the list is laid out (its place known), not by a later step (review r1): the row is measured again in
                // this same layout pass (Compose runs a remeasure asked for during placement before the pass ends), and the list
                // with it, at the asked place. No scroll, frame or change of rows can come in between.
                if (firstRow(state, key) && !state.isScrollInProgress) {
                    if (crosses) { held.keys.add(key); atBottom.value = false } // reading now: "Jump to latest" goes to the end
                    state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset + if (crosses) h - room(state) else h - shown)
                    shown = h
                }
                this@GrowsInPlaceNode.invalidateMeasurement()
            }
        }
    }
}

/** The owner opened or closed the log of [key]'s row: its top stays still until its height has settled. */
internal fun CoroutineScope.holdTop(held: Held, key: Any) {
    held.opening = key
    val mine = ++held.times
    launch {
        do { held.moved = false; delay(HOLD_TOP_MS) } while ((held.moved || held.waiting) && held.times == mine)
        if (held.times == mine) held.opening = null
    }
}

private const val HOLD_TOP_MS = 600L

/**
 * A finished turn's row. Opening or closing its work log changes its height above the list's fixed bottom edge, which took the tapped
 * header off the screen. While that lasts ([holdTop]) the row's top stays still instead, at the bottom of the chat too, in the way of
 * [growsInPlace]: it first gives the list its old height and asks it to move by the difference, then its new one.
 */
internal fun Modifier.holdsItsTop(state: LazyListState, key: Any, atBottom: MutableState<Boolean>, held: Held): Modifier =
    this then HoldsItsTop(state, key, atBottom, held)

private data class HoldsItsTop(val state: LazyListState, val key: Any, val atBottom: MutableState<Boolean>, val held: Held) : ModifierNodeElement<HoldsItsTopNode>() {
    override fun create() = HoldsItsTopNode(this)
    override fun update(node: HoldsItsTopNode) { node.at = this }
}

private class HoldsItsTopNode(var at: HoldsItsTop) : Modifier.Node(), LayoutModifierNode {
    private var shown = -1 // the height the list was last given
    private var waiting = false // a change is kept back until a scroll ends

    /** Off the screen: nothing waits any more, and the list may use this again for another turn's row. */
    override fun onDetach() { shown = -1; if (waiting) { waiting = false; at.held.waiting = false } }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val (state, key, atBottom, held) = at
        val p = measurable.measure(constraints)
        val h = p.height
        val mine = held.opening == key || waiting
        val scrolling = mine && state.isScrollInProgress // read only then: other rows aren't measured again for every scroll
        val move = mine && shown >= 0 && h != shown && Snapshot.withoutReadObservation { fromFirst(state, key) }
        if (waiting != (move && scrolling)) { waiting = !waiting; held.waiting = waiting }
        if (move) held.moved = true else shown = h
        return layout(p.width, if (move) shown else h) {
            p.place(0, 0)
            if (move && !scrolling) Snapshot.withoutReadObservation {
                // As in growsInPlace: asked during the layout, so the row and the list are measured again in this same pass.
                if (fromFirst(state, key) && !state.isScrollInProgress) {
                    val to = state.firstVisibleItemScrollOffset + h - shown
                    if (state.firstVisibleItemIndex > 0 || to >= BOTTOM_SLACK_PX) atBottom.value = false // reading the log: a new message doesn't take you to the end
                    state.requestScrollToItem(state.firstVisibleItemIndex, to)
                    shown = h
                }
                this@HoldsItsTopNode.invalidateMeasurement()
            }
        }
    }
}

/** Whether [key]'s row is on the screen and not below the row the list's scroll offset is measured from. */
private fun fromFirst(state: LazyListState, key: Any) =
    state.layoutInfo.visibleItemsInfo.any { it.key == key && it.index >= state.firstVisibleItemIndex }

/**
 * Whether [key]'s row is the list's first one, the one its scroll offset is measured from (re-check r2). The first row laid out can
 * be one seen only in the bottom padding, which `firstVisibleItemIndex` skips: then another row is the anchor.
 */
private fun firstRow(state: LazyListState, key: Any) =
    state.firstVisibleItemIndex.let { i -> state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }?.key == key }

internal fun room(state: LazyListState) = state.layoutInfo.let { it.viewportSize.height - it.beforeContentPadding - it.afterContentPadding }

internal const val BOTTOM_SLACK_PX = 60

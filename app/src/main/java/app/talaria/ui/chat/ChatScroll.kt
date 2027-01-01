package app.talaria.ui.chat

// Where the reader is in the conversation, and keeping it there.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.unit.Constraints
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.node.requireLayoutCoordinates
import app.talaria.markdown.TextLines
import kotlin.math.abs
import kotlin.math.roundToInt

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
    /** The one held there now, for a reader who was at the bottom and hasn't gone anywhere or opened anything since: once it fits the list again they are at the bottom again. */
    var crossed: Any? = null
        get() = field.takeIf { since == moves() }
        set(key) { field = key; since = moves(); turns = 1 }
    /** How many rows [crossed] is by now, counted from the bottom: words added to the task cut it into several finished turns. All of them have to fit. */
    var turns = 1
    private var since = 0
    /** How often the reader went somewhere by a tap (the end, a place in the outline, a match): without animations no scroll is seen then. */
    var moves: () -> Int = { 0 }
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
    /** 0.0.9: the chat is out of sight ([LocalAway]): a reply that outgrows it there isn't held at its start, as nobody saw that; for a reader at the end the end is there again. */
    var away = false
    /**
     * 0.0.11: this chat is in front and looked at. False while the app is away or locked, and on return until it is settled whether the chat opens at the
     * start of what came meanwhile ([IsLookedAt]): that is done only for a reader at the bottom, so nothing may take them from there before.
     */
    var lookedAt: () -> Boolean = { true }
    /** By task: where its steps and its reply stand. */
    private val stands = HashMap<String, Stand>()
    fun stand(task: String) = stands.getOrPut(task) { Stand() }
    /** The finished turn that took a live row's place by itself ([growsInPlace]), and the height it came to: [KeepPlace] doesn't move the list for that again. */
    var took: Any? = null
    var asked = -1
    /** 0.0.7: the row that moved the list for its own growth in the last layout, when it is one of a task's earlier turns. */
    var grew: Any? = null

    /** Of a [Stand] that a finished turn doesn't need any more: it is a row like any other. */
    var forgets: (task: String) -> Unit = { }

    /** The room kept above a reply goes once nothing above it can be seen: then that moves nothing on the screen. */
    fun tidy(state: LazyListState) {
        val l = state.layoutInfo
        for (s in stands.values) if (s.kept && !s.gone && !s.waits && s.behind.isEmpty()) {
            val row = l.visibleItemsInfo.firstOrNull { it.row == s.row }
            if (row == null || row.offset + row.size - (s.reply - maxOf(s.room, s.steps) + s.steps) >= l.viewportEndOffset) s.gone = true
        }
        stands.filterValues { it.gone && !it.waits && it.behind.isEmpty() && it.row != null && !isLive(it.row) }.keys.forEach { stands.remove(it); forgets(it) }
    }
    /** 0.0.5: how much of a list with this much room the box is about to take, in this same layout ([keepsPlaceAbove]). */
    var takes: Pair<Int, Int>? = null
    fun taken(state: LazyListState) = takes?.takeIf { it.first == room(state) }?.second ?: 0 // once the list has been laid out, it has less room
    fun roomLeft(state: LazyListState) = room(state) - taken(state)
    /** The keyboard went, or the row got shorter: all of [crossed] fits, and its end stays in sight as for anyone at the bottom. */
    fun fits(state: LazyListState, atBottom: MutableState<Boolean>) {
        val row = state.layoutInfo.visibleItemsInfo.firstOrNull { it.row == crossed } ?: return
        if (state.isScrollInProgress || landing() || state.firstVisibleItemIndex != 0 || row.index != 0) return
        // The room kept over the reply goes then: it doesn't count, once the list has more room than when the task ended. Before that nothing moves.
        val room = room(state); val kept = stands.values.firstOrNull { it.row == row.row && it.kept && !it.gone }
        if (kept != null && kept.list < 0) kept.list = room
        val its = state.layoutInfo.visibleItemsInfo.filter { it.index < turns }; if (its.size < turns) return
        val over = its.sumOf { if (it.row == row.row) 0 else it.size + state.layoutInfo.mainAxisItemSpacing } // the task's earlier turns
        if (over + row.size - (if (kept != null && room > kept.list) maxOf(kept.room - kept.steps, 0) else 0) > room) return
        keys.remove(row.row); letGo(); atBottom.value = true
        if (state.firstVisibleItemScrollOffset > 0) state.requestScrollToItem(0)
    }
    /**
     * 0.0.9: a finished turn comes in for the row [from] of its task, in front of a reader who isn't at the end: steps that were left open keep their look, and so
     * their height, while its row is on the screen. The history's headings and folds would push away what is over or under them. For a reader who never
     * scrolled, and is held at the question, only with words [added] to the task: those stand under the first of the steps.
     */
    fun asItRan(state: LazyListState, atBottom: MutableState<Boolean>, from: Any, added: Boolean) = Snapshot.withoutReadObservation {
        !atBottom.value && !landing() && (crossed == null || added) && state.layoutInfo.visibleItemsInfo.any { it.row == from }
    }
    /** ... and as the reader goes to the end, which moves everything: in a short chat it would never be out of sight. */
    fun letGo() { crossed = null; stands.values.forEach { if (it.kept) it.gone = true } }
}

/**
 * How a task's row stands. As the task ends its "Working" lines close, and they stand between the question and the reply: for a
 * reader who isn't at the bottom their [room] stays, so that neither moves, also when the saved reply takes the row's place ([StepsAndReply]).
 */
internal class Stand {
    /** The row that shows it: the live one, then the finished turn's. */
    var row: Any? = null
    /** From the row's top to its reply, and from the reply to the row's lower edge. */
    var reply = 0
    var below = 0
    /** From the top of the steps to the reply: as it was while the task ran, and what the steps themselves need. */
    var room = 0
    var steps = 0
    /** The task is over and its room stays; [gone]: no longer (out of sight, or the owner opened or closed the steps). */
    var kept = false
    /** How much room the list had then; below 0: not looked at yet. */
    var list = -1
    var gone by mutableStateOf(false)
    /** The whole reply came as the task ended, and was too long for a reader at the bottom: the question stays at the top, and no room is kept. */
    var top = false
    /** The row's height is behind until a scroll ends. */
    var waits = false
    /** 0.0.7: where the question ([ASKED]) and the words added to the task stood, from the live row's top. Those cut the task into several finished turns: each by the row it begins. */
    val said = HashMap<Any, IntRange>()
    /** The reply was still below the list's lower edge as the last of the finished turns took the row's place: its top stays, not its reply. */
    var under = false
    /** Of those turns, all but the last: the rows whose height is behind. */
    val behind = HashSet<Any>()

    /**
     * What stays for a reader who isn't down to the reply, in a live row whose top is [top] over the list's lower edge: the first of [said]
     * that is in sight ([high]: the list's upper edge), or the last one above it. Its place in the row.
     */
    fun reads(top: Int, high: Int): Int {
        val all = said.values.sortedBy { it.first }; val i = all.indexOfFirst { top - it.last < high }
        return (if (i < 0) all.last() else if (top - all[i].first > 0) all[i] else all[maxOf(i - 1, 0)]).first
    }
}
/** The key of a task's question among [Stand.said]. */
internal const val ASKED = ""

/** The [Stand] of the row being drawn; none for a turn that was in the history already. */
internal val LocalStand = androidx.compose.runtime.compositionLocalOf<Stand?> { null }

/** Whether the reader is at the newest message, or is being taken to a new reply: then no room is kept. */
internal val LocalFollows = androidx.compose.runtime.compositionLocalOf<() -> Boolean> { { true } }

/**
 * A reply's [steps] (with all that is said while it works), the [note] of before its last step and the [reply], 10 dp apart. The note is
 * the last there is to read until there is an answer ([noteIsReply]). [over]: the task has ended.
 */
@Composable
internal fun StepsAndReply(over: Boolean, steps: @Composable () -> Unit, noteIsReply: Boolean = false, note: @Composable () -> Unit = {}, reply: @Composable () -> Unit) {
    val stand = LocalStand.current; val follows = LocalFollows.current
    val apart = Arrangement.spacedBy(10.dp)
    Layout({ for (part in listOf(steps, note, reply)) Column(verticalArrangement = apart) { part() } }) { parts, room ->
        val placed = parts.map { it.measure(room) }; val gap = apart.spacing.roundToPx()
        val at = IntArray(3); var y = 0; var needs = 0; var top = 0
        for ((i, p) in placed.withIndex()) {
            if (y > 0 && p.height > 0) y += gap
            if (i == if (noteIsReply) 1 else 2) {
                needs = y
                if (stand != null) {
                    if (!over) { stand.kept = false; stand.list = -1; stand.top = false; if (stand.gone) stand.gone = false }
                    else if (!stand.kept && !follows()) stand.kept = true
                    stand.steps = needs
                    if (stand.kept && !stand.gone) y = maxOf(needs, stand.room) else stand.room = needs // steps opened and closed again leave no more than that
                }
                top = y
            }
            at[i] = y; y += p.height
        }
        stand?.below = y - top
        layout(maxOf(placed.maxOf { it.width }, room.minWidth), y) { placed.forEachIndexed { i, p -> p.placeRelative(0, at[i]) } }
    }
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
        var rows = 0; var wide = 0
        snapshotFlow { state.layoutInfo.let { l -> Triple(l.visibleItemsInfo.firstOrNull()?.let { Triple(it.row, it.size, it.index) }, l.totalItemsCount, l.viewportSize.width) } }.collect { (now, count, across) ->
            val before = last.takeIf { across == wide }; val grew = held.grew; held.grew = null; wide = across // 0.0.9: another width: [keepsItsLine] has moved it
            val gone = count < rows // a row was taken away and none came for it
            last = now
            rows = count
            if (now == null || before == null || held.landing()) return@collect
            if (now.first == held.took && (now.first != before.first || now.second == held.asked)) { held.asked = -1; return@collect } // it has moved the list itself
            if (now.first != before.first) {
                // The reply here finished and took its live row's place at the bottom, a different height: what you read stays
                // where it is. Not when scrolling moved another row to the bottom of the screen, nor when the live row was only taken away
                // ("Put it back in the box"): the turn there now is an older one.
                if (isLive(before.first) && before.third == 0 && now.third == 0 && (now.first as? String)?.startsWith("turn-") == true && !gone && !atBottom.value)
                    state.dispatchRawDelta((now.second - before.second).toFloat())
                return@collect
            }
            if (isLive(now.first) || now.first == held.opening || now.first == grew) return@collect // growsInPlace, or holdsItsTop, has moved the list already
            val grown = now.second - before.second
            if (grown > 0 && !atBottom.value) state.dispatchRawDelta(grown.toFloat())
        }
    }
    LaunchedEffect(state) { snapshotFlow { state.isScrollInProgress }.collect { if (it) held.crossed = null } } // where they are now is their own choice
    LaunchedEffect(state) { snapshotFlow { state.layoutInfo }.collect { held.takes = null; held.tidy(state); held.fits(state, atBottom) } }
    return held
}

/**
 * What a turn's row is called now. Its key in the list stays while a task's row goes on as the finished turn's, so the name is told beside it: as the kind
 * of row it is, the one other thing a list says of its rows. All are the same kind to the list: it may use any of them again for another.
 */
internal class RowName(val name: String) {
    override fun equals(other: Any?) = other is RowName
    override fun hashCode() = 0
}
/** "live-…" or "turn-…" for a turn, else its key. */
internal val LazyListItemInfo.row: Any get() = (contentType as? RowName)?.name ?: key

private fun isLive(k: Any?) = (k as? String)?.startsWith("live-") == true

/**
 * A live reply's row ([key], at the bottom of a list made by [rememberAtBottom] and [KeepPlace]). The list keeps a row's bottom
 * edge still, so each new line would push the whole reply up and the list would move it back a frame later: the text jumped up
 * and down as it came in. Instead, while you read (not at the bottom, or the reply held at its start), the row first gives the
 * list its old height and asks it to move by the growth; measured again at once, it gives its new height as the list moves. What
 * you read stays still. At the bottom it is followed at once, as a chat does: until its start reaches the top of the screen, which
 * is where it is held (#55, §5.3). While a finger or a fling scrolls the list, new words wait below the row's edge (asking would
 * stop the scroll) and are given when it ends.
 *
 * Once the task is [over], what changes under the start of its reply is made room for in the same way, taller or not: the reply
 * stays where it is, or the question for a reader who isn't down to the reply yet. And the finished turn that takes the row's place, [from]
 * that task, begins as the live row stood: in the frame it comes in, its reply is where it was, or its question ([asked]: it has the
 * task's question) for that reader. What the owner opens or closes ([holdTop]) keeps the row's top.
 *
 * 0.0.7: words added to the task cut it into several finished turns. For that reader the last one begins with its words where they were, and each
 * one before it, a [part], as high as it was in the live row: so the question, or the words being read ([Stand.reads]), is where it was.
 */
internal fun Modifier.growsInPlace(state: LazyListState, key: Any, atBottom: MutableState<Boolean>, held: Held, stand: Stand? = null, over: Boolean = false, from: Any? = null, asked: Boolean = false, part: Boolean = false): Modifier =
    this then GrowsInPlace(state, key, atBottom, held, stand, over, from, asked, part)

private data class GrowsInPlace(val state: LazyListState, val key: Any, val atBottom: MutableState<Boolean>, val held: Held, val stand: Stand?, val over: Boolean, val from: Any?, val asked: Boolean, val part: Boolean) : ModifierNodeElement<GrowsInPlaceNode>() {
    override fun create() = GrowsInPlaceNode(this)
    /** Not once it is off the screen: it has started over by then, and its old row may be shown by another node. */
    override fun update(node: GrowsInPlaceNode) { if (node.isAttached && node.at.key != key) node.startOver(); node.at = this }
}

private class GrowsInPlaceNode(var at: GrowsInPlace) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
    private var shown = -1 // the height the list was last given
    private var reply = 0 // and how far down it the reply began
    private var done = false // a finished turn that has its place: a row like any other
    private var begins = false // a finished turn that wasn't placed yet
    private var target: Int? = null // how far above the list's lower edge its reply has to be
    private var byTop = false // not its reply: its top
    private var wide = -1 // the width it was last measured for
    private var cut = -1 // the height an earlier turn is drawn to, when it is higher than the list was told

    /** What is kept back of an earlier turn isn't drawn either: it would lie over the words under it. */
    override fun ContentDrawScope.draw() { if (cut >= 0) clipRect(bottom = cut.toFloat()) { this@draw.drawContent() } else drawContent() } // told, as [size] here is its own

    /** Off the screen: the list may use this again for another row. */
    override fun onDetach() = startOver()

    /** Another row from here on, also where a task's row goes on as the finished turn's: that one has to find its place ([takeOver]). */
    fun startOver() {
        shown = -1
        wide = -1
        done = false
        begins = false
        cut = -1
        target = null
        byTop = false
        at.stand?.let { if (at.part) it.behind.remove(at.key) else if (it.row == at.key) it.waits = false }
    }

    /** A finished turn, measured for the first time: the list's last layout still has the live row it comes for, if that was on the screen. */
    private fun takeOver(): Unit = Snapshot.withoutReadObservation {
        val (state, key, atBottom, held, stand) = at
        val live = if (stand == null || held.landing()) null else state.layoutInfo.visibleItemsInfo.firstOrNull { it.row == at.from }
        val row = live.takeIf { !atBottom.value }
        if (row == null) {
            // At the bottom. A reply that came whole, and the saved one before a frame showed it, never was in the live row: then this turn is what
            // outgrows the list, from the height that row had, and it is held at its start as the live row would have been. Not one that came while
            // nobody looked: [LandOnReply] shows that. However it is held (a finger may keep it waiting, and go on), the row moves the list itself.
            if (live != null && !at.part && at.from !in held.keys && held.lookedAt()) { shown = live.size; held.took = key } else done = true
            if (!at.part) stand?.gone = true
        } else {
            val top = row.offset + row.size; val mine = if (at.asked) 0 else stand!!.said[key]?.first // where its question, or its added words, stood
            // Its reply is below the edge still; and with words added, some of what was said is in sight: else the reply is what stays, as the reader may be just over it.
            if (!at.part) stand!!.under = stand.top && held.crossed == at.from || top <= stand.reply && (at.asked || stand.said.values.any { top - it.first > 0 && top - it.last < state.layoutInfo.viewportEndOffset })
            byTop = mine != null && stand!!.under
            if (at.part) {
                val next = stand!!.said.values.map { it.first }.filter { mine != null && it > mine }.minOrNull()
                if (!byTop || next == null || mine!! < stand.reads(top, state.layoutInfo.viewportEndOffset)) done = true
                else { begins = true; reply = 0; shown = (next - mine - state.layoutInfo.mainAxisItemSpacing).coerceAtLeast(0) }
                return@withoutReadObservation
            }
            begins = true; shown = row.size; reply = if (byTop) mine!! else stand!!.reply; target = top - reply - held.taken(state); held.took = key
            if (held.crossed == at.from) { held.crossed = key; if (!at.asked) held.turns = stand!!.said.size } // all of its turns have to fit, not the last alone
        }
    }

    /** Of an earlier turn of a task: its question, or its added words, are out of sight above, and its lower edge is in sight. */
    private fun leftBehind(): Boolean {
        val l = at.state.layoutInfo; val row = l.visibleItemsInfo.firstOrNull { it.row == at.key } ?: return false
        val high = at.stand?.said?.get(if (at.asked) ASKED else at.key)?.let { it.last - it.first } ?: return false
        return row.offset > 0 && row.offset + row.size - high >= l.viewportEndOffset
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val (state, key, atBottom, held, stand) = at
        val anew = shown >= 0 && !begins && constraints.maxWidth != wide; wide = constraints.maxWidth
        if (at.from != null && !done && shown < 0) takeOver()
        if (anew && stand?.kept == true && !stand.gone) stand.gone = true // measured in lines that aren't there any more
        val p = measurable.measure(constraints)
        val h = p.height
        if (!at.part) { stand?.row = key; stand?.reply = h - stand.below }
        val start = if (stand == null || byTop) 0 else stand.reply
        if (done) return layout(p.width, h) { p.place(0, 0) }
        if (anew) { // 0.0.9: it only wraps anew: no growth, no crossing, nothing kept back. [keepsItsLine] around it keeps what is read
            shown = h; reply = start
            if (cut != -1) { cut = -1; invalidateDraw() }
            if (at.part) stand?.behind?.remove(key) else stand?.waits = false
            return layout(p.width, h) { p.place(0, 0) }
        }
        val scrolling = state.isScrollInProgress // read: words kept back while scrolling are given when the scroll ends
        var ask = false
        var crosses = false
        val give = Snapshot.withoutReadObservation {
            val was = shown
            val stays = at.over && stand != null && was >= 0 && !atBottom.value && !held.landing() // what is read stays, whatever changes
            when {
                // Kept back until the scroll ended, and by then the reader has gone on to what is under it: it grows upwards, out of sight.
                at.part && !begins && h != was && !scrolling && leftBehind() -> h
                stays && fromFirst(state, at.from?.takeIf { begins } ?: key) -> if (held.opening == key) { if (h != was) held.moved = true; ask = h != was && !scrolling; was } else {
                    val inSight = state.layoutInfo.visibleItemsInfo.any { (it.row == key || it.row == at.from) && it.offset + it.size > reply }
                    val top = stand?.top == true && held.crossed == key && at.asked // its question is what stays: the steps close under it
                    (if (!top && (inSight || begins)) was + start - reply else was).coerceAtLeast(0).also { ask = it != h && !scrolling }
                }
                was < 0 || h <= was -> h // new, or shrank: nothing to move
                // Another row is the list's anchor: this one grows away from it, nothing moves. Not where that row came in under this one in this same layout
                // (the next message, as the task ends): until now this was the anchor. Only a whole task's: one cut by words added to it comes in as new rows.
                !firstRow(state, key) && at.from?.let { firstRow(state, it) || at.asked && !at.part && fromFirst(state, it) } != true -> h
                else -> {
                    // Only as its start goes out of view: one whose start was already out of view is followed.
                    crosses = atBottom.value && was <= room(state) && h > held.roomLeft(state) && key !in held.keys && !held.away
                    if (atBottom.value && !crosses) h
                    else { ask = !scrolling; was }
                }
            }
        }
        if (at.from != null && !begins && give == h) { done = true; if (!at.part) held.asked = h }
        shown = give; reply = start
        (if (at.part && give < h) give else -1).let { if (cut != it) { cut = it; invalidateDraw() } }
        if (!at.part) { stand?.waits = give != h } else if (give != h) { stand?.behind?.add(key) } else { stand?.behind?.remove(key) }
        return layout(p.width, give) {
            p.place(0, 0)
            // A row came in under a task that is over (its added words, never read), and the list kept to this one: at the bottom that row is followed.
            if (at.over && at.from == null) Snapshot.withoutReadObservation {
                if (atBottom.value && !held.landing() && !state.isScrollInProgress && state.firstVisibleItemIndex > 0 && firstRow(state, key)) state.requestScrollToItem(0)
            }
            if (begins || ask) Snapshot.withoutReadObservation {
                val here = state.layoutInfo.visibleItemsInfo.firstOrNull { it.row == key }
                // Rows that came in under it (what was added and not read, the next task) don't push it up either.
                val off = target?.let { t -> here?.let { it.offset + it.size - start - t } } ?: 0
                target = null; begins = false
                if (off != 0) shown = (give - off).coerceAtLeast(0)
                // Asked while the list is laid out (its place known), not by a later step (review r1): the row is measured again in
                // this same layout pass (Compose runs a remeasure asked for during placement before the pass ends), and the list
                // with it, at the asked place. No scroll, frame or change of rows can come in between.
                else if (ask && (if (at.over) fromFirst(state, key) else firstRow(state, key)) && !state.isScrollInProgress) {
                    if (crosses) { // reading now: "Jump to latest" goes to the end
                        held.keys.add(key); held.crossed = key; atBottom.value = false
                        if (at.over && stand != null) { stand.top = true; stand.gone = true }
                    }
                    // A row that came in under a finished turn is the first one now: the offset counts from that, so what lies under the turn is added.
                    val under = here?.offset?.coerceAtLeast(0) ?: 0
                    val to = state.firstVisibleItemScrollOffset + if (crosses) h - held.roomLeft(state) + under else h - give
                    state.requestScrollToItem(state.firstVisibleItemIndex, if (state.firstVisibleItemIndex == 0) to.coerceAtLeast(0) else to)
                    shown = h; if (at.part) held.grew = key
                }
                this@GrowsInPlaceNode.invalidateMeasurement()
            }
        }
    }
}

/**
 * On the message box, which is measured before the list over it. As a [suggestion] comes into it (in the frame the reply ends in) or goes, the box
 * gets a line higher or lower: the list is moved by as much in the same layout, so what is read stays where it is. A reader at the end follows it,
 * as always. Only for that: whatever else changes the box's height does what it did.
 */
internal fun Modifier.keepsPlaceAbove(state: LazyListState, atBottom: MutableState<Boolean>, held: Held, suggestion: String?, closed: Boolean): Modifier =
    this then KeepsPlaceAbove(state, atBottom, held, suggestion, closed)

private data class KeepsPlaceAbove(val state: LazyListState, val atBottom: MutableState<Boolean>, val held: Held, val suggestion: String?, val closed: Boolean) : ModifierNodeElement<KeepsPlaceAboveNode>() {
    override fun create() = KeepsPlaceAboveNode(this)
    override fun update(node: KeepsPlaceAboveNode) { node.at = this }
}

private class KeepsPlaceAboveNode(var at: KeepsPlaceAbove) : Modifier.Node(), LayoutModifierNode {
    private var was: Pair<KeepsPlaceAbove, Int>? = null // as it was last measured, and its height

    override fun onDetach() { was = null }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        val (state, atBottom, held, suggestion, closed) = at
        Snapshot.withoutReadObservation {
            val (before, height) = was ?: return@withoutReadObservation
            val more = p.height - height
            if (more == 0 || before.suggestion == suggestion || !closed || !before.closed || held.landing()) return@withoutReadObservation
            held.takes = room(state) to more
            if (!atBottom.value && !state.isScrollInProgress) state.requestScrollToItem(state.firstVisibleItemIndex, (state.firstVisibleItemScrollOffset + more).let { if (state.firstVisibleItemIndex == 0) it.coerceAtLeast(0) else it })
        }
        was = at to p.height
        return layout(p.width, p.height) { p.place(0, 0) }
    }
}

/** The owner opened or closed the log of [key]'s row: its top stays still until its height has settled. */
internal fun CoroutineScope.holdTop(held: Held, key: Any) {
    held.opening = key; held.crossed = null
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
    private var wide = -1 // and the width it was measured for
    private var waiting = false // a change is kept back until a scroll ends

    /** Off the screen: nothing waits any more, and the list may use this again for another turn's row. */
    override fun onDetach() { shown = -1; wide = -1; if (waiting) { waiting = false; at.held.waiting = false } }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val (state, key, atBottom, held) = at
        val p = measurable.measure(constraints)
        val h = p.height
        val mine = held.opening == key || waiting
        val scrolling = mine && state.isScrollInProgress // read only then: other rows aren't measured again for every scroll
        val anew = constraints.maxWidth != wide; wide = constraints.maxWidth // 0.0.9: [keepsItsLine]'s
        val move = mine && shown >= 0 && h != shown && !anew && Snapshot.withoutReadObservation { fromFirst(state, key) }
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

/**
 * 0.0.9: the outermost of a turn's row, for when the chat gets another width (beside the message box as the keyboard comes up on a phone on its side, over it
 * again, the phone turned): every line wraps anew, and the list, which only knows how many pixels of its first row are below its edge, would show another
 * passage. So the last whole line over that edge stays there: found by its last letter before the row is measured, and again after ([TextLines]).
 * In the way of [growsInPlace]: the list first gets the old height and is asked to move, then the new one, in the same pass.
 * At the end of the chat there is nothing to do: the list stays at its end by itself. Held at a new reply's start, [LandOnReply] moves it.
 */
internal fun Modifier.keepsItsLine(state: LazyListState, key: Any, atBottom: MutableState<Boolean>, held: Held, lines: TextLines): Modifier =
    this then KeepsItsLine(state, key, atBottom, held, lines)

private data class KeepsItsLine(val state: LazyListState, val key: Any, val atBottom: MutableState<Boolean>, val held: Held, val lines: TextLines) : ModifierNodeElement<KeepsItsLineNode>() {
    override fun create() = KeepsItsLineNode(this)
    override fun update(node: KeepsItsLineNode) { if (node.at.key != key) node.startOver(); node.at = this }
}

private class KeepsItsLineNode(var at: KeepsItsLine) : Modifier.Node(), LayoutModifierNode {
    private var wide = -1 // the width it was last measured for
    private var shown = -1 // and the height the list was given
    private var line: TextLines.Place? = null // what was kept last: while it is still there it is what is kept again, so to and fro ends where it began
    private var ask = false

    override fun onDetach() = startOver()

    /** As [GrowsInPlaceNode.startOver]. */
    fun startOver() {
        wide = -1
        shown = -1
        line = null
        ask = false
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val (state, key, atBottom, held, lines) = at
        val anew = shown >= 0 && constraints.maxWidth != wide; wide = constraints.maxWidth
        if (anew) Snapshot.withoutReadObservation {
            ask = !atBottom.value && !held.landing() && firstRow(state, key)
            if (ask) {
                val row = requireLayoutCoordinates(); val edge = (shown - state.firstVisibleItemScrollOffset).toFloat()
                if (line?.now(row, shown)?.let { abs(it - edge) <= 1f } != true) line = lines.find(row, edge, shown)
            }
        }
        val p = measurable.measure(constraints)
        val h = p.height
        if (!ask) shown = h
        return layout(p.width, shown) {
            p.place(0, 0)
            if (ask) Snapshot.withoutReadObservation {
                ask = false
                val now = line?.now(requireLayoutCoordinates(), h)
                if (now != null && firstRow(state, key)) state.requestScrollToItem(state.firstVisibleItemIndex, (h - now).roundToInt().let { if (state.firstVisibleItemIndex == 0) it.coerceAtLeast(0) else it })
                shown = h
                this@KeepsItsLineNode.invalidateMeasurement()
            }
        }
    }
}

/**
 * Whether [key]'s row is on the screen and not below the row the list's scroll offset is measured from: that one is the first not wholly under the
 * list's lower edge. Told by where it stood in the last layout, not by `firstVisibleItemIndex`: while the rows are measured that already counts
 * a row that came in under them, and the places in the last layout don't (0.0.7: added words that were never read become a row of their own).
 */
private fun fromFirst(state: LazyListState, key: Any) =
    state.layoutInfo.let { l -> l.visibleItemsInfo.any { it.row == key && it.offset + it.size + l.mainAxisItemSpacing > 0 } }

/**
 * Whether [key]'s row is the list's first one, the one its scroll offset is measured from (re-check r2). The first row laid out can
 * be one seen only in the bottom padding, which `firstVisibleItemIndex` skips: then another row is the anchor.
 */
private fun firstRow(state: LazyListState, key: Any) =
    state.firstVisibleItemIndex.let { i -> state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }?.row == key }

internal fun room(state: LazyListState) = state.layoutInfo.let { it.viewportSize.height - it.beforeContentPadding - it.afterContentPadding }

internal const val BOTTOM_SLACK_PX = 60

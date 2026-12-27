package app.talaria.ui.chat

// VIS-12: a card above the message box fades and grows into place, and shrinks away, instead of moving the conversation in one jump.

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import app.talaria.ui.common.reduceMotion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

private const val IN_MS = 220
private const val OUT_MS = 150

/** One place for a card. [picture] is the card as it was drawn last: what shrinks away is only that, so nothing on it can be tapped, read out or answered. */
internal class Arrival(val picture: GraphicsLayer, val still: Boolean) {
    /** The screen is up: what comes now comes while the owner looks. A card that was there already simply stands there. */
    internal var up = false
    /** As high as it was laid out last: another card in its place grows (or shrinks) from there. */
    internal var height = 0
    /** How much of it there was then, 0 to 1: as much of the gap beside it. */
    internal var part = 0f
    /** The card itself is there. The phone can lose the picture (the app in the background) and asks for it anew: of a card that has gone there is none. */
    internal var here = false
    /** [picture] holds a card. */
    internal var drawn = false
    internal fun nothing() { height = 0; part = 0f }
}

/** A card on its way in. Until it has [settled] a finger on it does nothing. */
internal class Coming(still: Boolean, val from: Int, private val fromPart: Float) {
    internal val grown = Animatable(if (still) 1f else 0f)
    val settled by derivedStateOf { grown.value == 1f }
    internal fun part() = fromPart + (1f - fromPart) * grown.value
}

@Composable
internal fun rememberArrival(): Arrival {
    val picture = rememberGraphicsLayer(); val still = reduceMotion()
    return remember { Arrival(picture, still) }.also { a -> SideEffect { a.up = true } }
}

/** The card that is there now, by its [key]: another key is another card. Null: there is none. With animations turned off meanwhile, Compose itself ends it at its first frame. */
@Composable
internal fun Arrival.of(key: Any?): Coming? {
    SideEffect { here = key != null }
    if (key == null) return null
    val c = remember(key) { Coming(still || !up, height, part) }
    LaunchedEffect(c) { c.grown.animateTo(1f, tween(IN_MS)) }
    return c
}

/** Its top comes first, from behind the message box; its place grows with it. */
internal fun Modifier.arrives(a: Arrival, c: Coming): Modifier = this
    .then(Part(c::part))
    .graphicsLayer { if (!c.settled) { alpha = c.grown.value; clip = true } }
    .layout { card, room ->
        val p = card.measure(room)
        a.height = if (c.settled) p.height else (c.from + (p.height - c.from) * c.grown.value).roundToInt()
        a.part = c.part()
        layout(p.width, a.height) { p.place(0, 0) }
    }
    .pointerInput(c) {
        awaitPointerEventScope {
            var early = false // a finger that came down before it had settled does nothing until it is lifted
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (!c.settled) early = true
                if (early) e.changes.forEach { it.consume() }
                if (e.changes.none { it.pressed }) early = false
            }
        }
    }
    .drawWithContent { if (a.still) drawContent() else { a.picture.record { if (a.here) this@drawWithContent.drawContent() }; drawLayer(a.picture); a.drawn = true } }

/**
 * What can be tapped on a card, and whether it still stands where a finger saw it. Something that comes late (Skip, a line about what waits behind),
 * or goes, moves the rest under a finger on its way: until all of it has stood still for a moment, no finger that came before that answers anything,
 * nor one that was down already. As for a card that comes ([Coming]) this is about fingers only: a screen reader doesn't aim, and Deny never asks.
 */
internal class Standing {
    private val at = HashMap<Any, Rect>()
    private var up = false // what the card comes with is no change: a new card has its own pause
    private var moves by mutableIntStateOf(0)
    private var still by mutableIntStateOf(0)
    /** It has been moving for so long that waiting for it to end would mean waiting for ever: then only a finger it moves under doesn't count. */
    private var enough by mutableStateOf(false)
    /** The finger on the card: what had moved when it came down, or -1 while it moved. */
    private var finger: Int? = null

    fun mayTap(): Boolean = finger.let { f -> f == null || f == moves && !moving() }
    private fun moving() = moves != still && !enough

    /** [place]: where it is in the window, less what a finger has scrolled it. Whatever else changes that, or its size, is a move: nothing asks why. */
    fun put(part: Any, place: Rect) {
        val was = at[part]
        if (was != null && abs(was.left - place.left) <= 1f && abs(was.top - place.top) <= 1f && abs(was.right - place.right) <= 1f && abs(was.bottom - place.bottom) <= 1f) return
        at[part] = place
        if (up) moves++
    }
    fun gone(part: Any) { if (at.remove(part) != null && up) moves++ }

    suspend fun watch() {
        withFrameNanos { }; up = true
        while (true) {
            snapshotFlow { moves }.first { it != still }
            withTimeoutOrNull(ENOUGH_MS) { rest() } ?: run { enough = true; rest(); enough = false }
        }
    }
    private suspend fun rest() {
        do { val m = moves; val again = withTimeoutOrNull(NEXT_PROMPT_MS) { snapshotFlow { moves }.first { it != m } } } while (again != null || m != moves)
        still = moves
    }

    /** Seen before anything on the card is told of the finger, and forgotten once all of it has been. */
    suspend fun PointerInputScope.fingers() = awaitPointerEventScope {
        finger = null
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (finger == null) finger = if (moving()) -1 else moves
            if (e.changes.none { it.pressed }) { awaitPointerEvent(PointerEventPass.Final); finger = null }
        }
    }
    private companion object { const val ENOUGH_MS = 3_000L }
}

/**
 * READ-7: a prompt closed the screen of Find while its keyboard was up. The fingers are still typing, the keyboard slides away under them and the
 * card comes down to where the keys were. Until the keyboard has gone and the card has stood still for a moment, no finger on it does anything,
 * Deny neither. Only then: Deny has no pause otherwise. About fingers alone, as [Standing] is: a screen reader or a real keyboard answers at once.
 */
class AfterTyping {
    var on by mutableStateOf(false); private set
    private var times by mutableIntStateOf(0)
    private val at = HashMap<Any, Rect>()
    private var moves by mutableIntStateOf(0)

    fun begin() { on = true; times++ }
    fun put(part: Any, place: Rect) { if (at.put(part, place) != place) moves++ }

    /** [typing]: the keyboard is still there. Neither wait is for ever: a keyboard may never say that it has gone, a card may never stand still. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun watch(typing: () -> Boolean) = snapshotFlow { times }.collectLatest {
        if (it == 0) return@collectLatest
        withTimeoutOrNull(ENOUGH_MS) { snapshotFlow(typing).first { up -> !up } }
        withTimeoutOrNull(ENOUGH_MS) { snapshotFlow { moves }.mapLatest { delay(NEXT_PROMPT_MS) }.first() }
        on = false
    }
    /** A finger that came down before the end does nothing until it is lifted, as on a card that comes ([arrives]). */
    suspend fun PointerInputScope.fingers() = awaitPointerEventScope {
        var early = false
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (on) early = true
            if (early) e.changes.forEach { it.consume() }
            if (e.changes.none { it.pressed }) early = false
        }
    }
    private companion object { const val ENOUGH_MS = 3_000L }
}

/** The place whose fingers [on] looks after. */
internal fun Modifier.afterTyping(on: AfterTyping): Modifier = pointerInput(on) { with(on) { fingers() } }.standsIn(on, "room")

/** What has to stand still for it. */
internal fun Modifier.standsIn(on: AfterTyping, part: Any): Modifier = onGloballyPositioned { on.put(part, Rect(it.positionInWindow(), it.size.toSize())) }

@Composable
internal fun rememberStanding(): Standing = remember { Standing() }.also { s -> LaunchedEffect(s) { s.watch() } }

/** The card whose taps [on] looks after. */
internal fun Modifier.standing(on: Standing): Modifier = pointerInput(on) { with(on) { fingers() } }

/** One of the things on it. [scrolled]: how far a finger has scrolled what it is in ([ByHand]): that moves it too, and is no change. */
internal fun Modifier.standsOn(on: Standing, part: Any, scrolled: () -> Int): Modifier = composed {
    DisposableEffect(on, part) { onDispose { on.gone(part) } }
    onGloballyPositioned { on.put(part, Rect(it.positionInWindow() + Offset(0f, scrolled().toFloat()), it.size.toSize())) }
}

/**
 * How [far] a finger, or the fling it leaves, has scrolled [what]. Only that: the scroll also changes by itself (cut back as there is more room or
 * less to show, a button brought into view, a screen reader), and that moves things for a finger as anything else does.
 */
internal class ByHand(private val what: ScrollState) : NestedScrollConnection {
    var far = 0; private set
    private var from = 0
    private val down = HashMap<PointerId, Offset>()
    private var drags = false // the finger was moved, so what is scrolled is its doing, also the little that comes just after it is lifted
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset { from = what.value; return Offset.Zero }
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (drags || source == NestedScrollSource.SideEffect) far += what.value - from // (only a fling is a side effect)
        return Offset.Zero
    }
    suspend fun PointerInputScope.fingers() = awaitPointerEventScope {
        down.clear()
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (down.isEmpty()) drags = false
            if (e.changes.any { (it.position - down.getOrPut(it.id) { it.position }).getDistance() >= viewConfiguration.touchSlop }) drags = true
            if (e.changes.none { it.pressed }) { down.clear(); if (!what.isScrollInProgress) drags = false }
        }
    }
    /** Lifted, and at rest: what scrolls it next isn't that finger. */
    suspend fun watch() = snapshotFlow { what.isScrollInProgress }.collect { if (!it && down.isEmpty()) drags = false }
}

@Composable
internal fun rememberByHand(what: ScrollState): ByHand = remember(what) { ByHand(what) }.also { b -> LaunchedEffect(b) { b.watch() } }

/** Around the scroll that [by] watches. */
internal fun Modifier.byHand(by: ByHand): Modifier = nestedScroll(by).pointerInput(by) { with(by) { fingers() } }

/** Where a card was: its picture shrinks away, then nothing is left. For as long as there is no card. */
@Composable
internal fun Left(a: Arrival) {
    val from = remember { if (a.still) 0 else a.height }; val fromPart = remember { a.part }
    val density = LocalDensity.current; val direction = LocalLayoutDirection.current
    val left = remember { Animatable(1f) }
    var over by remember { mutableStateOf(from == 0) }
    LaunchedEffect(Unit) { if (!over) left.animateTo(0f, tween(OUT_MS)); a.nothing(); over = true
        if (a.drawn) { a.picture.record(density, direction, IntSize(1, 1)) { }; a.drawn = false } // nothing of the card is kept
    }
    if (!over) Spacer(Modifier.then(Part { fromPart * left.value }).fillMaxWidth().graphicsLayer { alpha = left.value; clip = true }
        .drawBehind { drawLayer(a.picture) }
        .layout { nothing, room -> val p = nothing.measure(room); a.height = (from * left.value).roundToInt(); a.part = fromPart * left.value; layout(p.width, a.height) { p.place(0, 0) } })
}

/** A card with a place of its own: [what] it is about, or null while there is none. */
@Composable
internal fun <T : Any> Comes(what: T?, card: @Composable (T) -> Unit) {
    val a = rememberArrival(); val c = a.of(what?.let { })
    if (what != null && c != null) Box(Modifier.arrives(a, c)) { card(what) } else Left(a)
}

/** How much of a card is there, 0 to 1, told to the [CardStack] it is in. */
private class Part(val of: () -> Float) : ParentDataModifier { override fun Density.modifyParentData(parentData: Any?): Any = this@Part }

/** Cards one under the other, [gap] apart. A gap comes and goes with the card it belongs to, so it is no jump of its own. */
@Composable
internal fun CardStack(modifier: Modifier, gap: Dp, content: @Composable () -> Unit) = Layout(content, modifier) { cards, room ->
    var above = 0f; var y = 0f // the most there is of any card above, and where the next one begins
    val placed = cards.map { card ->
        val part = (card.parentData as? Part)?.of?.invoke() ?: 1f
        val p = card.measure(room.copy(minWidth = 0, minHeight = 0)); y += gap.toPx() * minOf(part, above); val top = y.roundToInt()
        above = maxOf(above, part); y += p.height; p to top
    }
    layout(maxOf(room.minWidth, placed.maxOfOrNull { it.first.width } ?: 0), maxOf(room.minHeight, y.roundToInt())) { placed.forEach { (p, top) -> p.placeRelative(0, top) } }
}

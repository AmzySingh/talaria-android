package app.talaria.ui.chat

// VIS-12: a card above the message box fades and grows into place, and shrinks away, instead of moving the conversation in one jump.

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import app.talaria.ui.common.reduceMotion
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

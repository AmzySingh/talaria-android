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
import androidx.compose.ui.layout.layout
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
    /** The card itself is there. The phone can lose the picture (the app in the background) and asks for it anew: of a card that has gone there is none. */
    internal var here = false
}

/** A card on its way in. Until it has [settled] a finger on it does nothing. */
internal class Coming(still: Boolean, val from: Int) {
    internal val grown = Animatable(if (still) 1f else 0f)
    val settled by derivedStateOf { grown.value == 1f }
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
    val c = remember(key) { Coming(still || !up, height) }
    LaunchedEffect(c) { c.grown.animateTo(1f, tween(IN_MS)) }
    return c
}

/** Its top comes first, from behind the message box; its place grows with it. */
internal fun Modifier.arrives(a: Arrival, c: Coming): Modifier = this
    .graphicsLayer { if (!c.settled) { alpha = c.grown.value; clip = true } }
    .layout { card, room ->
        val p = card.measure(room)
        a.height = if (c.settled) p.height else (c.from + (p.height - c.from) * c.grown.value).roundToInt()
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
    .drawWithContent { if (a.still) drawContent() else { a.picture.record { if (a.here) this@drawWithContent.drawContent() }; drawLayer(a.picture) } }

/** Where a card was: its picture shrinks away, then nothing is left. For as long as there is no card. */
@Composable
internal fun Left(a: Arrival) {
    val from = remember { if (a.still) 0 else a.height }
    val left = remember { Animatable(1f) }
    var over by remember { mutableStateOf(from == 0) }
    LaunchedEffect(Unit) { if (!over) left.animateTo(0f, tween(OUT_MS)); a.height = 0; over = true }
    if (!over) Spacer(Modifier.fillMaxWidth().graphicsLayer { alpha = left.value; clip = true }
        .drawBehind { drawLayer(a.picture) }
        .layout { nothing, room -> val p = nothing.measure(room); a.height = (from * left.value).roundToInt(); layout(p.width, a.height) { p.place(0, 0) } })
}

/** A card with a place of its own: [what] it is about, or null while there is none. */
@Composable
internal fun <T : Any> Comes(what: T?, card: @Composable (T) -> Unit) {
    val a = rememberArrival(); val c = a.of(what?.let { })
    if (what != null && c != null) Box(Modifier.arrives(a, c)) { card(what) } else Left(a)
}

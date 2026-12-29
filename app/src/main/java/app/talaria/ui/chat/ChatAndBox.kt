package app.talaria.ui.chat

// 0.0.9: the chat and the message box, one below the other or side by side.

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * What a child of [ChatAndBox] is; one without a part is a bar over the chat. [Above]: the cards over the box, which get the room the others leave;
 * [Strip]: a line over it, as high as it is; [Away]: the chat, out of sight ([LocalAway]); [Floor]: draws nothing, it lies under all that stands over the chat's lower edge (toasts stay above it).
 */
internal enum class ChatPiece { Chat, Away, Slash, Above, Strip, Box, Floor }
internal fun Modifier.piece(p: ChatPiece) = layoutId(p)

/**
 * The writing desk has the whole screen (§7.20). The chat under it stays laid out as it last was, out of the window: the list knows its place in pixels
 * only, and what is read is found by the text ([keepsItsLine]) if the chat comes back in another width. Nobody sees it: nothing in it counts as seen.
 */
internal val LocalAway = androidx.compose.runtime.compositionLocalOf { false }

/** Not to be tapped (it stands outside the window), read out, or reached by a keyboard's Tab. */
internal fun Modifier.outOfReach(): Modifier = clearAndSetSemantics { }.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup()

/** Lower than this between the phone's bar and the keyboard, a box over the whole width leaves no more than a few lines of the chat. */
private val LOW = 240.dp
/** Side by side, it stays so up to here: a keyboard that gets a row more or less while it is typed on doesn't swing the two back and forth. */
private val LOW_NO_MORE = 290.dp
/** Narrower, a half has no room for the box's words between its buttons. */
private val TWO_HALVES = 520.dp

/**
 * The keyboard leaves too little height to read the chat over the box, and there is the width for both. Of the window, not of the way the phone is held;
 * and of where the keyboard is going, not where it is: so it changes once, as the keyboard begins to come or go, and not on its way.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberLowRoom(): Boolean {
    val window = LocalWindowInfo.current.containerSize; val d = LocalDensity.current; val to = LocalLayoutDirection.current
    val keyboard = WindowInsets.imeAnimationTarget.getBottom(d); val nav = WindowInsets.navigationBars; val hole = WindowInsets.displayCutout
    val high = window.height - WindowInsets.statusBars.getTop(d) - maxOf(keyboard, nav.getBottom(d))
    val across = window.width - maxOf(nav.getLeft(d, to), hole.getLeft(d, to)) - maxOf(nav.getRight(d, to), hole.getRight(d, to))
    val was = remember { booleanArrayOf(false) }
    return (keyboard > 0 && with(d) { high < (if (was[0]) LOW_NO_MORE else LOW).roundToPx() && across >= TWO_HALVES.roundToPx() }).also { was[0] = it }
}

/**
 * The chat with all that stands around it. Below each other as in a column: the bars, the chat with the room that is left, the "/" menu, the cards and
 * lines over the box, the box. [beside]: the box has the right half and grows upwards in it, and all the rest is in the left one. The same children in the
 * same places of the tree either way, only measured and placed otherwise: the box keeps its words, its cursor and the keyboard.
 */
@Composable
internal fun ChatAndBox(beside: Boolean, modifier: Modifier, content: @Composable () -> Unit) { val stood = remember { arrayOf<Constraints?>(null) } // the chat's room, as it last was
    Layout(content, modifier) { all, room ->
    val wide = room.maxWidth; val high = room.maxHeight
    val left = if (beside) wide / 2 else wide
    var free = high // what is left of the chat's own height
    fun take(across: Int = left, most: Int = free, least: Int = 0) = Constraints(maxWidth = across, minHeight = least.coerceIn(0, maxOf(most, 0)), maxHeight = maxOf(most, 0))
    fun piece(p: ChatPiece): List<Measurable> = all.filter { it.layoutId == p }
    // The box and the lines over it first, then the cards, then the menu: the chat gets what they leave.
    val bars = all.filter { it.layoutId !is ChatPiece }.map { m -> m.measure(take()).also { free -= it.height } }
    val chat = piece(ChatPiece.Chat)
    val boxes: List<Placeable>; val strips: List<Placeable>
    if (beside) {
        boxes = piece(ChatPiece.Box).map { it.measure(take(wide - left, high)) }
        strips = piece(ChatPiece.Strip).map { m -> m.measure(take()).also { free -= it.height } }
    } else {
        strips = piece(ChatPiece.Strip).map { m -> m.measure(take()).also { free -= it.height } }
        boxes = piece(ChatPiece.Box).map { m -> m.measure(take()).also { free -= it.height } }
    }
    val cards = piece(ChatPiece.Above).map { m -> m.measure(take(least = if (chat.isEmpty() && boxes.isEmpty()) free else 0)).also { free -= it.height } }
    val boxHigh = boxes.sumOf { it.height }
    val under = if (beside && strips.sumOf { it.height } + cards.sumOf { it.height } > 0) minOf(UNDER.roundToPx(), maxOf(free, 0)) else 0 // level with the box's lower edge
    free -= under
    // Over the box, as always, where two of its lines have room there; else under the chat, where there is more.
    val menuRight = beside && high - boxHigh >= MENU.roundToPx()
    val menu = piece(ChatPiece.Slash).map { m -> if (menuRight) m.measure(take(wide - left, high - boxHigh)) else m.measure(take()).also { free -= it.height } }
    val chats = chat.map { it.measure(take(least = free).also { c -> stood[0] = c }) }
    val away = piece(ChatPiece.Away).map { it.measure(stood[0] ?: Constraints.fixed(wide, high)) }
    val lines = cards + strips
    val leftHigh = under + lines.sumOf { it.height }
    val floorHigh = if (beside) maxOf(leftHigh, boxHigh) else leftHigh + boxHigh
    val floor = piece(ChatPiece.Floor).map { it.measure(Constraints.fixed(wide, floorHigh.coerceIn(0, high))) }
    layout(wide, high) {
        var y = 0
        fun stack(l: List<Placeable>, z: Float) = l.forEach { it.placeRelative(0, y, z); y += it.height }
        stack(bars, 0f); stack(chats, 0f)
        away.forEach { it.placeRelative(0, 4 * high, -4f) } // below all there is to see or to touch
        if (!menuRight) stack(menu, -1f)
        floor.forEach { it.placeRelative(0, if (beside) high - it.height else y, -3f) }
        // The grip's target reaches above the box's border. What stands over the box keeps its own taps and scrolls.
        stack(lines, -2f)
        if (!beside) stack(boxes, -2f) else {
            var up = high - boxHigh
            boxes.forEach { it.placeRelative(left, up, -2f); up += it.height }
            up = high - boxHigh - (if (menuRight) menu.sumOf { it.height } else 0)
            if (menuRight) menu.forEach { it.placeRelative(left, up, -1f); up += it.height }
        }
    }
} }

private val UNDER = 6.dp // as the box's own on the keyboard
private val MENU = 112.dp

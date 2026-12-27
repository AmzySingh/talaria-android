package app.talaria.ui.chat

// The words in the message box, and the draft (or answer) they belong to.

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange

/**
 * The field keeps words of its own; the draft is what is saved and sent. The two never differ: what the owner types goes into the draft before
 * the field shows it ([typed]), and what the app writes there is put into the field as the screen is drawn ([settle]), with the cursor at its end.
 */
internal class BoxText(words: String) {
    val field = TextFieldState(words)
    /** The words both had last: which of the two has changed since. */
    private var both = words
    /** How far the words are scrolled. The app's are shown from their end, also while the box isn't being typed in: the field only follows the cursor of one that is. */
    var scroll by mutableStateOf(ScrollState(Int.MAX_VALUE)); private set
    /** The words are others than the keyboard believes: it has to start afresh, or it may bring back what it still holds. */
    private var afresh = false

    /**
     * The owner's edit, before the field takes it. [draft] and [write]: the draft as it is at this moment. [instead]: other words to put in for what
     * was typed. [closed]: nothing may change now.
     */
    fun typed(edit: TextFieldBuffer, draft: () -> String, write: (String) -> Unit, closed: Boolean, instead: (String) -> String?) {
        val words = edit.toString(); val was = edit.originalText.toString()
        // The keyboard may report the same words once more after Send has emptied the box (only the cursor or its underline changed): nothing was written.
        if (words == was) return
        // The app has just written there (Send emptied it), and the field doesn't show it yet: those words stand, whatever the keyboard makes of the old ones.
        val now = draft(); if (now != both || afresh && was != now) return put(edit, now)
        if (closed) return edit.revertAllChanges()
        if (was.isEmpty()) instead(words)?.let { return put(edit, it) }
        both = words; write(words)
    }
    private fun put(edit: TextFieldBuffer, words: String) { edit.replace(0, edit.length, words); edit.placeCursorAtEnd(); both = words; afresh = true }

    /**
     * Makes the two the same again. [restart]: the keyboard is told to start afresh. What the app wrote is no step of the owner's typing: Ctrl+Z goes back to
     * it and no further, or it would bring back a message that was sent, or the words of another agent's box. [closed]: a send waits, and stays as it was.
     */
    @OptIn(ExperimentalFoundationApi::class)
    fun settle(draft: () -> String, write: (String) -> Unit, closed: Boolean = false, restart: () -> Unit) {
        val here = field.text.toString()
        // Changed in the field alone: Ctrl+Z, which asks nobody. Not over words of the app's that have only just come in.
        if (here != both && draft() == both && !afresh && !closed) { both = here; write(here) }
        val now = draft(); var wrote = afresh || now != both; both = now
        if (field.text.toString() != now) {
            if (field.composition == null) afresh = true // with a word underlined Compose tells the keyboard itself
            field.setTextAndPlaceCursorAtEnd(now); scroll = ScrollState(Int.MAX_VALUE); wrote = true
        }
        if (wrote) field.undoState.clearHistory()
        if (afresh) { afresh = false; restart() }
    }
}

/** Nothing is dropped into the box from another app. The field would take it; what lies over its words is asked first. */
internal fun Modifier.takesNoDrops() = dragAndDropTarget(shouldStartDragAndDrop = { true }, target = NoDrops)
private object NoDrops : DragAndDropTarget { override fun onDrop(event: DragAndDropEvent) = false }

/**
 * A slide that begins on the words pulls the box as one beside them does ([pullSteps]), while there is nothing to scroll in it. The field would take
 * the slide for itself, so this one looks first. A finger held still is the field's: it selects. So is one that was tapped just before.
 */
internal fun Modifier.pullsFromWords(scroll: ScrollState, now: Writing, enabled: Boolean, then: (Writing) -> Unit): Modifier = composed {
    val at by rememberUpdatedState(now); val go by rememberUpdatedState(then); val words by rememberUpdatedState(scroll)
    if (!enabled) return@composed this
    pointerInput(Unit) {
        var last: PointerInputChange? = null
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val second = last?.let { down.uptimeMillis - it.uptimeMillis < viewConfiguration.doubleTapTimeoutMillis && (down.position - it.position).getDistance() < viewConfiguration.touchSlop } == true // as the field counts them
            last = down
            if (second || down.type != PointerType.Touch || words.maxValue > 0) return@awaitEachGesture
            var moved = 0f
            val pulls = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                    if (c == null || !c.pressed || c.isConsumed) return@withTimeoutOrNull false
                    moved += c.positionChange().y
                    if (kotlin.math.abs(moved) > viewConfiguration.touchSlop) { c.consume(); return@withTimeoutOrNull true }
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            if (pulls != true) return@awaitEachGesture
            moved -= viewConfiguration.touchSlop * kotlin.math.sign(moved)
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!c.pressed && c.isConsumed) return@awaitEachGesture // the phone took the finger away: the home swipe, the notifications
                moved += c.positionChange().y; c.consume()
                if (!c.pressed) break
            }
            val to = at.pulled(moved, this); if (to != at) go(to)
        }
    }
}

package app.talaria.chat

import app.talaria.data.Drafts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** WRITE-9: words that waited to be sent, which the owner removed. Made at the tap, so that several come back in the order they were removed. [box]: their chat's message box, asked when they go back (a new chat can get its id meanwhile). */
class Removed(val words: String, internal val box: () -> String) {
    internal val nr = next.incrementAndGet()
    /** Back, or on their way: once. */
    internal var back = false
    private companion object { val next = java.util.concurrent.atomic.AtomicLong() }
}

/**
 * WRITE-9: the Undo of removed words (docs/SENDING.md). They are in no storage until it is tapped; then they go into their chat's message box,
 * unsent, and never back to where they waited. The app's, not a screen's: it works after the chat was left. Main thread only.
 */
class Removals(
    private val drafts: Drafts, private val scope: CoroutineScope,
    /** They are in this box now. False: nobody sees them there. */
    private val shown: (box: String) -> Boolean,
) {
    private val one = Mutex()

    /** Only for what storage has really let go of. */
    fun tell(what: List<Removed>, say: Messages) = say.removed(what) { all -> undo(all, say) }

    private fun undo(all: List<Removed>, say: Messages) {
        val mine = all.filter { !it.back }.onEach { it.back = true } // a double tap: once
        if (mine.isEmpty()) return
        scope.launch {
            one.withLock {
                var unseen = false
                // The first that can't be saved keeps those after it waiting too: the order stays.
                val left = mine.dropWhile { r ->
                    val moved = drafts.putBack(r.box, r.words)
                    if (moved == Drafts.Moved.Yes && !shown(r.box())) unseen = true
                    moved != Drafts.Moved.NotSaved
                }
                if (left.isNotEmpty()) {
                    left.forEach { it.back = false }
                    tell(left, say)
                    say.show("Couldn't save. Try again.")
                } else if (unseen) say.show("Back in the message box. It won't be sent by itself.")
            }
        }
    }
}

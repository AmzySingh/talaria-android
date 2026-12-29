package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.data.Drafts
import app.talaria.data.Waiting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The owner's words that came back unsent: those the task ended without reading ([undelivered]), and a follow-up kept back because its task
 * didn't succeed ([heldBack]). The chat's own record, saved with the end of its task, has them (docs/SENDING.md): this shows it, and lets go of
 * them when the owner says so. Sending them is [ChatModel]'s.
 */
class ReturnedWords(private val graph: AppGraph, private val chat: WhichChat, /** The screen's. */ private val scope: CoroutineScope, private val say: Messages) {
    /** `pending_steer` text that never reached the agent (§6.4). */
    var undelivered by mutableStateOf<String?>(null)
    /** #108: a follow-up queued "If it succeeds" whose task didn't: kept here, unsent, for the owner. */
    var heldBack by mutableStateOf<String?>(null)

    /** Counts reads and what the owner does with the notice: a read that comes back after a newer one, or after Dismiss or Send now, is old. */
    private var asked = 0

    fun read() {
        val key = chat.key ?: return
        val mine = ++asked
        scope.launch {
            runCatching { graph.store.undelivered(key) to graph.store.held(key) }.onSuccess { (u, h) -> if (mine == asked) { undelivered = u; heldBack = h } }
        }
    }

    /** They belong to a message now, or are in the box. */
    fun undeliveredGone() { asked++; undelivered = null }
    fun heldGone() { asked++; heldBack = null }

    /** Back into the box, after what is there, in one write. */
    fun editHeld(onDone: (Drafts.Moved) -> Unit) {
        val t = heldBack ?: return
        val key = chat.key ?: return
        // The app's scope: a write cut short by leaving the chat would skip putting the box back, and the words would be in both.
        graph.scope.launch {
            val moved = graph.drafts.move(key, from = Waiting.Held(key, t)) { it.copy(text = Drafts.joined(it.text, t)) }
            if (moved == Drafts.Moved.Yes) heldGone() else read() // gone or grown meanwhile, or not saved: as it is now
            onDone(moved)
        }
    }
    fun dismissHeld() {
        val t = heldBack ?: return
        heldGone()
        dismissed(t) { graph.store.dismissHeld(it, t) }
    }
    fun dismissUndelivered() {
        val t = undelivered ?: return
        undeliveredGone()
        dismissed(t) { graph.store.dismissUndelivered(it, t) }
    }
    /** Outlives this screen. Undo (WRITE-9) is offered only for what storage has let go of: sent or moved by another screen meanwhile, or not saved, the card shows what there is now. */
    private fun dismissed(words: String, letGo: suspend (chat: String) -> Boolean) {
        val key = chat.key ?: return
        val one = Removed(words) { key }
        graph.scope.launch {
            try { if (letGo(key)) graph.removals.tell(listOf(one), say) } catch (_: IOException) { say.show("Couldn't save. Try again.") }
            read()
        }
    }
}

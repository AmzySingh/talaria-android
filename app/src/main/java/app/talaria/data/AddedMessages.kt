package app.talaria.data

import androidx.compose.runtime.mutableStateMapOf
import app.talaria.history.AddedWords
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * #223: the messages added to each chat's tasks, in the order sent: when the owner sent them, and what is known of them. In
 * memory, so a screen has them in its first frame; saved, so an old chat still shows each as its own message with its own time.
 */
class AddedMessages(private val store: AppStore, scope: CoroutineScope) {
    private val map = mutableStateMapOf<String, List<AddedWords>>()
    /** Deleted chats ("agent/session") and removed agents ("agent/"): nothing of theirs comes back, however late. */
    private val gone = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val writing = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private val scope = scope
    private fun isGone(chat: String) = gone.any { chat == it || (it.endsWith("/") && chat.startsWith(it)) }

    init { scope.launch { val saved = AppStore.untilRead { store.added() }; synchronized(gone) { saved.forEach { (k, v) -> if (!isGone(k)) map[k] = v } }; ready.complete(Unit) } }

    fun of(chat: String): List<AddedWords> = map[chat].orEmpty()
    suspend fun loaded() = ready.await()

    /**
     * What is known changes, on screen at once and then saved; a full phone keeps only the first of the two. [write]: saves the
     * chat's new list itself, together with what goes with it. [lost]: those that leave the list for "Send now?", if they are still in it.
     */
    suspend fun change(chat: String, lost: Set<String> = emptySet(), write: (suspend (List<AddedWords>) -> Unit)? = null, how: (List<AddedWords>) -> List<AddedWords>) {
        ready.await()
        writing.withLock {
            val was = of(chat)
            val now = kept(how(was).filterNot { it.id in lost }.sortedBy { it.sentAtMs })
            val undelivered = was.filter { it.id in lost }.takeIf { it.isNotEmpty() }?.joinToString("\n\n") { it.words }
            if (now == was && undelivered == null && write == null) return
            synchronized(gone) { if (isGone(chat)) { if (write == null) return } else if (now.isEmpty()) map.remove(chat) else map[chat] = now }
            val saved = if (isGone(chat)) emptyList() else now
            if (write != null) write(saved) else try { store.setAdded(chat, saved, undelivered) } catch (e: java.io.IOException) { if (undelivered != null) { map[chat] = was; throw e } }
        }
    }

    /** Those still open always; of the others the newest, so that long ones don't pile up. */
    private fun kept(all: List<AddedWords>): List<AddedWords> {
        var room = ROOM
        return all.asReversed().filter { a -> a.open || (room > 0).also { room -= a.words.length + 200 } }.asReversed()
    }

    fun drop(chat: String) { forget(chat); scope.launch { writing.withLock { runCatching { store.setAdded(chat, emptyList()) } } } }
    /** [remove] drops the saved ones with the agent; only once it has are they forgotten here. Nothing is written meanwhile. */
    suspend fun forgetAgent(id: String, remove: suspend () -> Unit) = writing.withLock { remove(); forget("$id/") }
    private fun forget(what: String) = synchronized(gone) { gone += what; map.keys.filter { isGone(it) }.forEach { map.remove(it) } }

    private companion object { const val ROOM = 60_000 }
}

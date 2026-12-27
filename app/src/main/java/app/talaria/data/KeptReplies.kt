package app.talaria.data

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/**
 * What the owner has read of one task. [turn]: its place in the agent's history, null while that isn't known.
 * [next]: the first turn after it that is known to be another task's. [cut]: the task failed or was stopped, so another text
 * there is Hermes's line about it, not the reply. [repliedAtMs]: when it ended, [sentAtMs]: when the agent
 * got it (#221; [startedAtMs] is when it was first tapped); null: not known.
 */
@Serializable
data class KeptReply(val question: String, val startedAtMs: Long, val text: String, val turn: String? = null, val next: String? = null, val cut: Boolean = false, val repliedAtMs: Long? = null, val sentAtMs: Long? = null)

/**
 * Replies the owner has read but the agent's history doesn't hold, by chat and task. In memory, so a screen has them
 * in its very first frame; saved, so they outlive the app. Safe from any thread.
 */
class KeptReplies(private val store: AppStore, private val scope: CoroutineScope) {
    private val map = mutableStateMapOf<String, KeptReply>()
    private val touched = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Deleted chats ("agent/session|") and removed agents ("agent/"): nothing of theirs comes back, however late. */
    private val gone = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val writing = Mutex()
    private fun isGone(key: String) = gone.any { key.startsWith(it) }

    init { scope.launch { AppStore.untilRead { store.keptReplies() }.forEach { (k, v) -> synchronized(gone) { if (k !in touched && !isGone(k)) map[k] = v } } } } // nothing waits for it meanwhile

    /** By task. */
    fun of(chat: String): Map<String, KeptReply> = map.filterKeys { it.startsWith("$chat|") }.mapKeys { it.key.removePrefix("$chat|") }

    fun set(chat: String, task: String, reply: KeptReply?) {
        val key = put(chat, task, reply)
        scope.launch { write(key) }
    }

    /** Returns only when it is on disk (or can't be written). */
    suspend fun save(chat: String, task: String, reply: KeptReply?) = write(put(chat, task, reply))

    fun drop(chat: String) { forget("$chat|"); scope.launch { writing.withLock { runCatching { store.dropKeptReplies("$chat|") } } } }

    /** [remove] drops the saved ones with the agent; only once it has are they forgotten here. Nothing is written meanwhile. */
    suspend fun forgetAgent(id: String, remove: suspend () -> Unit) = writing.withLock { remove(); forget("$id/") }

    private fun forget(prefix: String) = synchronized(gone) { gone += prefix; map.keys.filter { it.startsWith(prefix) }.forEach { map.remove(it) } }

    private fun put(chat: String, task: String, reply: KeptReply?): String {
        val key = "$chat|$task"
        touched += key
        synchronized(gone) { if (reply == null || isGone(key)) map.remove(key) else map[key] = reply }
        return key
    }

    private suspend fun write(key: String) { writing.withLock { runCatching { store.setKeptReply(key, map[key]) } } } // what is true when it is written
}

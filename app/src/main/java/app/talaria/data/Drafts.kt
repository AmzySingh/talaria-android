package app.talaria.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import app.talaria.attach.Attached
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** An own-words answer to one prompt, kept until the agent confirms it or the owner decides what to do with it. */
@Serializable
data class SavedAnswer(
    val promptId: String, val generation: Int? = null, val text: String,
    /** Being posted right now: not in the box, but still saved in case the app dies before the reply. */
    @Transient val sending: Boolean = false,
)

/**
 * Words on their way into a running task, or that may have got there: kept until the agent says which, or the owner dismisses
 * them (docs/SENDING.md). They never go back into the box by themselves unless it's certain that they didn't arrive.
 */
@Serializable
data class Addition(val id: String, val words: String, val task: String, val taskText: String, val atMs: Long)

@Serializable
data class ChatDraft(val text: String = "", val answers: List<SavedAnswer> = emptyList(), val additions: List<Addition> = emptyList(), val files: List<Attached> = emptyList()) {
    val isEmpty: Boolean get() = text.isEmpty() && answers.isEmpty() && additions.isEmpty() && files.isEmpty()
    /** Something the owner meant to send. */
    val unsent: Boolean get() = text.isNotBlank() || files.isNotEmpty()
}

/**
 * Unsent typing per chat: the ordinary draft and, separately, own-words answers. It is the single source
 * the screens read and write (main thread only), saved to settings storage so it survives leaving the chat
 * and the app being killed. Cleared on send, when the chat is deleted and when its agent is removed.
 */
class Drafts(
    private val store: AppStore, private val scope: CoroutineScope,
    private val agentExists: (String) -> Boolean, private val debounceMs: Long = 300,
) {
    private val map = mutableStateMapOf<String, ChatDraft>()
    private val deleted = HashSet<String>()
    /** The saved ones are here: until then a box that is empty may not stay so. */
    var loaded by androidx.compose.runtime.mutableStateOf(false)
        private set
    private val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** Being posted at this moment, by id: not yet "may have been added". */
    private val posting = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    private var pending: Job? = null
    private val writing = Mutex()
    /** Removed agents: until the agent list says so too, nothing is put back for them. */
    private val gone = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun exists(agentId: String) = agentId !in gone && agentExists(agentId)

    init {
        scope.launch {
            AppStore.untilRead { store.drafts() }.forEach { (k, saved) -> // a failed read would otherwise leave every send waiting for it
                val typed = map[k] // typed before the saved drafts arrived: keep both
                if (k !in deleted && exists(agentOf(k))) map[k] = if (typed == null) saved else ChatDraft(joined(saved.text, typed.text), saved.answers + typed.answers, saved.additions + typed.additions, saved.files + typed.files)
            }
            loaded = true
            ready.complete(Unit)
            if (pending != null) save()
        }
    }

    operator fun get(key: String): ChatDraft = map[key] ?: ChatDraft()

    fun update(key: String, change: (ChatDraft) -> ChatDraft) {
        if (key in deleted || !exists(agentOf(key))) return
        val old = get(key)
        val next = change(old)
        if (next == old) return
        if (next.isEmpty) map.remove(key) else map[key] = next
        save()
    }

    fun setText(key: String, text: String) = update(key) { it.copy(text = text) }

    /** A box became another one: what is still being read into it follows. */
    var onMoved: (from: String, to: String) -> Unit = { _, _ -> }
    /** Moves everything under [from] to [to], after anything already there. */
    fun move(from: String, to: String) {
        val d = get(from)
        if (from == to) return
        onMoved(from, to)
        if (d.isEmpty) return
        update(to) { ChatDraft(joined(it.text, d.text), it.answers + d.answers, it.additions + d.additions, it.files + d.files) }
        update(from) { ChatDraft() }
    }

    /** Takes text along only where there is none yet: two texts are never merged or overwritten. */
    fun moveIfEmpty(from: String, to: String) { if (!get(to).unsent && get(to).answers.isEmpty() && get(from).unsent) { update(to) { ChatDraft() }; move(from, to) } }

    fun forgetChat(key: String) { deleted += key; if (map.remove(key) != null) save() }

    /** [remove] drops the saved copies in the same write as the agent; only once it has are they forgotten here (what they had attached is returned). Nothing is saved meanwhile. */
    suspend fun forgetAgent(agentId: String, remove: suspend () -> Unit): List<Attached> = writing.withLock { remove(); gone += agentId; map.keys.filter { agentOf(it) == agentId }.flatMap { map.remove(it)!!.files } }

    // Debounced: typing only. What is sent changes hands in move().
    private fun save() {
        pending?.cancel()
        pending = scope.launch { delay(debounceMs); try { flush() } catch (_: java.io.IOException) { } } // a full phone: the next change tries again
    }

    /** [Changed]: the box is no longer the one it was about. [NotSaved]: it couldn't be written. Either way nothing has moved. */
    enum class Moved { Yes, Changed, NotSaved }

    /**
     * Changes the box and the saved message together. Not yes (and the box as it was, plus what was typed since) if it isn't the
     * box it was about any more, or if it can't be written. Nothing else ever moves words.
     */
    suspend fun move(
        key: String, put: (() -> ActiveRun)? = null, remove: Set<String> = emptySet(), from: Waiting? = null, hold: Pair<String, String>? = null,
        asItWas: ((ChatDraft) -> Boolean)? = null, change: (ChatDraft) -> ChatDraft,
    ): Moved {
        ready.await()
        return writing.withLock {
            val old = get(key)
            if (key in deleted || !exists(agentOf(key)) || asItWas?.invoke(old) == false) return Moved.Changed
            val next = change(old)
            if (next.isEmpty) map.remove(key) else map[key] = next
            var r = Moved.NotSaved
            try {
                r = if (store.moveSend(put?.invoke(), remove, map.filter { (k, d) -> !d.isEmpty && exists(agentOf(k)) }, from, hold)) Moved.Yes else Moved.Changed
            } catch (_: java.io.IOException) { }
            // As it was, with whatever was typed or answered meanwhile.
            if (r != Moved.Yes) get(key).let { now -> map[key] = now.copy(text = asBefore(old.text, next.text, now.text), additions = old.additions, files = old.files - next.files + (now.files - (next.files - old.files))) }
            r
        }
    }

    /**
     * The box's text after a write that didn't go through: [old], with what was typed or changed meanwhile, when the box said [next]. Words that
     * were to come into it, before or after [old], are still where they were, and never in the box as well.
     */
    private fun asBefore(old: String, next: String, now: String): String {
        if (now == next) return old
        if (next.isEmpty()) return joined(old, now)
        if (now.startsWith(next)) return old + now.removePrefix(next)
        if (next.startsWith(old)) next.removePrefix(old).let { after -> if (now.endsWith(after)) return now.removeSuffix(after) }
        if (next.endsWith(old)) next.removeSuffix(old).let { before -> if (now.startsWith(before)) return now.removePrefix(before) }
        // Changed inside those words, or they stand around the old text (a quote): only the paragraphs that weren't there.
        return joined(old, (now.split("\n\n") - next.split("\n\n").toSet()).joinToString("\n\n"))
    }

    // ---- WRITE-9: removed words, back in their box

    /** [box]: the words of this box wait for their own Undo ([takeBack] ends that wait), or are on their way out of it. [why], [still]: see [whyNot]. */
    private class Leaving(val box: () -> String, val takeBack: (() -> Unit)?, val why: () -> String, val still: (ChatDraft) -> Boolean)
    private val leaving = java.util.concurrent.ConcurrentHashMap.newKeySet<Leaving>()
    /** The words of [box] (asked each time: a new chat can get its id meanwhile) are about to be sent, until [job] is over. */
    fun leaving(job: Job, box: () -> String, takeBack: (() -> Unit)? = null, why: () -> String = { WAIT }, still: (ChatDraft) -> Boolean = { true }) { val l = Leaving(box, takeBack, why, still); leaving += l; job.invokeOnCompletion { leaving -= l } }
    /** A message is on its way out of this box: until that is over its words are still in it. */
    fun isLeaving(key: String) = leaving.any { it.box() == key }
    /**
     * Why nothing can be attached to this box at this moment: a message on its way out of it would change, and not go. Null: it can. One that can wait
     * without an end counts only while the box still holds it ([Leaving.still]): emptied or written anew, that message doesn't go any more.
     */
    fun whyNot(key: String): String? = leaving.firstOrNull { it.box() == key && it.still(get(key)) }?.why?.invoke()

    /**
     * [words] that waited elsewhere and were removed go into [box], after what is there, in one write. Never into a message on its way: one that
     * waits for its Undo is taken back first, one that is being placed is waited for, a moment. [Moved.NotSaved]: nothing was written. [Moved.Changed]: the chat or its agent has gone.
     */
    suspend fun putBack(box: () -> String, words: String): Moved {
        ready.await()
        val end = System.nanoTime() + PLACED_MS * 1_000_000
        while (true) {
            val key = box()
            leaving.forEach { if (it.box() == key) it.takeBack?.invoke() }
            var wait = false
            val r = move(key, asItWas = { wait = box() != key || isLeaving(key); !wait }) { it.copy(text = joined(it.text, words)) }
            if (!wait) return r
            if (System.nanoTime() > end) return Moved.NotSaved
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { delay(25) }
        }
    }

    /** Words for a running task: saved as such in the write that takes them out of the box, then [post]ed, once and never again. */
    suspend fun add(key: String, a: Addition, from: Waiting?, asItWas: (ChatDraft) -> Boolean, take: (ChatDraft) -> ChatDraft, post: suspend () -> Added): Pair<Moved, Added?> {
        posting[a.id] = true
        try {
            val moved = move(key, from = from, asItWas = asItWas) { take(it).let { d -> d.copy(additions = d.additions + a) } }
            if (moved != Moved.Yes) return moved to null
            val r = post()
            return moved to when (r) {
                Added.Yes, Added.Back -> r.also { dropAddition(key, a.id) }
                // If that can't be written it stays where it is, and is told as what it is there.
                Added.No -> if (move(key) { d -> d.copy(text = joined(a.words, d.text), additions = d.additions.filterNot { it.id == a.id }) } == Moved.Yes) r else Added.Maybe
                Added.Maybe -> r
            }
        } finally { posting.remove(a.id) }
    }
    enum class Added { Yes, No, Maybe, /** Accepted, but the task ended without reading it and gave it back: it waits under "Didn't reach the agent in time" already. */ Back }

    /** What may have been added to this chat's tasks, and is still to be told. */
    fun maybeAdded(key: String): List<Addition> = get(key).additions.filter { posting[it.id] != true }
    suspend fun dropAddition(key: String, id: String) { move(key) { d -> d.copy(additions = d.additions.filterNot { it.id == id }) } }

    /** Whether everything is now in storage. */
    suspend fun loaded() = ready.await()
    suspend fun flush(): Boolean = writing.withLock {
        if (loaded) store.setDrafts(map.filter { (k, d) -> !d.isEmpty && exists(agentOf(k)) })
        loaded
    }

    /**
     * Which of [items] nothing refers to: no box and no message, in storage or here. Nothing changes hands while [free] gets them.
     * The only way something taken off is ever deleted.
     */
    suspend fun unreferred(items: List<Attached>, free: (List<Attached>) -> Unit) {
        ready.await()
        writing.withLock {
            try { store.setDrafts(map.filter { (k, d) -> !d.isEmpty && exists(agentOf(k)) }) } catch (_: java.io.IOException) { } // then storage still refers to it, and the next start sees to it
            val kept = store.attachedIds() + map.values.flatMap { it.files }.map { it.id }
            free(items.filter { it.id !in kept })
        }
    }

    /** What is attached to one chat's draft, and to any of an agent's. */
    fun files(key: String): List<Attached> = get(key).files
    fun filesOfAgent(agentId: String): List<Attached> = map.filterKeys { agentOf(it) == agentId }.values.flatMap { it.files }

    private fun agentOf(key: String) = key.substringBefore('/')

    companion object {
        const val WAIT = "Wait until your message has gone, or tap Undo."
        /** How long [putBack] waits for a message that is being placed. */
        private const val PLACED_MS = 3_000L

        /** Slots for a chat that doesn't exist yet. A prefilled one ("Ask {agent} instead") has its own. */
        fun newChat(agentId: String, prefilled: Boolean = false) = chatKey(agentId, if (prefilled) "/prefill" else "/new")

        fun joined(a: String, b: String): String {
            // #55: a quote ("Ask about this") stays at the very start, or Hermes would read it as part of the request.
            val (qa, ra) = app.talaria.history.ReplyQuote.split(a); val (qb, rb) = app.talaria.history.ReplyQuote.split(b)
            val text = listOf(ra, rb).filter { it.isNotBlank() }.joinToString("\n\n")
            // Two quotes: both in the one quote, so both stay reference and neither is dropped.
            return listOfNotNull(qa, qb).takeIf { it.isNotEmpty() }?.let { app.talaria.history.ReplyQuote.withQuote(text, it.joinToString(" … ")) } ?: text
        }
    }
}

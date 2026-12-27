package app.talaria.data

import androidx.compose.runtime.mutableStateMapOf
import app.talaria.api.MessageDto
import app.talaria.attach.Attached
import app.talaria.attach.Parts
import app.talaria.history.Transcript
import app.talaria.history.Turn
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * #181: user row keys persisted by Hermes (or a server) for cleanly deferred compression attempts that were
 * automatically retried as part of one logical send. Stored per chat so closing and reopening the chat (or
 * restarting the app) still collapses automatic retries into one logical user bubble without ever hiding
 * legitimate repeated messages.
 */
class DeferredRows(private val store: AppStore, private val scope: CoroutineScope) {
    private val map = mutableStateMapOf<String, Set<String>>()
    /** Deleted chats ("agent/session") and removed agents ("agent/"): nothing of theirs comes back, however late. */
    private val gone = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val writing = Mutex()
    /** Guarded by [writing]: whether stored rows have been unioned into [map] at least once. */
    private var loaded = false
    /** Test hook invoked between the in-memory merge and acquiring [writing], to test concurrent saves and deletes. */
    internal var beforeWrite: (suspend () -> Unit)? = null

    private fun matchesMarker(chat: String, marker: String) = if (marker.endsWith("/")) chat.startsWith(marker) else chat == marker
    private fun isGone(chat: String) = gone.any { matchesMarker(chat, it) }

    init {
        scope.launch {
            AppStore.untilRead { writing.withLock { ensureLoaded() } } // nothing waits for it between two tries
        }
    }

    /** Called under [writing]: unions any persisted keys into [map] without ever discarding newer in-memory additions. Throws if they can't be read. */
    private suspend fun ensureLoaded() {
        if (loaded) return
        val saved = store.deferredRows()
        synchronized(gone) {
            saved.forEach { (k, v) ->
                if (!isGone(k) && v.isNotEmpty()) {
                    val cur = map[k].orEmpty()
                    val merged = v + cur
                    if (merged != cur) map[k] = merged
                }
            }
        }
        loaded = true
    }

    fun of(chat: String): Set<String> = map[chat].orEmpty()

    /**
     * Records [keys] immediately in memory (same frame) and persists the latest non-deleted set to disk
     * under [writing], so reversed saves never overwrite newer additions and deleted chats are never recreated.
     */
    suspend fun add(chat: String, keys: Set<String>) {
        if (keys.isEmpty()) return
        val accepted = synchronized(gone) {
            if (isGone(chat)) return
            map[chat] = map[chat].orEmpty() + keys
            true
        }
        if (!accepted) return
        beforeWrite?.invoke()
        writing.withLock {
            runCatching { ensureLoaded() }
            val current = synchronized(gone) { if (isGone(chat)) null else map[chat].orEmpty() }
            if (!current.isNullOrEmpty()) {
                runCatching { store.addDeferredRows(chat, current) }
            }
        }
    }

    fun drop(chat: String) {
        forget(chat)
        scope.launch { writing.withLock { runCatching { store.dropDeferredRows(chat) } } }
    }

    suspend fun forgetAgent(id: String, remove: suspend () -> Unit) = writing.withLock {
        remove()
        forget("$id/")
    }

    private fun forget(prefix: String) = synchronized(gone) {
        gone += prefix
        map.keys.filter { matchesMarker(it, prefix) }.forEach { map.remove(it) }
    }

    companion object {
        /** Sentinel meaning the session was confirmed empty (or newly created) before attempt 0. */
        const val SESSION_START = ""

        /**
         * Identifies up to [RunUi.deferredAttempts] leading empty duplicate user rows created strictly after
         * [RunUi.deferredBoundary] and immediately superseded by a later matching attempt of this logical send.
         * Fails open (returns empty) whenever a confirmed pre-send boundary is absent or missing from [rows],
         * or when the server did not persist deferred user rows. Never hides pre-boundary turns, non-empty
         * turns (including `[SILENT]` replies), or turns belonging to other sends.
         */
        fun duplicates(rows: List<MessageDto>, state: RunUi): Set<String> {
            val maxExtra = state.deferredAttempts
            if (maxExtra <= 0 || rows.isEmpty()) return emptySet()
            val boundary = state.deferredBoundary ?: return emptySet()
            val afterRows = if (boundary == SESSION_START) {
                if (rows.size >= 100) return emptySet() // cannot prove index 0 is the start of the session
                rows
            } else {
                val bIdx = rows.indexOfFirst { it.key == boundary }
                if (bIdx < 0) return emptySet() // boundary not in window: fail open
                rows.subList(bIdx + 1, rows.size)
            }
            if (afterRows.isEmpty()) return emptySet()

            // Any user row followed by ANY non-hidden non-user row (assistant, [SILENT], notice, tool, etc.) is not empty.
            val nonEmptyUsers = HashSet<String>()
            val rawByKey = HashMap<String, MessageDto>()
            var curUserKey: String? = null
            for (m in afterRows) {
                if (m.hidden) continue
                if (m.role == "user") {
                    curUserKey = m.key
                    rawByKey[m.key] = m
                } else if (curUserKey != null) {
                    nonEmptyUsers += curUserKey
                }
            }

            val turns = Transcript.turns(afterRows)
            if (turns.size < 2) return emptySet()

            val expectedText = state.userText.trim().ifBlank { if (state.files.isNotEmpty()) Parts.NO_WORDS else "" }
            val expectedImages = state.files.count { it.kind == Attached.Kind.Picture }
            val expectedTextFiles = state.files.filter { it.kind == Attached.Kind.Text }
            val expectedFileNames = expectedTextFiles.map { it.name }

            fun matchesUser(t: Turn): Boolean {
                val key = t.userKey ?: return false
                if (t.machine) return false
                if (t.userText?.trim() != expectedText) return false
                if (t.userImages != expectedImages) return false
                if (t.userFiles != expectedFileNames) return false
                if (expectedTextFiles.isNotEmpty()) {
                    val raw = rawByKey[key]?.text ?: return false
                    if (expectedTextFiles.any { f -> "===== attached file ${f.id}: " !in raw }) return false
                }
                return true
            }

            fun isEmptyDeferred(t: Turn): Boolean {
                val key = t.userKey ?: return false
                return matchesUser(t) &&
                    key !in nonEmptyUsers &&
                    !t.endsWithAnswer &&
                    t.answer.isBlank() &&
                    t.answerImages == 0 &&
                    t.log.isEmpty() &&
                    t.notice.isBlank() &&
                    !t.helperOut &&
                    t.plan == null &&
                    t.changes.isEmpty()
            }

            // Only leading matching turns immediately after the confirmed boundary belong to this logical send.
            // A deferred row is hidden only when immediately superseded by another matching turn of this send.
            val extra = LinkedHashSet<String>()
            var i = 0
            while (i + 1 < turns.size && extra.size < maxExtra) {
                val cur = turns[i]
                val next = turns[i + 1]
                if (!isEmptyDeferred(cur) || !matchesUser(next)) break
                // If this send itself produced no output/work (e.g. exhausted/failed/cancelled cleanly),
                // a subsequent turn that HAS an answer/log/notice belongs to a later send, not this one.
                if (state.outcome != RunPhase.Done && state.readable.isBlank() && state.log.isEmpty() && !isEmptyDeferred(next)) break
                extra += cur.userKey!!
                i++
            }
            return extra
        }

        /** Returns [rows] without any duplicate user rows identified by [duplicates]. */
        fun withoutDuplicates(rows: List<MessageDto>, state: RunUi): List<MessageDto> {
            val extra = duplicates(rows, state)
            return if (extra.isEmpty()) rows else rows.filterNot { it.key in extra }
        }
    }
}

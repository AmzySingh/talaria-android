package app.talaria.run

import app.talaria.run.RunTracker.Cleared
import app.talaria.run.RunTracker.Queued
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * "Send after it finishes": the queued words and their hand-over, exactly once, when the run ends. Its own lock, taken
 * inside the save lock ([saveLock], the task's own) where both are held, never the other way round.
 */
internal class RunQueue(
    private val state: MutableStateFlow<RunUi>,
    private val saveLock: Mutex,
    /** The task has been let go of: nothing about it is written any more. */
    private val forgotten: () -> Boolean,
    private val persist: suspend (RunUi) -> Unit,
) {
    private val queueLock = Any()
    private var queueTaken = false
    /** What was in it then. */
    private var taken: String? = null

    /** See [RunTracker.queueWith]. */
    suspend fun queueWith(text: String, onlyIfOk: Boolean, write: suspend (queued: String, ifOk: Boolean) -> Boolean): Queued = saveLock.withLock {
        val (next, ifOk) = synchronized(queueLock) {
            if (forgotten() || queueTaken) return Queued.Ended
            state.value.let { listOfNotNull(it.queued, text).joinToString("\n\n") to (if (it.queued != null) it.queuedIfOk else onlyIfOk) }
        }
        if (!write(next, ifOk)) return Queued.Failed
        synchronized(queueLock) { state.update { it.copy(queued = next, queuedIfOk = ifOk) } }
        Queued.Yes
    }

    /** See [RunTracker.clearQueue]. */
    suspend fun clearQueue(shown: String?): Cleared = if (shown == null) Cleared.Gone else withContext(NonCancellable) { // a screen that goes meanwhile doesn't cut it in two
        saveLock.withLock {
            fun startsWith(q: String?) = q != null && (q == shown || q.startsWith(shown + "\n\n"))
            val without = { s: RunUi -> (if (s.queued == shown) null else s.queued?.removePrefix(shown + "\n\n")).let { q -> s.copy(queued = q, queuedIfOk = q != null && s.queuedIfOk) } }
            val next = synchronized(queueLock) {
                if (queueTaken) return@withLock if (startsWith(taken)) Cleared.Taken else Cleared.Gone
                if (!startsWith(state.value.queued)) return@withLock Cleared.Gone // a second tap, or taken back into the box meanwhile
                without(state.value)
            }
            if (!forgotten()) try { persist(next) } catch (_: IOException) { return@withLock Cleared.NotSaved }
            synchronized(queueLock) { state.update(without) } // not taken meanwhile: that needs the save lock too
            Cleared.Removed
        }
    }

    /** See [RunTracker.removed]. */
    fun drop() = synchronized(queueLock) { state.update { it.copy(queued = null, queuedIfOk = false) } }

    /** See [RunTracker.withdrawQueue]. */
    suspend fun withdrawQueue(write: suspend (words: String) -> Boolean): String? = saveLock.withLock {
        val q = synchronized(queueLock) { if (forgotten() || queueTaken) null else state.value.queued } ?: return null
        // Once the lock is had, one step that can't be cut in two: words written where they go leave the queue, even if the
        // screen that asked goes meanwhile (otherwise they'd be in the box and sent too). Waiting for the lock still can be.
        withContext(NonCancellable) {
            if (!write(q)) null else { synchronized(queueLock) { state.update { it.copy(queued = null, queuedIfOk = false) } }; q }
        }
    }

    /** See [RunTracker.takeQueued]. */
    fun takeQueued(onTaken: () -> Unit): String? = synchronized(queueLock) {
        queueTaken = true
        taken = state.value.queued
        // Marked as on its way before it disappears from the state, so nobody sees a moment with nothing to come.
        state.value.queued.also { if (it != null) onTaken() }.also { state.update { s -> s.copy(queued = null) } }
    }
}

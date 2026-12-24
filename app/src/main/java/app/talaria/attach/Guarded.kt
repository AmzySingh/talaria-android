package app.talaria.attach

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Work on a stranger's file, on a thread of its own: it can hang where nothing can stop it (inside Android's PDF part, inside another app that
 * should send a file). Then the thread is left to itself and what waits behind it goes on.
 */
internal object Guarded {
    const val QUIET_MS = 45_000L
    private class Left : Exception()

    /**
     * [block] gets something to call while it gets on. Silent for [quietMs], it is given up on with [words]; [stuck] gets its thread, which may never end.
     * Cancelled: nobody waits for it any more, and it ends at its next sign of life; [stuck] gets it too, as that may never come.
     */
    suspend fun <T> run(words: String, quietMs: Long = QUIET_MS, stuck: (Thread) -> Unit = {}, block: (beat: () -> Unit) -> T): T = withContext(Dispatchers.Default) {
        val at = java.util.concurrent.atomic.AtomicLong(System.nanoTime()); val left = java.util.concurrent.atomic.AtomicBoolean()
        val done = CompletableDeferred<Result<T>>()
        // The whole of it, not only exceptions: out of memory or out of stack is an answer too, and must not end the app.
        val t = Thread(null, { done.complete(runCatching { block { if (left.get()) throw Left(); at.set(System.nanoTime()) } }) }, "talaria-attach", 4L * 1024 * 1024).apply { isDaemon = true; start() }
        try {
            while (true) {
                val rest = quietMs - (System.nanoTime() - at.get()) / 1_000_000
                if (rest <= 0) throw Refused(words)
                withTimeoutOrNull(rest) { done.await() }?.let { end ->
                    when (end.exceptionOrNull()) { is OutOfMemoryError -> throw Refused("That's too big for this phone."); is StackOverflowError -> throw Refused(words) }
                    return@withContext end.getOrThrow()
                }
            }
            @Suppress("UNREACHABLE_CODE") error("")
        } finally { if (!done.isCompleted) { left.set(true); t.interrupt(); stuck(t) } }
    }
}

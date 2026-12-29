package app.talaria.run

import app.talaria.api.RunEvent
import kotlinx.coroutines.channels.Channel
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener

internal sealed interface Sse {
    /** [dateMs]: when the agent answered, by its own clock (to the second). */
    data class Open(val dateMs: Long?) : Sse
    data class Event(val id: String?, val data: String) : Sse
    data object Closed : Sse
    data class Failure(val status: Int?, val retryAfterS: Long?) : Sse
}

/**
 * What one open connection says, in order. Bounded: a phone that can't keep up lets the stream go ([behind]) and takes it up again
 * from what it applied, never holding a whole answer twice.
 */
internal class EventStream : EventSourceListener() {
    private val messages = Channel<Sse>(QUEUE)
    /** The phone fell behind and the queue filled: the stream was let go, the connection is fine. */
    @Volatile var behind = false
        private set
    /** Taken while gathering words, not one of them. */
    private var held: Sse? = null

    /** The next message, waited for. Null: no more come. */
    suspend fun next(): Sse? {
        val had = held
        held = null
        return had ?: messages.receiveCatching().getOrNull()
    }

    /** [first] and the words already waiting behind it, each with its number: the answer is copied once, not once per word. */
    fun words(first: Pair<Int?, RunEvent.Delta>, now: Long): List<Pair<Int?, RunEvent.Delta>> {
        val words = mutableListOf(first)
        while (true) {
            val more = messages.tryReceive().getOrNull() ?: break
            val (q, d) = (more as? Sse.Event)?.let { e -> RunEvent.parse(e.data, now).let { (q, ev) -> (q ?: e.id?.toIntOrNull()) to ev } } ?: (null to null)
            if (d !is RunEvent.Delta) { held = more; break }
            words += q to d
        }
        return words
    }

    private fun put(m: Sse) {
        val r = messages.trySend(m)
        if (r.isFailure && !r.isClosed) { behind = true; messages.close() }
    }
    override fun onOpen(eventSource: EventSource, response: Response) { put(Sse.Open(response.headers.getDate("Date")?.time)) }
    override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) { put(Sse.Event(id, data)) }
    override fun onClosed(eventSource: EventSource) { put(Sse.Closed); messages.close() }
    override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
        put(Sse.Failure(response?.code, response?.header("Retry-After")?.trim()?.toLongOrNull()))
        runCatching { response?.close() }
        messages.close()
    }

    companion object {
        /** Stream events waiting to be applied, at most. */
        const val QUEUE = 512
    }
}

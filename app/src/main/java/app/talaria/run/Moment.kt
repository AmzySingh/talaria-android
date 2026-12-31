package app.talaria.run

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Something that happens this moment, said once, by the code that knows it. Nothing is kept: who isn't looking then never hears of it, so what
 * is loaded, read again, scrolled to or opened later can't be taken for it.
 */
sealed interface Moment {
    /** The agent has taken the message of [task] (its `localId`), at the first try that reached it. */
    data class Accepted(val task: String) : Moment
    /** The step with this id ([LogItem.Tool]) of [task] ended well. */
    data class StepDone(val task: String, val step: String) : Moment
    /** A task of the chat with this key ended with an answer that nobody has read. */
    data class Answered(val chat: String) : Moment
}

class Moments {
    private val told = MutableSharedFlow<Moment>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val now: SharedFlow<Moment> = told.asSharedFlow()
    fun tell(m: Moment) { told.tryEmit(m) }
}

/**
 * The step that [event] ended well: at work in [before], done [then]. Null for one that failed, one whose end isn't sure or didn't come
 * from the agent (a gap in the stream, the task's own end), and one that was over already.
 */
internal fun stepDone(event: app.talaria.api.RunEvent, before: List<LogItem>, then: () -> List<LogItem>): String? {
    if (event !is app.talaria.api.RunEvent.ToolCompleted && event !is app.talaria.api.RunEvent.Subagent) return null
    val after = then()
    val at = after.indices.lastOrNull { before.getOrNull(it) != after[it] } ?: return null
    val was = before.getOrNull(at) as? LogItem.Tool ?: return null
    val now = after[at] as? LogItem.Tool ?: return null
    val worked = was.status == StepStatus.Running || was.status == StepStatus.Waiting
    return now.id.takeIf { worked && now.status == StepStatus.Ok && !now.unsure && now.exit == null }
}

/** Its answer came just now, over the live stream: not found out later, after the app was closed or the phone slept. */
internal fun answeredNow(s: RunUi, now: Long): Boolean =
    s.outcome == RunPhase.Done && s.error == null && !s.expired && !s.unseen && s.finalText.isNotBlank() &&
        now - (s.endedAtMs ?: 0) in 0..ANSWERED_MS

/** Longer than the history of a finished task takes to be read. */
private const val ANSWERED_MS = 10_000L

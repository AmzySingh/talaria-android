package app.talaria.run

import app.talaria.api.RunEvent

/**
 * READ-9, READ-10: when a step began and how long it took. Hermes v1.0.0 sends no time a step took (`duration` is always 0),
 * but every event says when it was made, by the agent's clock. How long a step took is the difference between two of those, so
 * it holds for a step read again later, and for a phone whose clock is off. Only for a step that ran alone: of steps that run at
 * once Hermes sends every end when the last is done, so none of them has a time of its own. When it began by this phone's clock (for the
 * running clock) needs the agent's own (`aheadMs`, from the stream's answer): not known, there is no clock rather than a wrong one.
 */
internal object StepClock {
    /** [s] just after [e] was applied; [sentMs]: when the agent made it, by its own clock. */
    fun timed(s: RunUi, e: RunEvent, sentMs: Long?, aheadMs: Long?, now: Long): RunUi {
        if (s.outcome != null) return s
        if (e is RunEvent.ReplayTruncated) return s.together { it.durationS == null } // what began or ended beside them may be in the lost part
        val n = if (e is RunEvent.ToolStarted && s.log.count(::atWork) > 1) s.together(::atWork) else s
        return if (sentMs == null) n else marked(n, e, sentMs, aheadMs, now)
    }

    private fun marked(s: RunUi, e: RunEvent, sentMs: Long, aheadMs: Long?, now: Long): RunUi = when (e) {
        is RunEvent.ToolStarted -> s.step({ (if (e.callId != null) it.id == e.callId else it.tool == e.tool) && open(it) }) { it.copy(sentMs = sentMs, startedMs = began(sentMs, aheadMs, now)) }
        is RunEvent.Subagent -> if (e.started) s.step({ it.helper && open(it) }) { it.copy(sentMs = sentMs, startedMs = began(sentMs, aheadMs, now)) } else s
        is RunEvent.ToolCompleted -> s.step({ (if (e.callId != null) it.id == e.callId else it.tool == e.tool) && it.durationS == null && it.sentMs != null && !it.helper && !it.together && done(it) }) { t ->
            val ms = sentMs - t.sentMs!!
            if (ms < 0) t else t.copy(durationS = ms / 1000.0)
        }
        else -> s
    }

    private fun atWork(t: LogItem) = t is LogItem.Tool && !t.helper && (t.status == StepStatus.Running || t.status == StepStatus.Waiting)
    private fun RunUi.together(which: (LogItem.Tool) -> Boolean) = copy(log = log.map { if (it is LogItem.Tool && which(it)) it.copy(together = true) else it })

    private fun open(t: LogItem.Tool) = t.sentMs == null && (t.status == StepStatus.Running || t.status == StepStatus.Waiting)
    private fun done(t: LogItem.Tool) = t.status == StepStatus.Ok || t.status == StepStatus.Fail

    /** The stream's answer says the time in whole seconds: what looks a moment old has just happened. */
    private fun began(sentMs: Long, aheadMs: Long?, now: Long): Long? = aheadMs?.let { ahead -> (sentMs - ahead).let { if (now - it < JUST_NOW_MS) now else it } }
    private const val JUST_NOW_MS = 2_000L

    private inline fun RunUi.step(which: (LogItem.Tool) -> Boolean, to: (LogItem.Tool) -> LogItem.Tool): RunUi {
        val i = log.indexOfLast { it is LogItem.Tool && which(it) }
        return if (i < 0) this else copy(log = log.toMutableList().also { it[i] = to(it[i] as LogItem.Tool) })
    }
}

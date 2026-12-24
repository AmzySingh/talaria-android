package app.talaria.run

import kotlin.math.abs

/**
 * #221: when a reply ended, for a task this phone follows. The agent says so with the end itself. Times are said by this phone's
 * clock, as those of the chat's history are ([app.talaria.api.HermesClient.messages]), so the history that takes over says the same.
 */
internal object MessageClock {
    /** As for the history: less than half a minute is no difference (the agent's answers say the time in whole seconds). */
    fun here(agentMs: Long, aheadMs: Long?): Long = agentMs - (aheadMs?.takeIf { abs(it) > SAME_MS } ?: 0)
    private const val SAME_MS = 30_000L

    /**
     * [after] is [before] with what the stream just said; [sentMs]: when the agent said it. An end without a time is now, but not
     * in a stream read again later: when that was isn't known, and isn't said.
     */
    fun ended(before: RunUi, after: RunUi, sentMs: Long?, aheadMs: Long?, now: Long): RunUi =
        if (before.outcome != null || after.outcome == null) after
        else after.copy(repliedAtMs = sentMs?.let { here(it, aheadMs) } ?: now.takeIf { !after.unseen })
}

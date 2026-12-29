package app.talaria.chat

import app.talaria.run.LogItem
import app.talaria.run.RunError

/** What the reply footer says (§7.5): the model actually used, tokens, cost. */
data class Footer(
    val model: String?, val fallback: Boolean, val tokens: Long?, val cost: Double?,
    /** Another model answered than this one, which was asked. */
    val answeredInstead: String? = null,
)

/** Facts about a finished run kept after its live overlay is merged into history. */
data class TurnMeta(
    val footer: Footer? = null, val error: RunError? = null, val stopped: Boolean = false, val workedMs: Long? = null,
    /** The live work log, kept when the transcript has no tool rows to rebuild it from. */
    val liveLog: List<LogItem> = emptyList(),
    /** #223: [liveLog] is the whole task's, and turns before this one show their part of it (what was added cuts a task into several). */
    val part: Boolean = false,
    /** The provider it went out with (null: the agent's own): a limit that is said is this one's, whatever has been picked since. */
    val provider: String? = null,
    /** DEC-8: the agent restarted under it, and it never finished: how many steps had. */
    val restartedAfter: Int? = null,
    /** #221: for a history whose rows say no time. */
    val sentAtMs: Long? = null, val repliedAtMs: Long? = null,
)

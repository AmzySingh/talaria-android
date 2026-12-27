package app.talaria.run

import app.talaria.api.Prompt
import app.talaria.api.Runtime
import app.talaria.api.Usage

/** §6.1: `idle → sending → running ⇄ waiting_approval / waiting_answer → finishing → done | failed | cancelled | unknown`. */
enum class RunPhase {
    Sending, Running, WaitingApproval, WaitingAnswer, Finishing, Done, Failed, Cancelled, Unknown;

    val active: Boolean get() = this == Sending || this == Running || this == WaitingApproval || this == WaitingAnswer || this == Unknown
}

/** The separate connection state shown as the pill under the top bar (§6.3). */
sealed interface Conn {
    data object Live : Conn
    data object Reconnecting : Conn
    data class CaughtUp(val steps: Int) : Conn
}

enum class StepStatus { Running, Waiting, Ok, Fail }

/** One row of the work log (§7.4). Keyed by a stable id so open/closed state survives. */
sealed interface LogItem {
    val id: String

    data class Tool(
        override val id: String,
        val tool: String,
        val label: String,
        val status: StepStatus,
        val durationS: Double? = null,
        val output: String = "",
        val helper: Boolean = false,
        /** The history row holding the whole output, when [output] is only its start. */
        val fullKey: String? = null,
        val fullLength: Int = 0,
        /** A patch's added and removed lines in [output], when all of it is there. */
        val colours: List<app.talaria.history.Diff.Span> = emptyList(),
        /** History (1.11.0, #117): a call whose result row isn't there (stopped, or not written yet); live: one that a restart cut off (DEC-8). Shown as before; never folds. */
        val noResult: Boolean = false,
        /** READ-3, history only: the call as the agent made it, for the whole command; a live step has only its start, in [label]. */
        val call: app.talaria.history.StepCall? = null,
        /** READ-3: known to have printed nothing (a live step's end doesn't say). */
        val nothing: Boolean = false,
        /** READ-8: "exit 1", a command that ran and ended with another code than 0. That isn't a failure: a check that finds nothing ends so too. */
        val exit: String? = null,
        /** READ-8: one line of why, for a step that failed or has an [exit]. */
        val why: String = "",
        /** READ-9, live only: when it began, by the agent's own clock (how long it took is a difference on that one clock). */
        val sentMs: Long? = null,
        /** READ-10, live only: when it began, by this phone's clock. Null: not known, so it has no clock. */
        val startedMs: Long? = null,
        /** READ-9, live only: another step ran beside it, so how long it took isn't known. */
        val together: Boolean = false,
        /** READ-8: how it ended isn't known: its result was moved to a file, and what is left doesn't say; live: a part of the stream was lost while it was open. */
        val unsure: Boolean = false,
        /** READ-8, live only: the approval this command waited for, and the log's words for a no to it. */
        val asked: String? = null,
        val refused: String? = null,
        /** History only: the row of its call, and which of that row's calls it is: some models use one [id] for several steps. */
        val row: String? = null,
        /** Live only: Hermes's id of the helper (`subagent_id`), to tell several at once apart. One sent on again keeps it. */
        val helperId: String? = null,
    ) : LogItem {
        /** "Running" while it does it, "Ran" once it's done (READ-10). */
        val verb: String get() = if (helper) "Helper" else if (status == StepStatus.Running || status == StepStatus.Waiting) doingFor(tool) else verbFor(tool)
    }

    data class Note(override val id: String, val text: String) : LogItem
    /** What the owner did while it worked, as the log says it. What they added to the task is a message of its own ([RunUi.added]). */
    data class You(override val id: String, val text: String) : LogItem
    data class Thought(override val id: String, val text: String, val seconds: Int? = null) : LogItem
}

fun verbFor(tool: String): String = when (tool.lowercase()) {
    "terminal", "shell", "bash", "execute_code" -> "Ran"
    "read_file" -> "Read"
    "write_file", "patch", "edit_file" -> "Edited"
    "web_search", "search_files", "search" -> "Searched"
    "skill_view", "skills_list", "skill" -> "Skill"
    "delegate_task" -> "Helper"
    "clarify" -> "Asked" // the owner
    else -> "Used"
}

/** READ-10: the same while the step is still at it. */
fun doingFor(tool: String): String = when (val done = verbFor(tool)) {
    "Ran" -> "Running"
    "Read" -> "Reading"
    "Edited" -> "Editing"
    "Searched" -> "Searching"
    "Used" -> "Using"
    "Asked" -> "Asking"
    else -> done // "Skill", "Helper": names, not verbs
}

/** Errors the run screen shows as a card (§7.11). Plain words only, built by the UI. */
sealed interface RunError {
    /**
     * [untilMs]: when the provider says it can be used again ("retry after 319581s", from when it failed). [otherModel]: the
     * run asked for another provider than the one whose limit stopped it (Hermes 0.23.5 tries its main route first).
     * [retried]: automatic retries already ran and exhausted (e.g. concurrent compression still running).
     */
    data class Failed(val reason: String?, val why: Why = Why.Unknown, val untilMs: Long? = null, val otherModel: Boolean = false, val retried: Boolean = false) : RunError
    data object Unreachable : RunError
    data object KeyRejected : RunError
    /** The phone's key store wouldn't give the key: nothing was asked of the agent. */
    data object KeyUnreadable : RunError
    data class RateLimited(val retryAtMs: Long?) : RunError
    data class Restarting(val retryAtMs: Long?) : RunError
    /** #181: concurrent context compression is running on the session; waiting to retry automatically. */
    data class Compressing(val retryAtMs: Long, val attempt: Int = 1, val maxAttempts: Int = 6) : RunError
    /** Hermes's own limit on concurrent tasks (429 rate_limit_exceeded), not the model provider's. */
    data object Busy : RunError
    data object ReadOnly : RunError
    data object NotSent : RunError
    /**
     * #108: the agent stopped before it was done without anything going wrong (Hermes: `run.failed` with no `error` and one of
     * its budget reasons in `turn_exit_reason`, such as its rounds running out). What it did is kept, and the owner can ask it
     * to go on. [exitReason] is Hermes's own label: only ever matched, never shown.
     */
    data class Unfinished(val exitReason: String) : RunError
}

/** #108: it finished and nothing about it went wrong: what "Only if successful" waits for. Nobody knowing how it ended isn't clean. */
val RunUi.clean: Boolean get() = outcome == RunPhase.Done && error == null && !expired

/** #181: the run ended with concurrent compression and zero work/steer/stop arrived on a complete stream, so an automatic retry is safe. */
val RunUi.cleanlyDeferred: Boolean
    get() = outcome == RunPhase.Failed &&
        (error as? RunError.Failed)?.why == Why.Compressing &&
        answer.isBlank() &&
        output.isNullOrBlank() &&
        commentary.isBlank() &&
        log.isEmpty() &&
        prompts.isEmpty() &&
        !hadPrompt &&
        !observedWork &&
        !observedStop &&
        !historyIncomplete &&
        !unseen &&
        firstTextAtMs == null &&
        !stopping &&
        pendingSteer.isNullOrBlank() && added.none { it.state != app.talaria.history.AddedWords.State.Left } // one left from an earlier task wasn't added to this one

/**
 * #223: whether Hermes can't deliver [a] any more now that the task is over without it. After a failed one it still may, in the
 * next task; one it kept from an earlier task is only used up by a task that ran to its end.
 */
fun RunUi.addedIsOver(a: app.talaria.history.AddedWords): Boolean =
    restarted || (error as? RunError.Failed)?.why == Why.Restarted || (outcome == RunPhase.Done && !expired) || (outcome == RunPhase.Cancelled && a.state != app.talaria.history.AddedWords.State.Left)

/** What a chat's row says about its task. */
fun rowWords(s: RunUi, agentName: String): String = when {
    asksOwner(s) -> "${askWords(s)} · $agentName"
    waitsForOwner(s) -> if (s.phase == RunPhase.WaitingApproval) "Needed your approval when last seen" else "Had a question when last seen"
    else -> "Working · ${s.toolCount} ${if (s.toolCount == 1) "step" else "steps"}"
}

/** The state of a task that [asksOwner], first in its row and in its notices. */
fun askWords(s: RunUi): String = if (s.phase == RunPhase.WaitingApproval) "Needs your approval" else "Has a question"

/** A prompt is open as far as the app knows, also while the connection is lost: the agent waits for the owner, so it isn't "working" (DEC-12). */
fun waitsForOwner(s: RunUi): Boolean = s.prompts.isNotEmpty() && !s.stopping && (s.phase == RunPhase.WaitingApproval || s.phase == RunPhase.WaitingAnswer)

/** The same over a live connection: only that counts as waiting for the owner now. Reconnecting, it may be answered already. */
fun asksOwner(s: RunUi): Boolean = waitsForOwner(s) && s.conn != Conn.Reconnecting

/** The one task a chat's row speaks for: one that waits for the owner, else one that works. */
fun rowTask(tasks: List<RunUi>): RunUi? = tasks.firstOrNull { it.phase.active && asksOwner(it) } ?: tasks.lastOrNull { it.phase.active } ?: tasks.lastOrNull()

data class RunUi(
    val localId: String,
    val agentId: String,
    val sessionId: String?,
    val runId: String? = null,
    val userText: String,
    /** What was attached to it. */
    val files: List<app.talaria.attach.Attached> = emptyList(),
    val phase: RunPhase = RunPhase.Sending,
    val conn: Conn = Conn.Live,
    val lastSeq: Int = -1,
    /** The reply as the owner reads it: [streamed] without the model's citation markers (#185). */
    val answer: String = "",
    /** #185: the reply's words exactly as they came, markers and all (a marker can be split between two pieces), and cleaned so far. */
    val streamed: app.talaria.history.StreamedText = app.talaria.history.StreamedText(),
    val log: List<LogItem> = emptyList(),
    val prompts: List<Prompt> = emptyList(),
    /** #181: any approval or question arrived during this attempt (terminal clears [prompts]). */
    val hadPrompt: Boolean = false,
    /** #181: any positive sign of work (text, commentary, reasoning, tool start/complete, subagent, accepted steer, status tool/progress, usage, or terminal partial output) on this attempt. */
    val observedWork: Boolean = false,
    /** #181: `run.stopping` or `status == "stopping"` was observed on this attempt (terminal clears [stopping]). */
    val observedStop: Boolean = false,
    /** #181: SSE event history was truncated or lost before terminal, so zero work cannot be proven. */
    val historyIncomplete: Boolean = false,
    /** #181: how many clean compression deferrals already happened before the current attempt of this logical send. */
    val deferredAttempts: Int = 0,
    /** #181: confirmed last history row key before attempt 0 of this logical send ("" = empty/new session, null = unknown/fail-open). */
    val deferredBoundary: String? = null,
    val startedAtMs: Long = 0,
    val endedAtMs: Long? = null,
    /** #221: when the agent got its message; null if it isn't there, or nobody knows when it came. */
    val sentAtMs: Long? = null,
    /** #221: when it ended, by the agent's word ([MessageClock]); null if this phone only knows that it is over. */
    val repliedAtMs: Long? = null,
    /** #102: when the agent said it started (Hermes's runs stream may not say), and when the first words of the reply came. */
    val runStartedAtMs: Long? = null,
    val firstTextAtMs: Long? = null,
    /** Part of it wasn't seen as it happened (replayed after a restart, or followed by polling): its times can't be told (#102). */
    val unseen: Boolean = false,
    val usage: Usage? = null,
    val runtime: Runtime? = null,
    val requestedModel: String? = null,
    /** The provider asked for with [requestedModel] (null: the agent's own). */
    val requestedProvider: String? = null,
    val output: String? = null,
    val error: RunError? = null,
    val pendingSteer: String? = null,
    /** #223: what the owner added while it worked and Hermes accepted, in the order sent. */
    val added: List<app.talaria.history.AddedWords> = emptyList(),
    /** "Send after it finishes": sent as a new run when this one ends (§7.8). */
    val queued: String? = null,
    /** #108: "Only if successful": [queued] goes only after a clean finish, otherwise it is held for the owner. Kept after the hand-over. */
    val queuedIfOk: Boolean = false,
    /** For a new chat: the id the app gives it, chosen once so retries and restarts reuse it. */
    val plannedSessionId: String? = null,
    /** The stream and status expired before we saw how it ended: outcome unknown, history is the truth. */
    val expired: Boolean = false,
    /** Gave up reconnecting in the background; resumes when the app is opened. */
    val parked: Boolean = false,
    /** A failed send ("Not sent · Tap to retry"): nothing was admitted that we know of. */
    val sendFailed: Boolean = false,
    /** A failed send that may have reached the agent: never called "Not sent". */
    val maybe: Boolean = false,
    /** And it can't be tried again: the agent may no longer know its key, or it was sent to another address. */
    val tooOld: Boolean = false,
    /** Fetched transcript after the end, merged by the chat screen in one step (no jump). */
    val transcript: List<app.talaria.api.MessageDto>? = null,
    val stopping: Boolean = false,
    /** A Stop whose answer nobody waited for didn't go through, and is given up: the owner has to be told. */
    val stopUndone: Boolean = false,
    /** DEC-8: the agent restarted under it: it won't go on. Kept until the agent says how it ended, and after that. */
    val restarted: Boolean = false,
    val generation: Int? = null,
    val admissionId: String? = null,
    /** The last text that was moved to the log when a step began: it stays readable until something newer is there. */
    val commentary: String = "",
    /** Stream gave up (404 / truncated): status polling drives the run now. */
    val polling: Boolean = false,
    /** From the last status poll: the agent's own time of its last progress (`progress_at`), and the tool it named (null = between tools). */
    val progressAt: Double? = null,
    val statusTool: String? = null,
    /**
     * 1.10.0: when this phone last saw a sign of progress, by the phone's clock: an event, or a `progress_at` that moved.
     * The agent's time is only ever compared with itself, so a phone or agent clock that is off changes nothing.
     */
    val lastSignMs: Long? = null,
    /** The terminal event or status is in; the canonical transcript is being reloaded. */
    val outcome: RunPhase? = null,
    /** The finished run's history has been merged into the chat: drop this overlay. */
    val synced: Boolean = false,
    val idSeq: Int = 0,
) {
    /** The last status poll reported progress. */
    val statusProgress: Boolean get() = progressAt != null
    val toolCount: Int get() = log.count { it is LogItem.Tool }
    /** Stopped by a restart of its agent, and not cleared yet: nothing works on it. */
    val lost: Boolean get() = restarted && outcome == null
    /** Stopped by a restart, now or for good: nobody saw it finish (one the agent no longer knows of included). */
    val cutShort: Boolean get() = restarted && (outcome != RunPhase.Done || expired)
    /** DEC-4, DEC-8: see [finishedSteps]. */
    val finishedSteps: Int get() = finishedSteps(log)
    val failedCount: Int get() = log.count { it is LogItem.Tool && it.status == StepStatus.Fail }
    /** #223: an answer the agent had finished before it read what was added is not this one: the stream runs them together. */
    val finalText: String get() = added.filter { it.first != null && it.step == null }.distinctBy { it.row }
        .fold(answer) { text, a -> app.talaria.history.AddedRows.after(text, a.first!!) ?: text }.ifBlank { output.orEmpty() }
    /** What can be read without opening the log. Once there is something here there always is. */
    val readable: String get() = finalText.ifBlank { commentary }
    val currentStep: LogItem.Tool? get() = log.lastOrNull { it is LogItem.Tool && (it.status == StepStatus.Running || it.status == StepStatus.Waiting) } as LogItem.Tool?
    val approval: Prompt? get() = prompts.firstOrNull { it.kind == Prompt.Kind.Approval }
    val question: Prompt? get() = prompts.firstOrNull { it.kind == Prompt.Kind.Clarify }
}

/** The agent's own steps. Hermes tells of a helper twice, as the step that sends it and as its start; the history has only the step. */
fun ownSteps(log: List<LogItem>): List<LogItem.Tool> {
    val all = log.filterIsInstance<LogItem.Tool>()
    return if (all.any { it.tool == "delegate_task" && !it.helper }) all.filterNot { it.helper } else all
}

/** DEC-4, DEC-8: the steps that were done and aren't undone when the task stops: not one that failed, was still at work, was cut off, or whose end nobody knows. */
fun finishedSteps(log: List<LogItem>): Int = ownSteps(log).count { it.status == StepStatus.Ok && !it.noResult && !it.unsure }

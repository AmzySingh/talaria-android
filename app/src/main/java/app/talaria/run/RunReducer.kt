package app.talaria.run

import app.talaria.history.AddedRows
import app.talaria.history.AddedWords
import app.talaria.api.Prompt
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import app.talaria.api.steerText
import app.talaria.api.str
import app.talaria.history.ReplyMarkers
import app.talaria.history.StreamedText

/**
 * Pure state machine for one run: SSE events and status polls in, [RunUi] out.
 * No I/O here, so every transition is unit-tested.
 */
object RunReducer {

    /** [at]: when it happened, if it is read later ([now]). */
    fun apply(s: RunUi, seq: Int?, e: RunEvent, now: Long, at: Long = now): RunUi {
        if (seq != null && seq <= s.lastSeq) return s // already applied (defence in depth: replays start after Last-Event-ID)
        if (s.outcome != null && e !is RunEvent.Terminal) return s.withSeq(seq) // nothing after the end
        val next = when (e) {
            is RunEvent.Delta -> {
                // #185: kept whole, shown without markers (one still being written at the end is hidden until it closes).
                val words = (if (s.streamed.raw.isEmpty()) StreamedText().add(s.answer) else s.streamed).add(e.text)
                s.running().copy(
                streamed = words,
                answer = words.shown(),
                firstTextAtMs = s.firstTextAtMs ?: at.takeIf { e.text.isNotBlank() },
                observedWork = s.observedWork || e.text.isNotEmpty(),
            ) }
            is RunEvent.Interim -> {
                if (e.text.isBlank()) s
                else if (e.alreadyStreamed) {
                    // The streamed text so far was commentary, not the answer: move it into the log.
                    val text = s.answer.ifBlank { ReplyMarkers.clean(e.text) }
                    s.addLog { LogItem.Note(it, text.trim()) }.copy(answer = "", streamed = StreamedText(), commentary = text.trim(), observedWork = true)
                } else ReplyMarkers.clean(e.text).trim().let { text -> s.addLog { LogItem.Note(it, text) }.copy(commentary = text, observedWork = true) }
            }
            is RunEvent.Reasoning -> if (e.text.isBlank()) s else s.addLog { LogItem.Thought(it, e.text) }.copy(observedWork = true)
            is RunEvent.ToolStarted -> {
                // Text streamed before a tool call is commentary (authority mode sends no interim events).
                // #185: what came before the step is over, even if it was only a marker (nothing to read, but not to be continued).
                val base = (if (s.answer.isNotBlank()) s.addLog { LogItem.Note(it, s.answer.trim()) }.copy(answer = "", commentary = s.answer.trim(), observedWork = true) else s).copy(streamed = StreamedText())
                if (e.callId != null && base.log.any { it.id == e.callId }) base.running().copy(observedWork = true)
                else base.running().addLog(fixedId = e.callId) { gen ->
                    LogItem.Tool(id = e.callId ?: gen, tool = e.tool, label = e.preview.ifBlank { e.tool }, status = StepStatus.Running)
                }.copy(observedWork = true)
            }
            is RunEvent.ToolCompleted -> {
                val idx = s.log.indexOfLast { it is LogItem.Tool && (if (e.callId != null) it.id == e.callId else it.tool == e.tool && it.status != StepStatus.Ok && it.status != StepStatus.Fail) }
                if (idx < 0) s.copy(observedWork = true) // orphan completion still proves a tool ran
                // Hermes v1.0.0 doesn't say that a wait ran out. The step it held has ended badly with its own approval still open past
                // a limit that Hermes gave: that is what happened. Without a limit nothing is concluded: the history says it.
                else (s.prompts.firstOrNull { p -> e.error && p.kind == Prompt.Kind.Approval && p.id == (s.log[idx] as LogItem.Tool).asked && ranOut(p, at) }?.let { settlePrompt(s, it.kind, it.id, now, it.generation, at) } ?: s).let { on -> on.copy(log = on.log.toMutableList().also { list ->
                    val t = list[idx] as LogItem.Tool
                    val end = app.talaria.history.StepOutput.ended(t.tool, e.error, e.preview) // READ-8
                    list[idx] = t.copy(
                        status = if (end.failed) StepStatus.Fail else StepStatus.Ok, exit = end.exit, why = end.why, unsure = false,
                        durationS = e.durationS ?: t.durationS,
                        output = end.output.ifBlank { t.output },
                    ).neverRan()
                }, observedWork = true) }
            }
            is RunEvent.Subagent -> {
                if (e.started) s.running().addLog { LogItem.Tool(it, "delegate_task", e.preview.ifBlank { "helper" }, StepStatus.Running, helper = true, helperId = e.fields.str("subagent_id")) }.copy(observedWork = true)
                else {
                    // Several can work at once: by Hermes's own id for it. Without one, the last still at work.
                    val id = e.fields.str("subagent_id")
                    val his = s.log.indices.filter { i -> id != null && (s.log[i] as? LogItem.Tool)?.helperId == id }
                    val idx = his.lastOrNull { i -> (s.log[i] as LogItem.Tool).let { it.unsure || it.status == StepStatus.Running || it.status == StepStatus.Waiting } } ?: his.lastOrNull()
                        ?: s.log.indexOfLast { it is LogItem.Tool && it.helper && it.status == StepStatus.Running && (id == null || it.helperId == null) }
                    if (idx < 0) s.copy(observedWork = true) else s.copy(log = s.log.toMutableList().also { l ->
                        val t = l[idx] as LogItem.Tool
                        val failed = e.fields.str("status").let { it != null && it != "completed" } // Hermes: failed, error, timeout, interrupted
                        l[idx] = t.copy(status = if (failed) StepStatus.Fail else StepStatus.Ok, unsure = false, output = e.preview.ifBlank { t.output })
                    }, observedWork = true)
                }
            }
            is RunEvent.PromptRequest -> addPrompt(s, e.prompt)
            is RunEvent.PromptSettled -> settlePrompt(s, e.kind, e.promptId, now, e.generation, at).copy(hadPrompt = true, observedWork = true)
                .let { n -> if (e.denied && e.promptId != null) refused(n, e.promptId, "Denied.") else n }
            is RunEvent.Steered -> if (e.accepted) s.copy(observedWork = true) else s
            is RunEvent.Lifecycle -> if (e.name == "run.stopping") s.copy(stopping = true, observedStop = true)
                else s.running().let { if (e.name == "run.started" && it.runStartedAtMs == null) it.copy(runStartedAtMs = at) else it }
            is RunEvent.Terminal -> terminal(s, e.status, e.output, e.error, e.pendingSteer, at, e.exitReason, e.usage).copy(
                usage = e.usage ?: s.usage, runtime = e.runtime ?: s.runtime,
            )
            // What was read stays, in the log: the words after the gap don't continue it. A step still open may have ended in the
            // gap: if it hasn't, its end is still to come.
            is RunEvent.ReplayTruncated -> (if (s.answer.isBlank()) s else s.addLog { LogItem.Note(it, s.answer.trim()) }.copy(commentary = s.answer.trim())).let { n ->
                n.copy(answer = "", streamed = StreamedText(), historyIncomplete = true, unseen = true,
                    log = n.log.map { if (it is LogItem.Tool && it.status == StepStatus.Running) it.copy(status = StepStatus.Ok, unsure = true) else it })
            }
            is RunEvent.Ignored -> s
        }
        // Anything the agent did is a sign of progress; what the stream says about itself isn't.
        val sign = e !is RunEvent.Ignored && e !is RunEvent.ReplayTruncated
        return (if (sign) next.copy(lastSignMs = now) else next).withSeq(seq)
    }

    /** Pieces of the answer that came together, as [apply] would take them one by one, with the answer copied once. */
    fun applyText(s: RunUi, pieces: List<Pair<Int?, RunEvent.Delta>>, now: Long, at: Long = now): RunUi {
        var top = s.lastSeq; var seq: Int? = null; var took = false
        val words = StringBuilder()
        for ((q, d) in pieces) {
            if (q != null && q <= top) continue // already applied
            words.append(d.text); took = true
            if (q != null) { top = q; seq = q }
        }
        return if (took) apply(s, seq, RunEvent.Delta(words.toString()), now, at) else s
    }

    /** Apply a `GET /v1/runs/{id}` snapshot (after reconnect, restart, truncation or 404). */
    fun applyStatus(s: RunUi, st: RunStatus, now: Long): RunUi {
        if (s.outcome != null) return s
        val statusTool = st.tool?.takeIf { it.isNotBlank() }
        val statusHasWork = statusTool != null || st.progress_at != null || hasUsageWork(st.usage)
        var n = s.copy(
            generation = st.execution_generation ?: s.generation,
            admissionId = st.admission_id ?: s.admissionId,
            sessionId = s.sessionId ?: st.session_id,
            usage = st.usage?.takeIf { it.tokens != null } ?: s.usage,
            runtime = st.runtime ?: s.runtime,
            progressAt = st.progress_at,
            // Only a mark that moved is news: the same `progress_at` read again says nothing new happened. A change in the tool the
            // poll names (another one, or none any more) is news too (the live line shows it), with or without `progress_at`.
            lastSignMs = if ((st.progress_at != null && st.progress_at != s.progressAt) || statusTool != s.statusTool) now else s.lastSignMs,
            statusTool = statusTool,
            observedWork = s.observedWork || statusHasWork,
        )
        when (val status = st.status) {
            "completed", "failed", "cancelled", "interrupted" -> {
                // Seen by polling, so the stream may have missed text: the status output wins.
                // #221: when it ended, not when this was read. A run a restart cut off is only marked when the agent is back: that is no end.
                val ended = st.updated_at?.takeIf { status != "interrupted" }?.let { (it * 1000).toLong() }
                return terminal(n, status, st.output, st.error, st.pending_steer.steerText(), now, st.turn_exit_reason, st.usage, failedAtMs = ended?.coerceAtMost(now)?.coerceAtLeast(s.startedAtMs)).copy(repliedAtMs = ended).let {
                    if (!st.output.isNullOrBlank() && (it.outcome == RunPhase.Done || it.error is RunError.Unfinished)) it.copy(answer = "", streamed = StreamedText()) else it
                }
            }
            "unknown" -> return n.copy(phase = RunPhase.Unknown, restarted = true, prompts = emptyList(), historyIncomplete = true)
            "stopping" -> n = n.copy(stopping = true, observedStop = true)
        }
        if (n.phase != RunPhase.Unknown) n = n.copy(restarted = false)
        // The snapshot's pending_controls is the truth: settle anything it no longer lists.
        val snapshot = st.pending_controls.mapNotNull { Prompt.parse(it, now = now) }
        for (p in n.prompts.filter { old -> snapshot.none { it.id == old.id } }) n = settlePrompt(n, p.kind, p.id, now, at = null)
        for (p in snapshot) n = addPrompt(n, p)
        if (n.prompts.isEmpty() && n.phase != RunPhase.Unknown) n = n.running()
        if (st.status == "waiting_for_approval" && n.approval == null) n = n.copy(phase = RunPhase.WaitingApproval, hadPrompt = true, observedWork = true)
        return n
    }

    /**
     * The status read after part of the stream was lost, while the stream goes on: only its questions count. [known] were open
     * before the gap, and are over if it doesn't list them. Anything else in it may be older than what the stream said since.
     */
    fun afterTheGap(s: RunUi, st: RunStatus, known: List<Prompt>, now: Long): RunUi {
        if (s.outcome != null) return s
        val listed = st.pending_controls.mapNotNull { Prompt.parse(it, now = now) }
        val over = known.filter { p -> listed.none { it.id == p.id } }
        // The step that waited for it has gone on, and may have ended, in the gap.
        var n = if (over.none { it.kind == Prompt.Kind.Approval } || listed.any { it.kind == Prompt.Kind.Approval }) s
            else s.copy(log = s.log.map { if (it is LogItem.Tool && it.status == StepStatus.Waiting) it.copy(status = StepStatus.Ok) else it })
        for (p in over) n = settlePrompt(n, p.kind, p.id, now, p.generation, at = null)
        for (p in listed) n = addPrompt(n, p)
        return n
    }

    /**
     * #108: Hermes ends a turn that stopped early but where nothing went wrong (its budget ran out) as `failed` with no `error`,
     * and says why in `turn_exit_reason` (api_server_runs.py `terminal_run_status`). Only these reasons: other turns end the same
     * way after something did go wrong (`partial`, with Hermes's message in `output`: compression deferred, a tool call it
     * couldn't read), and those get the error card with that message.
     */
    fun unfinished(status: String, error: String?, exitReason: String?) = status == "failed" && error.isNullOrBlank() &&
        exitReason != null && (exitReason.startsWith("max_iterations_reached") || exitReason in BUDGET_REASONS)
    private val BUDGET_REASONS = setOf("budget_exhausted", "review_input_budget_exhausted", "guardrail_halt")

    private fun hasUsageWork(u: app.talaria.api.Usage?): Boolean =
        u != null && ((u.tokens ?: 0L) > 0L || (u.input_tokens ?: 0L) > 0L || (u.output_tokens ?: 0L) > 0L)

    /** [failedAtMs]: when it ended, for a limit said as "retry after …"; null: nobody knows, so neither when that is over. */
    fun terminal(s: RunUi, status: String, output: String?, error: String?, pendingSteer: String?, now: Long, exitReason: String? = null, usage: app.talaria.api.Usage? = null, failedAtMs: Long? = s.endedAtMs ?: now): RunUi {
        val unfinished = unfinished(status, error, exitReason)
        // A failure without an error is said in its output: Hermes's own text about it, shown as such.
        val said = error ?: output?.takeIf { status == "failed" && !unfinished && it.isNotBlank() }
        // #181: separate partial output alongside an explicit failure error proves work happened even though failed output is not displayed.
        val terminalPartialOutput = status == "failed" && !unfinished && !error.isNullOrBlank() && !output.isNullOrBlank() && output.trim() != error.trim()
        val outcome = when (status) {
            "completed" -> RunPhase.Done
            "cancelled" -> RunPhase.Cancelled
            else -> RunPhase.Failed // failed, interrupted
        }
        val closedLog = s.log.map { item ->
            if (item is LogItem.Tool && (item.status == StepStatus.Running || item.status == StepStatus.Waiting)) {
                if (outcome == RunPhase.Done) item.copy(status = StepStatus.Ok)
                else item.copy(status = StepStatus.Fail, noResult = s.restarted, output = item.output.ifBlank { if (outcome == RunPhase.Cancelled && !s.restarted) "Stopped by you." else "" })
            } else item
        }
        return s.copy(
            phase = RunPhase.Finishing, outcome = outcome, log = closedLog, prompts = emptyList(),
            // A failed or stopped task's output is Hermes's own text about it (it can hold server paths), or what was streamed anyway.
            // An unfinished one's is its reply so far (budget: a summary Hermes asked the model for).
            output = output?.takeIf { it.isNotBlank() && (outcome == RunPhase.Done || unfinished) }?.let { ReplyMarkers.clean(it) } ?: s.output,
            // #185: the reply is whole now: an unclosed marker at its end is no longer one being written.
            // With a part of the stream lost, only the output is known to be whole.
            answer = if (s.historyIncomplete && !output.isNullOrBlank() && (outcome == RunPhase.Done || unfinished)) "" else if (s.streamed.raw.isEmpty()) s.answer else s.streamed.shown(streaming = false),
            // A finish that isn't a failure leaves no word of the connection's troubles before it (a clean end is clean).
            error = if (unfinished) RunError.Unfinished(exitReason!!)
                else if (s.restarted && status == "interrupted") null // DEC-8: its card has said so already
                else if (outcome == RunPhase.Failed) failure(said, status, failedAtMs, s.requestedProvider)
                else s.error.takeUnless { it == RunError.Unreachable || it == RunError.KeyRejected || it == RunError.KeyUnreadable || it is RunError.Restarting || it is RunError.Compressing },
            pendingSteer = pendingSteer ?: s.pendingSteer,
            observedWork = s.observedWork || terminalPartialOutput || hasUsageWork(usage),
            observedStop = s.observedStop || s.stopping,
            endedAtMs = s.endedAtMs ?: now, stopping = false, polling = false, unseen = s.unseen || s.polling, conn = Conn.Live,
        )
    }

    /** Why a run failed, in kinds the owner can act on; the text itself is untrusted and only shown when nothing better is known. */
    fun failure(error: String?, status: String, at: Long? = System.currentTimeMillis(), asked: String? = null): RunError = when {
        status == "interrupted" -> RunError.Failed(null, Why.Restarted)
        else -> RunError.Failed(
            error, Failure.why(error),
            untilMs = Failure.retryAfterS(error)?.let { at?.plus(it * 1000) },
            otherModel = Failure.route(error)?.let { asked != null && asked.isNotBlank() && asked != it } == true,
        )
    }

    /** The stream and status both expired (≈1 h after the end): the transcript is all that is left. */
    fun expired(s: RunUi, now: Long): RunUi =
        if (s.outcome != null) s else terminal(if (!s.restarted) s else s.copy(log = s.log.map { if (it is LogItem.Tool && (it.status == StepStatus.Running || it.status == StepStatus.Waiting)) it.copy(status = StepStatus.Fail, noResult = true) else it }), "completed", null, null, null, now).copy(expired = true)

    /** #181: the agent deferred it before anything was done for it: as if it hadn't been sent yet, but for [wait], to go again after a while. */
    fun deferred(s: RunUi, wait: RunError.Compressing): RunUi = s.copy(
        phase = RunPhase.Sending, outcome = null, runId = null, lastSeq = -1,
        endedAtMs = null, repliedAtMs = null, runStartedAtMs = null, firstTextAtMs = null,
        polling = false, progressAt = null, statusTool = null, lastSignMs = null,
        hadPrompt = false, observedWork = false, observedStop = false, historyIncomplete = false,
        conn = Conn.Live, error = wait,
    )

    /** A Stop that never went through: said in the log, and the button is there again. */
    fun stopUndone(s: RunUi): RunUi = s.addLog { LogItem.You(it, "Stop didn't go through. Tap Stop to try again.") }.copy(stopping = false, stopUndone = true)

    fun addYou(s: RunUi, text: String): RunUi = s.addLog { LogItem.You(it, text) }.copy(observedWork = true)

    /** #223: Hermes has taken [a] for the task: accepted, not read. */
    fun added(s: RunUi, a: AddedWords): RunUi = if (s.added.any { it.id == a.id }) s else s.copy(added = s.added + a, observedWork = true)

    /** #223: the chat's [rows] may show that the agent has read what was added, and where in its reply. */
    fun settled(s: RunUi, rows: List<app.talaria.api.MessageDto>, over: Boolean = false, questions: Set<String> = emptySet()): RunUi {
        val now = AddedRows.settle(s.added, rows, over, questions + s.userText.trim())
        if (now == s.added) return s
        val placed = now.map { a ->
            if (a.row == null || a.pin != null || s.log.any { it.id == a.step }) a
            // The step after it isn't in the log (not streamed, or by another id): before what runs now.
            else a.copy(pin = s.log.dropLastWhile { a.step != null && (it is LogItem.Note || it is LogItem.Thought || (it is LogItem.Tool && it.status == StepStatus.Running)) }.lastOrNull()?.id.orEmpty())
        }
        return s.copy(added = placed)
    }

    /** [generation]: only that one. A later prompt with the same id is another question. */
    fun removePrompt(s: RunUi, promptId: String, now: Long, generation: Int? = null): RunUi =
        without(s, now) { it.id == promptId && (generation == null || it.generation == null || it.generation == generation) }
    /** Only this exact one: another command or file change under its id is another question too, and stays. */
    fun removePrompt(s: RunUi, p: Prompt, now: Long): RunUi =
        without(s, now) { it.id == p.id && (p.generation == null || it.generation == null || it.generation == p.generation) && it.kind == p.kind && it.command == p.command && it.change == p.change }

    private fun without(s: RunUi, now: Long, gone: (Prompt) -> Boolean): RunUi {
        val left = s.prompts.filterNot(gone)
        // Working again from now: the wait for the owner isn't a quiet spell of the task's (1.10.0, "Last update").
        return s.copy(prompts = left).let { if (left.isEmpty()) it.running().unwaitTools().copy(lastSignMs = now) else it.phaseForPrompts() }
    }

    private fun addPrompt(s: RunUi, p: Prompt): RunUi {
        p.change?.run { hidden } // a long one takes a moment to look through: here, and not when it is drawn
        val old = s.prompts.indexOfFirst { it.id == p.id }
        if (old >= 0) {
            val was = s.prompts[old]
            // Same id from a later execution: the earlier one is dead, and answering it would be refused. Another kind or
            // command under the same id (#115) is another prompt too: it takes the place, with only its own explanation. So is another file change.
            if (was.generation != p.generation || was.kind != p.kind || was.command != p.command || (was.change != null && p.change != null && was.change != p.change)) return s.copy(prompts = s.prompts.toMutableList().also { it[old] = p })
            // A replay can supply the original timestamp after an untimed snapshot. Later snapshots
            // keep it, and never take away the first explanation we have seen. What it is flagged for and what can be answered are
            // as they were said last (#192): a choice no longer offered loses its button. A listing without the reason keeps it.
            val timed = if (p.kind == Prompt.Kind.Approval) {
                val needsStart = !was.serverTimed && p.serverTimed
                was.copy(
                    receivedAtMs = if (needsStart) p.receivedAtMs else was.receivedAtMs,
                    serverTimed = was.serverTimed || p.serverTimed,
                    timeoutS = was.timeoutS ?: p.timeoutS,
                    observedElapsedMs = was.observedElapsedMs ?: p.observedElapsedMs,
                    description = p.description.ifBlank { was.description }, choices = p.choices,
                    // The same command told with its change now, or without: as it was said last, and another look. What is known of its time stays.
                    change = if (p.change == was.change) was.change else p.change,
                )
            } else was
            val merged = timed.copy(explanation = was.explanation ?: p.explanation)
            return if (merged == was) s else s.copy(prompts = s.prompts.toMutableList().also { it[old] = merged })
        }
        val log = s.log.toMutableList()
        if (p.kind == Prompt.Kind.Approval) {
            val idx = log.indexOfLast { it is LogItem.Tool && it.status == StepStatus.Running }
            if (idx >= 0) log[idx] = (log[idx] as LogItem.Tool).let { it.copy(status = StepStatus.Waiting, asked = p.id.takeIf { _ -> asks(p, it) }) }
        }
        return s.copy(prompts = s.prompts + p, log = log, hadPrompt = true, observedWork = true).phaseForPrompts()
    }

    /** [at]: when it was settled; null if only a status says that it is: then nobody knows whether in time. */
    private fun settlePrompt(s: RunUi, kind: Prompt.Kind, promptId: String?, now: Long, generation: Int? = null, at: Long? = now): RunUi {
        val p = s.prompts.firstOrNull { (if (promptId != null) it.id == promptId else it.kind == kind) && (generation == null || it.generation == null || it.generation == generation) } ?: return s
        var n = removePrompt(s, p.id, now, generation)
        if (at != null && ranOut(p, at)) {
            n = n.addLog { LogItem.You(it, if (p.kind == Prompt.Kind.Approval) MISSED else app.talaria.history.MissedQuestions.WORDS) }
            if (p.kind == Prompt.Kind.Approval) n = refused(n, p.id, MISSED)
        }
        return n
    }

    /** Its wait was over [at] then, by the limit Hermes gave. */
    private fun ranOut(p: Prompt, at: Long): Boolean {
        val limit = p.timeoutS ?: return false
        return p.serverTimed && p.receivedAtMs > 0 && at - p.receivedAtMs >= (limit * 1000).toLong() - 1500
    }
    private const val MISSED = app.talaria.history.MissedApprovals.WORDS

    // READ-8: a command that was refused never ran. Hermes's stream ends its step with the same "something was wrong" as any exit
    // code but 0, so only an answer that is known tells them apart: the owner's here, or Hermes's own word for it.

    /** The approval [promptId] was answered no; [why]: what the log says about that. Its step may have ended already. */
    fun refused(s: RunUi, promptId: String, why: String): RunUi {
        val i = s.log.indexOfLast { it is LogItem.Tool && it.asked == promptId }
        return if (i < 0) s else s.copy(log = s.log.toMutableList().also { it[i] = (it[i] as LogItem.Tool).copy(refused = why).neverRan() })
    }

    /** A yes to [promptId] was taken after all, in the last moment of its wait: nothing timed out, and how its step ended is as unknown as any. */
    fun allowed(s: RunUi, promptId: String): RunUi {
        val i = s.log.indexOfLast { it is LogItem.Tool && it.asked == promptId && it.refused == MISSED }
        if (i < 0) return s
        val said = s.log.indexOfLast { it is LogItem.You && it.text == MISSED }
        return s.copy(log = s.log.mapIndexedNotNull { n, it ->
            if (n == said) null else if (n != i) it
            else (it as LogItem.Tool).let { t -> if (t.status == StepStatus.Fail && t.why == MISSED) t.copy(status = StepStatus.Ok, exit = app.talaria.history.StepOutput.EXIT_UNKNOWN, why = "", refused = null) else t.copy(refused = null) }
        })
    }

    private fun LogItem.Tool.neverRan() = if (refused != null && exit == app.talaria.history.StepOutput.EXIT_UNKNOWN) copy(status = StepStatus.Fail, exit = null, why = refused) else this

    /** Whether [p] is about the command of [t] (a helper's can be asked about meanwhile): the first word of the one is in the other. */
    private fun asks(p: Prompt, t: LogItem.Tool) = t.label.substringBefore(' ') in p.command

    private fun RunUi.phaseForPrompts(): RunUi = when {
        phase == RunPhase.Unknown || outcome != null -> this
        prompts.any { it.kind == Prompt.Kind.Approval } -> copy(phase = RunPhase.WaitingApproval)
        prompts.any { it.kind == Prompt.Kind.Clarify } -> copy(phase = RunPhase.WaitingAnswer)
        else -> running()
    }

    private fun RunUi.unwaitTools(): RunUi = copy(log = log.map {
        if (it is LogItem.Tool && it.status == StepStatus.Waiting) it.copy(status = StepStatus.Running) else it
    })

    private fun RunUi.running(): RunUi =
        if (phase == RunPhase.Sending || ((phase == RunPhase.WaitingApproval || phase == RunPhase.WaitingAnswer) && prompts.isEmpty()))
            copy(phase = RunPhase.Running) else this

    private fun RunUi.withSeq(seq: Int?): RunUi = if (seq != null && seq > lastSeq) copy(lastSeq = seq) else this

    private inline fun RunUi.addLog(fixedId: String? = null, make: (String) -> LogItem): RunUi {
        val n = idSeq + 1
        val item = make(fixedId ?: "g$n")
        return copy(log = log + item, idSeq = n)
    }
}

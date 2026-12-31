package app.talaria.run

import app.talaria.api.Prompt
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class RunReducerTest {
    private val base = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 0)
    private fun RunUi.ev(json: String, now: Long = 1000): RunUi { val (seq, e) = RunEvent.parse(json, now); return RunReducer.apply(this, seq, e, now) }

    @Test fun deltasAppendAndTrackSeqAndWhatWasSeenAlreadyOrComesAfterTheEndIsIgnored() {
        val s = base.ev("""{"event":"message.delta","delta":"Hel","seq":0}""").ev("""{"event":"message.delta","delta":"lo","seq":1}""")
        assertEquals("Hello", s.answer)
        assertEquals(1, s.lastSeq)
        val four = base.ev("""{"event":"message.delta","delta":"a","seq":4}""")
        assertEquals("a", four.ev("""{"event":"message.delta","delta":"a","seq":4}""").ev("""{"event":"message.delta","delta":"a","seq":3}""").answer)
        val tool = """{"event":"tool.started","tool":"terminal","preview":"ls","tool_call_id":"a","seq":0}"""
        assertEquals(1, base.ev(tool).ev(tool).toolCount)
        val done = base.ev("""{"event":"run.completed","output":"x","seq":0}""")
        assertEquals("", done.ev("""{"event":"message.delta","delta":"late","seq":1}""").answer)
    }

    private fun RunUi.helpers() = log.filterIsInstance<LogItem.Tool>().map { Triple(it.label, it.status, it.output) }

    /** Hermes's own words for a helper that didn't make it: only "completed", or no word at all, is a good end. */
    @Test fun aHelperThatTimedOutOrCrashedIsntDone() {
        val at = base.ev("""{"event":"subagent.start","preview":"count","seq":0}""")
        fun end(status: String) = at.ev("""{"event":"subagent.complete","preview":"x"$status,"seq":1}""").helpers().single().second
        for (bad in listOf("failed", "error", "timeout", "interrupted")) assertEquals(bad, StepStatus.Fail, end(""","status":"$bad""""))
        assertEquals(StepStatus.Ok, end(""","status":"completed"""")); assertEquals("an older Hermes doesn't say", StepStatus.Ok, end("")); assertEquals(StepStatus.Ok, end(""","status":null"""))
    }

    /** Several at once: each end goes to its own helper, whichever ends first. */
    @Test fun eachHelpersEndIsItsOwn() {
        fun start(id: String, seq: Int) = """{"event":"subagent.start","preview":"task $id","subagent_id":"$id","seq":$seq}"""
        fun end(id: String, status: String, seq: Int) = """{"event":"subagent.complete","preview":"end of $id","subagent_id":"$id","status":"$status","seq":$seq}"""
        val two = base.ev(start("s1", 0)).ev(start("s2", 1)).ev(end("s1", "failed", 2))
        assertEquals(listOf(Triple("task s1", StepStatus.Fail, "end of s1"), Triple("task s2", StepStatus.Running, "")), two.helpers())
        assertEquals("one whose start was missed ends no other", two.helpers(), two.ev(end("s9", "completed", 3)).helpers())
        // Sent on with more to do, it keeps its id: a row of its own, and its end goes there.
        val again = two.ev(end("s2", "completed", 3)).ev(start("s1", 4)).ev(end("s1", "completed", 5))
        assertEquals(listOf(StepStatus.Fail, StepStatus.Ok, StepStatus.Ok), again.helpers().map { it.second })
        assertEquals("each row has its own key", 3, again.log.map { it.id }.toSet().size)
        // Both rows of one id at work: the second end goes to the one still open.
        val both = base.ev(start("s1", 0)).ev(start("s1", 1)).ev(end("s1", "completed", 2)).ev(end("s1", "failed", 3))
        assertEquals(listOf(StepStatus.Fail, StepStatus.Ok), both.helpers().map { it.second })
    }

    /** #113: each native progress note takes the place of the last under the pill, and every one stays in the log. */
    @Test fun progressNotesUpdateInPlaceAndAllStayInTheLog() {
        val s = base
            .ev("""{"event":"message.interim","text":"Checked the containers.","seq":0}""")
            .ev("""{"event":"tool.started","tool":"terminal","preview":"apt update","tool_call_id":"a","seq":1}""")
            .ev("""{"event":"message.interim","text":"  Updated the apt cache; next the upgrade.  ","seq":2}""")
        assertEquals("Updated the apt cache; next the upgrade.", s.commentary)
        assertEquals(listOf("Checked the containers.", "Updated the apt cache; next the upgrade."), s.log.filterIsInstance<LogItem.Note>().map { it.text })
        assertEquals("", s.answer)
    }

    /** #108: Hermes's unfinished end (no error, one of its budget reasons) keeps why, and its output is the reply so far. */
    @Test fun anUnfinishedEndKeepsItsReasonAndItsReply() {
        val budget = base.ev("""{"event":"run.failed","completed":false,"partial":false,"interrupted":false,"turn_exit_reason":"max_iterations_reached(90/90)","output":"Checked 3 of 5 disks.","seq":0}""")
        assertEquals(RunPhase.Failed, budget.outcome)
        assertEquals(RunError.Unfinished("max_iterations_reached(90/90)"), budget.error)
        assertEquals("Checked 3 of 5 disks.", budget.finalText)
        assertEquals(RunError.Unfinished("guardrail_halt"), base.ev("""{"event":"run.failed","completed":false,"partial":false,"interrupted":false,"turn_exit_reason":"guardrail_halt","seq":0}""").error)
        // A reason that isn't a budget: something went wrong.
        assertTrue(base.ev("""{"event":"run.failed","completed":false,"partial":false,"interrupted":false,"turn_exit_reason":"repeated_outer_errors(3)","seq":0}""").error is RunError.Failed)
        // With an error, it went wrong: the error card says what, and the output is never a reply.
        val broke = base.ev("""{"event":"run.failed","completed":false,"partial":true,"interrupted":false,"turn_exit_reason":"repeated_outer_errors(x)","error":"Response remained truncated after 4 continuation attempts","output":"/srv/secret","seq":0}""")
        assertTrue(broke.error is RunError.Failed); assertEquals("", broke.finalText)
        // A plain failure, as before.
        assertTrue(base.ev("""{"event":"run.failed","completed":false,"partial":false,"interrupted":false,"seq":0}""").error is RunError.Failed)
        // Seen by polling it is the same.
        val polled = RunReducer.applyStatus(base.copy(answer = "Checked 3"), RunStatus(status = "failed", output = "Checked 3 of 5 disks.", turn_exit_reason = "budget_exhausted"), 1000)
        assertEquals(RunError.Unfinished("budget_exhausted"), polled.error)
        assertEquals("the status output wins, as a reply", "Checked 3 of 5 disks.", polled.finalText)
        assertEquals(RunError.Failed("boom", Why.Unknown), RunReducer.applyStatus(base, RunStatus(status = "failed", output = "boom"), 1000).error)
    }

    /** #192, DEC-8: a restart was said once, by its own card: the end that follows brings no second one, and nobody "stopped" it. An end without that says it as before. */
    @Test fun aRestartIsSaidOnce() {
        val working = base.ev("""{"event":"tool.started","tool":"terminal","preview":"mv a b","tool_call_id":"a","seq":1}""")
        val lost = RunReducer.applyStatus(working, RunStatus(status = "unknown"), 1000); assertEquals(RunPhase.Unknown, lost.phase)
        for (end in listOf("interrupted", "cancelled")) RunReducer.applyStatus(lost, RunStatus(status = end), 2000).let { s ->
            assertTrue(end, s.outcome != null && s.outcome != RunPhase.Done); assertEquals(end, null, s.error); assertFalse(end, s.log.any { it is LogItem.Tool && "Stopped by you" in it.output })
        }
        assertTrue("never seen as lost", RunReducer.applyStatus(working, RunStatus(status = "interrupted"), 2000).error != null)
    }

    /**
     * Review round 1: Hermes ends a deferred compression (conversation_loop.py `_compression_deferred_result`) or a tool call it
     * couldn't read as `failed` + `partial`, no `error`, no reason, its own message in `output`. That isn't Unfinished: the
     * error card says it, from the stream as from polling, and it is never a reply.
     */
    @Test fun aPartialEndWithoutABudgetReasonIsAFailureInHermessWords() {
        val said = "Context compression is already running for this session. Please retry in a moment — your next message will be processed once the concurrent compression finishes."
        val streamed = base.copy(answer = "Half a th").ev("""{"event":"run.failed","completed":false,"partial":true,"interrupted":false,"output":${kotlinx.serialization.json.JsonPrimitive(said)},"seq":0}""")
        val polled = RunReducer.applyStatus(base.copy(answer = "Half a th"), RunStatus(status = "failed", output = said), 1000)
        for (s in listOf(streamed, polled)) {
            val e = s.error as RunError.Failed
            assertEquals(said, e.reason)
            assertEquals(Why.Compressing, e.why)
            assertFalse("partial answer arrived, so not cleanly deferred", s.cleanlyDeferred)
            assertTrue(s.finalText, said !in s.finalText)
        }
    }

    /** #181: cleanlyDeferred is true only when concurrent compression failed with zero work, notes, tools, prompts, or steer. */
    @Test fun cleanlyDeferredRequiresZeroWorkAndNothingObservedOfWorkStopOrIncompleteHistory() {
        val said = "Context compression is already running for this session. Please retry in a moment — your next message will be processed once the concurrent compression finishes."
        val ev = """{"event":"run.failed","completed":false,"partial":true,"interrupted":false,"output":${kotlinx.serialization.json.JsonPrimitive(said)},"seq":9}"""
        val clean = base.ev(ev)
        assertEquals(Why.Compressing, (clean.error as RunError.Failed).why)
        assertTrue(clean.cleanlyDeferred)

        // Any work on the run disqualifies automatic retry.
        assertFalse(base.ev("""{"event":"message.delta","delta":"Hi","seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"tool.started","tool":"terminal","preview":"ls","tool_call_id":"c1","seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"message.interim","text":"Looking…","already_streamed":false,"seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"reasoning.available","text":"Thinking","seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"clarify.request","kind":"clarify","prompt_id":"q1","execution_generation":1,"question":"Which?","choices":["A"],"seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"run.failed","completed":false,"partial":true,"interrupted":false,"output":${kotlinx.serialization.json.JsonPrimitive(said)},"pending_steer":"extra","seq":9}""").cleanlyDeferred)
        assertFalse(base.ev("""{"event":"run.failed","completed":false,"partial":false,"interrupted":false,"error":"context compression failed","seq":9}""").cleanlyDeferred)
        // #181 B2: positive evidence of work, accepted steer, observed stop, truncated history, or separate partial output blocks it too.
        // Accepted steer (RunEvent.Steered)
        assertFalse(base.ev("""{"event":"run.steered","accepted":true,"seq":0}""").ev(ev).cleanlyDeferred)

        // Status poll naming a tool or progress_at, followed by a terminal status that clears the tool
        val polledTool = RunReducer.applyStatus(base, RunStatus(status = "running", tool = "terminal"), 1000)
        assertFalse(RunReducer.applyStatus(polledTool, RunStatus(status = "failed", output = said), 2000).cleanlyDeferred)
        val polledProgress = RunReducer.applyStatus(base, RunStatus(status = "running", progress_at = 123.4), 1000)
        assertFalse(RunReducer.applyStatus(polledProgress, RunStatus(status = "failed", output = said), 2000).cleanlyDeferred)

        // Orphan tool.completed / tool.failed / subagent.complete (missed start)
        assertFalse(base.ev("""{"event":"tool.completed","tool":"terminal","tool_call_id":"orphan_1","error":false,"seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"tool.failed","tool":"terminal","tool_call_id":"orphan_2","seq":0}""").ev(ev).cleanlyDeferred)
        assertFalse(base.ev("""{"event":"subagent.complete","preview":"done","seq":0}""").ev(ev).cleanlyDeferred)

        // Observed stop (run.stopping or status=stopping) even though terminal() clears stopping = false
        val stoppedEv = base.ev("""{"event":"run.stopping","seq":0}""").ev(ev)
        assertFalse(stoppedEv.stopping)
        assertTrue(stoppedEv.observedStop)
        assertFalse(stoppedEv.cleanlyDeferred)
        val stoppedPoll = RunReducer.applyStatus(base, RunStatus(status = "stopping"), 1000)
        assertFalse(RunReducer.applyStatus(stoppedPoll, RunStatus(status = "failed", output = said), 2000).cleanlyDeferred)

        // Truncated replay followed by polled compression failure
        val truncated = base.ev("""{"event":"replay.truncated","oldest_retained_seq":40,"requested_seq":0}""")
        assertFalse(RunReducer.applyStatus(truncated, RunStatus(status = "failed", output = said), 2000).cleanlyDeferred)

        // Terminal event & status snapshot with separate partial output plus compression error
        val separateEv = base.ev("""{"event":"run.failed","completed":false,"partial":true,"interrupted":false,"output":"Checked 2 of 5 servers.","error":${kotlinx.serialization.json.JsonPrimitive(said)},"seq":9}""")
        assertEquals(Why.Compressing, (separateEv.error as RunError.Failed).why)
        assertEquals("", separateEv.finalText)
        assertFalse(separateEv.cleanlyDeferred)
        val separatePoll = RunReducer.applyStatus(base, RunStatus(status = "failed", output = "Checked 2 of 5 servers.", error = said), 2000)
        assertEquals(Why.Compressing, (separatePoll.error as RunError.Failed).why)
        assertFalse(separatePoll.cleanlyDeferred)

        // Non-zero token usage reported on terminal
        assertFalse(base.ev("""{"event":"run.failed","completed":false,"partial":true,"interrupted":false,"output":${kotlinx.serialization.json.JsonPrimitive(said)},"usage":{"input_tokens":100,"output_tokens":20,"total_tokens":120},"seq":9}""").cleanlyDeferred)
    }

    /** Review round 1: "unreachable" a moment before a clean end is old news: the end is clean (and a follow-up "only if successful" goes). */
    @Test fun aCleanEndLeavesNoConnectionTroubleBehind() {
        for (e in listOf(RunError.Unreachable, RunError.KeyRejected, RunError.Restarting(5L))) {
            assertTrue(base.copy(error = e).ev("""{"event":"run.completed","output":"Done.","seq":0}""").clean)
            assertTrue(RunReducer.applyStatus(base.copy(error = e), RunStatus(status = "completed", output = "Done."), 1000).clean)
        }
        assertFalse("nobody knows how an expired one ended", RunReducer.expired(base, 1000).clean)
        assertEquals("a real failure stays one", RunError.NotSent, base.copy(error = RunError.NotSent).ev("""{"event":"run.cancelled","seq":0}""").error)
    }

    /** #115: an approval's explanation comes by stream or by poll; a poll or a replay without it never takes it away. */
    @Test fun anExplanationIsKeptAcrossPollsAndAPollCanBringIt() {
        val explained = app.talaria.fake.FakeHermes.explanation()
        val e = app.talaria.api.Explanation.parse(explained)!!
        fun control(withIt: Boolean) = buildJsonObject {
            put("kind", "approval"); put("prompt_id", "p"); put("execution_generation", 1); put("command", "apt upgrade")
            if (withIt) put("explanation", explained)
        }
        fun poll(s: RunUi, withIt: Boolean) = RunReducer.applyStatus(s, RunStatus(status = "waiting_for_approval", execution_generation = 1, pending_controls = listOf(control(withIt))), 2000)
        val asked = base.ev("""{"event":"approval.request","prompt_id":"p","execution_generation":1,"command":"apt upgrade","timestamp":0.5,"explanation":$explained,"seq":0}""")
        assertEquals(e, asked.approval!!.explanation)
        assertEquals("a poll without it keeps it", e, poll(asked, false).approval!!.explanation)
        // Asked by stream without one (the helper was slow): a later poll brings it, and the stream's timing stays.
        val plain = base.ev("""{"event":"approval.request","prompt_id":"p","execution_generation":1,"command":"apt upgrade","timestamp":0.5,"seq":0}""")
        assertNull(plain.approval!!.explanation)
        val brought = poll(plain, true).approval!!
        assertEquals(e, brought.explanation); assertTrue(brought.serverTimed); assertEquals(500L, brought.receivedAtMs)
        // A replayed request without it (a reconnect) keeps it too.
        assertEquals(e, RunReducer.apply(poll(plain, true), null, RunEvent.PromptRequest(plain.approval!!), 3000).approval!!.explanation)
        // Seen only by a poll (after a restart): it is there.
        assertEquals(e, poll(base, true).approval!!.explanation)
        // Without it anywhere (a stock Hermes): as before.
        assertEquals(plain.prompts, RunReducer.apply(plain, null, RunEvent.PromptRequest(plain.approval!!), 3000).prompts)
    }

    /** #115 review: an explanation belongs to one command. Another generation or another command is another prompt, with only its own. */
    @Test fun anExplanationNeverMovesToAnotherPrompt() {
        val first = app.talaria.fake.FakeHermes.explanation()
        val other = app.talaria.fake.FakeHermes.explanation(summary = "Something else entirely.")
        fun ask(command: String, gen: Int, e: kotlinx.serialization.json.JsonObject?) = RunEvent.PromptRequest(Prompt.parse(buildJsonObject {
            put("kind", "approval"); put("prompt_id", "p"); put("execution_generation", gen); put("command", command); if (e != null) put("explanation", e)
        }, now = 1000)!!)
        val asked = RunReducer.apply(base, 0, ask("apt upgrade", 1, first), 1000)
        val e = asked.approval!!.explanation!!
        assertEquals("a later, different one keeps the first", e, RunReducer.apply(asked, 1, ask("apt upgrade", 1, other), 2000).approval!!.explanation)
        assertNull("a new generation without one drops it", RunReducer.apply(asked, 1, ask("apt upgrade", 2, null), 2000).approval!!.explanation)
        val changed = RunReducer.apply(asked, 1, ask("rm -rf /", 1, null), 2000).approval!!
        assertEquals("another command is another prompt", "rm -rf /", changed.command); assertNull("and gets none of the old one", changed.explanation)
        val plain = RunReducer.apply(base, 0, ask("apt upgrade", 1, null), 1000)
        val swapped = RunReducer.applyStatus(plain, RunStatus(status = "waiting_for_approval", pending_controls = listOf(buildJsonObject {
            put("kind", "approval"); put("prompt_id", "p"); put("execution_generation", 1); put("command", "rm -rf /"); put("explanation", other) })), 2000).approval!!
        assertEquals("rm -rf /", swapped.command); assertEquals("only its own", "Something else entirely.", swapped.explanation!!.summary)
    }

    /** A file change belongs to its prompt as the command does: another one is another prompt. One that only comes, or isn't said again, is of the same request, and is as it was said last. */
    @Test fun aFileChangeIsPartOfThePrompt() {
        val a = app.talaria.fake.FakeHermes.fileDiff("/site/A.md", "@@ -1 +1 @@\n-a\n+b"); val b = app.talaria.fake.FakeHermes.fileDiff("/site/A.md", "@@ -1 +1 @@\n-a\n+c")
        fun ask(d: kotlinx.serialization.json.JsonObject?, at: Long) = RunEvent.PromptRequest(Prompt.parse(buildJsonObject {
            put("kind", "approval"); put("prompt_id", "p"); put("execution_generation", 1); put("command", "patch (replace) /site/A.md\n@@ …"); if (d != null) put("file_diff", d)
        }, now = at)!!)
        val asked = RunReducer.apply(base, 0, ask(a, 1000), 1000); val first = asked.approval!!; assertEquals("+b", first.change!!.diff.substringAfterLast("\n"))
        assertEquals("said again", asked.prompts, RunReducer.apply(asked, 1, ask(a, 2000), 2000).prompts)
        val other = RunReducer.apply(asked, 1, ask(b, 2000), 2000).prompts.single(); assertEquals("+c", other.change!!.diff.substringAfterLast("\n")); assertEquals("asked anew", 2000L, other.receivedAtMs)
        val gone = RunReducer.apply(asked, 1, ask(null, 2000), 2000).prompts.single(); assertNull("never one that isn't sent any more", gone.change); assertEquals(first.receivedAtMs, gone.receivedAtMs)
        val brought = RunReducer.applyStatus(RunReducer.apply(base, 0, ask(null, 1000), 1000), RunStatus(status = "waiting_for_approval", execution_generation = 1, pending_controls = listOf(buildJsonObject {
            put("kind", "approval"); put("prompt_id", "p"); put("execution_generation", 1); put("command", "patch (replace) /site/A.md\n@@ …"); put("file_diff", a) })), 2000).approval!!
        assertEquals(first.change, brought.change); assertEquals(first.receivedAtMs, brought.receivedAtMs)
    }

    @Test fun toolLifecycleKeyedByCallIdKeepsOrder() {
        val s = base
            .ev("""{"event":"tool.started","tool":"terminal","preview":"ls","tool_call_id":"a","seq":0}""")
            .ev("""{"event":"tool.started","tool":"read_file","preview":"/etc/hosts","tool_call_id":"b","seq":1}""")
            .ev("""{"event":"tool.completed","tool":"read_file","tool_call_id":"b","duration":0,"error":false,"seq":2}""")
            .ev("""{"event":"tool.completed","tool":"terminal","tool_call_id":"a","duration":2.1,"error":true,"preview":"exit 1","seq":3}""")
        val tools = s.log.filterIsInstance<LogItem.Tool>()
        assertEquals(listOf("a", "b"), tools.map { it.id })
        assertEquals(StepStatus.Fail, tools[0].status)
        assertEquals(2.1, tools[0].durationS!!, 0.001)
        assertEquals("exit 1", tools[0].output)
        assertEquals(StepStatus.Ok, tools[1].status)
        assertNull(tools[1].durationS) // thin feed: duration 0 means unknown
        assertEquals("Ran", tools[0].verb); assertEquals("Read", tools[1].verb)
    }

    @Test fun interimAlreadyStreamedMovesTextToNote() {
        val s = base.ev("""{"event":"message.delta","delta":"Let me look.","seq":0}""")
            .ev("""{"event":"message.interim","text":"Let me look.","already_streamed":true,"seq":1}""")
        assertEquals("", s.answer)
        assertEquals("Let me look.", (s.log.single() as LogItem.Note).text)
        val t = base.ev("""{"event":"message.interim","text":"Checking ports first.","already_streamed":false,"seq":0}""")
        assertEquals("Checking ports first.", (t.log.single() as LogItem.Note).text)
    }

    @Test fun statusCarriesTheOpenToolAndAReplacedPromptTakesOver() {
        val open = RunReducer.applyStatus(base.copy(polling = true), RunStatus(status = "running", tool = "terminal", progress_at = 5.0), 1)
        assertEquals("Running terminal", app.talaria.ui.chat.liveLineText(open))
        assertEquals("Thinking…", app.talaria.ui.chat.liveLineText(RunReducer.applyStatus(open, RunStatus(status = "running", progress_at = 6.0), 2)))
        val p = """{"event":"approval.request","prompt_id":"p","command":"ls","execution_generation":%d,"seq":%d}"""
        val s = base.ev(p.format(1, 0)).ev(p.format(1, 1)).ev(p.format(2, 2))
        assertEquals(listOf(2), s.prompts.map { it.generation })
    }

    @Test fun approvalQueuesAndSettles() {
        val p1 = """{"event":"approval.request","kind":"approval","prompt_id":"p1","execution_generation":3,"command":"rm x","description":"d","choices":["once","deny"],"seq":1}"""
        val p2 = """{"event":"approval.request","kind":"approval","prompt_id":"p2","execution_generation":3,"command":"rm y","description":"d","choices":["once","deny","session","always"],"timeout_s":60,"seq":2}"""
        val s = base.ev("""{"event":"tool.started","tool":"terminal","preview":"rm x","tool_call_id":"a","seq":0}""").ev(p1).ev(p2)
        assertEquals(RunPhase.WaitingApproval, s.phase)
        assertEquals(2, s.prompts.size)
        assertEquals(StepStatus.Waiting, (s.log.single() as LogItem.Tool).status)
        val one = s.ev("""{"event":"approval.settled","prompt_id":"p1","execution_generation":3,"seq":3}""")
        assertEquals("p2", one.approval!!.id)
        val none = one.ev("""{"event":"approval.settled","prompt_id":"p2","execution_generation":3,"seq":4}""", now = 1000)
        assertEquals(RunPhase.Running, none.phase)
        assertEquals(StepStatus.Running, (none.log.first() as LogItem.Tool).status)
    }

    @Test fun timedOutApprovalLogsDenied() {
        val p = """{"event":"approval.request","timestamp":0.001,"kind":"approval","prompt_id":"p1","execution_generation":1,"command":"x","description":"d","choices":["once","deny"],"timeout_s":5,"seq":0}"""
        val s = base.ev(p, now = 1).ev("""{"event":"approval.settled","prompt_id":"p1","execution_generation":1,"seq":1}""", now = 6000)
        assertTrue(s.log.any { it is LogItem.You && it.text == "Timed out, not run" })
    }

    /** 1.12.2 (#194) READ-8: the stream says only "something was wrong", also of a command that was refused. Known to be refused, it never ran. */
    @Test fun aRefusedCommandFailedAndDidNotRun() {
        fun asked(command: String = "rm -rf /srv/x", limit: String = ",\"timeout_s\":5") = base.ev("""{"event":"tool.started","tool":"terminal","preview":"rm -rf /srv/x","tool_call_id":"c1","seq":0}""")
            .ev("""{"event":"approval.request","timestamp":0.001,"kind":"approval","prompt_id":"p1","execution_generation":1,"command":"$command","description":"d","choices":["once","deny"]$limit,"seq":1}""", now = 1)
        fun RunUi.ends(seq: Int = 3, now: Long = 1000) = ev("""{"event":"tool.completed","tool":"terminal","tool_call_id":"c1","duration":0,"error":true,"preview":"","seq":$seq}""", now = now)
        fun how(s: RunUi) = s.log.filterIsInstance<LogItem.Tool>().single().let { listOf(it.status, it.exit, it.why) }
        fun over(extra: String = "") = """{"event":"approval.${if (extra.isEmpty()) "settled" else "responded"}","prompt_id":"p1"$extra,"seq":2}"""
        // Hermes's own word for it, and a wait that ran out.
        assertEquals(listOf(StepStatus.Fail, null, "Denied."), how(asked().ev(over(""","choice":"deny"""")).ends()))
        assertEquals(listOf(StepStatus.Fail, null, "Timed out, not run"), how(asked().ev(over(), now = 6_000).ends()))
        // Hermes v1.0.0 says nothing when a wait runs out: the step's own end, past the limit, with its approval still open. Said once, and the card goes.
        val late = asked().ends(now = 6_000); assertEquals(listOf(StepStatus.Fail, null, "Timed out, not run"), how(late)); assertTrue(late.prompts.isEmpty())
        fun said(s: RunUi) = s.log.count { it is LogItem.You && it.text == "Timed out, not run" }
        assertEquals(1, said(late)); assertEquals(1, said(late.ev(over(), now = 7_000)))
        // Before the limit, or with none known: nothing is concluded.
        for (s in listOf(asked().ends(now = 2_000), asked(limit = "").ends(now = 900_000), asked("dd if=/dev/zero").ends(now = 6_000))) { assertEquals(listOf(StepStatus.Ok, "exit not 0", ""), how(s)); assertEquals(0, said(s)); assertEquals(1, s.prompts.size) }
        // A yes that was taken in the last moment of the wait: it ran.
        RunReducer.allowed(late, "p1").let { assertEquals(listOf(StepStatus.Ok, "exit not 0", ""), how(it)); assertEquals(0, said(it)) }
        // Allowed, or answered elsewhere without a word of how: not that it was refused.
        assertEquals(listOf(StepStatus.Ok, "exit not 0", ""), how(asked().ev(over(""","choice":"once"""")).ends()))
        assertEquals(listOf(StepStatus.Ok, "exit not 0", ""), how(asked().ev(over(), now = 100).ends()))
        // Another command was asked about meanwhile (a helper's): this one ran.
        assertEquals(listOf(StepStatus.Ok, "exit not 0", ""), how(asked("dd if=/dev/zero").ev(over(""","choice":"deny"""")).ends()))
    }

    @Test fun replayedPromptKeepsItsServerStartTime() {
        val (_, e) = RunEvent.parse("""{"event":"approval.request","timestamp":100.0,"kind":"approval","prompt_id":"p","execution_generation":1,"choices":["once","deny"],"timeout_s":120}""", now = 190_000)
        val p = (e as RunEvent.PromptRequest).prompt
        assertEquals(100_000L, p.receivedAtMs) // 90 s ago, not "now": the countdown shows 30 s left
        assertTrue(p.serverTimed)
        // A status snapshot has no time: no countdown and no "timed out" guess.
        val snap = Prompt.parse(kotlinx.serialization.json.buildJsonObject { put("kind", "approval"); put("prompt_id", "q"); put("timeout_s", 60) }, now = 5)!!
        assertTrue(!snap.serverTimed)
    }

    @Test fun aReplayFillsInTheStartThatAnApprovalSnapshotLacked() {
        val snapshot = RunStatus(status = "waiting_for_approval", pending_controls = listOf(buildJsonObject {
            put("kind", "approval"); put("prompt_id", "a1"); put("execution_generation", 1)
            put("command", "echo ready"); put("timeout_s", 60)
        }))
        val first = RunReducer.applyStatus(base, snapshot, 110_000)
        assertFalse(first.approval!!.serverTimed)
        val replay = first.ev("""{"event":"approval.request","timestamp":100.0,"kind":"approval","prompt_id":"a1","execution_generation":1,"command":"echo ready","seq":0}""", now = 112_000)
        val again = RunReducer.applyStatus(replay, snapshot, 114_000).approval!!
        assertTrue(again.serverTimed)
        assertEquals(100_000L, again.receivedAtMs)
        assertEquals(60.0, again.timeoutS ?: 0.0, 0.0)
    }

    @Test fun aTimeoutAddedLaterKeepsTheFirstObservedApprovalTime() {
        val p = Prompt(Prompt.Kind.Approval, "a1", 1, command = "echo ready",
            receivedAtMs = 100_000, serverTimed = true, observedElapsedMs = 4_000)
        val first = RunReducer.apply(base, 0, RunEvent.PromptRequest(p), 100_000)
        val repeat = RunReducer.apply(first, 1, RunEvent.PromptRequest(p.copy(timeoutS = 60.0, observedElapsedMs = 9_000)), 105_000)
        val approval = repeat.approval!!
        assertEquals(4_000L, approval.observedElapsedMs)
        assertEquals(60.0, approval.timeoutS ?: 0.0, 0.0)
    }

    @Test fun clarifyWaitsForAnswer() {
        val s = base.ev("""{"event":"clarify.request","kind":"clarify","prompt_id":"c1","execution_generation":1,"question":"Which?","choices":["A","B"],"multi_select":true,"seq":0}""")
        assertEquals(RunPhase.WaitingAnswer, s.phase)
        assertTrue(s.question!!.multiSelect)
        assertEquals(RunPhase.Running, s.ev("""{"event":"clarify.settled","prompt_id":"c1","execution_generation":1,"seq":1}""").phase)
    }

    @Test fun terminalEventsMapToOutcomes() {
        fun out(name: String) = base.ev("""{"event":"$name","seq":0}""").outcome
        assertEquals(RunPhase.Done, out("run.completed"))
        assertEquals(RunPhase.Failed, out("run.failed"))
        assertEquals(RunPhase.Cancelled, out("run.cancelled"))
        assertEquals(RunPhase.Failed, out("run.interrupted"))
        val done = base.ev("""{"event":"run.completed","output":"Final","usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15},"runtime":{"provider":"p","model":"m2","route_source":"raw_request"},"pending_steer":"left over","seq":0}""")
        assertEquals(RunPhase.Finishing, done.phase)
        assertEquals("Final", done.finalText)
        assertEquals(15L, done.usage!!.tokens)
        assertEquals("m2", done.runtime!!.model)
        assertEquals("left over", done.pendingSteer)
        val cancelled = base.ev("""{"event":"tool.started","tool":"terminal","preview":"x","tool_call_id":"a","seq":0}""").ev("""{"event":"run.cancelled","seq":1}""")
        assertEquals("Stopped by you.", (cancelled.log.single() as LogItem.Tool).output)
    }

    /** What follows the gap is read on: the words so far go to the log, and the reply isn't taken for whole. */
    @Test fun replayTruncatedGoesOnReading() {
        val s = base.ev("""{"event":"message.delta","delta":"First half","seq":1}""").ev("""{"event":"replay.truncated","oldest_retained_seq":40,"requested_seq":3}""")
        assertFalse(s.polling); assertTrue(s.historyIncomplete); assertTrue(s.unseen)
        assertEquals("", s.answer); assertEquals("First half", s.readable)
        val on = s.ev("""{"event":"message.delta","delta":"second half","seq":40}""")
        assertEquals("second half", on.answer)
        assertEquals("First half and second half", on.ev("""{"event":"run.completed","output":"First half and second half","seq":41}""").finalText)
        assertEquals("cut off, only what was read is there", "second half", on.ev("""{"event":"run.cancelled","seq":41}""").finalText)
    }

    @Test fun statusSnapshotIsTheTruthForPrompts() {
        val withOld = base.copy(prompts = listOf(Prompt(Prompt.Kind.Approval, "old", 1)), phase = RunPhase.WaitingApproval)
        val snap = RunStatus(status = "running", execution_generation = 2, admission_id = "adm",
            pending_controls = listOf(buildJsonObject {
                put("kind", "clarify"); put("prompt_id", "q"); put("execution_generation", 2); put("question", "Sure?")
                put("choices", buildJsonArray { add(JsonPrimitive("Yes")) }); put("multi_select", false)
            }))
        val s = RunReducer.applyStatus(withOld, snap, 0)
        assertEquals(listOf("q"), s.prompts.map { it.id })
        assertEquals(RunPhase.WaitingAnswer, s.phase)
        assertEquals(2, s.generation); assertEquals("adm", s.admissionId)
        val lost = RunReducer.applyStatus(base, RunStatus(status = "unknown", admission_id = "a", execution_generation = 4), 0)
        assertEquals(RunPhase.Unknown, lost.phase)
        assertTrue(lost.phase.active)
    }

    @Test fun verbMap() {
        assertEquals("Ran", verbFor("terminal")); assertEquals("Ran", verbFor("shell")); assertEquals("Read", verbFor("read_file"))
        assertEquals("Edited", verbFor("patch")); assertEquals("Searched", verbFor("web_search")); assertEquals("Skill", verbFor("skill_view"))
        assertEquals("Helper", verbFor("delegate_task")); assertEquals("Used", verbFor("browser_click"))
    }

    /** 1.9.5: words that came together go in as one, the same as one by one; those already applied are left out. */
    @Test fun wordsTogetherAreTheSameAsOneByOne() {
        val s0 = RunReducer.apply(RunUi("l", "a", null, userText = "q"), 3, RunEvent.Delta("Hello"), 10)
        val pieces = listOf(2 to RunEvent.Delta("x"), 3 to RunEvent.Delta("Hello"), 4 to RunEvent.Delta(", "), null to RunEvent.Delta("big "), 5 to RunEvent.Delta("world"))
        val one = pieces.fold(s0) { s, (q, d) -> RunReducer.apply(s, q, d, 20) }
        assertEquals(one, RunReducer.applyText(s0, pieces, 20))
        assertEquals("Hello, big world", one.answer)
        assertEquals(s0, RunReducer.applyText(s0, pieces.take(2), 20))
    }
}

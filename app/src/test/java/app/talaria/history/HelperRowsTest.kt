package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.api.SessionDto
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #222: what Hermes writes about helpers, read as it writes it (proof-helpers, v1.0.0 and v1.0.8). */
class HelperRowsTest {
    private val fake = FakeHermes()
    @After fun tearDown() = fake.close()
    private fun FakeHermes.Session.rows() = messages.map { HermesJson.decodeFromJsonElement(MessageDto.serializer(), it) }
    private fun chat() = fake.newSession("Servers").also { s -> with(fake) { s.addMessage(msg("user", "Check all three servers")) } }
    private fun dto(s: FakeHermes.Session) = SessionDto(s.id, started_at = s.startedAt, ended_at = s.endedAt, last_active = s.lastActive, parent_session_id = s.parentId,
        rawPreview = (s.messages.first()["content"] as kotlinx.serialization.json.JsonPrimitive).content.replace("\n", " ").trim().let { if (it.length > 60) it.take(60) + "..." else it })

    /** The first fault: one of three failed, and the chat showed Hermes's words to the model as if the helpers were done. */
    @Test fun oneThatFailedEarlyIsNoReportAndEndsNothing() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("disks", "updates", "backups")); h.early(1)
        val t = Transcript.turns(c.rows())
        assertEquals("no message in the chat", 1, t.size); assertEquals("A helper is at work.", t[0].answer)
        assertTrue("the others still work", t[0].helperOut)
        val sent = HelperRows.sent(c.rows()).single(); assertFalse(sent.over(HelperRows.ended(c.rows())))
        h.finishes(h.all[0], "Disks fine."); h.breaks(h.all[1]); h.finishes(h.all[2], "Backups fine."); h.reports()
        val all = Transcript.turns(c.rows())
        assertEquals(2, all.size); assertTrue(all[1].machine); assertTrue("it says so again", "Invalid request" in all[1].result); assertFalse(all[0].helperOut)
        assertTrue(sent.over(HelperRows.ended(c.rows())))
    }

    /** The second fault: Hermes was cut off, and its own log stood in the chat, with its paths. */
    @Test fun aHelperCutOffHasNoReport() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("Copy the photos")); h.killed(); h.unknown()
        val t = Transcript.turns(c.rows()).last()
        assertTrue(t.lost); assertEquals(Transcript.NO_REPORT, t.result)
        assertTrue("and it is over", HelperRows.sent(c.rows()).single().over(HelperRows.ended(c.rows())))
        // A report that only speaks of such a thing is one.
        val d = chat(); val other = FakeHelpers(fake, d, listOf("Copy the photos"), "deleg_77aa"); other.finishes(other.one, "The backup says: outcome unknown."); other.reports()
        assertFalse(Transcript.turns(d.rows()).last().lost); assertTrue("outcome unknown" in Transcript.turns(d.rows()).last().result)
    }

    @Test fun aStepSaysWhatItSentOffAndWhen() {
        val c = chat(); FakeHelpers(fake, c, listOf("disks", "updates"), at = 100.0)
        val s = HelperRows.sent(c.rows()).single()
        assertEquals("deleg_0a1b2c3d", s.id); assertEquals(listOf(s.id), s.units); assertEquals(listOf("disks", "updates"), s.goals); assertEquals(0.2, s.sentAt!! - s.calledAt!!, 0.01)
        assertNull("one that waited for them", HelperRows.sent("""{"status": "completed", "delegation_id": "deleg_1"}""")); assertNull(HelperRows.sent("not JSON"))
        assertEquals("in groups", listOf("deleg_1-1", "deleg_1-2"), HelperRows.sent("""{"status":"dispatched","delegation_id":"deleg_1","goals":["a","b"],"units":[{"delegation_id":"deleg_1-1"},{"delegation_id":"deleg_1-2"}]}""")!!.units)
    }

    @Test fun eachHelperIsFoundWithItsOwnTask() {
        val c = chat(); val long = "Look for updates that are waiting on all three servers, web-1, db-1 and nas, and say which ones need a restart"
        val first = FakeHelpers(fake, c, listOf("disks", long), at = 60.0); val second = FakeHelpers(fake, c, listOf("backups"), "deleg_ffff", at = 30.0)
        val else1 = FakeHelpers(fake, chat(), listOf("another chat's"), "deleg_eeee", at = 30.0)
        // Begun in the same moment, and listed in any order.
        val kids = (first.all.map { dto(it).copy(started_at = first.all[0].startedAt) } + second.all.map(::dto) + else1.all.map(::dto)).reversed()
        val found = HelperRows.match(kids, c.id, HelperRows.sent(c.rows()))
        assertEquals(listOf("disks", long, "backups"), found.map { it.task }); assertEquals(listOf(first.all[0].id, first.all[1].id, second.one.id), found.map { it.session.id })
        assertEquals(listOf(0, 1, 0), found.map { it.nth }); assertEquals(listOf(first.id, first.id, second.id), found.map { it.step })
    }

    /** Found before, it stays its step's, whatever the clocks say now; asked for alone it has only its title. */
    @Test fun oneFoundBeforeStaysItsStepsOwn() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("disks"), at = 60.0); val kid = dto(h.one).copy(started_at = h.one.startedAt - 40, rawPreview = null, title = "Subagent: disks on web-1…")
        val step = HelperRows.sent(c.rows()).single().copy(goals = listOf(""))
        assertEquals(emptyList<Any>(), HelperRows.match(listOf(kid), c.id, listOf(step)))
        assertEquals("disks on web-1…", HelperRows.match(listOf(kid), c.id, listOf(step), mapOf(kid.id to h.id)).single().task)
    }

    /** The live feed tells only that the step is done: one that took long had its helper at work inside it. */
    @Test fun onlyAStepThatSentThemOffLeavesHelpersBehind() {
        fun step(took: Double? = 0.1, output: String = "", tool: String = "delegate_task", label: String = "1 tasks: disks", status: StepStatus = StepStatus.Ok) = HelperRows.sendsOff(LogItem.Tool("d1", tool, label, status, took, output))
        assertTrue(step()); assertTrue("its time isn't known", step(null)); assertTrue("read back", step(output = """{"status": "dispatched", "delegation_id": "deleg_1"}""")); assertTrue(step(tool = "tool_call", label = "delegate_task: disks"))
        assertFalse("it worked inside the step", step(90.0)); assertFalse(step(output = """{"results": [{"status": "completed"}]}""")); assertFalse(step(status = StepStatus.Fail)); assertFalse(step(status = StepStatus.Running)); assertFalse(step(tool = "terminal"))
    }

    @Test fun itsStepsAreReadAsATasksAre() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("updates"), at = 100.0); val s = h.one
        val a = h.begins(s, "ssh web-1 apt list", ago = 90.0); h.ends(s, a, "12", ago = 86.0)
        h.begins(s, "ssh nas apt list", words = "web-1 has 12 updates.", ago = 80.0)
        val at = HelperRows.steps(s.rows(), working = true)
        assertEquals("not its task", listOf("ssh web-1 apt list", "web-1 has 12 updates.", "ssh nas apt list"), at.map { if (it is LogItem.Tool) it.label else (it as LogItem.Note).text })
        assertEquals(4.0, (at[0] as LogItem.Tool).durationS!!, 0.01); assertEquals(StepStatus.Running, (at[2] as LogItem.Tool).status)
        val cut = HelperRows.steps(s.rows(), working = false).last() as LogItem.Tool
        assertEquals("nobody knows how that went", true, cut.unsure); assertEquals(StepStatus.Ok, cut.status)
    }

    /** Some models count their calls from 0 again: each step has its own name and its own time, also before the older rows are read. */
    @Test fun stepsWithOneNameAreToldApart() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("disks"), at = 100.0); val s = h.one
        for ((at, took) in listOf(90.0 to 4.0, 60.0 to 10.0)) { h.row(s, fake.toolCallMsg("call_0", "terminal", """{"command":"df"}"""), ago = at); h.ends(s, "call_0", "ok", ago = at - took) }
        val all = HelperRows.steps(s.rows(), working = true).filterIsInstance<LogItem.Tool>()
        assertEquals(2, all.map { it.id }.toSet().size); assertEquals(listOf(4.0, 10.0), all.map { Math.round(it.durationS!!).toDouble() })
        assertEquals("the same name without the older ones", all.last().id, HelperRows.steps(s.rows().takeLast(2), working = true).single().id)
    }

    /** Hermes can call a tool through one of its own: the step itself is what is shown. */
    @Test fun aToolCalledThroughAnotherIsShownAsItself() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("updates")); val s = h.one
        h.row(s, fake.toolCallMsg("x1", "tool_call", """{"calls":[{"name":"terminal","arguments":{"command":"uptime"}}]}""")); h.row(s, fake.toolResultMsg("x1", "tool_call", "up 3 days"))
        h.row(s, fake.toolCallMsg("x2", "tool_call", """{"name":"read_file","arguments":{"path":"/etc/hosts"}}""")); h.row(s, fake.toolResultMsg("x2", "tool_call", "localhost"))
        assertEquals(listOf("Ran uptime", "Read /etc/hosts"), HelperRows.steps(s.rows(), true).map { (it as LogItem.Tool).let { t -> "${t.verb} ${t.label}" } })
    }

    /** As v1.0.0 and v1.0.8 left it after they shortened a chat (seen on both). */
    @Test fun aReportJoinedToTheOwnersNextWordsIsTwoAgain() {
        fun report(id: String, words: String) = "[ASYNC DELEGATION BATCH COMPLETE — $id]\nA background fan-out unit you dispatched earlier — 1 subagent(s) — has finished; its consolidated results are below.\n\nDispatched: 2026-12-24 23:02:10 (1m ago)\nRole: leaf   Model: m-one   Total duration: 60.63s\n\n--- ✓ TASK 1/1: Wait for the copy  (status=completed, api_calls=2, 60.51s) ---\n$words\nFull live transcript (complete tool/assistant trace): /root/.hermes/cache/delegation/live/$id/task-0.log"
        fun row(text: String) = app.talaria.api.MessageDto(id = kotlinx.serialization.json.JsonPrimitive(352), role = "user", content = kotlinx.serialization.json.JsonPrimitive(text), timestamp = 1_798_153_391.6)
        val one = row(report("deleg_c31a813c", "All 4,210 photos are copied.\n\nNone failed.") + "\n\nList them again\n\nand sort them")
        assertEquals(setOf("deleg_c31a813c"), HelperRows.ended(listOf(one)))
        val t = Transcript.turns(listOf(one)); assertEquals(listOf(true, false), t.map { it.machine }); assertEquals("List them again\n\nand sort them", t[1].userText); assertEquals("352", t[1].key)
        assertTrue(t[0].result, "All 4,210 photos are copied.\n\nNone failed." in t[0].result && "List them" !in t[0].result && "/root" !in t[0].result)
        val two = row("Is it done?\n\n" + report("deleg_00000001", "One.") + "\n\n" + report("deleg_00000002", "Two.") + "\n\nThanks")
        assertEquals(setOf("deleg_00000001", "deleg_00000002"), HelperRows.ended(listOf(two))); assertEquals(listOf("Is it done?", null, null, "Thanks"), Transcript.turns(listOf(two)).map { it.userText })
        val lost = row(FakeHelpers.lost("deleg_00000003", "Wait") + "\n\nAnd now?"); assertEquals(listOf(null, "And now?"), Transcript.turns(listOf(lost)).map { it.userText })
        assertEquals("alone it keeps its id", listOf("352"), HelperRows.apart(row(report("deleg_00000004", "Fine."))).map { it.key })
        val own = row("What does [ASYNC DELEGATION mean?"); assertEquals(listOf(own), HelperRows.apart(own))
    }

    private fun joined(text: String) = app.talaria.api.MessageDto(id = kotlinx.serialization.json.JsonPrimitive(352), role = "user", content = kotlinx.serialization.json.JsonPrimitive(text), timestamp = 1_798_153_391.6)
    private val whole = "[ASYNC DELEGATION BATCH COMPLETE — deleg_00000005]\nA background fan-out unit.\n\nDispatched: 2026-12-24 23:02:10 (1m ago)\nRole: leaf   Total duration: 60.63s\n\n--- ✓ TASK 1/1: Wait  (status=completed, api_calls=2, 60.51s) ---\nAll copied.\n\nNone failed."

    /** Without its last line nobody can tell where it ends: the owner's words are not put away in the helper's card. */
    @Test fun aReportWithoutItsEndNeverHidesTheOwnersWords() {
        val row = joined("Is it done?\n\n$whole\n\nList them again"); val t = Transcript.turns(listOf(row))
        assertEquals("one, as Hermes has it", listOf("Is it done?\n\n$whole\n\nList them again"), t.map { it.userText }); assertFalse(t[0].machine); assertEquals("352", t[0].key)
        assertEquals("its step is over all the same", setOf("deleg_00000005"), HelperRows.ended(listOf(row)))
        val log = "Full live transcript (complete tool/assistant trace): /root/x.log"
        val two = Transcript.turns(listOf(joined("$whole\n$log\n\n${whole.replace("0005", "0006")}\n\nThanks"))); assertEquals("the first is told apart as before", listOf(true, false), two.map { it.machine }); assertTrue(two[1].userText!!.endsWith("Thanks"))
    }

    /** One of several failed early: it ends with how it went when there is no log, and with its log when there is. */
    @Test fun anEarlyFailureWithoutItsLogIsToldApart() {
        val early = "[ASYNC DELEGATION TASK FAILED — deleg_00000007]\nOne task failed while the others go on.\n\nTask: Check the disks\nStatus: failed   Duration: 3.2s\nError: no model is set."
        for (e in listOf(early, "$early\nLive transcript: /root/x.log", early.substringBefore("\nError"))) {
            val row = joined("$e\n\nList them again\n\nand sort them"); assertEquals(e, listOf("List them again\n\nand sort them"), Transcript.turns(listOf(row)).map { it.userText }); assertEquals("the step goes on", emptySet<String>(), HelperRows.ended(listOf(row)))
        }
    }

    /** The row has the time of the report. When the owner wrote the words after it isn't known, and isn't said. */
    @Test fun wordsAfterAReportHaveNoTime() {
        val report = "$whole\nFull live transcript (complete tool/assistant trace): /root/x.log"
        fun sent(text: String) = Transcript.turns(listOf(joined(text))).filter { it.userText != null }.map { it.sentAtMs != null }
        assertEquals(listOf(false), sent("$report\n\nList them again")); assertEquals("those before it have it", listOf(true, false), sent("Is it done?\n\n$report\n\nThanks"))
        assertEquals("not told apart, but the report's all the same", listOf(false), sent("$whole\n\nThanks")); assertEquals(listOf(true), sent("What does [ASYNC DELEGATION mean?"))
    }

    @Test fun whatTheAgentToldItBeforehandIsNotItsTask() {
        assertEquals("Watch the copy", HelperRows.asked("CONTEXT:\nThe drive is full of TASK: notes\n\nTASK:\nWatch the copy")); assertEquals("Watch the copy", HelperRows.asked("Watch the copy"))
        // The list has one line of 60 characters: the task isn't in it, its title has it.
        fun task(first: String, title: String?) = HelperRows.task(app.talaria.api.SessionDto("s", title = title, rawPreview = first))
        assertEquals("Watch the copy", task("CONTEXT: The drive is /mnt/big and it is nearly full. The ...", "Subagent: Watch the copy"))
        assertEquals("no title: better than nothing", "CONTEXT: The drive is full", task("CONTEXT: The drive is full", null)); assertEquals("Watch the copy", task("Watch the copy", "Subagent: Watch"))
    }

    /** Only its start was asked for: how the step went is known all the same. */
    @Test fun aResultOnlyBegunSaysHowItWent() {
        val c = chat(); val h = FakeHelpers(fake, c, listOf("updates")); val s = h.one
        h.step(s, "apt list", "x".repeat(5_000)); val call = h.begins(s, "grep y"); h.ends(s, call, "y".repeat(400), exit = 1)
        val client = app.talaria.api.HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, app.talaria.api.HermesClient.defaultHttp())
        val rows = kotlinx.coroutines.runBlocking { client.messages(s.id, 30, toolPreviewChars = 200) }.data.map { it.markedShort() }
        val t = HelperRows.steps(rows, true).filterIsInstance<LogItem.Tool>()
        assertEquals(listOf(null, "exit 1"), t.map { it.exit }); assertTrue(t.all { it.status == StepStatus.Ok && it.fullKey != null }); assertTrue("cut", rows.all { it.text.length < 400 })
        assertTrue("whole when asked for", "x".repeat(5_000) in kotlinx.coroutines.runBlocking { client.message(s.id, t[0].fullKey!!) }.text)
    }

    /** Hermes's rendering.py: none of what it adds for the model, and all of what the helpers said. */
    @Test fun onlyTheHelpersWordsAreShown() {
        val head = "[ASYNC DELEGATION BATCH COMPLETE — deleg_1]\nA background fan-out unit you dispatched earlier — 2 subagent(s) — has finished.\n\nDispatched: 2026-12-24 15:56:08 (5s ago)\nRole: leaf   Model: m-one   Total duration: 9s\n"
        val log = "Full live transcript (complete tool/assistant trace): /root/.hermes/cache/delegation/live/deleg_1/task-0.log"
        fun one(status: String, body: String, more: String = "") = Transcript.helperResult("$head\n--- ✗ TASK 1/1: Watch the copy  (status=$status, api_calls=2, 5.1s$more) ---\n$body\n$log")
        assertEquals("It is in /root/.hermes/notes.txt", one("completed", "It is in /root/.hermes/notes.txt"))
        assertEquals("Didn't finish", one("interrupted", "(no summary — status=interrupted)"))
        assertEquals("Didn't finish\n\nHTTP 400: Invalid request (model).", one("failed", "(no summary — status=failed: HTTP 400: Invalid request (model).)\nThis failure (invalid_request) repeats for the same task on the same model and provider, so do not re-dispatch it unchanged: re-dispatch it with delegate_task on a different model or provider only if that avoids the cause, otherwise tell the user what failed."))
        assertEquals("Didn't finish\n\ntimed out\nPartial output:\nHalf of it.", one("timeout", "(timeout: timed out)\nPartial output:\nHalf of it."))
        assertEquals("Didn't finish\n\nHalf of it.", one("completed", "[TRUNCATED — subagent hit its iteration cap; the summary below may be incomplete. Verify before relying on it, or re-dispatch the unfinished part.]\nHalf of it.", ", TRUNCATED: hit max_iterations — work may be incomplete"))
        val left = "\nHanded off to you: proc_1 (rsync) — still running. You own it now; its completion notice will arrive here.\nChild left 1 background process(es) running that were TERMINATED with it (subagent process notices never reach you): proc_2 `sleep` (4s). Re-launch in this session anything you still need.\nChild's process proc_3 `make` finished (exit code 0) but the child never read its result; output tail:\nline one\n/root/x"
        assertEquals("Copied.", Transcript.helperResult("$head\n--- ✓ TASK 1/1: Watch  (status=completed, 5.1s) ---\nCopied.\n$log$left"))
        assertEquals("1 of 2 · a\n\nCopied.\n\n2 of 2 · b\n\nChecked.", Transcript.helperResult("$head\n--- ✓ TASK 1/2: a  (status=completed, 5.1s) ---\nCopied.\n$log$left\n\n--- ✓ TASK 2/2: b  (status=completed, 5.1s) ---\nChecked.\n$log"))
    }

    /** Hermes 1.1's receipts.py: what it writes after the log about checks and files is for the model. The same words above the log are the helper's. */
    @Test fun checksAndFilesHermesAddsAreNotShown() {
        val head = "[ASYNC DELEGATION BATCH COMPLETE — deleg_1]\nA background fan-out unit.\n\nRole: leaf   Total duration: 9s\n"
        val log = "Full live transcript (complete tool/assistant trace): /root/x.log"
        val files = "Files it changed (14) under /root/app: a.txt, b.txt …"
        val checks = "Checks it ran — Recorded by Hermes from the subagent's own tool results (not from its summary). Rely on it.\n  [passed, current] exit 0: `pytest` (in /root/app) -> 3 passed\n  [FAILED, STALE (files changed after it)] exit 1: `npm test`\n  [UNVERIFIED (its own exit status was not captured), STALE (other subagents worked in the same workspace)] exit None: `make test | tail`"
        val left = "Child's process proc_3 `make` finished (exit code 0) but the child never read its result; output tail:\nline one\n/root/x"
        fun one(body: String, i: String = "1/1") = "--- ✓ TASK $i: a  (status=completed, 5.1s) ---\n$body"
        for (added in listOf(checks, files, "$checks\n$files", "$checks\n$files\n$left")) {
            assertEquals("Fixed.", Transcript.helperResult("$head\n${one("Fixed.\n$log\n$added")}"))
            assertEquals("no log", "Fixed.", Transcript.helperResult("$head\n${one("Fixed.\n$added")}"))
            assertEquals("1 of 2 · a\n\nFixed.\n\n2 of 2 · a\n\nChecked.", Transcript.helperResult("$head\n${one("Fixed.\n$log\n$added", "1/2")}\n\n${one("Checked.\n$log", "2/2")}"))
        }
        val own = "Files it changed (2): a.txt, b.txt\n  [passed, current] exit 0: `pytest`"
        assertEquals("the helper's own words stay", "It works.\n$own", Transcript.helperResult("$head\n${one("It works.\n$own\n$log\n$checks\n$files")}"))
        val t = Transcript.turns(listOf(joined("$head\n${one("Fixed.\n$log\n$checks\n$files")}\n\nThanks"))) // one row with the owner's next words
        assertEquals(listOf(null, "Thanks"), t.map { it.userText }); assertEquals("Fixed.", t[0].result)
    }

    @Test fun theOtherShapesAreReadToo() {
        assertEquals("Didn't finish\n\nno model is set.", Transcript.helperResult("[ASYNC DELEGATION BATCH COMPLETE — deleg_1]\nIntro.\n\nRole: leaf   Total duration: ?s\n--- ERROR ---\nThe batch did not complete successfully: no model is set."))
        val single = "[ASYNC DELEGATION COMPLETE — deleg_1]\nA background subagent you dispatched earlier has finished.\n\nOriginal goal: Watch the copy\nRole: leaf   Model: m-one\nStatus: %s   API calls: 3   Duration: 9s\n--- RESULT ---\n%s"
        assertEquals("Copied.", Transcript.helperResult(single.format("completed", "Copied.")))
        assertEquals("Didn't finish\n\nPartial output:\nHalf.", Transcript.helperResult(single.format("interrupted", "The subagent was interrupted before completing.\nPartial output:\nHalf.")))
        assertEquals(Transcript.NO_REPORT, Transcript.helperResult(single.format("unknown", "The subagent did not complete successfully (status=unknown).\nDelegation owner exited before recording a terminal result; outcome unknown.\nTask index 0 transcript (may be incomplete): /root/x.log")))
        // One of a later Hermes: whole, but for the line that names it. Never dropped.
        val new = "[ASYNC DELEGATION BATCH COMPLETE — deleg_1]\nThe report:\n--- summary by helper ---\nCopied 4,212 files."
        assertEquals("The report:\n--- summary by helper ---\nCopied 4,212 files.", Transcript.helperResult(new))
    }
}

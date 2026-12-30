package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.fake.FakeHermes
import app.talaria.fake.FakeHermes.Held
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CMP-1: only Hermes's own words on the step itself say that a request was missed (recorded from a real Hermes). */
class MissedApprovalsTest {
    private val hermes = FakeHermes()
    @After fun tearDown() { hermes.close() }

    private val words = "BLOCKED: Command timed out without user response. Silence is not consent."
    private var id = 0
    private fun row(o: JsonObject, vararg more: Pair<String, JsonPrimitive>): MessageDto = HermesJson.decodeFromJsonElement(MessageDto.serializer(), JsonObject(mapOf("id" to JsonPrimitive(++id)) + o + more))
    private fun result(tool: String, content: String) = row(hermes.toolResultMsg("c", tool, content))
    private fun missed(tool: String, content: String) = MissedApprovals.says(result(tool, content), tool)

    @Test fun eachKindOfRequestThatRanOutIsKnown() {
        assertTrue(missed("terminal", hermes.heldTerminal(Held.Missed)))
        assertTrue(missed("execute_code", hermes.heldScript(missed = true)))
        assertTrue(missed("browser_exec", hermes.heldBrowser(missed = true)))
        for (t in listOf("write_file", "patch")) for (g in listOf(true, false)) assertTrue("$t $g", missed(t, hermes.heldWrite(missed = true, guarded = g)))
    }
    @Test fun deniedStoppedOrAllowedIsNotMissed() {
        for (how in listOf(Held.Denied, Held.Withdrawn, Held.Allowed)) assertFalse("$how", missed("terminal", hermes.heldTerminal(how)))
        assertFalse(missed("execute_code", hermes.heldScript(missed = false)))
        assertFalse(missed("browser_exec", hermes.heldBrowser(missed = false)))
        for (g in listOf(true, false)) assertFalse(missed("write_file", hermes.heldWrite(missed = false, guarded = g)))
    }
    /** The same words, printed by a command, in a file, in a search, or said by the agent. */
    @Test fun theWordsInSomethingElseMeanNothing() {
        val whole = hermes.heldTerminal(Held.Missed)
        for (printed in listOf(words, whole, "$words\n")) assertFalse(missed("terminal", hermes.heldTerminal(Held.Allowed, printed)))
        fun json(vararg p: Pair<String, JsonPrimitive>) = JsonObject(p.toMap()).toString()
        assertFalse("it ran and failed", missed("terminal", json("output" to JsonPrimitive(words), "exit_code" to JsonPrimitive(3), "error" to JsonPrimitive(words))))
        assertFalse("not at the start", missed("terminal", json("output" to JsonPrimitive(""), "error" to JsonPrimitive("It said: $words"))))
        assertFalse(missed("read_file", json("content" to JsonPrimitive(whole)))); assertFalse(missed("read_file", json("error" to JsonPrimitive(words))))
        assertFalse(missed("search_files", json("matches" to JsonPrimitive(words)))); assertFalse("a script that ran", missed("execute_code", json("status" to JsonPrimitive("error"), "output" to JsonPrimitive(""), "error" to JsonPrimitive("BLOCKED: execute_code script timed out without user response."))))
        assertFalse("not a result", missed("terminal", words)); assertFalse("broken off", missed("terminal", whole.dropLast(3)))
        assertFalse("said by the agent", MissedApprovals.says(row(hermes.msg("assistant", whole)), "terminal")); assertFalse("or by you", MissedApprovals.says(row(hermes.msg("user", whole)), null))
        assertFalse("shortened on the phone", MissedApprovals.says(row(hermes.toolResultMsg("c", "terminal", whole), "talaria_cut" to JsonPrimitive(9000)), "terminal"))
    }
    /** #22: a browser script's own sentence, only on its own step, and only when nothing ran. */
    @Test fun onlyABrowserScriptsOwnSentenceCounts() {
        val own = "BLOCKED: browser_exec script timed out without user response."
        fun json(vararg p: Pair<String, String>) = JsonObject(p.toMap().mapValues { JsonPrimitive(it.value) }).toString()
        assertTrue(missed("browser_exec", json("error" to own)))
        for (printed in listOf("", own)) assertFalse("a script that ran", missed("browser_exec", json("output" to printed, "error" to own)))
        assertFalse("printed", missed("browser_exec", json("output" to own))); assertFalse("printed whole", missed("browser_exec", json("output" to hermes.heldBrowser(missed = true))))
        for (near in listOf("It said: $own", own.dropLast(1), own.lowercase(), own.replace("browser_exec", "execute_code"), own.replace("timed out", "was withdrawn"), "BLOCKED: browser_exec timed out without user response.", "browser_exec timed out after 120s")) assertFalse(near, missed("browser_exec", json("error" to near)))
        for (other in listOf("terminal", "execute_code", "read_file", "browser_navigate")) assertFalse(other, missed(other, json("error" to own)))
    }
    /** Hermes stores what a browser tool returns inside a block. That block is taken off, for that tool alone, and nothing else is let through by it. */
    @Test fun aBrowserScriptsResultIsReadInsideItsBlock() {
        val own = "BLOCKED: browser_exec script timed out without user response."
        fun json(vararg p: Pair<String, String>) = JsonObject(p.toMap().mapValues { JsonPrimitive(it.value) }).toString()
        fun wrapped(inside: String, source: String = "browser_exec") = app.talaria.links.SampleReply.wrapped(source, inside)
        assertTrue("the fake stores it as Hermes does", hermes.heldBrowser(missed = true).startsWith("<untrusted_tool_result source=\"browser_exec\">\n"))
        assertTrue(missed("browser_exec", wrapped(json("error" to own))))
        assertFalse("denied", missed("browser_exec", wrapped(json("error" to "BLOCKED: browser_exec script denied by user."))))
        for (printed in listOf(own, json("error" to own), "\n\n" + json("error" to own))) assertFalse("printed", missed("browser_exec", wrapped(json("output" to printed))))
        assertFalse("it ran", missed("browser_exec", wrapped(json("output" to "", "error" to own))))
        assertFalse("another tool's block", missed("browser_exec", wrapped(json("error" to own), "browser_navigate")))
        for (tool in listOf("terminal", "execute_code", "browser_navigate")) assertFalse(tool, missed(tool, wrapped(json("error" to own))))
        assertFalse("words, not a result", missed("browser_exec", wrapped(own))); assertFalse("broken off", missed("browser_exec", wrapped(json("error" to own)).dropLast(4)))
        assertFalse("something before it", missed("browser_exec", "x " + wrapped(json("error" to own))))
    }
    private fun rows(vararg o: JsonObject) = o.map { row(it) }
    private fun held(command: String, how: Held, call: String) = hermes.heldRows(command, hermes.heldTerminal(how), "", call).take(2).toTypedArray()

    @Test fun itSaysWhatWasToRun() {
        assertEquals(listOf(Missed("c1", "rm -rf build")), MissedApprovals.of(rows(*held("rm -rf build", Held.Missed, "c1"), hermes.msg("assistant", "Done otherwise."))))
        assertEquals("two of them", listOf("a", "b"), MissedApprovals.of(rows(*held("a", Held.Missed, "c1"), *held("b", Held.Missed, "c2"))).map { it.command })
        assertEquals(emptyList<Missed>(), MissedApprovals.of(rows(*held("a", Held.Denied, "c1"))))
    }
    /** Asked again in the same task and answered: there is nothing left to ask for. */
    @Test fun oneThatWasAnsweredLaterIsNotMissed() {
        for (how in listOf(Held.Allowed, Held.Denied)) assertEquals("$how", emptyList<Missed>(), MissedApprovals.of(rows(*held("rm -rf build", Held.Missed, "c1"), *held("rm -rf build", how, "c2"))))
        assertEquals("another one was", listOf("rm -rf build"), MissedApprovals.of(rows(*held("rm -rf build", Held.Missed, "c1"), *held("ls", Held.Allowed, "c2"))).map { it.command })
    }
    /** Only what writes is a request to write: a look at the same file, or a search in it, answers nothing. */
    @Test fun readingTheFileAfterwardsIsNoAnswer() {
        val path = "/srv/app/AGENTS.md"
        fun step(tool: String, call: String, result: String) = listOf(hermes.toolCallMsg(call, tool, "{\"path\":\"$path\"}"), hermes.toolResultMsg(call, tool, result)).toTypedArray()
        for (writes in listOf("write_file", "patch")) {
            val missed = step(writes, "c1", hermes.heldWrite(missed = true, guarded = true))
            for (looks in listOf("read_file", "search_files", "list_files")) assertEquals("$writes, then $looks", listOf("<write to $path>"), MissedApprovals.of(rows(*missed, *step(looks, "c2", "{\"content\":\"x\"}"))).map { it.command })
            for (again in listOf("write_file", "patch")) assertEquals("$writes, then $again went through", emptyList<Missed>(), MissedApprovals.of(rows(*missed, *step(again, "c2", "{\"bytes_written\":3}"))))
        }
    }
    @Test fun aBrowserScriptIsKnownByItsCode() {
        fun held(missed: Boolean, call: String) = hermes.heldRows("print(page_text())", hermes.heldBrowser(missed), "", call, "browser_exec").take(2).toTypedArray()
        assertEquals(listOf(Missed("c1", "print(page_text())")), MissedApprovals.of(rows(*held(true, "c1"), hermes.msg("assistant", "Skipped."))))
        assertEquals("answered later", emptyList<Missed>(), MissedApprovals.of(rows(*held(true, "c1"), *held(false, "c2"))))
    }
    /** The card is about the last task: one before it that ended without a reply (stopped, failed) keeps its own; words added while it worked are the same task. */
    @Test fun theCardIsAboutTheLastTask() {
        val before = arrayOf(hermes.msg("user", "clean up"), *held("rm -rf build", Held.Missed, "c1"))
        assertEquals(1, MissedApprovals.ofLast(rows(*before)).size)
        assertEquals("another task", emptyList<Missed>(), MissedApprovals.ofLast(rows(*before, hermes.msg("user", "how full is the disk?"), hermes.msg("assistant", "72%"))))
        val added = JsonObject(hermes.msg("user", "[OUT-OF-BAND USER MESSAGE]\nalso the logs") + ("display_kind" to JsonPrimitive("steer")))
        assertEquals("added to it", 1, MissedApprovals.ofLast(rows(*before, added, hermes.msg("assistant", "Done."))).size)
    }
    /** A notice is about the task that finished: an earlier one's missed request isn't said again. */
    @Test fun onlyTheTasksOwnRowsCount() {
        val rows = rows(hermes.msg("user", "clean up"), *held("rm -rf build", Held.Missed, "c1"), hermes.msg("assistant", "Skipped."), hermes.msg("user", "thanks"), hermes.msg("assistant", "Welcome."))
        assertEquals(emptyList<Missed>(), ofTask(rows, "thanks")); assertEquals(1, ofTask(rows.take(4), "clean up").size)
        // What was attached is part of the row, not of the question as the phone has it.
        val file = app.talaria.attach.Attached("a".repeat(32), "n.txt", app.talaria.attach.Attached.Kind.Text, 5)
        val asSent = (((app.talaria.attach.Parts.input("clean up", listOf(file to "words".toByteArray())) as kotlinx.serialization.json.JsonArray)[0] as JsonObject)["content"] as kotlinx.serialization.json.JsonArray).joinToString("\n") { ((it as JsonObject)["text"] as JsonPrimitive).content }
        for (q in listOf(asSent, "clean up\n\n[Image attached at: /srv/x.jpg]\n[screenshot]", "$asSent\n\n[Image attached at: /srv/x.jpg]\n[screenshot]")) assertEquals(q, 1, ofTask(this.rows(hermes.msg("user", q), *held("rm -rf build", Held.Missed, "c1"), hermes.msg("assistant", "Skipped.")), "clean up").size)
        assertEquals("another client's task", emptyList<Missed>(), ofTask(rows.take(4), "something else"))
    }

    private fun ofTask(rows: List<MessageDto>, question: String, reply: String = "", startedAtMs: Long = 0) = MissedApprovals.of(MissedApprovals.taskRows(rows, question, reply, startedAtMs))

    /** #145: another client's task after it, or before what was read, isn't this one's. In doubt it says nothing. */
    @Test fun whatCantBeTiedToTheTaskIsntSaidOfIt() {
        val mine = arrayOf(hermes.msg("user", "clean up"), hermes.msg("assistant", "Done.")); val theirs = arrayOf(hermes.msg("user", "and the logs"), *held("rm -rf logs", Held.Missed, "c1"), hermes.msg("assistant", "Skipped."))
        assertEquals("the next task's", emptyList<Missed>(), ofTask(rows(*mine, *theirs), "clean up", "Done."))
        val long = rows(*held("rm -rf build", Held.Missed, "c1"), hermes.msg("assistant", "Skipped."))
        assertEquals("its question is further up", 1, ofTask(long, "clean up", "Skipped.").size)
        assertEquals("another one's last word", emptyList<Missed>(), ofTask(long, "clean up", "Done.")); assertEquals("nobody saw its reply", emptyList<Missed>(), ofTask(long, "clean up"))
    }

    // ---- #145: questions, as recorded from a real Hermes ----

    private fun asked(outcome: String, vararg q: Pair<String, String>, call: String = "c1") = hermes.askedRows(outcome, *q, call = call).toTypedArray()
    private fun ranOut(vararg o: JsonObject) = MissedQuestions.count(rows(*o))
    @Test fun aQuestionThatRanOutIsKnownByTheAgentsOwnWord() {
        assertEquals(1, ranOut(*asked("timed_out", "Red or blue?" to "unanswered")))
        assertEquals("one of two answered", 1, ranOut(*asked("timed_out", "Red or blue?" to "answered", "How many?" to "unanswered")))
        assertEquals("the second was never shown", 1, ranOut(*asked("timed_out", "Red or blue?" to "unanswered", "How many?" to "unanswered")))
        assertEquals("two steps", 2, ranOut(*asked("timed_out", "a?" to "unanswered"), *asked("timed_out", "b?" to "unanswered", call = "c2")))
        for ((how, status) in listOf("submitted" to "answered", "submitted" to "skipped", "cancelled" to "unanswered", "undelivered" to "unanswered", "something new" to "unanswered", "timed_out" to "answered"))
            assertEquals("$how $status", 0, ranOut(*asked(how, "Red or blue?" to status)))
    }
    @Test fun aQuestionAskedAgainCountsOnceAndNotOnceItWasAnswered() {
        val first = asked("timed_out", "Red or blue?" to "unanswered")
        assertEquals(1, ranOut(*first, *asked("timed_out", "Red or blue?" to "unanswered", call = "c2")))
        for (status in listOf("answered", "skipped")) assertEquals(status, 0, ranOut(*first, *asked("submitted", "Red or blue?" to status, call = "c2")))
        assertEquals("another one was answered", 1, ranOut(*first, *asked("submitted", "How many?" to "answered", call = "c2")))
    }
    @Test fun theSameWordsInSomethingElseAreNoQuestion() {
        val whole = hermes.askedResult("timed_out", "Red or blue?" to "unanswered")
        assertTrue(MissedQuestions.says(result("clarify", whole), "clarify"))
        for (t in listOf("terminal", "read_file", "execute_code")) assertFalse(t, MissedQuestions.says(result(t, whole), t))
        assertEquals("printed", 0, ranOut(*hermes.heldRows("cat x", hermes.heldTerminal(Held.Allowed, whole), whole).toTypedArray()))
        for (odd in listOf("timed_out", whole.dropLast(2), "{\"outcome\":\"timed_out\"}", "{\"error\":\"timed_out\"}", "{\"responses\":[],\"outcome\":\"timed_out\"}", "{\"responses\":\"x\",\"outcome\":\"timed_out\"}")) assertFalse(odd, MissedQuestions.says(result("clarify", odd), "clarify"))
        assertFalse("shortened on the phone", MissedQuestions.says(row(hermes.toolResultMsg("c", "clarify", whole), "talaria_cut" to JsonPrimitive(9000)), "clarify"))
    }
    /** The saved chat says it under the step, in the words the live one has. */
    @Test fun theSavedChatSaysThatAQuestionRanOut() {
        fun log(how: String, status: String) = Transcript.turns(rows(hermes.msg("user", "go"), *asked(how, "Red or blue?" to status), hermes.msg("assistant", "Done."))).single().log
        assertEquals(listOf("Timed out, no answer"), log("timed_out", "unanswered").filterIsInstance<app.talaria.run.LogItem.You>().map { it.text })
        assertTrue(log("submitted", "answered").none { it is app.talaria.run.LogItem.You }); assertTrue(log("cancelled", "unanswered").none { it is app.talaria.run.LogItem.You })
    }
}

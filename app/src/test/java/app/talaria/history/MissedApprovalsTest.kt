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
        for (t in listOf("write_file", "patch")) for (g in listOf(true, false)) assertTrue("$t $g", missed(t, hermes.heldWrite(missed = true, guarded = g)))
    }
    @Test fun deniedStoppedOrAllowedIsNotMissed() {
        for (how in listOf(Held.Denied, Held.Withdrawn, Held.Allowed)) assertFalse("$how", missed("terminal", hermes.heldTerminal(how)))
        assertFalse(missed("execute_code", hermes.heldScript(missed = false)))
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
        assertEquals(emptyList<Missed>(), MissedApprovals.ofTask(rows, "thanks")); assertEquals(1, MissedApprovals.ofTask(rows.take(4), "clean up").size)
        // What was attached is part of the row, not of the question as the phone has it.
        val file = app.talaria.attach.Attached("a".repeat(32), "n.txt", app.talaria.attach.Attached.Kind.Text, 5)
        val asSent = (((app.talaria.attach.Parts.input("clean up", listOf(file to "words".toByteArray())) as kotlinx.serialization.json.JsonArray)[0] as JsonObject)["content"] as kotlinx.serialization.json.JsonArray).joinToString("\n") { ((it as JsonObject)["text"] as JsonPrimitive).content }
        for (q in listOf(asSent, "clean up\n\n[Image attached at: /srv/x.jpg]\n[screenshot]", "$asSent\n\n[Image attached at: /srv/x.jpg]\n[screenshot]")) assertEquals(q, 1, MissedApprovals.ofTask(this.rows(hermes.msg("user", q), *held("rm -rf build", Held.Missed, "c1"), hermes.msg("assistant", "Skipped.")), "clean up").size)
        assertEquals("another client's task", emptyList<Missed>(), MissedApprovals.ofTask(rows.take(4), "something else"))
    }
}

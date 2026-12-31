package app.talaria.ui

import app.talaria.api.Prompt
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.data.Ending
import app.talaria.run.Conn
import app.talaria.run.LogItem
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import app.talaria.run.Why
import app.talaria.run.endingOf
import app.talaria.run.firstLine
import app.talaria.ui.chat.failedReason
import app.talaria.ui.list.ChatRow
import app.talaria.ui.list.Doing
import app.talaria.ui.list.NowGroup
import app.talaria.ui.list.NowOrder
import app.talaria.ui.list.Placed
import app.talaria.ui.list.RowLine
import app.talaria.ui.list.Section
import app.talaria.ui.list.place
import app.talaria.ui.list.rowLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** #193: which chats NOW gathers and in what order, when that order may change, and what a row says of its task. */
class NowTest {
    private val now = System.currentTimeMillis()
    private val agent = AgentConfig("a", "Cloud", "http://10.0.0.1:8642", 0xFF5EEAD4)
    private fun chat(id: String, ago: Int = 0, pinned: Boolean = false) = ChatRow(agent, SessionDto(id, title = id, last_active = now / 1000.0 - ago, pinned = pinned))
    private fun works(started: Long) = RunUi("l$started", "a", "s", runId = "r", userText = "x", phase = RunPhase.Running, startedAtMs = started)
    private fun asks(at: Long, kind: Prompt.Kind = Prompt.Kind.Approval) = works(1).copy(phase = if (kind == Prompt.Kind.Approval) RunPhase.WaitingApproval else RunPhase.WaitingAnswer,
        prompts = listOf(Prompt(kind, "p", 1, command = "systemctl restart nginx", description = "Restart nginx", question = "Which\ndrive?", receivedAtMs = at)))
    private fun ended(how: Ending.How, ago: Long, line: String? = null) = Ending(how, now - ago, line)
    private val hour = 3_600_000L

    @Test fun whoWaitsComesFirstThenWhatFailedWhatFinishedAndWhatWorks() {
        val doing = mapOf(
            "worksNew" to Doing(works(500)), "worksOld" to Doing(works(100)),
            "asksLate" to Doing(asks(900)), "asksEarly" to Doing(asks(800)),
            "doneOld" to Doing(ending = ended(Ending.How.Finished, 5 * hour)), "stopped" to Doing(ending = ended(Ending.How.Stopped, 2 * hour)), "doneNew" to Doing(ending = ended(Ending.How.Finished, hour)),
            "failed" to Doing(ending = ended(Ending.How.Failed, 3 * hour)), "lost" to Doing(works(now - 2 * hour).copy(phase = RunPhase.Unknown)),
        )
        val quiet = listOf(chat("quiet", ago = 3 * 86_400), chat("pin", ago = 3 * 86_400, pinned = true), chat("worksPinned", pinned = true))
        val all = doing.keys.map { chat(it) } + quiet
        val list = place(all, { doing[it.session.id] ?: if (it.session.id == "worksPinned") Doing(works(700)) else Doing() }, now)
        assertEquals(listOf("asksEarly", "asksLate", "lost", "failed", "doneNew", "stopped", "doneOld", "worksOld", "worksNew", "worksPinned", "pin", "quiet"), list.map { it.row.session.id })
        assertEquals(listOf(Section.Now, Section.Pinned, Section.Earlier), list.map { it.section }.distinct())
        assertEquals("each once", list.size, list.distinctBy { it.key }.size)
    }

    @Test fun whatEndedADayAgoIsOldNews() {
        assertEquals(NowGroup.Finished, Doing(ending = ended(Ending.How.Finished, 24 * hour - 1)).now(now)!!.first)
        assertNull(Doing(ending = ended(Ending.How.Finished, 24 * hour)).now(now))
        assertEquals("its words stay", "Finished", rowLine(Doing(ending = ended(Ending.How.Finished, 30 * hour)), "Cloud")!!.state)
        assertNull("only marked unread by hand", Doing().now(now)); assertNull(rowLine(Doing(), "Cloud"))
        assertEquals("a new task counts, not how the last one ended", NowGroup.Working, Doing(works(5), ended(Ending.How.Finished, 1)).now(now)!!.first)
    }

    /** What it does in between, or a connection that comes and goes, is no reason to move. */
    @Test fun onlyAStartAQuestionOrAnEndMovesARow() {
        val w = works(100); val at = Doing(w).now(now)
        for (other in listOf(w.copy(statusTool = "terminal"), w.copy(conn = Conn.Reconnecting), w.copy(answer = "Hel"), w.copy(phase = RunPhase.Finishing, outcome = RunPhase.Done), w.copy(stopping = true)))
            assertEquals(at, Doing(other).now(now))
        assertEquals(Doing(asks(9)).now(now), Doing(asks(9).copy(conn = Conn.Reconnecting)).now(now))
    }

    private fun List<Placed>.ids() = map { it.row.session.id }
    @Test fun heldTheOrderStaysWhateverIsKnown() {
        val order = NowOrder(); val a = chat("a"); val b = chat("b", 5); val c = chat("c", 10); val old = chat("old", 3 * 86_400)
        val before = place(listOf(a, b, c), { Doing() }, now); order.shown(before, "all")
        val after = place(listOf(chat("new"), a, c, old), { if (it.key == c.key) Doing(works(1)) else Doing() }, now)
        assertEquals(listOf("c", "new", "a", "old"), after.ids())
        val held = order.of(after, "all", held = true)
        assertEquals("b is gone; what comes in above waits, what is further down than all doesn't", listOf("a", "c", "old"), held.ids())
        assertEquals("one the list doesn't reach any more, as newer ones came, isn't gone", listOf("a", "b", "c", "old"), order.of(after, "all", held = true, loaded = { b.takeIf { r -> r.key == it } }).ids())
        assertEquals("c still stands where it stood", Section.Today, held[1].section)
        assertEquals(after, order.of(after, "all", held = false)); assertEquals("another filter is asked for by the owner", after, order.of(after, "Cloud", held = true))
        order.shown(place(listOf(a, old), { Doing() }, now), "all")
        assertEquals("new, last of all but among today's: not under an older one", listOf("a", "old"),
            order.of(place(listOf(old, a, chat("late", 20)), { if (it.key == old.key) Doing(works(1)) else Doing() }, now), "all", held = true).ids())
        assertEquals("the first list comes at once", after.ids(), NowOrder().also { it.shown(emptyList(), "all") }.of(after, "all", held = true).ids())
    }

    @Test fun aRowSaysWhatHappenedAndTheMostUsefulThingKnown() {
        fun says(d: Doing) = rowLine(d, "Cloud")!!.let { it.kind to listOfNotNull(it.state, it.detail).joinToString(" · ") }
        assertEquals(RowLine.Kind.Asks to "Needs your approval · Restart nginx", says(Doing(asks(1))))
        assertEquals("no description: the command", "Needs your approval · systemctl restart nginx", says(Doing(asks(1).let { it.copy(prompts = it.prompts.map { p -> p.copy(description = "") }) })).second)
        assertEquals(RowLine.Kind.Asks to "Has a question · Which drive?", says(Doing(asks(1, Prompt.Kind.Clarify))))
        assertEquals("not known to be open still", RowLine.Kind.Asks to "Needed your approval when last seen", says(Doing(asks(1).copy(conn = Conn.Reconnecting))))
        assertEquals(RowLine.Kind.Works to "Reconnecting…", says(Doing(works(1).copy(conn = Conn.Reconnecting))))
        assertEquals("Working · Thinking…", says(Doing(works(1))).second)
        val ran = LogItem.Tool("1", "terminal", "tailscale status", StepStatus.Ok)
        assertEquals("the last thing it did", "Working · Ran tailscale status", says(Doing(works(1).copy(log = listOf(ran)))).second)
        assertEquals("Working · Getting the reply…", says(Doing(works(1).copy(log = listOf(ran), phase = RunPhase.Finishing, outcome = RunPhase.Done))).second)
        assertEquals(RowLine.Kind.Failed to "Couldn't finish · Cloud restarted mid-task", says(Doing(works(1).copy(phase = RunPhase.Unknown))))
        assertEquals(RowLine.Kind.Failed to "Couldn't finish · The model isn't answering", says(Doing(ending = ended(Ending.How.Failed, 1, "The model isn't answering"))))
        assertEquals("nobody saw it", RowLine.Kind.Finished to "Finished", says(Doing(ending = ended(Ending.How.Finished, 1))))
        assertEquals(RowLine.Kind.Stopped to "Stopped", says(Doing(ending = ended(Ending.How.Stopped, 1, "never said"))))
    }

    @Test fun howItEndedIsToldApart() {
        val s = works(1).copy(endedAtMs = 42)
        fun of(r: RunUi) = endingOf(r, 99) { failedReason(it, "Cloud") }
        assertEquals(Ending(Ending.How.Finished, 42, "All good."), of(s.copy(outcome = RunPhase.Done, output = "All good.\n\nMore.")))
        assertEquals(Ending(Ending.How.Stopped, 42), of(s.copy(outcome = RunPhase.Cancelled, answer = "Half a")))
        assertEquals("nobody saw it end: no words", Ending(Ending.How.Finished, 42), of(s.copy(outcome = RunPhase.Done, expired = true, answer = "Half a")))
        assertEquals(Ending(Ending.How.Failed, 42, "The model isn't answering"), of(s.copy(outcome = RunPhase.Failed, error = RunError.Failed("x", Why.Down))))
        assertEquals("It reached its limit of 90 rounds of work before it could finish", of(s.copy(outcome = RunPhase.Failed, error = RunError.Unfinished("max_iterations_reached(90/90)"), output = "So far")).line)
        assertEquals("nothing known: nothing made up", Ending(Ending.How.Failed, 99), of(s.copy(outcome = RunPhase.Failed, endedAtMs = null, error = RunError.Failed(null))))
    }

    @Test fun aReplysFirstLineIsPlainWords() {
        assertEquals("/var is 91% full", firstLine("\n## **/var** is 91% full\n\nMore."))
        assertEquals("Moved the guide and df -h", firstLine("---\n\n- Moved [the guide](https://example.com/x) and `df -h`"))
        assertEquals("not the fence, what is in it", "du -sh", firstLine("```sh\ndu -sh\n```"))
        assertEquals("1. Do it", "Do it", firstLine("1. Do it")); assertNull(firstLine("---\n\n***\n")); assertNull(firstLine(""))
        val long = firstLine("word ".repeat(200))!!; assertTrue("$long", long.length <= 160)
        assertFalse("nothing that turns the text around", '‮' in firstLine("a ‮b c")!!)
    }

    // ---- #145: what the owner missed ----

    @Test fun whatWasMissedStandsBetweenWhatFailedAndWhatFinished() {
        fun missed(ago: Long, a: Int, q: Int = 0, how: Ending.How = Ending.How.Finished) = Doing(ending = ended(how, ago, "Left as it was").copy(approvals = a, questions = q))
        val doing = mapOf("done" to Doing(ending = ended(Ending.How.Finished, 1)), "missedOld" to missed(9 * hour, 1), "missedNew" to missed(2 * hour, 0, 1), "failed" to Doing(ending = ended(Ending.How.Failed, 20 * hour)), "asks" to Doing(asks(9)), "works" to Doing(works(5)))
        assertEquals(listOf("asks", "failed", "missedNew", "missedOld", "done", "works"), place(doing.keys.map { chat(it) }, { doing.getValue(it.session.id) }, now).map { it.row.session.id })
        fun says(d: Doing) = rowLine(d, "Cloud")!!.let { it.kind to listOfNotNull(it.state, it.detail).joinToString(" · ") }
        for ((d, words) in listOf(missed(1, 1) to "You missed an approval", missed(1, 2) to "You missed 2 approvals", missed(1, 0, 1) to "You missed a question", missed(1, 0, 3) to "You missed 3 questions", missed(1, 1, 1) to "You missed 2 requests"))
            assertEquals(RowLine.Kind.Missed to "$words · Left as it was", says(d))
        assertEquals("that it failed or was stopped comes first", listOf(RowLine.Kind.Failed, RowLine.Kind.Stopped), listOf(Ending.How.Failed, Ending.How.Stopped).map { says(missed(1, 1, 1, it)).first })
        assertNull("old news after a day", missed(24 * hour, 1).now(now)); assertEquals("its words stay", "You missed an approval · Left as it was", says(missed(30 * hour, 1)).second)
    }

    @Test fun onlyTheAgentsOwnRecordSaysThatSomethingWasMissed() = app.talaria.fake.FakeHermes().use { f ->
        var id = 0
        fun rows(vararg o: kotlinx.serialization.json.JsonObject) = o.map { app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.MessageDto.serializer(), kotlinx.serialization.json.JsonObject(mapOf("id" to kotlinx.serialization.json.JsonPrimitive(++id)) + it)) }
        val held = f.heldRows("rm -rf build", f.heldTerminal(app.talaria.fake.FakeHermes.Held.Missed), "Skipped.")
        val all = rows(f.msg("user", "x"), *f.askedRows("timed_out", "Which?" to "unanswered").toTypedArray(), *held.toTypedArray())
        val s = works(1).copy(endedAtMs = 42, outcome = RunPhase.Done, output = "Skipped.", transcript = all)
        fun of(r: RunUi) = endingOf(r, 99) { null }.let { listOf(it.approvals, it.questions) }
        assertEquals(listOf(1, 1), of(s)); assertEquals("its end wasn't seen, its history was", listOf(1, 1), of(s.copy(expired = true, output = null)))
        assertEquals("history not read", listOf(0, 0), of(s.copy(transcript = null)))
        assertEquals("the phone's own guess counts for nothing", listOf(0, 0), of(s.copy(transcript = null, log = listOf(LogItem.You("y", "Timed out, not run")))))
        assertEquals("stopped", listOf(0, 0), of(s.copy(outcome = RunPhase.Cancelled))); assertEquals("failed", listOf(0, 0), of(s.copy(outcome = RunPhase.Failed, error = RunError.Failed("x"))))
        assertEquals("its question isn't among them and nobody saw its reply", listOf(0, 0), of(s.copy(expired = true, output = null, transcript = all.drop(1))))
    }

    // ---- #145: the same words asked more than once in a chat ("continue") ----
    private val t0 = 1_800_000_000.0
    private fun app.talaria.fake.FakeHermes.missedAt(at: Double) = (listOf(msg("user", "continue")) + heldRows("rm -rf build", heldTerminal(app.talaria.fake.FakeHermes.Held.Missed), "Skipped.")).mapIndexed { i, r -> (at + i) to r }.toTypedArray()
    private fun again(vararg o: Pair<Double, JsonObject>, change: RunUi.() -> RunUi = { this }): Int {
        val rows = o.mapIndexed { i, (at, r) -> app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.MessageDto.serializer(), JsonObject(mapOf("id" to JsonPrimitive(i + 1), "timestamp" to JsonPrimitive(at)) + r)) }
        val start = (t0 * 1000).toLong()
        return endingOf(works(start).copy(userText = "continue", endedAtMs = start + 60_000, outcome = RunPhase.Done, output = "All fine.", transcript = rows).change(), 99) { null }.approvals
    }
    @Test fun aMissedRequestIsItsOwnTasksAlsoWhenTheWordsAreTheSame() = app.talaria.fake.FakeHermes().use { f ->
        val lost: RunUi.() -> RunUi = { copy(expired = true, output = null) }
        val mine = arrayOf(t0 to f.msg("user", "continue"), t0 + 5 to f.msg("assistant", "All fine."))
        assertEquals("its own", 1, again(*f.missedAt(t0))); assertEquals("its own, its end not seen", 1, again(*f.missedAt(t0), change = lost))
        assertEquals("a later one", 0, again(*mine, *f.missedAt(t0 + 1800))); assertEquals("a later one, its end not seen", 0, again(*mine, *f.missedAt(t0 + 1800), change = lost))
        assertEquals("an earlier one, mine isn't there yet", 0, again(*f.missedAt(t0 - 36_000))); assertEquals("an earlier one, mine was lost", 0, again(*f.missedAt(t0 - 36_000), change = lost))
        assertEquals("a later one, mine was lost", 0, again(*f.missedAt(t0 + 1800), change = lost))
        assertEquals("a moment before mine, which isn't told apart", 0, again(*f.missedAt(t0 - 60), t0 + 1 to f.msg("user", "continue"), change = lost))
        assertEquals("the second of two by its own reply", 1, again(t0 - 60 to f.msg("user", "continue"), t0 - 50 to f.msg("assistant", "Half."), *f.missedAt(t0)) { copy(output = "Skipped.") })
    }

    private fun long(f: app.talaria.fake.FakeHermes, at: Double) = arrayOf(at to f.toolCallMsg("own", "terminal", "{\"command\": \"ls\"}"), at + 1 to f.toolResultMsg("own", "terminal", "ok"), at + 2 to f.msg("assistant", "All fine."))
    @Test fun norWhenItsOwnQuestionIsAboveWhatWasRead() = app.talaria.fake.FakeHermes().use { f ->
        assertEquals(0, again(*long(f, t0 + 100), *f.missedAt(t0 + 1800)))
    }
    @Test fun anOrdinaryMissIsStillSaid() = app.talaria.fake.FakeHermes().use { f ->
        assertEquals("sent an hour after the tap, end seen", 1, again(*f.missedAt(t0 + 3600)) { copy(output = "Skipped.", sentAtMs = ((t0 + 3600) * 1000).toLong()) })
        assertEquals("sent an hour after the tap, end not seen", 1, again(*f.missedAt(t0 + 3600)) { copy(expired = true, output = null, sentAtMs = ((t0 + 3600) * 1000).toLong()) })
        assertEquals("queued behind the same words", 1, again(t0 - 60 to f.msg("user", "continue"), t0 - 1 to f.msg("assistant", "Half."), *f.missedAt(t0 + 1)) { copy(output = "**Skipped**.") })
        val retried = arrayOf(t0 - 500 to f.msg("user", "before"), t0 - 499 to f.msg("assistant", "Yes."), t0 to f.msg("user", "continue"), *f.missedAt(t0 + 20))
        assertEquals("tried again by itself", 1, again(*retried) { copy(output = "Skipped.", deferredAttempts = 1, deferredBoundary = transcript!![1].key, sentAtMs = ((t0 + 20) * 1000).toLong()) })
        assertEquals("tried again by itself, end not seen", 1, again(*retried) { copy(expired = true, output = null, deferredAttempts = 1, deferredBoundary = transcript!![1].key, sentAtMs = ((t0 + 20) * 1000).toLong()) })
        assertEquals("question above the page, its own", 1, again(*f.missedAt(t0 + 100).drop(1).toTypedArray()) { copy(output = "Skipped.") })
        assertEquals("another question after it", 1, again(*f.missedAt(t0), t0 + 900 to f.msg("user", "thanks"), t0 + 901 to f.msg("assistant", "Welcome.")) { copy(output = "Skipped.") })
        assertEquals("the same words again after it", 1, again(*f.missedAt(t0), t0 + 900 to f.msg("user", "continue"), t0 + 901 to f.msg("assistant", "Welcome.")) { copy(output = "Skipped.") })
        assertEquals("no rows", 0, again())
        val none = f.missedAt(t0).map { it.second }.mapIndexed { i, r -> app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.MessageDto.serializer(), JsonObject(mapOf("id" to JsonPrimitive(i + 1)) + r)) }
        val s = works((t0 * 1000).toLong()).copy(userText = "continue", outcome = RunPhase.Done, output = "Skipped.", transcript = none)
        assertEquals("no times", 1, endingOf(s, 9) { null }.approvals); assertEquals("no times, end not seen", 1, endingOf(s.copy(expired = true, output = null), 9) { null }.approvals)
        assertEquals("no times, twice", 1, endingOf(s.copy(transcript = none + none), 9) { null }.approvals)
    }
}

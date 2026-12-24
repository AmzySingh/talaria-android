package app.talaria.run

import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Tasks followed for long: quiet spells, sleep, dropped streams, a Stop that couldn't be delivered, times, and what was lost on the way. */
class LongTaskTest {
    private val fake = FakeHermes()
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp().newBuilder().readTimeout(5, TimeUnit.SECONDS).build())
    private val clock = TestHost()
    /** The phone's running clock, moved on as after a sleep. */
    @Volatile private var slept = 0L
    private val host = object : RunHost by clock { override fun boot() = Boot("", System.nanoTime() / 1_000_000 + slept) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fast = Timing(
        sendBackoffMs = listOf(50, 100, 150), reconnectBackoffMs = listOf(50, 100, 150, 200, 250), pollMs = 100, unknownPollMs = 150,
        unreachableAfterMs = 800, caughtUpShowMs = 100, caughtUpSettleMs = 20, restartWaitMs = 4_000, backgroundGiveUpMs = 700, steadyMs = 300,
        answerGapsMs = listOf(50), endedGapsMs = listOf(50), confirmGapsMs = listOf(50),
    )
    private val seen = CopyOnWriteArrayList<RunUi>()

    @After fun tearDown() { scope.cancel(); fake.close() }

    private fun tracker(ui: RunUi = RunUi("local-1", "agent-1", fake.newSession("Disks").id, userText = "Check the disks", startedAtMs = System.currentTimeMillis()), timing: Timing = fast) =
        RunTracker(ui, { client }, host, scope, timing).also { t -> scope.launch { t.state.collect { seen += it } } }
    private fun RunTracker.await(what: String, timeoutMs: Long = 8000, cond: (RunUi) -> Boolean): RunUi = runBlocking {
        try { withTimeout(timeoutMs) { state.first { cond(it) } } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("not in time: $what; ${state.value}") }
    }
    /** A task the agent is working on, followed, with its first word in. */
    private fun followed(timing: Timing = fast): Pair<RunTracker, FakeHermes.Run> {
        val t = tracker(timing = timing); t.startSend(); t.await("the run") { it.runId != null }
        val run = fake.latestRun(); run.delta("x"); t.await("a word") { it.answer == "x" }
        return t to run
    }
    /** A task begun [agoMs] ago that the app lost sight of (it was closed): nothing follows it yet. */
    private fun left(agoMs: Long): Pair<RunUi, FakeHermes.Run> {
        val t = tracker(); t.startSend(); val s = t.await("the run") { it.runId != null }; t.cancel(); seen.clear()
        return RunUi("local-2", "agent-1", s.sessionId, runId = s.runId, userText = s.userText, phase = RunPhase.Running, startedAtMs = System.currentTimeMillis() - agoMs, unseen = true) to fake.latestRun()
    }
    private fun reopened(t: RunTracker) = t.await("the stream again") { it.conn != Conn.Reconnecting }

    // ---- RUN-1: a quiet stream that stays open isn't a lost one ----

    @Test fun aQuietTaskWhoseStreamDropsNowAndThenIsNotGivenUpInTheBackground() {
        val (t, run) = followed()
        clock.visible.value = false
        repeat(6) { fake.dropAllConnections(); t.await("lost") { it.conn == Conn.Reconnecting }; reopened(t); Thread.sleep(600) } // open and quiet meanwhile; more often than the tries a lost agent gets
        assertTrue("never given up", seen.none { it.parked })
        run.finish(output = "x")
        t.await("the end") { it.synced }
    }

    @Test fun aQuietTaskWhoseStreamDropsNowAndThenIsNeverUnreachable() {
        val (t, run) = followed()
        repeat(3) { fake.dropAllConnections(); t.await("lost") { it.conn == Conn.Reconnecting }; reopened(t); Thread.sleep(600) }
        assertTrue("the agent was there all the time", seen.none { it.error == RunError.Unreachable })
        run.finish(output = "x")
        t.await("the end") { it.synced }
    }

    /** As before: a stream that opens and is closed again at once is no sign of life. */
    @Test fun aStreamThatOpensAndClosesAtOnceIsStillGivenUp() {
        val (t, _) = followed()
        clock.visible.value = false
        val end = System.currentTimeMillis() + 8_000
        while (!t.state.value.parked) { assertTrue("never given up", System.currentTimeMillis() < end); fake.dropAllConnections(); Thread.sleep(20) }
    }

    /** The phone slept for longer than the give-up time, its agent already lost before: what failed then doesn't count, it is tried a few times again. */
    @Test fun asleepForLongItTriesAgainBeforeGivingUp() {
        val (t, run) = followed(fast.copy(backgroundGiveUpMs = 15 * 60_000))
        clock.visible.value = false; fake.reachable = false; fake.dropAllConnections()
        t.await("lost") { it.conn == Conn.Reconnecting }
        Thread.sleep(1_500) // seven or so tries, the pauses adding up to 500 ms for the first four
        slept = 20 * 60_000
        Thread.sleep(400); fake.reachable = true // the network is back a moment after the phone woke
        t.await("the stream again") { it.conn != Conn.Reconnecting && !it.parked }
        assertTrue("not given up on waking", seen.none { it.parked })
        run.finish(output = "x")
        t.await("the end") { it.synced }
    }

    // ---- RUN-5: a Stop nobody could be told about isn't dropped ----

    @Test fun aStopKeptOverARestartIsCarriedOutOnceTheAgentIsReached() {
        val (ui, run) = left(60_000)
        fake.reachable = false
        val t = tracker(ui); t.startFollow(stop = true)
        Thread.sleep(1_000)
        assertTrue("still said to be stopping", t.state.value.stopping)
        fake.reachable = true
        assertEquals(RunPhase.Cancelled, t.await("stopped") { it.synced }.outcome)
        assertEquals("cancelled", run.status)
    }

    @Test fun aStopTappedWhileSendingIsCarriedOutOnceTheAgentIsReached() {
        fake.runPostDelayMs = 400
        fake.onRunStarted = { fake.reachable = false }
        val t = tracker(); t.startSend()
        Thread.sleep(100)
        assertEquals(RunTracker.Result.Ok, runBlocking { t.stop() })
        t.await("accepted") { it.runId != null }
        fake.dropAllConnections()
        Thread.sleep(1_000)
        fake.reachable = true
        assertEquals(RunPhase.Cancelled, t.await("stopped") { it.synced }.outcome)
    }

    /** Only Hermes's own refusal ends the order: a page from something in between, an error or no JSON proves nothing. */
    @Test fun aKeptStopIsTriedAgainAfterAnswersThatProveNothing() {
        val (ui, run) = left(60_000)
        fake.stopAnswers += listOf(404, 500, 200, 401)
        val t = tracker(ui); t.startFollow(stop = true)
        assertEquals(RunPhase.Cancelled, t.await("stopped") { it.synced }.outcome)
        assertEquals("cancelled", run.status)
    }

    @Test fun aKeptStopThatNeverGoesThroughIsSaid() {
        val (ui, run) = left(60_000)
        fake.stopAlways = 500
        val t = tracker(ui); t.startFollow(stop = true)
        val s = t.await("said", 12_000) { s -> s.log.any { it is LogItem.You && it.text == "Stop didn't go through. Tap Stop to try again." } }
        assertFalse("the button is there again", s.stopping); assertFalse(t.stopOrdered)
        val asked = stops(); Thread.sleep(700); assertEquals("not tried for ever", asked, stops())
        fake.stopAlways = null
        assertEquals("the owner's own tap still works", RunTracker.Result.Ok, runBlocking { t.stop() })
        t.await("stopped") { it.synced }; assertEquals("cancelled", run.status)
    }

    @Test fun aKeptStopWaitsAsLongAsTheAgentAsks() {
        val (ui, run) = left(60_000)
        run.streamGone = true; fake.stopAlways = 503 // followed by status checks, each a sign that the agent is there
        val t = tracker(ui); t.startFollow(stop = true)
        Thread.sleep(900)
        assertEquals("Retry-After: 1", 1, stops()); assertTrue(t.state.value.stopping)
        fake.stopAlways = null
        assertEquals(RunPhase.Cancelled, t.await("stopped") { it.synced }.outcome)
    }
    private fun stops() = fake.requests.count { it.method == "POST" && it.path.endsWith("/stop") }

    /** "Cancel" on an automatic retry the agent has just taken: nobody waits for that Stop either. */
    @Test fun cancelOnARetryIsNotLostWhenTheAgentCantBeReached() {
        fake.onRunStarted = { r -> if (fake.runs.size == 1) Thread { Thread.sleep(50); r.finish("failed", output = COMPRESSING, usage = null, transcript = emptyList(), partial = true) }.start() }
        val t = tracker(timing = fast.copy(compressRetryMs = listOf(50, 50))); t.startSend()
        val first = t.await("the first") { it.runId != null }.runId
        t.await("the retry") { it.runId != null && it.runId != first }
        val run = fake.runs[t.state.value.runId]!!
        fake.reachable = false; fake.dropAllConnections()
        t.cancelRetry()
        Thread.sleep(1_500)
        assertTrue("still said to be stopping", t.state.value.stopping)
        fake.reachable = true
        assertEquals(RunPhase.Cancelled, t.await("stopped") { it.synced }.outcome)
        assertEquals("cancelled", run.status); assertEquals("no other task", 2, fake.runs.size)
    }

    // ---- RUN-6: times of a task whose end is read later ----

    private fun FakeHermes.Run.at(name: String, ms: Long, fields: kotlinx.serialization.json.JsonObject = buildJsonObject {}) =
        emit(name, buildJsonObject { fields.forEach { (k, v) -> put(k, v) }; put("timestamp", (ms + fake.clockAheadMs) / 1000.0) })

    private fun workedFor2Minutes() {
        val (ui, run) = left(8 * 3_600_000)
        val began = ui.startedAtMs
        run.at("run.started", began)
        run.at("message.delta", began + 60_000, buildJsonObject { put("delta", "All fine.") })
        run.at("run.completed", began + 120_000, buildJsonObject { put("output", "All fine.") })
        run.status = "completed"; run.terminal = true; run.output = "All fine."
        with(fake) { sessions[run.sessionId]!!.addMessage(msg("assistant", "All fine.")) }
        val t = tracker(ui); t.startFollow()
        val s = t.await("the end") { it.synced }
        assertEquals("worked for two minutes", 120_000.0, (s.endedAtMs!! - s.startedAtMs).toDouble(), 2_500.0)
        assertEquals("first words after one", 60_000.0, (s.firstTextAtMs!! - s.startedAtMs).toDouble(), 2_500.0)
    }

    @Test fun aTaskThatEndedHoursAgoWorkedAsLongAsItDid() = workedFor2Minutes()
    @Test fun alsoWhenTheAgentsClockIsMinutesAhead() { fake.clockAheadMs = 5 * 60_000; workedFor2Minutes() }
    @Test fun alsoWhenTheAgentsClockIsMinutesBehind() { fake.clockAheadMs = -5 * 60_000L; workedFor2Minutes() }

    private fun answeredAfter(seconds: Int): RunUi {
        val (ui, run) = left(3_700_000)
        val asked = System.currentTimeMillis() - 3_600_000
        run.at("approval.request", asked, buildJsonObject { put("kind", "approval"); put("prompt_id", "p1"); put("execution_generation", 1); put("command", "ls"); put("timeout_s", 60) })
        run.at("approval.settled", asked + seconds * 1000L, buildJsonObject { put("prompt_id", "p1"); put("execution_generation", 1) })
        run.delta("Going on.")
        val t = tracker(ui); t.startFollow()
        return t.await("read again") { it.answer == "Going on." }
    }
    @Test fun anApprovalAnsweredInTimeIsNotSaidToHaveTimedOutWhenReadAnHourLater() =
        assertTrue(answeredAfter(5).log.none { it is LogItem.You && "Timed out" in it.text })
    @Test fun oneThatDidTimeOutStillIs() =
        assertTrue(answeredAfter(60).log.any { it is LogItem.You && "Timed out" in it.text })

    // ---- RUN-9: an answered approval doesn't come back ----

    @Test fun aStatusReadBeforeTheAnswerDoesNotBringTheApprovalBack() {
        val (t, run) = followed()
        run.streamGone = true; fake.dropAllConnections()
        t.await("status checks") { it.polling }
        run.approval("p1", "ls", "List")
        val p = t.await("the approval") { it.approval != null }.approval!!
        val hold = CountDownLatch(1)
        run.statusHeld.set(hold)
        val end = System.currentTimeMillis() + 5_000
        while (run.statusHeld.get() != null) { assertTrue(System.currentTimeMillis() < end); Thread.sleep(5) } // read, still listing it
        assertEquals(RunTracker.Result.Ok, runBlocking { t.approve(p, "once") })
        Thread.sleep(100); seen.clear()
        hold.countDown()
        Thread.sleep(500)
        assertTrue("it came back", seen.none { it.prompts.isNotEmpty() || it.phase == RunPhase.WaitingApproval } && t.state.value.prompts.isEmpty())
        run.approval("p2", "df", "Another")
        assertEquals("p2", t.await("the next one") { it.approval != null }.approval!!.id)
    }

    // ---- RUN-2: part of the stream is gone, the rest is still followed ----

    /** The phone was away while the agent did more than Hermes keeps; it is back. */
    private fun missedMuch(open: (RunTracker, FakeHermes.Run) -> Unit = { _, _ -> }, before: (FakeHermes.Run) -> Unit = {}): Pair<RunTracker, FakeHermes.Run> {
        fake.backlogLimit = 5
        val (t, run) = followed()
        open(t, run)
        fake.reachable = false; fake.dropAllConnections()
        t.await("lost") { it.conn == Conn.Reconnecting }
        before(run)
        repeat(10) { i -> run.toolStart("c$i", "terminal", "step $i"); run.toolDone("c$i", "terminal") }
        fake.reachable = true
        t.await("back") { it.historyIncomplete }
        return t to run
    }

    @Test fun afterALostPartNewStepsAndWordsStillShow() {
        val (t, run) = missedMuch()
        run.toolStart("late", "terminal", "uptime")
        t.await("the new step") { s -> s.log.any { it is LogItem.Tool && it.label == "uptime" } }
        run.toolDone("late", "terminal"); run.delta("Nearly there.")
        t.await("the new words") { it.answer == "Nearly there." }
        assertTrue("what was read before stays", t.state.value.log.any { it is LogItem.Note && it.text == "x" })
        run.finish(output = "Nearly there.")
        assertFalse(t.await("the end") { it.synced }.polling)
    }

    @Test fun afterALostPartTheWholeReplyWins() {
        val (t, run) = missedMuch()
        run.delta("the second half."); t.await("the kept half") { it.answer == "the second half." }
        run.finish(output = "The first half and the second half.")
        assertEquals("The first half and the second half.", t.await("the end") { it.synced }.finalText)
    }

    @Test fun anApprovalInTheLostPartShows() {
        val (t, run) = missedMuch(before = { it.approval("p1", "ls", "List") })
        val p = t.await("the approval") { it.approval != null }.approval!!
        assertEquals("p1", p.id)
        assertEquals(RunTracker.Result.Ok, runBlocking { t.approve(p, "once") })
        run.finish(output = "Done."); t.await("the end") { it.synced }
        assertNotNull(t.state.value.endedAtMs)
    }

    /** Open before the part that was lost, and answered in it: it goes. Nobody knows when it was answered, so not that it timed out. */
    @Test fun anApprovalAnsweredInTheLostPartGoes() {
        val (t, run) = missedMuch(
            open = { t, r -> r.toolStart("a", "terminal", "ls"); r.approval("p1", "ls", "List", timeoutS = 2); t.await("the approval") { it.approval != null } },
            before = { it.settle("p1"); Thread.sleep(2_200) })
        val s = t.await("it goes") { it.prompts.isEmpty() }
        assertEquals(RunPhase.Running, s.phase)
        assertTrue("not known", s.log.none { it is LogItem.You && "Timed out" in it.text })
        assertTrue("its step went on", s.log.none { it is LogItem.Tool && it.status == StepStatus.Waiting })
        run.finish(output = "Done."); t.await("the end") { it.synced }
    }

    /** The status can't be read: asked a few times, then only when the stream is opened again. */
    @Test fun afterALostPartTheStatusIsNotAskedForEver() {
        val asked = { fake.requests.count { it.method == "GET" && it.path.substringBefore('?').endsWith(fake.latestRun().id) } }
        val (t, run) = missedMuch(before = { r -> r.approval("p1", "ls", "List"); repeat(200) { r.statusReplies += "proxy" } })
        Thread.sleep(3_000)
        assertTrue("asked ${asked()} times", asked() in 1..5)
        assertTrue(t.state.value.prompts.isEmpty())
        run.statusReplies.clear(); fake.dropAllConnections()
        assertEquals("p1", t.await("the approval") { it.approval != null }.approval!!.id)
    }

    private companion object { const val COMPRESSING = "Context compression is already running for this session. Please retry in a moment — your next message will be processed once the concurrent compression finishes." }
}

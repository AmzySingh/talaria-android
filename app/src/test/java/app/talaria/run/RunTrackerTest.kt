package app.talaria.run

import app.talaria.api.HermesClient
import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class TestHost : RunHost {
    override val foreground = MutableStateFlow(true)
    override val visible = MutableStateFlow(true)
    val persisted = CopyOnWriteArrayList<RunUi>()
    val forgotten = CopyOnWriteArrayList<String>()
    /** The phone's clock set forward or back meanwhile (not its running clock). */
    @Volatile var clockJump = 0L
    /** While set, reading the clock waits for it: whoever reads it (the stream's reader) is held up, as a busy phone is. */
    @Volatile var stall: java.util.concurrent.CountDownLatch? = null
    override fun now(): Long { stall?.await(10, TimeUnit.SECONDS); return System.currentTimeMillis() + clockJump }
    override suspend fun persist(state: RunUi) { persisted += state }
    override suspend fun forget(state: RunUi) { state.runId?.let { forgotten += it } }
    /** What was already forgotten when the reply was put in a safe place, and the rows it was compared with. */
    val kept = CopyOnWriteArrayList<Pair<Int, Int?>>()
    override suspend fun keepReply(state: RunUi, rows: List<app.talaria.api.MessageDto>?) { if (odd && rows != null) error("the same row, read again to keep the reply"); kept += forgotten.size to rows?.size }
    /** Stands in for a history row the end-of-task checks can't make sense of. */
    @Volatile var odd = false
    override fun ending(state: RunUi) { if (odd) error("a reply no first line can be made of") }
    override fun otherQuestions(state: RunUi): Set<String> = if (odd) error("a row the checks can't read") else emptySet()
}

/** The run lifecycle (§6) end to end against [FakeHermes]. */
class RunTrackerTest {
    private lateinit var fake: FakeHermes
    private lateinit var client: HermesClient
    private val host = TestHost()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fast = Timing(
        sendBackoffMs = listOf(50, 100, 150),
        reconnectBackoffMs = listOf(50, 100, 150, 200, 250),
        pollMs = 100, unknownPollMs = 150, unreachableAfterMs = 800, caughtUpShowMs = 300, caughtUpSettleMs = 50,
        restartWaitMs = 4_000, backgroundGiveUpMs = 700,
    )

    @Before fun setUp() {
        fake = FakeHermes()
        val http = HermesClient.defaultHttp().newBuilder().readTimeout(5, TimeUnit.SECONDS).build()
        client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, http)
    }

    @After fun tearDown() { scope.cancel(); fake.close() }

    private fun tracker(sessionId: String? = null, text: String = "Check disk space", choice: ModelChoice = ModelChoice("anthropic/claude-haiku-5-5", "openrouter", null)) =
        RunTracker(RunUi("local-1", "agent-1", sessionId, userText = text, startedAtMs = host.now()), { client }, host, scope, fast, choice)

    private fun RunTracker.await(timeoutMs: Long = 8000, cond: (RunUi) -> Boolean): RunUi = runBlocking {
        withTimeout(timeoutMs) { state.first { cond(it) } }
    }

    /** Following a task with a key the phone can't read for now: that is said, not that the agent can't be reached, and it goes once the key is back. */
    @Test fun aKeyThatCantBeReadIsSaidAsThat() {
        for (polling in listOf(false, true)) {
            val lost = java.util.concurrent.atomic.AtomicBoolean()
            val c = HermesClient(fake.baseUrl.toHttpUrl(), { if (lost.get()) throw app.talaria.api.ApiException(app.talaria.api.ApiException.Kind.Network, code = app.talaria.api.ApiException.KEY_UNREADABLE) else fake.apiKey }, HermesClient.defaultHttp())
            val t = RunTracker(RunUi("local-$polling", "agent-1", null, userText = "go", startedAtMs = host.now()), { c }, host, scope, fast); t.startSend(); val id = t.await { it.runId != null && it.conn == Conn.Live }.runId
            // Its stream is there: one still on its way would be opened with the key, after what follows.
            val by = System.currentTimeMillis() + 5_000; while (System.currentTimeMillis() < by && fake.requests.none { it.path == "/v1/runs/$id/events" }) Thread.sleep(20); Thread.sleep(200)
            if (polling) { fake.latestRun().streamGone = true; fake.dropAllConnections(); t.await { it.polling } }
            lost.set(true); fake.dropAllConnections()
            assertEquals(RunError.KeyUnreadable, t.await { it.error == RunError.KeyUnreadable || it.error == RunError.Unreachable }.error)
            lost.set(false); assertNull(t.await { it.conn != Conn.Reconnecting && it.error == null }.error)
            fake.latestRun().finish(output = "Done."); assertEquals(RunPhase.Done, t.await { it.synced }.phase)
        }
    }

    /** A history row the end-of-task checks can't read: the task still finishes, its record goes, and the streamed reply stays. */
    @Test fun anOddHistoryRowStillFinishes() {
        host.odd = true
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.delta("All done."); run.finish(output = "All done.") }.start() }
        val t = tracker()
        t.startSend()
        val done = t.await { it.synced }
        assertEquals("All done.", done.answer)
        assertTrue(host.forgotten.contains(done.runId))
        assertEquals("kept as streamed (no rows)", null, host.kept.single().second)
    }

    /**
     * 1.9.5: thousands of words come while the phone is busy. What waits is bounded: the stream is let go and taken up again from
     * the last word applied. The reply is exact, and nothing is sent again.
     */
    @Test fun aFloodOfWordsWhileThePhoneIsBusyStaysBoundedAndExact() {
        fake.backlogLimit = 10_000
        val words = (1..3 * EventStream.QUEUE).map { "w$it " }
        fake.onRunStarted = { run ->
            Thread {
                val busy = java.util.concurrent.CountDownLatch(1)
                run.delta(words[0]); Thread.sleep(200)
                host.stall = busy // the reader is held at the next word
                words.drop(1).forEach { run.delta(it) }
                Thread.sleep(500) // all of them reach the phone meanwhile
                host.stall = null; busy.countDown()
                run.finish(output = words.joinToString(""))
            }.start()
        }
        val t = tracker()
        t.startSend()
        val done = t.await(20_000) { it.synced }
        assertEquals(words.joinToString(""), done.answer)
        assertEquals(1, fake.requests("POST", "/v1/runs").size)
        assertTrue("taken up again after falling behind", fake.requests.count { it.path.endsWith("/events") } >= 2)
    }

    @Test fun newChatCreatesSessionLocksModelSendsWithKeyAndStreams() {
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(100)
                run.toolStart("call_1", "terminal", "df -h")
                run.toolDone("call_1", "terminal")
                run.delta("Disk is "); run.delta("fine.")
                run.finish(output = "Disk is fine.", transcript = listOf(
                    fake.toolCallMsg("call_1", "terminal", """{"command":"df -h"}"""),
                    fake.toolResultMsg("call_1", "terminal", "/dev/sda1 72%"),
                    fake.msg("assistant", "Disk is fine."),
                ))
            }.start()
        }
        val t = tracker()
        t.startSend()
        val done = t.await { it.synced }
        assertEquals(RunPhase.Done, done.phase)
        assertEquals("Disk is fine.", done.answer)
        assertEquals(1, done.toolCount)
        assertEquals(StepStatus.Ok, (done.log.first { it is LogItem.Tool } as LogItem.Tool).status)
        assertNotNull(done.transcript)
        assertEquals(41000L, done.usage?.tokens)

        // Lazily created session, then locked to the picker's model, then the run with an Idempotency-Key.
        val order = fake.requests.map { "${it.method} ${it.path}" }
        val create = order.indexOf("POST /api/sessions")
        val lock = order.indexOfFirst { it.endsWith("/model") }
        val run = order.indexOf("POST /v1/runs")
        assertTrue(create in 0 until lock && lock < run)
        val lockBody = fake.requests.first { it.path.endsWith("/model") }.json()
        assertEquals("anthropic/claude-haiku-5-5", lockBody["model"].str())
        assertEquals("openrouter", lockBody["provider"].str())
        val post = fake.requests("POST", "/v1/runs").single()
        assertEquals(t.idempotencyKey, post.header("idempotency-key"))
        assertEquals("Check disk space", post.json()["input"].str())
        assertEquals(done.sessionId, post.json()["session_id"].str())
        assertTrue(host.forgotten.contains(done.runId))
    }

    /** Killed at any moment, either the task's record or the kept reply is there. */
    @Test fun theReplyIsKeptBeforeTheRecordGoes() {
        val s = fake.newSession(); fake.finalRowDelayMs = -1
        fake.onRunStarted = { run -> Thread { run.delta("ok"); run.finish(output = "ok") }.start() }
        val t = RunTracker(RunUi("local-1", "agent-1", s.id, userText = "go", startedAtMs = host.now()), { client }, host, scope, fast.copy(answerGapsMs = listOf(20)), ModelChoice(null, null, null))
        t.startSend(); t.await { it.synced }
        assertEquals(listOf(0 to 1), host.kept.toList()); assertEquals(1, host.forgotten.size)
    }

    @Test fun lostAcceptanceRetriesSameIdempotencyKeyAndReusesRun() {
        val s = fake.newSession()
        fake.dropRunPostAfterAdmit.set(1) // admitted, but the 202 never arrives
        var arrived = 0L
        fake.onRunStarted = { run -> arrived = System.currentTimeMillis(); Thread { Thread.sleep(300); run.delta("ok"); run.finish(output = "ok") }.start() }
        val t = tracker(s.id)
        t.startSend()
        val done = t.await { it.synced }
        assertTrue("#221: sent when the try that arrived left", done.sentAtMs!! in (arrived - 5_000)..arrived)
        val posts = fake.requests("POST", "/v1/runs")
        assertEquals(2, posts.size)
        assertEquals(posts[0].header("idempotency-key"), posts[1].header("idempotency-key"))
        assertEquals(1, fake.runs.size) // no duplicate run
        assertEquals(fake.runs.keys.single(), done.runId)
        assertEquals("ok", done.finalText)
    }

    /** #221: the end wasn't on the stream; the agent's clock is three hours ahead. */
    @Test fun anEndReadFromTheStatusIsSaidInThisPhonesTime() {
        fake.clockAheadMs = 3 * 3_600_000L
        val t = tracker(); t.startSend(); t.await { it.runId != null && it.conn == Conn.Live }
        fake.latestRun().streamGone = true; fake.dropAllConnections(); t.await { it.polling }
        fake.latestRun().finish(output = "Done.")
        val done = t.await { it.outcome != null }
        assertTrue("${done.repliedAtMs}", kotlin.math.abs(done.repliedAtMs!! - System.currentTimeMillis()) < 60_000)
    }

    @Test fun reconnectsWithLastEventIdAndCatchesUpWithoutDuplicates() {
        val s = fake.newSession()
        fake.dropStreamAfterFrames.set(3)
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(100)
                run.toolStart("c1", "terminal", "uptime"); run.toolDone("c1", "terminal")
                run.delta("one ")
                Thread.sleep(400) // client is reconnecting now
                run.toolStart("c2", "read_file", "/etc/hosts"); run.toolDone("c2", "read_file")
                run.delta("two")
                run.finish(output = "one two")
            }.start()
        }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.conn == Conn.Reconnecting }
        val done = t.await { it.synced }
        // Text streamed before a tool call is commentary: it moves into the log, the answer is what follows.
        assertEquals("two", done.answer)
        assertTrue(done.log.any { it is LogItem.Note && it.text == "one" })
        assertEquals(2, done.toolCount)
        val streams = fake.requests("GET", "/v1/runs/").filter { it.path.endsWith("/events") }
        assertTrue(streams.size >= 2)
        assertNull(streams.first().header("last-event-id"))
        assertEquals("2", streams[1].header("last-event-id")) // seqs 0,1,2 were delivered before the drop
    }

    @Test fun showsCaughtUpAfterReconnect() {
        val s = fake.newSession()
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(100); run.toolStart("c1", "terminal", "ls")
                Thread.sleep(200); fake.dropAllConnections()
                Thread.sleep(50); run.toolDone("c1", "terminal"); run.toolStart("c2", "terminal", "pwd")
                Thread.sleep(1200); run.finish(output = "done")
            }.start()
        }
        val t = tracker(s.id)
        t.startSend()
        val caught = t.await { it.conn is Conn.CaughtUp }
        assertEquals(1, (caught.conn as Conn.CaughtUp).steps)
        assertNull(caught.error) // never an error for a reconnect
        t.await { it.synced }
    }

    @Test fun replayTruncatedFallsBackToStatusPollingThenHistory() {
        val s = fake.newSession()
        fake.backlogLimit = 5
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(100)
                run.delta("a")
                Thread.sleep(100)
                fake.reachable = false; fake.dropAllConnections() // the phone goes offline
                repeat(20) { i -> run.toolStart("c$i", "terminal", "step $i"); run.toolDone("c$i", "terminal") } // the backlog overflows
                Thread.sleep(200)
                fake.reachable = true
                Thread.sleep(400)
                run.finish(output = "final answer", transcript = listOf(fake.msg("assistant", "final answer")))
            }.start()
        }
        val t = tracker(s.id)
        t.startSend()
        val done = t.await { it.synced }
        assertEquals(RunPhase.Done, done.phase)
        assertEquals("final answer", done.finalText)
        assertTrue(fake.requests.any { it.method == "GET" && it.path == "/v1/runs/${done.runId}" }) // polled status
        assertTrue(done.transcript!!.any { it.text == "final answer" })
    }

    @Test fun expiredStreamAndStatusFallBackToHistory() {
        val s = fake.newSession()
        fake.onRunStarted = { run ->
            run.finish(output = "long done", transcript = listOf(fake.msg("assistant", "long done")))
            run.streamGone = true
            run.statusGone = true
        }
        val t = tracker(s.id)
        t.startSend()
        val done = t.await { it.synced }
        assertEquals(RunPhase.Done, done.phase)
        assertTrue(done.transcript!!.any { it.text == "long done" })
    }

    // ---- RUN-2: only Hermes's own "run not found" ends a task ----
    private fun followedThrough(vararg replies: String): RunTracker {
        val s = fake.newSession()
        fake.onRunStarted = { run -> run.streamGone = true; run.statusReplies += replies }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.runId != null }
        runBlocking { withTimeout(8000) { while (fake.latestRun().statusReplies.isNotEmpty()) kotlinx.coroutines.delay(20) } }
        Thread.sleep(300)
        return t
    }

    /** A 404 page from something in between, however often, is a connection problem: the task goes on and ends as it does. */
    @Test fun aProxys404sNeverEndATask() {
        val t = followedThrough("proxy", "proxy", "proxy", "proxy")
        assertEquals(null, t.state.value.outcome)
        fake.latestRun().finish(output = "done")
        val done = t.await { it.synced }
        assertEquals(RunPhase.Done, done.phase); assertFalse(done.expired)
    }

    /** Three in a row, not three in all: anything that proves nothing in between starts the count again. */
    @Test fun anInconclusiveAnswerStartsTheCountAgain() {
        val t = followedThrough("gone", "gone", "proxy", "gone", "gone")
        assertEquals(null, t.state.value.outcome)
        fake.latestRun().finish(output = "done")
        assertFalse(t.await { it.synced }.expired)
    }

    @Test fun threeOfHermesOwnNotFoundsEndIt() {
        val t = followedThrough("gone", "gone", "gone")
        assertTrue(t.await { it.synced }.expired)
    }

    @Test fun approvalBodyIsExactAndCardSettles() {
        val s = fake.newSession()
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(100)
                run.toolStart("c1", "terminal", "sudo apt list --upgradable")
                run.approval("appr_1", "ssh web-1 'sudo apt list --upgradable'", "Local wants to use sudo on web-1.", timeoutS = 120)
            }.start()
        }
        val t = tracker(s.id)
        t.startSend()
        val waiting = t.await { it.phase == RunPhase.WaitingApproval }
        val p = waiting.approval!!
        assertEquals(listOf("once", "deny", "session", "always"), p.choices)
        assertEquals(1, p.generation)
        assertEquals(StepStatus.Waiting, (waiting.log.last() as LogItem.Tool).status)
        assertEquals(RunTracker.Result.Ok, runBlocking { t.approve(p, "deny") })
        val body = fake.requests("POST", "/v1/runs/").first { it.path.endsWith("/approval") }.json()
        assertEquals(setOf("request_id", "execution_generation", "choice"), body.keys)
        assertEquals("appr_1", body["request_id"].str())
        assertEquals("1", body["execution_generation"].str())
        assertEquals("deny", body["choice"].str())
        val after = t.await { it.prompts.isEmpty() }
        assertTrue(after.log.any { it is LogItem.You && it.text == "You denied it" })
        assertEquals(RunPhase.Running, after.phase)
        fake.latestRun().finish(output = "Skipped.")
        t.await { it.synced }
    }

    @Test fun staleGenerationRemovesCardQuietly() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.approval("appr_1", "rm -rf /tmp/x", "Clean temp files") }.start() }
        val t = tracker(s.id)
        t.startSend()
        val waiting = t.await { it.approval != null }
        fake.latestRun().generation = 2 // the run moved on (restart / new execution): old prompts are gone
        fake.latestRun().pending.clear()
        assertEquals(RunTracker.Result.Gone, runBlocking { t.approve(waiting.approval!!, "once") })
        val after = t.state.value
        assertNull(after.approval)
        assertFalse(after.log.any { it is LogItem.You })
        assertTrue(fake.requests.any { it.method == "GET" && it.path == "/v1/runs/${after.runId}" }) // status refreshed
    }

    @Test fun approvalAnsweredElsewhereSettlesTheCard() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.approval("appr_9", "ls", "List"); Thread.sleep(300); run.settle("appr_9") }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.approval != null }
        val after = t.await { it.prompts.isEmpty() && it.phase == RunPhase.Running }
        assertFalse(after.log.any { it is LogItem.You })
    }

    @Test fun clarifyBodyIsExact() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.clarify("clar_1", "Go through the bastion?", listOf("Yes", "No")) }.start() }
        val t = tracker(s.id)
        t.startSend()
        val waiting = t.await { it.phase == RunPhase.WaitingAnswer }
        assertEquals(Prompt.Kind.Clarify, waiting.question!!.kind)
        runBlocking { t.answer(waiting.question!!, "Yes, but read-only") }
        val body = fake.requests("POST", "/v1/runs/").first { it.path.endsWith("/clarify") }.json()
        assertEquals(setOf("request_id", "execution_generation", "answer"), body.keys)
        assertEquals("Yes, but read-only", body["answer"].str())
        val after = t.await { it.prompts.isEmpty() }
        assertTrue(after.log.any { it is LogItem.You && it.text == "You answered: Yes, but read-only" })
    }

    @Test fun unknownStatusShowsRestartNoticeAndContinueResolves() {
        val s = fake.newSession()
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(100)
                run.status = "unknown"
                run.streamGone = true // gateway restarted: in-memory stream is gone
                fake.dropAllConnections()
            }.start()
        }
        val t = tracker(s.id)
        t.startSend()
        val unknown = t.await { it.phase == RunPhase.Unknown }
        assertNotNull(unknown.admissionId)
        assertEquals(RunTracker.Result.Ok, runBlocking { t.resolveUnknown() })
        val body = fake.requests("POST", "/v1/runs/").first { it.path.endsWith("/resolve-unknown") }.json()
        assertEquals(setOf("admission_id", "execution_generation"), body.keys)
        val done = t.await { it.synced }
        assertEquals(RunPhase.Cancelled, done.phase)
    }

    /** The app has let go of the task: nothing more is asked for it, neither by the tries under way nor by a new one. */
    @Test fun lettingGoOfARestartedTaskEndsItsClosing() {
        fun closes() = fake.requests.count { it.path.endsWith("/resolve-unknown") }
        val s = fake.newSession(); fake.closeRefused.set(1_000)
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.status = "unknown"; run.streamGone = true; fake.dropAllConnections() }.start() }
        val t = tracker(s.id); t.startSend(); t.await { it.phase == RunPhase.Unknown }
        assertEquals(RunTracker.Queued.Yes, runBlocking { t.queueWith("and then this") { _, _ -> true } })
        t.closeRestarted()
        val by = System.currentTimeMillis() + 5_000; while (closes() < 2 && System.currentTimeMillis() < by) Thread.sleep(10)
        assertTrue("it is at it", closes() >= 2 && t.closes)
        t.cancel(); Thread.sleep(300); val had = closes()
        Thread.sleep(1_200); assertEquals("no request follows", had, closes()); assertFalse(t.closes)
        t.closeRestarted(); Thread.sleep(500); assertEquals("nor by asking again", had, closes()); assertFalse(t.closes)
    }

    @Test fun restartingAgentRetriesAfterRetryAfter() {
        val s = fake.newSession()
        fake.runPost503.set(1)
        fake.retryAfterS = 1
        fake.onRunStarted = { run -> Thread { Thread.sleep(50); run.finish(output = "back") }.start() }
        val t = tracker(s.id)
        t.startSend()
        val restarting = t.await { it.error is RunError.Restarting }
        assertFalse(restarting.sendFailed)
        val done = t.await { it.synced }
        assertEquals("back", done.finalText)
        assertNull(done.error)
    }

    /** The phone's clock set forward an hour while the agent restarts: the wait (on the running clock) doesn't end early. */
    @Test fun aClockChangeDoesntEndTheRestartWait() {
        val s = fake.newSession()
        fake.runPost503.set(2)
        fake.retryAfterS = 1
        fake.onRunStarted = { run -> Thread { Thread.sleep(50); run.finish(output = "back") }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.error is RunError.Restarting }
        host.clockJump = 3_600_000
        val done = t.await(15_000) { it.synced || it.sendFailed }
        assertFalse("still waited out the restart", done.sendFailed)
        assertEquals("back", done.finalText)
    }

    @Test fun rejectedKeyIsReportedNotRetried() {
        val bad = HermesClient(fake.baseUrl.toHttpUrl(), { "wrong" }, HermesClient.defaultHttp())
        val t = RunTracker(RunUi("l", "a", null, userText = "hi", startedAtMs = host.now()), { bad }, host, scope, fast)
        t.startSend()
        val failed = t.await { it.sendFailed }
        assertEquals(RunError.KeyRejected, failed.error)
        assertEquals(1, fake.requests("POST", "/api/sessions").size)
    }

    private fun addition(words: String) = app.talaria.data.Addition(java.util.UUID.randomUUID().toString(), words, "local-1", "hi", System.currentTimeMillis())

    @Test fun steerOnlyWhileRunningElseQueue() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.toolStart("c1", "terminal", "sleep 1") }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.toolCount == 1 }
        assertEquals(app.talaria.data.Drafts.Added.Yes, runBlocking { t.steer(addition("also check /var")) })
        assertEquals(listOf("also check /var"), fake.steers.toList())
        assertEquals(listOf("also check /var" to app.talaria.history.AddedWords.State.Waiting), t.state.value.added.map { it.words to it.state }); assertTrue(t.state.value.log.none { it is LogItem.You })
        fake.latestRun().steerOpen = false
        assertEquals(app.talaria.data.Drafts.Added.No, runBlocking { t.steer(addition("too late")) })
        runBlocking { host.queue(t, "too late") }
        fake.latestRun().pendingSteer = "never delivered"
        fake.latestRun().finish(output = "done")
        val done = t.await { it.synced }
        assertEquals("too late", done.queued)
        assertEquals("never delivered", done.pendingSteer)
    }

    /** #223: with the app away nothing is asked about what was added; once, when it is back. */
    @Test fun whatWasAddedIsNotLookedForWithTheAppAway() {
        val s = fake.newSession(); fake.onRunStarted = { run -> run.step("c1", "df -h") }
        val t = tracker(s.id); t.startSend(); t.await { it.toolCount == 1 }
        assertEquals(app.talaria.data.Drafts.Added.Yes, runBlocking { t.steer(addition("also check /var")) })
        fun looks() = fake.requests.count { it.path.endsWith("/messages") && it.query["limit"] == "10" }
        host.visible.value = false; val run = fake.latestRun(); run.stepDone("c1")
        for (n in 2..4) { run.step("c$n", "ls $n"); t.await { it.toolCount == n }; run.stepDone("c$n") }
        Thread.sleep(500); assertEquals(0, looks()); assertTrue(t.state.value.added.single().open)
        host.visible.value = true; t.await { it.added.single().state == app.talaria.history.AddedWords.State.Read }; assertEquals("c2", t.state.value.added.single().step); assertEquals(1, looks())
        run.finish(output = "done"); t.await { it.synced }
    }

    /** What's queued goes as one message, so a second part can't change the first part's choice (the chips can, in the undo wait). */
    @Test fun aQueuedMessageKeepsTheChoiceItWasQueuedWith() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> run.toolStart("c1", "terminal", "sleep 1") }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.toolCount == 1 }
        runBlocking { host.queue(t, "Then restart nginx") }
        runBlocking { host.queue(t, "and check the logs", onlyIfOk = true) }
        assertEquals("Then restart nginx\n\nand check the logs", t.state.value.queued)
        assertFalse(t.state.value.queuedIfOk)
        fake.latestRun().finish(output = "done")
    }

    @Test fun stopSettlesCancelledAndKeepsSteps() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.toolStart("c1", "terminal", "find /"); run.toolStart("c2", "terminal", "du -sh") }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.toolCount == 2 }
        runBlocking { t.stop() }
        assertTrue(t.state.value.stopping || t.state.value.outcome != null)
        val done = t.await { it.synced }
        assertEquals(RunPhase.Cancelled, done.phase)
        assertEquals(2, done.toolCount)
        assertTrue(done.log.filterIsInstance<LogItem.Tool>().all { it.status == StepStatus.Fail && it.output == "Stopped by you." })
    }

    @Test fun stopWhileStillBeingAcceptedStopsOnceAccepted() {
        val s = fake.newSession()
        fake.runPostDelayMs = 600
        val t = tracker(s.id)
        t.startSend()
        Thread.sleep(100)
        assertEquals(RunTracker.Result.Ok, runBlocking { t.stop() })
        assertTrue(t.state.value.stopping)
        val done = t.await { it.synced }
        assertEquals(RunPhase.Cancelled, done.phase)
        assertTrue(fake.requests.any { it.path.endsWith("/stop") })
    }

    @Test fun stopRacingAcceptanceAlwaysSendsExactlyOneStop() {
        fake.runPostDelayMs = 40
        repeat(12) { i ->
            val s = fake.newSession()
            val before = fake.requests.count { it.path.endsWith("/stop") }
            val t = RunTracker(RunUi("race-$i", "agent-1", s.id, userText = "x$i", startedAtMs = host.now()), { client }, host, scope, fast)
            t.startSend()
            Thread.sleep(25L + (i * 3) % 30) // land around the moment the run id arrives
            runBlocking { t.stop() }
            val done = t.await { it.synced }
            assertEquals("iteration $i", RunPhase.Cancelled, done.phase)
            assertEquals("iteration $i", 1, fake.requests.count { it.path.endsWith("/stop") } - before)
        }
    }

    @Test fun lostCreateReplyReusesTheSameChatId() {
        fake.dropSessionPostAfterCreate.set(1)
        fake.onRunStarted = { run -> Thread { Thread.sleep(50); run.finish(output = "ok") }.start() }
        val t = tracker(null)
        t.startSend()
        val done = t.await { it.synced }
        assertEquals(1, fake.sessions.size) // no stray empty chat
        assertEquals(fake.sessions.keys.single(), done.sessionId)
        assertTrue(fake.requests.count { it.method == "POST" && it.path == "/api/sessions" } >= 2)
    }

    @Test fun expiredOutcomeIsMarkedUnknown() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> run.finish("failed", output = "", error = "boom", transcript = emptyList()); run.streamGone = true; run.statusGone = true }
        val t = tracker(s.id)
        t.startSend()
        val done = t.await { it.synced }
        assertTrue(done.expired) // we never saw the end: no false "done" claim
    }

    @Test fun offScreenTimeNeverShowsCantReach() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.delta("x"); host.visible.value = false; fake.reachable = false; fake.dropAllConnections() }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.conn == Conn.Reconnecting }
        Thread.sleep(1500) // well past the 800 ms "unreachable" limit, but the screen is off (service keeps following)
        assertNull(t.state.value.error)
        fake.reachable = true
        host.visible.value = true
        fake.latestRun().finish(output = "x")
        assertEquals("x", t.await { it.synced }.answer)
    }

    @Test fun keyRejectedWhilePollingSaysSo() {
        val s = fake.newSession()
        val keyBox = java.util.concurrent.atomic.AtomicReference(fake.apiKey)
        val c = HermesClient(fake.baseUrl.toHttpUrl(), { keyBox.get() }, HermesClient.defaultHttp())
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.streamGone = true; keyBox.set("rotated"); fake.dropAllConnections() }.start() }
        val t = RunTracker(RunUi("k", "a", s.id, userText = "x", startedAtMs = host.now()), { c }, host, scope, fast)
        t.startSend()
        t.await { it.error == RunError.KeyRejected }
    }

    @Test fun stopBeforeAFailedSendDoesNotCancelTheRetry() {
        val s = fake.newSession()
        fake.runPost503.set(100); fake.retryAfterS = 1
        val t = tracker(s.id)
        t.startSend()
        Thread.sleep(200)
        runBlocking { t.stop() }
        t.await { it.sendFailed } // stopped before anything was admitted: just not sent
        assertEquals(0, fake.runs.size)
        fake.runPost503.set(0)
        fake.onRunStarted = { run -> Thread { Thread.sleep(50); run.finish(output = "retried") }.start() }
        t.startSend()
        val done = t.await { it.synced }
        assertEquals(RunPhase.Done, done.phase)
        assertTrue(fake.requests.none { it.path.endsWith("/stop") })
    }

    @Test fun stopDuringARestartWaitNeverPosts() {
        val s = fake.newSession()
        fake.runPost503.set(1); fake.retryAfterS = 2
        val t = tracker(s.id)
        t.startSend()
        t.await { it.error is RunError.Restarting }
        runBlocking { t.stop() }
        t.await(6000) { it.sendFailed }
        Thread.sleep(300)
        assertEquals(0, fake.runs.size)
    }

    @Test fun hopelessInTheBackgroundParksUntilOpened() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.delta("x"); host.visible.value = false; fake.reachable = false; fake.dropAllConnections() }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await(5000) { it.parked } // gave up for now: the service can stop
        val before = fake.requests.size
        Thread.sleep(500)
        assertEquals(before, fake.requests.size) // no retries while parked
        fake.reachable = true
        host.visible.value = true // the app is opened
        t.await { !it.parked && it.conn != Conn.Reconnecting }
        fake.latestRun().finish(output = "x")
        t.await { it.synced }
    }

    /** Another command under the same id is another prompt: what became of the first answer neither takes its card away nor hides it, and it can be denied meanwhile. */
    @Test fun anAnswerIsOnlyAboutTheCommandItWasFor() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.approval("a1", "rm -rf a", "recursive delete") }.start() }
        val t = tracker(s.id)
        t.startSend()
        val a = t.await { it.approval != null }.approval!!
        fake.respondReplyDelayMs = 1_500
        val first = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { t.approve(a, "once") }
        t.await { it.prompts.isEmpty() } // the agent has taken it; its reply is still on the way
        val run = fake.latestRun(); run.approval("a1", "rm -rf b", "recursive delete")
        val b = t.await { it.approval?.command == "rm -rf b" }.approval!!
        assertEquals(RunTracker.Result.Ok, runBlocking { first.await() })
        assertEquals("still there after the first one's reply", "rm -rf b", t.state.value.approval?.command)
        // Nor does a later status leave it out (the kept events ran out, so the status is read).
        fun asked() = fake.requests.count { it.method == "GET" && it.path == "/v1/runs/${run.id}" }
        fake.backlogLimit = 3; fake.reachable = false; fake.dropAllConnections(); val before = asked(); repeat(6) { run.delta("") }; fake.reachable = true
        val end = System.currentTimeMillis() + 8_000; while (asked() == before && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue("the status was read", asked() > before); Thread.sleep(500); assertEquals("nor hidden from a later status", "rm -rf b", t.state.value.approval?.command)
        fake.respondReplyDelayMs = 0
        assertEquals("the first one is over: nothing goes for it", RunTracker.Result.Gone, runBlocking { t.approve(a, "once") })
        assertEquals(RunTracker.Result.Ok, runBlocking { t.approve(b, "deny") }); assertEquals(listOf("once", "deny"), fake.answers.map { it.third })
    }
    @Test fun aChangedCommandCanBeDeniedWhileTheFirstAnswerIsOnItsWay() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.approval("a1", "rm -rf a", "recursive delete") }.start() }
        val t = tracker(s.id)
        t.startSend()
        val a = t.await { it.approval != null }.approval!!
        fake.respondReplyDelayMs = 2_000
        val first = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { t.approve(a, "once") }
        t.await { it.prompts.isEmpty() }; fake.latestRun().approval("a1", "rm -rf b", "recursive delete")
        val b = t.await { it.approval?.command == "rm -rf b" }.approval!!; fake.respondReplyDelayMs = 0
        assertEquals(RunTracker.Result.Ok, runBlocking { t.approve(b, "deny") }); assertFalse("before the first one's reply", first.isCompleted)
        assertEquals(RunTracker.Result.Ok, runBlocking { first.await() }); assertEquals(listOf("once", "deny"), fake.answers.map { it.third })
    }

    @Test fun alreadyResolvedIsNotClaimedAsYours() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.approval("ar1", "ls", "List") }.start() }
        val t = tracker(s.id)
        t.startSend()
        val p = t.await { it.approval != null }.approval!!
        fake.alreadyResolved.set(true)
        assertEquals(RunTracker.Result.Gone, runBlocking { t.approve(p, "once") })
        assertTrue(t.state.value.log.none { it is LogItem.You })
    }

    @Test fun hermesConcurrencyLimitIsNotTheProvider() {
        val s = fake.newSession()
        fake.runPost429.set(10)
        val t = tracker(s.id)
        t.startSend()
        assertEquals(RunError.Busy, t.await { it.sendFailed }.error)
    }

    @Test fun failedRunCarriesReason() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(50); run.finish("failed", output = "", usage = null, error = "Tool budget exhausted", transcript = emptyList()) }.start() }
        val t = tracker(s.id)
        t.startSend()
        val done = t.await { it.synced }
        assertEquals(RunPhase.Failed, done.phase)
        assertEquals("Tool budget exhausted", (done.error as RunError.Failed).reason)
    }

    @Test fun unreachableForLongShowsErrorThenRecovers() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.delta("x"); fake.reachable = false; fake.dropAllConnections() }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.conn == Conn.Reconnecting }
        t.await(5000) { it.error == RunError.Unreachable }
        fake.reachable = true
        t.kick()
        t.await { it.error == null && it.conn != Conn.Reconnecting }
        fake.latestRun().finish(output = "x")
        assertEquals("x", t.await { it.synced }.answer)
    }

    @Test fun backgroundPausesReconnectsUntilForeground() {
        val s = fake.newSession()
        fake.onRunStarted = { run -> Thread { Thread.sleep(100); run.delta("a"); Thread.sleep(50); host.foreground.value = false; fake.dropAllConnections() }.start() }
        val t = tracker(s.id)
        t.startSend()
        t.await { it.conn == Conn.Reconnecting }
        val before = fake.requests.count { it.path.endsWith("/events") }
        Thread.sleep(600)
        assertEquals(before, fake.requests.count { it.path.endsWith("/events") }) // no traffic while backgrounded
        fake.latestRun().delta("b"); fake.latestRun().finish(output = "ab")
        host.foreground.value = true
        assertEquals("ab", t.await { it.synced }.answer)
    }

    @Test fun reattachAfterRestartReplaysFromStart() {
        val s = fake.newSession()
        val first = tracker(s.id)
        fake.onRunStarted = { run -> Thread { Thread.sleep(80); run.toolStart("c1", "terminal", "ls"); run.delta("half ") }.start() }
        first.startSend()
        val mid = first.await { it.answer == "half " }
        first.cancel() // app killed
        // App restarts: a fresh tracker follows the persisted run id from seq -1.
        val restored = RunTracker(RunUi("l2", "agent-1", s.id, runId = mid.runId, userText = mid.userText, phase = RunPhase.Running, startedAtMs = mid.startedAtMs), { client }, host, scope, fast)
        restored.startFollow()
        restored.await { it.answer == "half " && it.toolCount == 1 }
        fake.latestRun().delta("done"); fake.latestRun().finish(output = "half done")
        assertEquals("half done", restored.await { it.synced }.answer)
        assertEquals(1, fake.runs.size)
    }

    @Test fun unknownEventsAndFieldsNeverCrash() {
        val s = fake.newSession()
        fake.onRunStarted = { run ->
            Thread {
                Thread.sleep(50)
                run.emit("todo.updated", kotlinx.serialization.json.buildJsonObject { put("items", kotlinx.serialization.json.JsonPrimitive("x")) })
                run.emit("message.delta", kotlinx.serialization.json.buildJsonObject { put("delta", kotlinx.serialization.json.JsonPrimitive("hi")); put("brand_new_field", kotlinx.serialization.json.JsonPrimitive(3)) })
                run.finish(output = "hi")
            }.start()
        }
        val t = tracker(s.id)
        t.startSend()
        assertEquals("hi", t.await { it.synced }.answer)
    }
}

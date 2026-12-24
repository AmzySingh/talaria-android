package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextEquals
import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.run.RunError
import app.talaria.ui.chat.ApprovalCard
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.chat.errorWords
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.talaria.ui.theme.T

/** Stage 2 (§7.4–§7.11): work log, approvals, questions, steer/queue/stop, restart notice, footer, errors. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class AgentWorkTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()

    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String, ms: Long = 8000) = try { compose.waitUntil(ms) { has(text) } } catch (e: Throwable) {
        System.err.println("SCREEN while waiting for '$text': " + compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 40).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() })
        throw e
    }
    private fun waitTag(tag: String, ms: Long = 8000) = compose.waitUntil(ms) { hasTag(tag) }
    private fun waitGone(tag: String, ms: Long = 8000) = compose.waitUntil(ms) { !hasTag(tag) }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/screenshots/$name.png")

    /** Opens a chat on Local, sends [text], and returns once the run has started on the fake. */
    private fun startRun(text: String = "Restart nginx please", agents: Array<Pair<String, FakeHermes>> = arrayOf("Local" to local)): FakeHermes.Run {
        val s = local.newSession("Web server")
        val h = UiHarness(*agents)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Web server")
        compose.onNodeWithText("Web server").performClick()
        waitTag("composer")
        compose.onNodeWithTag("composer").performTextInput(text)
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        waitTag("liveLine")
        return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    @Test fun approvalCardShowsExactChoicesCountdownAndDeny() {
        val run = startRun()
        run.toolStart("c1", "terminal", "sudo systemctl restart nginx")
        run.approval("appr_1", "sudo systemctl restart nginx", "Local wants to restart the web server with sudo.", timeoutS = 120)
        waitTag("approvalCard")
        listOf("Allow once", "Deny", "Stop asking about this kind").forEach { compose.onNodeWithText(it).assertExists() }
        assertTrue(has("2 min left, then it's denied") || has("1 min left, then it's denied")) // quiet countdown
        waitFor("Waiting for you · ")
        shot("08-approval")
        compose.onNodeWithTag("choice-deny").performClick()
        waitGone("approvalCard")
        until { local.answers.isNotEmpty() }
        assertEquals(Triple(run.id, "appr_1", "deny"), local.answers.single())
        compose.onNodeWithTag("logHeader").performClick()
        waitFor("You denied it")
    }

    @Test fun expiredApprovalHidesEveryAnswerWithoutSendingOne() {
        val run = startRun()
        run.approval("a1", "echo sample", "Print a sample line.", timeoutS = 1)
        waitFor("Approval expired")
        listOf("once", "deny", "session", "always").forEach {
            compose.onNodeWithTag("choice-$it").assertDoesNotExist()
        }
        compose.onNodeWithTag("stopAsking").assertDoesNotExist()
        assertTrue(local.answers.isEmpty())
    }

    @Test fun anElapsedEstimateStillLetsTheOwnerAnswer() {
        val choices = mutableListOf<String>()
        val p = Prompt(Prompt.Kind.Approval, "a1", 1, command = "echo sample",
            choices = listOf("once", "deny"), receivedAtMs = 1_000, serverTimed = true, observedElapsedMs = 1_000)
        compose.setContent {
            TalariaTheme {
                ApprovalCard(p, "Local", index = 1, total = 1, estimatedMinutes = 1, elapsedMs = { 100_000 }) { choice, done ->
                    choices += choice
                    done(true)
                }
            }
        }
        waitFor("May have run out")
        assertTrue(choices.isEmpty())
        compose.onNodeWithTag("choice-once").performClick()
        assertEquals(listOf("once"), choices)
    }

    @Test fun aFastPhoneClockCannotHideALiveApproval() {
        local.clockAheadMs = -120_000
        val run = startRun()
        run.approval("a1", "echo sample", "Print a sample line.", timeoutS = 60)
        waitFor(" left, then it's denied")
        compose.mainClock.advanceTimeBy(700) // no prompt can be answered in its first moment
        compose.onNodeWithTag("choice-once").performClick()
        until { local.answers.size == 1 }
        assertEquals("once", local.answers.single().third)
    }

    @Test fun expiryClosesAnOpenAlwaysConfirmation() {
        val time = java.util.concurrent.atomic.AtomicLong(1_000)
        val p = Prompt(Prompt.Kind.Approval, "a1", 1,
            choices = listOf("always", "deny"), timeoutS = 30.0,
            receivedAtMs = 100, serverTimed = true, observedElapsedMs = 1_000)
        compose.setContent {
            TalariaTheme {
                ApprovalCard(p, "Local", index = 1, total = 1, elapsedMs = time::get) { _, _ ->
                    error("The timer answered an approval")
                }
            }
        }
        compose.onNodeWithTag("stopAsking").performClick(); compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle()
        compose.onNodeWithTag("choice-always").performClick()
        waitTag("alwaysConfirm")
        time.set(31_000)
        compose.mainClock.advanceTimeBy(1_100)
        waitFor("Approval expired")
        waitGone("alwaysConfirm")
    }

    @Test fun onlyOfferedChoicesAppearAndQueueShowsOneOfTwo() {
        val run = startRun()
        run.approval("a1", "rm -rf /tmp/build", "Clean the build folder.", choices = listOf("once", "deny"))
        run.approval("a2", "rm -rf /tmp/cache", "Clean the cache.", choices = listOf("once", "deny"))
        waitTag("approvalCard")
        waitFor("1 more after this")
        assertTrue(!has("Stop asking about this kind"))
        compose.mainClock.advanceTimeBy(700) // no prompt can be answered in its first moment
        compose.onNodeWithTag("choice-once").performClick()
        waitFor("Clean the cache.")
        until { local.answers.size == 1 }
        assertEquals("once", local.answers.single().third)
    }

    @Test fun approvalAnsweredElsewhereDisappears() {
        val run = startRun()
        run.approval("a9", "ls /root", "List root's files.")
        waitTag("approvalCard")
        run.settle("a9")
        waitGone("approvalCard")
        assertTrue(local.answers.isEmpty())
    }

    @Test fun questionMultiSelectSubmitsChoices() {
        val run = startRun("Check the hosts")
        run.clarify("q1", "Which hosts should I check?", listOf("web-1", "db-1", "ci-1"), multi = true)
        waitTag("questionCard"); steady("questionCard")
        compose.mainClock.advanceTimeBy(700) // no prompt can be answered in its first moment
        waitFor("LOCAL IS ASKING")
        shot("09-question")
        compose.onNodeWithText("web-1").performClick()
        compose.onNodeWithText("ci-1").performClick()
        compose.onNodeWithTag("submitAnswer").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("""["web-1","ci-1"]""", local.answers.single().third) // the exact choices, as a list
        compose.onNodeWithTag("logHeader").performClick()
        waitFor("You answered: web-1, ci-1")
        waitGone("questionCard")
    }

    @Test fun answerInMyOwnWordsGoesToClarifyNotANewRun() {
        val run = startRun("Check the hosts")
        run.clarify("q2", "Go through the bastion?", listOf("Yes", "No"))
        waitTag("questionCard")
        waitFor("Or type your own answer…")
        compose.onNodeWithTag("composer").performTextInput("Yes, but read-only commands only")
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("Yes, but read-only commands only", local.answers.single().third)
        assertEquals(1, local.runs.size)
        compose.onNodeWithTag("logHeader").performClick()
        waitFor("You answered: Yes, but read-only commands only")
    }

    @Test fun failedTypedAnswerStaysAndRetryGoesToClarify() {
        val run = startRun("Check the hosts")
        run.clarify("q3", "Which port?", listOf("22", "443"))
        waitTag("questionCard")
        waitFor("Or type your own answer…")
        local.failResponds.set(1)
        compose.onNodeWithTag("composer").performTextInput("8443 please")
        compose.onNodeWithTag("send").performClick()
        waitFor("Your answer is back in the box")
        compose.onNodeWithTag("composer").assertTextEquals("8443 please")
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("8443 please", local.answers.single().third)
        assertTrue(local.steers.isEmpty())
    }

    @Test fun questionSettledElsewhereEndsAnswerMode() {
        val run = startRun("Check the hosts")
        run.clarify("q4", "Which port?", listOf("22", "443"))
        waitTag("questionCard")
        waitFor("Or type your own answer…")
        run.settle("q4")
        waitGone("questionCard")
        compose.waitUntil(5000) { !has("Or type your own answer…") }
        compose.mainClock.advanceTimeBy(1000) // Send is held for a moment after the box changes back
        compose.onNodeWithTag("composer").performTextInput("and also uptime")
        compose.onNodeWithTag("send").performClick()
        until { local.steers.isNotEmpty() }
        assertEquals("and also uptime", local.steers.single())
        assertTrue(local.answers.isEmpty())
    }

    @Test fun failedApprovalTapCanBeRetried() {
        val run = startRun()
        run.approval("ap5", "ls", "List files.")
        waitTag("approvalCard")
        local.failResponds.set(1)
        compose.mainClock.advanceTimeBy(700) // no prompt can be answered in its first moment
        compose.onNodeWithTag("choice-once").performClick()
        waitFor("Try again"); compose.mainClock.advanceTimeBy(700) // #191: nor in the moment after the line about it moved the buttons
        compose.onNodeWithTag("choice-once").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("once", local.answers.single().third)
        waitGone("approvalCard")
    }

    /** Refused for certain: the words are in the box again, and nothing is sent by itself (the owner's decision, docs/SENDING.md). */
    @Test fun aRefusedAdditionIsBackInTheBox() {
        val run = startRun("Check disk space")
        run.toolStart("c1", "terminal", "df -h")
        waitFor("Running df -h")
        local.steerDelayMs = 2500
        run.steerOpen = false
        compose.onNodeWithTag("composer").performTextInput("then summarise")
        compose.onNodeWithTag("send").performClick()
        Thread { Thread.sleep(300); run.finish(output = "Disk ok.") }.start()
        until(15000) { compose.onAllNodes(hasTestTag("composer") and hasText("then summarise")).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(1500)
        assertEquals(1, local.runs.size); assertEquals(0, local.steers.size)
    }

    @Test fun sendAgainWhileBusyQueuesInsteadOfStartingAParallelTask() {
        val run = startRun("Check disk space")
        run.toolStart("c1", "terminal", "df -h")
        waitFor("Running df -h")
        compose.onNodeWithText("Send again").assertDoesNotExist() // no reply yet in this chat
        // /retry does the same as Send again.
        compose.onNodeWithTag("composer").performTextInput("/retry")
        compose.onNodeWithTag("send").performClick()
        until { local.steers.isNotEmpty() || hasTag("queuedChip") }
        assertEquals(1, local.runs.size)
    }

    @Test fun steerAddsToTheRunningTask() {
        val run = startRun("Check disk space")
        run.toolStart("c1", "terminal", "df -h")
        waitFor("Running df -h")
        compose.onNodeWithTag("composer").performTextInput("also check /var")
        waitFor("Add to current task")
        waitFor("Send after it finishes")
        compose.onNodeWithTag("send").performClick()
        until { local.steers.isNotEmpty() }
        assertEquals("also check /var", local.steers.single())
        waitFor("Not read yet") // #223: a message of its own, not a line in the work log
        compose.onNodeWithTag("logHeader").performClick(); compose.waitForIdle()
        assertFalse(has("You added"))
    }

    @Test fun queueSendsAfterTheRunFinishes() {
        val run = startRun("Check disk space")
        run.toolStart("c1", "terminal", "df -h")
        waitFor("Running df -h")
        compose.onNodeWithTag("composer").performTextInput("then summarise")
        waitFor("Send after it finishes")
        chosen(compose.onNodeWithText("Add to current task"), true); chosen(compose.onNodeWithText("Send after it finishes"), false)
        compose.onNodeWithText("Send after it finishes").performClick()
        compose.waitForIdle(); chosen(compose.onNodeWithText("Add to current task"), false); chosen(compose.onNodeWithText("Send after it finishes"), true)
        compose.onNodeWithTag("send").performClick()
        waitTag("queuedChip")
        waitFor("Sends when done: then summarise")
        run.finish(output = "Disk ok.")
        until(10000) { local.runs.size == 2 }
        assertEquals("then summarise", local.runs.values.maxByOrNull { it.id }!!.input)
    }

    @Test fun stopShowsStoppingThenStopped() {
        val run = startRun("Find big files")
        run.toolStart("c1", "terminal", "find / -size +1G")
        waitTag("stop"); compose.mainClock.advanceTimeBy(1_000) // #191: just after Send a tap there may be its double tap
        compose.onNodeWithTag("stop").performClick()
        waitFor("stopped", 10000)
        assertTrue(local.requests.any { it.path == "/v1/runs/${run.id}/stop" })
        assertTrue(!hasTag("stop"))
    }

    @Test fun agentRestartNoticeContinueResolves() {
        val run = startRun("Long job")
        run.status = "unknown"
        run.streamGone = true
        local.dropAllConnections()
        waitTag("restartNotice", 15000)
        shot("10-restart-notice")
        compose.onNodeWithTag("continue").performClick()
        until(10000) { local.resolved.contains(run.id) }
        waitGone("restartNotice", 10000)
    }

    @Test fun theDetailsShowModelUsedTokensAndFallback() {
        local.servedModel = "anthropic/claude-haiku-5-5"
        val run = startRun("Quick question")
        run.delta("Answer.")
        run.finish(output = "Answer.")
        waitTag("answeredBy", 10000); waitFor("Answered by claude-haiku-5-5, not ")
        compose.onNodeWithTag("answeredBy").performClick(); waitTag("replyDetails", 10000)
        waitFor("Total tokens"); waitFor("claude-haiku-5-5")
    }

    @Test fun failedRunShowsPlainReasonAndSendAgain() {
        val run = startRun("Do the thing")
        run.finish("failed", output = "", usage = null, error = "Tool budget exhausted after 90 iterations", transcript = emptyList())
        waitTag("errorCard", 10000)
        waitFor("Local couldn't finish this.")
        waitFor("Tool budget exhausted")
        shot("11-error-failed")
        compose.onNodeWithText("Send again").performClick()
        until { local.runs.size == 2 }
    }

    @Test fun providerRateLimitNeverOffersTheOtherAgent() {
        val run = startRun("Do the thing", arrayOf("Local" to local, "Cloud" to cloud))
        run.finish("failed", output = "", usage = null, error = "Provider returned 429: rate limit exceeded", transcript = emptyList())
        waitFor("Too many requests to the model just now.", 10000)
        assertTrue(!has("Cloud instead")); assertTrue(has("Do the thing"))
    }

    @Test fun rejectedKeySaysSoAndOffersEditAgent() {
        val s = local.newSession("Web server")
        val wrong = FakeHermes(apiKey = "a-different-key-0123456789")
        // Same server, wrong key: point the agent at `local` but with a key it doesn't accept.
        val h = UiHarness("Local" to wrong)
        h.write { updateAgent("agent-0") { it.copy(baseUrl = local.baseUrl) } }
        h.graph.forgetKey("agent-0")
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.onNodeWithTag("newChat").performClick()
        waitTag("composer")
        compose.onNodeWithTag("composer").performTextInput("hello")
        compose.onNodeWithTag("send").performClick()
        waitFor("Local rejected the key.", 10000)
        waitFor("Not sent"); waitFor("Your message is kept here.")
        compose.onNodeWithText("Edit agent").performClick()
        waitTag("fieldKey")
        wrong.close()
        assertTrue(s.messages.isEmpty())
    }

    @Test fun restartingAgentWaitsThenSends() {
        local.runPost503.set(1)
        local.retryAfterS = 2
        val s = local.newSession("Web server")
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Web server")
        compose.onNodeWithText("Web server").performClick()
        waitTag("composer")
        compose.onNodeWithTag("composer").performTextInput("hello")
        compose.onNodeWithTag("send").performClick()
        waitFor("Local is restarting.")
        until(10000) { local.runs.isNotEmpty() }
        assertEquals(s.id, local.runs.values.single().sessionId)
    }

    @Test fun everyErrorCaseHasItsPlainMessage() {
        val cases = listOf(
            RunError.Unreachable to "Can't reach Local. Is Tailscale on?",
            RunError.KeyRejected to "Local rejected the key.",
            RunError.RateLimited(null) to "Local is limiting requests.",
            RunError.Restarting(null) to "Local is restarting.",
            RunError.Failed("boom") to "Local couldn't finish this.",
            RunError.ReadOnly to "This chat belongs to another Hermes app and is read-only here.",
        )
        cases.forEach { (e, msg) -> assertEquals(msg, errorWords(e, "Local").first) }
        compose.setContent {
            TalariaTheme {
                androidx.compose.foundation.layout.Column(Modifier.background(T.bg).padding(12.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    cases.forEach { (e, _) -> ErrorCard(e, "Local") {} }
                }
            }
        }
        cases.forEach { (_, msg) -> compose.onNodeWithText(msg).assertExists() }
        assertTrue(!has("409") && !has("401") && !has("503"))
        assertTrue("never the other agent in an error", !has("Cloud"))
        shot("12-error-cards")
    }
}


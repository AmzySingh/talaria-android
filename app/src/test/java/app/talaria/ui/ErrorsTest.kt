package app.talaria.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelLimit
import app.talaria.run.RunError
import app.talaria.run.Why
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.chat.Fix
import app.talaria.ui.chat.errorWords
import app.talaria.ui.chat.fixFor
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.onRoot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import java.time.Instant
import java.time.temporal.ChronoUnit

/** §7.11: every failure in plain words with one fix, the text kept, and a silent task that says so. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ErrorsTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes().also { it.modelProvider = "openai-codex" to "OpenAI Codex" }
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private val soon = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
    private fun limit(at: String? = soon.toString()) = buildJsonObject { put("scope", "account"); at?.let { put("resets_at", it) } }
    private fun looks() = local.requests.count { it.path == "/api/model/options" }

    private fun start(text: String = "Do the thing", vararg others: Pair<String, FakeHermes>, http: okhttp3.OkHttpClient = app.talaria.api.HermesClient.defaultHttp()): FakeHermes.Run {
        local.newSession("Web server"); h = UiHarness("Local" to local, *others, http = http)
        // the agent's own default model: the picker has no choice of its own
        h.write { updateAgent("agent-0") { it.copy(lastModel = null, lastProvider = null) } }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") && h.graph.models.options.value.isNotEmpty() }
        return ask(text)
    }
    private fun ask(text: String): FakeHermes.Run {
        val n = local.runs.size
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.size > n && hasTag("liveLine") }; val run = local.latestRun()
        // The phone has the task once its id is back (a real socket): time passed before that would race ahead of it.
        until { h.graph.runs.trackers.value.any { it.state.value.runId == run.id } }; return run
    }
    private fun failed(run: FakeHermes.Run, error: String, transcript: List<JsonObject> = listOf(own())) { run.finish("failed", output = "", usage = null, error = error, transcript = transcript); until(10_000) { hasTag("errorCard") } }
    private fun own() = local.msg("assistant", "Your request was not processed.", buildJsonObject { put("display_kind", "failed_turn") })
    private fun tap(text: String) { compose.onNode(hasText(text) and androidx.compose.ui.test.hasClickAction()).performClick(); idle() }

    /** The owner's bug: what the service itself said is on the card, so it can be told apart; "wait a minute" only for per-minute. */
    @Test fun theCardShowsWhatTheServiceSaid() {
        val run = start(); failed(run, "HTTP 429: Too many requests")
        until { has("The model's service is refusing requests right now.") }
        assertTrue("its own words, dimmed under the title", has("Too many requests")); assertFalse(has("Wait a minute"))
    }
    @Test fun perMinuteStillSaysWaitAMinuteAndWhy() {
        val run = start(); failed(run, "HTTP 429: Rate limit reached for requests per min (RPM): Limit 3, Used 3.")
        until { has("Wait a minute") }; assertTrue(has("Rate limit reached for requests per min"))
    }

    /** The owner's case: ChatGPT's allowance used up, with its reset time, and that another model doesn't get round it here. */
    @Test fun anAllowanceUsedUpSaysUntilWhenAndWhy() {
        val until = Instant.now().plus(3, ChronoUnit.DAYS).toEpochMilli()
        val e = RunError.Failed("Codex provider quota exhausted (429); retry after 319581s. Credentials are still valid.", Why.Limit, untilMs = until, otherModel = true)
        val (title, body) = errorWords(e, "Homelab")
        assertEquals("ChatGPT's allowance is used up until ${app.talaria.run.Failure.moment(until)}.", title)
        assertTrue(body!!, "On this Hermes version, picking another model doesn't get round it." in body)
        assertEquals("no button that says otherwise", Fix.None, fixFor(e))
        // the chat now on DeepSeek, with a limit of its own on record: the card still names ChatGPT
        assertTrue(errorWords(e, "Homelab", ModelLimit("DeepSeek", until + 1000, "x")).first.startsWith("ChatGPT's allowance"))
        assertEquals("The model's limit is reached.", errorWords(RunError.Failed("HTTP 429: The usage limit has been reached", Why.Limit), "Homelab").first)
    }

    /** Looked at again once that time has passed: it says so, and the message can go again. */
    @Test fun anAllowanceThatShouldBeBackSaysSoAndOffersToSendAgain() {
        val past = System.currentTimeMillis() - 1
        val e = RunError.Failed("Codex provider quota exhausted (429); retry after 60s.", Why.Limit, untilMs = past, otherModel = true)
        assertEquals("ChatGPT's allowance was used up." to "It should have reset ${app.talaria.run.Failure.moment(past)}.", errorWords(e, "Homelab"))
        assertEquals(Fix.SendAgain, fixFor(e)); assertEquals(Fix.SendAgain, fixFor(e.copy(otherModel = false)))
        // The agent reports a later time for that service: that one counts. Another service's says nothing about it.
        val later = ModelLimit("ChatGPT", soon.toEpochMilli(), "x")
        assertTrue(errorWords(e, "Homelab", later).second!!.startsWith("It resets ")); assertEquals(Fix.None, fixFor(e, later))
        assertEquals(Fix.SendAgain, fixFor(e, later.copy(provider = "DeepSeek")))
    }

    @Test fun everyCaseHasItsWordsAndOneFix() {
        val want = mapOf(
            Why.Limit to ("The model's limit is reached." to Fix.ChooseModel), Why.PerMinute to ("Too many requests to the model just now." to Fix.SendAgain),
            Why.Throttled to ("The model's service is refusing requests right now." to Fix.SendAgain),
            Why.Credit to ("The model's account is out of credit." to Fix.ChooseModel), Why.SignIn to ("Local is signed out of its model." to Fix.SendAgain),
            Why.BadKey to ("The model service rejected Local's key." to Fix.ChooseModel), Why.Plan to ("This model isn't in the plan." to Fix.ChooseModel),
            Why.Gone to ("This model isn't available." to Fix.ChooseModel), Why.Refused to ("The model refused this request." to Fix.ChangeText),
            Why.Compressing to ("Shortening this chat." to Fix.SendAgain),
            Why.TooLong to ("This chat is too long for the model." to Fix.NewChat), Why.CutOff to ("The reply was cut off." to Fix.SendAgain),
            Why.Down to ("The model isn't answering." to Fix.SendAgain), Why.Restarted to ("Local restarted before it finished." to Fix.SendAgain),
            Why.Empty to ("The model sent an empty reply." to Fix.SendAgain), Why.Unknown to ("Local couldn't finish this." to Fix.SendAgain),
        )
        assertEquals(Why.entries.toSet(), want.keys)
        val l = ModelLimit("ChatGPT", soon.toEpochMilli(), "x")
        for ((why, w) in want) {
            val e = RunError.Failed("HTTP 500 at https://a.example.com/x", why)
            assertEquals(w.first, errorWords(e, "Local").first); assertEquals(w.second, fixFor(e))
            for (lim in listOf(null, l)) errorWords(e, "Local", lim).let { (a, b) -> for (bad in listOf("HTTP", "500", "http", "example", "Cloud", "null")) assertFalse("$why $a $b", bad in a || bad in b.orEmpty()) }
        }
        assertEquals("ChatGPT's limit is reached.", errorWords(RunError.Failed(null, Why.Limit), "Local", l).first)
        assertTrue(errorWords(RunError.Failed(null, Why.Limit), "Local", l).second!!.startsWith("It resets "))
        assertEquals("Local doesn't know when it resets.", errorWords(RunError.Failed(null, Why.Limit), "Local", l.copy(resetsAtMs = null)).second)
        assertTrue(errorWords(RunError.Failed(null, Why.Down), "Local", l).second!!.startsWith("ChatGPT reports a limit until "))
        assertEquals("Your phone has no internet.", errorWords(RunError.Unreachable, "Local", phoneOffline = true).first)
        assertEquals("Still shortening this chat." to "Wait a moment, then send again.", errorWords(RunError.Failed("x", Why.Compressing, retried = true), "Local"))
        assertEquals(Fix.Cancel, fixFor(RunError.Compressing(System.currentTimeMillis() + 10_000)))
    }

    /** The owner's live example, without a fallback: it ends by itself, says the limit and its time, and the text is kept. */
    @Test fun aLimitSaysWhenItResetsAndKeepsTheText() {
        val run = start("Do the thing", "Cloud" to FakeHermes()); local.modelLimit = limit()
        failed(run, "HTTP 429: The usage limit has been reached")
        until { has("ChatGPT's limit is reached.") && has("It resets ") }
        assertFalse(has("429")); assertFalse("never the other agent", has("Cloud instead")); assertFalse(has("Your request was not processed"))
        idle(); compose.onRoot().captureRoboImage("../docs/screenshots/36-limit.png")
        tap("Choose another model")
        until { has("claude-haiku-5-5") }
        assertEquals("Do the thing", h.graph.drafts[app.talaria.data.chatKey("agent-0", local.sessions.keys.first { it == run.sessionId })].text)
        assertEquals("nothing is sent by itself", 1, local.runs.size)
    }

    @Test fun choosingAModelNeverOverwritesWhatIsBeingTyped() {
        val run = start(); failed(run, "HTTP 404: The model `x` does not exist or you do not have access to it.")
        compose.onNodeWithTag("composer").performTextInput("half a thought"); tap("Choose another model"); idle()
        assertEquals("half a thought", h.graph.drafts[app.talaria.data.chatKey("agent-0", run.sessionId)].text); assertTrue(has("Do the thing"))
    }

    @Test fun aRefusedRequestCanBeReworded() {
        val run = start(); failed(run, "content_policy_blocked: HTTP 400: flagged", emptyList()); tap("Change the text")
        assertEquals("Do the thing", h.graph.drafts[app.talaria.data.chatKey("agent-0", run.sessionId)].text); assertEquals(1, local.runs.size)
    }

    @Test fun aChatThatIsTooLongGoesOnInANewOne() {
        val run = start(); failed(run, "This conversation has grown too long for gpt-5.5.", emptyList()); tap("New chat with this")
        until { has("Local is ready") }; assertTrue(has("Do the thing")); assertEquals(1, local.runs.size)
    }

    @Test fun sendAgainSendsOnce() {
        val run = start(); failed(run, "HTTP 503: Service unavailable."); until { has("The model isn't answering.") }
        tap("Send again"); until { local.runs.size == 2 }; idle(); assertEquals(2, local.runs.size); assertEquals("Do the thing", local.latestRun().input)
    }

    /** The stream was missed: the status has no error, and its output is Hermes's error text with a server path, not a reply. */
    @Test fun aFailedTasksOutputIsNeverShownAsTheReply() {
        val run = start(); run.streamGone = true; local.dropAllConnections()
        run.finish("failed", output = "The provider rejected the request. Pick another model or check the details in `/srv/agent/logs/agent.log`.", usage = null, error = null, transcript = listOf(own()))
        until(15_000) { hasTag("errorCard") }; idle()
        assertFalse(has("agent.log")); assertFalse(has("/srv")); assertTrue(has("Local couldn't finish this."))
    }

    @Test fun halfAReplyStaysAboveTheCard() {
        val run = start(); run.delta("The first half"); until { has("The first half") }
        failed(run, "peer closed connection without sending complete message body"); until { has("The reply was cut off.") }; idle(); assertTrue(has("The first half"))
    }

    /** Signed out: Hermes saves not even the question. The phone's copy is the only one, also after the app is killed. */
    @Test fun aMessageTheAgentNeverSavedIsKept() {
        val run = start("My only copy"); local.sessions[run.sessionId]!!.messages.clear()
        failed(run, "Codex auth is missing access_token. Run x", emptyList()); until { has("Local is signed out of its model.") }; assertTrue(has("My only copy"))
        val again = UiHarness("Local" to local, restartOf = h); until { again.graph.keptReplies.of(app.talaria.data.chatKey("agent-0", run.sessionId)).isNotEmpty() }
        val m = app.talaria.chat.ChatModel(again.graph, again.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(run.sessionId))
        until { !m.refreshing }
        val t = m.shownTurns(emptyList()).single(); assertEquals("My only copy", t.userText); assertEquals("The agent didn't keep this message.", t.notice)
    }

    /** #221: it was first tapped when the agent was off. What counts is when it was really sent, also after a restart. */
    @Test fun aKeptMessageSaysWhenItWasReallySent() {
        val first = start("Is it up?"); first.finish(output = "Yes."); until(15_000) { h.graph.runs.trackers.value.isEmpty() }; idle()
        local.reachable = false; compose.onNodeWithTag("composer").performTextInput("My only copy"); compose.onNodeWithTag("send").performClick()
        until(20_000) { hasTag("fix") && h.graph.runs.trackers.value.any { it.state.value.sendFailed } }
        val tapped = h.graph.runs.trackers.value.single().state.value.startedAtMs
        Thread.sleep(1_500); local.reachable = true; compose.onNodeWithTag("fix").performScrollTo().performClick()
        until(20_000) { local.runs.size == 2 && h.graph.runs.trackers.value.any { it.state.value.runId == local.latestRun().id } }
        val run = local.latestRun(); val sent = h.graph.runs.trackers.value.single().state.value.sentAtMs!!; assertTrue(sent >= tapped + 1_500)
        local.sessions[run.sessionId]!!.messages.removeAll { "My only copy" in it.toString() }
        failed(run, "Codex auth is missing access_token. Run x", emptyList())
        val again = UiHarness("Local" to local, restartOf = h); until { again.graph.keptReplies.of(app.talaria.data.chatKey("agent-0", run.sessionId)).isNotEmpty() }
        val m = app.talaria.chat.ChatModel(again.graph, again.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(run.sessionId))
        until { !m.refreshing }
        val t = m.shownTurns(emptyList()).last(); assertEquals("My only copy", t.userText); assertEquals(sent, t.sentAtMs)
    }

    @Test fun anEmptyReplySaysSo() {
        val run = start(); run.finish(output = "", transcript = listOf(local.msg("assistant", "[SILENT]")))
        until(15_000) { has("The model sent an empty reply.") }; assertFalse(has("[SILENT]"))
    }

    @Test fun hermesOwnLinesAreNotTheOwners() {
        val rows = listOf(local.msg("user", "go"), local.msg("assistant", "Half", buildJsonObject { put("finish_reason", "length") }), local.msg("user", "[System: The previous response was cut off by the length limit. Continue.]"), local.msg("assistant", "and the rest"))
        val s = local.newSession("x"); with(local) { rows.forEach { s.addMessage(it) } }
        val page = kotlinx.coroutines.runBlocking { UiHarness("Local" to local).graph.client("agent-0")!!.messages(s.id, 30).data }
        assertEquals(listOf("go" to "Half\n\nand the rest"), app.talaria.history.Transcript.turns(page).map { it.userText to it.answer })
    }

    // ---- silent tasks ----

    /** In small steps: the app's looks at the agent are real requests, and the clock mustn't run past them. */
    private fun pass(ms: Long) { var left = ms; while (left > 0) { val d = minOf(left, 5_000L); compose.mainClock.autoAdvance = false; compose.mainClock.advanceTimeBy(d); compose.mainClock.autoAdvance = true; left -= d; ShadowLooper.idleMainLooper(); compose.waitForIdle(); Thread.sleep(25); ShadowLooper.idleMainLooper(); compose.waitForIdle() }; idle() }

    /** Under the full writing space nobody sees the task: nothing is asked for it. Seen again, its silence begins anew. */
    @Test fun underTheFullWritingSpaceItsSilenceIsntLookedInto() {
        start(); compose.onNodeWithTag("composer").performTextInput("half typed"); idle()
        fun tap(t: String) { compose.onNodeWithTag(t, useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); idle() }
        tap("deskGrip"); tap("deskGrip"); assertFalse(hasTag("conversation")); local.modelLimit = limit(); val n = looks(); pass(70_000); assertEquals(n, looks())
        tap("writingHalf"); assertFalse(hasTag("silence")); pass(11_000); until { looks() == n + 1 }; until { hasTag("silence") }
    }
    @Test fun aSilentTaskSaysTheLimitWhenItIsNew() {
        start(); local.modelLimit = limit(); val n = looks()
        pass(11_000); until { looks() == n + 1 }; until { hasTag("silence") }
        assertTrue(has("ChatGPT's limit is reached until ") && has("Stop to choose another model.")); assertTrue(hasTag("silenceStop"))
        idle(); compose.onRoot().captureRoboImage("../docs/screenshots/37-silent.png")
        compose.onNodeWithTag("silenceStop").performClick(); until { local.requests.any { it.path.endsWith("/stop") } }; assertEquals("stopping sends nothing", 1, local.runs.size)
    }

    /** Each way to stop says so when the task goes on. */
    @Test fun aStopThatDidNotArriveIsSaid() {
        start(); local.stopAlways = 502; local.modelLimit = limit(); pass(11_000); until { hasTag("silenceStop") }; assertFalse(has("Couldn't reach Local. Try again."))
        compose.onNodeWithTag("silenceStop").performClick(); until { has("Couldn't reach Local. Try again.") }
        assertEquals("the task goes on", null, h.graph.runs.trackers.value.single().state.value.outcome)
    }
    @Test fun aTypedStopThatDidNotArriveIsSaid() {
        start(); local.stopAlways = 502
        typeStop(); until { has("Couldn't reach Local. Try again.") }; assertEquals("the task goes on", null, h.graph.runs.trackers.value.single().state.value.outcome)
    }

    private fun typeStop() { compose.onNodeWithTag("composer").performTextInput("/stop"); until { hasTag("slash-/stop") }; compose.onNodeWithTag("slash-/stop").performClick() }

    /** The answer to Stop can take a while: the owner may be back on the list by then. */
    @Test fun aStopThatFailsAfterLeavingTheChatIsSaidToo() {
        val answer = java.util.concurrent.CountDownLatch(1); val asked = java.util.concurrent.CountDownLatch(1)
        start(http = app.talaria.api.HermesClient.defaultHttp().newBuilder().addInterceptor { c -> if (c.request().url.encodedPath.endsWith("/stop")) { asked.countDown(); answer.await() }; c.proceed(c.request()) }.build())
        try {
            local.stopAlways = 502; typeStop(); until { asked.count == 0L }
            compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle(); assertFalse(has("Couldn't reach Local. Try again."))
        } finally { answer.countDown() }
        until { has("Couldn't reach Local. Try again.") }; assertTrue(hasTag("newChat"))
    }

    /** An agent taken off the phone meanwhile has no name here any more. */
    @Test fun aStopThatFailedNamesNobodyItDoesNotKnow() {
        start(); local.stopAlways = 502; h.write { removeAgent("agent-0") }; until { h.graph.agents.value.isEmpty() }; idle()
        compose.onNodeWithTag("stop").performClick(); until { has("Couldn't reach ") }; assertTrue(has("Couldn't reach the agent. Try again."))
    }

    /** Beside a silent task it stops that one, whatever else began in the chat since. */
    @Test fun stopBesideASilentTaskStopsThatOne() {
        val silent = start(); local.modelLimit = limit(); pass(11_000); until { hasTag("silenceStop") }
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], silent.sessionId, "Another thing", app.talaria.run.ModelChoice(null, null, null))) }
        until { local.runs.size == 2 && h.graph.runs.trackers.value.count { it.state.value.runId != null } == 2 && has("Another thing") }; idle()
        compose.onNodeWithTag("silenceStop").performScrollTo().performClick(); until { local.requests.any { it.path.endsWith("/stop") } }
        assertEquals(listOf("/v1/runs/${silent.id}/stop"), local.requests.filter { it.path.endsWith("/stop") }.map { it.path }.distinct())
    }

    @Test fun aLimitThatWasThereBeforeIsOnlyMentioned() {
        local.modelLimit = limit(); start(); pass(130_000)
        until { has("No reply yet (2 min). ChatGPT reported a limit earlier.") }; assertFalse(hasTag("silenceStop"))
    }

    @Test fun withoutAReasonItSaysOnlyThatThereIsNoReply() {
        start(); val n = looks(); pass(75_000); idle(); assertFalse(hasTag("silence"))
        pass(60_000); until { has("No reply yet (2 min).") }; pass(60_000); until { has("No reply yet (3 min).") }
        pass(600_000); assertTrue("${looks() - n} looks", looks() - n <= 2) // asked twice and never again
        assertFalse(has("limit"))
    }

    /** #54: a quiet reply on an agent that works on other tasks too: it may be waiting its turn. Hermes's live count, this task included. One look, never more. */
    @Test fun aSilentTaskOnABusyAgentSaysSo() {
        local.otherApiRuns = 1; val run = start(); val n = local.requests.count { it.path == "/health/detailed" }
        pass(11_000); until { has("Local has 2 tasks in progress, so replies may be slower.") }; assertFalse(hasTag("silenceStop"))
        run.delta("Here"); until { !hasTag("silence") }; local.otherApiRuns = 0; pass(11_000); idle() // quiet again: not looked at again, and the old look isn't said again
        assertFalse("an old look isn't news", has("in progress"))
        pass(600_000); assertEquals("looked at once", n + 1, local.requests.count { it.path == "/health/detailed" })
    }
    /** Past two minutes the time without a reply is said again: the look was at the start. */
    @Test fun afterTwoMinutesItSaysHowLong() {
        local.otherApiRuns = 2; start(); pass(11_000); until { has("Local has 3 tasks in progress") }
        pass(120_000); until { has("No reply yet (2 min).") }; assertFalse(has("in progress"))
    }
    /** Round 3 of 1.8.4: Hermes's `active_agents` comes from a status file app tasks don't update, so it says nothing here. */
    @Test fun theStatusFileCountIsNotUsed() {
        local.activeAgents = 3; start(); pass(11_000); idle(); Thread.sleep(300); idle(); assertFalse(has("in progress"))
    }
    /** Once per task, not once per visit: leaving and coming back doesn't ask again. */
    @Test fun theBusyLookIsOncePerTaskAcrossVisits() {
        local.otherApiRuns = 1; start(); val n = local.requests.count { it.path == "/health/detailed" }
        pass(11_000); until { has("in progress") }
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Back to chats"))[0].performClick(); until { hasTag("newChat") }; idle()
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; pass(11_000); idle()
        assertEquals(n + 1, local.requests.count { it.path == "/health/detailed" })
    }
    /** A Hermes that doesn't give the count is asked once all the same, and nothing is said. */
    @Test fun aHermesWithoutTheCountIsAskedOnce() {
        local.readinessShown = false; local.otherApiRuns = 2; val run = start(); val n = local.requests.count { it.path == "/health/detailed" }
        pass(11_000); idle(); Thread.sleep(300); idle(); assertFalse(has("in progress"))
        run.delta("Here"); until { !hasTag("silence") }; pass(11_000); idle(); pass(11_000); idle()
        assertEquals("looked at once", n + 1, local.requests.count { it.path == "/health/detailed" })
    }
    /** Only this task is running: nothing more is said. */
    @Test fun aSilentTaskOnAnAgentWithNothingElseSaysNothingMore() {
        local.otherApiRuns = 0; start(); pass(11_000); idle(); Thread.sleep(300); idle(); assertFalse(has("in progress")); assertFalse(hasTag("silence"))
    }
    @Test fun aSignOfLifeEndsTheSilence() {
        val run = start(); pass(125_000); until { hasTag("silence") }
        run.delta("Here"); until { !hasTag("silence") }
        run.toolStart("c1", "terminal", "sleep 600"); until { has("sleep 600") }; pass(200_000); assertFalse("a running step isn't silence", hasTag("silence"))
    }

    @Test fun nothingIsAskedWhenTheTaskIsOver() {
        val run = start(); run.delta("Done."); run.finish(output = "Done."); until { h.graph.runs.trackers.value.isEmpty() }; idle(); val n = looks()
        pass(600_000); assertEquals(n, looks()); assertFalse(hasTag("silence"))
    }

    // ---- who answered ----

    @Test fun anotherModelThatAnsweredIsNamed() {
        val run = start(); local.sessions[run.sessionId]!!.model = "fb-model"
        run.delta("Hello."); run.finish(output = "Hello."); until { hasTag("answeredBy") }
        assertTrue(has("Answered by fb-model, not claude-sonnet-5-5."))
    }
    /** #15: the run says who answered; that decides, whatever the chat's record says. */
    @Test fun theRunSaysWhoAnswered() {
        local.servedModel = "fb-model"; val run = start(); local.sessions[run.sessionId]!!.model = "claude-sonnet-5-5"
        run.delta("Hello."); run.finish(output = "Hello."); until { hasTag("answeredBy") }
        assertTrue(has("Answered by fb-model, not claude-sonnet-5-5."))
    }
    @Test fun aRunThatWasAnsweredAsAskedIsNotMentioned() {
        local.servedModel = "claude-sonnet-5-5"; val run = start(); local.sessions[run.sessionId]!!.model = "fb-model" // the chat's record is older than this run
        run.delta("Hello."); run.finish(output = "Hello."); until { h.graph.runs.trackers.value.isEmpty() }; idle(); Thread.sleep(500); idle(); assertFalse(hasTag("answeredBy"))
    }
    /** The agent's rows can't be read afterwards: the reply the phone keeps says who answered too. */
    @Test fun aKeptReplySaysWhoAnswered() {
        local.servedModel = "fb-model"; val run = start(); local.messagesFail = true
        run.delta("Hello."); run.finish(output = "Hello."); until(12_000) { hasTag("answeredBy") }
        assertTrue(has("Answered by fb-model, not claude-sonnet-5-5."))
    }
    /** An older Hermes says nothing on the run: the chat's record decides. */
    @Test fun withoutTheRunsWordTheChatsRecordDecides() {
        local.noRuntime = true; val run = start(); local.sessions[run.sessionId]!!.model = "fb-model"
        run.delta("Hello."); run.finish(output = "Hello."); until { hasTag("answeredBy") }; assertTrue(has("Answered by fb-model, not claude-sonnet-5-5."))
    }
    @Test fun oneModelThroughAnotherProviderIsTheSameModel() {
        assertTrue(app.talaria.chat.ChatModel.sameModel("anthropic/claude-sonnet-5-5", "openrouter/claude-sonnet-5-5")); assertTrue(app.talaria.chat.ChatModel.sameModel("claude-sonnet-5-5", "openrouter/claude-sonnet-5-5"))
        assertFalse(app.talaria.chat.ChatModel.sameModel("claude-sonnet-5-5", "claude-haiku-5-5"))
    }
    @Test fun theModelThatWasAskedIsNotMentioned() {
        val run = start(); local.sessions[run.sessionId]!!.model = "anthropic/claude-sonnet-5-5"
        run.delta("Hello."); run.finish(output = "Hello."); until { h.graph.runs.trackers.value.isEmpty() }; idle(); assertFalse(hasTag("answeredBy"))
    }

    // ---- nothing squeezed out ----

    private fun squeeze(scale: Float, width: Int) {
        val all = Why.entries.map { RunError.Failed("x", it) } + listOf(RunError.Unreachable, RunError.KeyRejected, RunError.RateLimited(null), RunError.Restarting(null), RunError.Compressing(System.currentTimeMillis() + 10_000), RunError.Busy)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                all.forEachIndexed { i, e -> Box(Modifier.testTag("card$i")) { ErrorCard(e, "AtomGPU Agent with a rather long name", ModelLimit("OpenRouter with a long name", soon.toEpochMilli(), "x")) {} } }
            } } }
        }
        all.forEachIndexed { i, e ->
            val label = fixFor(e).label
            compose.onNodeWithTag("card$i").performScrollTo()
            val b = compose.onNode(hasText(label) and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("card$i"))).performScrollTo().getBoundsInRoot()
            val w = (b.right - b.left).value; val hh = (b.bottom - b.top).value
            assertTrue("$e $label $b", b.left.value >= 0 && b.right.value <= width + 0.5f && w >= 48 && hh >= 35)
        }
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrow() = squeeze(1f, 320)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrowHugeText() = squeeze(2f, 320)
    @Test @Config(qualifiers = "w320dp-h640dp-notnight-xhdpi") fun narrowLight() = squeeze(1.3f, 320)
}


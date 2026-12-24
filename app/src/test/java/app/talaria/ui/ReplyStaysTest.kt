package app.talaria.ui

import app.talaria.run.send
import android.os.Looper
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Text the owner has read never leaves the screen unless the same or newer text takes its place. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReplyStaysTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(100, 200, 400, 600), endedGapsMs = listOf(100), reconnectBackoffMs = listOf(100, 200, 400))
    @After fun tearDown() { local.close() }
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle() }

    private fun open(s: FakeHermes.Session = local.newSession("Web server")): FakeHermes.Session {
        h = UiHarness("AtomGPU Agent" to local, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") } // idle: the list may still be moving
        return s
    }
    private fun ask(text: String): FakeHermes.Run {
        val n = local.runs.size
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.size > n && hasTag("liveLine") }
        return local.latestRun()
    }
    /** Looks again and again for [ms]: is [text] always there? */
    private fun stays(text: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); compose.waitForIdle(); if (!has(text)) return false; Thread.sleep(25) }
        return true
    }
    private fun tapNotification(s: FakeHermes.Session) { h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id); until { h.graph.openRequest.value == null }; idle(); until { hasTag("composer") } }

    // ---- the owner's bug: a notification for the chat that is already open ----

    private fun replies(s: FakeHermes.Session, busyMs: Long) {
        for (i in 1..5) {
            val run = ask("go $i"); run.delta("Answer number $i."); until { has("Answer number $i.") }
            run.finish(output = "Answer number $i."); Thread.sleep(busyMs)
            assertTrue("reply $i", stays("Answer number $i.", 800))
        }
        assertTrue(s.id.isNotEmpty())
    }
    @Test fun withoutANotification() = replies(open(), 400)
    @Test fun afterTappingANotificationForTheOpenChat() { val s = open(); tapNotification(s); replies(s, 0) }
    @Test fun afterTappingItWithABusyPhone() { val s = open(); tapNotification(s); replies(s, 400) }
    @Test fun afterTappingTwoQuickly() { val s = open(); h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id); compose.mainClock.advanceTimeByFrame(); tapNotification(s); replies(s, 200) }
    @Test fun afterTappingItWhileATaskRuns() {
        val s = open(); val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        tapNotification(s); until { has("The disk is fine.") }
        run.finish(output = "The disk is fine."); Thread.sleep(300)
        assertTrue(stays("The disk is fine.", 1500))
    }

    /** One screen can only take back its own mark, in whatever order they come and go. */
    @Test fun aScreenOnlyTakesBackItsOwnMark() {
        h = UiHarness("AtomGPU Agent" to local); val r = h.graph.runs; val k = chatKey("agent-0", "s")
        val old = Any(); val new = Any()
        r.show(old, k); r.show(new, k); r.hide(old); assertTrue(r.isShown(k))
        r.hide(old); assertTrue(r.isShown(k)); r.hide(new); assertFalse(r.isShown(k))
        r.show(old, k); r.show(old, chatKey("agent-0", "t")); assertFalse(r.isShown(k)); assertTrue(r.isShown(chatKey("agent-0", "t")))
    }

    /** Whatever lets go of a task: the screen that shows it keeps it until its reply is in. */
    @Test fun aTaskTheAppLetsGoOfStillEndsOnScreen() {
        open(); val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        val t = h.graph.runs.trackers.value.single()
        run.finish(output = "The disk is fine.")
        val end = System.currentTimeMillis() + 5000; while (!t.state.value.synced && System.currentTimeMillis() < end) Thread.sleep(5)
        h.graph.runs.release(t)
        assertTrue(stays("The disk is fine.", 1500)); assertTrue(hasTag("composer"))
    }

    @Test fun switchingChatsAndBack() {
        val other = local.newSession("Other chat"); val s = local.newSession("Web server"); open(s)
        val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Other chat") }
        compose.onNodeWithText("Other chat").performClick(); until { hasTag("composer") }
        run.finish(output = "The disk is fine."); Thread.sleep(300)
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") }
        assertTrue(stays("The disk is fine.", 800)); assertTrue(other.id.isNotEmpty())
    }

    // ---- a reply the agent saves late, never, or in other words ----

    private fun late(ms: Long): FakeHermes.Run {
        open(); local.finalRowDelayMs = ms
        return ask("go").also { it.delta("The disk is fine."); until { has("The disk is fine.") }; it.finish(output = "The disk is fine.") }
    }
    /** Asked again in time: nothing has to be kept on the phone. */
    private fun inTheHistoryByItself() { until { h.graph.runs.trackers.value.isEmpty() }; idle(); assertTrue(h.graph.keptReplies.of(chatKey("agent-0", local.sessions.keys.single())).isEmpty()) }
    @Test fun savedALittleLate() { late(150); assertTrue(stays("The disk is fine.", 2000)); inTheHistoryByItself() }
    @Test fun savedLate() { late(700); assertTrue(stays("The disk is fine.", 2500)); inTheHistoryByItself() }
    @Test fun savedAfterTheLastQuestion() { late(2500); assertTrue(stays("The disk is fine.", 4000)) }
    @Test fun neverSaved() {
        late(-1); assertTrue(stays("The disk is fine.", 3000))
        // the next task, a fresh look at the chat and another visit don't lose it either
        local.finalRowDelayMs = 0
        val next = ask("more"); next.delta("All good."); next.finish(output = "All good."); until { has("All good.") }
        assertTrue(stays("The disk is fine.", 1500))
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") && has("All good.") }
        until { has("The disk is fine.") }; assertTrue(stays("The disk is fine.", 1000))
    }
    @Test fun itIsNeverShownTwice() {
        late(2500); until(15_000) { local.sessions.values.single().messages.any { it.toString().contains("The disk is fine.") } }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") }; idle()
        assertEquals(1, compose.onAllNodes(hasText("The disk is fine.", substring = true)).fetchSemanticsNodes().size)
    }
    @Test fun aRewrittenReplyReplacesTheStreamedOne() {
        open(); val run = ask("go"); run.delta("It is 90 percent full."); until { has("It is 90 percent full.") }
        run.finish(output = "I was wrong, it is empty."); until { has("I was wrong, it is empty.") }
        assertTrue(stays("I was wrong, it is empty.", 1200)); assertFalse(has("90 percent"))
    }
    @Test fun aReplyRewrittenOnlyInTheHistoryIsBelievedAfterAskingAgain() {
        open(); val run = ask("go"); run.delta("It is 90 percent full."); until { has("It is 90 percent full.") }
        run.finish(output = "It is 90 percent full.", transcript = listOf(local.msg("assistant", "I can't say.")))
        until(10_000) { has("I can't say.") }; assertFalse(has("90 percent")) // never a wrong duplicate for ever
    }

    /** It asks a few times, then never again: nothing polls a chat that is done. */
    @Test fun itAsksAFewTimesAndThenStops() {
        late(-1); fun asks() = local.requests.count { it.path.endsWith("/messages") }
        until(10_000) { h.graph.runs.trackers.value.isEmpty() }; idle(); Thread.sleep(300); ShadowLooper.idleMainLooper()
        val n = asks(); assertTrue("$n", n <= 8)
        Thread.sleep(2500); ShadowLooper.idleMainLooper(); assertEquals(n, asks())
    }
    @Test fun endsWithoutAReplyAreNotAskedAboutAgain() {
        open()
        // The chat's pages, not #56's one look at whether earlier messages were summarised (once while a chat is open).
        fun pages() = local.requests.count { it.path.endsWith("/messages") && it.query["include_compacted"] == null }
        for ((status, text) in listOf("failed" to "", "cancelled" to "", "completed" to "")) {
            val before = pages()
            val run = ask("go $status"); run.finish(status, output = text, usage = null, transcript = emptyList())
            until { h.graph.runs.trackers.value.isEmpty() }; Thread.sleep(900); ShadowLooper.idleMainLooper()
            assertTrue(status, pages() - before <= 2)
        }
        assertTrue("that look is made at most once", local.requests.count { it.query["include_compacted"] != null } <= 1)
    }
    @Test fun aStoppedReplyKeepsWhatWasRead() {
        open(); val run = ask("go"); run.delta("The first half of"); until { has("The first half of") }
        run.finish("cancelled", output = "", usage = null, transcript = emptyList())
        assertTrue(stays("The first half of", 1500))
    }

    /** ChatGPT cuts the reply off and Hermes saves only its own line about it: what was read stays, also after a restart. */
    @Test fun aReplyThatWasCutOffKeepsWhatWasRead() {
        val s = open(); val run = ask("go"); run.delta("The first half of"); until { has("The first half of") }
        run.finish("failed", output = "", usage = null, error = "peer closed connection", transcript = listOf(with(local) { msg("assistant", "Your request was not processed.", kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("failed_turn")) }) }))
        assertTrue(stays("The first half of", 2000))
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        compose.onNodeWithText("Web server").performClick(); until { has("The first half of") }; assertTrue(stays("The first half of", 800))
        val m = model(UiHarness("AtomGPU Agent" to local, restartOf = h, timing = timing), s)
        until { m.shown() == listOf("go" to "The first half of") }
    }

    /** The app is killed and opened again: what the agent never saved is still there. */
    @Test fun neverSavedAndTheAppIsKilled() {
        late(-1); until(10_000) { h.graph.runs.trackers.value.isEmpty() }; idle()
        val s = local.sessions.values.single()
        val again = UiHarness("AtomGPU Agent" to local, restartOf = h, timing = timing)
        val kept = kotlinx.coroutines.runBlocking { var m = emptyMap<String, app.talaria.data.KeptReply>(); repeat(100) { m = again.graph.store.keptReplies(); if (m.isEmpty()) kotlinx.coroutines.delay(20) }; m }
        assertEquals(listOf("The disk is fine."), kept.values.map { it.text })
        val model = app.talaria.chat.ChatModel(again.graph, again.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        until { model.shownTurns(model.liveRuns(emptyList())).any { it.answer == "The disk is fine." } }
        // and it goes once the agent has it after all
        with(local) { s.addMessage(local.msg("assistant", "The disk is fine.")) }; until { !model.refreshing }; model.refreshLatest()
        until { kotlinx.coroutines.runBlocking { again.graph.store.keptReplies() }.isEmpty() }
        assertEquals(1, model.shownTurns(model.liveRuns(emptyList())).count { it.answer.contains("The disk is fine.") })
    }

    @Test fun keptUntilTheAgentHasAnotherFinalReply() {
        late(-1); until(10_000) { h.graph.runs.trackers.value.isEmpty() }; idle(); assertTrue(has("The disk is fine."))
        with(local) { sessions.values.single().addMessage(msg("assistant", "I can't say.")) }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        compose.onNodeWithText("Web server").performClick(); until { has("I can't say.") }; idle(); assertFalse(has("The disk is fine."))
    }
    @Test fun neverSavedAndTheChatWasNotOpen() {
        val other = local.newSession("Other chat"); open(); local.finalRowDelayMs = -1
        val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Other chat") }
        run.finish(output = "The disk is fine."); until(10_000) { h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") }
        assertTrue(stays("The disk is fine.", 1000)); assertTrue(other.id.isNotEmpty())
        assertEquals(1, compose.onAllNodes(hasText("The disk is fine.", substring = true)).fetchSemanticsNodes().size)
    }
    @Test fun theHistoryCannotBeReadAndTheChatIsLeft() {
        open(); val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        local.messagesFail = true; run.finish(output = "The disk is fine.")
        until(15_000) { h.graph.runs.trackers.value.all { it.state.value.synced } }; idle()
        assertEquals(1, compose.onAllNodes(hasText("The disk is fine.", substring = true)).fetchSemanticsNodes().size) // kept, but not shown beside the live one
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") }; assertTrue(stays("The disk is fine.", 600))
        local.messagesFail = false
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") && hasTag("newChat") }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") }; idle()
        until(6000) { h.graph.runs.trackers.value.isEmpty() }; assertTrue(has("The disk is fine."))
        assertEquals(1, compose.onAllNodes(hasText("The disk is fine.", substring = true)).fetchSemanticsNodes().size)
    }
    /** The agent can't be reached at the end, the app is killed: the reply is there as soon as the next start has read the saved copy. */
    @Test fun theHistoryCannotBeReadAndTheAppIsKilled() {
        open(); val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        local.messagesFail = true; run.finish(output = "The disk is fine."); until(15_000) { h.graph.runs.trackers.value.all { it.state.value.synced } }
        val again = UiHarness("AtomGPU Agent" to local, restartOf = h, timing = timing); until { again.graph.keptReplies.of(chatKey("agent-0", local.sessions.keys.single())).isNotEmpty() }
        val model = app.talaria.chat.ChatModel(again.graph, again.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(local.sessions.keys.single()))
        fun shown() = model.shownTurns(model.liveRuns(emptyList()))
        until { shown().map { it.userText to it.answer } == listOf("go" to "The disk is fine.") }
        until { !model.refreshing }; local.messagesFail = false; model.refreshLatest()
        until { again.graph.keptReplies.of(chatKey("agent-0", local.sessions.keys.single())).isEmpty() }
        assertEquals(listOf("go" to "The disk is fine."), shown().map { it.userText to it.answer })
    }
    /** What the phone kept never stands in front of the agent's fuller reply, not even before the first refresh. */
    @Test fun theAgentsReplyGoesFirst() {
        val s = open(); val run = ask("go"); run.delta("The disk is fine."); run.finish(output = "The disk is fine."); until { h.graph.runs.trackers.value.isEmpty() }; idle()
        h.graph.keptReplies.set(chatKey("agent-0", s.id), "x", app.talaria.data.KeptReply("go", System.currentTimeMillis(), "The disk")); local.messagesFail = true
        val model = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        fun answers() = model.shownTurns(emptyList()).map { it.answer }
        assertTrue("the kept part shows before the saved copy is read: ${answers()}", "The disk" !in answers()) // 1.9.5: it is read off the main thread
        until { answers().isNotEmpty() }; assertEquals(listOf("The disk is fine."), answers())
    }
    private fun model(g: UiHarness, s: FakeHermes.Session) = app.talaria.chat.ChatModel(g.graph, g.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
    private fun app.talaria.chat.ChatModel.shown() = shownTurns(liveRuns(emptyList())).map { it.userText to it.answer }

    /** The same question twice and no history to be had: two turns, also if both replies are alike. */
    @Test fun theSameQuestionTwiceWithoutHistory() {
        h = UiHarness("AtomGPU Agent" to local, timing = timing); val s = local.newSession("Web server"); local.messagesFail = true
        val k = h.graph.keptReplies; val c = chatKey("agent-0", s.id)
        k.set(c, "1", app.talaria.data.KeptReply("go", 1000, "Done.")); k.set(c, "2", app.talaria.data.KeptReply("go", 2000, "Done.")); k.set(c, "3", app.talaria.data.KeptReply("go", 3000, "Not this time."))
        val first = model(h, s); until { first.shown().size == 3 } // once the saved copy is read, off the main thread
        assertEquals(listOf("go" to "Done.", "go" to "Done.", "go" to "Not this time."), first.shown())
        // and with only one of the questions in the history
        local.messagesFail = false; with(local) { s.addMessage(msg("user", "go")) }
        val m = model(h, s); until { !m.refreshing && m.history.isNotEmpty() }
        assertEquals(listOf("Done.", "Done.", "Not this time."), m.shown().map { it.second }.sorted())
    }
    /** The next task's reply has the same words: the first one's is still missing. */
    @Test fun theNextTaskSaysTheSame() {
        h = UiHarness("AtomGPU Agent" to local, timing = timing); val s = local.newSession("Web server"); val at = System.currentTimeMillis()
        with(local) { s.addMessage(msg("user", "first")); s.addMessage(msg("user", "second")) }
        h.graph.keptReplies.set(chatKey("agent-0", s.id), "1", app.talaria.data.KeptReply("first", at, "Done."))
        h.graph.keptReplies.set(chatKey("agent-0", s.id), "2", app.talaria.data.KeptReply("second", at + 10, "Done."))
        with(local) { s.addMessage(msg("assistant", "Done.")) }
        val m = model(h, s); until { !m.refreshing && m.history.isNotEmpty() }
        assertEquals(listOf("first" to "Done.", "second" to "Done."), m.shown())
        m.refreshLatest(); until { !m.refreshing }; assertEquals(listOf("first" to "Done.", "second" to "Done."), m.shown())
    }
    /** Pinned to its question when the history first came back; then the reply turns up below a steer. */
    @Test fun theReplyTurnsUpBelowASteer() {
        h = UiHarness("AtomGPU Agent" to local, timing = timing); val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "go")) }
        h.graph.keptReplies.set(chatKey("agent-0", s.id), "1", app.talaria.data.KeptReply("go", System.currentTimeMillis(), "The disk is fine."))
        val m = model(h, s); until { !m.refreshing && m.kept.values.singleOrNull()?.turn != null }
        with(local) { s.addMessage(msg("user", "also this")); s.addMessage(msg("assistant", "The disk is fine.")) }
        m.refreshLatest(); until { m.kept.isEmpty() }
        assertEquals(listOf("go" to "", "also this" to "The disk is fine."), m.shown())
    }
    /** Both tasks were running when the app was killed. The second is over first: its reply isn't the first one's. */
    @Test fun twoRestoredTasks() {
        val s = local.newSession("Web server"); val first = UiHarness("AtomGPU Agent" to local, timing = timing)
        val agent = run { until { first.graph.agents.value.isNotEmpty() }; first.graph.agents.value.single() }
        val choice = app.talaria.run.ModelChoice(null, null, null)
        first.graph.runs.send(agent, s.id, "first", choice); until { local.runs.size == 1 }; val a = local.latestRun()
        Thread.sleep(20); first.graph.runs.send(agent, s.id, "second", choice); until { local.runs.size == 2 }; val b = local.latestRun()
        until { kotlinx.coroutines.runBlocking { first.graph.store.activeRuns().count { it.runId != null } } == 2 }
        first.graph.runs.trackers.value.forEach { first.graph.runs.release(it) } // killed
        local.finalRowDelayMs = -1; a.delta("First reply.")
        val again = UiHarness("AtomGPU Agent" to local, restartOf = first, timing = timing); h = again
        until { again.graph.runs.trackers.value.size == 2 && again.graph.runs.trackers.value.any { it.state.value.answer == "First reply." } }
        a.finish(output = "First reply."); local.finalRowDelayMs = 0; b.delta("Second reply."); b.finish(output = "Second reply.")
        until(10_000) { again.graph.runs.trackers.value.isEmpty() }
        val m = model(again, s); until { !m.refreshing && m.history.isNotEmpty() }
        assertEquals(listOf("first" to "First reply.", "second" to "Second reply."), m.shown())
    }
    /** More steps than the page holds, the reply isn't saved, and nobody is looking when it ends. */
    @Test fun aLongTaskThatEndsWhileAway() {
        local.newSession("Other chat"); open(); local.finalRowDelayMs = -1
        val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Other chat") }
        run.finish(output = "The disk is fine.", transcript = (1..110).flatMap { listOf(local.toolCallMsg("c$it", "terminal", "{}"), local.toolResultMsg("c$it", "terminal", "ok")) } + local.msg("assistant", "The disk is fine."))
        until(10_000) { h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") }; assertTrue(stays("The disk is fine.", 1500))
    }
    /** Another task starts in the chat while the first one's reply is still being looked for, with nobody looking. */
    @Test fun anotherTaskStartsMeanwhile() {
        local.newSession("Other chat"); val s = open(); local.finalRowDelayMs = -1
        val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Other chat") }
        run.finish(output = "The disk is fine."); Thread.sleep(50)
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "and now", app.talaria.run.ModelChoice(null, null, null)); until { local.runs.size == 2 }
        local.finalRowDelayMs = 0; val next = local.latestRun(); next.delta("All good."); next.finish(output = "All good."); until(10_000) { h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithText("Web server").performClick(); until { has("The disk is fine.") && has("All good.") }; idle()
        val model = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        until { model.shownTurns(emptyList()).size == 2 } // the saved copy is read off the main thread (1.9.5)
        assertEquals(listOf("go" to "The disk is fine.", "and now" to "All good."), model.shownTurns(emptyList()).map { it.userText to it.answer })
    }
    @Test fun aWaitingMessageIsNotHeldUpByAMissingReply() {
        open(); local.finalRowDelayMs = -1; val run = ask("go"); run.delta("The disk is fine."); until { has("The disk is fine.") }
        assertTrue(h.queue(h.graph.runs.trackers.value.single(), "then this"))
        fun asks() = local.requests.count { it.path.endsWith("/messages") }
        val before = asks(); run.finish(output = "The disk is fine."); until(3000) { local.runs.size == 2 }
        assertTrue("${asks() - before}", asks() - before <= 2) // not asked again and again first
        assertTrue(stays("The disk is fine.", 800))
        local.finalRowDelayMs = 0; val next = local.latestRun(); next.delta("All good."); next.finish(output = "All good."); until { has("All good.") }
        assertTrue(stays("The disk is fine.", 800))
    }

    // ---- what is said while working stays readable ----

    @Test fun commentaryStaysReadableWhileTheNextStepRuns() {
        open(); val run = ask("go")
        run.delta("Let me look at the disk first."); until { has("Let me look at the disk first.") }
        run.toolStart("c1", "terminal", "df -h"); until { hasTag("commentary") }
        assertTrue(stays("Let me look at the disk first.", 600))
        run.toolDone("c1", "terminal"); run.delta("It is fine."); until { has("It is fine.") }
        assertTrue(has("Let me look at the disk first.")) // newer text comes below it: no jump
        run.delta(" Now the logs."); run.toolStart("c2", "terminal", "tail"); until { has("It is fine. Now the logs.") && !has("Let me look at the disk first.") }
        run.toolDone("c2", "terminal"); run.delta("All done."); run.finish(output = "All done.")
        until { has("All done.") && !hasTag("commentary") }
        assertTrue(stays("All done.", 800))
    }
    @Test fun anOldTaskWithoutAReplyShowsTheLastThingItSaid() {
        val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "go")); s.addMessage(toolCallMsg("c1", "terminal", "{}", content = "Let me look.")); s.addMessage(toolResultMsg("c1", "terminal", "ok")) }
        open(s); until { has("Let me look.") }; assertTrue(hasTag("lastNote"))
    }
    @Test fun aTaskThatEndsWithoutAReplyStillShowsTheLastThingItSaid() {
        open(); val run = ask("go")
        run.delta("Let me look."); until { has("Let me look.") }
        run.toolStart("c1", "terminal", "df -h"); until { hasTag("commentary") }
        run.finish("failed", output = "", usage = null, error = "boom", transcript = listOf(local.toolCallMsg("c1", "terminal", "{}", content = "Let me look.")))
        assertTrue(stays("Let me look.", 1500))
    }

    @Suppress("unused") private fun looper() = Shadows.shadowOf(Looper.getMainLooper())
}

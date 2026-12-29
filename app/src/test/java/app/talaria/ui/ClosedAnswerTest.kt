package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** An answer typed in the box for a question: kept when the question closes, never sent as a message, one at a time. */
class ClosedAnswerTest : UiTest() {
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun type(t: String) = compose.onNodeWithTag("composer").performTextInput(t)
    private fun back() = compose.onNodeWithContentDescription("Back to chats").performClick()
    private fun box(t: String) = compose.onNodeWithTag("composer").assertTextEquals(t)

    private fun startRun(): FakeHermes.Run {
        local.newSession("Web server")
        show()
        openChat()
        type("Restart nginx please")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        waitTag("liveLine")
        return local.runs.values.single()
    }

    private fun answering(run: FakeHermes.Run, id: String = "q", question: String = "Which port?") {
        run.clarify(id, question, listOf("22", "443"))
        waitFor(question)
        // DEC-10: an empty box is the answer by itself; over words typed for the task, only once the card is tapped (its first moment over).
        until { canReach("questionCard") }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle()
        if (canReach("ownWords")) compose.onNodeWithTag("ownWords").performClick()
        waitFor("Or type your own answer…")
    }

    private fun nothingSent() = assertTrue(local.steers.isEmpty() && local.answers.isEmpty() && local.runs.size == 1)

    @Test fun aQuestionClosingWhileTypingKeepsBothTextsAndSendsNothing() {
        val run = startRun()
        type("my ordinary draft")
        answering(run)
        box("")
        type("delete everything on port 22")
        run.settle("q")
        waitTag("closedAnswer")
        box("my ordinary draft")
        shot("17-closed-answer")
        nothingSent()
        compose.onNodeWithTag("useAnswer").performClick()
        waitGone("closedAnswer")
        box("my ordinary draft\n\ndelete everything on port 22")
        idle(1000)
        nothingSent()
    }

    @Test fun discardDropsOnlyTheAnswer() {
        val run = startRun()
        type("my ordinary draft")
        answering(run); type("old answer"); run.settle("q")
        waitTag("closedAnswer")
        compose.onNodeWithTag("discardAnswer").performClick()
        waitGone("closedAnswer")
        box("my ordinary draft")
        nothingSent()
    }

    @Test fun sendPressedAsTheQuestionClosesSendsNothing() {
        val run = startRun()
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(run.sessionId))
        run.clarify("q", "Which port?", listOf("22"))
        val t = h.graph.runs.trackers.value.single()
        until { t.state.value.prompts.isNotEmpty() }
        val p: Prompt = t.state.value.prompts.single()
        m.draft = "ordinary"
        m.ownWords.answerInOwnWords(p)
        m.ownWords.setAnswer(p, "typed")
        run.settle("q")
        until { t.state.value.prompts.isEmpty() }
        m.ownWords.sendAnswer(p) // the tap was already on its way
        m.ownWords.setAnswer(p, "typed!") // and so was a keystroke
        idle(500)
        nothingSent()
        assertEquals("ordinary", m.draft)
        assertEquals(listOf("typed!"), m.ownWords.closedAnswers(emptyList()).map { it.text })
    }

    @Test fun sendIsHeldForAMomentAfterTheBoxChangesBack() {
        val run = startRun()
        type("my ordinary draft")
        answering(run); type("x")
        compose.mainClock.autoAdvance = false
        run.settle("q")
        val end = System.currentTimeMillis() + 8000
        while (h.graph.runs.trackers.value.single().state.value.prompts.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(20)
        repeat(20) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithTag("send").performClick()
        repeat(5) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        idle(1000)
        nothingSent()
        box("my ordinary draft")
    }

    @Test fun anAnswerThatArrivesTooLateIsKept() {
        val run = startRun()
        answering(run); type("too late")
        local.alreadyResolved.set(true)
        compose.onNodeWithTag("send").performClick()
        waitTag("closedAnswer")
        waitFor("too late")
        assertTrue(local.steers.isEmpty() && local.runs.size == 1)
    }

    @Test fun aSecondQuestionDoesNotGetTheFirstOnesAnswer() {
        val run = startRun()
        answering(run, "q1", "First?"); type("answer one")
        run.settle("q1")
        waitTag("closedAnswer")
        answering(run, "q2", "Second?")
        box("")
        type("answer two")
        idle(1000)
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals(Triple(run.id, "q2", "answer two"), local.answers.single())
        waitTag("closedAnswer"); waitFor("answer one")
        assertTrue(local.steers.isEmpty())
    }

    @Test fun aSecondAnswerWaitsForTheFirstOnesReply() {
        val run = startRun()
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(run.sessionId))
        run.clarify("q", "Which port?", listOf("22"))
        val t = h.graph.runs.trackers.value.single()
        until { t.state.value.prompts.isNotEmpty() }
        val p = t.state.value.prompts.single()
        m.ownWords.answerInOwnWords(p)
        local.respondDelayMs = 1500
        m.ownWords.setAnswer(p, "first"); m.ownWords.sendAnswer(p)
        m.ownWords.setAnswer(p, "second"); m.ownWords.sendAnswer(p)
        assertEquals(listOf("first" to true, "second" to false), h.graph.drafts["agent-0/${run.sessionId}"].answers.map { it.text to it.sending })
        until { local.answers.isNotEmpty() && m.ownWords.closedAnswers(emptyList()).isNotEmpty() && t.state.value.prompts.isEmpty() }
        until { h.graph.drafts["agent-0/${run.sessionId}"].answers.map { it.text to it.sending } == listOf("second" to false) }
        assertEquals(listOf("first"), local.answers.map { it.third })
        assertTrue("nothing else sent", local.steers.isEmpty() && local.runs.size == 1)
    }

    @Test fun aBuiltInCommandTypedAsAnAnswerIsAnAnswer() {
        val run = startRun()
        answering(run); type("/stop")
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("/stop", local.answers.single().third)
        assertTrue(local.requests.none { it.path.endsWith("/stop") })
    }

    @Test fun anUnsentAnswerSurvivesLeavingTheChat() {
        val run = startRun()
        answering(run); type("half an answer")
        back()
        waitFor("Web server")
        waitFor("Has a question") // #193: its row says it, so the bar doesn't
        run.settle("q")
        compose.waitUntil(8000) { !has("Has a question") }
        openChat()
        waitTag("closedAnswer"); waitFor("half an answer")
        box("")
        nothingSent()
    }

    @Test fun anOpenQuestionGetsItsHalfTypedAnswerBack() {
        val run = startRun()
        answering(run); type("half an answer")
        back()
        openChat()
        waitTag("questionCard")
        assertTrue(!canReach("closedAnswer"))
        waitFor("half an answer"); compose.mainClock.advanceTimeBy(900); compose.waitForIdle() // Send came with it: it waits a moment
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("half an answer", local.answers.single().third)
        assertTrue(run.pending.isEmpty())
    }
}

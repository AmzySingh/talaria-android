package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.run.send
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** "Send again" on a turn that ended in an error: once per tap, once per turn, never twice into the same task (SEND-6, SEND-13). */
class SendAgainTest : UiTest() {
    private fun settle(ms: Long = 400) { Quiet.pass(ms) }
    private fun harness() { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; flushed() }
    private fun flushed() { var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok } }
    private fun trackers() = h.graph.runs.trackers.value

    /** A chat's screen, once the agent's models are in. */
    private fun model(s: FakeHermes.Session, name: String? = s.model) = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = name)).also { until { h.graph.models.options.value["agent-0"] != null } }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun say(m: ChatModel, text: String) = ui { m.draft = text; m.send() }
    private fun shown(): FakeHermes.Session {
        val s = local.newSession("Web server"); harness(); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; compose.waitForIdle(); return s
    }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }

    @get:Rule override val compose = createComposeRule()

    // ---- SEND-6, SEND-13: sending again ----

    @Test fun sendAgainPutsTheOldWordsBelowWhatIsInTheBoxOnce() {
        harness(); val m = model(local.newSession("x"))
        ui { m.draft = "other words"; m.resendWithout("Look at this") }; assertEquals("other words\n\nLook at this", m.draft)
        ui { m.resendWithout("Look at this") }; assertEquals("a second tap adds nothing", "other words\n\nLook at this", m.draft)
        ui { m.draft = "Look at this too"; m.resendWithout("Look at this") }; assertEquals("words that only begin the same aren't it", "Look at this too\n\nLook at this", m.draft)
        ui { m.draft = ""; m.resendWithout("Look at this") }; assertEquals("Look at this", m.draft)
    }

    @Test fun aSecondTapOnSendAgainIsNotASecondTask() {
        harness(); val m = model(local.newSession("x"))
        val lock = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
        until { lock.tryLock() }; ui { m.resend("Again"); m.resend("Again"); lock.unlock() }
        until { local.runs.isNotEmpty() }; settle(600); assertEquals(1, local.runs.size); assertEquals(1, trackers().size)
    }

    // Review r1 (B1): the button itself, tapped as a finger does. Each turn's works once until it is known what became of it.

    private fun buttons() = compose.onAllNodes(hasText("Send again") and hasClickAction())
    /** The oldest turn's: the list is drawn from the bottom up. */
    private fun again() = buttons().let { l -> l[l.fetchSemanticsNodes().withIndex().minByOrNull { it.value.boundsInRoot.top }!!.index] }
    private fun tapAgain() { until { buttons().fetchSemanticsNodes().isNotEmpty() }; again().performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private fun live() = trackers().lastOrNull { it.state.value.outcome == null && !it.state.value.sendFailed }
    private fun accepted() = until { live()?.state?.value?.runId != null }
    private fun fail(error: String = "HTTP 500: boom") { accepted(); local.latestRun().finish("failed", output = "", usage = null, error = error, transcript = emptyList()); until(15_000) { live() == null } }
    /** A chat whose message "Again" ended in an error, with its Send again. */
    private fun failedTurn(): FakeHermes.Session { val s = shown(); type("Again"); fail(); until(15_000) { trackers().isEmpty() && buttons().fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle(); return s } // in the history by now
    private fun sentOnce(runs: Int) { assertEquals("one message", runs, local.runs.size); assertTrue("nothing added: ${local.steers}", local.steers.isEmpty()); assertNull("nothing queued", live()?.state?.value?.queued) }

    @Test fun aDoubleTapWhileTheAgentHasntAnsweredIsOneMessage() {
        failedTurn(); local.runPostDelayMs = 900; tapAgain(); settle(150); tapAgain(); val said = has("Already sent"); accepted(); sentOnce(2)
        local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") }; settle(1500); sentOnce(2); assertTrue("it says so", said)
    }
    @Test fun aDoubleTapOnATaskAlreadyAtWorkIsOneMessage() { failedTurn(); tapAgain(); accepted(); settle(150); tapAgain(); settle(600); sentOnce(2) }
    /** Two taps in one frame, while another task is going to take the words: queued once, and sent once. */
    @Test fun twoTapsBehindAnotherTaskQueueItOnce() {
        failedTurn(); local.runPostDelayMs = 900; type("Other work"); until { live() != null }
        val tap = again().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; ui { tap(); tap() }
        until { live()?.state?.value?.queued != null }; settle(300); assertEquals("Again", live()?.state?.value?.queued)
        accepted(); local.latestRun().finish(output = "Other done."); until(15_000) { local.runs.size == 3 }; assertEquals("Again", local.latestRun().input); settle(600); sentOnce(3)
    }
    /** The same turn's words while they are handed from the queue to their own task, and while that is at work; once it has ended they can go again. */
    @Test fun wordsOnTheirWayFromTheQueueAreNotSentAgain() {
        harness(); local.runPostDelayMs = 900; val m = model(local.newSession("x")); say(m, "Other work"); until { live() != null }
        ui { m.resend("Again", "turn") }; until { live()?.state?.value?.queued == "Again" }; ui { m.resend("Again", "turn") }; settle(300); assertEquals("Again", live()?.state?.value?.queued); accepted()
        local.latestRun().finish(output = "Other done."); until(15_000) { live()?.state?.value?.userText == "Again" }; ui { m.resend("Again", "turn") }; settle(200); sentOnce(1)
        accepted(); ui { m.resend("Again", "turn") }; settle(400); sentOnce(2)
        local.latestRun().finish(output = "Done."); until(15_000) { live() == null }; ui { m.resend("Again", "turn") }; until { local.runs.size == 3 }
    }
    @Test fun twoTapsIntoAnotherTaskAddItOnce() {
        failedTurn(); type("Other work"); accepted(); local.steerDelayMs = 300
        val tap = again().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; ui { tap(); tap() }
        until { local.steers.isNotEmpty() }; settle(900); assertEquals(listOf("Again"), local.steers.toList()); tapAgain(); settle(700); assertEquals(listOf("Again"), local.steers.toList()); assertNull(live()?.state?.value?.queued)
    }
    /** What must keep working: the words typed by the owner, and a new Send again once it is known how the last one ended. */
    @Test fun sendAgainWorksAgainOnceItsOutcomeIsKnown() {
        failedTurn(); tapAgain(); accepted(); type("Again"); until { local.steers.toList() == listOf("Again") } // typed: the owner's own
        fail(); assertEquals(2, local.runs.size); compose.waitForIdle(); tapAgain(); until { local.runs.size == 3 }
    }
    @Test fun sendAgainWorksAgainAfterAFailedSend() {
        failedTurn(); local.reachable = false; local.dropAllConnections(); tapAgain(); until(20_000) { hasTag("takeBack") }
        compose.onNodeWithTag("takeBack").performSemanticsAction(SemanticsActions.OnClick); until { trackers().none { it.state.value.sendFailed } }
        local.reachable = true; compose.waitForIdle(); tapAgain(); until(15_000) { local.runs.size == 2 }
    }
    @Test fun sendAgainWorksAgainOnceTakenOutOfTheQueue() {
        failedTurn(); local.runPostDelayMs = 900; type("Other work"); until { live() != null }; tapAgain(); until { live()?.state?.value?.queued == "Again" }
        val t = live()!!; h.scope.launch { t.withdrawQueue { true } }; until { t.state.value.queued == null }; tapAgain(); until { t.state.value.queued == "Again" }
    }
    /** N5: not taken because another message is just being saved: said, not silent. */
    @Test fun sendAgainWhileAnotherMessageIsBeingSavedSaysSo() {
        harness(); val toaster = Toaster(); val s = local.newSession("x"); val m = ChatModel(h.graph, h.scope, toaster, "agent-0", SessionDto(s.id))
        val lock = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
        until { lock.tryLock() }; ui { m.draft = "typed"; m.send(); m.resend("Again") }; val said = toaster.plain?.text; lock.unlock()
        until { local.runs.isNotEmpty() }; settle(600); assertEquals(listOf("typed"), local.runs.values.map { it.input }); assertTrue("$said", said == "Still saving your last message. Please try again.")
    }
}

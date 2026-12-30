package app.talaria.notify

import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #197, OUT-10: which of the two comes last, what a tap on Stop has to say or the task's end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = app.talaria.TalariaApp::class)
class StopPlaceTest : NoticeTest() {
    /** The task's end came before what the tap had to say: "Stopping it." is never put over it. */
    @Test fun stoppingNeverComesAfterTheEnd() {
        away(); val g = h.graph; var said = 0
        g.notices.stopTapped("x"); g.notices.sayStop("x", ends = true) { said++ }; assertEquals("the task goes on: it is said", 1, said)
        val (t, run) = running(); g.notices.stopTapped(t.localId)
        run.finish("cancelled", output = "", usage = null, transcript = emptyList()); until("stopped") { titles() == listOf("Stopped · check disks") }
        g.notices.sayStop(t.localId, ends = true) { said++ }; assertEquals("it has ended: it isn't", 1, said)
    }

    /** Its task ended with the app, and nobody follows it any more: no end is coming to take its place. */
    @Test fun aStopNobodyFollowsAnyMoreIsTakenBack() {
        away(); val sid = home.newSession("Disks").id
        Notifier.notice(h.context, Notifier.CH_DONE, "check disks", "Stopping it.", "agent-0", sid, tag = Notifier.stoppedTag("old"), about = Notifier.stopAbout("old"))
        assertEquals(listOf("Stopping it."), texts())
        killedAndBack(); until("taken back") { active().isEmpty() }
    }

    /** The notice that was tapped goes with its answer, also when nothing else in the app would take it back. */
    @Test fun theDeniedNoticeIsTakenBackByItsOwnAnswer() {
        away(); val (t, run) = running(); val sid = t.state.value.sessionId!!; run.approval("p1", "rm -rf build", "Delete it"); until("asked") { active().isNotEmpty() }
        val p = t.state.value.prompts.single(); val deny = Notifier.Deny(home.baseUrl, run.id, p.id, p.generation!!, "check disks", about = "older", asked = h.graph.prints.of(p))
        Notifier.notice(h.context, Notifier.CH_ATTENTION, "Needs your approval · check disks", "Homelab: rm -rf build", "agent-0", sid, deny = deny, about = "older")
        h.scope.launch { denyAndSay(h.context, h.graph, "agent-0", sid, deny) }; until("denied") { "Denied." in texts() }; settle(); assertEquals(listOf("Denied."), texts())
    }
}

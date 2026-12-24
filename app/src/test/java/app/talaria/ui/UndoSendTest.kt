package app.talaria.ui

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * #57: undo send, per agent, off by default. Until the wait is over the words stay in the box (SENDING.md: one owner), so undo,
 * leaving or a killed app all leave them there, unsent; a box that changed meanwhile isn't sent.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class UndoSendTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 300) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    /** Real time passes (the wait is timed by it), the screen keeps up. */
    private fun passes(ms: Long) { val end = System.currentTimeMillis() + ms; compose.waitUntil(ms + 5000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() >= end } }
    private lateinit var h: UiHarness
    private lateinit var sid: String

    private fun open(undo: Boolean, undoMs: Long = 1500) {
        sid = with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello.")) } }.id
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = undoMs)); nav = Navigator(Screen.List)
        h.write { updateAgent("agent-0") { it.copy(undoSend = undo) } }
        until { h.graph.agents.value.single().undoSend == undo }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("Hello.") }; settle()
    }
    private lateinit var nav: Navigator
    private fun send(text: String) {
        compose.onNodeWithTag("composer").performTextInput(text); compose.waitForIdle()
        compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
    }
    private fun box() = h.graph.drafts[chatKey("agent-0", sid)].text

    @Test fun offItSendsAtOnce() {
        open(undo = false, undoMs = 20_000); send("restart nginx")
        assertTrue("no wait offered", !hasTag("undoSend"))
        until(5000) { local.runs.isNotEmpty() } // well inside the 20 s it would wait
    }

    @Test fun onItWaitsThenSendsOnce() {
        open(undo = true); send("restart nginx")
        assertTrue("Undo is offered", hasTag("undoSend")); assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Sending in a few seconds", substring = true)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("nothing has left the phone", local.runs.isEmpty())
        assertEquals("the words are still the box's", "restart nginx", box())
        passes(1700); until { local.runs.isNotEmpty() }
        assertEquals(1, local.runs.size); assertEquals("restart nginx", local.runs.values.single().input)
        assertTrue(!hasTag("undoSend"))
    }

    @Test fun undoLeavesItInTheBox() {
        open(undo = true); send("restart nginx")
        compose.onNodeWithTag("undoSend").performClick(); compose.waitForIdle()
        passes(2000)
        assertTrue("never sent", local.runs.isEmpty())
        compose.onNodeWithTag("composer").assertTextEquals("restart nginx")
        compose.onNodeWithTag("composer").performTextInput(" please") // and it can be changed again
        assertEquals("restart nginx please", box())
    }

    @Test fun leavingTheChatLeavesItInTheBox() {
        open(undo = true); send("restart nginx")
        compose.onNodeWithContentDescription("Back to chats").performClick(); compose.waitForIdle()
        passes(2000)
        assertTrue("never sent", local.runs.isEmpty())
        assertEquals("restart nginx", box())
    }

    /** Something else put words in the box meanwhile (a share): that box isn't the one that was sent, so nothing goes. */
    @Test fun aBoxThatChangedMeanwhileIsNotSent() {
        open(undo = true); send("restart nginx")
        compose.runOnUiThread { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(text = Drafts.joined(it.text, "shared words")) } }
        passes(2000); until { has("Nothing was sent: the box changed meanwhile.") }
        assertTrue("not sent", local.runs.isEmpty())
        assertEquals("restart nginx\n\nshared words", box())
        assertTrue(has("Nothing was sent: the box changed meanwhile."))
    }

    /** The control for the ones below: left alone, the same steps do send (so "never sent" there means something). */
    @Test fun leftAloneItSends() {
        open(undo = true); send("restart nginx")
        passes(4500)
        assertEquals(1, local.runs.size)
    }

    /** Another screen over the chat (Settings, Jobs, an agent's edit screen): Undo can't be seen there, so it's taken back. */
    @Test fun anotherScreenOverTheChatTakesItBack() {
        open(undo = true); send("restart nginx")
        compose.runOnUiThread { nav.push(Screen.Settings) }; compose.waitForIdle()
        passes(4500) // well past the wait
        assertTrue("never sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
    }

    /** Undo can't be seen behind the lock: the waiting message is taken back, not sent unseen. */
    @Test fun lockingTakesItBack() {
        open(undo = true); send("restart nginx")
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }
        passes(4500) // well past the wait, and the send it would have started
        assertTrue("never sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
    }

    /** Find hides the box and Undo with it. */
    @Test fun findTakesItBack() {
        open(undo = true); send("restart nginx")
        compose.onNodeWithContentDescription("Chat options").performClick(); compose.waitForIdle()
        until { has("Find in chat") }; compose.onNodeWithText("Find in chat").performClick(); compose.waitForIdle()
        passes(4500) // well past the wait, and the send it would have started
        assertTrue("never sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
    }

    /** A sheet over the box (here the chat's menu) hides Undo: taken back. */
    @Test fun aSheetOverTheBoxTakesItBack() {
        open(undo = true); send("restart nginx")
        compose.onNodeWithContentDescription("Chat options").performClick(); compose.waitForIdle()
        passes(4500)
        assertTrue("never sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
    }

    /** The larger writing space (the writing desk, #117) would cover Undo: not offered while it waits. */
    @Test fun noLargerWritingSpaceWhileItWaits() {
        open(undo = true); send("restart nginx and then check the logs for anything odd since this morning, please, thanks")
        assertTrue(!hasTag("expand")); assertTrue("nor the writing desk's grip", !hasTag("deskGrip"))
    }

    /** In a new chat, another agent chosen while it waits: it never goes to the agent it wasn't sent to. */
    @Test fun anotherAgentChosenMeanwhileIsNotSentTo() {
        val cloud = FakeHermes()
        try {
            h = UiHarness("Local" to local, "Cloud" to cloud, timing = app.talaria.run.Timing(undoMs = 1500))
            h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }
            until { h.graph.agents.value.first().undoSend }
            compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
            until { hasTag("newChat") }; compose.onNodeWithTag("newChat").performClick(); compose.waitForIdle()
            until { hasTag("choose-agent-0") }; compose.onNodeWithTag("choose-agent-0").performClick(); compose.waitForIdle()
            compose.onNodeWithTag("composer").performTextInput("restart nginx"); compose.waitForIdle()
            compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
            assertTrue(hasTag("undoSend"))
            compose.onNodeWithTag("choose-agent-1").performClick(); compose.waitForIdle()
            assertTrue("taken back at once, Undo gone", !hasTag("undoSend"))
            passes(4500)
            assertTrue("not sent to either", local.runs.isEmpty() && cloud.runs.isEmpty())
        } finally { cloud.close() }
    }

    @Test fun itIsAnAgentSetting() {
        open(undo = false)
        compose.onNodeWithContentDescription("Back to chats").performClick(); settle()
        until { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("listMenu")).fetchSemanticsNodes().isNotEmpty() }
        compose.fromListMenu("Agents"); settle()
        until { compose.onAllNodes(hasText("Local", substring = true) and androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("Local", substring = true) and androidx.compose.ui.test.hasClickAction())[0].performClick(); settle()
        until { hasTag("undoSendSwitch") }; compose.onNodeWithTag("undoSendSwitch").performClick(); settle()
        compose.onNodeWithTag("saveAgent").performClick(); settle(); until { h.graph.agents.value.single().undoSend }
        // and then, as on a phone: back to the chat, and Send waits
        repeat(4) { if (!has("Web server")) { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Back")).fetchSemanticsNodes().takeIf { it.isNotEmpty() }?.let { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Back"))[0].performClick() }; settle() } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("Hello.") }; settle()
        send("restart nginx")
        assertTrue("Undo is offered", hasTag("undoSend"))
        assertTrue("nothing has left yet", local.runs.isEmpty())
    }
}

package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.jsonPrimitive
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

/** #110 (16): /branch names its copy itself, so a lost answer finds that very copy; "Related chats" follows Hermes's branches, not its compactions. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class RelatedChatsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun chat(title: String, answer: String) = with(local) { newSession(title).also { it.addMessage(msg("user", "q")); it.addMessage(msg("assistant", answer)) } }
    private fun show(title: String, answer: String) {
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has(title) }
        compose.onNodeWithText(title).performClick(); until { has(answer) && hasTag("composer") }
    }
    private fun branch() { compose.onNodeWithTag("composer").performTextInput("/branch"); compose.onNodeWithTag("send").performClick() }
    private fun forks() = local.requests.filter { it.method == "POST" && it.path.endsWith("/fork") }
    private fun menu() { compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Rename") } }

    @Test fun theCopyHasTheIdThePhoneChose() {
        val s = chat("Web server", "Hello from the web server.")
        show("Web server", "Hello from the web server.")
        branch(); until { forks().size == 1 && local.sessions.size == 2 }
        val id = forks().single().json()["id"]?.jsonPrimitive?.content
        assertTrue("an id of the phone's own", !id.isNullOrBlank() && id != s.id)
        assertEquals(s.id, local.sessions[id]!!.parentId)
        until { hasTag("chatTitle") && has("Web server fork") }
    }

    /** The answer is lost, but the copy was made: that very copy opens, and nothing is made twice. */
    @Test fun aLostAnswerFindsTheExactCopy() {
        chat("Web server", "Hello from the web server.")
        show("Web server", "Hello from the web server.")
        local.forkDropsReply.set(1); branch()
        until { has("Web server fork") }
        assertEquals("not done twice", 2, local.sessions.size)
        assertEquals(1, forks().size)
        val id = forks().single().json()["id"]?.jsonPrimitive?.content
        assertTrue("looked up by its own id", local.requests.any { it.method == "GET" && it.path == "/api/sessions/$id" })
        assertFalse(has("may have been made"))
    }

    @Test fun aBranchShowsWhereItCameFromAndOpensIt() {
        val from = chat("Web server", "Hello from the web server.").also { it.endReason = "branched" }
        chat("Web server fork", "Hello from the copy.").also { it.parentId = from.id }
        show("Web server fork", "Hello from the copy.")
        menu(); compose.onNodeWithText("Related chats").performClick(); until { hasTag("related-${from.id}") }
        assertTrue(has("Branched from"))
        compose.onNodeWithTag("related-${from.id}").performClick(); until { has("Hello from the web server.") }
    }

    @Test fun theBranchesOfAChatAreListed() {
        val from = chat("Web server", "Hello from the web server.").also { it.endReason = "branched" }
        val a = chat("Try nginx", "Copy A.").also { it.parentId = from.id }
        val b = chat("Try caddy", "Copy B.").also { it.parentId = from.id }
        show("Web server", "Hello from the web server.")
        menu(); compose.onNodeWithText("Related chats").performClick(); until { hasTag("related-${a.id}") && hasTag("related-${b.id}") }
        assertTrue(has("Branched from this chat"))
    }

    /** A compacted chat's earlier part is the same conversation, not a branch: nothing to offer (listed here only to prove it's told apart). */
    @Test fun aCompactionIsNotABranch() {
        val first = chat("Long chat (part 1)", "Earlier.").also { it.endReason = "compression" }
        chat("Long chat", "Now this.").also { it.parentId = first.id; it.lineageRootId = first.id }
        show("Long chat", "Now this.")
        menu(); assertFalse(has("Related chats"))
    }

    /** Review: the id outlives the screen. Left and opened again after a lost answer, /branch opens the copy that was made. */
    @Test fun leavingInBetweenStillFindsTheCopy() {
        chat("Web server", "Hello from the web server.")
        show("Web server", "Hello from the web server.")
        // Every look for it: one look is tried again on each connection left open, and how many those are differs.
        local.forkDropsReply.set(1); local.sessionGetDropsReply.set(1_000); branch()
        until { has("may have been made") }
        // The copy was made but isn't on the chat list the owner comes back to (say, past its first page): only the saved id
        // can find it. A copy the list does show is known to be there, and a later /branch makes a new one (Forks.listed);
        // without this, the test raced the list (it passed only when /branch beat the list's answer).
        local.sessions.values.single { it.title == "Web server fork" }.archived = true
        local.sessionGetDropsReply.set(0)
        compose.onNodeWithText("OK").performClick(); until { !has("may have been made") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") && has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        // The toast lasts 2.2 s: look for it as it comes, not after the copy has opened.
        branch(); until { has("Found the copy made earlier") }
        until { hasTag("chatTitle") && has("Web server fork") }
        assertEquals("not made twice", 2, local.sessions.size)
        assertEquals("the same id", 1, forks().map { it.json()["id"]?.jsonPrimitive?.content }.distinct().size)
    }

    /** An untitled chat is named by its first words: the agent's text, made plain like a title. */
    @Test fun anUntitledChatsWordsAreMadePlain() {
        val from = with(local) { newSession(null).also { it.addMessage(msg("user", "\u202Eevil\u202C report")); it.addMessage(msg("assistant", "Old.")); it.endReason = "branched" } }
        chat("Web server fork", "Hello from the copy.").also { it.parentId = from.id }
        show("Web server fork", "Hello from the copy.")
        menu(); compose.onNodeWithText("Related chats").performClick(); until { hasTag("related-${from.id}") }
        assertTrue(has("evil report"))
        assertFalse(compose.onAllNodes(androidx.compose.ui.test.hasText("\u202E", substring = true), useUnmergedTree = true).fetchSemanticsNodes().any())
    }
}

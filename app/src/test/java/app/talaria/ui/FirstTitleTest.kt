package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.talaria.chat.FirstTitle
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** #7, the version without the agent: "Use my first message as the title". One tap, nothing sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class FirstTitleTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }
    override fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private val item = "Use my first message as the title"

    private fun chat(title: String, first: String) = with(local) { newSession(title).also { s -> s.addMessage(msg("user", first)); s.addMessage(msg("assistant", "Sure.")) } }
    private fun show() { val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { compose.onAllNodes(hasTestTag("newChat")).fetchSemanticsNodes().isNotEmpty() }; idle() }
    private fun menu(s: FakeHermes.Session) { until { compose.onAllNodes(hasTestTag("row-${s.id}")).fetchSemanticsNodes().isNotEmpty() }; compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }; idle() }
    /** Opens [s] from the chat list. Waits for its row first: the list comes from Hermes after the screen is up, and on a
     *  slower machine tapping at once found no row ("could not find any node ... 'Helping with code'"). */
    private fun open(s: FakeHermes.Session) {
        until { compose.onAllNodes(hasTestTag("row-${s.id}")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(s.title!!).performClick(); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }; idle()
    }
    private fun tap(text: String) { compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick); idle() }

    @Test fun theFirstMessageBecomesTheTitleWithNothingSent() {
        val s = chat("Helping with code", "Fix the login page"); show(); menu(s); tap(item)
        until { s.title == "Fix the login page" }; until { has("Fix the login page") }
        assertTrue("nothing sent to the agent", local.requests.none { it.method == "POST" }); assertTrue(local.runs.isEmpty())
        until { has("Undo") }; tap("Undo"); until { s.title == "Helping with code" }
    }
    @Test fun inTheChatToo() {
        val s = chat("Helping with code", "Fix the login page"); show(); open(s)
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); tap(item); until { s.title == "Fix the login page" }
    }
    @Test fun anotherChatsTitleIsSaidPlainly() {
        chat("Fix the login page", "Something else"); val s = chat("Helping with code", "Fix the login page"); show(); menu(s); tap(item)
        until { has("Another chat already has that title.") }; assertEquals("Helping with code", s.title)
    }
    @Test fun whatTheTitleIs() {
        fun of(preview: String?, title: String? = "Old") = FirstTitle.of(app.talaria.api.SessionDto("x", title = title, rawPreview = preview))
        assertEquals("Fix the login page", of("  Fix   the login page "))
        assertEquals("cut where Hermes cut it, at a word", "Please look at why the nightly backup on the NAS keeps…", of("Please look at why the nightly backup on the NAS keeps failin..."))
        assertEquals("the words, not the picture", "What is this", of("What is this\n[Image attached at: /x.jpg]"))
        assertNull("only a picture: nothing to use", of("[Image attached at: /x.jpg]")); assertNull("nothing", of("")); assertNull(of(null))
        assertNull("already the title", of("Fix the login page", title = "Fix the login page"))
        val words = "Please look at this photo from the garden today" // Hermes cut inside what follows the words
        assertEquals("a cut marker is no word", words, of((words + " [Image attached at: /x.jpg]").take(60) + "..."))
        assertEquals(words, of((words + " ===== attached file 0123: n.txt").take(60) + "..."))
        assertEquals("spaces don't hide Hermes's cut", "Check why the backup keeps failing on the nas every…", of("Check   why the backup    keeps failing on the nas every night!".take(60) + "..."))
        assertEquals("an empty listing preview: the chat's own row", "Fix it", FirstTitle.of(app.talaria.api.SessionDto("x", rawPreview = ""), "Fix it"))
        assertEquals("never half an emoji", "a".repeat(59) + "\uD83D\uDE00…", of("a".repeat(59) + "\uD83D\uDE00 and more words after it"))
        val short = "Fix it \uD83D\uDE00\uD83D\uDE00\uD83D\uDE00 " + "b".repeat(45) + "..." // under 60 characters, more than 60 UTF-16 units
        assertEquals("Hermes counts characters", short, of(short))
    }
    /** Hermes's other replies have no preview: a pin, a rename or the title's own Undo keep the option. */
    @Test fun stillOfferedAfterAPinAndAnUndo() {
        val s = chat("Helping with code", "Fix the login page"); show(); open(s)
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); tap("Pin"); until { s.pinned }
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); tap(item); until { s.title == "Fix the login page" }
        until { has("Undo") }; tap("Undo"); until { s.title == "Helping with code" && has("Helping with code") }; idle() // the app has Hermes's answer too, not only Hermes
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); assertTrue(has(item))
    }
    @Test fun stillOfferedInTheListAfterAPin() {
        val s = chat("Helping with code", "Fix the login page"); show(); menu(s); tap("Pin"); until { s.pinned }; idle()
        menu(s); assertTrue(has(item))
    }
    /** A chat begun here has no listing row yet: its own first message is used. */
    @Test fun aNewChatToo() {
        show(); compose.onNodeWithTag("newChat").performClick(); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer").performTextInput("Check the disks on the NAS"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") }; idle()
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); tap(item); until { local.sessions.values.single().title == "Check the disks on the NAS" }
    }
    /** Undo after going elsewhere: the screen now showing the chat follows. */
    @Test fun undoReachesTheOpenChat() {
        val s = chat("Helping with code", "Fix the login page"); show(); menu(s); tap(item); until { s.title == "Fix the login page" && has("Undo") }
        compose.onNodeWithText("Fix the login page", substring = false).performClick(); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        tap("Undo"); until { s.title == "Helping with code" && has("Helping with code") }; idle() // the app has Hermes's answer too, not only Hermes
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); assertTrue("the open chat has the old title again, so it's offered", has(item))
    }
    /** The chat's real title, even one Hermes gave it while the chat was open, is what Undo puts back. */
    @Test fun undoPutsBackATitleHermesGave() {
        show(); compose.onNodeWithTag("newChat").performClick(); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer").performTextInput("Check the disks on the NAS"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        local.sessions.values.single().title = "NAS disk check"; local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") }; idle(); Thread.sleep(500); idle()
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); tap(item); until { local.sessions.values.single().title == "Check the disks on the NAS" && has("Undo") }
        tap("Undo"); until { local.sessions.values.single().title == "NAS disk check" }
    }
    /** Going back at once: the change and its Undo still come. */
    @Test fun backAtOnceStillChangesIt() {
        val s = chat("Helping with code", "Fix the login page"); local.patchDelayMs = 800; show(); open(s)
        compose.onNodeWithContentDescription("Chat options").performClick(); idle(); tap(item); compose.onNodeWithContentDescription("Back to chats").performClick()
        until { s.title == "Fix the login page" }; until { has("Undo") }
    }
    @Test fun notOfferedWithoutWords() { val s = chat("Pic", "[Image attached at: /srv/x.jpg]"); show(); menu(s); assertTrue(has("Rename")); assertFalse(has(item)) }
}

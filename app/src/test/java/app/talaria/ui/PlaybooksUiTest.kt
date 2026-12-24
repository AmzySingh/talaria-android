package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.TimeUnit

/**
 * #118 Saved questions, on screen: "Save this question" on an answered question, a form in the agent's new chats, and "Review
 * request" putting the filled-in request in the box. Nothing is ever sent by a playbook.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class PlaybooksUiTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var ds: DataStore<Preferences>
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 700) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun tap(tag: String) { if (tag == "makeReusable" && !hasTag(tag)) { tap("answerMore") }; compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun type(tag: String, text: String) { compose.onNodeWithTag(tag).performTextClearance(); compose.onNodeWithTag(tag).performTextInput(text); settle(100) }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; settle() }

    private val question = "Why is Plex slow? Look at the last 1 hour of logs."
    /** A playbook already saved for Local (agent-0), as the store keeps it: "Why is {Service} slow?". */
    private val saved = """[{"id":"pb1","agentId":"agent-0","name":"Slow service","parts":[{"text":"Why is "},{"text":"Plex","label":"Service","choices":["Plex","Immich"]},{"text":" slow?"}]}]"""

    private fun start(seed: String? = null, rows: FakeHermes.() -> List<kotlinx.serialization.json.JsonObject> = { listOf(msg("user", question), msg("assistant", "Plex is fine.")) }) {
        with(local) { newSession("Media").also { s -> rows().forEach { s.addMessage(it) } } }
        h = UiHarness("Local" to local, "Cloud" to cloud, wrap = { ds = it; it })
        if (seed != null) runBlocking { ds.updateData { p -> p.toMutablePreferences().also { it[stringPreferencesKey("playbooks_v1")] = seed } } }
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            TalariaTheme { TalariaRoot(h.graph) }
        }
        until { hasTag("newChat") && has("Media") }; settle()
    }
    private fun newChat() { compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; settle() }
    private fun openChat() { compose.onNodeWithText("Media").performClick(); until { has("Plex is fine.") && hasTag("answerMore") }; settle() }
    private fun box() = compose.onNodeWithTag("composer")
    private fun stored() = runBlocking { ds.data.first()[stringPreferencesKey("playbooks_v1")].orEmpty() }
    private fun text(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { n ->
        (n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null } ?: n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString("")).toString() }
    /** Removes an agent as Settings does, off the main thread (its storage write is waited for there). */
    private fun removeAgent(id: String) {
        var done = false
        Thread { runBlocking { h.graph.removeAgent(id) }; done = true }.start()
        until(20_000) { done }; settle()
    }

    // ---- review r1 ----

    /** BLOCKER: a question asked with "Ask about this" keeps only the owner's words: in the editor, the name, storage and the request. */
    @Test fun aQuotedQuestionKeepsOnlyTheOwnersWords() {
        val asked = app.talaria.history.ReplyQuote.withQuote("What does this mean for Plex?", "disk 91% full on the media share")
        start(rows = { listOf(msg("user", asked), msg("assistant", "Plex is fine.")) }); openChat()
        tap("makeReusable"); until { hasTag("reusable") }
        assertEquals("What", text("word-0")); assertFalse("no quote in the editor", has("91%") || has("Replying"))
        assertEquals("What does this mean for Plex?", text("reusableName"))
        tap("word-5"); tap("reusableSave"); until { stored().isNotEmpty() }
        assertFalse("no quote stored", "91%" in stored() || "Replying" in stored())
        back(); newChat(); until { has("What does this mean for Plex?") }
        compose.onNodeWithText("What does this mean for Plex?").performClick(); until { hasTag("playbook") }; settle()
        tap("reviewRequest"); until { !hasTag("playbook") }
        box().assertTextEquals("What does this mean for Plex?")
    }

    /** BLOCKER, the same for a question just sent (the reply shown as the task ended). */
    @Test fun aQuotedQuestionJustSentKeepsOnlyTheOwnersWords() {
        local.onRunStarted = { run -> Thread { Thread.sleep(200); run.delta("Fine."); run.finish(output = "Fine.") }.start() }
        start(); newChat()
        compose.runOnIdle { h.graph.drafts.setText(app.talaria.data.Drafts.newChat("agent-0"), app.talaria.history.ReplyQuote.withQuote("Is Plex fine?", "disk 91% full")) }; settle()
        compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        until(20_000) { hasTag("answerMore") }; settle()
        tap("makeReusable"); until { hasTag("reusable") }
        assertEquals("Is", text("word-0")); assertFalse(has("91%"))
        tap("reusableSave"); until { stored().isNotEmpty() }
        assertFalse("91%" in stored()); assertTrue("Is Plex fine?" in stored())
    }

    /** A reply that didn't end (its last row a step) offers nothing to make reusable, as it offers no second opinion. */
    @Test fun aReplyThatDidNotEndOffersNothing() {
        start(rows = { listOf(msg("user", question), msg("assistant", "Looking at the logs now."), toolCallMsg("c1", "terminal", "{}"), toolResultMsg("c1", "terminal", "ok")) })
        compose.onNodeWithText("Media").performClick(); until { has("Looking at the logs now.") }; settle(2000)
        tap("answerMore"); assertFalse(hasTag("makeReusable"))
    }

    /** A field grown at its first word keeps the name and choices typed for it. */
    @Test fun aFieldGrownAtItsFirstWordKeepsWhatWasTyped() {
        start(); openChat(); tap("makeReusable"); until { hasTag("reusable") }
        tap("word-9"); type("fieldName-0", "Look back"); type("fieldChoices-0", "Today")
        tap("word-8")
        assertEquals("Look back", text("fieldName-0")); assertEquals("Today", text("fieldChoices-0"))
        assertTrue(has("Field 1: “1 hour”"))
        // Punctuation stays text: "slow?" is marked as "slow".
        assertEquals("slow", text("word-3"))
    }

    /** An Undo that comes after its agent was removed brings nothing back. */
    @Test fun undoAfterItsAgentWasRemovedRestoresNothing() {
        start(saved); newChat(); until { has("Slow service") }
        compose.onNodeWithText("Slow service").performClick(); until { hasTag("playbook") }; settle()
        tap("deletePlaybook"); until { has("Question deleted") }
        removeAgent("agent-0")
        assertTrue(has("Undo"))
        compose.onNodeWithText("Undo").performClick(); settle()
        // The Undo's write (on the app's scope) has had time, in real time, to land.
        val end = System.currentTimeMillis() + 3000; until(8000) { System.currentTimeMillis() > end }
        assertFalse("nothing written back", "pb1" in stored())
    }

    /** A stored field that lost its choices still offers its words, and Review request works. */
    @Test fun aFieldWithoutChoicesStillReviews() {
        start("""[{"id":"pb1","agentId":"agent-0","name":"Slow service","parts":[{"text":"Why is "},{"text":"Plex","label":"Service"},{"text":" slow?"}]}]""")
        newChat(); until { has("Slow service") }
        compose.onNodeWithText("Slow service").performClick(); until { hasTag("playbook") }; settle()
        tap("reviewRequest"); until { !hasTag("playbook") }
        box().assertTextEquals("Why is Plex slow?")
    }

    @Test fun anAnsweredQuestionBecomesAFormForItsAgentAndReviewPutsItInTheBox() {
        start(); openChat()
        tap("makeReusable"); until { hasTag("reusable") }
        // Its words, to tap: Why is Plex slow? Look at the last 1 hour of logs.
        compose.onNodeWithTag("word-2", useUnmergedTree = true).assertTextEquals("Plex")
        tap("word-2"); tap("word-8"); tap("word-9")
        assertTrue("two fields: the words next to each other are one", hasTag("reusableField-0") && hasTag("reusableField-1") && !hasTag("reusableField-2"))
        type("reusableName", "Slow service")
        type("fieldName-0", "Service"); type("fieldChoices-0", "Immich, Jellyfin")
        type("fieldName-1", "Look back"); type("fieldChoices-1", "Today, 7 days")
        tap("reusableSave"); until { !hasTag("reusable") }
        until { has("Saved. It's in Local's new chats.") }
        assertTrue("the chat is as it was", has("Plex is fine."))
        assertTrue("nothing sent", local.runs.isEmpty() && cloud.runs.isEmpty())

        back(); newChat()
        until { has("Slow service") }
        // Scoped to its agent: Cloud's new chat doesn't offer it.
        compose.onNodeWithTag("choose-agent-1").performClick(); settle(); assertFalse(has("Slow service"))
        compose.onNodeWithTag("choose-agent-0").performClick(); settle(); assertTrue(has("Slow service"))

        compose.onNodeWithText("Slow service").performClick(); until { hasTag("playbook") }; settle()
        assertTrue(has("For Local")); assertTrue(has("Service") && has("Look back"))
        // The words it was made from are chosen to start with.
        chosen(compose.onNodeWithTag("choice-0-0", useUnmergedTree = true), true); chosen(compose.onNodeWithTag("choice-0-1", useUnmergedTree = true), false)
        tap("choice-0-1") // Immich
        tap("other-1"); type("otherText-1", "3 days")
        tap("reviewRequest"); until { !hasTag("playbook") }
        box().assertTextEquals("Why is Immich slow? Look at the last 3 days of logs.")
        settle(2000); assertTrue("nothing sent by the playbook", local.runs.isEmpty() && cloud.runs.isEmpty())
        // The owner sends it, as any message.
        compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        assertEquals("Why is Immich slow? Look at the last 3 days of logs.", local.runs.values.single().input)
    }

    @Test fun otherMustBeFilledInAndTextInTheBoxIsAskedAbout() {
        start(saved); newChat(); until { has("Slow service") }
        box().performTextInput("my own words"); settle()
        compose.onNodeWithText("Slow service").performClick(); until { hasTag("playbook") }; settle()
        tap("other-0"); tap("reviewRequest")
        until { has("Fill in “Service” first.") }; assertTrue("still on the form", hasTag("playbook"))
        type("otherText-0", "Sonarr"); tap("reviewRequest")
        until { has("Add it to the box?") }
        compose.onNodeWithText("Add it").performClick(); settle()
        box().assertTextEquals("my own words\n\nWhy is Sonarr slow?")
        assertTrue(local.runs.isEmpty())
    }

    @Test fun backClosesTheFormAndTheEditorNotTheChat() {
        start(saved); newChat(); until { has("Slow service") }
        compose.onNodeWithText("Slow service").performClick(); until { hasTag("playbook") }; settle()
        back(); assertFalse(hasTag("playbook")); until { has("Local is ready") } // still the new chat
        back(); until { has("Media") }
        openChat(); tap("makeReusable"); until { hasTag("reusable") }
        back(); assertFalse(hasTag("reusable")); assertTrue("still the chat", has("Plex is fine."))
    }

    @Test fun deleteCanBeUndone() {
        start(saved); newChat(); until { has("Slow service") }
        compose.onNodeWithText("Slow service").performClick(); until { hasTag("playbook") }; settle()
        tap("deletePlaybook"); until { has("Question deleted") }
        until { !has("Slow service") }
        compose.onNodeWithText("Undo").performClick()
        until { has("Slow service") }
        box().assertTextEquals(""); assertTrue(local.runs.isEmpty())
    }
}

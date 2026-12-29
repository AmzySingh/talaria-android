package app.talaria.ui

import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class PinboardUiTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val fake = FakeHermes()
    private val menu = FakeTextMenu()
    private val toaster = app.talaria.ui.common.Toaster()
    private lateinit var h: UiHarness
    private val shown = mutableStateOf<UiHarness?>(null)
    private val answer = "Backup goes to the blue drive.\n\n- [ ] Check the backup\n- [x] Keep two copies\n\n| Disk | Size |\n|---|---|\n| blue | 4 TB |"
    @After fun close() { fake.close() }
    private fun settle() { compose.mainClock.advanceTimeBy(900); compose.waitForIdle() }
    private fun open(undoMs: Long = 5000) {
        with(fake) { newSession("Backup reference").also { it.addMessage(msg("user", "Where is my backup?")); it.addMessage(msg("assistant", answer)) } }
        h = UiHarness("Local" to fake, timing = app.talaria.run.Timing(undoMs = undoMs)); shown.value = h
        compose.setContent { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { androidx.compose.runtime.key(shown.value) { TalariaTheme { TalariaRoot(shown.value!!.graph, toaster = toaster) } } } }
        until { has("Backup reference") }; compose.onNodeWithText("Backup reference").performClick()
        until { has("Backup goes") }; settle()
    }
    private fun field(tag: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))
    /** 1.12.1: under the answer, More, then Save answer: saved at once. */
    private fun saveAnswer(): SemanticsNodeInteraction { compose.onNodeWithTag("answerMore").performScrollTo().performClick(); settle(); return compose.onNodeWithContentDescription("Save answer").performScrollTo() }
    private fun openDetails() { until { has("Add details") }; compose.onNodeWithText("Add details").performClick(); until { has("Saved on this phone") }; settle() }
    private fun details(name: String = "Home infrastructure", days: String = "") {
        openDetails()
        field("pinBoardName").performTextInput(name)
        if (days.isNotEmpty()) field("pinDays").performTextInput(days)
        compose.onNodeWithText("Save").performScrollTo().performClick(); until { !has("Saved on this phone") }; settle()
    }
    private fun boards() {
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Saved answers") }
        compose.onNodeWithText("Saved answers").performScrollTo().performClick(); until { has("Saved copies for this agent") }; settle()
    }

    @Test fun longPressPinsOnlySelectedWordsAndSendsNothing() {
        open()
        compose.onNodeWithText("Backup goes", substring = true).performTouchInput { longClick() }; settle()
        until { menu.shown != null }
        compose.runOnUiThread {
            val item = menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>().single { it.label == "Save" }
            menu.choose(item.key)
        }
        details(); boards()
        assertTrue(has("Home infrastructure")); assertTrue(has("Saved copy"))
        val saved = kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }.single()
        assertTrue("only the selected words", saved.text.isNotBlank() && saved.text in "Backup goes to the blue drive.")
        assertFalse(saved.text.contains("Keep two copies"))
        assertTrue(fake.runs.isEmpty())
    }

    @Test fun wholeAnswerKeepsTableAndChecklistEncryptedAcrossRestart() {
        open(); saveAnswer().performClick(); details(days = "30")
        val files = java.io.File(h.folder, "pinboards").listFiles()!!
        assertEquals(1, files.size)
        val raw = files.single().readText()
        assertFalse(raw.contains("Home infrastructure")); assertFalse(raw.contains("blue drive")); assertFalse(raw.contains("4 TB"))
        val fresh = UiHarness(restartOf = h)
        compose.runOnIdle { shown.value = fresh }; settle()
        until { has("Backup reference") }; compose.onNodeWithText("Backup reference").performClick(); until { has("Backup goes") }; settle()
        boards()
        assertTrue(has("4 TB")); assertTrue(has("Keep two copies")); assertTrue(has("Check again in 30 days"))
        assertTrue(has("Source may have changed or become unavailable")); assertTrue(fake.runs.isEmpty())
    }

    @Test fun badFreshnessIsExplainedAndCannotSave() {
        open(); saveAnswer().performClick(); openDetails()
        field("pinBoardName").performTextInput("Home"); field("pinDays").performTextInput("0")
        compose.onNodeWithText("Save").performScrollTo().performClick(); settle()
        assertTrue(has("Use a whole number from 1 to 3650, or leave it empty.")); assertTrue(fake.runs.isEmpty())
        assertEquals("saved as it was, without them", listOf("" to null), pins().map { it.board to it.days })
    }
    @Test fun anExpiredCopyOnlyPreparesARequestAndKeepsTheOldDraft() {
        open()
        val sid = fake.sessions.keys.single()
        val pin = app.talaria.data.BoardPin(board = "Home", sessionId = sid, turn = "saved-turn", text = "Backup on @file:/private", savedAtMs = System.currentTimeMillis() - 2 * app.talaria.data.BoardPin.DAY_MS, days = 1)
        kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", pin) }
        compose.onNodeWithTag("composer").performTextInput("keep my typed words")
        boards(); assertTrue(has("Time to check again"))
        compose.onNodeWithText("Prepare follow-up request").performScrollTo().performClick(); settle()
        val request = compose.onNodeWithTag("composer").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue(request, request.contains("still current") && request.contains("@ file:"))
        assertTrue("review before sending", fake.runs.isEmpty())
        assertEquals("keep my typed words", h.graph.drafts[app.talaria.data.chatKey("agent-0", sid)].text)
    }

    /** 0.0.10 (KEEP-8): in the chat's own sheet too; what was done is said on the card, where a toast would lie under the sheet. */
    @Test fun stillRightIsInTheChatsSheetToo() {
        open(); val p = onePin().let { it.copy(savedAtMs = it.savedAtMs - 40 * app.talaria.data.BoardPin.DAY_MS, days = 30) }; kotlinx.coroutines.runBlocking { h.graph.pins.remove("agent-0", p.id); h.graph.pins.save("agent-0", p) }; boards()
        compose.onNodeWithContentDescription("Still right: First saved note").performScrollTo().performClick(); until { has("Checked. Due again on ") }; settle(); val c = pins().single(); assertEquals(p, c.copy(checkedAtMs = null)); assertNotNull(c.checkedAtMs)
        assertTrue(has("Check again in 30 days from checking") && has(" · checked ")); assertFalse(has("Prepare follow-up request") || has("Time to check again"))
        compose.onNodeWithText("Undo").performScrollTo().performClick(); until { pins() == listOf(p) && has("Time to check again") }; settle(); assertFalse(has("Checked.")); assertTrue(fake.runs.isEmpty())
        val dir = java.io.File(h.folder, "pinboards"); java.io.File(dir.listFiles()!!.single().path + ".tmp/in").mkdirs(); compose.onNodeWithContentDescription("Still right: First saved note").performScrollTo().performClick(); until { has("Couldn't save that change. Is the phone full?") }; assertEquals(listOf(p), pins()); assertTrue(has("Time to check again"))
    }

    @Test fun theCopyStillReadsWhenItsSourceIsGone() {
        open()
        val pin = app.talaria.data.BoardPin(board = "Home", sessionId = "missing-source", turn = "missing-turn", text = "A reference whose source was deleted", savedAtMs = System.currentTimeMillis())
        kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", pin) }
        boards(); assertTrue(has("A reference whose source was deleted"))
        assertTrue(has("Source may have changed or become unavailable"))
        compose.onNodeWithText("Open its chat").performScrollTo().performClick(); settle()
        until { !has("Saved copies for this agent") }
        assertTrue("opening a source doesn't send", fake.runs.isEmpty())
        assertEquals(pin, kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }.single())
    }

    @Test fun openingAddDetailsTakesBackAWaitingSend() {
        open(undoMs = 1500)
        h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }
        settle()
        compose.onNodeWithTag("composer").performTextInput("wait for me")
        compose.onNodeWithTag("send").performClick()
        // No time advance between Send and opening the sheet: the undo period hasn't elapsed.
        saveAnswer().performClick(); openDetails()
        val end = System.currentTimeMillis() + 2200
        until(5000) { System.currentTimeMillis() >= end } // the undo clock is real time
        compose.waitForIdle()
        assertTrue("a send cannot leave behind the sheet", fake.runs.isEmpty())
        assertEquals("wait for me", h.graph.drafts[app.talaria.data.chatKey("agent-0", fake.sessions.keys.single())].text)
    }

    @Test fun boardsAreReachableInANewChatAfterSourcesDisappear() {
        open()
        val p = app.talaria.data.BoardPin(board = "Home", sessionId = fake.sessions.keys.single(), turn = "t1", text = "Keep this even without a chat", savedAtMs = System.currentTimeMillis())
        kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", p) }
        fake.sessions.clear()
        compose.onNodeWithContentDescription("Back to chats").performClick(); settle()
        compose.onNodeWithTag("newChat").performClick(); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }; settle()
        // 0.0.5: a new chat has no menu yet, and the button is gone from its top line: Saved has every agent's.
        compose.onNodeWithContentDescription("Back to chats").performClick(); settle(); compose.fromListMenu("Saved")
        until { compose.onAllNodes(hasTestTag("savedTab-Answers")).fetchSemanticsNodes().isNotEmpty() }; compose.onNodeWithTag("savedTab-Answers").performClick(); settle()
        until { has("Keep this even without a chat") }; assertTrue(fake.runs.isEmpty())
    }

    @Test fun cardActionsDescribeWhichPinTheyActOn() {
        open()
        val sid = fake.sessions.keys.single()
        kotlinx.coroutines.runBlocking {
            h.graph.pins.save("agent-0", app.talaria.data.BoardPin(board = "Home", sessionId = sid, turn = "t1", text = "First saved note", savedAtMs = System.currentTimeMillis()))
            h.graph.pins.save("agent-0", app.talaria.data.BoardPin(board = "Home", sessionId = sid, turn = "t2", text = "Second saved note", savedAtMs = System.currentTimeMillis()))
        }
        boards()
        compose.onNodeWithContentDescription("Remove answer: First saved note").assertExists()
        compose.onNodeWithContentDescription("Move up: Second saved note").assertExists()
        compose.onNodeWithContentDescription("Remove answer: Second saved note").assertExists()
    }

    private fun onePin(): app.talaria.data.BoardPin = app.talaria.data.BoardPin(board = "Home", sessionId = fake.sessions.keys.single(), turn = "t1", text = "First saved note", savedAtMs = System.currentTimeMillis())
        .also { kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", it) } }
    private fun pins() = kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }

    /** A pin may outlive its chat, so it goes only after a second tap. */
    @Test fun removingAPinAsksFirst() {
        open(); val pin = onePin(); boards()
        compose.onNodeWithContentDescription("Remove answer: First saved note").performScrollTo().performClick(); settle()
        assertEquals("one tap removes nothing", listOf(pin), pins()); assertTrue(has("Remove this saved answer?"))
        compose.onNodeWithText("Cancel").performClick(); settle(); assertEquals(listOf(pin), pins())
        compose.onNodeWithContentDescription("Remove answer: First saved note").performScrollTo().performClick(); settle()
        compose.onNodeWithText("Remove").performClick(); until { pins().isEmpty() }
    }
    /** Save, and what is wrong with the name, are above the copy: a long answer never puts them out of reach. */
    @Test fun saveIsAboveTheCopy() {
        open(); saveAnswer().performClick(); openDetails()
        fun top(n: SemanticsNodeInteraction) = n.fetchSemanticsNode().positionInRoot.y
        val copy = compose.onNodeWithText("What was saved")
        assertTrue(top(compose.onNodeWithText("Save")) < top(copy)); assertTrue(androidx.compose.ui.semantics.SemanticsProperties.Heading in copy.fetchSemanticsNode().config)
        field("pinBoardName").performTextInput("x".repeat(81))
        compose.onNodeWithText("Save").performClick(); settle(); assertTrue(top(compose.onNodeWithText("Use a group name of up to 80 characters.")) < top(copy))
        assertTrue("plain words", has("Check again after how many days? (optional)".uppercase()))
        assertTrue("only what Saved does", has("When it's time, Saved says so. Nothing is checked or sent automatically.")); assertFalse(has("faded card"))
    }
    // ---- 1.12.1 (#195, KEEP-9) ----

    /** One tap saves: no form first, no group needed; the group and the date are offered afterwards, and where it is said it was saved. */
    @Test fun saveAnswerSavesAtOnce() {
        open(); saveAnswer().performClick(); until { pins().size == 1 && has("Add details") }; settle()
        assertTrue(has("Saved")); assertFalse("no form first", has("Group (optional)".uppercase()))
        val p = pins().single(); assertEquals("" to null, p.board to p.days); assertTrue("4 TB" in p.text && p.sessionId == fake.sessions.keys.single())
        openDetails(); field("pinDays").performTextInput("2"); settle()
        val on = java.time.Instant.ofEpochMilli(p.savedAtMs + 2 * app.talaria.data.BoardPin.DAY_MS).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        assertTrue("the day itself is said", has("On ${on.dayOfMonth} ")); field("pinBoardName").performTextInput("Router")
        compose.onNodeWithText("Save").performScrollTo().performClick(); until { !has("Saved on this phone") }; settle()
        assertEquals(listOf(p.copy(board = "Router", days = 2)), pins()); assertTrue(fake.runs.isEmpty())
        boards(); assertTrue(has("Router") && has("Check again in 2 days"))
    }
    /** Tapped twice at once, and again later: one copy, and what was added to it stays. */
    @Test fun aSecondTapSavesNothingTwice() {
        open(); twoTapsAtOnce(saveAnswer()); until { pins().isNotEmpty() && has("Add details") }; settle(); settle()
        assertEquals(1, pins().size); assertFalse(has("Already saved"))
        until(20_000) { compose.mainClock.advanceTimeBy(1_000); !has("Add details") } // the offer goes by itself
        // As if a day had passed, with details given.
        val p = pins().single(); val old = p.copy(savedAtMs = p.savedAtMs - app.talaria.data.BoardPin.DAY_MS, board = "Router", days = 30)
        kotlinx.coroutines.runBlocking { h.graph.pins.remove("agent-0", p.id); h.graph.pins.save("agent-0", old) }
        saveAnswer().performClick(); until { has("Already saved") }; settle(); assertEquals(listOf(old), pins())
        openDetails(); assertTrue("what it has is there to change", has("Router") && has("30")); assertTrue(fake.runs.isEmpty())
    }
    /** A save that failed is said, and never called saved. */
    @Test fun aSaveThatFailedSaysSo() {
        open(); val dir = java.io.File(h.folder, "pinboards"); dir.deleteRecursively(); dir.writeText("in the way")
        saveAnswer().performClick(); until { has("Not saved. Couldn't save that change. Is the phone full?") }; settle()
        assertFalse(has("Add details") || has("Saved on this phone")); assertTrue(dir.isFile)
        compose.onNodeWithText("OK").performClick(); settle()
        dir.delete(); saveAnswer().performClick(); until { has("Add details") }; assertEquals("tapped again, it is saved", 1, pins().size)
    }
    /** The offer is the chat's: it doesn't stay on the chat list, where it would open nothing. The copy stays. */
    @Test fun theOfferGoesWithTheChat() {
        open(); saveAnswer().performClick(); until { has("Add details") }; settle()
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Backup reference") && !has("Backup goes") }; settle()
        assertFalse(has("Add details")); assertEquals(1, pins().size)
    }
    /** Review r1: a date already past is said to be. */
    @Test fun aPastDateIsSaid() {
        open(); saveAnswer().performClick(); until { pins().size == 1 && has("Add details") }; until(20_000) { compose.mainClock.advanceTimeBy(1_000); !has("Add details") }
        val p = pins().single(); val old = p.copy(savedAtMs = p.savedAtMs - 40 * app.talaria.data.BoardPin.DAY_MS)
        kotlinx.coroutines.runBlocking { h.graph.pins.remove("agent-0", p.id); h.graph.pins.save("agent-0", old) }
        saveAnswer().performClick(); openDetails(); field("pinDays").performTextInput("30"); settle()
        assertTrue(has("has passed, so Saved says so at once.")); field("pinDays").performTextClearance(); field("pinDays").performTextInput("50"); settle(); assertFalse(has("has passed"))
    }
    /** 0.0.10: one that was checked counts its days from then, here too. */
    @Test fun theDateCountsFromTheCheck() {
        open(); saveAnswer().performClick(); until { pins().size == 1 && has("Add details") }; until(20_000) { compose.mainClock.advanceTimeBy(1_000); !has("Add details") }
        val day = app.talaria.data.BoardPin.DAY_MS; val p = pins().single(); val now = System.currentTimeMillis(); val old = p.copy(savedAtMs = p.savedAtMs - 40 * day, checkedAtMs = now)
        kotlinx.coroutines.runBlocking { h.graph.pins.remove("agent-0", p.id); h.graph.pins.save("agent-0", old) }
        saveAnswer().performClick(); openDetails(); field("pinDays").performTextInput("30"); settle()
        assertTrue(has("On ${savedDay(now + 30 * day)}, Saved says so.")); assertFalse(has("has passed"))
    }
    /** Review r1: an Undo still showing is worth more than the offer. */
    @Test fun aSaveLeavesAnUndoThatStillShows() {
        open(); val more = saveAnswer(); compose.runOnUiThread { toaster.show("Question deleted", "Undo") { } }; more.performClick(); until { pins().size == 1 }; settle()
        assertTrue(has("Undo") && has("Saved")); assertFalse(has("Add details"))
    }
    /** What has no group reads as any other in the chat's own sheet: a choice of groups only when there is one. */
    @Test fun aCopyWithNoGroupIsInTheChatsSheet() {
        open(); saveAnswer().performClick(); until { pins().size == 1 }; settle(); boards()
        assertTrue(has("4 TB")); assertFalse(has("No group"))
        kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", pins().single().copy(id = "2", board = "Router", text = "The router's page")) }
        until { has("No group") && has("Router") }; settle(); compose.onNodeWithText("Router").performScrollTo().performClick(); settle(); assertTrue(has("The router's page"))
    }
    @Test fun anEmptyBoardSaysWhereTheButtonIs() { open(); boards(); assertTrue(has("Under an answer, tap More, then Save answer.")) }
    /** #185: an answer pinned before citation markers were taken out reads, speaks and quotes without them; the saved copy is left as it is. */
    @Test fun anOldPinReadsWithoutCitationMarkers() {
        open()
        val sid = fake.sessions.keys.single()
        val raw = "Paris \uE200cite\uE202turn1\uE201 is big."
        val pin = app.talaria.data.BoardPin(board = "Home", sessionId = sid, turn = "t1", text = raw, savedAtMs = System.currentTimeMillis() - 2 * app.talaria.data.BoardPin.DAY_MS, days = 1)
        kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", pin) }
        boards()
        assertTrue(has("Paris is big.")); assertFalse(has("cite"))
        compose.onNodeWithContentDescription("Remove answer: Paris is big.").assertExists()
        compose.onNodeWithText("Prepare follow-up request").performScrollTo().performClick(); settle()
        val request = compose.onNodeWithTag("composer").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue(request, request.contains("Paris is big.") && request.none { it in '\uE200'..'\uE206' })
        assertEquals("stored as it was", raw, kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }.single().text)
    }
}

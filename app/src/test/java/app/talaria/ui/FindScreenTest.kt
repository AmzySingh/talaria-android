package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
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

/** 0.0.5 (READ-7): Find and the outline are one screen, behind the magnifying glass: the outline first, the matches once there are words. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class FindScreenTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close() }

    private fun nodes(tag: String): List<SemanticsNode> = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    private fun hasTag(t: String) = nodes(t).isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; idle() }
    private fun said(tag: String) = nodes(tag).single().config[SemanticsProperties.Text].joinToString { it.text }
    private fun rows() = compose.onAllNodes(hasTestTag("foundMatch")).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }.map { it.config[SemanticsProperties.Text].map { t -> t.text } }
    private fun marked(n: SemanticsNode) = n.config[SemanticsProperties.Text].flatMap { t -> t.spanStyles.filter { it.item.background != androidx.compose.ui.graphics.Color.Unspecified }.map { t.text.substring(it.start, it.end) } }
    private fun inChat(text: String) = compose.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("conversation")), useUnmergedTree = true).fetchSemanticsNodes()
    private fun chatBox() = nodes("conversation").single().boundsInRoot
    /** [text] is in the chat, and all of it (its first line at least) in sight. */
    private fun inSight(text: String) = inChat(text).any { n -> val b = n.boundsInRoot; val c = chatBox(); b.height > 0 && b.top >= c.top - 1 && b.top + 40 <= c.bottom }
    private fun place() = compose.onAllNodes(hasAnyAncestor(hasTestTag("conversation")), useUnmergedTree = true).fetchSemanticsNodes().filter { SemanticsProperties.Text in it.config }.map { n -> n.config[SemanticsProperties.Text].joinToString { it.text }.take(40) to n.positionInRoot }
    private fun para(n: Int, about: String) = (1..n).joinToString("\n\n") { "Paragraph $it about $about, long enough to take a few lines on a phone's screen, whatever it is." }

    private val turns = listOf(
        "Assess my fleet: check each VM you can reach." to "Three things stand out.\n\n## Critical: db-1: Postgres is open\n\nPort 5432 listens on all addresses.\n\n" + para(14, "the fleet"),
        "Close Postgres on db-1 to the outside." to "Done. Postgres on db-1 now listens on its private address only.\n\n## What I changed\n\nOne line.",
        "And the disks?" to para(14, "the disks"),
        "Is the backup of db-1 fine?" to "Yes. Last night's backup of Postgres finished at 02:14 and could be read back.",
        "Install the four updates on web-1 tonight." to "I will. " + para(3, "the updates"),
    )
    private fun chat(title: String, all: List<Pair<String, String>>) = local.newSession(title).also { s -> with(local) { all.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    private fun show(all: List<Pair<String, String>> = turns, scale: Float = 1f, seen: String = all.last().second.take(20), undoMs: Long? = null): UiHarness {
        chat("Fleet", all); val h = UiHarness("Local" to local, timing = undoMs?.let { app.talaria.run.Timing(undoMs = it) } ?: app.talaria.run.Timing())
        if (undoMs != null) { h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend } }
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { has("Fleet") }; idle(); compose.onNodeWithText("Fleet").performClick(); until { hasTag("composer") && has(seen) }; idle(); return h
    }

    @Test fun theGlassOpensTheOutlineWithoutTheKeyboard() {
        show(); compose.onNodeWithTag("composer").performClick(); idle()
        compose.onNodeWithTag("openFind").assertIsEnabled().assertHeightIsAtLeast(48.dp)
        compose.openFindScreen(); idle()
        assertTrue(hasTag("outline") && nodes("outlineQuestion").isNotEmpty()); assertTrue(has("What I changed")); assertFalse(hasTag("foundWords"))
        compose.onNodeWithTag("chatFind").assertIsNotFocused().assertHeightIsAtLeast(18.dp); assertEquals("nothing takes the keyboard", 0, compose.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        back(); assertFalse(hasTag("outline"))
        // The menu has neither of the two any more; Saved answers is still there.
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Rename") }
        assertTrue(has("Saved answers")); assertFalse(has("Find in chat")); assertTrue(compose.onAllNodes(hasText("Outline") and !hasTestTag("jumpOutline")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aChatWithNothingInItHasNothingToFind() {
        local.newSession("Empty one"); val h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }; compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("openFind").assertIsNotEnabled()
        compose.onNodeWithTag("composer").performTextInput("hello"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; idle()
        compose.onNodeWithTag("openFind").assertIsEnabled()
    }

    @Test fun wordsShowEachMatchOldestFirstWithItsQuestionAndAPieceOfTheReply() {
        show(); val asked = local.requests.size; compose.typeInFind("postgres"); idle()
        assertEquals("3 found in all 10 messages.", said("foundWords"))
        val r = rows(); assertEquals(r.toString(), 3, r.size)
        assertEquals("Assess my fleet: check each VM you can reach.", r[0][0]); assertTrue(r[0][1], r[0][1].startsWith("db-1: Postgres is open. Port 5432 listens on all addresses."))
        assertEquals("Close Postgres on db-1 to the outside.", r[1][0]); assertTrue(r[1][1], r[1][1].startsWith("Done. Postgres on db-1 now"))
        assertEquals("Is the backup of db-1 fine?", r[2][0]); assertTrue(r[2][1], r[2][1].startsWith("Yes. Last night's backup of Postgres finished"))
        assertEquals(listOf(1, 2, 1), compose.onAllNodes(hasTestTag("foundMatch")).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }.map { marked(it).count { w -> w == "Postgres" } })
        assertFalse("the outline has made room", hasTag("outlineQuestion"))
        compose.onNodeWithTag("clearChatFind").performClick(); idle(); assertTrue(hasTag("outlineQuestion")); assertFalse(hasTag("foundWords"))
        compose.onNodeWithTag("chatFind").performTextInput("zebra"); idle(); assertEquals("No match in all 10 messages.", said("foundWords")); assertEquals(0, rows().size)
        assertEquals("the agent isn't asked", asked, local.requests.size)
    }

    /** Each of them, not only the newest: the bar's old habit was to go to that one, and to take the keyboard. */
    @Test fun aTapOpensTheChatAtThatMatch() {
        show()
        for ((i, line, count) in listOf(Triple(0, "db-1: Postgres is open", "3 of 3"), Triple(1, "Close Postgres on db-1", "2 of 3"), Triple(2, "Last night's backup of Postgres", "1 of 3"))) {
            compose.typeInFind("postgres"); idle()
            compose.onAllNodes(hasTestTag("foundMatch"))[i].performClick(); idle()
            assertFalse(hasTag("outline")); assertEquals("$count in all 10 messages.", said("findWords")); assertTrue("$line is in sight", inSight(line))
            compose.onNodeWithTag("findText").assertTextEquals("postgres").assertIsNotFocused(); assertFalse("the box makes room", hasTag("composer"))
            back(); assertFalse("Back closes the bar", hasTag("findText")); assertTrue("not the chat", hasTag("composer"))
        }
    }

    @Test fun theArrowsAndNewWordsGoOnFromThere() {
        show(); compose.typeInFind("postgres"); compose.onAllNodes(hasTestTag("foundMatch"))[1].performClick(); idle()
        tap("findNext"); assertTrue(said("findWords").startsWith("3 of 3")); assertTrue(inSight("db-1: Postgres is open"))
        tap("findPrevious"); tap("findPrevious"); assertTrue(said("findWords").startsWith("1 of 3")); assertTrue(inSight("Last night's backup"))
        // New words in the bar begin at the newest match, as before.
        tap("findNext"); compose.onNodeWithTag("findText").performTextReplacement("postgres on db-1"); idle(); assertEquals("1 of 1 in all 10 messages.", said("findWords"))
    }

    /** The bar is open and says the same words: the match tapped now is the one that shows. */
    @Test fun fromTheOpenBarTheListComesBackWithItsWords() {
        show(); compose.openFindBar("postgres"); idle(); assertTrue(said("findWords").startsWith("3 of 3"))
        compose.openFindScreen(); idle(); compose.onNodeWithTag("chatFind").assertTextEquals("postgres"); assertEquals(3, rows().size)
        val before = place(); back(); assertTrue("the bar as it was", said("findWords").startsWith("3 of 3"))
        assertEquals("nothing moved", before.toString(), place().toString())
        compose.openFindScreen(); compose.onAllNodes(hasTestTag("foundMatch"))[2].performClick(); idle()
        assertTrue(said("findWords").startsWith("1 of 3")); assertTrue(inSight("Last night's backup"))
    }

    @Test fun backLeavesTheChatWhereItWasAndLetsTheWordsGo() {
        show(); compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle(); compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle()
        val before = place(); compose.typeInFind("postgres"); back()
        assertFalse(hasTag("outline") || hasTag("findText")); assertEquals(before, place())
        compose.openFindScreen(); idle(); assertTrue("the outline again", hasTag("outlineQuestion")); assertFalse(hasTag("foundWords"))
    }

    /** At the match, a reply that comes doesn't take the reader to the end. */
    @Test fun aNewTurnLeavesTheChosenMatchInSight() {
        val h = show(); compose.onNodeWithTag("composer").performTextInput("One more"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; idle()
        compose.typeInFind("postgres"); compose.onAllNodes(hasTestTag("foundMatch"))[1].performClick(); idle(); assertTrue(inSight("Close Postgres on db-1"))
        local.latestRun().let { r -> r.delta("Words of the new reply. ".repeat(20)); idle(); r.finish(output = "Words of the new reply. ".repeat(20)) }
        until { h.graph.runs.trackers.value.all { it.state.value.synced } }; idle(); idle()
        assertTrue("still there", inSight("Close Postgres on db-1")); assertTrue(said("findWords").startsWith("2 of 3"))
    }

    @Test fun anApprovalThatComesClosesItAndTheWordsAreKept() {
        val h = show(); compose.onNodeWithTag("composer").performTextInput("Deploy it"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; idle(); val run = local.latestRun()
        compose.typeInFind("postgres"); run.approval("a1", "rm -rf /srv/old", "Clean up.", timeoutS = 300)
        until { !hasTag("outline") && hasTag("approvalCard") }; idle(); assertFalse("no bar either: nothing was chosen", hasTag("findText"))
        compose.onNodeWithTag("choice-deny").performSemanticsAction(SemanticsActions.OnClick); until { local.answers.isNotEmpty() && !hasTag("approvalCard") }; idle()
        compose.openFindScreen(); idle(); compose.onNodeWithTag("chatFind").assertTextEquals("postgres"); assertEquals(3, rows().size)
        back(); compose.openFindScreen(); idle(); assertTrue("only for the next opening", hasTag("outlineQuestion"))
    }

    @Test fun aWaitingSendIsTakenBack() {
        show(undoMs = 1500); compose.onNodeWithTag("composer").performTextInput("restart nginx"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertTrue(hasTag("undoSend"))
        compose.openFindScreen(); Thread.sleep(2500); idle(); assertTrue("never sent", local.runs.isEmpty()); back(); compose.onNodeWithTag("composer").assertTextEquals("restart nginx")
    }

    @Test fun olderMessagesAreLookedThroughOnlyWhenAsked() {
        show((1..60).map { "question $it." to "reply $it." }, seen = "reply 60.")
        compose.openFindScreen(); assertTrue(hasTag("outlineOlder")); tap("outlineBack")
        compose.typeInFind("question 3."); idle(); assertTrue(said("foundWords"), said("foundWords").startsWith("No match in the newest ")); assertFalse("the count says it", hasTag("outlineOlder"))
        fun asked() = local.requests.count { it.query["include_compacted"] == null }
        repeat(5) { idle(); Thread.sleep(50) }; val quiet = asked(); repeat(5) { idle(); Thread.sleep(50) }; assertEquals("nothing by itself", quiet, asked())
        local.messagesFail = true; tap("foundOlder"); until { has("Couldn't load. Try again") }; local.messagesFail = false; idle()
        var taps = 0
        while (rows().isEmpty() && taps < 6) { val was = asked(); tap("foundOlder"); taps++; until { asked() > was && hasTag("foundOlder") || !has("newest") || rows().isNotEmpty() }; repeat(3) { idle(); Thread.sleep(50) }; assertEquals("one page per tap", was + 1, asked()) }
        assertTrue("$taps", taps in 1..4); assertEquals("question 3.", rows().single()[0])
        compose.onNodeWithTag("foundMatch").performClick(); idle(); assertTrue(said("findWords").startsWith("1 of 1 in ")); assertTrue(inSight("question 3."))
    }

    /** From the summarised messages back to the list, not out of it; but not over an approval that came meanwhile. */
    @Test fun theSummarisedPartIsOneTapAwayAndLeadsBack() {
        val s = chat("Fleet", listOf("The very first question" to "The very first answer", "And now?" to "Now this.")); repeat(2) { s.compacted.add(s.messages.removeAt(0)) }
        val h = UiHarness("Local" to local); compose.setContent { backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher; TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Fleet") }; compose.onNodeWithText("Fleet").performClick(); until { has("Now this.") && hasTag("showCompacted") }; idle()
        compose.typeInFind("first"); until { hasTag("foundSummarised") }; tap("foundSummarised"); until { hasTag("wholeChat") && has("The very first answer") }; idle()
        dismissSheet(); until { !hasTag("wholeChat") }; idle()
        assertTrue("the list again", hasTag("outline")); compose.onNodeWithTag("chatFind").assertTextEquals("first")
    }
    private fun dismissSheet() = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))[0].performSemanticsAction(SemanticsActions.Dismiss)

    /** A match far into a long reply, with large text on a small phone: its words show in the list and, after the tap, in the chat. */
    @Test @Config(qualifiers = "w320dp-h568dp-night-xhdpi") fun farIntoALongReplyOnASmallPhoneWithLargeText() {
        val far = para(9, "the weather") + "\n\n" + "Some words come first here. ".repeat(6) + "Then the needle is found. " + "More words after it. ".repeat(6) + "\n\n" + para(9, "the sea")
        show(listOf("A question that is itself rather long and goes on for a while before its thimble comes, see" to far, "Second" to para(8, "nothing")), scale = 2f, seen = "nothing")
        compose.typeInFind("needle"); idle()
        val row = compose.onNodeWithTag("foundMatch").fetchSemanticsNode(); assertTrue(row.size.width <= 640)
        for (w in listOf("needle", "thimble")) {
            if (w == "thimble") { back(); compose.typeInFind(w); idle() }
            val text = compose.onNode(hasText(w, substring = true) and hasAnyAncestor(hasTestTag("foundMatch")), useUnmergedTree = true)
            val l = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(l) }
            val at = l.single().layoutInput.text.text.indexOf(w); assertTrue("$w is within what is drawn", l.single().getLineForOffset(at + w.length) < 3 && at + w.length <= l.single().getLineEnd(2.coerceAtMost(l.single().lineCount - 1), visibleEnd = true))
        }
        back(); compose.typeInFind("needle"); compose.onNodeWithTag("foundMatch").performClick(); idle()
        val n = inChat("needle").single(); val l = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); compose.runOnUiThread { n.config[SemanticsActions.GetTextLayoutResult].action!!(l) }
        val y = n.positionInRoot.y + l.single().getBoundingBox(l.single().layoutInput.text.text.indexOf("needle")).top
        assertTrue("$y in ${chatBox()}", y > chatBox().top && y < chatBox().bottom)
    }

    /** A helper's result has no question of the owner's: it says what it is. */
    @Test fun aHelpersResultIsFoundByItsWords() {
        val s = chat("Fleet", listOf("My question" to "On it.")); with(local) { s.addMessage(msg("user", "[ASYNC DELEGATION BATCH COMPLETE] the walrus log", kotlinx.serialization.json.JsonObject(mapOf("display_kind" to kotlinx.serialization.json.JsonPrimitive("async_delegation_complete"))))); s.addMessage(msg("assistant", "The helper is done.")) }
        val h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { has("Fleet") }; compose.onNodeWithText("Fleet").performClick(); until { has("The helper is done.") }; idle()
        compose.typeInFind("helper is done"); idle(); val r = rows().single(); assertEquals("A helper's result", r[0]); assertTrue(r[1], "The helper is done." in r[1])
        compose.onNodeWithTag("foundMatch").performClick(); idle(); assertTrue(inSight("The helper is done."))
    }
}

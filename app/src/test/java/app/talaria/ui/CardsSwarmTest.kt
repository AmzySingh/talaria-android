package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.history.FileChange
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.Timing
import app.talaria.ui.chat.ChangesSheet
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The December 2026 review of the approval and question cards and the sheets over a chat. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class CardsSwarmTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun press(n: SemanticsNodeInteraction) { n.performSemanticsAction(SemanticsActions.OnClick) }
    private fun tap(tag: String) { press(node(tag)); idle() }
    private fun back() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() } }
    /** With the clock held: one frame per look, so what comes is seen on the frame it is drawn. */
    private fun framesUntil(cond: () -> Boolean) = until { compose.mainClock.advanceTimeByFrame(); cond() }
    /** Real time for an answer to go out, and very little of the screen's. */
    private fun aMoment() { compose.mainClock.advanceTimeBy(50); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper() }
    private fun heading(n: androidx.compose.ui.semantics.SemanticsNode) = n.config.getOrNull(SemanticsProperties.Heading) != null

    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800), undoMs = 1500)
    private fun show() { h = UiHarness("Homelab" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private fun open(title: String) { until { has(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle() }
    /** The chat open with a task working in it. */
    private fun start(title: String = "Web server"): FakeHermes.Run {
        val s = local.newSession(title); if (!::h.isInitialized) show(); open(title)
        compose.onNodeWithTag("composer").performTextInput("Restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } && hasTag("liveLine") }; idle()
        return local.runs.values.last { it.sessionId == s.id }
    }
    /** Not waited for on the main thread: a write by the working task that is before it needs that thread, and both would wait for ever. */
    private fun undoSend() { h.scope.launch { h.graph.store.updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }; idle() }
    /** Longer than Undo waits (its clock is real time). */
    private fun pastUndo() { val end = System.currentTimeMillis() + 2300; until(6000) { System.currentTimeMillis() >= end } }

    // ---- CARD-1: no prompt can be answered the instant it appears ----

    @Test fun theFirstApprovalCantBeAllowedTheInstantItAppears() {
        val run = start(); compose.mainClock.autoAdvance = false
        run.approval("a1", "rm -rf /srv/old", "Clean up."); framesUntil { hasTag("approvalCard") }
        press(node("choice-once")); aMoment()
        assertTrue("a tap meant for what was there before", local.answers.isEmpty())
        compose.mainClock.advanceTimeBy(900); press(node("choice-once")); compose.mainClock.autoAdvance = true
        until { local.answers.isNotEmpty() }; assertEquals("once", local.answers.single().third)
    }
    @Test fun denyStillWorksAtOnce() {
        val run = start(); compose.mainClock.autoAdvance = false
        run.approval("a1", "rm -rf /srv/old", "Clean up."); framesUntil { hasTag("approvalCard") }
        press(node("choice-deny")); compose.mainClock.autoAdvance = true
        until { local.answers.isNotEmpty() }; assertEquals("deny", local.answers.single().third)
    }
    @Test fun theFirstQuestionCantBeAnsweredTheInstantItAppears() {
        val run = start(); compose.mainClock.autoAdvance = false
        run.clarify("q1", "Which host?", listOf("web-1", "web-2")); framesUntil { hasTag("questionCard") }
        press(compose.onNodeWithText("web-1")); aMoment()
        assertTrue(local.answers.isEmpty())
        compose.mainClock.advanceTimeBy(900); press(compose.onNodeWithText("web-1")); compose.mainClock.autoAdvance = true
        until { local.answers.isNotEmpty() }; assertEquals("web-1", local.answers.single().third)
    }
    /** A question that was under an approval is back under the finger that answered the approval. */
    @Test fun aPromptThatComesBackWaitsAgain() {
        val run = start(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("questionCard") }; idle()
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle()
        compose.mainClock.autoAdvance = false
        press(node("choice-deny")); framesUntil { hasTag("questionCard") }
        press(compose.onNodeWithText("web-1")); aMoment()
        assertEquals("only the Deny", listOf("deny"), local.answers.map { it.third }); compose.mainClock.autoAdvance = true
    }

    private fun lock(on: Boolean) = compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = on }

    /** What the owner (and a screen reader) can reach: without what the lock hides, which the unmerged tree still holds. */
    private fun shown(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    /** An approval that comes while the app is locked; the clock is held as it opens, on the first frame that shows the card: [covered], on the first in which a screen reader has it, the lock screen still over it. */
    private fun approvalBehindTheLock(covered: Boolean = false) {
        val run = start(); assertTrue(shown("composer")); lock(true); idle(); assertFalse(shown("composer"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle(); idle()
        assertFalse(shown("approvalCard")); assertEquals("nothing is said behind the lock", "", said())
        compose.mainClock.autoAdvance = false; lock(false); framesUntil { shown("approvalCard") && (covered || !hasTag("unlock")) }
    }

    /** Review r1: behind the app lock the chat goes on, unseen: what came there is new to the owner once it opens. */
    @Test fun anApprovalThatCameBehindTheLockWaitsOnceItOpens() {
        approvalBehindTheLock()
        press(node("choice-once")); aMoment(); assertEquals("nothing sent", 0, local.answers.size)
        compose.mainClock.advanceTimeBy(700); press(node("choice-once")); compose.mainClock.autoAdvance = true; until { local.answers.isNotEmpty() }
    }
    @Test fun anApprovalThatCameBehindTheLockIsSaidOnceItOpensAndOnlyOnce() {
        approvalBehindTheLock(covered = true)
        compose.mainClock.autoAdvance = true; until { said() == "Homelab needs your approval" }
        compose.mainClock.advanceTimeBy(3000); repeat(60) { compose.mainClock.advanceTimeByFrame(); assertEquals("once", "", said()) }
        lock(true); idle(); lock(false); repeat(120) { compose.mainClock.advanceTimeByFrame(); assertEquals("not again at the next unlock", "", said()) }
    }

    // ---- CARD-3 with SEC-3: what can't be seen in a command is shown ----

    @Test fun hiddenCharactersInACommandAreShownAndCopyIsExact() {
        val cmd = "rm -rf /srv/‮cod​.txt\r && ls‍"
        val run = start(); run.approval("a1", cmd, "Tidy ‮up."); until { hasTag("approvalCard") }; idle()
        for (mark in listOf("⟨U+202E⟩", "⟨U+200B⟩", "⟨U+000D⟩", "⟨U+200D⟩")) assertTrue(mark, compose.onAllNodes(hasText(mark, substring = true) and hasAnyAncestor(hasTestTag("command")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(has("This command has hidden characters")); assertTrue("the agent's words about it too", has("Tidy ⟨U+202E⟩up."))
        tap("copyCommand")
        val clip = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java)
        assertEquals("Copy is the command itself", cmd, clip.primaryClip!!.getItemAt(0).text.toString())
    }
    /** The platform's own table of characters that draw nothing: every one of them is shown. */
    @Test fun everythingUnicodeCallsInvisibleIsMarked() {
        val missed = (0..0x10FFFF).filter { c -> android.icu.lang.UCharacter.hasBinaryProperty(c, android.icu.lang.UProperty.DEFAULT_IGNORABLE_CODE_POINT) }
            .also { assertTrue("${it.size}", it.size > 4000) }.filter { c -> "⟨U+" !in app.talaria.chat.Hidden.marked("a" + String(Character.toChars(c)) + "b") }
        assertEquals("", missed.joinToString(" ") { "%04X".format(it) })
    }
    /** Two names in Hebrew stay in the command's order: the source left of the target, a folder left of what is in it. */
    @Test fun namesWrittenFromRightToLeftAreNotDrawnSwapped() {
        val cmd = "cp \u05D0\u05D1\u05D2 \u05D3\u05D4\u05D5 \u0641\u0642/\u0643\u0644"
        val run = start(); run.approval("a1", cmd, "Copy."); until { hasTag("approvalCard") }; idle()
        val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNode(hasText("cp ", substring = true) and hasAnyAncestor(hasTestTag("command")), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        val text = laid[0].layoutInput.text.text; assertEquals("on one line", 1, laid[0].lineCount)
        val at = "\u05D0\u05D3\u0641\u0643".map { laid[0].getBoundingBox(text.indexOf(it)).left }
        assertEquals("$at", at.sorted(), at)
        assertTrue("each word still reads its own way", laid[0].getBoundingBox(text.indexOf('\u05D0')).left > laid[0].getBoundingBox(text.indexOf('\u05D2')).left)
        assertFalse(hasTag("hiddenInCommand")); tap("copyCommand")
        assertEquals(cmd, androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
    }
    @Test fun anApprovalWithoutACommandSaysSo() {
        val run = start(); run.approval("a1", "", "Do it."); until { hasTag("approvalCard") }; idle()
        assertTrue(has("The agent didn't send a command."))
    }

    // ---- CARD-2: a sheet over the chat says that something waits ----

    @Test fun aSheetSaysAnApprovalWaitsAndOneTapShowsIt() {
        val run = start(); press(compose.onNode(hasContentDescription("Saved answers"))); until { has("Saved copies for this agent") }; idle()
        assertFalse(hasTag("sheetWaiting"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("sheetWaiting") }
        assertTrue("nothing closed by itself", has("Saved copies for this agent"))
        node("sheetWaiting").assertHeightIsAtLeast(48.dp); tap("sheetWaiting")
        until { !has("Saved copies for this agent") && hasTag("approvalCard") }; assertTrue(local.answers.isEmpty())
    }
    /** Read aloud: the spot was there before, is a live region, and gets the words itself (a line that only appears may not be read). */
    @Test fun theSheetsLineIsSpoken() {
        val run = start(); press(compose.onNode(hasContentDescription("Saved answers"))); until { has("Saved copies for this agent") }; idle()
        val spots = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true).fetchSemanticsNodes().filter { it.size.height > 0 }.map { it.id }.toSet()
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("sheetWaiting") }
        val n = node("sheetWaiting").fetchSemanticsNode()
        assertTrue("it was there already", n.id in spots)
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, n.config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals("Waiting for you · tap to see", n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""))
        assertEquals("one stop, not two", emptyList<Any>(), n.children.flatMap { it.config })
    }
    @Test fun aSheetOpenedOverAWaitingApprovalSaysNothing() {
        val run = start(); run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle()
        press(compose.onNode(hasContentDescription("Saved answers"))); until { has("Saved copies for this agent") }; idle()
        assertFalse("the owner opened it over the card", hasTag("sheetWaiting"))
    }

    // ---- CARD-6: every sheet over a chat covers it ----

    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun answered(title: String, reply: String) = with(local) { newSession(title).also { it.addMessage(msg("user", "How?")); it.addMessage(msg("assistant", reply)) } }

    @Test fun theSourcesSheetTakesBackAWaitingSend() {
        answered("Prices", "Prices went up.\n\nSources: [Disk prices](https://example.com/a), [Why](https://example.org/b)"); show(); undoSend(); open("Prices"); until { hasTag("sources") }
        compose.onNodeWithTag("composer").performTextInput("wait for me"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertTrue(hasTag("undoSend"))
        tap("sources"); until { hasTag("sourceList") }; pastUndo()
        assertTrue("never sent behind the sheet", local.runs.isEmpty()); assertEquals("still in the box", "wait for me", box())
    }
    @Test fun theTasksSheetTakesBackAWaitingSend() {
        answered("Prices", "Prices went up."); start(); press(compose.onAllNodes(hasContentDescription("Back to chats"))[0]); until { hasTag("newChat") }; idle()
        undoSend(); open("Prices"); until { hasTag("needsYou") }
        compose.onNodeWithTag("composer").performTextInput("wait for me"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertTrue(hasTag("undoSend"))
        tap("needsYou"); until { hasTag("tasksTitle") }; pastUndo()
        assertEquals("only the first task", 1, local.runs.size); assertEquals("still in the box", "wait for me", box())
    }
    /** The queued message's sheet lies over the card too: closing it must not land on Allow. */
    @Test fun anApprovalUnderTheQueuedSheetWaitsAfterItCloses() {
        val run = start(); assertTrue(h.queue(h.graph.runs.trackers.value.single(), "Then check the logs")); until { hasTag("queuedOpen") }
        tap("queuedOpen"); until { hasTag("queuedText") }
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle()
        compose.mainClock.autoAdvance = false
        back(); framesUntil { !hasTag("queuedText") }
        press(node("choice-once")); aMoment(); assertTrue(local.answers.isEmpty())
        compose.mainClock.advanceTimeBy(700); press(node("choice-once")); compose.mainClock.autoAdvance = true; until { local.answers.isNotEmpty() }
    }

    // ---- CARD-4 with UX-1: said out loud, once ----

    private fun said() = compose.onAllNodes(hasTestTag("announcer"), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()

    @Test fun whatNeedsTheOwnerAndTheEndAreSaid() {
        val run = start(); assertEquals("", said())
        assertNotNull("a live region", node("announcer").fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion))
        run.approval("a1", "sudo reboot", "Reboot.", timeoutS = 300); until { said() == "Homelab needs your approval" }
        compose.mainClock.advanceTimeBy(3000); assertEquals("not left lying about", "", said())
        assertTrue("the card's title is a heading", heading(compose.onNodeWithText("Homelab wants to run this", useUnmergedTree = true).fetchSemanticsNode()))
        val left = compose.onAllNodes(hasContentDescription("left", substring = true) and hasAnyAncestor(hasTestTag("approvalCard")), useUnmergedTree = true).fetchSemanticsNodes().single().config[SemanticsProperties.ContentDescription].joinToString("")
        assertTrue(left, Regex("\\d+ minutes? left, then it's denied").matches(left))
        run.settle("a1"); until { !hasTag("approvalCard") }
        run.clarify("q1", "Which host?", listOf("web-1")); until { said() == "Homelab has a question" }
        assertTrue(compose.onAllNodes(hasAnyAncestor(hasTestTag("questionCard")), useUnmergedTree = true).fetchSemanticsNodes().any(::heading))
        run.settle("q1"); until { !hasTag("questionCard") }
        run.delta("Streamed words."); run.finish(output = "Done."); until { said() == "Homelab finished" }
    }
    /** It ends and joins the history while the screen is busy: no frame ever shows it as ended. Still said. */
    @Test fun aTaskThatEndsBetweenTwoFramesIsSaid() {
        val run = start(); compose.mainClock.autoAdvance = false
        run.finish(output = "Done."); val end = System.currentTimeMillis() + 10_000
        while (h.graph.runs.trackers.value.isNotEmpty() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) } // no frame meanwhile
        assertTrue("over and in the history", h.graph.runs.trackers.value.isEmpty())
        framesUntil { said() == "Homelab finished" }
    }
    /** A task tried again by itself hasn't failed; one that joins the history at once is still said; a prompt seen before isn't news. */
    @Test fun onlyWhatIsNewIsSaid() {
        val a = app.talaria.ui.chat.Announcements(); val run = app.talaria.run.RunUi(localId = "l", agentId = "a", sessionId = "s", userText = "hi", startedAtMs = 1, phase = RunPhase.Running)
        fun RunUi.said(others: List<RunUi> = emptyList()) = a.next("Homelab", listOf(this), others).map { it.words }
        fun asks(r: RunUi, id: String) = r.copy(phase = RunPhase.WaitingApproval, prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, id, 1, receivedAtMs = 2)))
        assertEquals("there already", emptyList<String>(), asks(run, "p1").said())
        assertEquals(emptyList<String>(), run.said()); assertEquals("back after a reconnect", emptyList<String>(), asks(run, "p1").said())
        assertEquals(listOf("Homelab needs your approval"), asks(run, "p2").said())
        assertEquals(listOf("Another chat needs you"), run.said(listOf(asks(run.copy(localId = "other"), "p3")))); assertEquals(emptyList<String>(), run.said())
        assertEquals("may be tried again", emptyList<String>(), run.copy(phase = RunPhase.Finishing, outcome = RunPhase.Failed).said()); assertEquals(emptyList<String>(), run.copy(phase = RunPhase.Sending).said())
        assertEquals(emptyList<String>(), run.copy(phase = RunPhase.Finishing, outcome = RunPhase.Failed).said())
        assertEquals("gone into the history", listOf("Homelab couldn't finish"), a.next("Homelab", emptyList(), emptyList()).map { it.words })
        run.said(); assertEquals("ended and gone between two looks", listOf("Homelab finished"), a.next("Homelab", emptyList(), emptyList()) { RunPhase.Done }.map { it.words })
        run.said(); assertEquals("gone without an end", emptyList<String>(), a.next("Homelab", emptyList(), emptyList()).map { it.words })
        assertEquals(emptyList<String>(), run.said()); assertEquals(listOf("Homelab finished"), run.copy(phase = RunPhase.Finishing, outcome = RunPhase.Done).said())
        assertEquals("once", emptyList<String>(), run.copy(phase = RunPhase.Done, outcome = RunPhase.Done).said())
    }
    @Test fun aSheetsOwnLineIsNotSaidTwice() {
        val run = start(); press(compose.onNode(hasContentDescription("Saved answers"))); until { has("Saved copies for this agent") }; idle()
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("sheetWaiting") }
        repeat(20) { compose.mainClock.advanceTimeByFrame(); assertEquals("", said()) }
    }

    // ---- CARD-5: two rows with one path never stop the app ----

    @Test fun twoChangesWithOnePathAreTwoRows() {
        val c = FileChange("docs/README.md", FileChange.Kind.Edited, 1, 0, "+a\n", null)
        compose.setContent { TalariaTheme { ChangesSheet(listOf(c, c.copy(diff = "+b\n")), onOpen = {}, onDismiss = {}) } }
        until { hasTag("changeList") }; idle()
        assertEquals(2, compose.onAllNodes(hasTestTag("change"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    // ---- CARD-12: an answer to a closed question isn't dropped in silence ----

    @Test fun anAnswerToAClosedQuestionSaysSo() {
        val run = start(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("questionCard") }; idle()
        run.pending.clear() // answered elsewhere, and the app not told yet
        press(compose.onNodeWithText("web-1")); until { has("That question had closed.") }
    }

    // ---- SEC-1: on the decision desk, more of the command below ----

    @Test fun theDeskSaysThereIsMoreOfTheCommandAndATapScrollsToIt() {
        val run = start(); run.approval("a1", (1..60).joinToString("\n") { n -> "line $n of a rather long script" }, "Deploy."); until { hasTag("approvalCard") }; idle()
        tap("deskOpen"); until { hasTag("approvalDesk") }
        fun at() = node("deskMiddle").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(has("More of the command below")); node("deskMore").assertHeightIsAtLeast(48.dp)
        val before = at(); tap("deskMore"); assertTrue(at() > before)
        var taps = 0; while (hasTag("deskMore") && taps++ < 20) tap("deskMore")
        assertFalse("nothing more below", hasTag("deskMore"))
        press(node("choice-once")); until { local.answers.isNotEmpty() }
    }
    @Test fun aShortCommandOnTheDeskHasNoSuchLine() {
        val run = start(); run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle()
        tap("deskOpen"); until { hasTag("approvalDesk") }; assertFalse(hasTag("deskMore"))
    }

    // ---- CARD-14: ticks survive an approval that comes in between ----

    @Test fun ticksAreKeptWhileAnApprovalIsAnswered() {
        val run = start(); run.clarify("q1", "Which hosts?", listOf("web-1", "web-2"), multi = true); until { hasTag("questionCard") }; idle()
        fun ticked(t: String) = compose.onNode(isToggleable() and hasText(t)).fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On
        press(compose.onNode(isToggleable() and hasText("web-2"))); idle(); assertTrue(ticked("web-2"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle(); run.settle("a1"); until { hasTag("questionCard") }; idle()
        assertTrue("still ticked", ticked("web-2")); assertFalse(ticked("web-1"))
        tap("submitAnswer"); until { local.answers.isNotEmpty() }; assertTrue(local.answers.single().third, "web-2" in local.answers.single().third)
    }

    // ---- UX-6: a sheet's title is a heading ----

    @Test fun theSourcesTitleIsAHeading() {
        val cited = app.talaria.links.CitedReply("x", listOf(app.talaria.links.Source(app.talaria.links.WebAddress.parse("https://example.com/a")!!, "A page")), emptyList())
        compose.setContent { TalariaTheme { app.talaria.ui.chat.SourcesSheet(cited) {} } }; until { hasTag("sourceList") }
        assertTrue(heading(compose.onNodeWithText("Sources").fetchSemanticsNode()))
    }

    // ---- CARD-13: back to where the sheet was ----

    @Test fun closingOneFilesChangesGoesBackToTheSamePlaceInTheList() {
        fun j(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
        val diff = (10..59).joinToString("") { n -> "--- a/file$n.txt\n+++ b/file$n.txt\n@@ -1 +1 @@\n-a\n+b\n" }
        with(local) { newSession("Tidy").also { s -> listOf(msg("user", "Tidy"), toolCallMsg("c1", "patch", "{}"), toolResultMsg("c1", "patch", """{"success": true, "diff": ${j(diff)}}"""), msg("assistant", "Tidied.")).forEach { s.addMessage(it) } } }
        show(); open("Tidy"); until { hasTag("changes") }; tap("changes"); until { hasTag("changeList") }
        node("changeList").performScrollToIndex(49); idle(); assertTrue(has("file59.txt"))
        press(compose.onAllNodes(hasTestTag("change") and androidx.compose.ui.test.hasAnyDescendant(hasText("file59.txt")), useUnmergedTree = true)[0]); idle(); until { hasTag("stepOutput") }
        back(); idle(); until { hasTag("changeList") }
        assertTrue("still at the end of the list", has("file59.txt"))
    }

    // ---- CARD-15: words that didn't reach the agent can be read in full before Send now ----

    @Test fun allOfAnUndeliveredMessageCanBeReadFirst() {
        val words = (1..10).joinToString("\n") { "Undelivered line $it" }
        val run = start(); run.pendingSteer = words; run.finish(output = "Done."); until { hasTag("undeliveredChip") }; idle()
        node("undeliveredOpen").assertHeightIsAtLeast(48.dp); tap("undeliveredOpen"); until { hasTag("queuedText") }
        assertEquals(words, node("queuedText").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text })
        assertEquals("nothing sent by reading", 1, local.runs.size)
        tap("queuedTakeBack"); until { local.runs.size == 2 }; assertEquals(words, local.latestRun().input); idle(); assertFalse(hasTag("queuedText"))
    }
}

package app.talaria.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.fake.FakeHermes
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** Approval and question cards on a working chat: no prompt answered the instant it appears, behind the app lock, hidden characters, said aloud once, a closed question, ticks kept. */
class PromptCardsTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private fun press(n: SemanticsNodeInteraction) { n.performSemanticsAction(SemanticsActions.OnClick) }
    private fun tap(tag: String) { press(node(tag)); idle() }
    private fun back() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() } }
    /** With the clock held: one frame per look, so what comes is seen on the frame it is drawn. */
    private fun framesUntil(cond: () -> Boolean) = until { compose.mainClock.advanceTimeByFrame(); cond() }
    /** Real time for an answer to go out, and very little of the screen's. */
    private fun aMoment() { compose.mainClock.advanceTimeBy(50); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper() }
    private fun heading(n: androidx.compose.ui.semantics.SemanticsNode) = n.config.getOrNull(SemanticsProperties.Heading) != null
    override val timing = QUICK.copy(sendBackoffMs = listOf(400, 600, 800), undoMs = 1500)
    private fun show() { h = UiHarness("Homelab" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private fun open(title: String) { until { drawn(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle() }
    /** The chat open with a task working in it. */
    private fun start(title: String = "Web server"): FakeHermes.Run {
        val s = local.newSession(title); if (!hasApp) show(); open(title)
        compose.onNodeWithTag("composer").performTextInput("Restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } && hasTag("liveLine") }; idle()
        return local.runs.values.last { it.sessionId == s.id }
    }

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
    /** An approval that comes while the app is locked; the clock is held as it opens, on the first frame that shows the card: [covered], on the first in which a screen reader has it, the lock screen still over it. */
    private fun approvalBehindTheLock(covered: Boolean = false) {
        val run = start(); assertTrue(canReach("composer")); lock(true); idle(); assertFalse(canReach("composer"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle(); idle()
        assertFalse(canReach("approvalCard")); assertEquals("nothing is said behind the lock", "", said())
        compose.mainClock.autoAdvance = false; lock(false); framesUntil { canReach("approvalCard") && (covered || !hasTag("unlock")) }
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

    @Test fun hiddenCharactersInACommandAreShownAndCopyIsExact() {
        val cmd = "rm -rf /srv/‮cod​.txt\r && ls‍"
        val run = start(); run.approval("a1", cmd, "Tidy ‮up."); until { hasTag("approvalCard") }; idle()
        for (mark in listOf("⟨U+202E⟩", "⟨U+200B⟩", "⟨U+000D⟩", "⟨U+200D⟩")) assertTrue(mark, compose.onAllNodes(hasText(mark, substring = true) and hasAnyAncestor(hasTestTag("command")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(drawn("This command has hidden characters")); assertTrue("the agent's words about it too", drawn("Tidy ⟨U+202E⟩up."))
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
        val run = start(); compose.openSavedAnswers(); until { drawn("Saved copies for this agent") }; idle()
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("sheetWaiting") }
        repeat(20) { compose.mainClock.advanceTimeByFrame(); assertEquals("", said()) }
    }

    @Test fun anAnswerToAClosedQuestionSaysSo() {
        val run = start(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("questionCard") }; idle()
        run.pending.clear() // answered elsewhere, and the app not told yet
        press(compose.onNodeWithText("web-1")); until { drawn("That question had closed.") }
    }

    @Test fun ticksAreKeptWhileAnApprovalIsAnswered() {
        val run = start(); run.clarify("q1", "Which hosts?", listOf("web-1", "web-2"), multi = true); until { hasTag("questionCard") }; idle()
        fun ticked(t: String) = compose.onNode(isToggleable() and hasText(t)).fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On
        press(compose.onNode(isToggleable() and hasText("web-2"))); idle(); assertTrue(ticked("web-2"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle(); run.settle("a1"); until { hasTag("questionCard") }; idle()
        assertTrue("still ticked", ticked("web-2")); assertFalse(ticked("web-1"))
        tap("submitAnswer"); until { local.answers.isNotEmpty() }; assertTrue(local.answers.single().third, "web-2" in local.answers.single().third)
    }
}

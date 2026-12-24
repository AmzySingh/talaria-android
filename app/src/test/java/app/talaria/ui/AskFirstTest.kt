package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.talaria.attach.Attached
import app.talaria.chat.ChatModel
import app.talaria.data.ChatDraft
import app.talaria.data.SavedAnswer
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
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

/** #192, DEC-10: while a question waits the box is its answer, and while an approval waits it adds nothing: words for the task never go as an answer, nor the reverse. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class AskFirstTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var sid: String
    private val shown = mutableStateOf<UiHarness?>(null)
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800), undoMs = 1_500)
    @After fun tearDown() { local.close() }

    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun has(t: String) = nodes(hasText(t, substring = true)).isNotEmpty()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun until(ms: Long = 15_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(900); compose.waitForIdle() }
    private fun settle(ms: Long = 700) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end }; idle() }
    private fun action(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun type(t: String) { compose.onNodeWithTag("composer").performTextInput(t); idle() }
    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun boxIs() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
    private fun draft(): ChatDraft = h.graph.drafts[chatKey("agent-0", sid)]
    private fun state() = h.graph.runs.trackers.value.single().state.value
    private fun posts(what: String) = local.requests.count { it.method == "POST" && it.path.endsWith(what) }
    private fun said() = local.answers.map { it.second to it.third }
    private fun nothingWent() { settle(); assertEquals(0, posts("/steer")); assertEquals(0, posts("/clarify")); assertEquals(1, local.runs.size) }

    private fun show(scale: Float = 1f) {
        shown.value = h
        compose.setContent { shown.value?.let { now -> key(now) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { TalariaTheme { TalariaRoot(now.graph) } } } } }
    }
    private fun openChat() { until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle() }
    private fun working(scale: Float = 1f): FakeHermes.Run {
        sid = local.newSession("Web server").id; h = UiHarness("Homelab" to local, timing = timing); show(scale); openChat()
        type("Move the photos"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; idle()
        return local.latestRun()
    }
    private fun FakeHermes.Run.asks(id: String = "q1", words: String = "Which disk?") { clarify(id, words, listOf("sda", "sdb")); until { has(words) }; idle() }
    private fun FakeHermes.Run.wants(id: String = "a1") { approval(id, "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle() }

    // ---- a question ----

    @Test fun anEmptyBoxIsTheQuestionsAnswer() {
        working().asks()
        assertTrue(has("Or type your own answer…")); assertEquals("TalkBack too", "Your answer", boxIs())
        assertFalse(has("Answer in my own words") || has("Skip question")); until { has("Skip, let Homelab decide") }
        type("The new one"); assertTrue("said in words once it is begun, not only by its edge", hasTag("answerCaption")); assertEquals("", draft().text)
        compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() }; settle()
        assertEquals(listOf("q1" to "The new one"), said()); assertEquals(0, posts("/steer")); assertEquals(1, local.runs.size)
    }
    @Test fun aQuestionWithoutChoicesHasNoOr() {
        working().clarify("q1", "Which disk?", emptyList()); until { has("Which disk?") }; idle()
        assertTrue(has("Type your answer…")); assertFalse(has("Or type your own answer…"))
    }
    @Test fun halfASentenceForTheTaskIsNeverAnAnswer() {
        val run = working(); type("And check the"); run.asks()
        assertEquals("And check the", box()); assertEquals("Message", boxIs()); assertFalse(has("Or type your own answer…"))
        compose.onNodeWithTag("send").performClick(); until { has("Answer Homelab first. Your words are kept.") }; nothingWent(); assertEquals("And check the", box())
        type(" logs"); assertEquals("And check the logs", draft().text); assertTrue(draft().answers.isEmpty())
        run.settle("q1"); until { !hasTag("questionCard") }; idle(); compose.onNodeWithTag("send").performClick()
        until { local.steers.isNotEmpty() }; assertEquals(listOf("And check the logs"), local.steers.toList()); assertTrue(local.answers.isEmpty())
    }
    /** By its line and by the card itself: the draft waits meanwhile, and is back afterwards. */
    @Test fun aTapOnTheCardMakesTheBoxItsAnswer() {
        val run = working(); type("And the logs"); run.asks(); compose.onNodeWithText("Which disk?").performTouchInput { click() }
        until { has("Or type your own answer…") }; idle(); assertEquals("", box()); assertEquals(true, compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.Focused])
        type("Neither"); compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() && !hasTag("questionCard") }; settle()
        assertEquals(listOf("q1" to "Neither"), said()); assertEquals("And the logs", box()); assertEquals(0, posts("/steer"))
        run.asks("q2", "Which folder?"); assertEquals("only the question that was tapped", "And the logs", box())
        tap("ownWords"); until { has("Or type your own answer…") }; assertEquals("", box())
    }
    @Test fun emptyingTheBoxGivesItToTheQuestion() {
        val run = working(); type("And the logs"); run.asks(); assertFalse(has("Or type your own answer…"))
        compose.onNodeWithTag("composer").performTextClearance(); until { has("Or type your own answer…") }; idle()
        type("sdc"); assertEquals("", draft().text); compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() }; assertEquals(listOf("q1" to "sdc"), said())
    }
    @Test fun aSecondQuestionGetsNothingOfTheFirstsAnswer() {
        val run = working(); run.asks(); run.clarify("q2", "Which folder?", listOf("a", "b")); settle()
        type("The new one"); compose.onNodeWithTag("send").performClick(); until { has("Which folder?") }; idle()
        assertEquals(listOf("q1" to "The new one"), said()); assertEquals("", box()); assertTrue(has("Or type your own answer…"))
        type("Pictures"); compose.onNodeWithTag("send").performClick(); until { local.answers.size == 2 }; assertEquals("q2" to "Pictures", said().last()); assertEquals(0, posts("/steer"))
    }

    /** The keyboard reports the words once more just after Send (its underline goes): they went, and aren't an answer begun again. */
    @Test fun whatWasSentIsntAnAnswerAgain() {
        val run = working(); run.asks(); type("The new one"); sendAndTheKeyboardIsLate(); until { local.answers.isNotEmpty() && !hasTag("questionCard") }; settle()
        assertEquals(listOf("q1" to "The new one"), said()); assertTrue("${draft().answers}", draft().answers.isEmpty()); assertFalse(hasTag("closedAnswer"))
        type("And the logs"); sendAndTheKeyboardIsLate(); until { local.steers.isNotEmpty() }; settle(); assertEquals("nor a message", "", box())
    }
    private fun sendAndTheKeyboardIsLate() {
        val send = action("send"); val cursor = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsActions.SetSelection].action!!
        compose.runOnUiThread { send(); cursor(1, 1, false) }
    }

    // ---- the instant of the tap: what is drawn is a frame behind ----

    private fun late(change: () -> Unit, there: () -> Boolean) {
        val send = action("send"); compose.mainClock.autoAdvance = false; change()
        val end = System.currentTimeMillis() + 10_000; while (!there() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }; assertTrue(there())
        compose.runOnUiThread { send() }; compose.mainClock.autoAdvance = true
    }
    @Test fun anAnswerNeverGoesToTheQuestionThatTookItsPlace() {
        val run = working(); run.asks(); type("The new one")
        late({ run.settle("q1"); run.clarify("q2", "Delete the rest?", listOf("Yes", "No")) }) { state().prompts.singleOrNull()?.id == "q2" }
        until { has("Delete the rest?") }; nothingWent(); assertEquals("", box()); assertEquals("kept", listOf("q1" to "The new one"), draft().answers.map { it.promptId to it.text }); assertTrue(hasTag("closedAnswer"))
    }
    @Test fun aMessageTappedAsAQuestionComesStaysInTheBox() {
        val run = working(); type("And the logs")
        late({ run.clarify("q1", "Which disk?", listOf("sda")) }) { state().prompts.isNotEmpty() }
        nothingWent(); assertEquals("And the logs", box()); assertTrue(draft().answers.isEmpty())
        tap("stop"); until { posts("/stop") == 1 } // it isn't where Send was
    }
    @Test fun anAnswerTappedAsAnApprovalComesWaitsForIt() {
        val run = working(); run.asks(); type("The new one")
        late({ run.approval("a1", "sudo reboot", "Reboot.") }) { state().prompts.size == 2 }
        until { hasTag("approvalCard") }; nothingWent(); assertEquals("The new one", box())
    }
    /** The card came up under a finger on its way to the box, and Stop where the words were: for a moment neither does anything. */
    @Test fun aFingerOnItsWayElsewhereChangesNothing() {
        val run = working(); type("And the logs"); compose.mainClock.autoAdvance = false
        fun frames(n: Int = 1) = repeat(n) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
        fun framesUntil(cond: () -> Boolean) { val end = System.currentTimeMillis() + 10_000; while (!cond() && System.currentTimeMillis() < end) { frames(); Thread.sleep(2) }; assertTrue(cond()) }
        run.clarify("q1", "Which disk?", listOf("sda")); framesUntil { hasTag("ownWords") && hasTag("stop") }
        val card = action("ownWords"); val stop = action("stop"); compose.runOnUiThread { card(); stop() }; frames(5); assertEquals("And the logs", box()); assertEquals("Message", boxIs())
        frames(60); Thread.sleep(300); assertEquals(0, posts("/stop"))
        val again = action("ownWords"); compose.runOnUiThread { again() }; framesUntil { boxIs() == "Your answer" }; compose.mainClock.autoAdvance = true; assertEquals("", box())
    }
    /** Undo send: the question comes while the message waits to go. */
    @Test fun aMessageThatWaitsForUndoDoesntGoIntoAQuestion() {
        val run = working(); h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }
        type("And the logs"); compose.onNodeWithTag("send").performClick(); until { hasTag("undoSend") }; run.clarify("q1", "Which disk?", listOf("sda")); until { !hasTag("undoSend") }
        settle(2_000); nothingWent(); assertEquals("And the logs", box()); tap("stop"); until { posts("/stop") == 1 }
    }

    // ---- an approval ----

    @Test fun anApprovalComesBeforeTheBox() {
        val run = working(); run.wants()
        assertTrue(has("Answer Homelab first…")); assertFalse(has("Add to the current task…")); assertTrue("Stop is there", hasTag("stop"))
        type("Then the logs"); assertTrue("and stays, with words in the box", hasTag("stop")); assertEquals("Then the logs", draft().text)
        assertEquals("Off. Answer Homelab first", compose.onNodeWithTag("send").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        compose.onNodeWithTag("send").performClick(); until { has("Answer Homelab first. Your words are kept.") }; nothingWent(); assertEquals("Then the logs", box())
        tap("choice-deny"); until { local.answers.any { it.third == "deny" } && !hasTag("approvalCard") }; idle(); assertEquals("Then the logs", box())
        compose.onNodeWithTag("send").performClick(); until { local.steers.isNotEmpty() }; assertEquals(listOf("Then the logs"), local.steers.toList())
    }
    @Test fun stopStopsWithWordsInTheBox() {
        val run = working(); type("Then the logs"); run.wants(); tap("stop"); until { posts("/stop") == 1 }; assertEquals("Then the logs", box()); assertTrue(local.answers.isEmpty())
    }
    /** What was chosen for the box ("Send after it finishes") waits too, and counts again afterwards. */
    @Test fun nothingIsQueuedWhileAnApprovalWaits() {
        val run = working(); type("Then the logs"); until { has("Send after it finishes") }; compose.onNodeWithText("Send after it finishes").performClick(); idle(); run.wants()
        compose.onNodeWithTag("send").performClick(); settle(); assertEquals(null, state().queued); assertEquals("Then the logs", box())
        tap("choice-deny"); until { !hasTag("approvalCard") }; idle(); assertTrue(hasTag("queueWhen")); compose.onNodeWithTag("send").performClick(); until { state().queued == "Then the logs" }; assertEquals(0, posts("/steer"))
    }
    /** An answer begun stays in the box under the approval, can't go before it, and goes to its own question after it. */
    @Test fun anApprovalOverABegunAnswerHoldsIt() {
        val run = working(); run.asks(); type("The new one"); run.wants(); assertEquals("The new one", box()); assertEquals("Your answer", boxIs())
        compose.onNodeWithTag("send").performClick(); nothingWent(); assertEquals("The new one", box())
        run.settle("a1"); until { hasTag("questionCard") }; idle(); compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() }; assertEquals(listOf("q1" to "The new one"), said())
    }
    /** The app's own commands aren't for the task; /retry is a message, and waits. */
    @Test fun commandsInTheBox() {
        val run = working(); run.wants(); type("/retry"); compose.onNodeWithTag("send").performClick(); until { has("Answer Homelab first.") }; nothingWent()
        type("/stop"); compose.onNodeWithTag("send").performClick(); until { posts("/stop") == 1 }
    }

    // ---- what is in the box besides ----

    @Test fun whatIsAttachedStaysWithTheDraft() {
        val run = working(); val f = h.graph.attached.put("notes.txt", Attached.Kind.Text, "text".toByteArray())
        compose.runOnUiThread { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(files = listOf(f)) } }; until { hasTag("attached") }
        run.asks(); assertFalse("the box isn't empty", has("Or type your own answer…")); assertTrue(hasTag("attached"))
        tap("ownWords"); until { has("Or type your own answer…") }; assertFalse("an answer has none", hasTag("attached"))
        type("sdc"); compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() && hasTag("attached") }; assertEquals(listOf("q1" to "sdc"), said()); assertEquals(listOf(f), draft().files)
    }
    @Test fun aQuestionLeavesTheLargeBoxAlone() {
        val run = working(); type("A long story"); tap("deskGrip"); until { hasTag("writingDesk") }; run.asks()
        assertTrue(hasTag("writingDesk")); assertEquals("A long story", box()); type(" goes on"); assertEquals("A long story goes on", draft().text); assertTrue(draft().answers.isEmpty())
    }
    /** Speech that was begun for the task comes in after the question: it is the draft's, and shows. */
    @Test fun wordsSpokenForTheTaskStayItsOwn() {
        val run = working(); val m = ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(sid))
        run.clarify("q1", "Which disk?", listOf("sda")); until { m.answering?.id == "q1" }
        compose.runOnUiThread { m.addSpoken(null, "and the logs") }; assertEquals(null, m.answering); assertEquals("and the logs", m.draft); compose.runOnUiThread { m.send() }; nothingWent(); assertEquals("and the logs", m.draft)
        compose.runOnUiThread { m.answerInOwnWords(state().prompts.single()) }; assertEquals("tapped since", "q1", m.answering?.id)
        compose.runOnUiThread { m.addSpoken(null, "too") }; assertEquals("no answer begun: what was said shows", null, m.answering); assertEquals("and the logs too", m.draft)
    }
    @Test fun anotherAgentsChatIsLeftAlone() {
        FakeHermes().use { other ->
            sid = local.newSession("Web server").id; val there = other.newSession("Mail").id; h = UiHarness("Homelab" to local, "Cloud" to other, timing = timing)
            until { h.graph.agents.value.size == 2 }
            fun model(agent: String, s: String) = ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), agent, app.talaria.api.SessionDto(s))
            val here = model("agent-0", sid); val far = model("agent-1", there)
            compose.runOnUiThread { here.draft = "go"; here.send(); far.draft = "go"; far.send() }
            until { h.graph.runs.trackers.value.size == 2 && h.graph.runs.trackers.value.all { it.state.value.runId != null } }
            local.latestRun().clarify("q1", "Which disk?", listOf("sda")); until { here.answering?.id == "q1" }; assertEquals(null, far.answering)
            compose.runOnUiThread { far.draft = "and the logs"; far.send() }; until { other.steers.isNotEmpty() }; assertEquals(listOf("and the logs"), other.steers.toList()); assertEquals(0, posts("/clarify"))
        }
    }
    @Test fun bothAreThereAfterTheAppWasKilled() {
        val run = working(); type("And the logs"); run.asks(); tap("ownWords"); type("The new")
        until { kotlinx.coroutines.runBlocking { h.rawStore.drafts() }.values.any { d -> d.text == "And the logs" && d.answers.any { it.text == "The new" } } }
        h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; h = UiHarness("Homelab" to local, restartOf = h, timing = timing); shown.value = h; compose.waitForIdle()
        until { has("Web server") || hasTag("composer") }; if (!hasTag("composer")) openChat(); until { hasTag("ownWords") }; idle()
        assertEquals("the box holds words for the task", "And the logs", box()); assertTrue(has("Go on with your answer")); tap("ownWords"); until { box() == "The new" }; idle()
        type(" one"); compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() && box() == "And the logs" }; assertEquals(listOf("q1" to "The new one"), said()); assertEquals(0, posts("/steer"))
    }

    // ---- an answer begun earlier (kept when the app was closed, or typed in a notice) ----

    private fun kept(words: String) { compose.runOnUiThread { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(answers = listOf(SavedAnswer("q1", 1, words))) } } }
    @Test fun anAnswerBegunEarlierNeverTakesTheBoxFromWordsForTheTask() {
        val run = working(); type("And the logs"); kept("The new"); run.clarify("q1", "Which disk?", listOf("sda")); until { hasTag("questionCard") }
        compose.onNodeWithTag("send").performClick(); nothingWent(); assertEquals("And the logs", box())
        type(" and videos"); assertEquals("And the logs and videos", draft().text); assertEquals("The new", draft().answers.single().text)
    }
    @Test fun norAnEmptyBoxWithTheCursorInIt() {
        val run = working(); compose.onNodeWithTag("composer").performClick(); idle(); kept("The new"); run.asks()
        assertEquals("", box()); assertEquals("Message", boxIs()); assertTrue(has("Answer Homelab first…")); type("And the logs"); assertEquals("And the logs", draft().text); assertEquals("The new", draft().answers.single().text)
        tap("ownWords"); until { box() == "The new" }
    }
    /** In a box nobody uses it comes up by itself, with Send where Stop was: for a moment that sends nothing. */
    @Test fun inAnIdleBoxItComesUpAndSendWaitsAMoment() {
        val run = working(); kept("The new"); until { kotlinx.coroutines.runBlocking { h.rawStore.drafts() }.values.any { it.answers.isNotEmpty() } }
        h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; h = UiHarness("Homelab" to local, restartOf = h, timing = timing); shown.value = h; compose.waitForIdle()
        until { has("Web server") || hasTag("composer") }; if (!hasTag("composer")) openChat(); until { h.graph.runs.trackers.value.singleOrNull()?.state?.value?.runId != null }; idle()
        run.clarify("q1", "Which disk?", listOf("sda")); compose.waitUntil(15_000) { ShadowLooper.idleMainLooper(); box() == "The new" }
        compose.onNodeWithTag("send").performClick(); Thread.sleep(400); assertEquals(0, posts("/clarify")); idle()
        compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() }; assertEquals(listOf("q1" to "The new"), said())
    }
    /** Taken out to be written again, it is still the answer, also with an approval over it. */
    @Test fun anAnswerThatIsEmptiedKeepsTheBox() {
        val run = working(); type("And the logs"); run.asks(); tap("ownWords"); type("The new"); run.wants()
        compose.runOnUiThread { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(text = "And the logs, spoken since") } }; idle(); assertEquals("The new", box())
        compose.onNodeWithTag("composer").performTextClearance(); idle(); assertEquals("", box()); assertEquals("Your answer", boxIs()); assertTrue(has("Answer Homelab first…"))
        type("sdc"); assertEquals("And the logs, spoken since", draft().text); assertEquals("sdc", draft().answers.single().text)
    }
    /** After a message is sent the cursor stays in the box with the keyboard put away: a question doesn't bring it up over its card. */
    @Test fun aQuestionBringsNoKeyboard() {
        val run = working(); compose.onNodeWithTag("composer").performClick(); idle(); run.asks(); assertTrue(has("Or type your own answer…"))
        assertEquals(false, compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.Focused])
    }

    // ---- once Stop was tapped ----

    @Test fun afterStopWhatIsNextCanBeQueuedButNotAdded() {
        local.stopTakesMs = 20_000; val run = working(); run.asks(); run.wants(); tap("stop"); until { state().stopping }; idle()
        assertFalse(has("Answer Homelab first…")); assertEquals("nor is the box a question's now", "Message", boxIs())
        type("Do the videos"); compose.onNodeWithTag("send").performClick(); until { state().queued == "Do the videos" }; assertEquals(0, posts("/steer")); assertEquals(0, posts("/clarify"))
    }

    /** Also once what it waited for is settled, while it is still being stopped. */
    @Test fun norAfterWhatItWaitedForIsSettled() {
        local.stopTakesMs = 20_000; working(); tap("stop"); until { state().stopping }; idle(); assertFalse(has("Add to the current task…"))
        type("Do the videos"); compose.onNodeWithTag("send").performClick(); until { state().queued == "Do the videos" }; assertEquals(0, posts("/steer")); assertEquals(1, local.runs.size)
    }

    // ---- room ----

    /** Every control whole, a finger wide, and none on another. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun allOfItFitsASmallPhoneWithHugeText() {
        val run = working(2f); run.wants(); assertTrue(has("Answer Homelab first…"))
        type("Then the logs"); val root = compose.onRoot().fetchSemanticsNode().boundsInRoot; val finger = 47.5f * 2
        val all = listOf("Stop task", "Voice input", "Send", "Attach").map { it to compose.onNodeWithContentDescription(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        for ((n, b) in all) assertTrue("$n $b", b.left >= 0 && b.right <= root.right && b.bottom <= root.bottom && b.width >= finger && b.height >= finger)
        for ((n, a) in all) for ((o, b) in all) if (n < o) assertFalse("$n on $o", a.overlaps(b))
    }
}

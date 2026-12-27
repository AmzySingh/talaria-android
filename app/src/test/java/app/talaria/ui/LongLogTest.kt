package app.talaria.ui

import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.talaria.fake.FakeHermes
import app.talaria.history.Transcript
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

/** Tasks of many steps: opening their log, loading them, and what a finished one costs while another reply comes in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class LongLogTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun settle(ms: Long = 1500) { compose.waitForIdle(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun tag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun FakeHermes.Session.steps(n: Int, name: String = "s") = with(local) { repeat(n) { addMessage(toolCallMsg("$name$it", "read_file", "{\"path\": \"/srv/$name$it/x.kt\"}")); addMessage(toolResultMsg("$name$it", "read_file", "line $it")) } }

    private fun open(title: String, shown: String): UiHarness {
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has(title) }; compose.onNodeWithText(title).performClick(); until { has(shown) }
        return h
    }

    private fun header() = compose.onNode(hasTestTag("logHeader") and hasText("40 steps", substring = true))
    private fun top() = header().fetchSemanticsNode().positionInRoot.y

    private fun chatWithALog(after: Boolean, still: Boolean = false, question: String = "Build it") {
        Settings.Global.putFloat(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (still) 0f else 1f)
        val s = local.newSession("Builds")
        with(local) {
            repeat(4) { s.addMessage(msg("user", "Question $it")); s.addMessage(msg("assistant", "Answer $it. " + "More words about it. ".repeat(20))) }
            s.addMessage(msg("user", question)); s.steps(40); s.addMessage(msg("assistant", "Built."))
            if (after) { s.addMessage(msg("user", "Thanks")); s.addMessage(msg("assistant", "Any time.")) }
        }
        open("Builds", if (after) "Any time." else "Built."); until { has("Question 3") }; settle()
    }
    /** READ-2: the steps open over the chat, which stays as it is under them. */
    private fun staysPut() {
        val at = top()
        header().performClick(); settle()
        assertTrue(tag("stepsSheet")); assertEquals("its header stays where it was", at, top(), 1f)
        compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; settle()
        assertFalse(tag("stepsSheet")); assertEquals("closed too", at, top(), 1f)
    }

    /** CHAT-1 */
    @Test fun theNewestTasksStepsOpenOverAChatThatStaysAsItIs() { chatWithALog(after = false); staysPut() }
    @Test fun anEarlierTasksToo() { chatWithALog(after = true); staysPut() }
    @Test fun scrolledUpToo() {
        chatWithALog(after = true)
        compose.onNodeWithTag("conversation").performScrollToIndex(1); settle()
        staysPut()
    }

    /** A log no longer opens in the chat; a long question does, held in the same way. A log left open closes there: `QuietLineTest.aLogLeftOpenStaysUntilItIsClosed`. */
    private fun long() = compose.onNodeWithTag("foldQuestion", useUnmergedTree = true)
    private fun bubble() = compose.onAllNodes(hasTestTag("userBubble"), useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.positionInRoot.y }
    private val eighty = (1..80).joinToString("\n") { "line-$it-of-the-log" }

    @Test fun aLongQuestionOpensInPlace() = opensInPlace(still = false)
    @Test fun withoutAnimationsToo() = opensInPlace(still = true)
    private fun opensInPlace(still: Boolean) {
        chatWithALog(after = false, still = still, question = eighty); val at = bubble()
        long().performClick(); settle(); assertTrue(has("line-40-of")); assertEquals("opened, its top stays where it was", at, bubble(), 4f)
    }

    /** Review r1: a finger scrolls while it opens, for longer than the opening lasts. Letting go moves nothing. */
    @Test fun scrollingWhileItOpensDoesntJumpWhenTheScrollEnds() {
        chatWithALog(after = false, question = eighty)
        compose.mainClock.autoAdvance = false
        long().performClick(); compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        val list = compose.onNodeWithTag("conversation")
        list.performTouchInput { down(center); repeat(6) { moveBy(Offset(0f, 40f)) } }
        settle(3000)
        val at = bubble()
        list.performTouchInput { moveBy(Offset(0f, 40f)) }; settle(100)
        assertEquals("the finger still moves it", at + 40, bubble(), 2f)
        list.performTouchInput { advanceEventTime(500); up() }
        settle(3000)
        assertTrue(has("line-40-of")); assertEquals("let go, it stays where the finger left it", at + 40, bubble(), 4f)
    }

    /** CHAT-5: one question and 300 rows of steps. */
    @Test fun aLongTaskLoadsInFewPagesAndItsOpenStepsAreCompleted() {
        val s = local.newSession("Long build")
        with(local) { s.addMessage(msg("user", "The long question")); s.steps(150); s.addMessage(msg("assistant", "All built.")) }
        local.messagesDelayMs = 700
        open("Long build", "All built.")
        until { tag("logHeader") }
        compose.onNodeWithTag("logHeader").performClick(); until { tag("stepsTitle") }
        fun title() = compose.onNodeWithTag("stepsTitle", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        val before = title()
        until(30_000) { "150 steps" in title() }; settle() // READ-2: older steps come into the open sheet, above the others
        assertTrue("more steps came after it was opened: $before", "150 steps" !in before)
        assertTrue("the first of them", has("/srv/s0/x.kt"))
        val older = local.requests.filter { "/messages" in it.path && it.query["include_compacted"] == null && (it.query["offset"] ?: "0") != "0" }
        assertTrue("${older.size} pages of older rows", older.size <= 3)
    }

    /** CHAT-3: a task that failed is on the screen, and the next one's words come in: the history isn't worked out again for each. */
    @Test fun wordsComingInDontRebuildTheHistory() {
        val s = local.newSession("Builds")
        with(local) { s.addMessage(msg("user", "Hello")); s.addMessage(msg("assistant", "Hi there.")) }
        val h = open("Builds", "Hi there.")
        fun send(text: String): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }; return local.latestRun() }
        send("Build it").finish(status = "failed", error = "Invalid input")
        until { h.graph.runs.trackers.value.all { it.state.value.synced } && tag("errorCard") }; settle()
        val run = send("Again, please")
        run.delta("Word"); until { has("Word") }; settle()
        assertTrue("the failed one is still on the screen", tag("errorCard"))
        val built = java.util.concurrent.atomic.AtomicInteger() // this chat's only: other work in the test process can read histories too
        Transcript.onTurns = { rows -> if (rows.any { it.text == "Hi there." }) built.incrementAndGet() }
        try { repeat(20) { run.delta(" w$it"); until { has(" w$it") }; settle(50) } } finally { Transcript.onTurns = null }
        assertEquals(0, built.get())
    }

    /** 0.0.4: the same with answer cards on, and one in the chat. */
    @Test fun norWithAnAnswerCardInIt() {
        val s = local.newSession("Builds"); val card = "Hi there.\n\n```talaria-card\nfact: Used | 94%\nbutton: Show me the list\n```"
        with(local) { s.addMessage(msg("user", "Hello")); s.addMessage(msg("assistant", card)) }
        val h = open("Builds", "Hi there."); h.write { updateSettings { it.copy(answerCards = true) } }; until { tag("cardButton0") }
        fun send(text: String): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }; return local.latestRun() }
        send("Build it").finish(status = "failed", error = "Invalid input")
        until { h.graph.runs.trackers.value.all { it.state.value.synced } && tag("errorCard") }; settle()
        val run = send("Again, please")
        run.delta("Word"); until { has("Word") }; settle()
        assertTrue("the failed one is still on the screen", tag("errorCard")); assertTrue("and the card", tag("answerCard"))
        val built = java.util.concurrent.atomic.AtomicInteger() // the chat's rows, or the card read again (its button is looked at as a message would be)
        Transcript.onTurns = { rows -> if (rows.any { it.text == card || it.text == "Show me the list" }) built.incrementAndGet() }
        try { repeat(20) { run.delta(" w$it"); until { has(" w$it") }; settle(50) } } finally { Transcript.onTurns = null }
        assertEquals(0, built.get())
    }

    /** 0.0.5: the same with suggestions on, and one in the chat's last reply. */
    @Test fun norWithASuggestionInIt() {
        val s = local.newSession("Builds"); val asks = "Hi there.\n\n```talaria-card\nnext: Show me the list\n```"
        with(local) { s.addMessage(msg("user", "Hello")); s.addMessage(msg("assistant", asks)) }
        val h = open("Builds", "Hi there."); h.write { updateSettings { it.copy(suggestNext = true) } }; until { tag("suggestion") }
        fun send(text: String): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }; return local.latestRun() }
        send("Build it").finish(status = "failed", error = "Invalid input")
        until { h.graph.runs.trackers.value.all { it.state.value.synced } && tag("errorCard") }; settle(); assertTrue("not after one that failed", !tag("suggestion"))
        val run = send("Again, please")
        run.delta("Word"); until { has("Word") }; settle()
        val built = java.util.concurrent.atomic.AtomicInteger()
        Transcript.onTurns = { rows -> if (rows.any { it.text == asks || it.text == "Show me the list" }) built.incrementAndGet() }
        try { repeat(20) { run.delta(" w$it"); until { has(" w$it") }; settle(50) } } finally { Transcript.onTurns = null }
        assertEquals(0, built.get())
    }

    /** CHAT-3: a step's label is read from its arguments once (they can hold a whole file). */
    @Test fun aStepsLabelIsReadOncePerRow() {
        val rows = with(local) { listOf(toolCallMsg("c1", "write_file", "{\"path\": \"/srv/a.kt\", \"content\": \"x\"}")) }.map { app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.MessageDto.serializer(), it) }
        fun label() = (Transcript.turns(rows).single().log.single() as app.talaria.run.LogItem.Tool).label
        assertEquals("/srv/a.kt", label())
        org.junit.Assert.assertSame(label(), label())
    }
}

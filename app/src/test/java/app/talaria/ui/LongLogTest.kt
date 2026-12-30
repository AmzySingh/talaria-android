package app.talaria.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.history.Transcript
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tasks of many steps: opening their log, loading them, and what a finished one costs while another reply comes in. */
class LongLogTest : UiTest() {

    private fun settle(ms: Long = 1500) { compose.waitForIdle(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun FakeHermes.Session.steps(n: Int, name: String = "s") = with(local) { repeat(n) { addMessage(toolCallMsg("$name$it", "read_file", "{\"path\": \"/srv/$name$it/x.kt\"}")); addMessage(toolResultMsg("$name$it", "read_file", "line $it")) } }

    private fun open(title: String, shown: String): UiHarness {
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has(title) }; compose.onNodeWithText(title).performClick(); until { has(shown) }
        return h
    }

    private fun header() = compose.onNode(hasTestTag("logHeader") and hasText("40 steps", substring = true))
    private fun top() = header().fetchSemanticsNode().positionInRoot.y

    private fun chatWithALog(after: Boolean, question: String = "Build it") {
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
        assertTrue(hasTag("stepsSheet")); assertEquals("its header stays where it was", at, top(), 1f)
        compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; settle()
        assertFalse(hasTag("stepsSheet")); assertEquals("closed too", at, top(), 1f)
    }

    /** CHAT-1 */
    @Test fun theNewestTasksStepsOpenOverAChatThatStaysAsItIs() { chatWithALog(after = false); staysPut() }
    @Test fun scrolledUpToo() {
        chatWithALog(after = true)
        compose.onNodeWithTag("conversation").performScrollToIndex(1); settle()
        staysPut()
    }

    /** A log no longer opens in the chat; a long question does, held in the same way. A log left open closes there: `QuietLineTest.aLogLeftOpenStaysUntilItIsClosed`. */
    private fun long() = compose.onNodeWithTag("foldQuestion", useUnmergedTree = true)
    private fun bubble() = compose.onAllNodes(hasTestTag("userBubble"), useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.positionInRoot.y }
    private val eighty = (1..80).joinToString("\n") { "line-$it-of-the-log" }

    @Test fun aLongQuestionOpensInPlace() {
        chatWithALog(after = false, question = eighty); val at = bubble()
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
        until { hasTag("logHeader") }
        compose.onNodeWithTag("logHeader").performClick(); until { hasTag("stepsTitle") }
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
        until { h.graph.runs.trackers.value.all { it.state.value.synced } && hasTag("errorCard") }; settle()
        val run = send("Again, please")
        run.delta("Word"); until { has("Word") }; settle()
        assertTrue("the failed one is still on the screen", hasTag("errorCard"))
        val built = java.util.concurrent.atomic.AtomicInteger() // this chat's only: other work in the test process can read histories too
        Transcript.onTurns = { rows -> if (rows.any { it.text == "Hi there." }) built.incrementAndGet() }
        try { repeat(20) { run.delta(" w$it"); until { has(" w$it") }; settle(50) } } finally { Transcript.onTurns = null }
        assertEquals(0, built.get())
    }

    /** 0.0.4: the same with answer cards on, and one in the chat. */
    @Test fun norWithAnAnswerCardInIt() {
        val s = local.newSession("Builds"); val card = "Hi there.\n\n```talaria-card\nfact: Used | 94%\nbutton: Show me the list\n```"
        with(local) { s.addMessage(msg("user", "Hello")); s.addMessage(msg("assistant", card)) }
        val h = open("Builds", "Hi there."); h.write { updateSettings { it.copy(answerCards = true) } }; until { hasTag("cardButton0") }
        fun send(text: String): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }; return local.latestRun() }
        send("Build it").finish(status = "failed", error = "Invalid input")
        until { h.graph.runs.trackers.value.all { it.state.value.synced } && hasTag("errorCard") }; settle()
        val run = send("Again, please")
        run.delta("Word"); until { has("Word") }; settle()
        assertTrue("the failed one is still on the screen", hasTag("errorCard")); assertTrue("and the card", hasTag("answerCard"))
        val built = java.util.concurrent.atomic.AtomicInteger() // the chat's rows, or the card read again (its button is looked at as a message would be)
        Transcript.onTurns = { rows -> if (rows.any { it.text == card || it.text == "Show me the list" }) built.incrementAndGet() }
        try { repeat(20) { run.delta(" w$it"); until { has(" w$it") }; settle(50) } } finally { Transcript.onTurns = null }
        assertEquals(0, built.get())
    }

    /** 0.0.5: the same with suggestions on, and one in the chat's last reply. */
    @Test fun norWithASuggestionInIt() {
        val s = local.newSession("Builds"); val asks = "Hi there.\n\n```talaria-card\nnext: Show me the list\n```"
        with(local) { s.addMessage(msg("user", "Hello")); s.addMessage(msg("assistant", asks)) }
        val h = open("Builds", "Hi there."); h.write { updateSettings { it.copy(suggestNext = true) } }; until { hasTag("suggestion") }
        fun send(text: String): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }; return local.latestRun() }
        send("Build it").finish(status = "failed", error = "Invalid input")
        until { h.graph.runs.trackers.value.all { it.state.value.synced } && hasTag("errorCard") }; settle(); assertTrue("not after one that failed", !hasTag("suggestion"))
        val run = send("Again, please")
        run.delta("Word"); until { has("Word") }; settle()
        val built = java.util.concurrent.atomic.AtomicInteger()
        Transcript.onTurns = { rows -> if (rows.any { it.text == asks || it.text == "Show me the list" }) built.incrementAndGet() }
        try { repeat(20) { run.delta(" w$it"); until { has(" w$it") }; settle(50) } } finally { Transcript.onTurns = null }
        assertEquals(0, built.get())
    }

    /** 0.0.11: as a task ends its chat asks for the history's turns again and again: they are made once. */
    @Test fun aTaskThatEndsMakesTheHistorysTurnsOnce() {
        val s = local.newSession("Builds")
        with(local) { repeat(12) { s.addMessage(msg("user", "Question $it")); s.addMessage(msg("assistant", "Answer $it.")) } }
        val h = open("Builds", "Answer 11.")
        compose.onNodeWithTag("composer").performTextInput("Build it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        val run = local.latestRun(); run.delta("Built."); until { has("Built.") }; settle()
        val built = java.util.concurrent.atomic.AtomicInteger()
        // Asked by the chat itself, not by what watches the task.
        Transcript.onTurns = { rows -> if (rows.any { it.text == "Answer 3." } && Throwable().stackTrace.any { it.className.startsWith("app.talaria.chat.") }) built.incrementAndGet() }
        try { run.finish(output = "Built."); until { h.graph.runs.trackers.value.isEmpty() }; settle() } finally { Transcript.onTurns = null }
        assertTrue(has("Built.")); assertEquals(1, built.get())
    }

    /** What a row keeps of a step's result once it is read. */
    private fun app.talaria.api.MessageDto.isRead(what: String) = (javaClass.getDeclaredField("$what\$delegate").also { it.isAccessible = true }.get(this) as Lazy<*>).isInitialized()

    /** 0.0.11: a step's result can be a whole file: it is read as its row comes in, not by the screen that draws it. */
    @Test fun whatTheStepsReturnedIsReadBeforeItIsDrawn() {
        val s = local.newSession("Builds")
        fun answered(q: String, a: String) = with(local) { s.addMessage(msg("user", q)); s.steps(30, q); s.addMessage(msg("assistant", a)) }
        answered("One", "The first."); answered("Two", "The second.")
        val here = Thread.currentThread(); val late = java.util.Collections.synchronizedList(mutableListOf<String>()); val seen = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        Transcript.onTurns = { rows -> if (Thread.currentThread() === here) for (m in rows) {
            seen += m.key; val part = if (m.role == "tool") "step" else if (m.tool_calls != null) "callLabels" else null
            if (part != null && !m.isRead(part)) late += "${m.key}${if (m.talaria_cut != null) " (saved)" else ""}"
        } }
        try {
            val h = open("Builds", "The second."); until { seen.size == s.messages.size }; settle()
            assertEquals("the newest rows and the older ones", emptyList<String>(), late.distinct())
            compose.onNodeWithTag("composer").performTextInput("Three"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
            val run = local.latestRun(); run.delta("The third."); run.finish(output = "The third."); until { h.graph.runs.trackers.value.isEmpty() }; settle()
            assertEquals("and those a task ended with", emptyList<String>(), late.distinct())
        } finally { Transcript.onTurns = null }
    }

    /** CHAT-3: a step's label is read from its arguments once (they can hold a whole file). */
    @Test fun aStepsLabelIsReadOncePerRow() {
        val rows = with(local) { listOf(toolCallMsg("c1", "write_file", "{\"path\": \"/srv/a.kt\", \"content\": \"x\"}")) }.map { app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.MessageDto.serializer(), it) }
        fun label() = (Transcript.turns(rows).single().log.single() as app.talaria.run.LogItem.Tool).label
        assertEquals("/srv/a.kt", label())
        org.junit.Assert.assertSame(label(), label())
    }
}

package app.talaria.ui

import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId

/** #223: a message added to a running task is a message of its own, says whether the agent has read it, and stands where it read it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1600dp-night-xhdpi", application = TestApp::class)
class AddedMessageTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var s: FakeHermes.Session
    private val graph = mutableStateOf<app.talaria.AppGraph?>(null)
    /** Everything the screen reader was told, in order. */
    private val spoken = mutableListOf<String>()
    @Before fun hours() { Settings.System.putString(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, Settings.System.TIME_12_24, "24") }
    @After fun tearDown() { local.close() }

    private val MAY = "The agent may still get this with your next message."
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun quiet() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun texts(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }.map { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text } }
    private fun bubbles() = texts("userBubble")
    private fun top(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot.y }.also { assertEquals("'$text' once", 1, it.size) }.single()
    private fun topsOf(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot.y }.sorted()
    private fun listen() { compose.onAllNodes(hasTestTag("announcer")).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()?.takeIf { it.isNotBlank() && it != spoken.lastOrNull() }?.let { spoken += it } }
    private fun wait(ms: Long = 15_000, cond: () -> Boolean) = until(ms) { listen(); cond() }

    private fun open() { until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; quiet() }
    private fun start(q: String = "Check the disks", rows: Boolean = true): FakeHermes.Run {
        s = local.newSession("Web server"); if (rows) with(local) { s.addMessage(msg("user", "Is it up?", JsonObject(mapOf("display_kind" to JsonPrimitive("internal_notification"))))); s.addMessage(msg("assistant", "Yes.")) }
        h = UiHarness("Homelab" to local); graph.value = h.graph
        compose.setContent { TalariaTheme { androidx.compose.runtime.key(graph.value) { TalariaRoot(graph.value!!) } } }
        open(); wait { read() }; return ask(q) // asked before that, the question would come with the chat's first rows: another case
    }
    private fun ask(q: String): FakeHermes.Run {
        val n = local.runs.size
        compose.onNodeWithTag("composer").performTextInput(q); compose.onNodeWithTag("send").performClick()
        until(15_000) { local.runs.size > n && h.graph.runs.trackers.value.any { it.state.value.runId == local.latestRun().id } }; quiet(); return local.latestRun()
    }
    private fun add(text: String) {
        val n = local.steers.size
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.steers.size == n + 1 }; wait { text in bubbles() }; quiet()
    }
    /** Hermes takes it, and its answer is lost. */
    private fun addUnsure(text: String) {
        local.dropSteerAfterAccept.set(1)
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until(15_000) { hasTag("maybeAdded") }; quiet()
    }
    private fun ended() { wait(20_000) { h.graph.runs.trackers.value.isEmpty() }; quiet() }
    /** Its question is only in the summarised part: the phone's own copy of the task stays on the screen, as before. */
    private fun endedAndKept() { wait(20_000) { h.graph.runs.trackers.value.all { it.state.value.synced } && hasTag("copyAnswer") && has("All fine.") }; quiet() }
    /** The app was closed and is opened again on the same phone. */
    private fun reopen(atOnce: Boolean = false) { restart(atOnce); until { "Is it up?" in bubbles() }; quiet() }
    /**
     * Another app on the same phone: nothing of the old one runs or writes any more. What the screen shows is saved a moment later, so that is waited
     * for ([atOnce]: not), and then until the new one has its tasks and has read the chat from the agent.
     */
    private fun restart(atOnce: Boolean = false) {
        if (!atOnce) wait { saved() }
        compose.runOnUiThread { h.graph.runs.trackers.value.forEach { it.cancel() }; h.graph.runScope.cancel(); h.scope.cancel(); graph.value = UiHarness(restartOf = h).also { h = it }.graph }
        open(); wait { h.graph.runs.restored.isCompleted && read() }
    }
    /** The open chat has been read from the agent. */
    private fun read() = h.graph.runs.shownBy(chatKey("agent-0", s.id)).filterIsInstance<app.talaria.chat.ChatModel>().singleOrNull()?.let { !it.refreshing && !it.loadingFirst } == true
    /** What the app knows of what was added, and its tasks, are in storage as they are. */
    private fun saved(): Boolean = kotlinx.coroutines.runBlocking {
        val key = chatKey("agent-0", s.id); val known = h.graph.added.of(key); val going = h.graph.runs.trackers.value.map { it.state.value }.filter { !it.synced }
        h.rawStore.added()[key].orEmpty() == known && going.all { u -> known.filter { it.task == u.localId }.toSet() == u.added.toSet() } &&
            h.rawStore.activeRuns().map { it.localId }.toSet() == going.map { it.localId }.toSet() && h.rawStore.drafts()[key]?.additions.orEmpty() == h.graph.drafts[key].additions
    }
    private fun steps(n: Int) = wait { h.graph.runs.trackers.value.single().state.value.toolCount == n }
    private fun looks() = local.requests.count { it.path.endsWith("/messages") && it.query["limit"] == "10" }
    /** Nothing of Hermes's marker, and nothing of ours from before, anywhere. */
    private fun clean() { assertFalse(has("OUT-OF-BAND")); assertFalse(has("You added")) }
    private fun clock() = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(LocalDateTime.now())

    // ---- read ----

    @Test fun itIsABubbleAtOnceAndTurnsNormalWhenTheAgentHasReadIt() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }
        val before = clock(); add("Also check /var")
        assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles())
        assertEquals(listOf("Not read yet"), texts("notRead")); clean()
        // The step is over: the model hasn't got the words yet, and nothing says it has.
        run.stepDone("c1"); quiet(); Quiet.pass(300); quiet(); assertTrue(has("Not read yet")); assertEquals("nothing was asked meanwhile", 0, looks())
        run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; quiet()
        assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); clean()
        val at = top("Also check /var"); val logs = topsOf("logHeader").takeLast(2)
        assertTrue("between what was done before it and after it: $logs, $at", logs[0] < at && at < logs[1])
        assertTrue(texts("sentAt").toString(), texts("sentAt").last() in listOf("Sent $before", "Sent ${clock()}"))
        wait { spoken.any { "read" in it } }
        run.stepDone("c2"); run.delta("Both are fine."); run.finish(output = "Both are fine."); ended()
        assertEquals("said once", listOf("Homelab has read your added message"), spoken.filter { "read" in it })
        for (round in listOf("in the history", "after a restart")) {
            assertEquals(round, listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); clean(); assertFalse(round, has("Not read yet"))
            val y = top("Also check /var"); val l = topsOf("logHeader").takeLast(2)
            assertTrue("$round: $l, $y", l[0] < y && y < l[1] && l[1] < top("Both are fine."))
            reopen()
        }
    }

    /** Added right before the model writes its answer: no step begins after it, so it is known at the end. */
    @Test fun readInTheAnswerItselfIsKnownAtTheEnd() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1")
        run.delta("Both are fine."); wait { has("Both are fine.") }; assertTrue(has("Not read yet"))
        run.finish(output = "Both are fine."); ended()
        assertFalse(has("Not read yet")); assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); clean()
        assertTrue(topsOf("logHeader").last() < top("Also check /var")); assertTrue(top("Also check /var") < top("Both are fine."))
        assertFalse(hasTag("undeliveredChip"))
    }

    /** Hermes joins what waited into one row: here each is its own message, in order, with its own time. */
    @Test fun severalAreEachTheirOwn() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); add("And /home,\nplease")
        run.stepDone("c1"); assertEquals(2, texts("notRead").size)
        run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; wait { spoken.any { "read" in it } }; add("Then stop"); assertEquals(1, texts("notRead").size)
        run.stepDone("c2"); run.step("c3", "du -sh /home"); wait { !has("Not read yet") }; wait { spoken.count { "read" in it } == 2 }
        assertEquals("each once", listOf("Homelab has read your added messages", "Homelab has read your added message"), spoken.filter { "read" in it })
        val all = listOf("Is it up?", "Check the disks", "Also check /var", "And /home,\nplease", "Then stop")
        assertEquals(all, bubbles())
        run.stepDone("c3"); run.finish(output = "All fine."); ended()
        repeat(2) { assertEquals(all, bubbles()); clean(); assertEquals(5, texts("sentAt").size); assertFalse(has("Not read yet")); reopen() }
    }

    /** The same words twice are two messages. */
    @Test fun theSameWordsTwiceAreTwo() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Hurry")
        compose.onNodeWithTag("composer").performTextInput("Hurry"); compose.onNodeWithTag("send").performClick(); wait { bubbles().count { it == "Hurry" } == 2 }
        run.stepDone("c1"); run.step("c2", "uptime"); wait { !has("Not read yet") }; run.stepDone("c2"); run.finish(output = "Done."); ended()
        repeat(2) { assertEquals(listOf("Is it up?", "Check the disks", "Hurry", "Hurry"), bubbles()); reopen() }
    }

    // ---- added while the agent wrote its last words ----

    /** Then the words run as a second turn of the same task: the first answer, the message, the second answer; nothing lost, nothing twice. */
    @Test fun addedDuringTheAnswerBothAnswersStand() {
        val run = start(); run.step("c1", "df -h"); run.stepDone("c1"); run.delta("The disks are fine."); wait { has("The disks are fine.") }
        add("Which one is the fullest?"); assertTrue(has("Not read yet"))
        run.answeredAndGoesOn("The disks are fine."); run.delta("The blue one, at 71%."); wait { has("The blue one, at 71%.") }
        run.finish(output = "The blue one, at 71%.")
        fun inOrder(round: String) {
            val y = listOf("Check the disks", "The disks are fine.", "Which one is the fullest?", "The blue one, at 71%.").map(::top); assertEquals("$round: $y", y.sorted(), y)
            assertEquals(round, listOf("Is it up?", "Check the disks", "Which one is the fullest?"), bubbles()); assertFalse(round, has("Not read yet")); assertFalse(hasTag("undeliveredChip"))
        }
        ended(); inOrder("in the history"); reopen(); inOrder("after a restart")
    }

    /** The same, while it is still shown live: the history can't be read yet. */
    @Test fun addedDuringTheAnswerIsSettledWhileStillLive() {
        val run = start(); run.delta("The disks are fine."); wait { has("The disks are fine.") }; add("Which one is the fullest?")
        run.answeredAndGoesOn("The disks are fine."); run.step("c9", "df -h", say = "Let me see."); wait { !has("Not read yet") }; quiet()
        val y = listOf("The disks are fine.", "Which one is the fullest?").map(::top); assertTrue("$y", y[0] < y[1] && y[1] < topsOf("logHeader").last())
        assertFalse("the two answers aren't run together", texts("answer").any { "fine." in it && "Let me see" in it })
        run.stepDone("c9"); run.delta("The blue one."); run.finish(output = "The blue one."); ended()
        assertEquals(listOf("Is it up?", "Check the disks", "Which one is the fullest?"), bubbles()); top("The disks are fine."); top("The blue one.")
    }

    // ---- never read ----

    @Test fun aTaskThatEndedWithoutItOffersToSendIt() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        run.waiting.clear(); run.stepDone("c1"); run.finish(output = "Fine."); ended(); until(15_000) { hasTag("undeliveredChip") }; quiet()
        assertTrue(has("Didn't reach the agent in time. Send now?")); assertFalse(has("Not read yet"))
        assertEquals("the words stand once: on the card", listOf("Is it up?", "Check the disks"), bubbles()); top("Also check /var")
        reopen(); until { hasTag("undeliveredChip") }; assertEquals(listOf("Is it up?", "Check the disks"), bubbles())
    }

    @Test fun whatHermesHandsBackIsSaidOnce() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        run.waiting.clear(); run.pendingSteer = "Also check /var"; run.finish(output = "Fine."); ended(); until { hasTag("undeliveredChip") }; quiet()
        assertEquals(listOf("Is it up?", "Check the disks"), bubbles()); top("Also check /var")
        assertEquals("the words once", "Also check /var", kotlinx.coroutines.runBlocking { h.rawStore.undelivered(chatKey("agent-0", run.sessionId)) })
    }

    @Test fun stoppedBeforeItWasReadOffersToSendIt() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        run.finish("cancelled", output = "", usage = null, transcript = emptyList()); ended(); until(15_000) { hasTag("undeliveredChip") }; quiet()
        assertEquals(listOf("Is it up?", "Check the disks"), bubbles())
    }

    /** Stopped just after Hermes put it in the chat: the model never answered it, and gets it with the next message. Nothing to send again. */
    @Test fun inTheChatButNeverAnsweredSaysSo() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        run.stepDone("c1"); run.pickUp(); run.finish("cancelled", output = "", usage = null, transcript = run.failedTurn()); ended()
        repeat(2) {
            assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); assertEquals(listOf("The agent may still get this with your next message."), texts("notRead"))
            assertFalse(hasTag("undeliveredChip")); reopen()
        }
        val next = ask("Go on"); next.delta("Everything is fine."); next.finish(output = "Everything is fine."); ended()
        assertFalse("answered now", hasTag("notRead")); assertEquals(listOf("Is it up?", "Check the disks", "Also check /var", "Go on"), bubbles())
    }

    /** The task failed before it was read: Hermes may give it to the next one by itself, so it is never offered to be sent again. */
    @Test fun aFailedTaskMayStillHandItOn() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1")
        run.finish("failed", output = "", usage = null, error = "HTTP 401: Unauthorized", transcript = run.failedTurn()); ended(); until(15_000) { has("The agent may still get this with your next message.") }; quiet()
        assertFalse(hasTag("undeliveredChip")); assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles())
        reopen(atOnce = true); wait { texts("notRead") == listOf("The agent may still get this with your next message.") }; assertFalse(hasTag("undeliveredChip")); assertEquals(1, bubbles().count { it == "Also check /var" }) // whatever of its end was saved by then
        val next = ask("Go on"); assertEquals("still where it was sent", listOf("Is it up?", "Check the disks", "Also check /var", "Go on"), bubbles()); wait { texts("notRead") == listOf("Not read yet") } // once the new task has taken it over, which is written first
        next.step("d1", "df -h"); next.stepDone("d1"); next.step("d2", "du -sh /var"); wait { !hasTag("notRead") }; quiet()
        assertEquals("once, where it was read", listOf("Is it up?", "Check the disks", "Go on", "Also check /var"), bubbles())
        next.stepDone("d2"); next.finish(output = "Both fine."); ended()
        repeat(2) { assertEquals(listOf("Is it up?", "Check the disks", "Go on", "Also check /var"), bubbles()); assertFalse(hasTag("notRead")); assertFalse(hasTag("undeliveredChip")); reopen() }
    }

    /** DEC-4: what was added cuts the task's steps in two; the card counts the ones on both sides of it. */
    @Test fun aFailedTaskCountsItsStepsAcrossIt() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1")
        run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; run.stepDone("c2"); steps(2)
        run.finish("failed", output = "", usage = null, error = "HTTP 503: Service unavailable.", transcript = emptyList()); ended()
        assertTrue(has("2 steps were finished before this.")); assertEquals("each part's own steps, once", 2, topsOf("logHeader").size)
        assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles())
    }

    // ---- in the chat, but not as it was sent: never offered a second time ----

    /** The answer to the first was lost, and the owner added the same again: Hermes has both, in one row. */
    @Test fun theSameWordsAfterALostAnswerAreNeverOffered() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; addUnsure("Also check /var"); add("Also check /var"); run.stepDone("c1")
        run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; run.stepDone("c2"); run.finish(output = "All fine."); ended(); Quiet.pass(1_000); quiet()
        repeat(2) {
            assertFalse(hasTag("undeliveredChip")); assertEquals(listOf("Is it up?", "Check the disks", "Also check /var", "Also check /var"), bubbles())
            assertFalse("both are there", hasTag("maybeAdded")); reopen()
        }
        assertEquals(2, local.steers.size)
    }

    /** Two during the last answer, the first unsure: Hermes's row has no mark, so it proves the one that was accepted, and not the other. */
    @Test fun twoInTheLastAnswerOneUnsure() {
        val run = start(); run.delta("All fine."); wait { has("All fine.") }; addUnsure("Which one?"); add("And why?")
        run.answeredAndGoesOn("All fine."); run.delta("The blue one."); run.finish(output = "The blue one."); ended(); Quiet.pass(1_000); quiet()
        repeat(2) { assertFalse(hasTag("undeliveredChip")); assertFalse(hasTag("notRead")); assertTrue(hasTag("maybeAdded")); assertEquals(listOf("Is it up?", "Check the disks", "Which one?", "And why?"), bubbles()); reopen() }
    }

    @Test fun anotherDeviceAddedDuringTheSameAnswer() {
        val run = start(); run.delta("All fine."); wait { has("All fine.") }; add("Which one?"); run.waiting += "From the desk"
        run.answeredAndGoesOn("All fine."); run.delta("The blue one."); run.finish(output = "The blue one."); ended(); Quiet.pass(1_000); quiet()
        repeat(2) { assertFalse(hasTag("undeliveredChip")); assertFalse(hasTag("notRead")); assertEquals(listOf("Is it up?", "Check the disks", "Which one?", "From the desk"), bubbles()); reopen() }
    }

    /** Copied out of the notice and sent as a message: that is the owner's next question, not proof that the first arrived. */
    @Test fun theSameWordsAsAMessageAreNoProof() {
        local.questionsMarked = false
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; addUnsure("Also check /var"); run.waiting.clear(); run.stepDone("c1"); run.finish(output = "All fine."); ended()
        val next = ask("Also check /var"); next.delta("Fine too."); next.finish(output = "Fine too."); ended(); Quiet.pass(500); quiet()
        repeat(2) { assertTrue("still not known", hasTag("maybeAdded")); assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); reopen() }
        assertEquals("a question of its own", emptyList<Any>(), h.graph.added.of(chatKey("agent-0", run.sessionId)))
    }

    /** Hermes handed back other words that have these in them. */
    @Test fun aShortMessageIsNotLostInWhatIsHandedBack() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("ok")
        run.waiting.clear(); run.pendingSteer = "look at the logs"; run.finish(output = "Fine."); ended(); until { hasTag("undeliveredChip") }
        assertEquals("look at the logs\n\nok", kotlinx.coroutines.runBlocking { h.rawStore.undelivered(chatKey("agent-0", run.sessionId)) })
    }

    // ---- a first task that failed ----

    /** Hermes has nothing of the chat: the words still show, under their question while that is there, and by themselves after a restart. */
    @Test fun aFailedFirstTaskKeepsIt() {
        local.persistRunUserMessage = { false }
        val run = start(rows = false); run.toolStart("c1", "terminal", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        run.finish("failed", output = "", usage = null, error = "HTTP 401: Unauthorized", transcript = emptyList()); wait(20_000) { has("The agent may still get this with your next message.") }; quiet()
        assertTrue(top("Check the disks") < top("Also check /var"))
        restart(); wait { "Also check /var" in bubbles() }
        assertEquals(listOf("The agent may still get this with your next message."), texts("notRead"))
    }
    /** Its question isn't in the chat, and older ones are: it stands under its own. */
    @Test fun itStandsUnderItsOwnQuestion() {
        local.persistRunUserMessage = { false }
        val run = start(); run.toolStart("c1", "terminal", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        run.finish("failed", output = "", usage = null, error = "HTTP 401: Unauthorized", transcript = emptyList()); wait(20_000) { has("The agent may still get this with your next message.") }; quiet()
        assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles())
    }

    /** Behind the app lock nothing is asked; once, when it is unlocked. */
    @Test fun itDoesNotLookBehindTheLock() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1")
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; quiet()
        run.step("c2", "du -sh /var"); run.stepDone("c2"); run.step("c3", "date"); steps(3); Quiet.pass(2_500); quiet(); assertEquals(0, looks())
        compose.runOnUiThread { h.graph.lock.unlocked() }; wait { looks() == 1 }; wait { bubbles().isNotEmpty() && !has("Not read yet") }; assertEquals(1, looks())
        run.stepDone("c3"); run.finish(output = "Done."); ended()
    }

    private fun lock() { compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; quiet() }
    private fun unlock() { compose.runOnUiThread { h.graph.lock.unlocked(); h.graph.returns.value += 1 }; wait { hasTag("composer") }; quiet() }

    /** Left by a failed task and never handed on (Hermes was restarted between them): once the next task is over it surely didn't arrive. */
    private fun leftThenEnds(locked: Boolean) {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1")
        run.finish("failed", output = "", usage = null, error = "HTTP 401: Unauthorized", transcript = run.failedTurn()); ended(); until(15_000) { has(MAY) }; quiet()
        val next = ask("Go on"); next.waiting.clear(); if (locked) lock()
        next.finish(output = "Everything is fine."); ended(); if (locked) unlock(); wait { hasTag("undeliveredChip") }; quiet()
        assertFalse(has(MAY)); assertFalse("Also check /var" in bubbles())
    }
    @Test fun leftAndTheNextTaskEndsInFront() = leftThenEnds(false)
    @Test fun leftAndTheNextTaskEndsBehindTheLock() = leftThenEnds(true)

    /** Its question isn't in the chat, so its card stays. The message is there once, and says what is true, also when it ended behind the lock. */
    private fun keptCard(locked: Boolean) {
        local.persistRunUserMessage = { false }
        val run = start(); run.toolStart("c1", "terminal", "df -h"); wait { has("Running df -h") }; add("Also check /var"); if (locked) lock()
        run.finish("failed", output = "", usage = null, error = "HTTP 401: Unauthorized", transcript = emptyList()); wait(20_000) { h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; if (locked) { Thread.sleep(1_500); unlock() }
        wait { has(MAY) }; quiet(); assertEquals(listOf(MAY), texts("notRead")); assertEquals(1, bubbles().count { it == "Also check /var" })
        local.persistRunUserMessage = { true }; val next = ask("Go on"); Quiet.pass(500); quiet(); assertEquals(1, bubbles().count { it == "Also check /var" })
        next.step("d1", "df -h"); next.stepDone("d1"); next.step("d2", "du"); wait { texts("notRead").isEmpty() }; next.stepDone("d2"); next.finish(output = "Fine."); wait { has("Fine.") }; Quiet.pass(2_000); quiet()
        assertEquals(1, bubbles().count { it == "Also check /var" }); assertEquals(emptyList<String>(), texts("notRead"))
    }
    @Test fun aCardThatStaysHasItOnce() = keptCard(false)
    @Test fun aCardThatStaysHasItOnceAfterTheLock() = keptCard(true)

    /** Shortened while it works: the question is only in the summary, the message and what follows it stay. Then it fails, and the app comes back. */
    @Test fun aShortenedChatAndACardHaveItOnce() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1"); run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; run.stepDone("c2"); steps(2)
        local.compact(s, 3); run.finish("failed", output = "", usage = null, error = "HTTP 503: Service unavailable.", transcript = emptyList()); until(20_000) { hasTag("errorCard") && has("Continue from here") }; Quiet.pass(1_500); quiet()
        assertEquals(1, bubbles().count { it == "Also check /var" })
        // Read again, the chat's rows from the task stand beside its card.
        fun reads() = local.requests.count { it.path.endsWith("/messages") }
        val before = reads()
        compose.runOnUiThread { h.graph.returns.value += 1 }; wait { reads() > before }; Quiet.pass(1_500); quiet(); wait { hasTag("errorCard") }
        assertEquals(1, bubbles().count { it == "Also check /var" })
    }

    /** The agent's clock is five minutes off: read all the same, in a step and in the last answer. */
    private fun atClock(ms: Long) {
        local.clockAheadMs = ms; val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1"); run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; run.stepDone("c2")
        run.delta("The disks are fine."); wait { has("The disks are fine.") }; add("Which one is the fullest?")
        run.answeredAndGoesOn("The disks are fine."); run.delta("The blue one."); run.finish(output = "The blue one."); ended(); Quiet.pass(1_500); quiet()
        assertFalse(hasTag("undeliveredChip")); assertFalse(hasTag("maybeAdded")); assertEquals(listOf("Is it up?", "Check the disks", "Also check /var", "Which one is the fullest?"), bubbles())
    }
    @Test fun theAgentsClockBehind() = atClock(-300_000)
    @Test fun theAgentsClockAhead() = atClock(300_000)

    /** In the last answer, the same words as the task's own question: it can't be told, so it is never offered. */
    @Test fun theQuestionsOwnWordsInTheLastAnswer() {
        val run = start("Go on"); run.delta("The disks are fine."); wait { has("The disks are fine.") }; compose.onNodeWithTag("composer").performTextInput("Go on"); compose.onNodeWithTag("send").performClick(); until { local.steers.size == 1 }; quiet()
        run.answeredAndGoesOn("The disks are fine."); run.delta("The blue one."); run.finish(output = "The blue one."); ended(); Quiet.pass(1_500); quiet()
        assertFalse(hasTag("undeliveredChip")); reopen(); Quiet.pass(1_500); quiet(); assertFalse(hasTag("undeliveredChip"))
    }

    // ---- the app away, other phones, a shortened chat ----

    @Test fun aRestartInTheMiddleKeepsIt() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        reopen(); until(15_000) { "Also check /var" in bubbles() }; assertEquals(listOf("Not read yet"), texts("notRead"))
        run.stepDone("c1"); run.step("c2", "du -sh /var"); wait { !has("Not read yet") }
        // Read while the app was closed: known when it is opened again.
        add("And /home"); wait { saved() }; compose.runOnUiThread { h.graph.runs.trackers.value.forEach { it.cancel() } }
        run.stepDone("c2"); run.step("c3", "du -sh /home"); reopen(); wait { "And /home" in bubbles() && !has("Not read yet") }
        run.stepDone("c3"); run.finish(output = "All fine."); ended()
        assertEquals(listOf("Is it up?", "Check the disks", "Also check /var", "And /home"), bubbles()); clean()
    }

    /** Closed the moment the agent has it, whatever the phone had written down by then: the words are there once, and never go a second time. */
    @Test fun closedAtOnceItIsThereOnceAndNeverSentAgain() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }
        fun shown() = compose.onAllNodes(hasText("Also check /var", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size
        compose.onNodeWithTag("composer").performTextInput("Also check /var"); compose.onNodeWithTag("send").performClick(); until { local.steers.size == 1 }
        restart(atOnce = true); wait { shown() == 1 }; quiet(); assertEquals(1, shown())
        run.stepDone("c1"); run.step("c2", "du -sh /var"); run.stepDone("c2"); run.finish(output = "Both are fine."); ended(); wait { !hasTag("maybeAdded") && !hasTag("notRead") }; quiet()
        assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); assertFalse(hasTag("undeliveredChip")); assertEquals(listOf("Also check /var"), local.steers.toList())
    }

    /** Written on another phone: only the row is there, with its own time and Hermes's marker, which isn't shown. */
    @Test fun anOldChatFromElsewhereShowsItAsAMessage() {
        val at = LocalDateTime.of(2020, 12, 22, 14, 5).atZone(ZoneId.systemDefault()).toEpochSecond()
        fun JsonObject.sent(t: Long) = JsonObject(this + ("timestamp" to JsonPrimitive(t)))
        s = local.newSession("Web server"); with(local) { listOf(msg("user", "Is it up?").sent(at), toolCallMsg("c1", "terminal", "{\"command\":\"uptime\"}").sent(at + 60), toolResultMsg("c1", "terminal", "ok").sent(at + 60), steerRow("And the disks?").sent(at + 120), msg("assistant", "Yes, and they are fine.").sent(at + 180)).forEach { s.addMessage(it) } }
        h = UiHarness("Homelab" to local); graph.value = h.graph
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; open(); until { has("Yes, and they are fine.") }; quiet()
        assertEquals(listOf("Is it up?", "And the disks?"), bubbles()); clean(); assertFalse(hasTag("notRead"))
        assertEquals(listOf("Sent 22 Dec 2020, 14:05", "Sent 22 Dec 2020, 14:07"), texts("sentAt"))
    }

    /** Hermes shortened the chat after it was read: the row is only in the whole view. The bubble is never unread again, and never there twice. */
    @Test fun aShortenedChatDoesntMakeItUnread() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); run.stepDone("c1"); run.step("c2", "du -sh /var"); wait { !has("Not read yet") }
        local.compact(s, 1); run.stepDone("c2"); run.finish(output = "All fine."); endedAndKept()
        // After the restart it is only in the summarised part.
        for (n in listOf(1, 0)) { wait { bubbles().count { it == "Also check /var" } == n }; assertFalse(has("Not read yet")); assertFalse(hasTag("undeliveredChip")); restart(); until { has("All fine.") }; quiet() }
    }

    /** Shortened before anybody could look: it is found in the whole view, so it isn't offered to be sent a second time. */
    @Test fun readAndSummarisedBeforeALookIsRead() {
        val run = start(); run.delta("One moment."); wait { has("One moment.") }; add("Also check /var")
        with(local) { s.addMessage(steerRow("Also check /var")); s.addMessage(msg("assistant", "Will do.")) }; run.waiting.clear(); local.compact(s, 0)
        run.delta(" All fine."); run.finish(output = "One moment. All fine."); endedAndKept(); Quiet.pass(1_500); quiet()
        assertFalse(hasTag("undeliveredChip")); assertFalse(has("Not read yet"))
    }

    /** The answer to "added" was lost: it stays unsure, as before, and isn't said to be unread. */
    @Test fun unsureStaysUnsure() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; local.dropSteerAfterAccept.set(1)
        compose.onNodeWithTag("composer").performTextInput("Also check /var"); compose.onNodeWithTag("send").performClick(); until(15_000) { hasTag("maybeAdded") }; quiet()
        assertTrue(has("This may have been added to the task. Check its answer.")); assertFalse(has("Not read yet")); assertEquals(1, local.steers.size)
    }

    /** Until the chat has it: then it was added, and it stands once, as the message it is. */
    @Test fun unsureUntilItIsInTheChat() {
        val run = start(); run.step("c1", "df -h"); wait { has("Running df -h") }; local.dropSteerAfterAccept.set(1)
        compose.onNodeWithTag("composer").performTextInput("Also check /var"); compose.onNodeWithTag("send").performClick(); until(15_000) { hasTag("maybeAdded") }
        run.stepDone("c1"); run.finish(output = "Both are fine."); ended(); wait { !hasTag("maybeAdded") }; quiet()
        // The first time it closes before all of that is saved: the new app finds it out again.
        repeat(2) { assertEquals(listOf("Is it up?", "Check the disks", "Also check /var"), bubbles()); assertFalse(hasTag("maybeAdded")); assertFalse(hasTag("undeliveredChip")); clean(); reopen(atOnce = it == 0); wait { !hasTag("maybeAdded") }; quiet() }
        assertEquals(1, local.steers.size)
    }

    /** What becomes of it is asked for only when a step begins, two seconds apart, and not at all once it is read. */
    @Test fun itLooksOnlyWhenAStepBegins() {
        val run = start(); run.step("c0", "true"); run.stepDone("c0"); run.step("c1", "df -h"); wait { has("Running df -h") }; assertEquals("nothing was added", 0, looks())
        val held = "Also check /var"; add(held); Quiet.pass(2_500); quiet(); assertEquals("no timer", 0, looks())
        run.toolDone("c1", "terminal"); run.waiting.clear() // the model doesn't get it for a while
        val from = System.nanoTime(); for (n in 2..9) { run.toolStart("q$n", "terminal", "ls $n"); run.toolDone("q$n", "terminal"); steps(n + 1); Thread.sleep(100) }
        val secs = (System.nanoTime() - from) / 1_000_000_000.0; assertTrue("${looks()} looks in $secs s", looks() in 1..(secs / 2).toInt() + 1)
        with(local) { s.addMessage(steerRow(held)); s.addMessage(toolCallMsg("c2", "terminal", "{}")) }; run.toolStart("c2", "terminal", "uptime"); wait { !has("Not read yet") }
        val n = looks(); Thread.sleep(2_200); run.toolStart("c3", "terminal", "date"); steps(12); Quiet.pass(500); quiet(); assertEquals(n, looks())
        run.finish(output = "Done."); ended()
    }

    // ---- added before the chat could be read, and shortened by the agent since ----

    private fun late(row: JsonObject, ms: Long) = JsonObject(row + ("timestamp" to JsonPrimitive((System.currentTimeMillis() + ms) / 1000.0)))
    private fun model() = h.graph.runs.shownBy(chatKey("agent-0", s.id)).filterIsInstance<app.talaria.chat.ChatModel>().single()
    /** The chat can be read again, but not further back than its newest page. */
    private fun reads() { local.olderFail = true; local.messagesFail = false; val from = local.requests.count { it.path.endsWith("/messages") }; compose.runOnUiThread { model().refreshLatest() }; wait { local.requests.count { it.path.endsWith("/messages") } > from && read() }; quiet(); quiet() }
    /** It can be found in the chat, by scrolling up as a finger does (a chat that opens at a new reply takes itself back there until then), with nothing more loaded. */
    private fun found(text: String): Boolean {
        for (n in 0..40) { if (text in bubbles()) return true; compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 200) }; quiet() }
        return false
    }
    private fun unread(): FakeHermes.Run {
        s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "Is it up?")); s.addMessage(msg("assistant", "Yes.")) }; local.messagesFail = true
        h = UiHarness("Local" to local); graph.value = h.graph; compose.setContent { TalariaTheme { androidx.compose.runtime.key(graph.value) { TalariaRoot(graph.value!!) } } }
        open(); val run = ask("Check the disks"); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var"); return run
    }
    private fun failsUnread(run: FakeHermes.Run) { run.stepDone("c1"); run.finish("failed", output = "", usage = null, error = "HTTP 401: Unauthorized", transcript = run.failedTurn()); wait(20_000) { h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; quiet() }

    /** The task still runs, and its question is only in the summary by the time the chat can be read. */
    @Test fun addedBeforeTheChatWasReadAndShortenedWhileItRuns() {
        val run = unread(); run.stepDone("c1"); local.compact(s, 1); reads(); assertEquals("unread", 1, bubbles().count { it == "Also check /var" })
        run.step("c2", "du -sh /var"); wait { !has("Not read yet") }; quiet(); assertEquals("read", 1, bubbles().count { it == "Also check /var" })
        run.stepDone("c2"); local.compact(s, 1); run.finish(output = "All fine."); endedAndKept(); Quiet.pass(1_000); quiet(); assertEquals("over", 1, bubbles().count { it == "Also check /var" })
    }
    /**
     * The chat can be read again and the task's card has become part of it; then come rows from elsewhere, the agent shortens the chat to those, and the
     * app is opened: the message still waits for the next task, so it has to be there.
     */
    private fun shortenedAfterItsTask(run: FakeHermes.Run, rows: List<JsonObject>, last: String) {
        failsUnread(run); local.messagesFail = false; compose.runOnUiThread { model().refreshLatest() }; restart(); wait { h.graph.runs.trackers.value.isEmpty() }; quiet(); assertEquals(1, bubbles().count { it == "Also check /var" })
        wait { saved() }; local.messagesFail = true; restart(); with(local) { rows.forEach { s.addMessage(it) } }; local.compact(s, rows.size); reads()
        assertTrue(has(last)); assertTrue("it can still be found", found("Also check /var"))
    }
    /** A long answer is all that is left, and what the phone had saved of the chat has none of its rows. */
    @Test fun addedToASavedChatThatIsShortenedThen() {
        val first = start(); first.finish(output = "Fine."); ended(); wait { saved() }; local.messagesFail = true; restart()
        val run = ask("Check them again"); run.step("c1", "df -h"); wait { has("Running df -h") }; add("Also check /var")
        shortenedAfterItsTask(run, with(local) { listOf(late(msg("user", "From the desk"), 60_000), late(msg("assistant", (1..60).joinToString("\n\n") { "Paragraph $it of a long answer." }), 70_000)) }, "Paragraph 60")
    }
    /** More rows are left than one page has. */
    @Test fun addedBeforeTheChatWasReadAndAWholePageCameSince() =
        shortenedAfterItsTask(unread(), (0 until 20).flatMap { with(local) { listOf(late(msg("user", "From the desk $it"), 60_000L + it * 1000), late(msg("assistant", "Answer $it."), 60_500L + it * 1000)) } }, "Answer 19.")
}

package app.talaria.ui

import app.talaria.run.send
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeDown
import androidx.core.app.ActivityOptionsCompat
import app.talaria.api.Prompt
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.swipeUp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** 1.1: full step output, safer approvals, protected typing, saved-messages notice, voice typing, reading comfort. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class QuickWinsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String, ms: Long = 8000) = try { compose.waitUntil(ms) { has(text) } } catch (e: Throwable) {
        System.err.println("SCREEN while waiting for '$text': " + compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 40).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() })
        throw e
    }
    private fun waitTag(tag: String, ms: Long = 8000) = compose.waitUntil(ms) { hasTag(tag) }
    private fun waitGone(tag: String, ms: Long = 8000) = compose.waitUntil(ms) { !hasTag(tag) }
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/screenshots/$name.png")
    private fun settle(ms: Long) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }

    private lateinit var h: UiHarness
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun type(t: String) = compose.onNodeWithTag("composer").performTextInput(t)
    private fun back() = compose.onNodeWithContentDescription("Back to chats").performClick()
    private fun box(t: String) = compose.onNodeWithTag("composer").assertTextEquals(t)

    private fun startRun(): FakeHermes.Run {
        local.newSession("Web server")
        show()
        openChat()
        type("Restart nginx please")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        waitTag("liveLine")
        return local.runs.values.single()
    }

    // ---- 1. full step output ----

    private fun chatWithOutput(output: String) = with(local) {
        newSession("Web server").also { s ->
            s.addMessage(msg("user", "Show the log"))
            s.addMessage(toolCallMsg("c1", "terminal", """{"command":"journalctl"}"""))
            s.addMessage(toolResultMsg("c1", "terminal", output))
            s.addMessage(msg("assistant", "Here it is."))
        }
    }

    private fun openStep() {
        openChat()
        waitTag("logHeader")
        compose.onNodeWithTag("logHeader").performClick()
        settle(500)
        compose.onNodeWithText("journalctl").performClick()
        settle(500)
    }

    @Test fun aLongStepOpensInFullAndIsLaidOutLazily() {
        chatWithOutput((1..7000).joinToString("\n") { "log line number $it" }) // about 150,000 characters
        show(); openStep()
        assertTrue(has("log line number 1") && !has("log line number 100\n"))
        shot("14-step-preview")
        compose.onNodeWithTag("showAll").performClick()
        waitTag("stepOutput")
        settle(800)
        assertTrue(!has("log line number 7000") && !hasTag("shortened"))
        shot("15-step-output")
        compose.onNodeWithTag("copyOutput").performClick()
        val clip = h.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip.startsWith("log line number 1\n") && clip.endsWith("log line number 7000"))
        compose.onNodeWithTag("stepOutput").performScrollToIndex(70)
        compose.waitUntil(5000) { compose.onAllNodes(hasText("log line number 1\n", substring = true)).fetchSemanticsNodes().size <= 1 }
    }

    @Test fun anEnormousOutputSaysItIsShortened() {
        chatWithOutput("q".repeat(250_000))
        show(); openStep()
        compose.onNodeWithTag("showAll").performClick()
        waitTag("shortened")
        waitFor("the first 200,000 of 250,000 characters")
    }

    @Test fun onlyThePhonesCopySaysTheRestIsOnTheAgent() {
        val s = chatWithOutput("w".repeat(9_000))
        show(); openChat(); waitFor("Here it is."); back(); waitFor("Web server")
        local.messagesFail = true
        openStep()
        compose.onNodeWithTag("showAll").performClick()
        waitFor("only the start is saved on this phone (2,000 of 9,000 characters)")
        assertTrue(s.messages.isNotEmpty())
    }

    @Test fun aShortenedRowOutsideTheRefreshedPageIsLoadedInFull() {
        val s = chatWithOutput("w".repeat(9_000))
        with(local) { repeat(3) { s.addMessage(msg("user", "early $it")); s.addMessage(msg("assistant", "reply $it")) } }
        show(); openChat(); waitFor("reply 2"); back(); waitFor("Web server")
        // While away: enough new rows that the next page overlaps what's saved but no longer reaches the long step.
        with(local) { repeat(11) { s.addMessage(msg("user", "later $it")); s.addMessage(msg("assistant", "later reply $it")) } }
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        until { m.history.any { it.text == "later reply 10" } }
        assertTrue(m.history.none { it.talaria_cut != null } && m.hasOlder)
        m.loadOlder()
        until { m.history.any { it.role == "tool" } }
        assertEquals(9_000, m.history.single { it.role == "tool" }.text.length)
        assertEquals(s.messages.size, m.history.size) // nothing skipped
    }

    @Test fun aShortStepHasNoShowAll() {
        chatWithOutput("ok")
        show(); openStep()
        assertTrue(!hasTag("showAll"))
        waitFor("Copy")
    }

    // ---- 3. safer approvals ----

    /** #192: the way to "Always", past the moment its buttons wait. */
    private fun wider() { compose.onNodeWithTag("stopAsking").performClick(); waitTag("widerSays"); settle(700) }

    @Test fun theCardAlwaysNamesTheAgent() {
        startRun().approval("a", "sudo reboot", "This restarts the machine.")
        waitTag("approvalCard")
        waitFor("Local wants to run this")
        waitFor("This restarts the machine.")
    }

    @Test fun alwaysAllowNeedsASecondDeliberateTap() {
        val run = startRun()
        run.approval("a", "sudo reboot", "This restarts the machine.")
        waitTag("approvalCard"); settle(700) // no prompt can be answered in its first moment
        wider(); compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("choice-always").performClick(); compose.waitForIdle()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("confirmAlways").assertIsNotEnabled() // a double tap can't confirm
        compose.onNodeWithTag("confirmAlways").performClick()
        compose.mainClock.advanceTimeBy(100)
        compose.mainClock.autoAdvance = true
        assertTrue(local.answers.isEmpty())
        settle(700)
        shot("16-approval-always")
        compose.onNodeWithTag("confirmAlways").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals(Triple(run.id, "a", "always"), local.answers.single())
    }

    @Test fun onceAndDenyStayOneTapEvenWhileConfirming() {
        val run = startRun()
        run.approval("a", "ls", "List files.")
        waitTag("approvalCard"); settle(700)
        wider(); compose.onNodeWithTag("choice-always").performClick()
        waitTag("alwaysConfirm")
        compose.onNodeWithTag("choice-deny").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("deny", local.answers.single().third)
    }

    @Test fun aConfirmationDiesWithItsPrompt() {
        val run = startRun()
        run.approval("a", "ls", "First.")
        run.approval("b", "rm -rf /", "Second.")
        waitFor("First."); settle(700)
        wider(); compose.onNodeWithTag("choice-always").performClick()
        waitTag("alwaysConfirm")
        run.settle("a") // answered elsewhere: the next prompt takes its place
        waitFor("Second.")
        waitGone("alwaysConfirm")
        settle(1000)
        assertTrue(local.answers.isEmpty())
    }

    @Test fun aConfirmationDiesWhenTheSameIdComesFromALaterExecution() {
        val run = startRun()
        run.approval("a", "ls", "First.")
        waitFor("First."); settle(700)
        wider(); compose.onNodeWithTag("choice-always").performClick()
        waitTag("alwaysConfirm")
        run.generation = 2
        run.approval("a", "rm -rf /", "Second.")
        waitFor("Second.")
        waitGone("alwaysConfirm")
        assertTrue(local.answers.isEmpty())
    }

    @Test fun aConfirmationDiesWhenThePromptExpires() {
        val run = startRun()
        run.approval("a", "ls", "First.", timeoutS = 4)
        waitTag("approvalCard"); settle(700)
        wider(); compose.onNodeWithTag("choice-always").performClick(); waitTag("alwaysConfirm")
        settle(5000)
        waitGone("alwaysConfirm")
        assertTrue(local.answers.isEmpty())
    }

    @Test fun aChoiceForASettledPromptIsNeverPosted() {
        val run = startRun()
        run.approval("a", "ls", "First.")
        waitTag("approvalCard")
        val t = h.graph.runs.trackers.value.single()
        val p = t.state.value.prompts.single()
        run.settle("a")
        until { t.state.value.prompts.isEmpty() }
        val r = kotlinx.coroutines.runBlocking { t.approve(p, "always") }
        assertEquals(app.talaria.run.RunTracker.Result.Gone, r)
        assertTrue(local.requests.none { it.path.endsWith("/approval") })
    }

    // ---- 4a. drafts ----

    @Test fun aDraftSurvivesLeavingTheChatAndTheAppBeingKilled() {
        val s = local.newSession("Web server"); local.newSession("Other chat")
        show()
        openChat(); type("half a thought"); back()
        openChat("Other chat"); box(""); type("another"); back()
        openChat(); box("half a thought")
        val key = "agent-0/${s.id}"
        until { kotlinx.coroutines.runBlocking { h.graph.store.drafts()[key]?.text == "half a thought" } }
        val reopened = UiHarness("Local" to local, restartOf = h)
        until { reopened.graph.drafts[key].text == "half a thought" }
    }

    @Test fun aNewChatDraftComesBackOnTheRightAgentAndClearsOnSend() {
        show(UiHarness("Local" to local, "Cloud" to cloud))
        compose.onNodeWithTag("newChat").performClick()
        waitFor("Local is ready")
        type("for the cloud")
        compose.onNodeWithTag("picker").performClick()
        waitTag("agent-agent-1"); settle(600) // the sheet has stopped sliding: a tap on a moving row can miss it
        compose.onNodeWithTag("agent-agent-1").performClick()
        waitFor("Cloud is ready")
        box("for the cloud")
        compose.onNodeWithText("Done").performClick()
        settle(600)
        back()
        compose.onNodeWithTag("newChat").performClick()
        waitFor("Cloud is ready") // not silently moved to the agent used last
        box("for the cloud")
        compose.onNodeWithTag("send").performClick()
        until { cloud.runs.isNotEmpty() }
        assertEquals("for the cloud", cloud.runs.values.single().input)
        box("")
        assertTrue(local.runs.isEmpty())
        until { h.graph.drafts[Drafts.newChat("agent-1")].isEmpty }
    }

    @Test fun deletingTheChatDropsItsDraft() {
        val s = local.newSession("Web server")
        show()
        openChat(); type("secret plan")
        val agent = h.graph.agents.value.single()
        kotlinx.coroutines.runBlocking { assertTrue(ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(agent, app.talaria.api.SessionDto(s.id))) }
        until { kotlinx.coroutines.runBlocking { h.graph.store.drafts().isEmpty() } }
        assertTrue(h.graph.drafts["agent-0/${s.id}"].isEmpty)
    }

    @Test fun aLockedAppDoesNotShowTheDraft() {
        local.newSession("Web server")
        show()
        openChat(); type("secret plan")
        h.graph.locked.value = true
        waitFor("Talaria is locked")
        assertTrue(!has("secret plan"))
        h.graph.locked.value = false
        waitFor("secret plan")
    }

    @Test fun anAskOtherPrefillDoesNotSwallowAnEarlierDraft() {
        local.newSession("Web server").also { s -> with(local) { s.addMessage(msg("user", "Original question")); s.addMessage(msg("assistant", "Original answer")) } }
        show(UiHarness("Local" to local, "Cloud" to cloud))
        until { true }
        h.graph.drafts.setText(Drafts.newChat("agent-1"), "older cloud draft")
        openChat(); waitFor("Original answer")
        compose.onNodeWithTag("picker").performClick()
        waitFor("Ask Cloud instead")
        compose.onNodeWithText("Ask Cloud instead").performClick()
        waitFor("Put it in the box"); compose.onNodeWithText("Put it in the box").performClick()
        waitFor("Cloud is ready")
        box("Original question")
        compose.onNodeWithTag("send").performClick()
        until { cloud.runs.isNotEmpty() }
        assertEquals("Original question", cloud.runs.values.single().input)
        assertEquals("older cloud draft", h.graph.drafts[Drafts.newChat("agent-1")].text)
    }

    // ---- 4b. answers never become messages ----

    private fun answering(run: FakeHermes.Run, id: String = "q", question: String = "Which port?") {
        run.clarify(id, question, listOf("22", "443"))
        waitFor(question)
        // DEC-10: an empty box is the answer by itself; over words typed for the task, only once the card is tapped (its first moment over).
        until { hasTag("questionCard") }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle()
        if (hasTag("ownWords")) compose.onNodeWithTag("ownWords").performClick()
        waitFor("Or type your own answer…")
    }

    private fun nothingSent() = assertTrue(local.steers.isEmpty() && local.answers.isEmpty() && local.runs.size == 1)

    @Test fun aQuestionClosingWhileTypingKeepsBothTextsAndSendsNothing() {
        val run = startRun()
        type("my ordinary draft")
        answering(run)
        box("")
        type("delete everything on port 22")
        run.settle("q")
        waitTag("closedAnswer")
        box("my ordinary draft")
        shot("17-closed-answer")
        nothingSent()
        compose.onNodeWithTag("useAnswer").performClick()
        waitGone("closedAnswer")
        box("my ordinary draft\n\ndelete everything on port 22")
        settle(1000)
        nothingSent()
    }

    @Test fun discardDropsOnlyTheAnswer() {
        val run = startRun()
        type("my ordinary draft")
        answering(run); type("old answer"); run.settle("q")
        waitTag("closedAnswer")
        compose.onNodeWithTag("discardAnswer").performClick()
        waitGone("closedAnswer")
        box("my ordinary draft")
        nothingSent()
    }

    @Test fun aSecondQuestionDoesNotGetTheFirstOnesAnswer() {
        val run = startRun()
        answering(run, "q1", "First?"); type("answer one")
        run.settle("q1")
        waitTag("closedAnswer")
        answering(run, "q2", "Second?")
        box("")
        type("answer two")
        settle(1000)
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals(Triple(run.id, "q2", "answer two"), local.answers.single())
        waitTag("closedAnswer"); waitFor("answer one")
        assertTrue(local.steers.isEmpty())
    }

    @Test fun sendPressedAsTheQuestionClosesSendsNothing() {
        val run = startRun()
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(run.sessionId))
        run.clarify("q", "Which port?", listOf("22"))
        val t = h.graph.runs.trackers.value.single()
        until { t.state.value.prompts.isNotEmpty() }
        val p: Prompt = t.state.value.prompts.single()
        m.draft = "ordinary"
        m.ownWords.answerInOwnWords(p)
        m.ownWords.setAnswer(p, "typed")
        run.settle("q")
        until { t.state.value.prompts.isEmpty() }
        m.ownWords.sendAnswer(p) // the tap was already on its way
        m.ownWords.setAnswer(p, "typed!") // and so was a keystroke
        settle(500)
        nothingSent()
        assertEquals("ordinary", m.draft)
        assertEquals(listOf("typed!"), m.ownWords.closedAnswers(emptyList()).map { it.text })
    }

    @Test fun sendIsHeldForAMomentAfterTheBoxChangesBack() {
        val run = startRun()
        type("my ordinary draft")
        answering(run); type("x")
        compose.mainClock.autoAdvance = false
        run.settle("q")
        val end = System.currentTimeMillis() + 8000
        while (h.graph.runs.trackers.value.single().state.value.prompts.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(20)
        repeat(20) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithTag("send").performClick()
        repeat(5) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        settle(1000)
        nothingSent()
        box("my ordinary draft")
    }

    @Test fun anAnswerThatArrivesTooLateIsKept() {
        val run = startRun()
        answering(run); type("too late")
        local.alreadyResolved.set(true)
        compose.onNodeWithTag("send").performClick()
        waitTag("closedAnswer")
        waitFor("too late")
        assertTrue(local.steers.isEmpty() && local.runs.size == 1)
    }

    @Test fun aSecondAnswerWaitsForTheFirstOnesReply() {
        val run = startRun()
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(run.sessionId))
        run.clarify("q", "Which port?", listOf("22"))
        val t = h.graph.runs.trackers.value.single()
        until { t.state.value.prompts.isNotEmpty() }
        val p = t.state.value.prompts.single()
        m.ownWords.answerInOwnWords(p)
        local.respondDelayMs = 1500
        m.ownWords.setAnswer(p, "first"); m.ownWords.sendAnswer(p)
        m.ownWords.setAnswer(p, "second"); m.ownWords.sendAnswer(p)
        assertEquals(listOf("first" to true, "second" to false), h.graph.drafts["agent-0/${run.sessionId}"].answers.map { it.text to it.sending })
        until { local.answers.isNotEmpty() && m.ownWords.closedAnswers(emptyList()).isNotEmpty() && t.state.value.prompts.isEmpty() }
        until { h.graph.drafts["agent-0/${run.sessionId}"].answers.map { it.text to it.sending } == listOf("second" to false) }
        assertEquals(listOf("first"), local.answers.map { it.third })
        nothingElseSent()
    }

    private fun nothingElseSent() = assertTrue(local.steers.isEmpty() && local.runs.size == 1)

    @Test fun aBuiltInCommandTypedAsAnAnswerIsAnAnswer() {
        val run = startRun()
        answering(run); type("/stop")
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("/stop", local.answers.single().third)
        assertTrue(local.requests.none { it.path.endsWith("/stop") })
    }

    @Test fun anUnsentAnswerSurvivesLeavingTheChat() {
        val run = startRun()
        answering(run); type("half an answer")
        back()
        waitFor("Web server")
        waitFor("Has a question") // #193: its row says it, so the bar doesn't
        run.settle("q")
        compose.waitUntil(8000) { !has("Has a question") }
        openChat()
        waitTag("closedAnswer"); waitFor("half an answer")
        box("")
        nothingSent()
    }

    @Test fun anOpenQuestionGetsItsHalfTypedAnswerBack() {
        val run = startRun()
        answering(run); type("half an answer")
        back()
        openChat()
        waitTag("questionCard")
        assertTrue(!hasTag("closedAnswer"))
        waitFor("half an answer"); compose.mainClock.advanceTimeBy(900); compose.waitForIdle() // Send came with it: it waits a moment
        compose.onNodeWithTag("send").performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("half an answer", local.answers.single().third)
        assertTrue(run.pending.isEmpty())
    }

    // ---- 5. saved messages ----

    @Test fun aFailedRefreshSaysTheMessagesAreSavedOnes() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "hello there")) } }
        show(); openChat(); waitFor("hello there")
        settle(500)
        assertTrue(!hasTag("savedPill"))
        back(); waitFor("Web server")
        local.messagesFail = true
        openChat(); waitFor("hello there")
        waitTag("savedPill")
        shot("18-saved-messages")
        compose.onNodeWithTag("savedRetry").performClick()
        waitTag("savedRetry")
        local.messagesFail = false
        compose.onNodeWithTag("savedRetry").performClick()
        waitGone("savedPill")
    }

    @Test fun noSavedNoticeDuringANormalReconnect() {
        val run = startRun()
        run.toolStart("c1", "terminal", "sleep 100")
        waitFor("Running sleep 100")
        local.reachable = false
        local.dropAllConnections()
        waitTag("connPill", 15000)
        assertTrue(!hasTag("savedPill"))
        local.reachable = true
    }

    // ---- 6. voice typing ----

    private fun showWithRecogniser(registry: ActivityResultRegistry) {
        h = UiHarness("Local" to local)
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TalariaTheme { TalariaRoot(h.graph) } } }
    }

    @Test fun spokenWordsGoInTheBoxAndAreNotSent() {
        local.newSession("Web server")
        var asked: Intent? = null
        showWithRecogniser(object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked = input as? Intent
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("check the disks", "check the discs")))
            }
        })
        openChat()
        compose.onNodeWithContentDescription("Voice input").performClick()
        waitFor("check the disks")
        box("check the disks")
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, asked!!.action)
        settle(500)
        assertTrue(local.runs.isEmpty())
    }

    @Test fun aPhoneWithoutARecogniserSaysSo() {
        local.newSession("Web server")
        showWithRecogniser(object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { throw ActivityNotFoundException() }
        })
        openChat()
        compose.onNodeWithContentDescription("Voice input").performClick()
        waitFor("No voice typing app.")
    }

    @Test fun cancelledVoiceTypingChangesNothing() {
        local.newSession("Web server")
        showWithRecogniser(object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { dispatchResult(requestCode, Activity.RESULT_CANCELED, null) }
        })
        openChat()
        compose.onNodeWithContentDescription("Voice input").performClick()
        settle(500)
        box("")
    }

    // ---- 11. reading comfort ----

    private fun longChat() = with(local) {
        newSession("Web server").also { s -> repeat(12) { i -> s.addMessage(msg("user", "Question $i")); s.addMessage(msg("assistant", "Answer $i. " + "More words to fill the screen. ".repeat(20))) } }
    }

    private fun scrollUp() {
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 200) }
        waitTag("jumpLatest")
    }

    @Test fun jumpToLatestAppearsOnlyWhenScrolledUp() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        settle(300)
        assertTrue(!hasTag("jumpLatest"))
        scrollUp()
        shot("19-jump-to-latest")
        compose.onNodeWithTag("jumpLatest").performClick()
        waitGone("jumpLatest")
        waitFor("Answer 11.")
    }

    @Test fun aTaskStartedElsewhereDoesNotMoveTheReader() {
        val s = longChat(); show(); openChat(); waitFor("Answer 11.")
        scrollUp()
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "from elsewhere", app.talaria.run.ModelChoice(null, null, null))
        until { local.runs.isNotEmpty() }
        local.latestRun().delta("A long reply arriving. ".repeat(40))
        settle(1500)
        assertTrue(hasTag("jumpLatest") && !has("from elsewhere"))
    }

    @Test fun atTheBottomNewWorkStaysInView() {
        val s = longChat(); show(); openChat(); waitFor("Answer 11.")
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "from elsewhere", app.talaria.run.ModelChoice(null, null, null))
        waitFor("from elsewhere")
        assertTrue(!hasTag("jumpLatest"))
    }

    /** #55: at the bottom, a long reply grows below your question instead of the screen following its end (§5.3). */
    @Test fun aLongReplyStaysAtItsStart() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        // in small pieces, as replies come: it outgrows the list by a few pixels at a time
        val parts = List(8) { i -> listOf("Part $i of the reply. ") + List(12) { "More words about the setup, piece $it. " } + "\n\n" }.flatten() + "The very end."
        parts.forEach { run.delta(it); settle(40) }
        waitFor("The very end."); settle(800)
        val question = compose.onNode(hasText("Explain the whole setup") and hasTestTag("userBubble"), useUnmergedTree = true)
        question.assertIsDisplayed()
        val listTop = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot.top
        val top = question.fetchSemanticsNode().boundsInRoot.top
        assertTrue("near the top: ${top - listTop}", top - listTop < 80f)
        compose.onNodeWithText("The very end.", substring = true).assertIsNotDisplayed()
        waitTag("jumpLatest")
        // and it stays there once the reply is finished
        run.finish(output = parts.joinToString("")); until { h.graph.runs.trackers.value.all { it.state.value.synced } }; settle(1500)
        // the finished reply takes the live one's place without moving what you read
        val after = compose.onNode(hasText("Explain the whole setup") and hasTestTag("userBubble"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("moved by ${after - top}", kotlin.math.abs(after - top) <= 4f)
        compose.onNodeWithText("The very end.", substring = true).assertIsNotDisplayed()
    }

    /** Once you've gone to its end ("Jump to latest"), the rest of that reply is followed as before. */
    @Test fun afterJumpingToTheEndTheReplyIsFollowed() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        repeat(8) { i -> run.delta("Part $i of the reply. " + "More words about the setup. ".repeat(25) + "\n\n"); settle(300) }
        waitTag("jumpLatest"); compose.onNodeWithTag("jumpLatest").performClick(); waitGone("jumpLatest"); settle(500)
        repeat(3) { i -> run.delta("Later part $i. " + "Still more about it. ".repeat(25) + "\n\n"); settle(300) }
        run.delta("The very end."); waitFor("The very end."); settle(800)
        compose.onNodeWithText("The very end.", substring = true).assertIsDisplayed()
    }

    /** A reply already taller than the screen when you come to it is followed as before: its start is already out of view. */
    @Test fun aReplyAlreadyLongerThanTheScreenIsFollowed() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        repeat(8) { i -> run.delta("Part $i of the reply. " + "More words about the setup. ".repeat(25) + "\n\n"); settle(300) }
        // #83: left only once the reply is on screen. Under load the words can still be on their way; reopened, it would be drawn
        // short first and held at its start as it grew (§5.3: harmless, but not this case).
        waitFor("Part 7 of the reply")
        // reopened with the reply drawn in full
        back(); waitFor("Web server"); openChat(); waitFor("Part 7 of the reply"); settle(800)
        repeat(3) { i -> run.delta("Later part $i. " + "Still more about it. ".repeat(25) + "\n\n"); settle(300) }
        run.delta("The very end."); waitFor("The very end."); settle(800)
        compose.onNodeWithText("The very end.", substring = true).assertIsDisplayed()
    }

    /** Scrolled down to its end by hand, the rest of the reply is followed too. */
    @Test fun scrollingDownToTheEndFollowsTheReply() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        repeat(8) { i -> run.delta("Part $i of the reply. " + "More words about the setup. ".repeat(25) + "\n\n"); settle(300) }
        waitTag("jumpLatest")
        repeat(6) { compose.onNodeWithTag("conversation").performTouchInput { swipeUp(durationMillis = 200) }; settle(300) }
        waitGone("jumpLatest"); settle(500)
        repeat(3) { i -> run.delta("Later part $i. " + "Still more about it. ".repeat(25) + "\n\n"); settle(300) }
        run.delta("The very end."); waitFor("The very end."); settle(800)
        compose.onNodeWithText("The very end.", substring = true).assertIsDisplayed()
    }

    /** Scrolling up past a long reply that is still coming leaves you where you scrolled to. */
    @Test fun scrollingUpPastALongReplyStaysPut() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        repeat(8) { i -> run.delta("Part $i of the reply. " + "More words about the setup. ".repeat(25) + "\n\n"); settle(300) }
        waitTag("jumpLatest")
        repeat(4) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 200) }; settle(300) }
        until { has("Answer 1.") }; settle(800)
        val at = compose.onNodeWithText("Answer 1.", substring = true).fetchSemanticsNode().boundsInRoot.top
        run.delta("A little more."); settle(800)
        val after = compose.onNodeWithText("Answer 1.", substring = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("moved by ${after - at}", kotlin.math.abs(after - at) <= 4f)
    }

    /** A short reply is followed as before: nothing to keep in view, the end shows. */
    @Test fun aShortReplyIsFollowedToItsEnd() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Quick one"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        local.runs.values.single().delta("Done, all fine."); waitFor("Done, all fine."); settle(800)
        compose.onNodeWithText("Done, all fine.", substring = true).assertIsDisplayed()
        assertTrue(!hasTag("jumpLatest"))
    }

    @Test fun theOwnersSendJumpsDown() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        scrollUp()
        type("new question")
        compose.onNodeWithTag("send").performClick()
        waitFor("new question")
        waitGone("jumpLatest")
    }

    @Test fun codeBlocksSayTheirLanguageAndRepliesCanBeShared() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Run this:\n\n```bash\nls -la\npwd\nid\n```")) } }
        show(); openChat()
        waitFor("bash")
        compose.onNodeWithTag("answerMore").performClick(); settle(800)
        compose.waitUntil(3000) { compose.onAllNodes(hasContentDescription("Share answer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Share answer").performClick()
        val chooser = Shadows.shadowOf(h.context).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION") val sent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("Run this:\n\n```bash\nls -la\npwd\nid\n```", sent.getStringExtra(Intent.EXTRA_TEXT))
    }

    // ---- bugs ----

    @Test fun aFailedPageOfChatsShowsARetryRow() {
        repeat(45) { local.newSession("Chat $it").lastActive = 1_000.0 + it }
        local.morePagesFail = true
        show()
        waitFor("Chat 44")
        compose.onNodeWithTag("chatList").performScrollToIndex(28)
        waitTag("moreFailed")
        val tries = local.requests.count { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 }
        settle(1000)
        assertEquals(tries, local.requests.count { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 }) // no hammering
        local.morePagesFail = false
        compose.onNodeWithTag("moreFailed").performClick()
        waitGone("moreFailed")
        compose.waitUntil(5000) { runCatching { compose.onNodeWithTag("chatList").performScrollToIndex(45) }.isSuccess }
        waitFor("Chat 0")
    }

    @Test fun aReopenedChatShowsOnlyWhatTheChatRecordSays() {
        val s = with(local) { newSession("Web server").also { s ->
            s.model = "vendor/model-x"; s.inputTokens = 30_000; s.outputTokens = 11_000
            s.addMessage(msg("user", "one")); s.addMessage(msg("assistant", "first reply")); s.addMessage(msg("user", "two")); s.addMessage(msg("assistant", "second reply"))
        } }
        show(); openChat(); waitFor("second reply")
        assertTrue(compose.onAllNodes(hasText("41k tokens", substring = true)).fetchSemanticsNodes().isEmpty()) // READ-6: at the end of More
        val more = compose.onAllNodes(hasTestTag("answerMore")); assertEquals(2, more.fetchSemanticsNodes().size)
        fun opened(i: Int) { more[i].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); waitTag("share") }
        val newest = more.fetchSemanticsNodes().let { l -> l.indices.maxBy { l[it].positionInRoot.y } }
        opened(newest); waitFor("Chat: model-x · 41k tokens in all"); compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); waitGone("share")
        opened(1 - newest); assertTrue(compose.onAllNodes(hasTestTag("chatTotals")).fetchSemanticsNodes().isEmpty()) // not invented for older replies
        assertTrue(s.messages.size == 4)
    }
}

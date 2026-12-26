package app.talaria.ui

import kotlinx.coroutines.launch
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextEquals
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.run.RunError
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.chat.errorWords
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.talaria.ui.theme.T

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.Density

/** #13: the question card as Hermes 0.23 sends it. Texts are Hermes's own (checked on v0.23.4 and v0.23.5). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class QuestionCardTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ask(question: String, choices: List<String>, multi: Boolean = false, scale: Float = 1f, draft: String = ""): FakeHermes.Run {
        local.newSession("Web server")
        val h = UiHarness("AtomGPU Agent" to local)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }; if (draft.isNotEmpty()) compose.onNodeWithTag("composer").performTextInput(draft)
        return local.runs.values.single().also { it.clarify("q1", question + FakeHermes.SKIP_HINT, choices, multi); until { hasTag(if (local.version == "0.22.5") "questionCard" else "skipQuestion") }; /* that comes a little later, and moves the choices */ steady("questionCard"); compose.mainClock.advanceTimeBy(700) } // no prompt can be answered in its first moment
    }
    private fun skip() { until { hasTag("skipQuestion") }; compose.waitForIdle(); compose.mainClock.advanceTimeBy(700) /* it comes late, and no finger counts on a card that has just moved */; compose.onNodeWithTag("skipQuestion").performClick() }
    private fun answer() = local.answers.single().third
    /** Once the answered card is gone: the steps' line moves then, and a tap just before would miss it. */
    private fun openLog() { until { !hasTag("questionCard") }; steady("logHeader"); compose.onNodeWithTag("logHeader").performClick() }

    @Test fun theAddedTextIsTidiedButTheExactChoiceGoesBack() {
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        assertTrue(has("Which colour?") && has("red") && hasTag("recommended"))
        assertTrue(!has("Reply") && !has("(Recommended)"))
        compose.onRoot().captureRoboImage("../docs/screenshots/35-question-tidy.png")
        compose.onNodeWithText("red", substring = true).performClick()
        until { local.answers.isNotEmpty() }
        assertEquals("red (Recommended)", answer())
        openLog(); until { has("You answered: red") }
        assertTrue(!has("(Recommended)"))
    }

    /** Answered on its notice, and the chat opened while that is still on its way: the card says so, and one answer goes. */
    @Test fun anAnswerFromTheNoticeStillOnItsWayShowsInTheChatOpenedMeanwhile() {
        val s = local.newSession("Web server"); val h = UiHarness("AtomGPU Agent" to local); until { h.graph.agents.value.isNotEmpty() }
        val t = h.graph.runs.prepare(h.graph.agents.value[0], s.id, "go", app.talaria.run.ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
        until { t.state.value.runId != null }; local.runs.values.single().clarify("q1", "Which colour?", listOf("red", "blue"), false); until { t.state.value.prompts.size == 1 }
        val hold = java.util.concurrent.CountDownLatch(1); local.respondHeld.set(hold)
        fun posts() = local.requests.count { it.method == "POST" && it.path.endsWith("/clarify") }
        var came: app.talaria.notify.Answered? = null
        val a = app.talaria.notify.answerable(t.state.value.prompts.single(), t.address, t.state.value.runId, "about", "Web server")!!
        h.scope.launch { came = app.talaria.notify.answer(h.graph, "agent-0", a, "blue", typed = false) }; until { posts() == 1 }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("questionCard") && has("Sending…") }; steady("questionCard"); compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithText("red").performClick(); compose.waitForIdle(); assertEquals("the other choice sends nothing", 1, posts())
        hold.countDown(); until { local.answers.isNotEmpty() && !hasTag("questionCard") && came != null }
        assertEquals(app.talaria.notify.Answered.Sent, came); assertEquals("blue", answer()); assertEquals(1, posts())
    }

    @Test fun theOtherChoiceGoesBackAsItIs() {
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        compose.onNodeWithText("blue").performClick(); until { local.answers.isNotEmpty() }
        assertEquals("blue", answer())
    }

    @Test fun severalPicksGoBackExactlyToo() {
        ask("Which ones?", listOf("a, the first (Recommended)", "b", "c"), multi = true)
        compose.onNodeWithText("a, the first", substring = true).performClick(); compose.onNodeWithText("c").performClick()
        compose.onNodeWithTag("submitAnswer").performClick(); until { local.answers.isNotEmpty() }
        assertEquals("""["a, the first (Recommended)","c"]""", answer())
        openLog(); until { has("You answered: a, the first, c") }
    }

    @Test fun skipIsAnEmptyAnswerAndSaysSo() {
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        skip(); until { local.answers.isNotEmpty() }
        assertEquals("", answer())
        openLog(); until { has("You skipped the question") }
        assertEquals(1, local.runs.size)
    }

    @Test fun anOpenQuestionCanBeSkippedToo() {
        ask("What should it be called?", emptyList())
        skip(); until { local.answers.isNotEmpty() }
        assertEquals("", answer())
    }

    @Test fun aChoiceCalledSkipIsJustAChoice() {
        ask("Next step?", listOf("go (Recommended)", "skip"))
        compose.onNodeWithText("skip").performClick(); until { local.answers.isNotEmpty() }
        assertEquals("skip", answer())
    }

    @Test fun noSkipWhereAnEmptyAnswerMeansSomethingElseOrIsUnknown() {
        local.version = "0.22.5"
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        until { local.requests.count { it.path == "/health" } >= 2 }; Thread.sleep(300); compose.waitForIdle()
        assertTrue(!hasTag("skipQuestion") && !has("Reply"))
    }

    /** What the app learned at start may be of another version by now. */
    @Test fun itAsksTheAgentAgainWhenTheQuestionComesUp() {
        local.newSession("Web server"); val h = UiHarness("AtomGPU Agent" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { h.graph.health.status.value["agent-0"]?.version == "0.23.4" }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && hasTag("liveLine") }
        local.version = "0.22.5"; val n = local.requests.count { it.path == "/health" }
        local.runs.values.single().clarify("q1", "Which?" + FakeHermes.SKIP_HINT, listOf("a", "b"))
        until { hasTag("questionCard") && local.requests.count { it.path == "/health" } > n }; Thread.sleep(300); compose.waitForIdle()
        assertTrue(!hasTag("skipQuestion"))
    }

    /** Skip, a choice and own words share one guard, also when the chat is left and opened again. */
    @Test fun anOwnWordsAnswerCantFollowASkipThatsStillOnItsWay() {
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        until { has("Or type your own answer…") }
        compose.onNodeWithTag("composer").performTextInput("green")
        local.respondDelayMs = 900
        skip(); until { local.requests.any { it.path.endsWith("/clarify") } }
        Thread.sleep(50); compose.onNodeWithTag("send").performClick()
        until { has("Still sending your last answer") || local.requests.count { it.path.endsWith("/clarify") } > 1 }
        Thread.sleep(1200); compose.waitForIdle()
        assertEquals(1, local.requests.count { it.path.endsWith("/clarify") }); assertEquals("", answer())
        assertTrue(local.runs.size == 1 && local.steers.isEmpty())
    }

    /** 1.9.3: a question that comes while Find is open (Find hides the box): own words closes Find, and the box that comes back has the focus. */
    @Test fun ownWordsWithFindOpenBringsTheBoxBack() {
        local.newSession("Web server")
        val h = UiHarness("AtomGPU Agent" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Find in chat") }
        compose.onNodeWithText("Find in chat").performClick(); until { hasTag("findText") && !hasTag("composer") }
        local.runs.values.single().clarify("q1", "Which colour?" + FakeHermes.SKIP_HINT, listOf("red", "blue")); until { hasTag("questionCard") }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle()
        compose.onNodeWithTag("ownWords").performClick()
        until { hasTag("composer") && !hasTag("findText") }
        compose.onNodeWithTag("composer").assertIsFocused()
    }

    @Test fun aSkipThatDoesntArriveLeavesTheQuestion() {
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        local.failResponds.set(1)
        skip(); until { has("Couldn't reach AtomGPU Agent") }
        assertTrue(hasTag("questionCard") && local.answers.isEmpty()); compose.mainClock.advanceTimeBy(700) // #191: the line about it moved the buttons
        compose.onNodeWithTag("skipQuestion").performClick(); until { local.answers.isNotEmpty() }
        assertEquals(1, local.answers.size)
    }

    @Test fun oneTapIsOneAnswer() {
        ask("Which colour?", listOf("red (Recommended)", "blue"))
        local.respondDelayMs = 600
        skip()
        compose.onNodeWithTag("skipQuestion").assertIsNotEnabled()
        compose.onNodeWithText("blue").performClick()
        until { local.answers.isNotEmpty() }; Thread.sleep(800)
        assertEquals(listOf(""), local.answers.map { it.third })
    }

    /** 1.2.1's lesson: on the screen, not just in the tree. */
    private fun squeeze(scale: Float, width: Int) {
        // DEC-10: with words for the task in the box, so that the card has both of its lines.
        ask("Which machine should I start with?", listOf("The database server in the rack, because it has waited longest (Recommended)", "Neither"), scale = scale, draft = "later")
        until { hasTag("skipQuestion") }; compose.mainClock.advanceTimeBy(600)
        for (t in listOf("recommended", "ownWords", "skipQuestion")) {
            if (scale == 2f) { compose.onNodeWithTag(t, useUnmergedTree = true).performScrollTo(); compose.waitForIdle() } // the cards scroll when the text is that large
            val b = compose.onNodeWithTag(t, useUnmergedTree = true).getBoundsInRoot(); val r = compose.onRoot().getBoundsInRoot()
            assertTrue("$t $b in $r", b.left.value >= 0 && b.right.value <= width + 0.5f && b.top.value >= 0 && b.bottom <= r.bottom && (b.right - b.left).value > 30 && (b.bottom - b.top).value > 10)
            if (t != "recommended") assertTrue("$t $b", (b.bottom - b.top).value >= 47.5f && (b.right - b.left).value >= 48)
        }
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrow() = squeeze(1f, 320)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrowLargerText() = squeeze(1.3f, 320)
    @Test @Config(qualifiers = "w320dp-h844dp-night-xhdpi") fun narrowHugeText() = squeeze(2f, 320)
}

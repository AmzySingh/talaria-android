package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.talaria.data.BoardPin
import app.talaria.data.SecretCipher
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.helpers.HelperWatch
import app.talaria.ui.chat.QueuedSheet
import app.talaria.ui.chat.tokensText
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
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

/** Steps whose model counts them from 0 again, a helper's report and older steps, and the sheets over a chat. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class StepsAndSheetsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    override fun has(text: String) = nodes(hasText(text, substring = true)).isNotEmpty()
    private fun tag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(m: SemanticsMatcher, at: Int = 0) { compose.onAllNodes(m)[at].performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun press(t: String, at: Int = 0) { until { nodes(hasTestTag(t)).size > at }; press(hasTestTag(t), at) }
    private fun words(t: String, at: Int = 0): String = compose.onAllNodes(hasTestTag(t))[at].fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }
    private fun back() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; idle() }
    private fun closeSteps() { back(); until { !tag("stepsSheet") }; idle() }

    private fun ran(id: String, command: String) = with(local) { listOf(toolCallMsg(id, "terminal", """{"command": ${JsonPrimitive(command)}}"""), toolResultMsg(id, "terminal", """{"output": "fine", "exit_code": 0, "error": null}""")) }
    private fun chat(rows: List<JsonObject>) = local.newSession("Servers").also { s -> with(local) { rows.forEach { s.addMessage(it) } } }
    private fun open(wrapCipher: (SecretCipher) -> SecretCipher = { it }) {
        h = UiHarness("Homelab" to local, wrapCipher = wrapCipher, http = http); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Servers") }; idle(); compose.onNodeWithText("Servers").performClick(); until { tag("composer") }; idle()
    }
    private fun helpersOf(vararg goals: String): FakeHelpers = FakeHelpers(local, chat(listOf(local.msg("user", "Check all three servers"))), goals.toList(), at = 600.0)
    private fun openHelper() { open(); press("helpersBar"); press("helperRow"); until { tag("helperSteps") }; idle() }
    private fun inHelper(what: SemanticsMatcher) = what and hasAnyAncestor(hasTestTag("helperSteps"))

    @Test fun aHelpersStepsWithOneNameAreEachThere() {
        val f = helpersOf("Check the disks")
        for ((command, output) in listOf("df -h" to "nearly full", "uptime" to "3 days")) with(local) {
            f.row(f.one, toolCallMsg("call_0", "terminal", """{"command": "$command"}""")); f.row(f.one, toolResultMsg("call_0", "terminal", """{"output": "$output", "exit_code": 0, "error": null}"""))
        }
        openHelper(); until { has("df -h") }; idle(); assertTrue(has("uptime"))
        press(inHelper(hasContentDescription("Ran df -h", substring = true)))
        assertTrue(has("nearly full")); assertFalse("the other stays closed", has("3 days"))
    }

    /** Both answers begin with a `call_0`, and the second has two. */
    @Test fun aStepOpensInItsOwnAnswerOnly() {
        chat(listOf(local.msg("user", "And the disks?")) + ran("call_0", "df -h") + local.msg("assistant", "Fine.") +
            local.msg("user", "And the load?") + ran("call_0", "uptime") + ran("call_0", "free -m") + local.msg("assistant", "Low."))
        open(); until { nodes(hasTestTag("steps")).size == 2 }
        val one = if (words("steps") == "1 step") 0 else 1
        fun inSteps(m: SemanticsMatcher) = m and hasAnyAncestor(hasTestTag("stepsSheet"))
        press("steps", one); assertTrue("its own steps", nodes(inSteps(hasContentDescription("Ran df -h", substring = true))).isNotEmpty())
        press(inSteps(hasContentDescription("Ran df -h", substring = true))); assertTrue(tag("stepCommand")); closeSteps()
        press("steps", 1 - one); assertFalse("nothing was opened here", tag("stepCommand"))
        press(inSteps(hasContentDescription("Ran uptime", substring = true))); assertEquals("only that one", "uptime", nodes(hasTestTag("stepCommand")).single().config[SemanticsProperties.Text].joinToString("") { it.text }); closeSteps()
        press("steps", one); assertTrue("still open", tag("stepCommand"))
    }

    /** A task's own name goes as it ends, and that of the oldest answer once its question is loaded: what is open in them stays. */
    @Test fun anOpenStepStaysOpenWhenItsAnswerGetsAnotherName() {
        chat(listOf(local.msg("user", "Hello"), local.msg("assistant", "Hi there."))); open(); until { has("Hi there.") }
        compose.onNodeWithTag("composer").performTextInput("Check"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && tag("liveLine") }
        val run = local.latestRun(); run.toolStart("a", "terminal", "df -h"); run.toolDone("a", "terminal", preview = "fine"); until { has("1 step") }
        press("logHeader"); until { nodes(hasContentDescription("Ran df -h", substring = true)).isNotEmpty() }; press(hasContentDescription("Ran df -h", substring = true)); assertTrue(tag("stepCommand"))
        run.finish(output = "All fine.", transcript = ran("a", "df -h") + local.msg("assistant", "All fine.")); until(20_000) { has("All fine.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue(tag("stepCommand"))
    }
    @Test fun norDoesItCloseWhenOlderStepsCome() {
        chat(listOf(local.msg("user", "The long question")) + (1..70).flatMap { ran("s$it", "look at $it.") } + local.msg("assistant", "All built."))
        local.olderFail = true; open(); until { has("All built.") }
        /** Its title is the first row, and the newest step the last. */
        fun toTheNewest() { val steps = words("steps").substringBefore(' ').toInt(); press("steps"); until { tag("stepsSheet") }; compose.onNodeWithTag("stepsSheet").performScrollToIndex(steps); idle() }
        toTheNewest()
        val last = hasContentDescription("Ran look at 70.", substring = true)
        press(last); assertTrue(tag("stepCommand")); closeSteps()
        local.olderFail = false
        until { has("Couldn't load older messages") }; press(hasText("Couldn't load older messages", substring = true))
        until { has("70 steps") }; idle(); toTheNewest(); assertTrue(tag("stepCommand"))
    }

    /** The live log has one row for a name that comes twice; in the history it is the first of the two. */
    @Test fun theStepOpenedInTheTaskIsTheOneOpenAfterIt() {
        chat(listOf(local.msg("user", "Hello"), local.msg("assistant", "Hi there."))); open(); until { has("Hi there.") }
        compose.onNodeWithTag("composer").performTextInput("Check"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && tag("liveLine") }
        val run = local.latestRun(); for (c in listOf("df -h", "uptime")) { run.toolStart("call_0", "terminal", c); run.toolDone("call_0", "terminal", preview = "fine") }; until { has("1 step") }
        press("logHeader"); until { nodes(hasContentDescription("Ran df -h", substring = true)).isNotEmpty() }; press(hasContentDescription("Ran df -h", substring = true)); assertEquals(listOf("df -h"), opened())
        run.finish(output = "All fine.", transcript = ran("call_0", "df -h") + ran("call_0", "uptime") + local.msg("assistant", "All fine.")); until(20_000) { has("All fine.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue(has("2 steps")); assertEquals(listOf("df -h"), opened())
    }
    /** The history knows each file's folder, so there the three fold: the one being read stays in sight. */
    @Test fun aFileStepOpenedInTheTaskIsInSightAfterIt() {
        chat(listOf(local.msg("user", "Hello"), local.msg("assistant", "Hi there."))); open(); until { has("Hi there.") }
        compose.onNodeWithTag("composer").performTextInput("Check"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && tag("liveLine") }
        val run = local.latestRun(); val files = listOf("a", "b", "c")
        for (f in files) { run.toolStart(f, "read_file", "$f.kt"); run.toolDone(f, "read_file", preview = "words of $f") }; until { has("3 steps") }
        press("logHeader"); val b = hasContentDescription("b.kt", substring = true); until { nodes(b).isNotEmpty() }; press(b); assertTrue(has("words of b"))
        run.finish(output = "All fine.", transcript = with(local) { files.flatMap { f -> listOf(toolCallMsg(f, "read_file", """{"path": "/srv/app/$f.kt"}"""), toolResultMsg(f, "read_file", """{"content": "words of $f"}""")) } } + local.msg("assistant", "All fine."))
        until(20_000) { has("All fine.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue("they fold", tag("foldHeader")); assertTrue("still in sight", has("words of b")); assertFalse(has("words of a"))
    }
    private fun opened() = nodes(hasTestTag("stepCommand")).map { n -> n.config[SemanticsProperties.Text].joinToString("") { it.text } }

    @Test fun aNewStepWithTheSameNameOpensNothingAndClosesNothing() {
        val s = chat(listOf(local.msg("user", "And the load?")) + ran("call_0", "uptime") + ran("call_0", "free -m") + local.msg("assistant", "Low.")); open()
        press("steps"); press(hasContentDescription("Ran free -m", substring = true)); assertEquals(listOf("free -m"), opened()); closeSteps()
        with(local) { (ran("call_0", "df -h") + msg("assistant", "The disk is fine too.")).forEach { s.addMessage(it) } }
        compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { has("3 steps") }; idle(); press("steps"); assertEquals(listOf("free -m"), opened())
    }

    /** The oldest answer gets its name once its question is loaded. A later one ends with a step of the same name. */
    @Test fun theOpenSheetStaysWithItsAnswerWhenThatGetsItsName() {
        chat(listOf(local.msg("user", "The long question")) + (1..69).flatMap { ran("s$it", "look at $it.") } + ran("call_0", "df -h") + local.msg("assistant", "All built.") +
            local.msg("user", "And the load?") + ran("call_0", "uptime") + local.msg("assistant", "Low."))
        local.olderFail = true; open(); until { has("Couldn't load older messages") && nodes(hasTestTag("steps")).size == 2 }
        local.olderFail = false; val held = java.util.concurrent.CountDownLatch(1); local.messagesHeld.set(held)
        press(hasText("Couldn't load older messages", substring = true)); until { local.messagesHeld.get() == null }
        press("steps", if (words("steps") == "1 step") 1 else 0); assertTrue(tag("stepsSheet")); assertFalse("70 steps" in words("stepsTitle")); held.countDown()
        until { "70 steps" in words("stepsTitle") }; assertTrue(nodes(hasContentDescription("Ran look at 1.", substring = true) and hasAnyAncestor(hasTestTag("stepsSheet"))).isNotEmpty())
    }

    @Test fun findShowsItsMatchAtTheEndOfALongReport() {
        val f = helpersOf("Watch the copy"); f.finishes(f.one, "The copy is done.\n\n" + (1..12).joinToString("\n\n") { "Folder $it has all of its files, each of them read back once." } + "\n\nOnly the zebra is missing."); f.reports()
        open(); until { tag("helperResult") }; assertFalse(has("zebra"))
        compose.openFindBar("zebra"); idle()
        val report = hasAnyAncestor(hasTestTag("helperResult"))
        until { nodes(hasText("Only the zebra is missing.") and report).isNotEmpty() }; assertFalse("nothing to close it with", tag("helperLess"))
        compose.onNodeWithTag("findClose").performClick(); idle(); assertFalse("as it was", nodes(hasText("zebra", substring = true) and report).isNotEmpty())
        compose.openFindBar("The copy is"); idle(); assertFalse("the start has it: it stays closed", nodes(hasText("zebra", substring = true) and report).isNotEmpty())
    }

    /** More than a page of steps, each with words that take some lines: the older ones are asked for only on the way up. */
    private fun manySteps(): FakeHelpers = helpersOf("Check the disks").also { f ->
        for (i in 1..40) f.ends(f.one, f.begins(f.one, "look at $i.", "This is what I found at the last one. ".repeat(12), ago = 500.0 - i), "fine", ago = 500.0 - i)
    }
    private fun older() = local.requests.count { "/messages" in it.path && it.query["limit"] == "30" && it.query["offset"] == "30" }
    private fun steps() = compose.onNode(inHelper(hasScrollToIndexAction()))
    /** By hand: `performScrollToNode` can go on for ever here. */
    private fun toTheTop() { steps().performTouchInput { repeat(12) { swipeDown(startY = 200f, endY = height - 200f, durationMillis = 60) } }; idle() }

    @Test fun olderStepsThatCouldntBeLoadedAreOfferedWhereTheyWouldBe() {
        manySteps(); local.olderFail = true; openHelper(); until { has("look at 40.") }; assertEquals(0, older())
        toTheTop(); until { older() > 0 }; idle()
        until { tag("helperOlderFailed") }; compose.onNodeWithTag("helperOlderFailed").assertHeightIsAtLeast(48.dp)
        // The newest are read again all the time: that says nothing about the older ones.
        repeat(2) { compose.mainClock.advanceTimeBy(HelperWatch.STEPS_EVERY_MS); idle() }; assertTrue(tag("helperOlderFailed"))
        local.olderFail = false; compose.onNodeWithTag("helperOlderFailed").performClick()
        until(30_000) { toTheTop(); has("look at 1.") }; assertFalse(tag("helperOlderFailed"))
    }

    /** The next older page comes, but its words wait for this. */
    private val slow = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
    private val http = app.talaria.api.HermesClient.defaultHttp().newBuilder().addInterceptor { chain ->
        val r = chain.proceed(chain.request()); val held = if (chain.request().url.queryParameter("offset") == "30") slow.getAndSet(null) else null; val body = r.body
        if (held == null || body == null) r else r.newBuilder().body(object : okio.ForwardingSource(body.source()) {
            override fun read(sink: okio.Buffer, byteCount: Long): Long { held.await(60, java.util.concurrent.TimeUnit.SECONDS); return super.read(sink, byteCount) }
        }.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }.build()

    /** Scrolled away and back while the older ones are on their way: they are asked for again once that has ended. */
    @Test fun olderStepsComeAlsoAfterScrollingAwayAndBack() {
        manySteps(); openHelper(); until { has("look at 40.") }; assertEquals(0, older())
        val held = java.util.concurrent.CountDownLatch(1); slow.set(held); toTheTop(); until { slow.get() == null }; idle()
        steps().performTouchInput { repeat(12) { swipeUp(startY = height - 200f, endY = 200f, durationMillis = 60) } }; idle(); assertTrue("away", has("Only to read."))
        toTheTop(); assertEquals("one at a time", 1, older()); held.countDown()
        until { toTheTop(); has("look at 1.") }
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land-night-xhdpi") fun aLongQueuedMessageLeavesRoomForItsButton() {
        compose.setContent { TalariaTheme { QueuedSheet((1..60).joinToString("\n") { "Line $it" }, onTakeBack = {}, onDismiss = {}) } }; idle()
        val button = compose.onNodeWithTag("queuedTakeBack"); button.assertHeightIsAtLeast(48.dp)
        assertTrue("on the screen", button.fetchSemanticsNode().boundsInWindow.bottom <= with(compose.density) { 360.dp.toPx() })
    }

    private var full = false
    private fun savedAnswers() {
        val s = chat(listOf(local.msg("user", "Where is my backup?"), local.msg("assistant", "On the blue drive.")))
        open { c -> object : SecretCipher by c { override fun encrypt(plain: String) = if (full) throw IllegalStateException("no room") else c.encrypt(plain) } }
        kotlinx.coroutines.runBlocking { for (t in listOf("First note", "Second note", "Third note")) h.graph.pins.save("agent-0", BoardPin(board = "", sessionId = s.id, turn = t, text = t, savedAtMs = System.currentTimeMillis())) }
        compose.openSavedAnswers(); until { has("Third note") }; idle()
        full = true; press(hasContentDescription("Move up: Third note")); until { has(FAILED) }; full = false; idle()
    }
    private fun order() = kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }.joinToString { it.text.substringBefore(' ') }

    @Test fun tryAgainDoesTheChangeThatFailed() {
        savedAnswers(); press(hasText("Try again")); until { !has(FAILED) }; idle(); assertEquals("First, Third, Second", order())
    }
    @Test fun aChangeThatWorksTakesTheErrorAway() {
        savedAnswers(); press(hasContentDescription("Move up: Second note")); until { order() == "Second, First, Third" }; idle(); assertFalse(has(FAILED))
    }

    @Test fun justUnderAMillionTokensIsAMillion() =
        assertEquals(listOf("999k tokens", "1.0M tokens", "1.0M tokens"), listOf(999_499L, 999_500L, 1_000_000L).map(::tokensText))

    private companion object { const val FAILED = "Couldn't save that change." }
}

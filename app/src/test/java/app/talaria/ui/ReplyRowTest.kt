package app.talaria.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonNull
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

/** READ-6 and #221: under a reply there is one row (Copy, Ask again, More, when it came), and under a question when it was sent. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReplyRowTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val office = FakeHermes()
    private lateinit var h: UiHarness
    private val graph = mutableStateOf<app.talaria.AppGraph?>(null)
    private var scale = 1f
    @Before fun hours() { set24("24") }
    @After fun tearDown() { local.close(); office.close() }

    private fun set24(v: String) = Settings.System.putString(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, Settings.System.TIME_12_24, v)
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun quiet() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** 22 December 2020, at this phone's own time: another year than today, whatever today is. */
    private fun old(h: Int, m: Int) = LocalDateTime.of(2020, 12, 22, h, m).atZone(ZoneId.systemDefault()).toEpochSecond()
    private fun at(s: Long?) = JsonObject(mapOf("timestamp" to (s?.let { JsonPrimitive(it) } ?: JsonNull)))
    private fun words(start: String) = compose.onAllNodes(hasText(start, substring = true), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }.filter { it.startsWith(start) }

    private fun chat(vararg rows: JsonObject, agents: List<Pair<String, FakeHermes>> = listOf("Homelab" to local, "Office" to office)) {
        with(local) { newSession("Web server").also { s -> rows.forEach { s.addMessage(it) } } }
        h = UiHarness(*agents.toTypedArray()); graph.value = h.graph
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { androidx.compose.runtime.key(graph.value) { TalariaTheme { TalariaRoot(graph.value!!) } } }
        }
        open()
    }
    private fun open() { until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; quiet() }
    private fun q(text: String, s: Long? = old(14, 5)) = local.msg("user", text, at(s))
    private fun a(text: String, s: Long? = old(14, 7)) = local.msg("assistant", text, at(s))
    private fun send(text: String): FakeHermes.Run {
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; return local.runs.values.single()
    }

    /** The lowest one there is: the newest reply's. */
    private fun area(tag: String): Rect = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.positionInRoot.y }.let { n -> Rect(n.positionInRoot, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat())) }
    private fun layout(tag: String): TextLayoutResult = mutableListOf<TextLayoutResult>().also { l -> compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(l) } }.single()
    private val dp get() = compose.density.density
    private val actions = listOf("copyAnswer", "edit", "answerMore")

    // ---- READ-6: one row ----

    @Test fun theWordsAreSmallCloseToTheReplyAndInOneRow() {
        val now = System.currentTimeMillis() / 1000 // today: a time that fits on the line
        chat(q("Is it up?", now), a("Yes.", now), q("Since when?", now), a("Since noon.", now), q("Thanks", now))
        until { hasTag("receivedAt") }; quiet()
        // The newest reply that has a question under it.
        val copies = compose.onAllNodes(hasTestTag("copyAnswer"), useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        assertEquals(2, copies.size)
        val answers = compose.onAllNodes(hasTestTag("replyCard"), useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        val bubbles = compose.onAllNodes(hasTestTag("userBubble"), useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        val copy = copies[1]; val reply = answers[1]
        val replyBottom = reply.positionInRoot.y + reply.size.height
        assertTrue("it can be tapped in 48 dp: ${copy.size}", copy.size.height >= 48 * dp - 1 && copy.size.width >= 48 * dp - 1)
        assertTrue("and never lies over the reply", copy.positionInRoot.y >= replyBottom - 1)
        val textTop = replyBottom + 10 * dp // the words stand at the top of what can be tapped
        assertEquals("where the other lines beside the cards begin", reply.positionInRoot.x + 6 * dp, copy.positionInRoot.x + 12 * dp, 1.5f)
        val gap = bubbles[2].positionInRoot.y - 11 * dp /* its words stand that far into it */ - (textTop + 16 * dp)
        assertTrue("about 28 dp before the next question: ${gap / dp}", gap / dp in 26f..34f)
        val row = actions.map { t -> compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.positionInRoot.y } }
        assertEquals("one line", 1, row.map { it.positionInRoot.y }.toSet().size)
        val time = compose.onAllNodes(hasTestTag("receivedAt"), useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.positionInRoot.y }
        assertTrue("the time is on it, behind More", time.positionInRoot.x >= row[2].positionInRoot.x + row[2].size.width - 13 * dp && time.positionInRoot.y < row[2].positionInRoot.y + 48 * dp)
        row.zipWithNext().forEach { (l, r) -> assertTrue("no two lie over each other", l.positionInRoot.x + l.size.width <= r.positionInRoot.x + 1) }
    }

    @Test fun theWordsAreTwelveSp() {
        chat(q("Is it up?"), a("Yes.")); until { hasTag("copyAnswer") }
        for (t in actions) assertEquals(t, 12f, layout(t).layoutInput.style.fontSize.value, 0.01f)
    }

    /** A finger in the margin or in the gap under the words still taps them; one on the reply never does. */
    @Test fun whatCanBeTappedReachesIntoTheEmptySpaceOnly() {
        chat(q("Is it up?"), a("Yes, it is up.")); until { hasTag("copyAnswer") }; quiet()
        val copy = area("copyAnswer"); val reply = area("replyCard")
        fun tap(x: Float, y: Float) { compose.onAllNodes(isRoot())[0].performTouchInput { click(Offset(x, y)) }; compose.waitForIdle() }
        fun copied() = has("Copied")
        tap(reply.left + 20 * dp, reply.bottom - 3 * dp); assertFalse("the reply's last line isn't Copy", copied())
        tap(reply.left - 3 * dp, copy.top + 20 * dp); until { copied() }
        until { compose.mainClock.advanceTimeBy(500); !copied() }
        tap(reply.left + 5 * dp, copy.bottom - 3 * dp); until { copied() }
        until { compose.mainClock.advanceTimeBy(500); !copied() }
        tap(reply.left + 5 * dp, copy.top + 2 * dp); until { copied() }
    }

    @Test @Config(qualifiers = "w320dp-h900dp-night-xhdpi") fun atTwiceTheTextTheTimeGoesUnderTheWords() {
        scale = 2f
        chat(q("Is it up?"), a("Yes.")); until { hasTag("receivedAt") }; quiet()
        val edge = 320 * dp
        val under = actions.maxOf { area(it).bottom }
        for (t in actions + listOf("receivedAt", "sentAt")) {
            assertTrue("$t stays on the screen: ${area(t)}", area(t).left >= 0 && area(t).right <= edge + 1)
            layout(t).let { l -> assertFalse("$t isn't cut: ${l.size}", l.isLineEllipsized(l.lineCount - 1) || l.getLineBottom(l.lineCount - 1) > l.size.height + 1 || (0 until l.lineCount).any { i -> l.getLineRight(i) - l.getLineLeft(i) > l.size.width + 1 }) }
        }
        assertTrue("under what can be tapped", area("receivedAt").top >= under - 1)
        for (x in actions) for (y in actions) if (x < y) assertFalse("$x and $y", area(x).deflate(1f).overlaps(area(y)))
    }

    @Test fun moreIsInTheOrderDrawnAndNamesTheOnlyOtherAgent() {
        chat(q("Is it up?"), a("Yes.")); until { hasTag("copyAnswer") }
        val run = send("Since when?"); run.delta("Since noon."); run.finish(output = "Since noon.", usage = local.timedUsage())
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; quiet()
        compose.onAllNodes(hasTestTag("answerMore")).let { l -> l[l.fetchSemanticsNodes().indices.maxBy { i -> l.fetchSemanticsNodes()[i].positionInRoot.y }].performSemanticsAction(SemanticsActions.OnClick) }
        until { hasTag("openDetails") }; quiet()
        val lines = listOf("askReply", "share", "pin", "makeReusable", "secondOpinion", "openDetails")
        assertEquals(lines, lines.sortedBy { area(it).top })
        assertTrue(has("Ask Office about this")); assertFalse(has("Get a second opinion"))
        compose.onNodeWithTag("openDetails").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("replyDetails") }
        assertTrue(has("Total tokens"))
    }

    @Test fun withNoOneElseToAskItIsStillASecondOpinion() {
        chat(q("Is it up?"), a("Yes."), agents = listOf("Homelab" to local)); until { hasTag("answerMore") }
        compose.onNodeWithTag("answerMore").performClick(); until { hasTag("share") }; quiet()
        assertEquals(listOf("Get a second opinion"), compose.onNodeWithTag("secondOpinion").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text })
    }

    @Test fun anotherModelIsOneQuietLineThatOpensTheDetails() {
        local.servedModel = "anthropic/claude-haiku-5-5"
        chat(q("Is it up?"), a("Yes.")); until { hasTag("copyAnswer") }
        val run = send("Since when?"); run.delta("Since noon."); run.finish(output = "Since noon.")
        until(15_000) { h.graph.runs.trackers.value.isEmpty() && hasTag("answeredBy") }; quiet()
        assertTrue(has("Answered by claude-haiku-5-5, not claude-sonnet-5-5."))
        assertFalse(has("(fallback)")); assertFalse("the tokens are in the details", has("41k tokens"))
        assertTrue(area("answeredBy").height >= 48 * dp - 1)
        val more = compose.onAllNodes(hasTestTag("answerMore"), useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.positionInRoot.y }
        assertTrue("its own place to tap", area("answeredBy").top >= more.positionInRoot.y + more.size.height - 1)
        // As close as those two can be: its words start where More can no longer be tapped, 22 dp below More's own words.
        val line = compose.onAllNodes(hasText("Answered by claude-haiku", substring = true), useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.positionInRoot.y }
        assertEquals("the empty space above it", 22f, (line.positionInRoot.y - (more.positionInRoot.y + 26 * dp)) / dp, 1f)
        compose.onNodeWithTag("answeredBy").performClick(); until { hasTag("replyDetails") }
    }

    // ---- #221: when ----

    @Test fun aSavedChatSaysWhenEachMessageWasSentAndReceived() {
        chat(q("Is it up?"), a("Yes."), q("And now?", null), a("Still up.", null)); until { hasTag("copyAnswer") }; quiet()
        assertEquals(listOf("Sent 22 Dec 2020, 14:05"), words("Sent")); assertEquals("none without a time", listOf("Received 22 Dec 2020, 14:07"), words("Received"))
        // A screen reader comes to each once, as words, and to nothing that says it again.
        for (w in listOf("Sent 22 Dec", "Received 22 Dec")) assertEquals(w, 1, compose.onAllNodes(hasText(w, substring = true)).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasContentDescription("22 Dec", substring = true)).fetchSemanticsNodes().size)
    }

    @Test fun twelveHoursIfThePhoneIsSetSo() {
        set24("12"); chat(q("Is it up?"), a("Yes.")); until { hasTag("copyAnswer") }; quiet()
        assertEquals(listOf("Sent 22 Dec 2020, 2:05 PM"), words("Sent").map { it.uppercase().replace("SENT", "Sent").replace("DEC", "Dec") })
    }

    /** It finished two hours before the app was opened again: the agent says when, not the phone's look at it. */
    @Test fun aReplyThatEndedWhileTheAppWasClosedSaysWhenItEnded() {
        chat(q("Is it up?"), a("Yes.")); until { hasTag("copyAnswer") }
        val run = send("Do the backup"); until { h.graph.runs.states.value.any { it.runId != null } }
        run.streamGone = true; run.statusAt = old(16, 30).toDouble()
        compose.runOnUiThread { graph.value = null.let { UiHarness("Homelab" to local, "Office" to office, restartOf = h).also { n -> h = n }.graph } }
        run.finish(output = "Backed up.", transcript = listOf(local.msg("assistant", "Backed up.", at(old(16, 30)))))
        open(); until(15_000) { has("Backed up.") && h.graph.runs.trackers.value.isEmpty() }; quiet()
        assertTrue(words("Received").toString(), "Received 22 Dec 2020, 16:30" in words("Received"))
    }

    /** The agent's clock is three hours off: the live reply and the saved one say the same time, by this phone's clock. */
    @Test fun aLiveReplySaysWhenItCameAndTheHistorySaysTheSame() {
        local.clockAheadMs = 3 * 3_600_000L
        chat(q("Is it up?", null), a("Yes.", null)); until { hasTag("copyAnswer") }
        val sent = System.currentTimeMillis(); val run = send("Since when?"); until { hasTag("sentAt") }
        val before = System.currentTimeMillis(); local.messagesDelayMs = 3_000
        run.delta("Since noon."); run.finish(output = "Since noon.")
        until { hasTag("receivedAt") }; assertTrue("still live", h.graph.runs.trackers.value.isNotEmpty())
        val live = words("Received").single(); assertTrue(live, live.removePrefix("Received ") in clock(before))
        val top = area("answerMore").top
        local.messagesDelayMs = 0
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; quiet()
        assertTrue(words("Received").toString(), words("Received").single().removePrefix("Received ") in clock(before))
        assertTrue(words("Sent").toString(), words("Sent").single().removePrefix("Sent ") in clock(sent, before))
        assertEquals("nothing moves when the history takes over", top, area("answerMore").top, 2f)
    }
    /**
     * What a clock says from [from] to [to]. The agent dates its answers in whole seconds and they take a moment to come, so a time put
     * right by them is up to a second and that moment late: just before the minute turns over it is said as the next one.
     */
    private fun clock(from: Long, to: Long = System.currentTimeMillis()) = (from / 60_000..(to + 5_000) / 60_000).map { java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(it * 60_000).atZone(ZoneId.systemDefault())) }

    /** The agent's clock is three hours off: the live reply and the saved one say the same time, by this phone's clock. */

    @Test fun aMessageThatIsntThereYetHasNoTime() {
        chat(q("Is it up?", null), a("Yes.", null)); until { hasTag("copyAnswer") }
        local.runPostDelayMs = 1_500
        compose.onNodeWithTag("composer").performTextInput("Since when?"); compose.onNodeWithTag("send").performClick()
        until { has("Since when?") && h.graph.runs.trackers.value.isNotEmpty() }; assertFalse("on its way", hasTag("sentAt"))
        until { hasTag("sentAt") }
        assertTrue(h.graph.runs.states.value.single().runId != null)
    }

    @Test fun aMessageThatWasNotSentHasNoTime() {
        chat(q("Is it up?", null), a("Yes.", null)); until { hasTag("copyAnswer") }
        local.reachable = false
        compose.onNodeWithTag("composer").performTextInput("Since when?"); compose.onNodeWithTag("send").performClick()
        until(30_000) { h.graph.runs.states.value.any { it.sendFailed } }; quiet()
        assertFalse(hasTag("sentAt"))
    }

    @Test fun norOneThatOnlyMayHaveArrived() {
        chat(q("Is it up?", null), a("Yes.", null)); until { hasTag("copyAnswer") }
        local.dropRunPostAfterAdmit.set(1); local.onRunStarted = { local.reachable = false }
        compose.onNodeWithTag("composer").performTextInput("Since when?"); compose.onNodeWithTag("send").performClick()
        until(30_000) { has("May have arrived") }; quiet()
        assertFalse(hasTag("sentAt"))
    }

    @Test fun theSummarisedPartSaysItToo() {
        with(local) { newSession("Web server").also { s ->
            listOf(q("The first question"), a("The first answer"), q("And now?", null), a("Now this.", null)).forEach { s.addMessage(it) }
            repeat(2) { s.compacted.add(s.messages.removeAt(0)) }
        } }
        h = UiHarness("Homelab" to local); graph.value = h.graph
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        open(); until { hasTag("showCompacted") }; assertFalse(hasTag("receivedAt"))
        compose.onNodeWithTag("showCompacted").performSemanticsAction(SemanticsActions.OnClick); until { has("The first answer") }; quiet()
        assertEquals(listOf("Sent 22 Dec 2020, 14:05"), words("Sent")); assertEquals(listOf("Received 22 Dec 2020, 14:07"), words("Received"))
    }

    /** Stopped with a part of the reply there: when it ended. Without one: nothing to put a time under. */
    @Test fun aStoppedReplySaysWhenItEnded() {
        chat(q("Is it up?", null), a("Yes.", null)); until { hasTag("copyAnswer") }
        val run = send("Write a poem"); run.delta("Roses are"); until { has("Roses are") }
        run.finish("cancelled", output = "Roses are", transcript = listOf(local.msg("assistant", "Roses are", at(old(15, 1)))))
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; quiet()
        assertEquals(listOf("Received 22 Dec 2020, 15:01"), words("Received"))
    }
}

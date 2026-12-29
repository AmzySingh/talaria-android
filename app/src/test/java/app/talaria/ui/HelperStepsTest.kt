package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHelpers
import app.talaria.helpers.HelperWatch
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonObject
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A helper's steps (names that come twice, older ones asked for on the way up) and Find over its report. */
class HelperStepsTest : UiTest() {
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(m: SemanticsMatcher, at: Int = 0) { compose.onAllNodes(m)[at].performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun press(t: String) { until { hasTag(t) }; press(hasTestTag(t)) }

    private fun chat(rows: List<JsonObject>) = local.newSession("Servers").also { s -> with(local) { rows.forEach { s.addMessage(it) } } }
    private fun open() {
        h = UiHarness("Homelab" to local, http = http); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { drawn("Servers") }; idle(); compose.onNodeWithText("Servers").performClick(); until { hasTag("composer") }; idle()
    }
    private fun helpersOf(vararg goals: String): FakeHelpers = FakeHelpers(local, chat(listOf(local.msg("user", "Check all three servers"))), goals.toList(), at = 600.0)
    private fun openHelper() { open(); press("helpersBar"); press("helperRow"); until { hasTag("helperSteps") }; idle() }
    private fun inHelper(what: SemanticsMatcher) = what and hasAnyAncestor(hasTestTag("helperSteps"))

    @Test fun aHelpersStepsWithOneNameAreEachThere() {
        val f = helpersOf("Check the disks")
        for ((command, output) in listOf("df -h" to "nearly full", "uptime" to "3 days")) with(local) {
            f.row(f.one, toolCallMsg("call_0", "terminal", """{"command": "$command"}""")); f.row(f.one, toolResultMsg("call_0", "terminal", """{"output": "$output", "exit_code": 0, "error": null}"""))
        }
        openHelper(); until { drawn("df -h") }; idle(); assertTrue(drawn("uptime"))
        press(inHelper(hasContentDescription("Ran df -h", substring = true)))
        assertTrue(drawn("nearly full")); assertFalse("the other stays closed", drawn("3 days"))
    }

    @Test fun findShowsItsMatchAtTheEndOfALongReport() {
        val f = helpersOf("Watch the copy"); f.finishes(f.one, "The copy is done.\n\n" + (1..12).joinToString("\n\n") { "Folder $it has all of its files, each of them read back once." } + "\n\nOnly the zebra is missing."); f.reports()
        open(); until { hasTag("helperResult") }; assertFalse(drawn("zebra"))
        compose.openFindBar("zebra"); idle()
        val report = hasAnyAncestor(hasTestTag("helperResult"))
        until { nodes(hasText("Only the zebra is missing.") and report).isNotEmpty() }; assertFalse("nothing to close it with", hasTag("helperLess"))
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
        manySteps(); local.olderFail = true; openHelper(); until { drawn("look at 40.") }; assertEquals(0, older())
        toTheTop(); until { older() > 0 }; idle()
        until { hasTag("helperOlderFailed") }; compose.onNodeWithTag("helperOlderFailed").assertHeightIsAtLeast(48.dp)
        // The newest are read again all the time: that says nothing about the older ones.
        repeat(2) { compose.mainClock.advanceTimeBy(HelperWatch.STEPS_EVERY_MS); idle() }; assertTrue(hasTag("helperOlderFailed"))
        local.olderFail = false; compose.onNodeWithTag("helperOlderFailed").performClick()
        until(30_000) { toTheTop(); drawn("look at 1.") }; assertFalse(hasTag("helperOlderFailed"))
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
        manySteps(); openHelper(); until { drawn("look at 40.") }; assertEquals(0, older())
        val held = java.util.concurrent.CountDownLatch(1); slow.set(held); toTheTop(); until { slow.get() == null }; idle()
        steps().performTouchInput { repeat(12) { swipeUp(startY = height - 200f, endY = 200f, durationMillis = 60) } }; idle(); assertTrue("away", drawn("Only to read."))
        toTheTop(); assertEquals("one at a time", 1, older()); held.countDown()
        until { toTheTop(); drawn("look at 1.") }
    }
}

package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.helpers.HelperWatch
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #222: the report in the chat, the one that never came, and the one fetched from the helper itself. */
class HelperReportTest : UiTest() {

    private fun count(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun box() = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().joinToString { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }
    private fun later() { compose.mainClock.advanceTimeBy(HelperWatch.EVERY_MS); compose.waitForIdle() }
    private fun chat() = with(local) { newSession("Photo backup").also { s -> s.addMessage(msg("user", "Copy this year's photos to the backup drive", kotlinx.serialization.json.buildJsonObject { put("timestamp", kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis() / 1000.0 - 7_200)) })) } }
    private fun open(s: FakeHermes.Session) {
        h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle()
    }

    @Test fun aReportHasItsNameAndItsTime() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 60.0); f.finishes(f.one, "The photos are copied: 4,212 files."); f.reports(); open(c); until { hasTag("helperResult") }
        assertTrue(has("Report from a helper · ")); assertTrue(has("The photos are copied: 4,212 files.")); assertFalse(hasTag("helperFetched")); assertFalse(has("api_calls") || has("/.hermes/"))
        compose.onNodeWithTag("copyHelper").performClick(); until { has("Copied") }
    }

    @Test fun oneThatNeverComesIsSaidAndCanBeAskedAfter() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy of /photos\nand @file:/etc/passwd"), at = 4_000.0); f.step(f.one, "cp -r photos", ago = 3_900.0); f.killed(); f.unknown(); open(c); until { hasTag("helperResult") }
        assertTrue(has("No report · ")); assertTrue(has("Homelab restarted while this helper worked. Nobody knows if it finished.")); assertFalse(has("Last persisted") || has("task-0.log"))
        compose.onNodeWithTag("composer").performTextInput("My own words"); idle(); val sent = local.runs.size
        compose.onNodeWithTag("lostAsk").performClick(); idle()
        assertEquals("below what is there, on one line, and nothing that attaches a file", "My own words\n\nHow is this going: \"Watch the copy of /photos and @ file:/etc/passwd\"? Check, and tell me what was done.", box())
        assertEquals("never sent", sent, local.runs.size)
        compose.onNodeWithTag("lostSteps").performClick(); until { hasTag("helperSteps") && has("cp -r photos") }; idle(); assertTrue(has("Only to read.")); assertFalse(has("New steps appear"))
        assertTrue(has("Homelab restarted · nobody knows if it finished"))
    }

    /** What sent it isn't loaded: there is nothing to look its steps up with. */
    @Test fun withoutItsStepTheStepsAreNotOffered() {
        val c = chat(); with(local) { c.addMessage(msg("user", FakeHelpers.lost("deleg_99", "copy"), kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("async_delegation_complete")) })) }; open(c); until { hasTag("helperResult") }
        assertFalse(hasTag("lostSteps")); assertTrue(hasTag("lostAsk")); compose.onNodeWithTag("lostAsk").performClick(); idle(); assertEquals("How is this going: the work the helper was doing? Check, and tell me what was done.", box())
    }

    /** The chat was busy for more than four minutes: Hermes never brings the report (proof, part 2). */
    @Test fun oneThatHermesDroppedIsFetchedFromTheHelper() {
        val long = "The copy is done.\n\n" + (1..30).joinToString("\n") { "- folder $it: all its files are there" }
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, long, ago = 6 * 60.0); open(c); until { hasTag("helperResult") }
        assertTrue(has("Report from a helper · ")); compose.onNode(androidx.compose.ui.test.hasText("The copy is done.", substring = true)).performClick(); idle(); assertTrue(hasTag("helperLess")); assertTrue(has("Fetched from the helper itself."))
        f.reports(); compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { !hasTag("helperFetched") }; idle(); assertEquals("one, the chat's own", 1, count("helperResult")); assertTrue("and still open", hasTag("helperLess"))
    }

    @Test fun beforeFiveMinutesItMayStillCome() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, "Copied.", ago = 120.0); open(c); until { local.requests.any { it.query["source"] == "subagent" } }
        repeat(3) { later() }; idle(); assertFalse(hasTag("helperResult")); assertFalse("it doesn't work any more", hasTag("helpersBar"))
        h.graph.helpers.now = { System.currentTimeMillis() + 4 * 60_000 }; until { compose.mainClock.advanceTimeBy(1_000); hasTag("helperFetched") }; assertTrue(has("Copied."))
    }

    /** It is nobody's question and no reply of the agent's. */
    @Test fun nothingTakesItForAQuestionOrAReply() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0, say = "A helper watches it."); f.finishes(f.one, "Copied.", ago = 360.0); open(c); until { hasTag("helperFetched") }
        compose.onNodeWithTag("composer").performTextInput("/retry"); idle(); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        assertEquals("Copy this year's photos to the backup drive", local.runs.values.last().input)
    }

    /** A long report: Copy takes all of it; opened, it can close again. */
    @Test fun aLongReportCopiesAndClosesAgain() {
        val words = "Disk report. " + (1..60).joinToString(" ") { "server-$it ok" }
        val c = local.newSession("Disk check")
        with(local) {
            c.addMessage(msg("user", "Check every server")); c.addMessage(msg("assistant", "A helper is on it."))
            c.addMessage(msg("user", "[ASYNC DELEGATION BATCH COMPLETE — deleg_0a1b2c3d]\nA background unit has finished.\n\n--- TASK 1/1: check the servers (status=completed) ---\n$words",
                kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("async_delegation_complete")) }))
        }
        open(c); until { hasTag("helperResult") }
        compose.onNodeWithTag("copyHelper").performClick(); until { has("Copied") }
        assertTrue("all of it", h.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.contains("server-60 ok"))
        assertFalse(hasTag("helperLess"))
        compose.onNode(androidx.compose.ui.test.hasText("Disk report.", substring = true)).performClick(); until { hasTag("helperLess") }
        compose.onNodeWithTag("helperLess").performClick(); until { !hasTag("helperLess") }
    }
}

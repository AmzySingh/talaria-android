package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.helpers.HelperWatch
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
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

/** #222: the bar over the message box, the list behind it, and one helper's steps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class HelpersViewTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun seen(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** The words of what is tagged [tag], as they are read out. */
    private fun words(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().joinToString("|") { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") }
    private fun looks() = local.requests.count { it.query["source"] == "subagent" }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; idle() }
    /** The time until it looks again. */
    private fun later() { compose.mainClock.advanceTimeBy(HelperWatch.EVERY_MS); compose.waitForIdle() }

    private fun chat() = with(local) { newSession("Server check-up").also { s -> s.addMessage(msg("user", "Check all three servers")) } }
    private fun open(s: FakeHermes.Session) {
        h = UiHarness("Homelab" to local)
        compose.setContent { backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher; TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle()
    }

    @Test fun theBarTheListAndTheSteps() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Look for updates that are waiting", "Check how full the disks are", "Test last night's backup"), at = 370.0, say = "I've sent three helpers.")
        f.finishes(f.all[1], "All fine.", ago = 180.0); f.breaks(f.all[2], ago = 240.0)
        val a = f.begins(f.all[0], "ssh web-1 apt list", ago = 90.0); f.ends(f.all[0], a, "12", ago = 86.0); f.begins(f.all[0], "ssh nas apt list", "web-1 has 12 updates. Now the last one.", ago = 60.0)
        open(c); until { seen("helpersBar") }
        assertEquals("only those at work, and how long", "1 helper working · 6 min", words("helpersBar"))
        assertFalse("the old line is gone", has("It can get lost"))
        assertTrue("no shorter than a finger", compose.onNodeWithTag("helpersBar").fetchSemanticsNode().size.height >= with(compose.density) { 48.dp() })
        compose.onNodeWithTag("helpersBar").performClick(); idle(); assertTrue(hasTag("helpers"))
        assertEquals("the one at work first, then as they were sent", "Look for updates that are waiting Working · 6 min|Check how full the disks are Finished · took 3 min|Test last night's backup Didn't finish · stopped after 2 min", words("helperRow"))
        assertTrue(has("To stop a helper, ask Homelab in the chat.")); assertFalse("the chat steps aside", seen("composer"))
        compose.onAllNodes(hasTestTag("helperRow"))[0].performClick(); until { has("ssh web-1 apt list") }; idle()
        assertTrue(has("ASKED BY HOMELAB")); assertTrue("what it says between its steps", has("web-1 has 12 updates. Now the last one.")); assertTrue(has("ssh nas apt list")); assertTrue(has("Only to read. New steps appear as they are done."))
        assertFalse("nothing to type in", seen("composer"))
        // A step more: it comes by itself, and more often than the bar looks.
        f.step(f.all[0], "ssh nas reboot"); compose.mainClock.advanceTimeBy(HelperWatch.STEPS_EVERY_MS); until { has("ssh nas reboot") }
        back(); assertTrue("back to the list", hasTag("helpers") && !hasTag("helperSteps")); back(); assertFalse(hasTag("helpers")); assertTrue("the chat is there", seen("composer"))
    }
    private fun Int.dp(): Int = with(compose.density) { androidx.compose.ui.unit.Dp(this@dp.toFloat()).roundToPx() }

    /** Its report comes by itself, and the bar goes. Then nothing is asked any more. */
    @Test fun itsReportComesWithoutATouch() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Check the disks"), at = 60.0); open(c); until { seen("helpersBar") }
        f.finishes(f.one, "db-1 is 91 % full."); f.reports(); later(); until { hasTag("helperResult") }; assertTrue(has("db-1 is 91 % full."))
        until { !hasTag("helpersBar") }; idle(); later(); idle(); val asked = local.requests.size
        repeat(6) { later() }; Thread.sleep(300); idle(); assertEquals("nothing on a timer", asked, local.requests.size)
    }

    /** #222: kept for later as soon as the chat has shown it; what was read here is never said once the app is closed. */
    @Test fun whatWasReadHereIsNoNewsLater() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Check the disks"), at = 60.0); open(c); until { seen("helpersBar") }
        until { h.graph.openHelpers.open.singleOrNull()?.helpers == listOf(f.one.id) }
        f.finishes(f.one, "db-1 is 91 % full."); later(); idle(); assertEquals("ended, but its report isn't there", 1, h.graph.openHelpers.open.size)
        f.reports(); until { later(); hasTag("helperResult") }; until { h.graph.openHelpers.open.isEmpty() }
        compose.runOnUiThread { h.graph.foreground.value = false }; idle()
        val done = h.scope.launch { h.graph.checkHelpers() }; until { done.isCompleted }; idle()
        assertFalse("nothing to say", c.id in kotlinx.coroutines.runBlocking { h.rawStore.unread.first() }.joinToString())
    }

    /** A report that comes while the app is locked wasn't seen. */
    @Test fun whatCameWhileLockedIsStillToBeSaid() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Check the disks"), at = 60.0); open(c); until { h.graph.openHelpers.open.isNotEmpty() }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle()
        f.finishes(f.one, "db-1 is 91 % full."); f.reports(); repeat(3) { later() }; idle(); assertEquals(1, h.graph.openHelpers.open.size)
    }

    @Test fun aChatWithoutHelpersAsksForNone() {
        val c = chat(); with(local) { c.addMessage(msg("assistant", "All fine.")) }; open(c); until { has("All fine.") }; repeat(3) { later() }; idle()
        assertEquals(0, looks()); assertFalse(hasTag("helpersBar"))
    }

    @Test fun lockedOrAwayNothingIsAsked() {
        val c = chat(); FakeHelpers(local, c, listOf("Check the disks"), at = 60.0); open(c); until { seen("helpersBar") }; idle()
        for (what in listOf(h.graph.locked to true, h.graph.foreground to false)) {
            compose.runOnUiThread { h.graph.lock.known.value = true; what.first.value = what.second }; idle(); Thread.sleep(200); idle()
            val n = looks(); repeat(4) { later() }; Thread.sleep(200); idle(); assertEquals("nothing while it can't be seen", n, looks())
            compose.runOnUiThread { if (what.first === h.graph.locked) h.graph.lock.unlocked() else what.first.value = true }; until { looks() > n }
        }
    }

    @Test fun afterARestartItSaysThatNobodyKnows() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Copy the photos"), at = 600.0); f.step(f.one, "cp", ago = 500.0); open(c); until { seen("helpersBar") }
        compose.onNodeWithTag("helpersBar").performClick(); idle()
        f.killed(); h.graph.helpers.now = { System.currentTimeMillis() + 60_000 }
        until { compose.mainClock.advanceTimeBy(1_000); "Homelab restarted · nobody knows if it finished" in words("helperRow") }
        assertFalse(has("Working")); assertFalse("nothing to stop", has("To stop a helper")); back(); assertFalse("nor a bar that says it works", hasTag("helpersBar"))
    }

    @Test fun withoutASignOfLifeItSaysSinceWhen() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Copy the photos"), at = 7_200.0); f.step(f.one, "cp", ago = 3_600.0); open(c); until { seen("helpersBar") }
        assertTrue(words("helpersBar"), words("helpersBar").startsWith("No sign of life since ")); assertFalse("working" in words("helpersBar"))
        compose.onNodeWithTag("helpersBar").performClick(); idle(); assertTrue(words("helperRow"), Regex("Copy the photos No sign of life since .* · started .*").matches(words("helperRow")))
    }

    @Test fun withoutTheAgentTheBarSaysHowOldItIs() {
        val c = chat(); FakeHelpers(local, c, listOf("Copy the photos"), at = 60.0); open(c); until { seen("helpersBar") }
        local.refuseAll = 503; later(); until { "1 helper working · as of " in words("helpersBar") }
        val said = words("helpersBar"); later(); idle(); assertEquals("no clock that runs on", said, words("helpersBar"))
        local.refuseAll = null; until { compose.mainClock.advanceTimeBy(1_000); "as of" !in words("helpersBar") }
    }

    /** All of a long result is asked for only when it is wanted. */
    @Test fun aLongResultIsFetchedWhenAskedFor() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("List the updates"), at = 60.0); f.step(f.one, "apt list", "package\n".repeat(900) + "the very last one"); open(c); until { seen("helpersBar") }
        compose.onNodeWithTag("helpersBar").performClick(); idle(); compose.onNodeWithTag("helperRow").performClick(); until { has("apt list") }; idle()
        assertTrue(local.requests.filter { "/messages" in it.path && f.one.id in it.path && it.query["limit"] == "30" }.all { it.query["tool_preview_chars"] == "200" })
        val step = compose.onAllNodes(hasText("apt list", substring = true) and hasClickAction() and hasAnyAncestor(hasTestTag("helperSteps")))
        step[0].performSemanticsAction(SemanticsActions.OnClick); idle()
        compose.onAllNodes(hasText("Show all", substring = true))[0].performSemanticsAction(SemanticsActions.OnClick)
        until { local.requests.any { Regex(".*/messages/\\d+").matches(it.path) } }; until { hasTag("stepOutput") }; idle()
        compose.onNodeWithTag("outputFind").performTextInput("the very last"); until { has("the very last one") }
    }

    /** What needs an answer comes first. */
    @Test fun aQuestionThatComesClosesThem() {
        val c = chat(); FakeHelpers(local, c, listOf("Copy the photos"), at = 60.0); open(c); until { seen("helpersBar") }
        compose.onNodeWithTag("composer").performTextInput("Deploy it"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; idle()
        compose.onNodeWithTag("helpersBar").performClick(); idle(); compose.onNodeWithTag("helperRow").performClick(); idle(); assertTrue(hasTag("helperSteps"))
        local.runs.values.last().approval("a1", "rm -rf /srv/old", "Clean up.", timeoutS = 300); until { !hasTag("helperSteps") && seen("approvalCard") }
    }

    /** Sent off by a task that still works: they are there before its reply is. */
    @Test fun oneSentOffByATaskAtWorkShowsBeforeItsReply() {
        val c = chat(); with(local) { c.addMessage(msg("assistant", "All fine.")) }; open(c); until { has("All fine.") }
        compose.onNodeWithTag("composer").performTextInput("Check again"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; idle()
        val run = local.runs.values.last(); run.toolStart("d1", "delegate_task", "disks"); until { has("disks") }
        val f = FakeHelpers(local, c, listOf("Check the disks"), rows = false); run.toolDone("d1", "delegate_task", duration = 0.0)
        until { compose.mainClock.advanceTimeBy(500); seen("helpersBar") }; assertTrue(words("helpersBar").startsWith("1 helper working"))
        run.finish(output = "A helper is on it.", transcript = f.sent); until { has("A helper is on it.") }; until { compose.mainClock.advanceTimeBy(1_000); hasTag("helpersBar") && local.requests.last().query["source"] == "subagent" }
        assertTrue(words("helpersBar"), words("helpersBar").startsWith("1 helper working"))
    }

    /** A screen reader and the largest text on a small phone: every word is there, and can be reached. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 2f) fun onASmallPhoneWithLargeTextItAllFits() {
        val c = chat(); FakeHelpers(local, c, listOf("Look for updates that are waiting on all three servers", "Check the disks"), at = 370.0); open(c); until { seen("helpersBar") }
        ShadowLooper.idleMainLooper(); assertEquals("2 helpers working · 6 min", words("helpersBar"))
        val bar = compose.onNodeWithTag("helpersBar").fetchSemanticsNode().boundsInRoot; assertTrue("on the screen", bar.right <= with(compose.density) { 320.dp() } && bar.bottom <= with(compose.density) { 640.dp() })
        assertEquals("Show helpers", compose.onNodeWithTag("helpersBar").fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        compose.onNodeWithTag("helpersBar").performClick(); idle(); val row = compose.onAllNodes(hasTestTag("helperRow"))[0]
        assertEquals("Show its steps", row.fetchSemanticsNode().config[SemanticsActions.OnClick].label); assertTrue(row.fetchSemanticsNode().boundsInRoot.right <= with(compose.density) { 320.dp() })
    }
}

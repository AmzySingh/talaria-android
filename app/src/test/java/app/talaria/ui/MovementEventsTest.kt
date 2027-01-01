package app.talaria.ui

import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.core.app.ApplicationProvider
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.ui.common.JustNow
import app.talaria.ui.common.Movement
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** The small movements in the whole app: what starts them, and what looks like it and doesn't. */
class MovementEventsTest : UiTest() {
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Float>>())
    @Before fun listen() { Movement.seen = { n, at -> seen += n to at }; JustNow.now = { 0 } }
    @After fun tearDown() { Movement.seen = null; JustNow.now = android.os.SystemClock::uptimeMillis; animations(true) }
    private fun animations(on: Boolean) = Settings.Global.putFloat(
        ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (on) 1f else 0f)
    private fun starts(name: String) = seen.toList().count { it == name to 0f }
    /** So often, and each at its end. */
    private fun played(name: String, times: Int) {
        idle(1_000)
        assertEquals(name, times, starts(name))
        assertEquals(1f, seen.toList().lastOrNull { it.first == name }?.second ?: 1f, 0f)
    }

    private fun app(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), toaster: Toaster = Toaster()) {
        h = UiHarness(*agents, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, toaster = toaster) } }
    }
    private fun task(s: FakeHermes.Session): FakeHermes.Run {
        val before = local.runs.size
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "do it", ModelChoice(null, null, null))) }
        until { local.runs.size > before && h.graph.runs.states.value.any { it.runId == local.latestRun().id } }
        return local.latestRun()
    }
    private fun unread(s: FakeHermes.Session) = chatKey("agent-0", s.id) in h.graph.news.value.unread
    private fun open(title: String) {
        until { drawn(title) }
        idle()
        compose.onNodeWithText(title).performClick()
        until { hasTag("composer") }
        idle()
    }
    private fun send(words: String) {
        compose.onNodeWithTag("composer").performTextInput(words)
        compose.onNodeWithTag("send").performClick()
    }

    @Test fun aRowRingsOnceForItsNewAnswer() {
        val s = local.newSession("Garden plan")
        val old = local.newSession("Weekend walks")
        val stopped = local.newSession("Router")
        app()
        h.write { setUnread(chatKey("agent-0", old.id), true) }
        until { hasTag("row-${s.id}") && unread(old) }
        played("ripple", 0)
        task(s).finish(output = "Mint.")
        until { unread(s) && drawn("Finished") }
        played("ripple", 1)
        task(stopped).finish(status = "cancelled", output = "")
        until { unread(stopped) }
        played("ripple", 1)
        compose.runOnUiThread { h.graph.locked.value = true }
        idle()
        task(old).finish(output = "The hill.")
        until { h.graph.runs.trackers.value.isEmpty() }
        idle()
        compose.runOnUiThread { h.graph.locked.value = false }
        played("ripple", 1)
        open("Weekend walks")
        compose.onAllNodes(hasContentDescription("Back to chats"))[0].performClick()
        until { hasTag("newChat") }
        played("ripple", 1)
    }

    @Test fun aWingLandsOnceTheAgentHasTheMessage() {
        local.newSession("Garden plan")
        app()
        open("Garden plan")
        local.runPostDelayMs = 400
        send("Which herbs like shade?")
        until { drawn("Which herbs like shade?") }
        assertFalse("not on the tap", hasTag("sentAt"))
        assertEquals(0, starts("wing"))
        until { hasTag("sentAt") }
        played("wing", 1)
        local.latestRun().finish(output = "Mint.")
        until { drawn("Mint.") && h.graph.runs.trackers.value.isEmpty() }
        played("wing", 1)
        // The answer to the first try is lost: the agent had it already, and nobody saw when.
        local.runPostDelayMs = 0
        local.dropRunPostAfterAdmit.set(1)
        send("And in sun?")
        until { local.runs.size == 2 && h.graph.runs.states.value.any { it.runId == local.latestRun().id } }
        played("wing", 1)
    }

    private fun working(): FakeHermes.Run {
        local.newSession("Servers")
        app()
        open("Servers")
        send("Check")
        until { local.runs.isNotEmpty() && hasTag("liveLine") }
        return local.latestRun()
    }
    @Test fun aTickIsDrawnAsAStepEndsInTheOpenLog() {
        val run = working()
        run.toolStart("a", "terminal", "uptime")
        run.toolDone("a", "terminal", preview = "fine")
        until { drawn("1 step") }
        played("tick", 0)
        compose.onNodeWithTag("logHeader").performClick()
        idle()
        played("tick", 0)
        run.toolStart("b", "terminal", "df -h")
        until { drawn("df -h") }
        run.toolDone("b", "terminal", preview = "fine")
        until { nodes(hasContentDescription("Ran df -h", substring = true)).isNotEmpty() }
        played("tick", 1)
        run.toolStart("c", "read_file", "notes.txt")
        until { drawn("notes.txt") }
        run.toolDone("c", "read_file", error = true, preview = "no such file")
        until { nodes(hasContentDescription("notes.txt, failed", substring = true)).isNotEmpty() }
        played("tick", 1)
        run.toolStart("d", "terminal", "free -m")
        until { drawn("free -m") }
        run.finish(output = "All fine.")
        until(20_000) { drawn("All fine.") && h.graph.runs.trackers.value.isEmpty() }
        played("tick", 1)
    }

    @Test fun anAgentsFilterFillsFromItsMiddle() {
        local.newSession("Garden plan")
        app("Local" to local, "Cloud" to cloud)
        until { hasTag("filter-Cloud") }
        idle()
        played("tint", 0)
        compose.onNodeWithTag("filter-Cloud").performClick()
        compose.onNodeWithTag("filter-Cloud").assertIsSelected()
        played("tint", 1)
        compose.onNodeWithTag("filter-Cloud").performClick()
        played("tint", 1)
        compose.onNodeWithTag("filter-Local").performClick()
        compose.onNodeWithTag("filter-Local").assertIsSelected()
        compose.onNodeWithTag("filter-Cloud").assertIsNotSelected()
        played("tint", 2)
        compose.onNodeWithText("All").performClick()
        played("tint", 2)
    }
    /** Two taps in a row: only the second is tinted, from the first frame. Without a finger, whose own mark would be in the picture. */
    @Test fun theLastFilterLosesItsTintAtOnce() {
        local.newSession("Garden plan")
        app("Local" to local, "Cloud" to cloud)
        until { hasTag("filter-Cloud") }
        idle()
        val rest = chip("Local")
        press("Cloud")
        idle()
        val full = chip("Cloud")
        compose.mainClock.autoAdvance = false
        press("Local")
        pass(32)
        assertTrue("it spreads", chip("Local") != rest)
        assertTrue(chip("Cloud") != full)
        press("Cloud")
        pass(32)
        assertEquals("no tint left", rest, chip("Local"))
        assertTrue("not all of it yet", chip("Cloud") != full)
        pass(300)
        assertEquals("as it always was", full, chip("Cloud"))
        compose.mainClock.autoAdvance = true
    }
    private fun press(name: String) = compose.onNodeWithTag("filter-$name").performSemanticsAction(SemanticsActions.OnClick)
    private fun pass(ms: Long) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun chip(name: String) = compose.onNodeWithTag("filter-$name").captureToImage()
        .let { i -> IntArray(i.width * i.height).also { i.readPixels(it) }.toList() }

    private fun save() {
        compose.onNodeWithTag("answerMore").performScrollTo().performClick()
        until { hasTag("pin") }
        idle()
        compose.onNodeWithTag("pin").performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun aSavedAnswerHasItsBookmarkOnce() {
        local.newSession("Backup").also { s -> with(local) { s.addMessage(msg("user", "Where?")); s.addMessage(msg("assistant", "On the blue drive.")) } }
        app()
        open("Backup")
        until { drawn("On the blue drive.") }
        save()
        until { has("Add details") }
        played("Bookmark", 1)
        compose.onNodeWithTag("copyAnswer").performClick()
        until { has("Copied") }
        played("Paper", 1)
        played("Bookmark", 1)
    }

    @Test fun aSecondTapOnSaveIsNoNews() {
        local.newSession("Backup").also { s -> with(local) { s.addMessage(msg("user", "Where?")); s.addMessage(msg("assistant", "On the blue drive.")) } }
        val toaster = Toaster()
        app(toaster = toaster)
        open("Backup")
        until { drawn("On the blue drive.") }
        save()
        until { starts("Bookmark") == 1 }
        val first = toaster.pending?.id
        save()
        until { toaster.pending?.id != first }
        played("Bookmark", 1)
    }

    @Test fun withAnimationsRemovedNothingMoves() {
        animations(false)
        val s = local.newSession("Garden plan")
        app("Local" to local, "Cloud" to cloud)
        until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("filter-Local").performClick()
        compose.onNodeWithTag("filter-Local").assertIsSelected()
        task(s).finish(output = "Mint.")
        until { unread(s) }
        open("Garden plan")
        send("Check")
        // Accepted too: before that the newest task is still the one above, and a step of that one is never shown.
        until { local.runs.size == 2 && h.graph.runs.states.value.any { it.runId == local.latestRun().id } && hasTag("sentAt") && canReach("logHeader") }
        idle() // the chat still scrolls to the new message: a tap before that is over can miss the line
        compose.onNodeWithTag("logHeader").performClick()
        val run = local.latestRun()
        run.toolStart("a", "terminal", "uptime")
        until { drawn("uptime") }
        run.toolDone("a", "terminal", preview = "fine")
        until { hasTag("stepTick") }
        idle()
        assertTrue(seen.toString(), seen.isEmpty())
    }
}

package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.Timing
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Signatures
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** #117: each agent's mark, the same everywhere it is named, and skipped by screen readers. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SignatureTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @After fun tearDown() { local.close(); cloud.close() }

    private fun agent(id: String) = AgentConfig(id, "Agent $id", "http://10.0.0.1:8642", 0xFF5EEAD4)
    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** The marks drawn inside the element tagged [tag]. */
    private fun marksIn(tag: String): List<String> = compose.onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes()
        .mapNotNull { n -> n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.takeIf { it.startsWith("mark-") } }

    @Test fun anAgentKeepsItsMarkAcrossRestartsAndReleases() {
        // Pinned: an id's mark must never change with a new version of the app.
        assertEquals(Mark.Diamond, Signatures.preferred("agent-0"))
        assertEquals(Mark.Triangle, Signatures.preferred("agent-1"))
        assertEquals(Mark.Square, Signatures.preferred("Homelab-id"))
        // Only the id and the order counts: a rename or a new colour keeps the mark.
        val ids = (0 until 20).map { "id-$it" }
        assertEquals(Signatures.of(ids.map(::agent)), Signatures.of(ids.map { agent(it).copy(name = "Renamed", color = 0xFFA5B4FC) }))
    }

    @Test fun twoAgentsOnOnePhoneGetDifferentMarks() {
        val first = "first"
        val clash = generateSequence(0) { it + 1 }.map { "other-$it" }.first { Signatures.preferred(it) == Signatures.preferred(first) }
        val m = Signatures.of(listOf(agent(first), agent(clash)))
        assertEquals("the first keeps the one it wants", Signatures.preferred(first), m[first])
        assertNotEquals("the second takes another", m[first], m[clash])
        // As many agents as marks: all different, whatever their ids want.
        val same = generateSequence(0) { it + 1 }.map { "same-$it" }.filter { Signatures.preferred(it) == Mark.Hexagon }.take(Mark.entries.size).toList()
        assertEquals(Mark.entries.toSet(), Signatures.of(same.map(::agent)).values.toSet())
        // More agents than marks: each still has one.
        assertEquals(12, Signatures.of((0 until 12).map { agent("more-$it") }).size)
    }

    @Test fun addingAnAgentNeverChangesAnotherOnesMark() {
        val three = listOf("a", "b", "c").map(::agent)
        val before = Signatures.of(three)
        val clash = generateSequence(0) { it + 1 }.map { "new-$it" }.first { Signatures.preferred(it) == before.getValue("a") }
        val after = Signatures.of(three + agent(clash))
        before.forEach { (id, mark) -> assertEquals(id, mark, after[id]) }
        assertTrue("the newcomer's is its own", after.getValue(clash) !in before.values)
    }

    @Test fun theSameMarkShowsInTheListThePickerTheNewChatAndTheApproval() {
        val s = local.newSession("Packages", wantedId = "20261214_080000_aaaa01"); val w = cloud.newSession("Weather", wantedId = "20261214_080000_bbbb02")
        h = UiHarness("Homelab" to local, "GPU" to cloud, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Packages") && has("Weather") && h.graph.health.status.value.size == 2 }; idle()
        val homelab = "mark-" + Signatures.of(h.graph.agents.value).getValue("agent-0").name
        val gpu = "mark-" + Signatures.of(h.graph.agents.value).getValue("agent-1").name
        assertNotEquals(homelab, gpu)
        // The chat list: each chat's agent.
        assertEquals(listOf(homelab), marksIn("row-${s.id}"))
        assertEquals(listOf(gpu), marksIn("row-${w.id}"))
        // The new chat: the agent choice, "… is ready", the agent and model pill.
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle()
        assertEquals(listOf(homelab), marksIn("choose-agent-0"))
        assertEquals(listOf(gpu), marksIn("choose-agent-1"))
        assertEquals(listOf(homelab), marksIn("emptyState").distinct())
        assertEquals(listOf(homelab), marksIn("picker"))
        // The agent picker.
        compose.onNodeWithTag("picker").performClick(); until { hasTag("agent-agent-0") }; idle()
        assertEquals(listOf(homelab), marksIn("agent-agent-0"))
        assertEquals(listOf(gpu), marksIn("agent-agent-1"))
        compose.onNodeWithText("Done").performClick(); idle()
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle()
        // The approval card's header.
        compose.onNodeWithText("Packages").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Update everything"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } }
        local.runs.values.last { it.sessionId == s.id }.approval("a1", "sudo apt update", "Update the packages.")
        until { hasTag("approvalCard") }; idle()
        assertEquals(listOf(homelab), marksIn("approvalCard"))
        assertEquals(listOf(homelab), marksIn("picker"))
    }

    /** 0.0.2 (EYES-11): and wherever else an agent is named: no plain dots. */
    @Test fun theSameMarkShowsInTheShareSheetTheAgentsProjectsAndJobs() {
        local.newSession("Packages"); cloud.newSession("Weather")
        h = UiHarness("Local" to local, "Cloud" to cloud, timing = timing); val nav = Navigator(Screen.List)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav) } }
        until { has("Packages") && has("Weather") }; idle()
        val first = listOf("mark-" + Signatures.of(h.graph.agents.value).getValue("agent-0").name); val second = listOf("mark-" + Signatures.of(h.graph.agents.value).getValue("agent-1").name)
        fun both(tag: (String) -> String) { until { hasTag(tag("agent-0")) && hasTag(tag("agent-1")) }; idle(); assertEquals(first, marksIn(tag("agent-0"))); assertEquals(second, marksIn(tag("agent-1"))) }
        fun to(s: Screen) { compose.runOnUiThread { nav.push(s) }; idle() }
        compose.runOnUiThread { h.graph.shared.value = app.talaria.SharedText("A link") }; both { "share-$it" }
        compose.onNodeWithTag("shareMore").performClick(); both { "shareFilter-$it" }
        compose.runOnUiThread { h.graph.shared.value = null }; idle()
        to(Screen.Agents); both { "agentRow-$it" }
        to(Screen.Projects); until { has("New project") && !has("Loading projects") }; compose.onNodeWithText("New project").performClick(); both { "projectAgent-$it" }
        compose.runOnUiThread { h.graph.jobForms.new(null, listOf("agent-0", "agent-1")) }; to(Screen.Jobs()); both { "formAgent-$it" }
    }

    @Test fun screenReadersSkipTheMarkTheNameIsReadInstead() {
        val s = local.newSession("Packages")
        h = UiHarness("Homelab" to local, "GPU" to cloud, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Packages") }; idle()
        val marks = compose.onAllNodes(hasAnyAncestor(hasTestTag("row-${s.id}")), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { n -> n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("mark-") == true }
        assertEquals(1, marks.size)
        val m = marks.single().config
        assertTrue("hidden from screen readers", SemanticsProperties.HideFromAccessibility in m)
        assertTrue("says nothing", SemanticsProperties.ContentDescription !in m && SemanticsProperties.Text !in m)
        // The row says its agent's name and its title; on screen the mark alone says whose it is (0.0.3).
        val row = compose.onNodeWithTag("row-${s.id}").fetchSemanticsNode().config
        assertEquals(listOf("Homelab"), row[SemanticsProperties.ContentDescription])
        assertTrue(row[SemanticsProperties.Text].joinToString(" ") { it.text }.let { "Packages" in it && "Homelab" !in it })
    }

    @Test fun workingChatsWithTheSameTitleNameTheirOwnAgents() {
        val title = "Check the server"
        val gpuName = "The GPU agent with a long display name"
        val first = local.newSession(title, wantedId = "20261219_080000_aaaa01")
        val second = cloud.newSession(title, wantedId = "20261219_080000_bbbb02")
        val firstTag = "row-${first.id}"
        val secondTag = "row-${second.id}"
        h = UiHarness("Homelab" to local, gpuName to cloud, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag(firstTag) && hasTag(secondTag) && h.graph.agents.value.size == 2 }

        compose.runOnUiThread {
            val agents = h.graph.agents.value.associateBy { it.name }
            val runs = h.graph.runs
            val choice = ModelChoice(null, null, null)
            runs.begin(runs.prepare(agents.getValue("Homelab"), first.id, "Check the first server", choice))
            runs.begin(runs.prepare(agents.getValue(gpuName), second.id, "Check the second server", choice))
        }
        until { local.runs.size == 1 && cloud.runs.size == 1 }
        val firstRun = local.latestRun()
        val secondRun = cloud.latestRun()
        firstRun.toolStart("step1", "read_file", "notes.md")

        fun rowShows(tag: String, text: String) =
            compose.onAllNodes(hasTestTag(tag) and hasText(text)).fetchSemanticsNodes().isNotEmpty()
        fun rowText(tag: String) =
            compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        fun childBounds(tag: String, text: String) =
            compose.onNode(hasAnyAncestor(hasTestTag(tag)) and hasText(text), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        /** Which agent it is a working row says to screen readers; on the row itself its mark does (#193). */
        fun agentHeard(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single { it != "Unread" }

        until { rowShows(firstTag, "Working · Reading notes.md") && rowShows(secondTag, "Working · Thinking…") }
        for ((tag, line) in listOf(firstTag to "Working · Reading notes.md", secondTag to "Working · Thinking…")) rowText(tag).let { t ->
            assertEquals(listOf(title, line), listOf(t[0], t[2])); assertTrue("how long: $t", Regex("\\d+:\\d\\d").matches(t[1])); assertEquals(3, t.size)
        }
        assertEquals("Homelab", agentHeard(firstTag)); assertEquals(gpuName, agentHeard(secondTag))

        val row = compose.onNodeWithTag(secondTag).fetchSemanticsNode().config
        assertTrue(SemanticsActions.OnClick in row)
        assertEquals("Chat options", row[SemanticsActions.OnLongClick].label)
        assertEquals(listOf("Archive", "Delete"), row[SemanticsActions.CustomActions].map { it.label })

        // Approval: what it asks, and the time left to answer in the title line.
        firstRun.approval("a1", "echo sample", "Print a sample line.")
        until { rowShows(firstTag, "Needs your approval · Print a sample line.") }
        assertEquals(listOf(title, "up to 5 min", "Needs your approval · Print a sample line."), rowText(firstTag))
        assertTrue(rowShows(secondTag, "Working · Thinking…"))

        // Reconnect while approval is pending: not "Working" (DEC-12), and only as last seen; then back on reconnect.
        local.dropAllConnections()
        local.reachable = false
        until { rowShows(firstTag, "Needed your approval when last seen") }
        assertFalse(rowShows(firstTag, "Working"))
        local.reachable = true
        until(20_000) { rowShows(firstTag, "Needs your approval · Print a sample line.") }
        assertEquals(listOf(title, "up to 5 min", "Needs your approval · Print a sample line."), rowText(firstTag))

        // Question: no limit is known, so how long it waits is beside the title.
        secondRun.clarify("c1", "Which drive?", listOf("NVMe", "HDD"))
        until { rowShows(secondTag, "Has a question · Which drive?") }
        assertEquals(listOf(title, "now", "Has a question · Which drive?"), rowText(secondTag))

        // Finished and not read: how it ended (#193). Read, it is an idle row again; its agent is still heard.
        secondRun.finish(output = "Checked both drives.")
        until(15_000) { rowShows(secondTag, "Finished · Checked both drives.") }
        assertEquals(listOf(title, "now", "Finished · Checked both drives."), rowText(secondTag)); assertEquals(gpuName, agentHeard(secondTag))
        compose.runOnUiThread { h.graph.scope.launch { h.graph.store.setUnread(app.talaria.data.chatKey("agent-1", second.id), false) } }
        until { rowText(secondTag).none { "Finished" in it } }; assertEquals(gpuName, agentHeard(secondTag))
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun workingRowFitsLongAgentNameOnNarrowLargeFontScreen() {
        val title = "Check the storage server layout carefully"
        val gpuName = "The GPU agent with a very long display name"
        val first = local.newSession(title, wantedId = "20261219_081000_aaaa01")
        val second = cloud.newSession(title, wantedId = "20261219_081000_bbbb02")
        val firstTag = "row-${first.id}"
        val secondTag = "row-${second.id}"
        h = UiHarness("Homelab" to local, gpuName to cloud, timing = timing)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                TalariaTheme { TalariaRoot(h.graph) }
            }
        }
        until { hasTag(firstTag) && hasTag(secondTag) && h.graph.agents.value.size == 2 }

        compose.runOnUiThread {
            val agents = h.graph.agents.value.associateBy { it.name }
            val runs = h.graph.runs
            val choice = ModelChoice(null, null, null)
            runs.begin(runs.prepare(agents.getValue("Homelab"), first.id, "First", choice))
            runs.begin(runs.prepare(agents.getValue(gpuName), second.id, "Second", choice))
        }
        until { local.runs.size == 1 && cloud.runs.size == 1 }
        until { listOf(firstTag, secondTag).all { compose.onAllNodes(hasTestTag(it) and hasText("Working · Thinking…")).fetchSemanticsNodes().isNotEmpty() } }

        fun childBounds(tag: String, text: String) =
            compose.onNode(hasAnyAncestor(hasTestTag(tag)) and hasText(text), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        // The long agent name takes no room from the title any more (#193): it is only heard.
        val row = compose.onNodeWithTag(secondTag).fetchSemanticsNode()
        assertTrue(gpuName in row.config[SemanticsProperties.ContentDescription])
        val titleBounds = childBounds(secondTag, title); val time = childBounds(secondTag, row.config[SemanticsProperties.Text][1].text); val line = childBounds(secondTag, "Working · Thinking…")
        assertTrue("title stays visible at 320dp 2x: $titleBounds of ${row.boundsInRoot}", titleBounds.width > row.boundsInRoot.width * 0.5f && titleBounds.right <= time.left)
        assertTrue("nothing runs out of the row: $time $line", time.right <= row.boundsInRoot.right && line.right <= row.boundsInRoot.right && line.top >= titleBounds.bottom)
    }
}

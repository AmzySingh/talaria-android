package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import java.time.OffsetDateTime

/** #110 (13): the scheduled jobs of every agent in one list. Tall, so every card is drawn at once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp-night-xhdpi", application = TestApp::class)
class AllJobsTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun top(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun text(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
    private fun inDays(d: Long) = OffsetDateTime.now().plusDays(d).toString()

    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun open(vararg agents: Pair<String, FakeHermes>, from: String = "agent-0", before: () -> Unit = {}, shown: () -> Boolean = { hasTag("jobList") }) {
        h = UiHarness(*agents)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
        before()
        compose.fromListMenu("Agents")
        compose.onNodeWithTag("jobs-$from").performClick()
        until(cond = shown)
    }

    @Test fun failuresComeFirstThenWhatRunsNextWithEachAgentNamed() {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(2))
        local.addJob("aaaaaaaaaaa2", "Digest", next = inDays(3), extra = buildJsonObject { put("last_run_at", inDays(-1)); put("last_status", "error"); put("last_error", "disk full") })
        // The agent's own time zone; the phone is in another one, a quarter-hour off.
        val report = OffsetDateTime.now(java.time.ZoneOffset.ofHours(9)).plusDays(1).withMinute(0).withSecond(0).withNano(0)
        cloud.addJob("bbbbbbbbbbb1", "Report", next = report.toString())
        cloud.addJob("bbbbbbbbbbb2", "Mail", next = inDays(5), extra = buildJsonObject { put("last_run_at", inDays(-1)); put("last_status", "ok"); put("last_delivery_error", "chat not found") })
        cloud.addJob("bbbbbbbbbbb3", "Old", enabled = false)
        val zone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kathmandu")) // +05:45
        try {
        open("Local" to local, "Cloud" to cloud)
        compose.onNodeWithTag("jobsAll").performClick()
        val order = listOf("agent-0-aaaaaaaaaaa2", "agent-1-bbbbbbbbbbb2", "agent-1-bbbbbbbbbbb1", "agent-0-aaaaaaaaaaa1").map { "allJob-$it" } + "pausedGroup"
        until { order.all(::hasTag) }
        assertEquals("a failed run, a result not delivered, then the soonest, a paused one last", order, order.sortedBy(::top))
        assertTrue("each card names its agent", compose.onAllNodes(hasTestTag("allJob-agent-1-bbbbbbbbbbb1") and hasAnyDescendant(hasText("Cloud · ", substring = true)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        val there = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(report.atZoneSameInstant(java.time.ZoneId.of("Asia/Kathmandu")))
        assertTrue("$there", there.endsWith(":45"))
        assertTrue("in the phone's own time", compose.onAllNodes(hasTestTag("allJob-agent-1-bbbbbbbbbbb1") and hasAnyDescendant(hasText(there, substring = true)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        } finally { java.util.TimeZone.setDefault(zone) }
    }

    /** Review: a job Hermes has put in "error" (it can't be scheduled) is a problem, though no run of it has failed. */
    @Test fun aJobThatCantBeScheduledComesFirst() {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(1))
        cloud.addJob("bbbbbbbbbbb1", "Broken", state = "error", next = null)
        open("Local" to local, "Cloud" to cloud)
        compose.onNodeWithTag("jobsAll").performClick()
        until { hasTag("allJob-agent-0-aaaaaaaaaaa1") && hasTag("allJob-agent-1-bbbbbbbbbbb1") }
        assertTrue(top("allJob-agent-1-bbbbbbbbbbb1") < top("allJob-agent-0-aaaaaaaaaaa1"))
    }

    /** Review: an agent whose address can't be used is said, not left out; and opened from it, All agents is still offered. */
    @Test fun anAgentWithAnUnusableAddressIsSaidToo() {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(2))
        open("Local" to local, "Cloud" to cloud, from = "agent-1", shown = { hasTag("jobsAll") }, before = {
            apart { h.graph.store.updateAgent("agent-1") { it.copy(baseUrl = "not an address") } }
            until { h.graph.agents.value.any { it.baseUrl == "not an address" } }
        })
        compose.onNodeWithTag("jobsAll").performClick()
        until { hasTag("allJob-agent-0-aaaaaaaaaaa1") && hasTag("agentStatus-agent-1") }
        assertTrue(text("agentStatus-agent-1"), "Cloud" in text("agentStatus-agent-1"))
        assertEquals("said politely as it changes", androidx.compose.ui.semantics.LiveRegionMode.Polite,
            compose.onNodeWithTag("agentStatus-agent-1", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
    }

    @Test fun anAgentThatCantBeReachedIsToldApartFromTheOthers() {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(2))
        cloud.addJob("bbbbbbbbbbb1", "Report", next = inDays(1))
        cloud.close() // unreachable from the start
        open("Local" to local, "Cloud" to cloud)
        compose.onNodeWithTag("jobsAll").performClick()
        until { hasTag("allJob-agent-0-aaaaaaaaaaa1") && hasTag("agentStatus-agent-1") && "Can't reach" in text("agentStatus-agent-1") && hasTag("jobsChecked") }
        assertTrue(text("agentStatus-agent-1").contains("Cloud"))
        assertFalse("the healthy one is only counted, with when it was read", hasTag("agentStatus-agent-0")); assertTrue(text("jobsChecked"), "checked" in text("jobsChecked")); assertEquals("1 on", text("jobsCounts"))
        assertTrue("the unreachable one first", top("agentStatus-agent-1") < top("jobsCounts"))
        assertFalse("nothing of Cloud's is made up", hasTag("allJob-agent-1-bbbbbbbbbbb1"))
    }

    @Test fun oneAgentNeedsNoChoice() {
        local.addJob("aaaaaaaaaaa1", "Backup")
        open("Local" to local)
        until { has("Backup") }
        assertFalse(hasTag("jobsAll"))
    }

    @Test fun theChoiceIsBigEnoughAndSaysWhichIsOn() {
        open("Local" to local, "Cloud" to cloud)
        val all = compose.onNodeWithTag("jobsAll", useUnmergedTree = true)
        assertTrue(all.fetchSemanticsNode().boundsInRoot.height >= 48 * 2f) // xhdpi: 2 px per dp
        chosen(all, false); all.performClick(); until { has("No agent has scheduled jobs.") }
        chosen(compose.onNodeWithTag("jobsAll", useUnmergedTree = true), true)
        chosen(compose.onNodeWithTag("jobsOne", useUnmergedTree = true), false)
    }

    /** Review 3: one agent has no jobs, the other couldn't be read: that's not "no agent has scheduled jobs". */
    @Test fun noJobsIsntSaidWhileAnAgentWasntRead() {
        open("Local" to local, "Cloud" to cloud, before = {
            apart { h.graph.store.updateAgent("agent-1") { it.copy(baseUrl = "not an address") } }
            until { h.graph.agents.value.any { it.baseUrl == "not an address" } }
        })
        compose.onNodeWithTag("jobsAll").performClick()
        until { hasTag("agentStatus-agent-1") && h.graph.jobs("agent-0")?.readAt != null }; compose.waitForIdle()
        assertFalse(has("No agent has scheduled jobs."))
    }

    // ---- #151: direct Scheduled entry from Chats ----

    @Test fun scheduledFromChatsOpensAllAgentsDirectlyAfterOneLookAtEach() {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(2))
        cloud.addJob("bbbbbbbbbbb1", "Digest", next = inDays(1), extra = buildJsonObject {
            put("last_run_at", inDays(-1)); put("last_status", "error"); put("last_error", "disk full")
        })
        h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") && h.graph.health.status.value.size == 2 && has("1 failed") }
        compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle()

        // #197: one look at each agent's jobs as the app opens, for "1 failed"; nothing polls while on Chats.
        for (f in listOf(local, cloud)) assertEquals("one look", 1, f.requests.count { it.path == "/api/jobs" })

        val entry = compose.onNodeWithTag("openScheduled")
        entry.assertIsDisplayed()
        val entryBounds = entry.getBoundsInRoot()
        assertTrue("Scheduled touch target >= 48dp: $entryBounds",
            (entryBounds.right - entryBounds.left).value >= 48f && (entryBounds.bottom - entryBounds.top).value >= 48f)
        assertEquals(Role.Button, entry.fetchSemanticsNode().config[SemanticsProperties.Role])

        // One tap opens JobsScreen on All agents.
        entry.performClick()
        until { hasTag("allJob-agent-0-aaaaaaaaaaa1") && hasTag("allJob-agent-1-bbbbbbbbbbb1") }
        chosen(compose.onNodeWithTag("jobsAll", useUnmergedTree = true), true)
        assertTrue("failures still come first", top("allJob-agent-1-bbbbbbbbbbb1") < top("allJob-agent-0-aaaaaaaaaaa1"))
        assertTrue("exact run times preserved", has("next tomorrow "))

        // Narrowing to one agent and returning to All agents works cleanly.
        compose.onNodeWithTag("jobsAgent-agent-0").performClick()
        until { hasTag("job-aaaaaaaaaaa1") && !hasTag("allJob-agent-1-bbbbbbbbbbb1") }
        chosen(compose.onNodeWithTag("jobsAgent-agent-0", useUnmergedTree = true), true)
        compose.onNodeWithTag("jobsAll").performClick()
        until { hasTag("allJob-agent-1-bbbbbbbbbbb1") }

        // Run now confirmation safeguard stays intact.
        compose.openJob("aaaaaaaaaaa1"); compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick()
        until { has("Run “Backup” now?") }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue("Cancel sends nothing", local.jobActions.isEmpty())
    }

    @Test fun scheduledFromChatsWithOneAgentOpensThatAgentCleanly() {
        local.addJob("aaaaaaaaaaa1", "Morning check", next = inDays(1))
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") && h.graph.health.status.value.size == 1 }
        compose.onNodeWithTag("openScheduled").performClick()
        until { hasTag("job-aaaaaaaaaaa1") }
        assertFalse("single agent needs no All agents chip", hasTag("jobsAll"))
        assertTrue(has("Morning check") && has("next tomorrow "))
    }

    @Test fun perAgentEntryFromAgentSheetStillOpensFocusedOnThatAgent() {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(2))
        cloud.addJob("bbbbbbbbbbb1", "Report", next = inDays(1))
        h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("filter-Cloud") && h.graph.health.status.value.size == 2 }

        compose.onNodeWithTag("filter-Cloud").performClick(); until { hasTag("agentDetails") }; compose.onNodeWithTag("agentDetails").performClick()
        until { has("Scheduled jobs") }
        compose.onNodeWithText("Scheduled jobs").performClick()
        until { hasTag("job-bbbbbbbbbbb1") }

        chosen(compose.onNodeWithTag("jobsOne", useUnmergedTree = true), true)
        chosen(compose.onNodeWithTag("jobsAll", useUnmergedTree = true), false)
        assertFalse("Local's job is not shown when focused on Cloud", hasTag("job-aaaaaaaaaaa1"))
    }

    private fun checkNarrowScheduledLayout(scale: Float) {
        local.addJob("aaaaaaaaaaa1", "Backup", next = inDays(2))
        cloud.addJob("bbbbbbbbbbb1", "Digest", next = inDays(1))
        h = UiHarness("Homelab Agent" to local, "AtomGPU Agent" to cloud)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
                TalariaTheme { TalariaRoot(h.graph) }
            }
        }
        until { hasTag("openScheduled") && hasTag("openSearch") }
        val header = compose.onNodeWithText("Chats").getBoundsInRoot()
        assertTrue("scale $scale Chats header fits 320dp: $header", header.left.value >= 0f && header.right.value <= 320.5f)
        val sched = compose.onNodeWithTag("openScheduled").getBoundsInRoot()
        val search = compose.onNodeWithTag("openSearch").getBoundsInRoot()
        assertTrue("scale $scale scheduled fits 320dp and >=48dp: $sched",
            sched.left.value >= 0f && sched.right.value <= 320.5f &&
                (sched.right - sched.left).value >= 48f && (sched.bottom - sched.top).value >= 48f)
        assertTrue("scale $scale search is whole: $search",
            search.left.value >= 0f && search.right.value <= 320.5f && (search.right - search.left).value >= 48f)
        val overlapX = sched.left.value < search.right.value && search.left.value < sched.right.value
        val overlapY = sched.top.value < search.bottom.value && search.top.value < sched.bottom.value
        assertFalse("scale $scale search and Scheduled must not overlap ($search vs $sched)", overlapX && overlapY)
        assertTrue("one look at most", listOf(local, cloud).all { f -> f.requests.count { it.path == "/api/jobs" } <= 1 })

        // Tapping Scheduled opens Jobs with a usable jobs list viewport.
        compose.onNodeWithTag("openScheduled").performClick()
        until { hasTag("jobList") && hasTag("allJob-agent-1-bbbbbbbbbbb1") }
        val listBounds = compose.onNodeWithTag("jobList").getBoundsInRoot()
        assertTrue("scale $scale resulting Jobs list has usable height: $listBounds", (listBounds.bottom - listBounds.top).value >= 250f)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun scheduledEntryFitsNarrowScreenAt15xText() = checkNarrowScheduledLayout(1.5f)

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun scheduledEntryFitsNarrowScreenAt20xText() = checkNarrowScheduledLayout(2.0f)

    /** #151 B2: three very long agent names at 320x640 / 2x text must not squeeze the jobs list out of view. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun longAgentNamesAtNarrowLargeTextKeepJobsListVisibleAndFiltersReachable() {
        val third = FakeHermes()
        try {
            val base = "Production operations ".repeat(5)
            val nameA = "${base}Alpha"
            val nameB = "${base}Beta"
            val nameC = "${base}Gamma"
            local.addJob("aaaaaaaaaaa1", "Alpha backup", next = inDays(1))
            cloud.addJob("bbbbbbbbbbb1", "Beta digest", next = inDays(2))
            third.addJob("ccccccccccc1", "Gamma audit", next = inDays(3))
            h = UiHarness(nameA to local, nameB to cloud, nameC to third)
            compose.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 2.0f)) {
                    TalariaTheme { TalariaRoot(h.graph) }
                }
            }
            until { hasTag("openScheduled") }
            compose.onNodeWithTag("openScheduled").performClick()
            until {
                hasTag("jobList") &&
                    h.graph.jobs("agent-0")?.jobs?.isNotEmpty() == true &&
                    h.graph.jobs("agent-1")?.jobs?.isNotEmpty() == true &&
                    h.graph.jobs("agent-2")?.jobs?.isNotEmpty() == true
            }

            // Jobs list retains substantial usable height instead of collapsing under wrapping filter chips.
            val listBounds = compose.onNodeWithTag("jobList").getBoundsInRoot()
            assertTrue("jobList keeps >= 250dp height with long agent names at 2x text: $listBounds",
                (listBounds.bottom - listBounds.top).value >= 250f)

            // A job is reachable and interactive.
            compose.onNodeWithTag("jobList").performScrollToNode(hasTestTag("allJob-agent-0-aaaaaaaaaaa1"))
            compose.openJob("aaaaaaaaaaa1")
            compose.onNodeWithTag("run-aaaaaaaaaaa1").performScrollTo().performClick()
            until { has("Run “Alpha backup” now?") }
            compose.onNodeWithText("Cancel").performClick()
            compose.waitForIdle()

            // Every filter chip keeps >= 48dp touch height, preserves full spoken agent name, and is reachable/selectable.
            for ((idx, expectedName) in listOf(nameA, nameB, nameC).withIndex()) {
                val tag = "jobsAgent-agent-$idx"
                compose.onNodeWithTag(tag).performScrollTo()
                val bounds = compose.onNodeWithTag(tag).getBoundsInRoot()
                assertTrue("$tag touch height >= 48dp: $bounds", (bounds.bottom - bounds.top).value >= 48f)
                val spoken = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
                assertEquals("full spoken name preserved for $tag", expectedName, spoken)
                compose.onNodeWithTag(tag).performClick()
                compose.waitForIdle()
                chosen(compose.onNodeWithTag(tag, useUnmergedTree = true), true)
            }
            compose.onNodeWithTag("jobsAll").performScrollTo().performClick()
            compose.waitForIdle()
            chosen(compose.onNodeWithTag("jobsAll", useUnmergedTree = true), true)
        } finally {
            third.close()
        }
    }

    /** #151 B2: many ordinary agents at 320x640 / 2x text must not grow vertically and hide the jobs list. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun manyAgentsKeepJobsListVisibleAndAllFiltersReachable() {
        val extras = List(6) { FakeHermes() }
        try {
            val allFakes = listOf(local, cloud) + extras
            allFakes.forEachIndexed { i, fake ->
                fake.addJob("job${i.toString().padStart(9, '0')}", "Job $i", next = inDays((i + 1).toLong()))
            }
            val pairs = allFakes.mapIndexed { i, fake -> "Agent ${i + 1}" to fake }.toTypedArray()
            h = UiHarness(*pairs)
            compose.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 2.0f)) {
                    TalariaTheme { TalariaRoot(h.graph) }
                }
            }
            until { hasTag("openScheduled") }
            compose.onNodeWithTag("openScheduled").performClick()
            until { hasTag("jobList") }

            val listBounds = compose.onNodeWithTag("jobList").getBoundsInRoot()
            assertTrue("jobList keeps >= 250dp height with 8 agents at 2x text: $listBounds",
                (listBounds.bottom - listBounds.top).value >= 250f)

            // Reach the last agent filter chip and filter to its job.
            compose.onNodeWithTag("jobsAgent-agent-7").performScrollTo().performClick()
            until { hasTag("job-job000000007") }
            chosen(compose.onNodeWithTag("jobsAgent-agent-7", useUnmergedTree = true), true)
        } finally {
            extras.forEach { it.close() }
        }
    }
}

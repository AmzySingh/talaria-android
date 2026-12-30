package app.talaria.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config
import java.time.OffsetDateTime

/** 1.12.3 (OUT-3, OUT-8, OUT-11): Scheduled, two lines a job. Tall, so every row is drawn. */
@Config(qualifiers = "w390dp-h1600dp-night-xhdpi")
class JobRowsTest : UiTest() {
    @get:Rule override val compose = createComposeRule()

    private fun nodes(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes()
    private fun top(t: String) = nodes(t).single().boundsInRoot.top
    private fun text(t: String) = nodes(t).single().config[SemanticsProperties.Text].joinToString { it.text }
    private fun layout(t: String) = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { nodes(t).single().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
    private fun order(vararg ids: String) { val tags = ids.map { "name-$it" }; until { tags.all(::hasTag) }; assertEquals(tags, tags.sortedBy(::top)) }
    private fun inDays(d: Long) = OffsetDateTime.now().plusDays(d).toString()
    private fun ran(status: String?, delivery: String? = null) = buildJsonObject { put("last_run_at", OffsetDateTime.now().minusMinutes(1).toString()); put("last_status", status); delivery?.let { put("last_delivery_error", it) } }

    private val a = "aaaaaaaaaaa1"; private val b = "aaaaaaaaaaa2"; private val c = "aaaaaaaaaaa3"; private val d = "aaaaaaaaaaa4"; private val e = "aaaaaaaaaaa5"; private val f = "aaaaaaaaaaa6"
    private fun open(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), agent: String? = "agent-0", scale: Float = 1f) {
        h = UiHarness(*agents)
        compose.setContent {
            val x = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(x.density, scale)) { TalariaTheme { TalariaRoot(h.graph, nav = Navigator(Screen.Jobs(agent))) } }
        }
        until { hasTag("jobList") && h.graph.agents.value.all { h.graph.jobs(it.id)?.readAt != null } }; compose.waitForIdle()
    }
    private fun refresh() { val m = h.graph.agents.value.map { h.graph.jobs(it.id)!! }; val before = m.map { it.readAt }; compose.onNodeWithContentDescription("Refresh").performClick(); until { m.zip(before).all { (x, at) -> x.readAt != at && !x.loading } }; compose.waitForIdle() }
    /** The agent's list read again without the owner asking for it, as on coming back to the app. */
    private fun answerComes(agent: String = "agent-0") { val m = h.graph.jobs(agent)!!; val at = m.readAt; compose.runOnUiThread { m.load() }; until { m.readAt != at && !m.loading }; compose.waitForIdle() }

    private fun six(on: FakeHermes = local) {
        on.addJob(a, "Digest", next = inDays(1), extra = ran("ok")); on.addJob(b, "Backup", next = inDays(3), extra = ran("error"))
        on.addJob(c, "Tidy-up", enabled = false); on.addJob(d, "Old backup", enabled = false, next = inDays(4), extra = ran("error"))
        on.addJob(e, "Mail", next = inDays(5), extra = ran("ok", "chat not found")); on.addJob(f, "Broken", state = "error", next = null)
    }

    /** One agent's list says what went wrong first, as the list of all agents did; a paused job that failed isn't put away. */
    @Test fun whatWentWrongIsFirstInOneAgentsListToo() {
        six(); open(); order(b, d, e, f, a)
        assertFalse("the paused one is in the closed group", hasTag("name-$c")); assertEquals("Paused (1)", text("pausedGroupName")); assertTrue(top("pausedGroup") > top("name-$a"))
        assertEquals("4 failed · 1 on · 1 paused", text("jobsCounts")); assertTrue(text("jobsChecked").matches(Regex("checked \\d\\d:\\d\\d")))
        compose.onNodeWithTag("pausedGroup").assertHeightIsAtLeast(48.dp).performClick(); compose.waitForIdle(); order(b, d, e, f, a, c)
        compose.onNodeWithTag("pausedGroup").performClick(); compose.waitForIdle(); assertFalse(hasTag("name-$c"))
    }
    @Test fun andAmongAllAgents() {
        six(); cloud.addJob("bbbbbbbbbbb1", "Report", next = inDays(2)); open("Local" to local, "Cloud" to cloud, agent = null); order(b, d, e, f, a, "bbbbbbbbbbb1")
        assertEquals("4 failed · 2 on · 1 paused", text("jobsCounts")); assertTrue(text("when-$b"), text("when-$b").startsWith("Local · Every day 09:00"))
        assertFalse("nothing to say of an agent that was read", hasTag("agentStatus-agent-0"))
    }

    /** The word says it, and the colour only agrees: red for anything wrong, never green. */
    @Test fun howItIsDoingIsAWord() {
        six(); local.addJob("aaaaaaaaaaa7", "New"); local.addJob("aaaaaaaaaaa8", "Again", extra = buildJsonObject { put("live_execution", buildJsonObject { put("id", "x") }); put("last_run_at", OffsetDateTime.now().toString()); put("last_status", "error") })
        open(); until { hasTag("state-$a") }
        fun colour(id: String) = layout("state-$id").layoutInput.style.color
        for ((id, word) in listOf(b to "Failed ", d to "Failed ", e to "Not delivered ", f to "Can't be scheduled", "aaaaaaaaaaa8" to "Failed ")) { assertTrue(text("state-$id"), text("state-$id").startsWith(word)); assertEquals(T.fail, colour(id)) }
        assertTrue(text("state-$a").startsWith("Worked ")); assertEquals(T.ok, colour(a)); assertEquals("Not run yet", text("state-aaaaaaaaaaa7")); assertNotEquals(T.ok, colour("aaaaaaaaaaa7"))
        assertTrue("it runs again: said beside that", text("when-aaaaaaaaaaa8").endsWith("running now")); assertTrue("paused, and it failed", text("when-$d").endsWith("paused"))
        for (id in listOf(b, d, e)) assertTrue("asking why is there without opening it", hasTag("ask-$id"))
    }

    /** As Hermes v1.0.0 leaves them: the job's own record says that the run before worked; only the newest row says what came of the last one. */
    @Test fun aRunCutOffOrMissedIsSaidAndNotPutAway() {
        fun row(status: String, error: String) = buildJsonObject {
            put("last_run_at", OffsetDateTime.now().minusDays(1).toString()); put("last_status", "ok")
            put("latest_execution", buildJsonObject { put("id", "x"); put("status", status); put("claimed_at", OffsetDateTime.now().minusMinutes(5).toString()); put("finished_at", OffsetDateTime.now().minusMinutes(1).toString()); put("error", error) })
        }
        local.addJob(a, "Digest", next = inDays(1), enabled = false, extra = row("unknown", "Scheduler restarted.")); local.addJob(b, "Backup", next = inDays(3), enabled = false, extra = row("missed", "missed ×1")); local.addJob(c, "Mail", next = inDays(2), extra = ran("ok"))
        open(); order(a, c, b); assertFalse("neither is in the closed group", hasTag("pausedGroup")); assertEquals("1 failed · 1 on · 1 paused", text("jobsCounts"))
        assertTrue(text("state-$a"), text("state-$a").startsWith("Result unknown ")); assertEquals(T.fail, layout("state-$a").layoutInput.style.color); assertTrue(hasTag("ask-$a"))
        assertTrue(text("state-$b"), text("state-$b").startsWith("Missed ")); assertTrue(text("when-$b").endsWith("paused")); assertNotEquals(T.ok, layout("state-$b").layoutInput.style.color); assertNotEquals(T.fail, layout("state-$b").layoutInput.style.color)
        compose.openJob(a); assertEquals("Scheduler restarted.", text("error-$a"))
    }

    /** A tap only opens it: nothing is run, paused or deleted by that, twice neither. Delete still asks. */
    @Test fun aTapOpensAllThatCanBeDone() {
        local.addJob(a, "Digest", next = inDays(1), extra = buildJsonObject { ran("ok").forEach { (k, v) -> put(k, v) }; put("prompt", "Sum up the news."); put("latest_execution", buildJsonObject { put("id", "e"); put("status", "completed"); put("started_at", OffsetDateTime.now().toString()) }) })
        open(); until { hasTag("open-$a") }
        val all = listOf("instructions", "lastRun", "pause", "run", "edit", "delete").map { "$it-$a" }
        assertTrue(all.none(::hasTag))
        val row = compose.onNodeWithTag("open-$a").assertHeightIsAtLeast(48.dp).fetchSemanticsNode().config
        assertEquals(Role.Button, row[SemanticsProperties.Role]); assertEquals("Collapsed", row[SemanticsProperties.StateDescription]); assertTrue("what the tap does", !row[SemanticsActions.OnClick].label.isNullOrBlank())
        assertEquals("heard as one", listOf("Digest", text("state-$a"), text("when-$a")), row[SemanticsProperties.Text].map { it.text })
        compose.onNodeWithTag("open-$a").performClick(); compose.waitForIdle(); assertEquals(emptyList<String>(), all.filterNot(::hasTag))
        assertEquals("Expanded", compose.onNodeWithTag("open-$a").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        compose.onNodeWithTag("delete-$a").performClick(); until { has("Delete this job?") }; compose.onNodeWithText("Cancel").performClick(); compose.waitForIdle()
        twoTapsAtOnce(compose.onNodeWithTag("open-$a")); twoTapsAtOnce(compose.onNodeWithTag("open-$a"))
        assertTrue(local.requests.none { it.path.startsWith("/api/jobs") && it.method != "GET" })
    }

    @Test fun aPausedJobStaysWhereItIsUntilARefresh() {
        listOf(a, b, c).forEachIndexed { i, id -> local.addJob(id, "Job $i", next = inDays(i + 1L)) }
        open(); order(a, b, c); compose.openJob(a); compose.onNodeWithTag("pause-$a").performClick()
        until { hasTag("resume-$a") && has("Paused “Job 0”") }; order(a, b, c); assertEquals("Paused", text("state-$a")); assertFalse(hasTag("pausedGroup"))
        answerComes(); order(a, b, c); assertFalse(hasTag("pausedGroup"))
        refresh(); assertFalse(hasTag("name-$a")); assertEquals("Paused (1)", text("pausedGroupName"))
    }
    @Test fun aResumedJobStaysInTheOpenGroup() {
        local.addJob(a, "First", next = inDays(1), enabled = false); local.addJob(b, "Second", next = inDays(2)); local.addJob(c, "Third", next = inDays(3), enabled = false)
        open(); compose.openJob(a); order(b, a, c); compose.onNodeWithTag("resume-$a").performScrollTo().performClick()
        until { hasTag("pause-$a") && has("Resumed “First”") }; order(b, a, c); answerComes(); order(b, a, c)
        compose.onNodeWithTag("pausedGroup").performClick(); compose.waitForIdle(); assertTrue("not put away with the paused ones", hasTag("name-$a")); assertFalse(hasTag("name-$c"))
        refresh(); order(a, b)
    }
    /** Only after the agent said yes: a pause that didn't happen isn't said to have. */
    @Test fun nothingIsSaidToBePausedThatIsnt() {
        local.addJob(a, "Digest", next = inDays(1)); open(); compose.openJob(a); local.jobActionDropsRequest.set(1)
        compose.onNodeWithTag("pause-$a").performClick(); until { local.requests.any { it.path.endsWith("/pause") } && h.graph.jobs("agent-0")!!.busy(a) == null }; compose.waitForIdle()
        assertFalse(has("Paused “Digest”")); assertNotEquals("Paused", text("state-$a"))
    }
    /** Another agent's answer that comes late, and the screen turned round. */
    @Test fun itHoldsWithTwoAgentsAndThroughATurn() {
        local.addJob(a, "One", next = inDays(1)); local.addJob(b, "Three", next = inDays(3)); cloud.addJob("bbbbbbbbbbb1", "Two", next = inDays(2)); cloud.addJob("bbbbbbbbbbb2", "Four", next = inDays(4))
        h = UiHarness("Local" to local, "Cloud" to cloud); val turned = StateRestorationTester(compose)
        turned.setContent { TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, null) {} } }
        val all = arrayOf(a, "bbbbbbbbbbb1", b, "bbbbbbbbbbb2"); order(*all); until { h.graph.agents.value.none { h.graph.jobs(it.id)!!.loading } }; compose.waitForIdle()
        compose.openJob(a); compose.onNodeWithTag("pause-$a").performClick(); until { hasTag("resume-$a") }
        cloud.setJob("bbbbbbbbbbb2", ran("error")); answerComes("agent-1"); order(*all)
        turned.emulateSavedInstanceStateRestore(); until { hasTag("name-$a") }; order(*all); assertTrue("still open", hasTag("resume-$a"))
        answerComes(); order(*all); refresh(); order("bbbbbbbbbbb2", "bbbbbbbbbbb1", b)
    }

    @Test fun oneClockUnlessTheyDiffer() {
        val zone = java.util.TimeZone.getDefault(); java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Etc/GMT"))
        try {
            val day = java.time.LocalDate.now().plusDays(3); val name = java.time.format.DateTimeFormatter.ofPattern("EEE").format(day)
            local.addJob(a, "Backup", "55 15 * * *", next = "${day}T15:55:00+00:00"); local.addJob(b, "Digest", "0 8 * * *", next = "${day}T08:00:00-01:00")
            open(); until { hasTag("when-$a") }
            assertEquals("Every day 15:55 · next $name 15:55", text("when-$a")); assertEquals("Every day 08:00 (agent's time) · next $name 09:00 your time", text("when-$b"))
            compose.openJob(a); compose.openJob(b); assertEquals("Every day at 15:55", text("schedule-$a")); assertEquals("Next: $name 15:55", text("next-$a"))
            assertEquals("Every day at 08:00 (agent's time)", text("schedule-$b")); assertEquals("Next: $name 09:00 your time", text("next-$b"))
        } finally { java.util.TimeZone.setDefault(zone) }
    }

    /** The name and how it is doing are both whole: below each other where they don't fit beside. */
    private fun whole(scale: Float, width: Int) {
        local.addJob(a, "Nightly backup check", extra = ran("error")); local.addJob(b, "Morning digest", extra = ran("ok", "chat not found")); local.addJob(c, "Tidy", state = "error", next = null)
        open(scale = scale)
        for (id in listOf(a, b, c)) for (t in listOf("name-$id", "state-$id", "when-$id")) {
            compose.onNodeWithTag("jobList", useUnmergedTree = true).performScrollToNode(hasTestTag(t)); val l = layout(t); val r = nodes(t).single().boundsInRoot
            assertFalse("$t is cut", l.didOverflowHeight || (0 until l.lineCount).any { l.isLineEllipsized(it) || l.getLineRight(it) - l.getLineLeft(it) > l.size.width + 1.5f }); assertTrue("$t $r", r.left >= 0 && r.right <= width * 2)
        }
        compose.onNodeWithTag("jobList").performScrollToNode(hasTestTag("ask-$a")); compose.onNodeWithTag("ask-$a").assertHeightIsAtLeast(48.dp)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrowAndHuge() = whole(2f, 320)
    @Test @Config(qualifiers = "w640dp-h320dp-night-xhdpi") fun onItsSideAndHuge() = whole(2f, 640)

    /** What a job wrote is one tap away: its agent's results, and Back to the same job. */
    @Test fun jobResultsAreOpenedFromAJobThatHasRun() {
        fun result(on: FakeHermes, id: String) = with(on) {
            newSession("Digest", id).also { s ->
                s.source = "cron"; s.addMessage(msg("user", "Sum up.")); s.addMessage(msg("assistant", "All there."))
                s.lastActive = System.currentTimeMillis() / 1000.0 - 60; s.endedAt = s.lastActive; s.endReason = "cron_complete"
            }
        }
        result(local, "mine"); result(cloud, "theirs")
        local.addJob(a, "Digest", next = inDays(1), extra = ran("ok")); local.addJob(b, "New one", next = inDays(2))
        local.addJob(c, "Clean up", next = inDays(3), extra = buildJsonObject { ran("ok").forEach { (k, v) -> put(k, v) }; put("no_agent", true); put("script", "clean.py") })
        open("Local" to local, "Cloud" to cloud, agent = null)
        for (id in listOf(a, b, c)) compose.openJob(id)
        assertFalse("nothing to read before its first run", hasTag("results-$b")); assertFalse("a script leaves no chat", hasTag("results-$c"))
        assertEquals("Job results", compose.onNodeWithTag("results-$a").fetchSemanticsNode().config[SemanticsProperties.Text].single().text)
        assertTrue("above what changes the job", top("results-$a") < top("pause-$a"))
        compose.onNodeWithTag("results-$a").assertHeightIsAtLeast(48.dp).performClick(); until { hasTag("other-mine") }; compose.waitForIdle()
        assertTrue(has("Job results")); assertFalse("only its own agent's", hasTag("other-theirs")); chosen(compose.onNodeWithTag("filter-Local"), true)
        compose.onNodeWithContentDescription("Back").performClick(); until { hasTag("jobList") }; compose.waitForIdle()
        assertTrue("the same job is still open", hasTag("results-$a")); assertTrue("nothing was done to it", local.jobActions.isEmpty())
    }
    @Test @Config(qualifiers = "w320dp-h1600dp-night-xhdpi") fun andInLargeTextOnANarrowPhone() {
        local.addJob(a, "Digest", next = inDays(1), extra = ran("ok")); open(scale = 2f); compose.openJob(a)
        val at = compose.onNodeWithTag("results-$a").fetchSemanticsNode().boundsInRoot
        assertTrue("$at", at.left >= 0 && at.right <= 640 && at.bottom <= top("pause-$a"))
    }
}

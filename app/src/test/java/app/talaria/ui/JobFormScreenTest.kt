package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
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

/** §5.8 (#159): a job made, changed and deleted from the Scheduled screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class JobFormScreenTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private val id = "aaaaaaaaaaa1"
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun node(t: String) = compose.onNodeWithTag(t)
    private fun text(t: String) = node(t).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text ?: node(t).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
    private fun tap(t: String) { node(t).performScrollTo().performClick(); compose.waitForIdle() }
    private fun say(word: String) { compose.onNodeWithText(word).performClick(); compose.waitForIdle() }
    private fun type(t: String, words: String) { node(t).performScrollTo().performTextReplacement(words); compose.waitForIdle() }
    private fun writes(on: FakeHermes = local) = on.requests.filter { it.path.startsWith("/api/jobs") && it.method != "GET" }

    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; compose.waitForIdle() }

    private fun toJobs() {
        until { hasTag("newChat") }
        compose.fromListMenu("Agents")
        node("jobs-agent-0").performScrollTo().performClick()
    }
    private fun open(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        toJobs(); until { hasTag("newJob") }
    }
    private fun card(t: String) { until { hasTag("jobList") }; compose.openJob(t.substringAfter('-')); node(t).performScrollTo().performClick(); compose.waitForIdle() }
    private fun fill() { node("newJob").performClick(); type("jobName", "Disk check"); type("jobPrompt", "Check the free space on every disk.") }

    @Test fun aNewJobIsMadeOnceAndShowsInTheList() {
        open(); node("newJob").performClick()
        node("saveJob").performScrollTo().assertIsNotEnabled(); assertEquals("Give it a name.", text("jobMissing"))
        type("jobName", "Disk check"); assertEquals("Say what it should do.", text("jobMissing")); type("jobPrompt", "Check the free space on every disk.")
        type("jobTime", "0730")
        assertEquals("In the list: Every day at 07:30 (agent's time)", text("jobWhenWords")); assertTrue(text("jobClock"), text("jobClock").contains("Local's own clock"))
        assertTrue(text("jobResult"), text("jobResult").contains("saved in a file on Local's computer") && text("jobResult").contains("isn't sent to you"))
        node("jobName").performScrollTo(); compose.onRoot().captureRoboImage("../docs/screenshots/38-new-job.png")
        node("saveJob").performScrollTo().assertIsEnabled(); twoTapsAtOnce(node("saveJob"))
        until { hasTag("jobList") && has("Every day 07:30") }
        assertEquals("""{"name":"Disk check","prompt":"Check the free space on every disk.","schedule":"30 7 * * *"}""", writes().single().body)
        assertEquals("POST", writes().single().method)
    }

    @Test fun withSeveralAgentsOneIsChosen() {
        open("Local" to local, "Cloud" to cloud); node("jobsAll").performClick(); until { hasTag("newJob") }; fill()
        assertEquals("Choose the agent it runs on.", text("jobMissing")); node("saveJob").performScrollTo().assertIsNotEnabled()
        tap("formAgent-agent-1"); chosen(node("formAgent-agent-1"), true); chosen(node("formAgent-agent-0"), false)
        tap("when-Weekdays"); tap("saveJob"); until { hasTag("allJob-agent-1-" + (cloud.jobs.firstOrNull()?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content) }
        assertEquals(1, writes(cloud).size); assertTrue(writes(local).isEmpty())
    }

    @Test fun anEditSendsOnlyWhatWasChanged() {
        local.addJob(id, "Backup report", "30 2 * * 1-5", extra = buildJsonObject { put("deliver", "telegram:123"); put("timezone", "Asia/Tokyo") })
        open(); card("edit-$id")
        assertEquals("Backup report", text("jobName")); assertEquals("do it", text("jobPrompt")); chosen(node("when-Weekdays"), true); assertEquals("02:30", text("jobTime"))
        assertTrue(text("jobClock").contains("Asia/Tokyo")); assertTrue(text("jobResult"), text("jobResult").contains("(telegram)") && text("jobResult").contains("doesn't change"))
        assertEquals("Nothing is changed yet.", text("jobMissing")); node("saveJob").performScrollTo().assertIsNotEnabled()
        type("jobTime", "03:15"); tap("saveJob"); until { hasTag("jobList") && has("Weekdays at 03:15 (Asia/Tokyo)") }
        assertEquals("""{"schedule":"15 3 * * 1-5"}""", writes().single().body); assertEquals("PATCH", writes().single().method)
    }

    @Test fun aScheduleTheAppDoesntKnowIsShownAsHermesWroteIt() {
        local.addJob(id, "Fortnight", "0 9 1-7,15-21 * *"); open(); card("edit-$id")
        chosen(node("when-Custom"), true); assertEquals("0 9 1-7,15-21 * *", text("jobCustom"))
        type("jobName", "Fortnightly"); tap("saveJob"); until { hasTag("jobList") && has("Fortnightly") }
        assertEquals("""{"name":"Fortnightly"}""", writes().single().body)
    }

    @Test fun aJobChangedMeanwhileIsNotWrittenOver() {
        local.addJob(id, "Backup report"); open(); card("edit-$id"); type("jobName", "Mine")
        local.setJob(id, buildJsonObject { put("name", "Theirs") }); tap("saveJob"); until { hasTag("jobProblem") }
        assertTrue(text("jobProblem"), text("jobProblem").contains("was changed on Local since you opened it")); assertTrue(writes().isEmpty())
        assertEquals("what was typed is still there", "Mine", text("jobName")); node("saveJob").performScrollTo().assertIsNotEnabled()
        tap("jobReopen"); assertEquals("Theirs", text("jobName")); type("jobName", "Agreed"); tap("saveJob"); until { hasTag("jobList") && has("Agreed") }; assertEquals(1, writes().size)
    }

    @Test fun backAsksOnlyWhenSomethingWouldBeLost() {
        open(); node("newJob").performClick(); compose.onNodeWithContentDescription("Back").performClick(); until { hasTag("jobList") }
        fill(); compose.onNodeWithContentDescription("Back").performClick(); assertTrue(has("Discard this job?"))
        say("Keep writing"); assertEquals("Disk check", text("jobName"))
        back(); say("Discard"); until { hasTag("jobList") }
        node("newJob").performClick(); assertEquals("", text("jobName")); assertTrue(writes().isEmpty())
    }

    @Test fun aFailedSaveKeepsWhatWasTypedAndSaysWhyPlainly() {
        open(); fill(); tap("when-Custom"); type("jobCustom", "whenever"); tap("saveJob"); until { hasTag("jobProblem") }
        assertTrue(text("jobProblem"), text("jobProblem").contains("doesn't understand when it should run")); assertEquals("whenever", text("jobCustom")); assertEquals("Disk check", text("jobName"))
        local.reachable = false; type("jobCustom", "every 45m"); assertFalse("put right: the reason goes", hasTag("jobProblem")); tap("saveJob"); until { hasTag("jobProblem") }
        assertEquals("Couldn't reach Local. Nothing was sent.", text("jobProblem")); assertEquals("every 45m", text("jobCustom"))
        local.reachable = true; tap("saveJob"); until { hasTag("jobList") && has("Every 45 minutes") }
    }

    /** No answer, and nothing in the list: it says so, shows the list, and doesn't invite a second one. */
    @Test fun aLostCreateShowsTheListAndHoldsTheNextOneBack() {
        open(); fill(); local.jobActionDropsRequest.set(1); tap("saveJob"); until { has("may or may not have been made") }
        say("OK"); assertTrue(hasTag("jobList")); node("newJob").performClick()
        assertEquals("Disk check", text("jobName")); assertTrue(text("jobMayExist").contains("may already have been made")); assertTrue(hasTag("jobHeld"))
        node("saveJob").performScrollTo().assertIsNotEnabled(); assertEquals(1, writes().size)
    }

    /** With several agents: it names the one it went to, and can't be moved to another. */
    @Test fun aLostCreateStaysWithItsAgent() {
        open("Local" to local, "Cloud" to cloud); node("jobsAll").performClick(); until { hasTag("newJob") }; fill(); tap("formAgent-agent-0"); local.jobActionDropsRequest.set(1); tap("saveJob"); until { has("may or may not have been made") }
        say("OK"); node("newJob").performClick(); compose.waitForIdle()
        assertTrue(text("jobMayExist"), text("jobMayExist").contains("made on Local")); assertFalse(hasTag("formAgent-agent-1")); assertTrue(hasTag("jobHeld")); node("saveJob").performScrollTo().assertIsNotEnabled()
        assertTrue(writes(cloud).isEmpty()); assertEquals(1, writes(local).size)
    }

    @Test fun theSameJobTwiceIsAskedAbout() {
        local.addJob(id, "Disk check", next = java.time.LocalDateTime.of(2030, 1, 2, 9, 0).atZone(java.time.ZoneId.systemDefault()).toOffsetDateTime().toString(), extra = buildJsonObject { put("prompt", "Check the free space on every disk.") }); open(); fill(); tap("saveJob")
        until { has("Make it a second time?") }; assertTrue(has("Local already has “Disk check” (Every day at 09:00). If you make this one too, both run.")); assertTrue(writes().isEmpty()); say("Cancel"); assertEquals("Disk check", text("jobName"))
        local.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused") }); tap("saveJob"); until { has("Make it a second time?") }; assertTrue(has("It's paused") && !has("both run")); say("Cancel")
        local.addJob("aaaaaaaaaaa2", "Disk check", extra = buildJsonObject { put("prompt", "Check the free space on every disk.") }); tap("saveJob"); until { has("Make it a second time?") }; assertTrue(has("already has 2 like it") && has("it runs as well")); say("Cancel")
        tap("saveJob"); until { has("Make it a second time?") }; say("Make another"); until { hasTag("jobList") }; assertEquals(1, writes().size)
    }

    @Test fun deleteAsksByNameAndIsSentOnce() {
        local.addJob(id, "Backup report", extra = buildJsonObject { put("live_execution", buildJsonObject { put("id", "x"); put("status", "running") }); put("manual_run_at", "2030-01-02T09:00:00+00:00") }); open(); card("delete-$id")
        assertTrue(has("“Backup report” and the results saved for it on Local's computer are deleted for good.") && has("that run is stopped") && has("A run of it is waiting, and won't start.") && has("This can't be undone.")); say("Cancel"); assertTrue(writes().isEmpty())
        card("delete-$id"); compose.onNode(hasText("Delete") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        until { hasTag("noJobs") }; assertEquals("DELETE" to "/api/jobs/$id", writes().single().let { it.method to it.path })
    }

    /** Nothing is said that saving won't do; and a job whose failures go elsewhere says so. */
    @Test fun anEditSaysOnlyWhatIsTrueOfTheJob() {
        local.addJob(id, "Backup report", extra = buildJsonObject { put("schedule", buildJsonObject { put("kind", "interval"); put("minutes", 120); put("display", "every 120m") }); put("deliver", "local"); put("failure_deliver", "telegram:1") })
        open(); card("edit-$id"); assertFalse("its time stays as it is", hasTag("jobClock")); assertTrue(text("jobResult"), text("jobResult").contains("Only a failure is sent on, as set on Local (telegram)"))
        type("jobHours", "3"); assertEquals("Counted from when you save it.", text("jobClock"))
    }

    @Test fun aFinishedJobCanOnlyBeDeleted() {
        local.addJob(id, "One-off", enabled = false, state = "completed", next = null); open(); compose.openJob(id)
        assertTrue(hasTag("delete-$id")); for (t in listOf("edit", "pause", "resume", "run")) assertFalse(t, hasTag("$t-$id"))
    }

    @Test fun aSkillComesFromTheAgentsOwnList() {
        local.skills = listOf("disk-report" to "Disk usage across hosts", "news" to "Reads the news"); open(); fill()
        assertTrue("not asked for until wanted", local.requests("GET", "/v1/skills").isEmpty())
        tap("addSkill"); until { hasTag("skill-news") }; tap("skill-disk-report"); assertTrue(hasTag("noSkill-disk-report"))
        tap("saveJob"); until { hasTag("jobList") }; assertTrue(writes().single().body, writes().single().body.contains(""""skills":["disk-report"]"""))
    }
    @Test fun withoutAListOfSkillsTheJobIsStillMade() {
        local.skillsStatus = 500; open(); fill(); tap("addSkill"); until { hasTag("skillsNone") && text("skillsNone").contains("couldn't list its skills") }
        tap("saveJob"); until { hasTag("jobList") }; assertEquals(1, writes().size)
    }

    /** The phone builds its screens again (a new text size), or a task's notice leads away: Scheduled still has it. */
    @Test fun whatIsTypedOutlivesTheScreen() {
        val restore = StateRestorationTester(compose); h = UiHarness("Local" to local)
        restore.setContent { TalariaTheme { TalariaRoot(h.graph) } }; toJobs(); until { hasTag("newJob") }; fill(); tap("when-Once"); tap("day1"); val day = text("jobDay")
        restore.emulateSavedInstanceStateRestore(); if (!hasTag("jobForm")) { toJobs(); until { hasTag("jobForm") } }
        assertEquals("Disk check", text("jobName")); assertEquals(day, text("jobDay"))
    }

    @Test @Config(qualifiers = "w320dp-h480dp-night-xhdpi")
    fun everythingIsReachedOnASmallPhoneWithLargeText() {
        local.addJob(id, "Backup report"); open(fontScale = 2f)
        compose.openJob(id); for (t in listOf("edit-$id", "delete-$id")) { node(t).performScrollTo(); node(t).assertHeightIsAtLeast(48.dp) }
        compose.onNodeWithTag("jobList").performScrollToNode(hasTestTag("newJob")); node("newJob").assertHeightIsAtLeast(48.dp); fill()
        tap("when-Once"); for (t in listOf("when-Daily", "when-Custom", "day-1", "day7", "jobTime", "addSkill", "saveJob")) {
            val b = node(t).performScrollTo().fetchSemanticsNode().boundsInRoot; assertTrue("$t $b", b.left >= 0 && b.right <= 640 && b.width > 0); if (!t.startsWith("job")) node(t).assertHeightIsAtLeast(48.dp)
        }
        compose.onRoot().captureRoboImage("../docs/screenshots/39-new-job-large.png")
        tap("saveJob"); until { hasTag("jobList") }; assertEquals(1, writes().size)
    }
}

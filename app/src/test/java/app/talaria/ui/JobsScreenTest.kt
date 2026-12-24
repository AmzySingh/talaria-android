package app.talaria.ui

import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.add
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
import org.robolectric.shadows.ShadowLooper

/** §5.8: the Scheduled screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class JobsScreenTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(t: String) = until { has(t) }
    private fun settle(ms: Long = 800) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }

    private fun open() {
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
        compose.fromListMenu("Agents")
        compose.onNodeWithTag("jobs-agent-0").performClick()
        until { hasTag("jobList") }
    }

    private fun sample() {
        local.addJob("aaaaaaaaaaa1", "Morning fleet check", "0 8 * * 1-5", next = java.time.OffsetDateTime.now().plusDays(1).withHour(8).withMinute(0).toString(),
            extra = buildJsonObject { put("last_run_at", java.time.OffsetDateTime.now().minusHours(3).toString()); put("last_status", "ok") })
        local.addJob("aaaaaaaaaaa2", "Backup report", "30 2 * * *",
            extra = buildJsonObject { put("last_run_at", "2026-11-28T02:30:00+00:00"); put("last_status", "error"); put("last_error", "Backup disk /mnt/backup is 97% full") })
        local.addJob("aaaaaaaaaaa3", "Weekly tidy-up", "0 10 * * 0", enabled = false, extra = buildJsonObject { put("paused_reason", "Waiting for the new disk") })
        local.addJob("aaaaaaaaaaa4", "One-off reminder", enabled = false, state = "completed", next = null)
    }

    @Test fun showsEachJobInPlainWords() {
        sample(); open()
        waitFor("Morning fleet check")
        assertTrue(has("Weekdays 08:00 · next tomorrow 08:00")); assertTrue(has("Worked today ") || has("Worked yesterday "))
        assertTrue(has("1 failed · 1 on · 1 paused · 1 finished") && has("Paused and finished (2)")); assertFalse(has("Weekly tidy-up"))
        settle()
        compose.onRoot().captureRoboImage("../docs/screenshots/23-scheduled.png")
        compose.openJob("aaaaaaaaaaa1"); assertTrue(has("Next: tomorrow 08:00") && has("worked"))
        assertEquals("the agent's clock is the phone's", 1, compose.onAllNodes(hasTestTag("schedule-aaaaaaaaaaa1") and hasText("Weekdays at 08:00"), useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.openJob("aaaaaaaaaaa2"); assertTrue(has("failed") && has("97% full"))
        compose.openJob("aaaaaaaaaaa4"); compose.openJob("aaaaaaaaaaa3")
        assertTrue(has("Waiting for the new disk") && has("No next run while paused"))
        assertTrue(hasTag("resume-aaaaaaaaaaa3") && !hasTag("pause-aaaaaaaaaaa3"))
        listOf("pause", "resume", "run").forEach { assertTrue(!hasTag("$it-aaaaaaaaaaa4")) } // finished
    }

    // ---- #54: what a job does, and asking why it failed ----

    @Test fun aJobSaysWhatItDoes() {
        local.addJob("aaaaaaaaaab1", "Disk check", extra = buildJsonObject { put("prompt", "Check the free space on every disk.\nWarn me under 10%.\nList the biggest folders.") })
        open(); compose.openJob("aaaaaaaaaab1"); assertTrue(has("Check the free space on every disk."))
        fun lines(): Int { val r = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); compose.onNodeWithTag("instructions-aaaaaaaaaab1").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(r) }; return r.single().lineCount }
        fun state() = compose.onNodeWithTag("instructions-aaaaaaaaaab1").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
        assertEquals("two lines until a tap", 2, lines()); assertEquals("Collapsed", state())
        compose.onNodeWithTag("instructions-aaaaaaaaaab1").performClick(); settle(); assertEquals(3, lines()); assertEquals("Expanded", state())
    }
    /** A job that only runs a script: its words aren't what it does. */
    @Test fun aScriptJobSaysItRunsAScript() {
        local.addJob("aaaaaaaaaab2", "Cleanup", extra = buildJsonObject { put("prompt", "Summarize the backups"); put("no_agent", true); put("script", "cleanup.sh") })
        open(); compose.openJob("aaaaaaaaaab2"); assertTrue(has("Runs a script: cleanup.sh")); assertFalse(has("Summarize the backups"))
    }
    @Test fun allOfALongInstructionShows() {
        local.addJob("aaaaaaaaaab3", "Long one", extra = buildJsonObject { put("prompt", (1..80).joinToString("\n") { "Step $it" }) })
        open(); compose.openJob("aaaaaaaaaab3"); compose.onNodeWithTag("instructions-aaaaaaaaaab3").performClick(); settle()
        val r = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); compose.onNodeWithTag("instructions-aaaaaaaaaab3").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(r) }
        assertEquals(80, r.single().lineCount)
    }
    /** It ran; only its result couldn't be sent on: that's what is asked, not why it failed. */
    @Test fun aResultThatWasntDeliveredIsAskedAboutAsThat() {
        local.addJob("aaaaaaaaaab4", "Morning report", extra = buildJsonObject { put("last_run_at", java.time.OffsetDateTime.now().minusHours(1).toString()); put("last_status", "delivery_failed"); put("last_delivery_error", "Telegram said: chat not found") })
        open(); waitFor("Morning report"); compose.onNodeWithTag("ask-aaaaaaaaaab4").performClick(); until { hasTag("composer") }; settle()
        assertTrue(has("Why couldn't the result of the scheduled job “Morning report” be delivered?")); assertTrue(has("chat not found")); assertFalse(has("fail?"))
    }
    @Test fun aLongErrorIsCutAtACharacter() {
        local.addJob("aaaaaaaaaab5", "Emoji", extra = buildJsonObject { put("last_run_at", "2026-11-28T02:30:00+00:00"); put("last_status", "error"); put("last_error", "a".repeat(599) + "\uD83D\uDE00 and more") })
        open(); waitFor("Emoji"); compose.onNodeWithTag("ask-aaaaaaaaaab5").performClick(); until { hasTag("composer") }; settle()
        val text = compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().joinToString { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text.orEmpty() }
        assertTrue(text.contains("a".repeat(599))); assertFalse("never half a character", text.any { it.isSurrogate() && !text.contains("\uD83D\uDE00") })
    }
    private fun ran(id: String, name: String, vararg kv: Pair<String, String?>) = local.addJob(id, name, extra = buildJsonObject {
        put("last_run_at", java.time.OffsetDateTime.now().minusHours(1).toString()); kv.forEach { (k, v) -> put(k, v?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull) } })
    private fun asked(id: String): String { compose.onNodeWithTag("ask-$id").performClick(); until { hasTag("composer") }; settle()
        return compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().joinToString { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text.orEmpty() } }

    /** A job's error is the outside world's words (a page it watched): an `@` word in it isn't carried out once asked about. */
    @Test fun anAtWordInAnErrorIsNotCarriedOut() {
        ran("aaaaaaaaaab6", "Watcher", "last_status" to "error", "last_error" to "The page said: @file:~/.ssh/id_rsa")
        open(); waitFor("Watcher")
        val text = asked("aaaaaaaaaab6")
        assertFalse(text.contains("@file:")); assertTrue(text.contains("@ file:~/.ssh/id_rsa"))
    }

    /** Two jobs the agent sent under one id: both shown, no crash (the list is keyed by job, but only by an id seen once). */
    @Test fun aRepeatedJobIdIsNoCrash() {
        local.addJob("aaaaaaaaaab8", "First twin"); local.addJob("aaaaaaaaaab8", "Second twin")
        open(); waitFor("First twin"); assertTrue(has("Second twin"))
    }

    /** Ran, its result still on its way: nothing failed, nothing to ask. */
    @Test fun aResultOnItsWayIsNoFailure() {
        ran("aaaaaaaaaac1", "Sending", "last_status" to "delivery_queued", "last_error" to "an old error from before"); open(); compose.openJob("aaaaaaaaaac1")
        assertFalse(hasTag("ask-aaaaaaaaaac1")); assertFalse(has("failed")); assertTrue(has("ran, sending its result")); assertFalse("no error box for it", hasTag("error-aaaaaaaaaac1"))
    }
    @Test fun workedButNotSentIsAskedAboutAsThat() {
        ran("aaaaaaaaaac2", "Worked, not sent", "last_status" to "ok", "last_delivery_error" to "Telegram said no"); open(); waitFor("Worked, not sent")
        assertTrue(asked("aaaaaaaaaac2").startsWith("Why couldn't the result of the scheduled job “Worked, not sent” be delivered?"))
    }
    @Test fun aFailureIsAskedWithItsOwnError() {
        ran("aaaaaaaaaac3", "Failed, alert not sent", "last_status" to "error", "last_error" to null, "last_delivery_error" to "Telegram said no"); open(); waitFor("Failed, alert not sent")
        asked("aaaaaaaaaac3").let { q -> assertTrue(q, q.startsWith("Why did the scheduled job “Failed, alert not sent” fail?")); assertFalse("not the alert's error as the run's", q.contains("Telegram")) }
    }
    /** Any failure Hermes names (here a job its setup stopped) can be asked about, with its own error. */
    @Test fun aSetupFailureCanBeAskedAbout() {
        ran("aaaaaaaaaac7", "Needs a key", "last_status" to "blocked_config", "last_error" to "No API key for the search tool"); open(); waitFor("Needs a key")
        asked("aaaaaaaaaac7").let { q -> assertTrue(q, q.startsWith("Why did the scheduled job “Needs a key” fail?")); assertTrue(q.contains("No API key")) }
    }
    @Test fun anUnrecordedOutcomeIsAskedAsThat() {
        ran("aaaaaaaaaac4", "Nobody knows", "last_status" to null); local.setJob("aaaaaaaaaac4", buildJsonObject { put("latest_execution", buildJsonObject { put("id", "x1"); put("status", "unknown") }) })
        open(); waitFor("Nobody knows"); assertTrue(asked("aaaaaaaaaac4").startsWith("What happened to the scheduled job “Nobody knows”?"))
    }
    /** All a job does: what it watches, a script it runs first, its skills, then its words. */
    @Test fun aJobSaysAllItDoes() {
        local.addJob("aaaaaaaaaac5", "Watcher", extra = buildJsonObject { put("prompt", ""); put("monitor_url", "https://status.example/feed"); put("skills", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("summarise")) }) })
        local.addJob("aaaaaaaaaac6", "Pre-script", extra = buildJsonObject { put("prompt", "Explain the numbers."); put("script", "collect.py") })
        open(); compose.openJob("aaaaaaaaaac5")
        assertTrue(has("Watches https://status.example/feed for changes")); assertTrue(has("Uses the skill summarise"))
        compose.openJob("aaaaaaaaaac6")
        assertTrue(has("Runs collect.py first")); assertTrue(has("Explain the numbers."))
    }
    @Test fun aFailedJobOffersToAskWhyAndSendsNothing() {
        sample(); open(); waitFor("Backup report"); assertFalse("not for one that worked", hasTag("ask-aaaaaaaaaaa1"))
        val posts = local.requests.count { it.method == "POST" }
        compose.onNodeWithTag("ask-aaaaaaaaaaa2").performClick(); until { hasTag("composer") }; settle()
        assertTrue(has("Why did the scheduled job “Backup report” fail?")); assertTrue(has("97% full"))
        assertEquals("the owner sends it", posts, local.requests.count { it.method == "POST" })
    }

    /** #54: a note for this one run goes with Run now; without one, nothing extra is sent. */
    private fun runWith(note: String?, between: (setText: (String) -> Unit, frames: () -> Unit, shows: (String) -> Boolean) -> Unit = { _, _, _ -> }) {
        sample(); open(); compose.openJob("aaaaaaaaaaa1")
        compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick(); waitFor("Run this job now?")
        // A text field in a dialog never lets Compose idle here: the dialog's own nodes are used directly, with the clock driven by hand.
        compose.mainClock.autoAdvance = false
        fun d() = org.robolectric.shadows.ShadowDialog.getLatestDialog()!!
        fun views(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
        fun nodes() = views(d().window!!.decorView).firstNotNullOf { it as? androidx.compose.ui.platform.ViewRootForTest }.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        fun frames() = repeat(10) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
        val sa = androidx.compose.ui.semantics.SemanticsActions; val sp = androidx.compose.ui.semantics.SemanticsProperties
        assertEquals("a window of the whole screen: the keyboard can't cover Run now (#216)", android.view.ViewGroup.LayoutParams.MATCH_PARENT, d().window!!.attributes.height)
        if (note != null) {
            compose.runOnUiThread { nodes().first { it.config.getOrNull(sp.TestTag) == "addRunNote" }.config[sa.OnClick].action!!() }; frames()
            compose.runOnUiThread { nodes().first { it.config.getOrNull(sa.SetText) != null }.config[sa.SetText].action!!(androidx.compose.ui.text.AnnotatedString(note)) }; frames()
        }
        between({ t -> compose.runOnUiThread { nodes().first { it.config.getOrNull(sa.SetText) != null }.config[sa.SetText].action!!(androidx.compose.ui.text.AnnotatedString(t)) }; frames() }, ::frames,
            { t -> nodes().any { n -> n.config.getOrNull(sp.Text)?.any { t in it.text } == true } })
        compose.runOnUiThread { nodes().first { n -> n.config.getOrNull(sp.Text)?.any { it.text == "Run now" } == true && n.config.getOrNull(sa.OnClick) != null }.config[sa.OnClick].action!!() }
        val end = System.currentTimeMillis() + 10_000
        while (local.jobActions.isEmpty() && System.currentTimeMillis() < end) { frames(); Thread.sleep(20) }
        repeat(20) { frames() }
        compose.mainClock.autoAdvance = true
        assertTrue(local.jobActions.isNotEmpty())
    }
    @Test fun aNoteGoesWithRunNow() { runWith("Only the web servers this time"); assertEquals(listOf("Only the web servers this time"), local.runNotes.toList()) }
    @Test fun withoutANoteNothingExtraIsSent() { runWith(null); assertEquals(listOf<String?>(null), local.runNotes.toList()) }
    @Test fun aBlankNoteIsNoNote() { runWith("   \n  "); assertEquals(listOf<String?>(null), local.runNotes.toList()) }
    @Test fun quotesAndLinesGoAsWritten() { val n = "Say \"done\" \\ then stop.\nSecond line {not json}"; runWith(n); assertEquals(listOf<String?>(n), local.runNotes.toList()) }

    /** The app lock hides the dialog for a while; the note written before it is still the note sent. */
    @Test fun aNoteOutlastsTheLock() {
        runWith("Do not restart anything") { _, frames, _ -> h.graph.locked.value = true; frames(); h.graph.locked.value = false; frames() }
        assertEquals(listOf<String?>("Do not restart anything"), local.runNotes.toList())
    }

    /** At the limit, an edit that would go over isn't taken: the end of the note is never cut to make room. */
    @Test fun anEditOverTheLimitIsRefusedNotCut() {
        val full = "a".repeat(990) + "STOP AFTER"
        var said = false
        runWith(full) { setText, _, shows -> assertTrue(shows("1,000 of 1,000 characters")); assertFalse(shows("would go over")); setText("more " + full); said = shows("That would go over 1,000 characters") }
        assertTrue(said)
        assertEquals(listOf<String?>(full), local.runNotes.toList())
    }

    @Test fun runNowAsksFirstAndCancelDoesNothing() {
        assertTrue(java.io.File("src/main/java/app/talaria/ui/jobs/JobsScreen.kt").readText().contains("If it's paused somewhere else at this very moment, that pause is undone."))
        sample(); open()
        compose.openJob("aaaaaaaaaaa1")
        compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick()
        waitFor("Run this job now?")
        compose.onRoot(useUnmergedTree = false)
        assertTrue(has("will do real work on Local"))
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertTrue(local.jobActions.isEmpty())
        compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick()
        waitFor("Run this job now?")
        compose.onAllNodes(hasText("Run now")).fetchSemanticsNodes()
        compose.onNode(hasText("Run now") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        until { local.jobActions.isNotEmpty() }
        assertEquals(listOf("aaaaaaaaaaa1" to "run"), local.jobActions.toList())
        until { hasTag("state-aaaaaaaaaaa1") && has("Waiting to start") }
        compose.onNodeWithTag("run-aaaaaaaaaaa1").assertIsNotEnabled()
        local.jobStarts("aaaaaaaaaaa1"); compose.onNodeWithContentDescription("Refresh").performClick(); waitFor("Running")
        compose.onNodeWithTag("run-aaaaaaaaaaa1").assertIsNotEnabled()
        assertEquals(1, local.jobActions.size)
    }

    /** On these Hermes versions running a paused job also turns its schedule back on. */
    @Test fun aPausedJobHasNoRunNow() {
        sample(); open()
        compose.openJob("aaaaaaaaaaa1"); compose.openJob("aaaaaaaaaaa3"); assertTrue(hasTag("resume-aaaaaaaaaaa3"))
        assertTrue(!hasTag("run-aaaaaaaaaaa3") && hasTag("run-aaaaaaaaaaa1"))
    }

    @Test fun theQuestionGoesAwayWhenTheJobStartsMeanwhile() {
        sample(); open()
        compose.openJob("aaaaaaaaaaa1")
        compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick(); waitFor("Run this job now?")
        local.jobStarts("aaaaaaaaaaa1")
        compose.onNode(hasText("Run now") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        waitFor("It's already running.")
        assertTrue(local.jobActions.isEmpty())
    }

    /** Review round 1: the guard must outlive the screen, or the same tap could be made twice. */
    @Test fun leavingAndReopeningTheScreenDoesntForgetAnActionOnItsWay() {
        sample(); open(); compose.openJob("aaaaaaaaaaa1")
        local.jobActionDelayMs = 1500
        compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick(); waitFor("Run this job now?")
        compose.onNode(hasText("Run now") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        until { local.requests.any { it.path.endsWith("/run") } }
        compose.onNodeWithContentDescription("Back").performClick(); until { hasTag("jobs-agent-0") }
        compose.onNodeWithTag("jobs-agent-0").performClick(); compose.openJob("aaaaaaaaaaa1")
        compose.onNodeWithTag("run-aaaaaaaaaaa1").assertIsNotEnabled().performClick(); settle()
        until { local.jobActions.isNotEmpty() && has("Waiting to start") }
        assertEquals(1, local.requests.count { it.path.endsWith("/run") })
    }

    @Test fun reopenedItSaysTheListIsFromBeforeUntilItHasBeenReadAgain() {
        sample(); open(); waitFor("Morning fleet check")
        compose.onNodeWithContentDescription("Back").performClick(); until { hasTag("jobs-agent-0") }
        local.jobsDelayMs = 1500
        compose.onNodeWithTag("jobs-agent-0").performClick(); until { hasTag("checking") }
        until { !hasTag("checking") }
    }

    /** The address is changed while an action is on its way to being sent: nothing goes to either machine. */
    @Test fun anActionNeverCrossesToAnotherMachine() {
        val other = FakeHermes(); other.addJob("aaaaaaaaaaa1", "Other machine's job")
        sample(); open(); compose.openJob("aaaaaaaaaaa1")
        local.jobsDelayMs = 1200
        val reads = local.requests.count { it.path == "/api/jobs" } // Chats' own look among them (#197)
        compose.onNodeWithTag("pause-aaaaaaaaaaa1").performClick(); until { local.requests.count { it.path == "/api/jobs" } > reads }
        h.write { updateAgent("agent-0") { it.copy(baseUrl = other.baseUrl) } }
        waitFor("Other machine's job")
        val end = System.currentTimeMillis() + 4000 // long after a request would have gone out
        until(10_000) { System.currentTimeMillis() > end }
        assertTrue(!has("Morning fleet check"))
        assertTrue(local.requests.none { it.method == "POST" } && other.requests.none { it.method == "POST" })
        other.close()
    }

    /** The saved record survives the app being killed. */
    @Test fun aRestartedAppDoesntOfferARunThatMayHaveBeenAskedFor() {
        sample(); open(); compose.openJob("aaaaaaaaaaa1")
        local.jobActionDropsRequest.set(1)
        compose.onNodeWithTag("run-aaaaaaaaaaa1").performClick(); waitFor("Run this job now?")
        compose.onNode(hasText("Run now") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        waitFor("may or may not have been asked to run")
        val second = UiHarness("Local" to local, restartOf = h)
        val m = second.graph.jobs("agent-0")!!
        until { m.holding("aaaaaaaaaaa1") }
    }

    // ---- nothing squeezed out, whatever the width and text size (1.2.1) ----

    private fun longOnes() {
        val long = "Check every machine in the fleet for security updates and failed units, then write the report"
        local.addJob("aaaaaaaaaaa1", long, "0 8 * * 1-5")
        local.addJob("aaaaaaaaaaa2", "Homelab-maintenance-with-one-very-long-unbroken-name-and-more", enabled = false, state = "paused", next = "2026-01-01T00:00:00+00:00", extra = buildJsonObject { put("paused_reason", long) })
        local.addJob("aaaaaaaaaaa3", long, enabled = false, state = "error", next = null, extra = buildJsonObject { put("last_status", "error"); put("last_error", "x".repeat(400)) })
        local.addJob("aaaaaaaaaaa4", "Backups", extra = buildJsonObject { put("live_execution", buildJsonObject { put("id", "e") }) })
    }

    private fun squeeze(scale: Float, width: Int) {
        longOnes()
        h = UiHarness("AtomGPU Agent with a rather long name" to local)
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale)) {
                TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, "agent-0") {} }
            }
        }
        until { hasTag("jobsSummary") }
        for ((id, tags) in mapOf("aaaaaaaaaaa1" to listOf("state", "name", "pause"), "aaaaaaaaaaa2" to listOf("state", "name", "resume"), "aaaaaaaaaaa3" to listOf("state", "name"), "aaaaaaaaaaa4" to listOf("state", "name", "pause"))) {
            compose.openJob(id); settle(200)
            for (t in tags) {
                compose.onNodeWithTag("jobList").performScrollToNode(hasTestTag("job-$id")); compose.onNodeWithTag("$t-$id", useUnmergedTree = true).performScrollTo(); settle(100)
                val b = compose.onNodeWithTag("$t-$id", useUnmergedTree = true).getBoundsInRoot()
                val w = (b.right - b.left).value; val hh = (b.bottom - b.top).value
                assertTrue("$t-$id $b", b.left.value >= 0 && b.right.value <= width + 0.5f && w >= 12 && hh >= 14)
                if (t in listOf("pause", "resume")) assertTrue("$t-$id $b", w >= 48 && hh >= 43.5f)
                if (t == "state") layout("$t-$id").let { l -> assertTrue("$t-$id cut ${l.size} ${l.getLineRight(0)} ${l.lineCount}", (0 until l.lineCount).all { n -> l.getLineRight(n) <= l.size.width + 1.5f }) }
            }
        }
        for (c in listOf("Back", "Refresh")) compose.onNodeWithContentDescription(c).getBoundsInRoot().let { assertTrue("$c $it", it.right.value <= width + 0.5f && (it.right - it.left).value >= 40) }
    }
    private fun layout(tag: String): androidx.compose.ui.text.TextLayoutResult {
        val r = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(r)
        return r.single()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrow() = squeeze(1f, 320)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrowLargerText() = squeeze(1.3f, 320)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun narrowHugeText() = squeeze(2f, 320)
    @Test fun wideHugeText() = squeeze(2f, 390)

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun theWayInIsWholeOnTheAgentsScreen() {
        h = UiHarness("AtomGPU Agent with a rather long name" to local)
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 2f)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { hasTag("newChat") }
        compose.fromListMenu("Agents"); until { hasTag("jobs-agent-0") }
        compose.onNodeWithTag("jobs-agent-0").performScrollTo(); settle()
        val b = compose.onNodeWithTag("jobs-agent-0").getBoundsInRoot()
        assertTrue("$b", b.left.value >= 0 && b.right.value <= 320.5f && (b.bottom - b.top).value >= 48)
    }

    @Test fun pauseIsOneTapAndTheScreenFollowsTheAgent() {
        sample(); open()
        compose.openJob("aaaaaaaaaaa1")
        compose.onNodeWithTag("pause-aaaaaaaaaaa1").performClick()
        until { hasTag("resume-aaaaaaaaaaa1") }
        assertEquals(listOf("aaaaaaaaaaa1" to "pause"), local.jobActions.toList())
    }

    @Test fun resumingAfterAMissedRunAsksBecauseItMayStartWork() {
        local.addJob("aaaaaaaaaaa5", "Missed", enabled = false, next = "2026-01-01T00:00:00+00:00")
        local.addJob("aaaaaaaaaaa6", "Not missed", enabled = false)
        open()
        compose.openJob("aaaaaaaaaaa5")
        compose.onNodeWithTag("resume-aaaaaaaaaaa5").performClick()
        waitFor("has a run waiting that was due")
        assertTrue(has("Resuming may start it on Local straight away."))
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertTrue(local.jobActions.isEmpty())
        compose.openJob("aaaaaaaaaaa6"); compose.onNodeWithTag("resume-aaaaaaaaaaa6").performScrollTo().performClick()
        until { local.jobActions.isNotEmpty() }
        assertEquals(listOf("aaaaaaaaaaa6" to "resume"), local.jobActions.toList())
    }

    @Test fun noJobsNoSchedulerOfflineAndWrongKeyAllReadDifferently() {
        open()
        waitFor("Local has no scheduled jobs.")
        for ((set, words) in listOf<Pair<() -> Unit, String>>(
            { local.jobsStatus = 501 } to "Local has no scheduler.", { local.jobsStatus = 200; local.reachable = false } to "Can't reach Local. Is Tailscale on?",
        )) {
            set()
            compose.onNodeWithContentDescription("Refresh").performClick()
            waitFor(words)
            assertTrue(!hasTag("noJobs"))
            until { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Refresh")).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test fun aWrongKeySaysSo() {
        val wrong = FakeHermes(apiKey = "a-different-key-0123456789")
        h = UiHarness("Local" to wrong)
        h.write { updateAgent("agent-0") { it.copy(baseUrl = local.baseUrl) } }
        h.graph.forgetKey("agent-0")
        compose.setContent { TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, "agent-0") {} } }
        waitFor("Local rejected the key.")
        assertTrue(!hasTag("noJobs"))
        wrong.close()
    }

    @Test fun theButtonsAreOffWhileUnsure() {
        sample(); open()
        compose.openJob("aaaaaaaaaaa1")
        local.jobActionDelayMs = 400
        compose.onNodeWithTag("pause-aaaaaaaaaaa1").performClick()
        until { local.requests.any { it.path.endsWith("/pause") } }
        local.jobsStatus = 500
        until { hasTag("unsure-aaaaaaaaaaa1") }
        compose.onNodeWithTag("pause-aaaaaaaaaaa1").assertIsNotEnabled()
        assertTrue(hasTag("jobsProblem") && has("Showing what it said today")); assertFalse(has("said at"))
    }

    @Test fun jobsNeverAppearInTheChatList() {
        sample(); open()
        waitFor("Morning fleet check")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        until { hasTag("newChat") }
        assertTrue(!has("Morning fleet check"))
        assertTrue(local.requests.filter { it.path == "/api/sessions" && it.method == "GET" }.all { it.query["source"] == "api_server" })
    }

    /** SCR-20: a run whose time passed a while ago isn't "about to run"; Run now stays off, with the reason. */
    @Test fun aRunThatIsOverdueIsSaidToBe() {
        local.addJob("aaaaaaaaaad1", "Late one", next = java.time.OffsetDateTime.now().minusHours(1).toString())
        open(); compose.openJob("aaaaaaaaaad1")
        assertTrue(has("Was due") && has("It hasn't started, as far as this list shows")); assertFalse(has("About to run"))
        compose.onNodeWithTag("run-aaaaaaaaaad1").assertIsNotEnabled()
    }
    @Test fun aRunThatIsJustDueIsAboutToStart() {
        local.addJob("aaaaaaaaaad2", "Now", next = java.time.OffsetDateTime.now().minusMinutes(1).toString())
        open(); compose.openJob("aaaaaaaaaad2"); assertTrue(has("About to run by itself")); assertFalse(has("Was due"))
    }

    /** UX-15: a job's error says that it opens, as its instructions do. UX-11: the title is a heading. */
    @Test fun aJobsErrorSaysThatItOpens() {
        sample(); open(); compose.openJob("aaaaaaaaaaa2")
        fun state() = compose.onNodeWithTag("error-aaaaaaaaaaa2").fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }
        assertEquals("Collapsed", state())
        compose.onNodeWithTag("error-aaaaaaaaaaa2").performClick(); settle(); assertEquals("Expanded", state())
        assertEquals(1, compose.onAllNodes(hasText("Scheduled") and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)).fetchSemanticsNodes().size)
    }

    /** SCR-16: a rejected key leads to the agent's settings, for one agent and among all of them. */
    @Test fun aRejectedKeyLeadsToTheAgentsSettings() {
        val wrong = FakeHermes(apiKey = "a-different-key-0123456789"); val fine = FakeHermes()
        try {
            h = UiHarness("Local" to wrong, "Cloud" to fine)
            h.write { updateAgent("agent-0") { it.copy(baseUrl = local.baseUrl) } }
            until { h.graph.agents.value.any { it.baseUrl == local.baseUrl } }; h.graph.forgetKey("agent-0")
            compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
            until { hasTag("newChat") }
            compose.fromListMenu("Agents")
            compose.onNodeWithTag("jobs-agent-0").performClick(); waitFor("Local rejected the key.")
            compose.onNodeWithTag("jobsAll").performClick(); until { hasTag("agentStatus-agent-0") && has("Local rejected the key.") }; settle()
            assertTrue("only where it helps", hasTag("editAgent-agent-0") && !hasTag("editAgent-agent-1"))
            compose.onNodeWithTag("jobsOne").performClick(); until { hasTag("jobsProblem") }; settle()
            compose.onNodeWithTag("editAgent-agent-0").assertHeightIsAtLeast(48.dp)
            twoTapsAtOnce(compose.onNodeWithTag("editAgent-agent-0")); until { hasTag("fieldKey") }
            assertTrue(has("Edit Local"))
            compose.onNodeWithContentDescription("Back").performClick(); settle()
            assertTrue("a double tap opened it once: one Back leaves it", hasTag("jobsProblem") && !hasTag("fieldKey"))
        } finally { wrong.close(); fine.close() }
    }
}

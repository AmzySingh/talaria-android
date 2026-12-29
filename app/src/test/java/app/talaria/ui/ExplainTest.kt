package app.talaria.ui

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import app.talaria.fake.FakeHermes
import app.talaria.notify.Notifier
import app.talaria.notify.denyAndSay
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** #115: a second AI's plain-English explanation above the command on an approval, and nowhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measuring: how many lines a row takes, and where the command lands
class ExplainTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @After fun tearDown() { Notifier.private = false; local.close() }

    private val words = FakeHermes.explanation()
    private val summary = "Updates package lists and upgrades installed packages."
    private val risk = "Modifies system packages and may briefly restart running services."
    private val why = "Matches your request to make sure everything is updated."
    private val command = "sudo apt update && sudo apt upgrade -y"
    private val LONG = ("This changes many things on the server and may take a while. ".repeat(6)).take(300)
    private val CAPTION = "Homelab's AI says (it may be wrong):"

    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = try { compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts(), e) }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun top(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    /** Every piece of text in the approval card, top to bottom, as a screen reader meets it. */
    private fun cardTexts(): List<String> = compose.onAllNodes(hasAnyAncestor(hasTestTag("approvalCard")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }

    private fun start(fontScale: Float = 1f): FakeHermes.Run {
        val s = local.newSession("Packages"); h = UiHarness("Homelab" to local, timing = timing)
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { has("Packages") }; idle()
        compose.onNodeWithText("Packages").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Update everything"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } }; return local.runs.values.last { it.sessionId == s.id }
    }

    @Test fun itSitsAboveTheExactCommandInThreeRowsReadInOrder() {
        val run = start(); run.approval("a1", command, "Update the packages.", explanation = words); until { hasTag("explanation") }; idle()
        assertTrue("above the command", top("explanation").bottom <= top("command").top)
        assertTrue("the command is still all there", has("sudo apt update &&") && has("sudo apt upgrade -y"))
        // Each row is one stop for a screen reader: its label, then its words, in this order.
        val rows = compose.onAllNodes(hasTestTag("explainRow")).fetchSemanticsNodes()
        assertEquals(listOf(listOf("Does", summary), listOf("Risk", risk), listOf("Why", why)), rows.map { r -> r.config[SemanticsProperties.Text].map { it.text } })
        assertEquals(rows.map { it.boundsInRoot.top }.sorted(), rows.map { it.boundsInRoot.top })
    }

    /**
     * #115 review: the block opens with a heading that says whose words they are and that they may be wrong; a blank Risk
     * says "Not given" (never read as "no risk"); a screen reader meets the heading, the rows, then the named command.
     */
    @Test fun itSaysItMayBeWrongAndTheCommandIsNamed() {
        val run = start(); run.approval("a1", command, "Update.", explanation = FakeHermes.explanation(risk = "")); until { hasTag("explanation") }; idle()
        val rows = compose.onAllNodes(hasTestTag("explainRow")).fetchSemanticsNodes()
        assertEquals(listOf(listOf("Does", summary), listOf("Risk", "Not given"), listOf("Why", why)), rows.map { r -> r.config[SemanticsProperties.Text].map { it.text } })
        val caption = compose.onNodeWithTag("explainCaption", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(listOf(CAPTION), caption.config[SemanticsProperties.Text].map { it.text })
        assertTrue("a heading", SemanticsProperties.Heading in caption.config)
        assertTrue("inside the block, before the rows", generateSequence(caption.parent) { it.parent }.any { it.config.getOrElseNullable(SemanticsProperties.TestTag) { null } == "explanation" } && caption.boundsInRoot.bottom <= rows.first().boundsInRoot.top)
        assertEquals(listOf("Exact command"), compose.onNodeWithTag("command", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.ContentDescription])
        val order = compose.onAllNodes(hasTestTag("explainCaption") or hasTestTag("explainRow") or hasTestTag("command"), useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
        assertEquals("read in this order", listOf("explainCaption", "explainRow", "explainRow", "explainRow", "command"), order)
    }

    /**
     * #115 review round 2: "Yes, always allow" is about the command it was opened on. Another command (or an explanation)
     * under the same prompt closes it, so one more tap can't grant always on a command never confirmed.
     */
    @Test fun aSwappedCommandClosesAlwaysAllow() {
        val run = start(); val p = run.approval("a1", "ls /srv", "List."); until { hasTag("approvalCard") }; idle()
        compose.onNodeWithTag("stopAsking", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); idle()
        compose.onNodeWithTag("choice-always", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); idle()
        compose.onNodeWithTag("confirmAlways", useUnmergedTree = true).assertIsEnabled() // open and armed, on "ls /srv"
        run.emit("approval.request", kotlinx.serialization.json.JsonObject(p + ("command" to JsonPrimitive("rm -rf /srv")))) // same id and generation
        until { has("rm -rf /srv") }; idle()
        compose.onAllNodes(hasTestTag("confirmAlways"), useUnmergedTree = true).fetchSemanticsNodes().forEach { _ ->
            compose.onNodeWithTag("confirmAlways", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) }
        idle(); Thread.sleep(300); idle()
        assertFalse("closed", hasTag("alwaysConfirm")); assertTrue("nothing granted", local.answers.none { it.third == "always" })
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).assertIsEnabled()
    }

    /** #115 review: however long, a row is at most three lines, cut with "…", so the block can't grow without end. Small and at twice the font, so it would run longer. */
    @Test @Config(qualifiers = "w320dp-h568dp-night-mdpi") fun aLongRowIsCutAtThreeLines() {
        val run = start(2f); run.approval("a1", command, "Update.", explanation = FakeHermes.explanation(LONG, LONG, LONG)); until { hasTag("explanation") }; idle()
        val words = compose.onAllNodes(hasAnyAncestor(hasTestTag("explainRow")) and hasText(LONG.take(40), substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(3, words.size)
        for (w in words) {
            val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); w.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(laid)
            val l = laid.single(); assertEquals("lines", 3, l.lineCount); assertTrue("cut with …", l.isLineEllipsized(2))
        }
    }

    /**
     * #115 review: an explanation must never push the exact command out of sight of the buttons. With the longest one,
     * scrolled to Allow once, or to the way to the wider choices, the whole button and the command's first line are both in view.
     * (The wider choices are about a kind, not this command: what they allow is in view when they open, see [ApprovalStepsTest].)
     */
    private fun theCommandIsInViewWithTheButtons(fontScale: Float = 1f) {
        val run = start(fontScale); run.approval("a1", command, "Update the packages.", explanation = FakeHermes.explanation(LONG, LONG, LONG)); until { hasTag("explanation") }; idle()
        for (b in listOf("choice-once", "stopAsking")) {
            compose.onNodeWithTag(b, useUnmergedTree = true).performScrollTo(); idle()
            val button = compose.onNodeWithTag(b, useUnmergedTree = true).fetchSemanticsNode()
            assertEquals("$b is in view", button.size.height.toFloat(), button.boundsInRoot.height, 1f)
            // The command's first line, whole: where it starts can be read (the box's own padding above it may be cut).
            val first = compose.onAllNodes(hasAnyAncestor(hasTestTag("command")) and hasText("sudo apt update &&"), useUnmergedTree = true).fetchSemanticsNodes().single()
            assertEquals("$b: the command's first line is in view too (${first.boundsInRoot} vs ${first.positionInRoot})", first.size.height.toFloat(), first.boundsInRoot.height, 1f)
        }
    }
    @Test fun theCommandIsInViewWithTheButtonsOnATallPhone() = theCommandIsInViewWithTheButtons()
    @Test @Config(qualifiers = "w320dp-h568dp-night-mdpi") fun theCommandIsInViewWithTheButtonsOnASmallPhone() = theCommandIsInViewWithTheButtons()
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun theCommandIsInViewWithTheButtonsInLandscape() = theCommandIsInViewWithTheButtons()
    @Test fun theCommandIsInViewWithTheButtonsAtTwiceTheFont() = theCommandIsInViewWithTheButtons(2f)
    @Test @Config(qualifiers = "w320dp-h568dp-night-mdpi") fun theCommandIsInViewWithTheButtonsOnASmallPhoneAtTwiceTheFont() = theCommandIsInViewWithTheButtons(2f)

    /** #115 review: an explanation that fills in later moves the buttons, so for a moment they wait, as for a new prompt (Deny still works). */
    @Test fun aLateExplanationPausesTheButtons() {
        val run = start(); val p = run.approval("a1", command, "Update."); until { hasTag("approvalCard") }; idle()
        compose.mainClock.autoAdvance = false
        run.emit("approval.request", kotlinx.serialization.json.JsonObject(p + ("explanation" to words))) // the same prompt again, now explained
        until { compose.mainClock.advanceTimeByFrame(); hasTag("explanation") }
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame()
        // The card itself took no tap (a taken one disables its buttons at once), whatever the fake has or hasn't heard yet.
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).assertIsEnabled()
        compose.mainClock.advanceTimeBy(50); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue("not allowed under a moving finger", local.answers.isEmpty())
        compose.mainClock.advanceTimeBy(800); compose.mainClock.autoAdvance = true; idle()
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        until { local.answers.isNotEmpty() }; assertEquals("once", local.answers.single().third)
    }

    /** Untrusted text: what looks like a link is only words, and nothing in the block can be tapped. */
    @Test fun itIsPlainTextNeverALink() {
        val run = start(); run.approval("a1", command, "Update.", explanation = FakeHermes.explanation(summary = "Read [the guide](https://evil.example) first, see https://evil.example/x"))
        until { hasTag("explanation") }; idle()
        assertTrue(has("Read [the guide](https://evil.example) first"))
        assertTrue("nothing to tap", compose.onAllNodes(hasAnyAncestor(hasTestTag("explanation")) and hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val links = compose.onAllNodes(hasAnyAncestor(hasTestTag("explanation")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { n -> n.config[SemanticsProperties.Text].flatMap { it.getLinkAnnotations(0, it.length) } }
        assertTrue("no links in the text", links.isEmpty())
    }

    /** A stock Hermes (no explanation) and one whose explanation is blank: the card exactly as before #115 (plus #133's estimate countdown). */
    @Test fun withoutOneTheCardIsAsBefore() {
        val run = start(); run.approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }; idle()
        val before = listOf("Homelab wants to run this", "Asked because: Restart it.", "sudo systemctl restart nginx",
            "Allow once", "Deny", "Stop asking about this kind")
        fun withoutTimer(ts: List<String>): List<String> {
            assertEquals(1, ts.count { it.matches(Regex("""About \d+ min left, then it's denied""")) })
            return ts.filterNot { it.matches(Regex("""About \d+ min left, then it's denied""")) }
        }
        assertEquals(before, withoutTimer(cardTexts())); assertFalse(hasTag("explanation"))
        run.settle("a1"); until { !hasTag("approvalCard") }
        run.approval("a2", "sudo systemctl restart nginx", "Restart it.", explanation = buildJsonObject { put("summary", "  "); put("risk", "‮") })
        until { hasTag("approvalCard") }; idle()
        assertEquals(before, withoutTimer(cardTexts())); assertFalse(hasTag("explanation"))
    }

    /** It stays through a dropped stream whose events ran out meanwhile: the app reads the status, which leaves it out. */
    @Test fun itStaysAcrossAReconnect() {
        val run = start(); run.approval("a1", command, "Update.", explanation = words); until { hasTag("explanation") }
        run.pending.replaceAll { p -> kotlinx.serialization.json.JsonObject(p - "explanation") } // the status leaves it out from now on
        fun asked() = local.requests.count { it.method == "GET" && it.path == "/v1/runs/${run.id}" }
        local.backlogLimit = 3; local.reachable = false; local.dropAllConnections(); val before = asked()
        repeat(6) { run.delta("") } // the events kept for a replay run out: the stream goes on, and the status is asked for its questions
        local.reachable = true
        until { asked() > before && h.graph.runs.states.value.single().let { it.conn == app.talaria.run.Conn.Live && it.approval != null } }
        val end = System.currentTimeMillis() + 800; until { System.currentTimeMillis() >= end }; idle() // its answer is in
        assertTrue(hasTag("explanation")); assertTrue(has(summary)); assertTrue(has("sudo apt upgrade -y"))
    }

    // ---- never in a notice ----

    private fun posted() = Shadows.shadowOf(h.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
    private fun anyOfIt(n: android.app.Notification) = n.extras.toString().let { e -> listOf(summary, risk, why, "AI says").any { it in e } }
    /** The app's own "needs your approval" notice, as it is posted while the app is in the background. */
    private fun noticeWhileAway() {
        h.graph.foreground.value = false
        h.graph.notices.javaClass.getDeclaredField("promptNoticed").apply { isAccessible = true }.let { (it.get(h.graph.notices) as MutableSet<*>).clear() }
        h.graph.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }.invoke(h.graph, h.graph.runs.states.value)
    }

    /** Locked or not, with app lock on or off: the notice and Deny's answer hold the command at most, never the explanation. */
    @Test fun notAWordOfItInANotice() {
        h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.isNotEmpty() }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        val s = local.newSession("Packages"); compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "Update everything", ModelChoice(null, null, null))) }
        until { local.runs.isNotEmpty() }; val run = local.latestRun()
        run.approval("a1", command, "Update the packages.", explanation = words)
        until { h.graph.runs.states.value.single().let { it.phase == RunPhase.WaitingApproval && it.approval?.explanation != null } }

        Notifier.private = true; compose.runOnUiThread { noticeWhileAway() }; until { posted().isNotEmpty() }
        assertEquals("A task needs you", posted().single().extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
        assertFalse(anyOfIt(posted().single()))
        Notifier.cancelAll(h.context); Notifier.private = false; compose.runOnUiThread { noticeWhileAway() }; until { posted().isNotEmpty() }
        val n = posted().single(); val dump = n.extras.toString()
        assertTrue("the approval notice, with the command", "sudo apt update && sudo apt upgrade -y" in dump)
        assertFalse(listOf(summary, risk, why, "AI says").any { it in dump }); assertEquals("Deny", n.actions.first().title.toString())
        val sent = Shadows.shadowOf(n.actions.first().actionIntent).savedIntent
        assertTrue("Deny carries the prompt", sent.getStringExtra("prompt") == "a1"); assertFalse("and none of it", listOf(summary, risk, why).any { it in sent.extras.toString() })

        // Deny from the notice: what it says afterwards has none of it either.
        val p = h.graph.runs.states.value.single().approval!!
        var done = false
        h.scope.launch { denyAndSay(h.context, h.graph, "agent-0", s.id, Notifier.Deny(local.baseUrl, run.id, p.id, p.generation!!, "Packages")); done = true }
        until { done }
        assertEquals(listOf(Triple(run.id, "a1", "deny")), local.answers.toList())
        assertTrue(posted().none { anyOfIt(it) })
    }

    @Test fun thePlainStringFormShowsAsWhatItDoes() {
        val run = start(); run.approval("a1", "df -h", "Check the disks.", explanation = JsonPrimitive("Shows how full each disk is.")); until { hasTag("explanation") }; idle()
        assertEquals(listOf(listOf("Does", "Shows how full each disk is."), listOf("Risk", "Not given")), compose.onAllNodes(hasTestTag("explainRow")).fetchSemanticsNodes().map { r -> r.config[SemanticsProperties.Text].map { it.text } })
    }
}

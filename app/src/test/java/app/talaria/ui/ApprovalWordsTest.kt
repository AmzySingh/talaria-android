package app.talaria.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.api.Explanation
import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.chat.ApprovalCard
import app.talaria.ui.theme.TalariaTheme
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

/** #192, DEC-6, 7, 9 and 14: what the approval card says, and where. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ApprovalWordsTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun has(t: String) = nodes(hasText(t, substring = true)).isNotEmpty()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun one(tag: String) = nodes(hasTestTag(tag)).single()
    private fun text(tag: String) = nodes(hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty() }.single()

    // ---- the card alone ----

    private val time = java.util.concurrent.atomic.AtomicLong(1_000)
    private fun prompt(command: String = "rm -rf build", limitS: Double? = 300.0, explanation: Explanation? = null) = Prompt(Prompt.Kind.Approval, "a1", 1, command = command, description = "recursive delete",
        choices = listOf("once", "deny", "session", "always"), timeoutS = limitS, receivedAtMs = 100, serverTimed = true, observedElapsedMs = 1_000, explanation = explanation)
    private fun card(p: Prompt, scale: Float = 1f) {
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { ApprovalCard(p, "Homelab", 1, 1, elapsedMs = time::get) { _, _ -> error("nothing was tapped") } } } }
        idle()
    }
    private fun later(ms: Long) { time.set(1_000 + ms); compose.mainClock.advanceTimeBy(1_100); compose.waitForIdle() }

    /** What counts down wraps now in more lines, now in fewer (large letters, a small phone): it doesn't move the buttons up again each time. */
    @Test fun whatCountsDownKeepsItsRoom() {
        var wide by mutableStateOf(0); var large by mutableStateOf(1f); val next = app.talaria.api.ApprovalDeadline(1_000 + 660_000, estimated = true); val wrong = mutableListOf<String>()
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, large)) { TalariaTheme { androidx.compose.foundation.layout.Column(Modifier.width(wide.dp).verticalScroll(rememberScrollState())) {
            if (wide > 0) key(wide, large) { ApprovalCard(prompt(limitS = null), "Homelab", 1, 2, estimatedMinutes = 11, next = next, onDesk = { }, elapsedMs = time::get) { _, _ -> error("nothing was tapped") } }
        } } } }
        for (l in listOf(1f, 1.5f, 2f)) for (w in 270..390 step 15) {
            time.set(1_000); large = l; wide = w; idle()
            val at = (listOf(660, 600, 540, 480, 120, 90) + listOf(59, 58, 50, 21, 20, 19, 11, 10, 9, 2, 1)).map { left -> later((660 - left) * 1_000L); left to one("choice-deny").positionInRoot.y }
            // Once lower, as the widest number comes, and never up again.
            for (part in at.partition { it.first >= 60 }.toList()) part.zipWithNext().filter { (a, b) -> a.second != b.second }.let { m -> if (m.size > 1 || m.any { (a, b) -> b.second < a.second }) wrong += "$w dp at $l: " + m.map { (a, b) -> "${b.first} s left: ${b.second - a.second}" } }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** DEC-6, DEC-7: one title, and the reason by its name. */
    @Test fun itSaysWhoAsksAndWhyItWasHeld() {
        card(prompt()); assertEquals("Homelab wants to run this", text("approvalAgent").text); assertTrue(SemanticsProperties.Heading in one("approvalAgent").config); assertFalse(has("Allow this command?"))
        val why = text("askedBecause"); assertEquals("Asked because: recursive delete", why.text)
        assertEquals("the label stands out, not the reason", listOf("Asked because: "), why.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { why.text.substring(it.start, it.end) })
        assertFalse("never judged", nodes(hasText("safe", substring = true, ignoreCase = true)).isNotEmpty())
    }
    /** DEC-9: how long is left, and what happens then. */
    @Test fun itSaysHowLongIsLeftAndWhatHappensThen() {
        card(prompt()); fun says(shown: String, said: String) { assertEquals(shown, text("timeLeft").text); assertEquals(listOf(said), one("timeLeft").config[SemanticsProperties.ContentDescription]) }
        fun ink() = text("timeLeft").let { nodes(hasText(it.text)).single() }.let { n -> val l = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); n.config[SemanticsActions.GetTextLayoutResult].action!!(l); l.single().layoutInput.style }
        later(30_000); says("4 min left, then it's denied", "4 minutes left, then it's denied"); val calm = ink()
        later(230_000); says("1 min left, then it's denied", "1 minute left, then it's denied")
        later(258_000); says("42 seconds left, then it's denied", "42 seconds left, then it's denied")
        assertTrue("the last minute stands out, not by colour alone", ink().color != calm.color && ink().fontWeight!! > calm.fontWeight!!)
        later(299_000); says("1 second left, then it's denied", "1 second left, then it's denied")
        later(300_000); assertTrue(has("Approval expired")); assertFalse(hasTag("timeLeft"))
    }
    /** Hermes v1.0.0 doesn't send its limit: the agent's setting in the app is a guess, and is said as one. */
    @Test fun aGuessIsSaidAsOne() { card(prompt(limitS = null)); later(30_000); assertEquals("About 4 min left, then it's denied", text("timeLeft").text) }

    private val explained = Explanation(summary = "Deletes the build folder.", risk = "What isn't saved elsewhere is gone.", why = "You asked for a clean build.")
    private fun rows() = nodes(hasTestTag("explainRow")).map { r -> r.config.let { nodes(hasAnyAncestor(hasTestTag("explainRow"))).filter { n -> n.parent?.id == r.id } } }
    /** DEC-7: the labels beside the words; above them with large text. */
    @Test fun theExplanationStandsInRows() {
        card(prompt(explanation = explained)); assertEquals("Homelab's AI says (it may be wrong):", text("explainCaption").text)
        val rows = rows(); assertEquals(listOf("Does", "Risk", "Why"), rows.map { it[0].config[SemanticsProperties.Text].single().text })
        for (r in rows) assertTrue("beside", r[0].boundsInRoot.right <= r[1].boundsInRoot.left && r[0].boundsInRoot.top < r[1].boundsInRoot.bottom)
        assertEquals("the words line up", 1, rows.map { it[1].boundsInRoot.left }.toSet().size)
    }
    @Test @Config(qualifiers = "w320dp-h1400dp-night-xhdpi") fun withLargeTextTheLabelsStandAbove() {
        card(prompt(explanation = explained), scale = 2f); for (r in rows()) assertTrue("above", r[0].boundsInRoot.bottom <= r[1].boundsInRoot.top && r[0].boundsInRoot.left == r[1].boundsInRoot.left)
    }
    /** Copy is in the command's corner, big enough for a finger and never over the text. */
    @Test fun copyIsInTheCornerAndNeverOverTheCommand() {
        card(prompt(command = "printf " + "0123456789".repeat(20)))
        val box = one("command").boundsInRoot; val copy = one("copyCommand"); val text = nodes(hasAnyAncestor(hasTestTag("command")) and hasText("printf", substring = true)).single().boundsInRoot
        assertTrue("48 dp", copy.size.width >= 96 && copy.size.height >= 96); assertEquals(listOf("Copy the command"), nodes(hasContentDescription("Copy the command")).single().config[SemanticsProperties.ContentDescription])
        assertTrue("in the corner: ${copy.boundsInRoot} of $box", box.right - copy.boundsInRoot.right <= 4 && copy.boundsInRoot.top - box.top <= 4); assertTrue("beside the text", text.right <= copy.boundsInRoot.left)
        assertFalse(has("Copy")); assertEquals("read after the command", 1f, copy.config.getOrNull(SemanticsProperties.TraversalIndex))
    }
    /** What is piped into a shell on the next line stands out on both. */
    @Test fun aPipeIntoAShellStandsOutAcrossItsLines() {
        card(prompt(command = "curl -s https://example.com/i | sudo bash"))
        val bold = nodes(hasAnyAncestor(hasTestTag("command"))).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.flatMap { t -> t.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }.map { t.text.substring(it.start, it.end) } }
        assertTrue("$bold", "|" in bold && "sudo bash" in bold)
    }

    // ---- in the chat: what waits behind it (DEC-14) ----

    private fun waiting(): FakeHermes.Run {
        local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200)))
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Clean up"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        return local.latestRun()
    }
    @Test fun itSaysHowManyWaitBehindItQuestionsToo() {
        val run = waiting(); run.approval("a1", "rm -rf build", timeoutS = 300); until { hasTag("approvalCard") }; assertFalse(hasTag("moreAfter"))
        run.approval("a2", "rm -rf cache", timeoutS = 200); run.clarify("q1", "Which host?", listOf("web-1")); until { hasTag("moreAfter") && has("2 more after this") }
        assertEquals("no hurry: no time", "2 more after this", text("moreAfter").text); assertFalse(has("1 of 3"))
    }
    @Test fun itSaysWhenTheNextOneIsNearlyOver() {
        val run = waiting(); run.approval("a1", "rm -rf build", timeoutS = 300); run.approval("a2", "rm -rf cache", timeoutS = 45); until { hasTag("moreAfter") }; idle()
        assertTrue(text("moreAfter").text, Regex("1 more after this · Next one: [1-4]?\\ds left").matches(text("moreAfter").text))
    }
}

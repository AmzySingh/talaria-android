package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.talaria.ui.common.toastFloor
import androidx.compose.ui.unit.Density
import app.talaria.api.ApiException
import app.talaria.fake.FakeHermes
import app.talaria.run.RunError
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.common.ToastHost
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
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
import java.io.File
import java.util.concurrent.TimeUnit

/** Where toasts and their action really are on the screen: "the node exists" is not "you can tap it". */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ToastTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private val longName = "The Homelab Maintenance Orchestrator Agent"
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 600) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    /** The part really on screen, in dp. A node squeezed or pushed out has little or nothing of it. */
    private fun dp(tag: String, unmerged: Boolean = true): Rect = compose.onNodeWithTag(tag, unmerged).fetchSemanticsNode().boundsInRoot.let { Rect(it.left / 2, it.top / 2, it.right / 2, it.bottom / 2) }
    private fun screen(): Rect = compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().first().boundsInRoot.let { Rect(0f, 0f, it.right / 2, it.bottom / 2) }
    private fun layoutOf(tag: String): TextLayoutResult { val out = mutableListOf<TextLayoutResult>(); compose.onNodeWithTag(tag, true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out); return out.single() }

    private fun checkToast(fontScale: Float, tag: String = "toastAction") {
        val t = dp(tag); val s = screen()
        assertTrue("toast $t in $s", t.left >= 8 && t.right <= s.right - 8 && t.top >= 0 && t.bottom <= s.bottom)
        val cap = maxOf(48f, 2 * 19 * fontScale + 18) + 4
        assertTrue("toast is ${t.height} dp tall, at most $cap", t.height <= cap)
        if (tag == "toastAction") {
            val b = dp("toastButton")
            assertTrue("button $b in $t", b.left >= t.left && b.right <= t.right + 0.5f && b.top >= t.top - 0.5f && b.bottom <= t.bottom + 0.5f)
            assertTrue("button is ${b.width} x ${b.height}", b.width >= 48 && b.height >= 47.5f)
            val label = layoutOf("toastLabel"); assertEquals(1, label.lineCount); assertTrue("label ${label.getLineRight(0)} in ${label.size}", label.getLineRight(0) <= label.size.width + 1)
            assertTrue("text ${dp("toastText")} next to $b", dp("toastText").right <= b.left + 0.5f)
        }
        val text = layoutOf("toastText"); assertTrue("${text.lineCount} lines", text.lineCount <= 2)
    }

    private fun start(name: String, fontScale: Float) {
        h = UiHarness(name to local)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph, toaster = toaster) } } }
        until { hasTag("newChat") }
    }

    private fun archiveAndUndo(name: String, fontScale: Float, shot: String? = null) {
        val s = local.newSession("What's up?")
        start(name, fontScale); until { hasTag("row-${s.id}") }; settle()
        compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }; until { has("Rename") }
        compose.onNodeWithText("Archive").performClick(); until { s.archived && hasTag("toastAction") }; settle(1000)
        checkToast(fontScale)
        assertTrue("${dp("toastAction")} over New chat ${dp("newChat")}", dp("toastAction").bottom <= dp("newChat").top)
        shot?.let { compose.onRoot().captureRoboImage("../docs/screenshots/$it.png") }
        // A finger at that spot on the screen, not a click on the node.
        val c = dp("toastButton").center
        compose.onRoot().performTouchInput { click(Offset(c.x * 2, c.y * 2)) }
        until { !s.archived }
        until { hasTag("row-${s.id}") }
        until { !hasTag("toastAction") }
    }

    @Test fun undoIsThereAndWorks() = archiveAndUndo("AtomGPU Agent", 1f, "33-archived-undo")
    @Test fun undoWithLargerText() = archiveAndUndo("AtomGPU Agent", 1.3f)
    @Test fun undoWithHugeText() = archiveAndUndo("AtomGPU Agent", 2f)
    @Test fun undoWithALongName() = archiveAndUndo(longName, 1.3f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun undoOnANarrowPhone() = archiveAndUndo("AtomGPU Agent", 1f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun undoOnANarrowPhoneWithHugeText() = archiveAndUndo(longName, 2f, "34-archived-undo-huge")

    // ---- the toast by itself ----

    private val toaster = Toaster()
    private var timeoutFactor = 1L
    private val a11y = object : AccessibilityManager { override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean) = originalTimeoutMillis * timeoutFactor }
    private fun host(fontScale: Float = 1f) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale), LocalAccessibilityManager provides a11y) { TalariaTheme { Box(Modifier.fillMaxSize()) { ToastHost(toaster) } } }
    }

    private fun longTextKeepsItsAction(fontScale: Float) {
        host(fontScale)
        compose.runOnIdle { toaster.show("A message that is far too long to fit on one line, or even two, whatever the phone: " + longName.repeat(3), "Undo") {} }
        settle(); checkToast(fontScale)
        assertTrue(layoutOf("toastText").hasVisualOverflow)
        assertTrue(compose.onNodeWithTag("toastText", true).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().endsWith(longName.repeat(3))) // all of it for a screen reader
    }
    @Test fun longTextNeverPushesTheActionOut() = longTextKeepsItsAction(1f)
    @Test fun norWithLargerText() = longTextKeepsItsAction(1.3f)
    @Test fun norWithHugeText() = longTextKeepsItsAction(2f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun norOnANarrowPhone() = longTextKeepsItsAction(2f)

    @Test fun aShortToastIsOneLine() { host(); compose.runOnIdle { toaster.show("Chat archived", "Undo") {} }; settle(); assertEquals(1, layoutOf("toastText").lineCount); assertTrue("${dp("toastAction").height}", dp("toastAction").height <= 49) }

    @Test fun undoStaysAboutEightSecondsAndAPlainToastDoesNotTakeItAway() {
        compose.mainClock.autoAdvance = false
        host(); compose.runOnIdle { toaster.show("Chat archived", "Undo") {} }; settle(50)
        settle(3000); compose.runOnIdle { toaster.show("Copied") }; settle(50)
        settle(950); assertTrue(hasTag("toastAction")); assertTrue(hasTag("toast"))
        assertTrue(dp("toast").bottom <= dp("toastAction").top)
        settle(3500); assertEquals("Chat archived", toaster.pending?.text); assertEquals(null, toaster.plain)
        settle(2000); assertEquals(null, toaster.pending)
    }

    @Test fun androidsAccessibilityTimeoutIsRespected() {
        compose.mainClock.autoAdvance = false; timeoutFactor = 4
        host(); compose.runOnIdle { toaster.show("Chat archived", "Undo") {} }; settle(50)
        settle(20_000); assertTrue(toaster.pending != null)
        settle(14_000); assertEquals(null, toaster.pending)
    }

    @Test fun whatMustBeReadInFullIsADialog() {
        host(); compose.runOnIdle { toaster.explain("Can't reach $longName, so the task may still be running. The chat wasn't archived. Your queued message is in the message box.") }
        settle(); assertTrue(hasTag("notice")); compose.onNodeWithText("OK").performClick(); settle(); assertFalse(hasTag("notice"))
    }

    @Test fun aCutToastCanBeReadInFullByTappingIt() {
        host(2f); compose.runOnIdle { toaster.show("word ".repeat(60).trim()) }; settle()
        compose.onNodeWithTag("toast").performClick(); settle(); assertTrue(hasTag("notice"))
    }

    /** Every message in the code, as it is written there: the next long one fails here. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun everyToastFitsInTwoLinesOnANarrowPhoneWithLargerText() {
        val literal = Regex("toaster\\.show\\((?:if \\([^\"]*\\) )?\"((?:[^\"\\\\]|\\\\.)*)\"(?: else \"((?:[^\"\\\\]|\\\\.)*)\")?")
        val agent = app.talaria.data.AgentConfig("a", "AtomGPU Agent", "https://x", 0)
        val found = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { f -> literal.findAll(f.readText()).flatMap { m -> m.groupValues.drop(1) } }.filter { it.isNotBlank() }
            .map { it.replace(Regex("\\$\\{[^}]*\\}|\\$\\w+"), agent.name).replace("\\\"", "\"") }.toMutableSet()
        ApiException.Kind.entries.forEach { found += ChatActions.errorText(agent, ApiException(it)) }
        found += ChatActions.errorText(agent, ApiException(ApiException.Kind.Conflict, code = "permission_denied")); found += ChatActions.STOP_FIRST
        found += ChatActions.errorText(agent, ApiException(ApiException.Kind.Network, code = "key_unreadable"))
        // The jobs model's short messages (its long ones open in a dialog): every literal that ends in `to false` or goes to `say`.
        val whole = File("src/main/java/app/talaria/jobs/JobsModel.kt").readText()
        // Said in the job's form or a dialog, never here: why a time has to wait, and Hermes' refusals.
        val inTheForm = listOf("    private fun timeWaits(", "    private fun refusal(").map { start -> assertTrue(start, start in whole); start + whole.substringAfter(start).substringBefore("\n    }") }
        val jobs = inTheForm.fold(whole) { text, part -> text.replace(part, "") }
        val short = (Regex("\"([^\"\n]*+)\" to false").findAll(jobs) + Regex("-> \"([^\"\n]*+)\"\n").findAll(jobs) + Regex("say\\(if \\(!ok\\) \"([^\"\n]*+)\"").findAll(jobs)).map { it.groupValues[1] }.toList()
        assertTrue("jobs $short", short.size >= 10)
        found += short.map { it.replace(Regex("\\$\\{[^}]*\\}|\\$\\w+"), agent.name) }
        assertTrue("found ${found.size}", found.size > 30)
        host(1.3f)
        val cut = found.filter { text -> compose.runOnIdle { toaster.show(text) }; settle(300); checkToast(1.3f, "toast"); layoutOf("toastText").hasVisualOverflow }
        assertEquals(emptyList<String>(), cut)
    }

    // ---- never over what you need at the bottom ----

    @Test @Config(qualifiers = "w360dp-h480dp-night-xhdpi") // about what is left above a keyboard
    fun inAChatItStaysAboveTheChipsTheBoxAndTheCards() {
        val cloud = FakeHermes()
        h = UiHarness("AtomGPU Agent" to local, "Homelab Agent" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, toaster = toaster) } }
        until { hasTag("newChat") }; compose.onNodeWithTag("newChat").performClick(); until { hasTag("agentChoice") }; settle()
        attach()
        checkToast(1f, "toast")
        assertTrue("${dp("toast")} ${dp("agentChoice")}", dp("toast").bottom <= dp("agentChoice").top)
        compose.onNodeWithTag("composer").performTextInput("one\ntwo\nthree\nfour"); settle(5000)
        attach()
        assertTrue(dp("toast").bottom <= dp("agentChoice").top && dp("toast").bottom <= dp("composer").top)
        cloud.close()
    }

    /** Any plain toast. */
    private fun attach() { compose.runOnUiThread { toaster.show("Something to say that is as long as it gets") }; settle() }

    @Test fun itNeverCoversAnApproval() {
        val s = local.newSession("Web server")
        start("AtomGPU Agent", 1f); until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        local.latestRun().approval("a", "ls", "x"); until { hasTag("approvalCard") }; settle()
        attach()
        assertTrue(dp("toast").bottom <= dp("approvalCard", false).top)
    }

    /** A tall card with large text and the keyboard up leaves hardly more than the title bar. */
    private fun tight(floor: Int, fontScale: Float, undo: Boolean) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale), app.talaria.ui.common.LocalToaster provides toaster) {
                TalariaTheme { Box(Modifier.fillMaxSize()) {
                    Box(Modifier.padding(top = floor.dp).fillMaxSize().toastFloor().testTag("tallCard"))
                    ToastHost(toaster)
                } }
            }
        }
        settle(); compose.runOnIdle { if (undo) toaster.show("Chat archived", "Undo") {}; toaster.show("Couldn't reach AtomGPU Agent. Try again.") }; settle(400)
        val tag = if (undo) "toastAction" else "toast"
        assertTrue("${dp(tag)} over ${dp("tallCard")}", dp(tag).bottom <= dp("tallCard").top)
        assertTrue("${dp(tag)}", dp(tag).top >= -1 && dp(tag).height >= 30)
        if (undo) assertTrue("${dp("toastButton")}", dp("toastButton").width >= 48 && dp("toastButton").height >= 47.5f)
    }
    @Test @Config(qualifiers = "w360dp-h420dp-night-xhdpi") fun evenATallCardIsNotCovered() = tight(84, 1f, undo = false)
    @Test @Config(qualifiers = "w360dp-h420dp-night-xhdpi") fun norWithHugeTextAndUndo() = tight(84, 2f, undo = true)
    @Test @Config(qualifiers = "w320dp-h420dp-night-xhdpi") fun norWithHugeTextOnly() = tight(84, 2f, undo = false)

    // ---- the same mistake elsewhere: a text must not push its neighbour out ----

    private fun visible(text: String) {
        val b = compose.onNodeWithText(text).fetchSemanticsNode(); val r = b.boundsInRoot
        assertTrue("'$text' shows ${r.width / 2} x ${r.height / 2} of ${b.size}", r.width >= b.size.width - 1 && r.width / 2 >= 40 && r.right <= screen().right * 2 + 1)
    }
    private fun small(content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) { TalariaTheme { Box(Modifier.fillMaxSize()) { content() } } } }

    @Test @Config(qualifiers = "w320dp-h1400dp-night-xhdpi")
    fun errorButtonsWrapInsteadOfVanishing() {
        small { ErrorCard(RunError.RateLimited(System.currentTimeMillis() + 3_600_000), "AtomGPU Agent") {} }
        compose.onNode(hasText("Try again")).fetchSemanticsNode().boundsInRoot.let { assertTrue(it.width / 2 >= 48) }
    }

    @Test @Config(qualifiers = "w320dp-h900dp-night-xhdpi")
    fun savedMessagesRetryAndTheSteerChoiceStayReachable() {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "q")); it.addMessage(msg("assistant", "saved reply")) } }
        start("AtomGPU Agent", 2f); until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { has("saved reply") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("row-${s.id}") }
        local.messagesFail = true
        compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("savedRetry") }; settle()
        val r = dp("savedRetry"); assertTrue("$r", r.width >= 48 && r.right <= screen().right)
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && hasTag("liveLine") }
        compose.onNodeWithTag("composer").performTextInput("more"); until { has("Send after it finishes") }; settle()
        visible("Add to current task"); visible("Send after it finishes")
    }

    @Test @Config(qualifiers = "w320dp-h1400dp-night-xhdpi")
    fun thePickersChoicesStayReachable() {
        val cloud = FakeHermes(); val s = local.newSession("Web server")
        h = UiHarness("AtomGPU Agent" to local, "Homelab Agent" to cloud)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) { TalariaTheme { TalariaRoot(h.graph, toaster = toaster) } } }
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("picker") }
        compose.onNodeWithTag("picker").performClick(); until { has("Ask Homelab Agent instead") }; settle()
        visible("Ask Homelab Agent instead")
        listOf("Agent's own", "Low", "Medium", "High").forEach { t -> compose.onNodeWithText(t).fetchSemanticsNode().let { assertTrue(t, it.size.width / 2 >= 48) } }
        chosen(compose.onNodeWithText("Agent's own"), true); chosen(compose.onNodeWithText("Medium"), false); chosen(compose.onNodeWithText("High"), false) // 1.9.5: said to screen readers
        compose.onNodeWithText("High").performClick(); compose.waitForIdle()
        chosen(compose.onNodeWithText("High"), true); chosen(compose.onNodeWithText("Agent's own"), false)
        cloud.close()
    }
}

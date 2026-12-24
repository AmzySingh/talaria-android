package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.talaria.api.Prompt
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.run.Timing
import app.talaria.ui.chat.ApprovalCard
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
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

/** #191, in the chat: answers that say what became of them, names that can be read, and room to write. The box itself: [ComposerControlsTest]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatUsabilityTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val nav = Navigator(Screen.List)
    /** Another screen over the chat, and back. */
    private fun away(meanwhile: () -> Unit = {}) { compose.runOnUiThread { nav.push(Screen.Settings) }; until { has("App settings") }; idle(); meanwhile(); compose.runOnUiThread { nav.pop() }; until { hasTag("approvalCard") }; idle() }
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    @After fun tearDown() { local.close() }

    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun tap(tag: String) { node(tag).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun within(tag: String, words: String) = compose.onAllNodes(hasText(words, substring = true) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun enabled(tag: String) = SemanticsProperties.Disabled !in node(tag).fetchSemanticsNode().config
    /** Gold just inside its left edge, before its words. */
    private fun filled(tag: String): Boolean {
        val n = node(tag).fetchSemanticsNode(); val v = (n.root as androidx.compose.ui.platform.ViewRootForTest).view; val at = n.boundsInRoot
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); compose.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        return b.getPixel(at.left.toInt() + 12, at.center.y.toInt()) == app.talaria.ui.theme.T.gold.toArgb()
    }
    /** What the text of [n] really looks like on screen: a screen reader can be given more. */
    private fun laid(n: SemanticsNodeInteraction): TextLayoutResult = mutableListOf<TextLayoutResult>().also { n.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
    private fun TextLayoutResult.seen() = layoutInput.text.text.also { assertFalse("cut off on screen: $it", isLineEllipsized(0)) }

    private fun open(name: String = "Homelab", scale: Float? = null, model: String? = null, agent: (app.talaria.data.AgentConfig) -> app.talaria.data.AgentConfig = { it }) {
        local.newSession("Web server").model = model; h = UiHarness(name to local, timing = timing)
        h.write { updateAgent("agent-0", agent) }; until { h.graph.agents.value.singleOrNull()?.let { it == agent(it) } == true }
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, scale ?: d.fontScale)) { TalariaTheme { TalariaRoot(h.graph, nav = nav) } } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") && "This chat" !in picker() }; idle() // its record is in
    }
    private fun ask(text: String = "Restart nginx"): FakeHermes.Run {
        val n = local.runs.size
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n && hasTag("liveLine") }
        val run = local.latestRun(); until { h.graph.runs.trackers.value.any { it.state.value.runId == run.id } }; return run
    }
    private fun approval(): FakeHermes.Run { open(); return ask().also { it.approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }; idle() } }

    // ---- DEC-3 / HAND-3: what became of an answer ----

    @Test fun theTappedAnswerSaysItIsOnItsWayAtOnce() {
        approval(); local.respondDelayMs = 2_500
        tap("choice-once"); assertTrue("not answered yet", local.answers.isEmpty())
        assertTrue("on the button that was tapped", within("choice-once", "Allowing…")); assertFalse(within("choice-deny", "Denying…"))
        for (c in listOf("choice-once", "choice-deny", "stopAsking")) assertFalse("$c waits", enabled(c))
        until { local.answers.isNotEmpty() }; until { !hasTag("approvalCard") }; assertEquals("once", local.answers.single().third)
    }
    @Test fun denyingSaysSoToo() {
        approval(); local.respondDelayMs = 1_500
        tap("choice-deny"); assertTrue(within("choice-deny", "Denying…")); assertFalse(within("choice-once", "Allowing…")); until { !hasTag("approvalCard") }
    }
    @Test fun alwaysAllowSaysItWhereItWasTapped() {
        approval(); local.respondDelayMs = 2_000
        tap("stopAsking"); tap("choice-always"); assertFalse("still only asked", has("Allowing…")); tap("confirmAlways")
        assertTrue(within("confirmAlways", "Allowing…")); until { local.answers.any { it.third == "always" } }
    }

    /** The line outlives the short message, says which answer, and every button works again: also once it is on the desk. */
    @Test fun aFailedAnswerIsSaidUntilItIsAnsweredAndCanBeTappedAgain() {
        approval(); local.failResponds.set(20)
        tap("choice-deny"); until { hasTag("answerFailed") }
        assertTrue(has("Your “Deny” may not have reached Homelab")); assertFalse("never called not sent", has("not sent"))
        repeat(12) { compose.mainClock.advanceTimeBy(1_000); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS) }
        assertFalse("the short message is gone", has("Couldn't reach Homelab")); assertTrue("the line isn't", hasTag("answerFailed"))
        for (c in listOf("choice-once", "choice-deny", "stopAsking")) assertTrue("$c works again", enabled(c))
        assertTrue("its own word is back", within("choice-deny", "Deny"))
        tap("deskOpen"); until { hasTag("approvalDesk") }; assertTrue("on the desk too", hasTag("answerFailed"))
        local.failResponds.set(0); tap("choice-deny"); until { local.answers.any { it.third == "deny" } }; until { !hasTag("answerFailed") }
    }
    /** Nothing of one prompt shows on the next. */
    @Test fun aFailedAnswerBelongsToItsOwnPrompt() {
        val run = approval(); local.failResponds.set(1)
        tap("choice-once"); until { hasTag("answerFailed") }; assertTrue(has("Your “Allow once”"))
        // the same prompt, with another command under it
        val p = run.pending.single(); run.emit("approval.request", JsonObject(p + ("command" to JsonPrimitive("sudo reboot")))); until { has("sudo reboot") }; idle()
        assertFalse(hasTag("answerFailed")); assertTrue(enabled("choice-once"))
        run.settle("a1"); until { !hasTag("approvalCard") }; run.approval("a2", "ls /srv", "List."); until { hasTag("approvalCard") }; idle()
        assertFalse(hasTag("answerFailed")); assertTrue(local.answers.isEmpty())
    }
    /** The line moves the buttons: a second tap that comes with it allows nothing. */
    @Test fun aTapThatComesWithTheFailureLineAllowsNothing() {
        approval(); local.failResponds.set(1); compose.mainClock.autoAdvance = false
        node("choice-once").performSemanticsAction(SemanticsActions.OnClick)
        until { compose.mainClock.advanceTimeByFrame(); hasTag("answerFailed") }
        node("choice-once").performSemanticsAction(SemanticsActions.OnClick); compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue(local.answers.isEmpty()); compose.mainClock.autoAdvance = true; idle()
        tap("choice-once"); until { local.answers.any { it.third == "once" } }
    }
    /** ... but Deny is always one tap, in that same moment too. */
    @Test fun denyWorksInTheMomentTheFailureLineComes() {
        approval(); local.failResponds.set(1); compose.mainClock.autoAdvance = false
        node("choice-once").performSemanticsAction(SemanticsActions.OnClick)
        until { compose.mainClock.advanceTimeByFrame(); hasTag("answerFailed") }
        node("choice-deny").performSemanticsAction(SemanticsActions.OnClick); compose.mainClock.advanceTimeByFrame(); compose.mainClock.autoAdvance = true
        until { local.answers.any { it.third == "deny" } }
    }
    /** Another answer to it is still on its way (a notice's Deny): this one was never sent, so nothing says it may have arrived. */
    @Test fun anAnswerTurnedAwayForAnotherOneIsNotSaidToHaveGone() {
        approval(); local.respondDelayMs = 3_000
        val t = h.graph.runs.trackers.value.single(); val p = t.state.value.prompts.single()
        val first = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { t.approve(p, "deny") }; Thread.sleep(300)
        tap("choice-once"); until { has("Still sending your last answer.") }; idle()
        assertFalse(hasTag("answerFailed")); assertFalse(has("Allowing…")); assertTrue(enabled("choice-once"))
        until { local.answers.isNotEmpty() }; until { !hasTag("approvalCard") }; assertEquals("deny", local.answers.single().third); runBlocking { first.join() }
    }
    /** Another screen over the chat doesn't make an answer that is still on its way look failed. */
    @Test fun anAnswerOnItsWayIsStillOnItsWayAfterAnotherScreen() {
        approval(); local.respondDelayMs = 4_000; tap("choice-once"); away()
        assertTrue("not answered yet", local.answers.isEmpty())
        assertTrue(within("choice-once", "Allowing…")); assertFalse(hasTag("answerFailed")); assertFalse(enabled("choice-deny"))
        until { local.answers.isNotEmpty() }; until { !hasTag("approvalCard") }; assertEquals("once", local.answers.single().third)
    }
    /** ... and one that failed meanwhile says so on coming back. */
    @Test fun anAnswerThatFailedBehindAnotherScreenSaysSo() {
        approval(); local.failResponds.set(20); tap("choice-once"); away { Thread.sleep(1_000); idle() }
        until { hasTag("answerFailed") }; assertTrue(has("Your “Allow once”")); assertTrue(enabled("choice-deny"))
        local.failResponds.set(0); tap("choice-deny"); until { local.answers.any { it.third == "deny" } }
    }
    /** Back to the list and in again: the screen is a new one, the answer is still on its way, whichever it was. */
    private fun outAndIn() { compose.runOnUiThread { nav.pop() }; until { !hasTag("composer") && has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("approvalCard") }; idle() }
    @Test fun anAnswerOnItsWayIsStillSaidWhenTheChatIsOpenedAgain() {
        approval(); local.respondDelayMs = 6_000; tap("choice-once"); outAndIn()
        assertTrue("not answered yet", local.answers.isEmpty()); assertTrue(within("choice-once", "Allowing…")); for (c in listOf("choice-once", "choice-deny", "stopAsking")) assertFalse("$c waits", enabled(c))
        until { local.answers.isNotEmpty() }; until { !hasTag("approvalCard") }; assertEquals("once", local.answers.single().third)
    }
    @Test fun anAnswerThatFailsAfterTheChatIsOpenedAgainSaysSo() {
        approval(); local.respondDelayMs = 6_000; local.failResponds.set(20); tap("choice-deny"); outAndIn(); assertTrue(within("choice-deny", "Denying…"))
        local.respondDelayMs = 0; until(20_000) { hasTag("answerFailed") }; assertTrue(has("Your “Deny”")); assertTrue(enabled("choice-deny"))
        local.failResponds.set(0); tap("choice-deny"); until { local.answers.any { it.third == "deny" } }
    }
    @Test fun aQuestionsAnswerOnItsWayIsStillSaidWhenTheChatIsOpenedAgain() {
        open(); ask().clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("questionCard") }; idle(); local.respondDelayMs = 6_000
        compose.onNodeWithText("web-2").performSemanticsAction(SemanticsActions.OnClick); idle()
        compose.runOnUiThread { nav.pop() }; until { !hasTag("composer") && has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("questionCard") }; idle()
        assertTrue(local.answers.isEmpty()); assertTrue(within("questionCard", "Sending…")); until { local.answers.isNotEmpty() }; assertEquals("web-2", local.answers.single().third)
    }
    /** Two fingers in one frame: one answer goes, the first; the strongest one looks too. */
    @Test fun denyAndAlwaysAllowInTheSameFrameSendOnlyTheFirst() {
        val sent = mutableListOf<String>()
        compose.setContent { TalariaTheme { ApprovalCard(Prompt(Prompt.Kind.Approval, "a", 1, command = "ls", choices = listOf("once", "always", "deny")), "Local", 1, 1) { c, _ -> sent += c } } }
        tap("stopAsking"); tap("choice-always"); idle(); compose.mainClock.autoAdvance = false
        val deny = node("choice-deny").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; val always = node("confirmAlways").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { deny(); always() }; compose.mainClock.autoAdvance = true; idle()
        assertEquals(listOf("deny"), sent)
    }
    /** The agent called it over, but it is still asked: it can be answered, Deny above all. */
    @Test fun aPromptThatIsStillThereAfterItsAnswerCanBeAnswered() {
        var done: ((Boolean?) -> Unit)? = null
        compose.setContent { TalariaTheme { ApprovalCard(Prompt(Prompt.Kind.Approval, "a", 1, command = "ls", choices = listOf("once", "deny")), "Local", 1, 1) { _, d -> done = d } } }
        tap("choice-once"); assertFalse(enabled("choice-deny")); compose.runOnUiThread { done!!(true) }; idle()
        assertTrue(enabled("choice-deny")); assertFalse(hasTag("answerFailed"))
    }
    @Test fun anExplanationThatComesMeanwhileDoesntForgetTheTap() {
        val run = approval(); val p = run.pending.single(); local.respondDelayMs = 2_500; tap("choice-once")
        run.emit("approval.request", JsonObject(p + ("explanation" to FakeHermes.explanation()))); until { hasTag("explanation") }
        assertTrue(within("choice-once", "Allowing…")); until { local.answers.isNotEmpty() }
    }
    @Test fun aQuestionsAnswerSaysTheSame() {
        open(); val run = ask(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("questionCard") }; idle()
        local.respondDelayMs = 1_500; local.failResponds.set(1)
        compose.onNodeWithText("web-2").performSemanticsAction(SemanticsActions.OnClick); idle(); assertTrue(within("questionCard", "Sending…"))
        until { hasTag("answerFailed") }; assertTrue(has("Your answer may not have reached Homelab")); assertFalse(within("questionCard", "Sending…")); idle()
        compose.onNodeWithText("web-2").performSemanticsAction(SemanticsActions.OnClick); until { local.answers.isNotEmpty() }; assertEquals("web-2", local.answers.single().third)
    }
    @Test fun aTapThatCountsIsFelt() {
        val felt = mutableListOf<HapticFeedbackType>(); var done: ((Boolean?) -> Unit)? = null; val may = mutableStateOf(false)
        compose.setContent { CompositionLocalProvider(LocalHapticFeedback provides object : HapticFeedback { override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { felt += hapticFeedbackType } }) { TalariaTheme {
            ApprovalCard(Prompt(Prompt.Kind.Approval, "a", 1, command = "ls", choices = listOf("once", "deny")), "Local", 1, 1, mayTap = { may.value }) { _, d -> done = d }
        } } }
        tap("choice-once"); assertTrue("one that does nothing isn't", felt.isEmpty())
        may.value = true; tap("choice-once"); assertEquals(listOf(HapticFeedbackType.SegmentTick), felt)
        compose.runOnUiThread { done!!(false) }; idle(); assertEquals(listOf(HapticFeedbackType.SegmentTick, HapticFeedbackType.Reject), felt)
    }

    // ---- DEC-5 / WRITE-8, EYES-1 / READ-11 ----

    @Test fun aFollowUpHeldBackAfterAFailureIsSentAnywayNotFirst() {
        open(); val run = ask()
        compose.onNodeWithTag("composer").performTextInput("Then restart nginx"); until { has("Send after it finishes") }
        compose.onNodeWithText("Send after it finishes").performClick(); until { has("Only if successful") }; compose.onNodeWithText("Only if successful").performClick(); idle()
        compose.onNodeWithTag("send").performClick(); until { hasTag("queuedChip") }
        run.finish("failed", error = "HTTP 500: upstream exploded"); until { hasTag("heldCard") }; idle()
        assertTrue(within("heldSend", "Send anyway")); assertFalse(has("Send now"))
        assertTrue("not the first thing to tap", node("heldSend").fetchSemanticsNode().boundsInRoot.left > node("heldEdit").fetchSemanticsNode().boundsInRoot.left)
        assertFalse("outlined, not filled", filled("heldSend"))
        tap("heldSend"); until { local.runs.size == 2 }; assertEquals("Then restart nginx", local.latestRun().input)
    }
    @Test fun askAgainUnderAReplySaysWhatItDoes() {
        open(); val run = ask("Which port?"); run.finish(output = "Port 80."); until { hasTag("edit") }; idle()
        val b = compose.onNodeWithTag("edit"); b.assertTextEquals("Ask again")
        val said = b.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(); assertTrue(said, said.startsWith("Ask again") && "your question" in said)
        assertFalse("nothing beside it that reads as the same", has("Send again"))
        b.performClick(); idle(); assertEquals("Which port?", h.graph.drafts[chatKey("agent-0", local.latestRun().sessionId)].text); assertEquals("nothing sent", 1, local.runs.size)
    }

    // ---- WRITE-3 / EYES-3 / HAND-7: which model answers ----

    private fun picker() = compose.onNodeWithTag("picker").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
    private val own: (app.talaria.data.AgentConfig) -> app.talaria.data.AgentConfig = { it.copy(lastModel = null, lastProvider = null) }

    @Test fun theAgentsOwnModelIsNamedOnceItIsKnown() {
        local.modelsDelayMs = 4_000; open("Local", agent = own)
        assertTrue(picker(), "own model" in picker()); assertFalse(picker(), "Default" in picker() || "claude" in picker())
        until { "claude-sonnet-5-5" in picker() }; assertEquals("Local", laid(compose.onNodeWithText("Local", useUnmergedTree = true)).seen())
        assertEquals("claude-sonnet-5-5", laid(node("pickerModel")).seen())
    }
    @Test fun withoutTheAgentsListTheModelIsntGuessed() {
        local.modelsFail = true; open("Local", agent = own); idle()
        assertTrue(picker(), "own model" in picker()); assertFalse(picker(), "Default m" in picker())
    }
    @Test fun theChosenEffortIsThere() {
        open("Local") { it.copy(lastEffort = "high") }; assertTrue(picker(), "High" in picker()); assertTrue(laid(node("pickerModel")).seen().contains("5-5"))
    }
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun onANarrowPhoneTheVersionAndTheEffortAreStillThere() {
        open("Homelab") { it.copy(lastModel = "anthropic/claude-sonnet-5-5", lastEffort = "high") }
        assertEquals("the agent's name whole", "Homelab", laid(compose.onNodeWithText("Homelab", useUnmergedTree = true)).seen())
        assertEquals("sonnet-5-5", laid(node("pickerModel")).seen()); assertEquals("High thinking", laid(node("pickerEffort")).seen()); assertTrue("the whole name is read out", "claude-sonnet-5-5" in picker())
    }
    @Test fun aLongModelNameLosesItsMiddle() {
        open("Local") { it.copy(lastModel = "vendor/a-very-long-model-name-that-does-not-fit-900k") }
        laid(node("pickerModel")).seen().let { assertTrue(it, '…' in it && it.startsWith("a-") && it.endsWith("900k")) }; assertTrue("a-very-long-model-name-that-does-not-fit-900k" in picker())
    }

    private fun fastOn(a: app.talaria.data.AgentConfig, model: String) = a.copy(fastChats = mapOf(local.sessions.values.single().id to app.talaria.run.ModelChoice(model, "openrouter", null, fast = true)))
    /** #159: Fast is there while it is on, and only then. */
    @Test fun fastIsThereWhileItIsOn() {
        val claude = "anthropic/claude-sonnet-5-5"; local.fastModels = setOf(claude); open("Local", model = claude) { fastOn(it, claude) }
        assertTrue(laid(node("pickerModel")).seen(), laid(node("pickerModel")).seen().endsWith("sonnet-5-5 · Fast")); assertTrue("read out with the whole name", "claude-sonnet-5-5, Fast" in picker())
        tap("picker"); until { hasTag("fastSwitch") }; tap("fastSwitch"); tap("pickerDone"); until { !hasTag("fastSwitch") }; assertFalse(picker(), "Fast" in picker()); assertTrue(laid(node("pickerModel")).seen().endsWith("5-5"))
    }
    /** The agent doesn't offer it for this model any more: messages go without, so the bar doesn't say it. The picker still has the switch. */
    @Test fun fastIsNotThereWhenItWouldNotGoAlong() {
        val claude = "anthropic/claude-sonnet-5-5"; local.fastModels = emptySet(); open("Local", model = claude) { fastOn(it, claude) }
        until { "Fast" !in picker() }; assertTrue(laid(node("pickerModel")).seen(), laid(node("pickerModel")).seen().endsWith("5-5")); tap("picker"); until { hasTag("fastSwitch") }
    }
    /** At twice the text size on the narrowest phone the model's name is cut and the effort may be, not Fast. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun fastIsNeverCut() {
        val long = "vendor/a-very-long-model-name-that-does-not-fit-900k"; open("Homelab", scale = 2f, model = long) { fastOn(it, long).copy(lastEffort = "high") }
        assertTrue("on a line of its own", hasTag("pickerEffort")); val l = laid(node("pickerEffort")); assertEquals("Fast · High thinking", l.layoutInput.text.text)
        assertTrue("whole", l.getLineEnd(0, visibleEnd = true) >= 4 && l.getBoundingBox(3).right <= l.size.width); assertTrue(picker(), "Fast" in picker() && "a-very-long-model-name-that-does-not-fit-900k" in picker())
        val b = node("pickerEffort").fetchSemanticsNode().boundsInRoot; val pill = node("picker").fetchSemanticsNode().boundsInRoot; assertTrue("$b in $pill", b.left >= pill.left && b.right <= pill.right && b.bottom <= pill.bottom)
    }

    /** The limit named is the one of the provider the message goes out with, also when the app filled that in at Send. */
    @Test fun aReachedLimitIsTheProvidersThatWasUsed() {
        fun limit() = buildJsonObject { put("scope", "account") }
        fun row(slug: String, model: String, now: Boolean) = buildJsonObject { put("slug", slug); put("name", if (slug == "nous") "Nous" else "OpenRouter"); put("is_current", now); put("authenticated", true); put("limit", limit()); put("models", buildJsonArray { add(JsonPrimitive(model)) }) }
        local.customModelOptions = buildJsonObject { put("model", "hermes-5"); put("provider", "nous"); put("providers", buildJsonArray { add(row("nous", "hermes-5", true)); add(row("openrouter", "anthropic/claude-haiku-5-5", false)) }) }
        open("Local", model = "anthropic/claude-haiku-5-5"); until { h.graph.models.options.value.isNotEmpty() }
        ask().finish("failed", output = "", usage = null, error = "HTTP 429: The usage limit has been reached"); until { hasTag("errorCard") }; idle()
        assertTrue(has("OpenRouter's limit is reached")); assertFalse(has("Nous's limit"))
        // Another one picked for the next message changes nothing about the task that failed.
        compose.onNodeWithTag("picker").performClick(); until { hasTag("model-hermes-5") }; tap("model-hermes-5"); until { "hermes-5" in picker() }; idle()
        assertTrue(has("OpenRouter's limit is reached")); assertFalse(has("Nous's limit is reached"))
    }

    // ---- READ-4: long paths ----

    private val deep = "/home/me/projects/talaria/app/src/main/java/app/talaria/ui/chat"
    private fun log(items: List<LogItem>, open: Boolean, live: String? = null, fold: Boolean = false) = compose.setContent { TalariaTheme { WorkLog(items, live != null, "Worked", live, null, open, {}, { false }, {}, foldRepeats = fold) } }
    private fun read(name: String, tool: String = "read_file", dir: String = deep) = LogItem.Tool("s-$name", tool, "$dir/$name", StepStatus.Ok, 0.4)

    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun everyFileNameInALogCanBeRead() {
        val names = (1..10).map { "ScreenNumber$it.kt" }; log(names.mapIndexed { i, n -> read(n, if (i % 2 == 0) "read_file" else "patch") }, open = true)
        for (n in names) laid(compose.onNodeWithText("$deep/$n", useUnmergedTree = true)).seen().let { assertTrue(it, it.endsWith("/$n") && '…' in it && it.startsWith("/home")) }
        assertEquals("a screen reader gets all of it", 1, compose.onAllNodes(hasContentDescription("$deep/${names[0]}", substring = true)).fetchSemanticsNodes().size)
    }
    /** A name too long for the line by itself is cut too, and never looks like a file at the very top. */
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun aVeryLongFileNameStillShowsItHasAFolder() {
        val n = "ConversationReadabilityWithLongNamesOnSmallPhonesTest.kt"; log(listOf(read(n)), open = true)
        laid(compose.onNodeWithText("$deep/$n", useUnmergedTree = true)).seen().let { assertTrue(it, it.startsWith("…/Conv") && it.endsWith("Test.kt") && it.count { c -> c == '…' } == 2) }
    }
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun aFoldsOwnFolderCanBeRead() {
        log(listOf("a.kt", "b.kt", "c.kt").map { read(it) }, open = true, fold = true)
        laid(compose.onNodeWithText("$deep/", useUnmergedTree = true)).seen().let { assertTrue(it, it.endsWith("/chat/")) }
    }
    /** A command is no path: it is cut at its end, as before, never in its middle. */
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun aCommandInTheLogIsCutAtItsEnd() {
        log(listOf(read("deploy.sh", tool = "terminal")), open = true)
        assertEquals("$deep/deploy.sh", laid(compose.onNodeWithText("$deep/deploy.sh", useUnmergedTree = true)).layoutInput.text.text)
    }
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun theLiveLineAndWhatIsDoneShowTheFileName() {
        open(); val run = ask()
        for (i in 1..3) { run.toolStart("t$i", "read_file", "$deep/Done$i.kt"); run.toolDone("t$i", "read_file", duration = 0.2) }
        run.toolStart("t4", "read_file", "$deep/Composer.kt"); until { has("Reading $deep/Composer.kt") && hasTag("doneSoFar") }; idle()
        laid(compose.onNode(hasText("Reading $deep/Composer.kt") and hasAnyAncestor(hasTestTag("liveLine")), useUnmergedTree = true)).seen().let { assertTrue(it, it.startsWith("Reading /") && it.endsWith("/Composer.kt")) }
    }
    /** What an approval asks about is never shortened. */
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun aPathInAnApprovalIsWhole() {
        open(); val cmd = "rm $deep/${"x".repeat(60)}/Turns.kt"; ask().approval("a1", cmd, "Remove it."); until { hasTag("approvalCard") }; idle()
        val l = laid(compose.onNode(hasText(cmd, substring = true) and hasAnyAncestor(hasTestTag("command")), useUnmergedTree = true))
        assertEquals(cmd, l.layoutInput.text.text); assertFalse((0 until l.lineCount).any { l.isLineEllipsized(it) })
    }

    // ---- HAND-4: sideways, with the keyboard up ----

    private fun keyboard(dp: Int) {
        val view = (compose.onRoot().fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view; val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
        compose.runOnUiThread { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, androidx.core.view.WindowInsetsCompat.Builder().setInsets(ime, androidx.core.graphics.Insets.of(0, 0, 0, dp * 2)).setVisible(ime, dp > 0).build()) }
    }
    private fun dp(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.let { it.width / 2 to it.height / 2 }
    @Test @Config(qualifiers = "w800dp-h411dp-land-night-xhdpi") fun sidewaysTheKeyboardLeavesTheMessageBoxItsHeight() {
        open(); compose.onNodeWithTag("composer").performTextInput("My existing draft"); idle(); assertTrue(hasTag("picker"))
        for (k in listOf(170, 290)) {
            keyboard(k); idle()
            assertTrue("$k: ${dp("composerSurface")}", dp("composerSurface").second >= 56); assertEquals("$k", 48f to 48f, dp("send")); assertFalse("the bar steps aside", hasTag("picker"))
            val box = compose.onNodeWithTag("composerSurface").fetchSemanticsNode().boundsInRoot; val top = compose.onRoot().fetchSemanticsNode().size.height - k * 2
            assertEquals("just above the keyboard", 6f, (top - box.bottom) / 2, 1f)
        }
        keyboard(0); until { hasTag("picker") }; idle(); assertEquals("My existing draft", h.graph.drafts[chatKey("agent-0", local.sessions.values.single().id)].text)
    }
    /** No notice comes while the app is open: the line about another chat that waits is the only sign of it. */
    @Test @Config(qualifiers = "w800dp-h411dp-land-night-xhdpi") fun sidewaysAnotherChatThatWaitsForYouIsStillSaid() {
        local.newSession("Disk space"); open(); val run = ask(); compose.runOnUiThread { nav.pop() }; until { has("Disk space") }; idle()
        compose.onNodeWithText("Disk space").performClick(); until { hasTag("composer") }; idle(); compose.onNodeWithTag("composer").performTextInput("My draft")
        keyboard(170); idle(); assertFalse("one that only works steps aside", hasTag("needsYou"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("needsYou") }; idle()
        assertTrue(has("1 needs you")); assertFalse(hasTag("picker")); assertEquals(48f to 48f, dp("send"))
    }
    @Test fun uprightTheBarStaysWithTheKeyboardUp() { open(); keyboard(300); idle(); assertTrue(hasTag("picker")) }
}

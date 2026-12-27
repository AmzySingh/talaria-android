package app.talaria.ui

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import app.talaria.api.ModelOptions
import app.talaria.api.ProviderOption
import app.talaria.api.Toolset
import app.talaria.chat.FindInOutput
import app.talaria.chat.ModelCatalog
import app.talaria.history.StepOutput
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.notify.Notifier
import app.talaria.notify.deny
import app.talaria.notify.shortened
import app.talaria.run.LogItem
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.StepStatus
import app.talaria.run.Timing
import app.talaria.ui.agents.limitLines
import app.talaria.ui.agents.toolWords
import app.talaria.ui.chat.StepOutputSheet
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant

/** 1.7.1: Deny on the notice, the limit in the picker, an agent's status, the larger writing space, find in a step's output. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class OneSevenTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @After fun tearDown() { Notifier.private = false; local.close(); other.close() }

    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    override fun until(ms: Long, cond: () -> Boolean) = try { compose.waitUntil(ms) { ShadowLooper.idleMainLooper(); cond() } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts() + " REQ " + local.requests.takeLast(8).map { it.method + " " + it.path }, e) }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun harness() { h = UiHarness("Homelab" to local, "AtomGPU" to other, timing = timing); until { h.graph.agents.value.size == 2 } }
    private fun show() { compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private val soon = Instant.ofEpochSecond(Instant.now().epochSecond + 7200).toString()
    private val past = Instant.ofEpochSecond(Instant.now().epochSecond - 60).toString()
    private fun options(limit: JsonObject?) = ModelOptions(listOf(ProviderOption("p", "Anthropic", models = listOf("a", "b"), limit = limit)), "a", "p")

    // ---- a: Deny on the notice ----
    private class Asked(val run: FakeHermes.Run, val session: FakeHermes.Session)
    private fun asked(): Asked {
        harness(); val s = local.newSession("x"); compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "go", ModelChoice(null, null, null))) }
        until { local.runs.isNotEmpty() }; val r = local.latestRun(); r.approval("apr_1", "rm -rf ./build", "Delete the build folder"); until { h.graph.runs.trackers.value.any { it.state.value.phase == RunPhase.WaitingApproval } }
        return Asked(r, s)
    }
    private fun about(a: Asked, prompt: String = "apr_1", generation: Int = 1, address: String = local.baseUrl) = Notifier.Deny(address, a.run.id, prompt, generation)
    private fun said(d: Notifier.Deny, on: UiHarness = h): String { var r: String? = null; on.scope.launch { r = deny(on.graph, "agent-0", d) }; until { ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS); r != null }; return r!! }
    private fun posts() = local.requests.count { it.method == "POST" && it.path.endsWith("/approval") }

    @Test fun denyDeniesThatPromptOnce() { val a = asked(); assertEquals("Denied.", said(about(a))); assertEquals(listOf(Triple(a.run.id, "apr_1", "deny")), local.answers.toList()); assertEquals("That request is gone. Nothing was denied.", said(about(a))); assertEquals(1, local.answers.size) }
    @Test fun denyWorksAfterTheAppWasKilled() { val a = asked(); val again = UiHarness("Homelab" to local, restartOf = h, timing = timing); again.graph.runs.trackers.value.forEach { again.graph.runs.release(it) }; assertEquals("Denied.", said(about(a), again)); assertEquals(listOf(Triple(a.run.id, "apr_1", "deny")), local.answers.toList()) }
    @Test fun aReplacedPromptIsNotDeniedInItsPlace() { val a = asked(); a.run.settle("apr_1"); a.run.approval("apr_2", "other", "Other"); until { h.graph.runs.trackers.value.single().state.value.prompts.any { it.id == "apr_2" } }; assertEquals("That request is gone. Nothing was denied.", said(about(a))); assertTrue(local.answers.isEmpty()); assertEquals(1, a.run.pending.size) }
    @Test fun anotherGenerationIsNotDenied() { val a = asked(); assertEquals("That request is gone. Nothing was denied.", said(about(a, generation = 2))); assertTrue(local.answers.isEmpty()) }
    @Test fun anotherAddressGetsNothing() { val a = asked(); assertEquals("That request is gone. Nothing was denied.", said(about(a, address = other.baseUrl))); assertEquals(0, posts()); assertTrue(other.requests.none { it.method == "POST" }) }
    @Test fun withTheLockOnNothingIsDenied() { val a = asked(); var done = false; h.scope.launch { h.graph.store.updateSettings { it.copy(appLock = true) }; done = true }; until { done }; assertEquals("Open the chat to answer.", said(about(a))); assertEquals(0, posts()) }
    @Test fun aLostAnswerIsNotCalledDenied() { val a = asked(); h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; local.approvalStatus.set(502); assertEquals("It isn't known whether it was denied. Open the chat.", said(about(a))); assertEquals("never tried twice", 1, posts()) }
    @Test fun answeredElsewhereIsNotClaimedAfterAKillEither() { val a = asked(); h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; local.alreadyResolved.set(true); assertEquals("That request is gone. Nothing was denied.", said(about(a))) }
    @Test fun answeredElsewhereIsNotClaimed() { val a = asked(); local.alreadyResolved.set(true); assertEquals("That request is gone. Nothing was denied.", said(about(a))) }

    private fun guard() = Shadows.shadowOf(h.context.getSystemService(android.app.KeyguardManager::class.java))
    /** Deny asks for the PIN first: the lock screen is still going away when it arrives. */
    @Test fun rightAfterUnlockingItIsDenied() { val a = asked(); guard().setKeyguardLocked(true); var r: String? = null; h.scope.launch { r = deny(h.graph, "agent-0", about(a)) }; assertEquals(null, r); guard().setKeyguardLocked(false); until { ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS); r != null }; assertEquals("Denied.", r) }
    @Test fun aLockedDeviceIsRefusedAtOnce() { val a = asked(); guard().setIsDeviceLocked(true); var r: String? = null; h.scope.launch { r = deny(h.graph, "agent-0", about(a)) }; until { r != null }; assertEquals("Open the chat to answer.", r); assertEquals(0, posts()) }
    @Test fun onALockedPhoneNothingIsDenied() { val a = asked(); guard().setKeyguardLocked(true); assertEquals("Open the chat to answer.", said(about(a))); assertEquals(0, posts()) }
    @Test fun withoutAnyAgentLeftItIsGoneAtOnce() { val a = asked(); val d = about(a); var done = false; h.scope.launch { h.graph.store.removeAgent("agent-0"); h.graph.store.removeAgent("agent-1"); done = true }; until { done && h.graph.agents.value.isEmpty() }; assertEquals("That request is gone. Nothing was denied.", said(d)); assertEquals(0, posts()) }
    @Test fun aLostAnswerIsNotCalledDeniedInAFollowedTaskEither() { val a = asked(); local.approvalStatus.set(502); assertEquals("It isn't known whether it was denied. Open the chat.", said(about(a))); assertEquals(1, posts()) }
    @Test fun withoutAGenerationNothingIsDenied() { val a = asked(); assertEquals("That request is gone. Nothing was denied.", said(about(a, generation = -1))); assertEquals(0, posts()) }
    @Test fun anotherAgentsTaskIsNotTouched() { val a = asked(); var r: String? = null; h.scope.launch { r = deny(h.graph, "agent-1", about(a, address = other.baseUrl)) }; until { r != null }; assertEquals("That request is gone. Nothing was denied.", r); assertTrue(local.answers.isEmpty()) }
    @Test @Config(sdk = [30]) fun beforeAndroid12ThereIsNoDeny() { notice(Notifier.Deny("http://a", "r", "apr_1", 1)); assertEquals(listOf("Review"), posted().single().actions.map { it.title.toString() }) }
    private fun posted(): List<Notification> = Shadows.shadowOf(h.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
    private fun notice(deny: Notifier.Deny?) { harness(); Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context); Notifier.notice(h.context, Notifier.CH_ATTENTION, "x needs your approval", "rm -rf ./build", "agent-0", "s1", deny) }
    @Test fun theNoticeHasDenyAndReviewAndNeverAllow() { notice(Notifier.Deny("http://a", "r", "apr_1", 1)); val n = posted().single(); assertEquals(listOf("Deny", "Review"), n.actions.map { it.title.toString() }); assertTrue("not from a locked phone", n.actions[0].isAuthenticationRequired); assertEquals("rm -rf ./build", n.extras.getString(Notification.EXTRA_TEXT)) }
    @Test fun withTheLockOnTheNoticeOnlyOpens() { Notifier.private = true; notice(Notifier.Deny("http://a", "r", "apr_1", 1)); val n = posted().single(); assertEquals(listOf("Review"), n.actions.map { it.title.toString() }); assertFalse("rm -rf" in n.extras.toString()) }
    @Test fun otherNoticesHaveNoButtons() { notice(null); assertTrue(posted().single().actions.isNullOrEmpty()) }
    @Test fun twoPromptsTwoDenies() {
        notice(Notifier.Deny("http://a", "r", "apr_1", 1)); val one = posted().single().actions[0].actionIntent
        Notifier.notice(h.context, Notifier.CH_ATTENTION, "t", "x", "agent-0", "s1", Notifier.Deny("http://a", "r", "apr_1", 2)); val two = posted().single().actions[0].actionIntent
        assertFalse(one == two); assertEquals(1, Shadows.shadowOf(one).savedIntent.getIntExtra("generation", -1)); assertEquals(2, Shadows.shadowOf(two).savedIntent.getIntExtra("generation", -1))
    }
    @Test fun aLongCommandIsShortened() { assertEquals("a b c", shortened(" a\n  b\tc ")); val s = shortened("x".repeat(500)); assertEquals(160, s.length); assertTrue(s.endsWith("…")) }

    // ---- b: limit in the picker ----
    @Test fun theLimitIsOnlySaidWhenItsTimeCanBeTrusted() {
        fun line(limit: JsonObject?) = ModelCatalog.limitLine(options(limit), "p")
        assertTrue(line(buildJsonObject { put("scope", "provider"); put("resets_at", soon) })!!.startsWith("Limit reached · resets "))
        assertNull("over", line(buildJsonObject { put("resets_at", past) })); assertNull("made up by Hermes", line(buildJsonObject { put("resets_at", soon.dropLast(1) + ".250Z") })); assertNull(line(null)); assertNull(line(buildJsonObject { put("resets_at", "soon") }))
        assertEquals("Limit reached for 1 model", line(buildJsonObject { put("scope", "models"); put("models", buildJsonObject { put("a", soon); put("b", past) }) })); assertNull(line(buildJsonObject { put("models", buildJsonObject { put("a", past) }) }))
        assertNull("another provider", ModelCatalog.limitLine(options(buildJsonObject { put("resets_at", soon) }), "q")); assertNull(ModelCatalog.limitLine(options(buildJsonObject { put("models", buildJsonObject { put("a", soon) }) }), "q"))
    }
    @Test fun thePickerSaysTheLimitAndStillLetsChoose() {
        harness(); local.modelLimit = buildJsonObject { put("scope", "provider"); put("resets_at", soon) }; show(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle(); compose.onNodeWithTag("picker").performClick(); until { hasTag("limit-openrouter") }
        compose.onNodeWithTag("limit-openrouter").performScrollTo().assertIsDisplayed(); compose.onNodeWithTag("model-anthropic/claude-haiku-5-5").performScrollTo().performClick()
    }

    // ---- c: an agent's status ----
    private fun tool(name: String, label: String, enabled: Boolean, configured: Boolean) = buildJsonObject { put("name", name); put("label", label); put("description", "d"); put("enabled", enabled); put("configured", configured); put("tools", JsonArray(emptyList())) }
    @Test fun aTapOnAnAgentSaysHowItIs() {
        harness(); local.otherApiRuns = 2; local.modelLimit = buildJsonObject { put("resets_at", soon) }; show(); val before = local.requests.count { it.path == "/health/detailed" || it.path == "/v1/toolsets" }; assertEquals("nothing is read before", 0, before)
        openStatus(); until { has("2 tasks running") && has("Limit reached") }; assertTrue(has("Online")); assertTrue(has("Hermes ${local.version}")); assertEquals("tools only when asked", 0, local.requests.count { it.path == "/v1/toolsets" })
        local.toolsets = buildJsonArray { add(tool("web", "Web search", true, true)); add(tool("img", "Images", true, false)); add(tool("home", "Smart home", false, true)) }
        press("Tools"); until { hasTag("tool-home") }; assertTrue(has("needs a key")); assertTrue(local.requests.none { it.method != "GET" })
    }
    @Test fun toolsThatCannotBeReadAreSaidPlainly() { harness(); local.toolsets = null; show(); openStatus(); press("Tools"); until { has("Couldn't read the tools from Homelab.") } }
    @Test fun itsJobsAreOneTapAway() { harness(); show(); openStatus(); press("Scheduled jobs"); until { !hasTag("agentStatus") }; until { local.requests.any { it.path.startsWith("/api/jobs") } } }
    // In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly.
    private fun press(label: String) { compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun openStatus() { compose.onNodeWithTag("filter-Homelab").performClick(); until { hasTag("agentDetails") }; idle(); compose.onNodeWithTag("agentDetails").performClick(); until { hasTag("agentStatus") }; idle() }
    @Test fun wordsForTools() { assertEquals(listOf("On", "On · needs a key", "Off", "Off"), listOf(Toolset("a", enabled = true), Toolset("b", enabled = true, configured = false), Toolset("c"), Toolset("d", configured = false)).map(::toolWords)) }
    /** #54: how much is spent, as a hint; a limit reached says that instead. */
    @Test fun theAllowanceIsAHint() {
        fun usage(vararg w: Pair<String, Double>, resets: String = soon) = buildJsonObject { put("windows", kotlinx.serialization.json.buildJsonArray { w.forEach { (l, p) -> add(buildJsonObject { put("label", l); put("used_percent", p); put("resets_at", resets); put("scope", "account") }) } }) }
        val o = app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.ModelOptions.serializer(), buildJsonObject { put("providers", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("slug", "openai-codex"); put("name", "OpenAI Codex"); put("usage", usage("Session" to 76.4, "Weekly" to 12.0)) }) }) })
        val line = ModelCatalog.usageLine(o, "openai-codex")!!
        assertTrue(line, line.startsWith("Session 76% used, resets ")); assertTrue(line, line.endsWith(" · Weekly 12% used"))
        assertEquals(listOf("OpenAI Codex: $line"), limitLines(o))
        val nearly = app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.ModelOptions.serializer(), buildJsonObject { put("providers", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("slug", "openai-codex"); put("usage", usage("Session" to 99.6, "Weekly" to 100.0)) }) }) })
        ModelCatalog.usageLine(nearly, "openai-codex")!!.let { assertTrue("99.6 isn't reached: $it", it.startsWith("Session 99% used")); assertTrue(it, "Weekly 100% used" in it) }
        assertNull("nothing spent known: nothing said", ModelCatalog.usageLine(options(null), "openai-codex"))
        val past = app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.ModelOptions.serializer(), buildJsonObject { put("providers", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("slug", "openai-codex"); put("usage", usage("Session" to 100.0, resets = Instant.now().minusSeconds(60).toString())) }) }) })
        assertNull("a window that has reset says nothing of before", ModelCatalog.usageLine(past, "openai-codex"))
    }
    /** A look that lists fewer models keeps the list on screen, but never its old allowance. */
    @Test fun aShorterLookStillRefreshesTheAllowance() {
        harness(); local.modelProvider = "openai-codex" to "OpenAI Codex"; local.modelLists = listOf(listOf("anthropic/claude-sonnet-5-5", "anthropic/claude-haiku-5-5"), listOf("anthropic/claude-sonnet-5-5"))
        local.modelUsage = buildJsonObject { put("windows", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("label", "Session"); put("used_percent", 76.0); put("scope", "account") }) }) }
        runBlocking { h.graph.models.load("agent-0") }; assertTrue(ModelCatalog.usageLine(h.graph.models.options.value["agent-0"], "openai-codex") != null)
        local.modelUsage = null
        runBlocking { h.graph.models.look("agent-0") }; assertNull("gone with Hermes's", ModelCatalog.usageLine(h.graph.models.options.value["agent-0"], "openai-codex"))
    }
    @Test fun theAgentSheetShowsTheAllowance() {
        harness(); local.modelProvider = "openai-codex" to "OpenAI Codex"
        local.modelUsage = buildJsonObject { put("windows", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("label", "Session"); put("used_percent", 76.0); put("resets_at", soon); put("scope", "account") }) }) }
        show(); openStatus(); until { has("Session 76% used") }
    }
    /** The owner's bug: nearly spent, the chat says so above the box; spent, in a limit's words before sending. */
    @Test fun nearlySpentSaysSoAboveTheBox() {
        fun w(label: String, p: Double, scope: String = "account", resets: String = soon) = buildJsonObject { put("label", label); put("used_percent", p); put("resets_at", resets); put("scope", scope) }
        fun opts(vararg ws: JsonObject, other: Boolean = false) = app.talaria.api.HermesJson.decodeFromJsonElement(app.talaria.api.ModelOptions.serializer(), buildJsonObject {
            put("provider", "openai-codex"); put("model", "gpt-5.5")
            put("providers", kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("slug", "openai-codex"); put("name", "OpenAI Codex"); put("models", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("gpt-5.5")) }); put("usage", buildJsonObject { put("windows", kotlinx.serialization.json.buildJsonArray { ws.forEach { add(it) } }) }) })
                if (other) add(buildJsonObject { put("slug", "custom:ollama-cloud-manual"); put("name", "DeepSeek"); put("models", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("deepseek-v3")) }) })
            })
        })
        assertNull("not near: nothing", ModelCatalog.allowanceLine(opts(w("Weekly", 76.0)), null, null))
        assertTrue(ModelCatalog.allowanceLine(opts(w("Weekly", 92.0)), null, null)!!.startsWith("ChatGPT allowance 92% used, resets "))
        assertTrue(ModelCatalog.allowanceLine(opts(w("Weekly", 100.0)), "gpt-5.5", "openai-codex")!!.startsWith("ChatGPT's limit is reached. It resets "))
        assertTrue("99.6 isn't reached", ModelCatalog.allowanceLine(opts(w("Weekly", 99.6)), null, null)!!.startsWith("ChatGPT allowance 99% used"))
        assertNull("a window that has reset says nothing", ModelCatalog.allowanceLine(opts(w("Weekly", 95.0, resets = past)), null, null))
        assertNull("one model's window isn't the account's", ModelCatalog.allowanceLine(opts(w("Opus weekly", 100.0, scope = "model")), null, null))
        // a reopened DeepSeek chat (its provider unknown, its model known): ChatGPT's 92% isn't its...
        assertNull(ModelCatalog.allowanceLine(opts(w("Weekly", 92.0), other = true), "deepseek-v3", null))
        // ...but ChatGPT's spent allowance stops it too on Hermes 0.23.5 (its main route is tried first): the owner's case
        val main = ModelCatalog.allowanceLine(opts(w("Weekly", 100.0), other = true), "deepseek-v3", null)!!
        assertTrue(main, main.startsWith("ChatGPT's limit is reached.") && main.endsWith("Picking another model doesn't get round it on this Hermes version."))
        // a model several providers offer: the main route's spent allowance still says so
        assertTrue(ModelCatalog.allowanceLine(opts(w("Weekly", 100.0), other = true), "gpt-5.5-or-other", null)!!.startsWith("ChatGPT's limit is reached."))
        // two spent: the one that resets last says when it can be used
        val late = Instant.ofEpochSecond(Instant.now().epochSecond + 86_400).toString()
        val line = ModelCatalog.allowanceLine(opts(w("Session", 100.0), w("Weekly", 100.0, resets = late)), null, null)!!
        assertTrue(line, line.endsWith(app.talaria.run.Failure.moment(Instant.parse(late).toEpochMilli()) + "."))
    }
    @Test fun theChatShowsTheAllowanceLine() {
        harness(); local.modelProvider = "openai-codex" to "OpenAI Codex"
        local.modelUsage = buildJsonObject { put("windows", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("label", "Weekly"); put("used_percent", 92.0); put("resets_at", soon); put("scope", "account") }) }) }
        runBlocking { h.graph.models.load("agent-0") } // as Hermes reports it now
        h.write { updateAgent("agent-0") { it.copy(lastModel = null, lastProvider = null) } } // the agent's own model
        show(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
        until { hasTag("allowanceLine") }; assertTrue(has("ChatGPT allowance 92% used"))
    }

    @Test fun noLimitNoLine() { assertEquals(emptyList<String>(), limitLines(options(null))); assertEquals(1, limitLines(options(buildJsonObject { put("resets_at", soon) })).size) }

    // ---- d: the larger writing space ----
    @Test fun theLargerSpaceWritesTheSameDraft() {
        harness(); show(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle(); assertFalse("short words need none", hasTag("expand")); val k = Drafts.newChat("agent-0"); compose.runOnUiThread { h.graph.drafts.setText(k, "one\ntwo") }; until { hasTag("expand") }
        // #117: the larger space is the box itself pulled up (the writing desk), no longer a dialog over it
        compose.onNodeWithTag("expand").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("writingDesk") }; idle()
        compose.onNodeWithTag("composer").performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString("one\ntwo\nthree")) }; idle()
        assertEquals("one\ntwo\nthree", h.graph.drafts[k].text); assertTrue("it can send since 1.12.5 (WRITE-6)", hasTag("send"))
        compose.onNodeWithTag("writingClosed").performSemanticsAction(SemanticsActions.OnClick); until { !hasTag("writingDesk") }; idle()
        assertEquals(0, local.requests.count { it.method == "POST" }); assertEquals("one\ntwo\nthree", h.graph.drafts[k].text)
    }

    // ---- e: find in a step's output ----
    @Test fun everyMatchIsFoundWhereItIs() {
        val text = (1..400).joinToString("\n") { "line $it error ${"x".repeat(30)}" }; val chunks = StepOutput.pieces(text).map { it.second }; val starts = StepOutput.pieces(text).map { it.first }.toIntArray(); chunks.forEachIndexed { n, c -> assertEquals(c, text.substring(starts[n], starts[n] + c.length)) }
        val spots = FindInOutput.spots(text, starts, "ERROR"); assertEquals(400, spots.size); spots.forEach { assertTrue(it.start >= starts[it.chunk] && (it.chunk == chunks.lastIndex || it.start < starts[it.chunk + 1])) }
        val long = "y".repeat(5000) + "needle" + "y".repeat(3000); val hit = FindInOutput.spots(long, StepOutput.pieces(long).map { it.first }.toIntArray(), "needle").single(); assertEquals(5000, hit.start); assertEquals(0, FindInOutput.spots(text, starts, "  ").size)
        assertEquals(FindInOutput.MAX, FindInOutput.spots("a".repeat(5000), intArrayOf(0), "a").size)
    }
    /** A line exactly as long as a piece, and the line break after it. */
    @Test fun aFullLineMovesNothing() { val t = "a".repeat(2000) + "\nhello"; val p = StepOutput.pieces(t); p.forEach { (i, c) -> assertEquals(c, t.substring(i, i + c.length)) }; val s = FindInOutput.spots(t, p.map { it.first }.toIntArray(), "hello").single(); assertEquals("hello", t.substring(s.start, s.start + 5)); assertTrue("hello" in p[s.chunk].second) }
    @Test fun itSaysWhatWasSearched() { assertEquals("No match.", FindInOutput.words(0, 0, false)); assertEquals("2 of 3 in the part that's shown.", FindInOutput.words(3, 1, true)); assertEquals("1 of 999 or more.", FindInOutput.words(999, 0, false)) }
    /** #56: the find box clears with one tap; the × is there only while something is typed. */
    @Test fun theOutputFindClearsWithOneTap() {
        compose.setContent { TalariaTheme { StepOutputSheet(LogItem.Tool("1", "terminal", "ls", StepStatus.Ok), "one\ntwo", 900_000, "Homelab", {}, {}) } }; idle()
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasTestTag("clearOutputFind")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("outputFind").performTextInput("two"); idle()
        compose.onNodeWithTag("clearOutputFind").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); idle()
        assertEquals("box: " + compose.onNodeWithTag("outputFind").fetchSemanticsNode().config, 0, compose.onAllNodes(androidx.compose.ui.test.hasTestTag("outputFind") and androidx.compose.ui.test.hasText("two")).fetchSemanticsNodes().size)
        assertTrue("× gone", compose.onAllNodes(androidx.compose.ui.test.hasTestTag("clearOutputFind")).fetchSemanticsNodes().isEmpty())
    }
    @Test fun theSheetJumpsFromMatchToMatch() {
        val text = (1..300).joinToString("\n") { if (it == 250) "the NEEDLE" else "line $it " + "z".repeat(40) }
        compose.setContent { TalariaTheme { StepOutputSheet(LogItem.Tool("1", "terminal", "ls", StepStatus.Ok), text, 900_000, "Homelab", {}, {}) } }; idle(); compose.onNodeWithTag("outputFind").performTextInput("needle"); idle()
        // The sheet finds off the main thread (there can be 200,000 characters): the count comes when that is done.
        until(5_000) { has("1 of 1 in the part that's shown.") }; compose.onNodeWithText("NEEDLE", substring = true).assertExists()
    }
}

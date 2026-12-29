package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import app.talaria.api.ModelOptions
import app.talaria.api.ProviderOption
import app.talaria.api.Toolset
import app.talaria.chat.ModelCatalog
import app.talaria.fake.FakeHermes
import app.talaria.ui.agents.limitLines
import app.talaria.ui.agents.toolWords
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** What an agent's status sheet says (online, tools, jobs), and what the picker and the chat say of a provider's limit and allowance. */
class AgentStatusTest : UiTest() {
    private val other = FakeHermes()
    @After fun tearDown() { local.close(); other.close() }

    private fun harness() { h = UiHarness("Homelab" to local, "AtomGPU" to other, timing = timing); until { h.graph.agents.value.size == 2 } }
    private fun show() { compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private val soon = Instant.ofEpochSecond(Instant.now().epochSecond + 7200).toString()
    private val past = Instant.ofEpochSecond(Instant.now().epochSecond - 60).toString()
    private fun options(limit: JsonObject?) = ModelOptions(listOf(ProviderOption("p", "Anthropic", models = listOf("a", "b"), limit = limit)), "a", "p")

    @Test fun theLimitIsOnlySaidWhenItsTimeCanBeTrusted() {
        fun line(limit: JsonObject?) = ModelCatalog.limitLine(options(limit), "p")
        assertTrue(line(buildJsonObject { put("scope", "provider"); put("resets_at", soon) })!!.startsWith("Limit reached · resets "))
        assertNull("over", line(buildJsonObject { put("resets_at", past) })); assertNull("made up by Hermes", line(buildJsonObject { put("resets_at", soon.dropLast(1) + ".250Z") })); assertNull(line(null)); assertNull(line(buildJsonObject { put("resets_at", "soon") }))
        assertEquals("Limit reached for 1 model", line(buildJsonObject { put("scope", "models"); put("models", buildJsonObject { put("a", soon); put("b", past) }) })); assertNull(line(buildJsonObject { put("models", buildJsonObject { put("a", past) }) }))
        assertNull("another provider", ModelCatalog.limitLine(options(buildJsonObject { put("resets_at", soon) }), "q")); assertNull(ModelCatalog.limitLine(options(buildJsonObject { put("models", buildJsonObject { put("a", soon) }) }), "q"))
        assertEquals(emptyList<String>(), limitLines(options(null))); assertEquals(1, limitLines(options(buildJsonObject { put("resets_at", soon) })).size)
    }
    @Test fun thePickerSaysTheLimitAndStillLetsChoose() {
        harness(); local.modelLimit = buildJsonObject { put("scope", "provider"); put("resets_at", soon) }; show(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle(); compose.onNodeWithTag("picker").performClick(); until { hasTag("limit-openrouter") }
        compose.onNodeWithTag("limit-openrouter").performScrollTo().assertIsDisplayed(); compose.onNodeWithTag("model-anthropic/claude-haiku-5-5").performScrollTo().performClick()
    }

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
}

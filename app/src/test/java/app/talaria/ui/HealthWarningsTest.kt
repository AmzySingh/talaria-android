package app.talaria.ui

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.talaria.ui.agents.Readiness
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/** The agent's health checks as plain warnings, in the agent's sheet and the picker (1.10.0, #106). */
class HealthWarningsTest : UiTest() {
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }

    private fun detailed(json: String) = Readiness.of(app.talaria.api.HermesJson.decodeFromString(app.talaria.api.HealthDetailed.serializer(), json))

    @Test fun healthChecksBecomePlainWarnings() {
        val ok = detailed("""{"readiness":{"status":"ok","checks":{"disk":{"status":"ok","used_percent":41.0},"state_db":{"status":"ok"},"background_queues":{"status":"ok","active_api_runs":3}}}}""")
        assertEquals(emptyList<String>(), ok.warnings); assertEquals(3, ok.running)
        assertEquals(listOf("Storage almost full"), detailed("""{"readiness":{"checks":{"disk":{"status":"ok","used_percent":93.5}}}}""").warnings)
        assertEquals(listOf("Storage almost full"), detailed("""{"readiness":{"checks":{"disk":{"status":"degraded"}}}}""").warnings)
        assertEquals(listOf("Chat history temporarily unavailable"), detailed("""{"readiness":{"checks":{"state_db":{"status":"error","error":"database is locked at /home/x/state.db"}}}}""").warnings)
        assertEquals(listOf("Agent restarting"), detailed("""{"gateway_state":"draining","readiness":{"checks":{}}}""").warnings)
        val odd = detailed("""{"readiness":{"checks":{"mcp":{"status":"failed","detail":"secret path"}}}}""")
        assertEquals("its own words never shown", listOf("The agent reports a problem"), odd.warnings)
        val old = detailed("""{"active_agents":4}""")
        assertEquals(emptyList<String>(), old.warnings); assertNull("a Hermes without readiness: no number, not the stale one", old.running)
    }

    private fun withFullDisk() {
        local.healthChecks = buildJsonObject { put("disk", buildJsonObject { put("status", "ok"); put("used_percent", 96.0) }) }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
    }

    @Test fun theAgentSheetShowsTheWarningsAndTheLiveCount() {
        local.otherApiRuns = 2; local.activeAgents = 0 // the live count, not the status file's
        withFullDisk()
        until { !has("Checking…") }; compose.waitForIdle() // the list has settled: the pill no longer moves under the tap
        assertEquals("nothing read before it opens", 0, local.requests.count { it.path == "/health/detailed" })
        compose.onNodeWithTag("status-Local").performClick()
        until { hasTag("agentWarning") && has("2 tasks running") }
        assertTrue(has("Storage almost full")); assertFalse("raw numbers stay hidden", has("96"))
    }

    @Test fun thePickerShowsTheWarnings() {
        withFullDisk()
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("picker").performClick()
        until { hasTag("agentWarning-agent-0") }
        assertTrue(has("Storage almost full"))
        assertEquals("read as it opens, once", 1, local.requests.count { it.path == "/health/detailed" })
    }

    /** Review: the picker shows only what it reads as it opens. A warning read earlier doesn't show first, while the agent is slow to answer. */
    @Test fun thePickerShowsNoEarlierWarning() {
        withFullDisk()
        assertEquals("Storage almost full", apart { h.graph.health.readDetailed("agent-0") }!!.warnings.single()) // read earlier, elsewhere
        local.healthChecks = kotlinx.serialization.json.JsonObject(emptyMap()); local.detailedDelayMs = 1_500
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("picker").performClick(); until { local.requests.count { it.path == "/health/detailed" } == 2 } // asked; the answer is still on its way
        compose.waitForIdle(); assertFalse("nothing old first", hasTag("agentWarning-agent-0"))
        Thread.sleep(2_000); compose.waitForIdle(); assertFalse(hasTag("agentWarning-agent-0"))
    }
}

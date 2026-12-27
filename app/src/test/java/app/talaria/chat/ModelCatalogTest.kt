package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val a = FakeHermes()
    private val b = FakeHermes()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clients = listOf("a" to a, "b" to b).associate { (id, f) -> id to HermesClient(f.baseUrl.toHttpUrl(), { f.apiKey }, HermesClient.defaultHttp()) }
    private val catalog = ModelCatalog { clients[it] }

    @After fun tearDown() { scope.cancel(); a.close(); b.close() }

    private fun names(id: String = "a") = ModelCatalog.entries(catalog.options.value[id]).map { it.model }
    private fun calls(f: FakeHermes = a) = f.requests.filter { it.path == "/api/model/options" }
    private suspend fun until(ms: Long = 5000, cond: () -> Boolean) = withTimeout(ms) { while (!cond()) delay(20) }

    @Test fun aShortFirstAnswerIsReplacedByTheFullListWithoutRefresh() = runBlocking {
        a.modelLists = listOf(listOf("m1"), listOf("new", "m1"))
        val open = scope.launch { catalog.reloadWhileOpen("a") }
        until { names() == listOf("m1") }
        until(ModelCatalog.SETTLE_MS + 4000) { names() == listOf("new", "m1") }
        open.join()
        assertEquals(2, calls().size)
        assertTrue(calls().none { "refresh" in it.query })
    }

    @Test fun aStaleAnswerDoesNotTakeAwayModelsAlreadyShown() = runBlocking {
        a.modelLists = listOf(listOf("new", "m1"), listOf("m1"))
        catalog.load("a")
        val open = scope.launch { catalog.reloadWhileOpen("a") }
        until { calls().size == 2 }
        delay(500)
        assertEquals(listOf("new", "m1"), names())
        until(ModelCatalog.SETTLE_MS + 4000) { names() == listOf("m1") } // the settled answer wins, so removed models do go
        open.join()
    }

    /** #191: the top of a chat names the agent's own model, which can be changed on its machine while the app runs. */
    @Test fun anOldListIsReadAgainAsAChatOpens() = runBlocking {
        fun says(model: String) = kotlinx.serialization.json.Json.parseToJsonElement("""{"model":"$model","provider":"p","providers":[{"slug":"p","name":"P","is_current":true,"models":["$model"]}]}""") as kotlinx.serialization.json.JsonObject
        var now = 0L; val c = ModelCatalog({ now }) { clients[it] }; fun own() = ModelCatalog.selected(c.options.value["a"], null, null).model
        a.customModelOptions = says("one"); c.load("a"); a.customModelOptions = says("two")
        now += ModelCatalog.FRESH_MS - 1; c.load("a"); assertEquals("still fresh", "one", own()); assertEquals(1, calls().size)
        now += 1; c.load("a"); assertEquals("two", own()); assertEquals(2, calls().size); assertTrue(calls().none { "refresh" in it.query })
        c.load("a"); assertEquals(2, calls().size)
        now += ModelCatalog.FRESH_MS; a.modelsFail = true; c.load("a"); assertEquals("kept without an answer", "two", own()); assertFalse("a" in c.failed.value)
    }

    @Test fun aFailedReloadKeepsTheOldList() = runBlocking {
        catalog.load("a")
        val before = names()
        a.modelsFail = true
        val open = scope.launch { catalog.reloadWhileOpen("a") }
        until(ModelCatalog.SETTLE_MS + 4000) { calls().size == 3 }
        open.join()
        assertEquals(before, names())
        catalog.load("a", refresh = true)
        assertEquals(before, names())
    }

    @Test fun closingThePickerStopsTheReloadAndIsNotAFailure() = runBlocking {
        a.modelsDelayMs = 600
        val open = scope.launch { catalog.reloadWhileOpen("a") }
        until { calls().size == 1 }
        open.cancelAndJoin()
        assertFalse("a" in catalog.failed.value)
        a.modelsDelayMs = 0
        withTimeout(3000) { catalog.load("a") } // the lock was released
        assertTrue(names().isNotEmpty())
    }

    /** The agent's address was changed: nothing of the machine before is offered, or sent with. */
    @Test fun anotherMachinesModelsAreNotKept() = runBlocking {
        a.modelLists = listOf(listOf("old", "both")); b.modelLists = listOf(listOf("both"))
        var at = clients["a"]; val c = ModelCatalog({ 0L }) { at }; fun offered() = ModelCatalog.entries(c.options.value["a"]).map { it.model }
        c.load("a"); assertEquals(listOf("old", "both"), offered())
        at = clients["b"]; c.load("a"); assertEquals("read again, though the list is fresh", listOf("both"), offered())
        at = clients["a"]; c.load("a"); at = clients["b"]; b.modelsFail = true; c.load("a"); assertEquals("nor when the new one doesn't answer", emptyList<String>(), offered())
    }
    /** Every save of an agent (a new name) makes a new client: at the same address its list is still its list. */
    @Test fun aRenamedAgentKeepsItsList() = runBlocking {
        a.modelLists = listOf(listOf("m1")); var at = clients["a"]; val c = ModelCatalog({ 0L }) { at }; c.load("a")
        at = HermesClient(a.baseUrl.toHttpUrl(), { a.apiKey }, HermesClient.defaultHttp()); a.modelsFail = true; c.load("a")
        assertEquals(listOf("m1"), ModelCatalog.entries(c.options.value["a"]).map { it.model }); assertEquals("nor is it asked for again", 1, calls().size)
    }
    @Test fun aLateFailureOfTheMachineBeforeSaysNothing() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(1); val asked = java.util.concurrent.CountDownLatch(1)
        val old = HermesClient(a.baseUrl.toHttpUrl(), { a.apiKey }, HermesClient.defaultHttp().newBuilder().addInterceptor { asked.countDown(); gate.await(10, java.util.concurrent.TimeUnit.SECONDS); throw java.io.IOException("gone") }.build())
        var at: HermesClient? = old; val c = ModelCatalog({ 0L }) { at }; val load = scope.launch { c.load("a") }; until { asked.count == 0L }
        at = clients["b"]; gate.countDown(); load.join(); assertFalse("a" in c.failed.value)
    }
    @Test fun aLateAnswerOfTheMachineBeforeIsDropped() = runBlocking {
        var at = clients["a"]; val c = ModelCatalog({ 0L }) { at }
        a.modelsDelayMs = 500; val look = scope.launch { c.look("a") }; val load = scope.launch { c.load("a") }; until { calls().size == 2 }
        at = clients["b"]; look.join(); load.join(); assertTrue("a" !in c.options.value)
    }

    @Test fun aSlowAgentDoesNotBlockAnother() = runBlocking {
        a.modelsDelayMs = 4000
        val slow = scope.launch { catalog.load("a", refresh = true) }
        until { calls().size == 1 }
        withTimeout(3000) { catalog.load("b") }
        assertTrue(names("b").isNotEmpty())
        assertTrue(slow.isActive)
        slow.cancelAndJoin()
    }

    @Test fun selectedModelIsTheChatsOrTheDefault() {
        val o = app.talaria.api.ModelOptions(listOf(app.talaria.api.ProviderOption("p", "Provider", models = listOf("m1"))), model = "m1", provider = "p")
        assertEquals(ModelCatalog.Selected("gone", "Provider", false), ModelCatalog.selected(o, "gone", "p"))
        assertEquals(ModelCatalog.Selected("gone", null, false), ModelCatalog.selected(o, "gone", null))
        assertEquals(ModelCatalog.Selected("m1", "Provider", true), ModelCatalog.selected(o, null, null))
        assertEquals(ModelCatalog.Selected("x", null, false), ModelCatalog.selected(null, "x", null))
        assertEquals(ModelCatalog.Selected(null, null, true), ModelCatalog.selected(null, "", null))
    }

    /** CHAT-1: an agent whose own provider is blank used to call allowanceLine forever (a crash while the chat draws). */
    @Test fun blankDefaultProviderSaysNothing() {
        val spent = app.talaria.api.ProviderUsage(listOf(app.talaria.api.UsageWindow("Weekly", 100.0)))
        for (blank in listOf("", "  ")) {
            val o = app.talaria.api.ModelOptions(listOf(app.talaria.api.ProviderOption("p", "Provider", models = listOf("m1"), usage = spent)), model = "m1", provider = blank)
            assertEquals(null, ModelCatalog.allowanceLine(o, null, null))
            assertEquals(null, ModelCatalog.allowanceLine(o, null, blank))
            assertEquals("Provider's limit is reached.", ModelCatalog.allowanceLine(o, "m1", null))
            assertEquals("Provider's limit is reached.", ModelCatalog.allowanceLine(o, "m1", "p"))
            assertEquals(null, ModelCatalog.allowanceLine(o, "elsewhere", blank))
        }
    }

    /** #151 B3: default model shared across providers resolves the unique is_current provider, or null when ambiguous. */
    @Test fun sharedDefaultModelDisambiguatesByCurrentProviderOrReturnsNullWhenAmbiguous() {
        val provA = app.talaria.api.ProviderOption("a", "Provider A", is_current = true, authenticated = true, models = listOf("shared-model", "only-a"))
        val provB = app.talaria.api.ProviderOption("b", "Provider B", is_current = false, authenticated = true, models = listOf("shared-model", "only-b"))
        for (blank in listOf(null, "", "  ")) {
            val withCurrent = app.talaria.api.ModelOptions(listOf(provA, provB), model = "shared-model", provider = blank)
            assertEquals("a", ModelCatalog.activeProvider(withCurrent, null, null))
            assertEquals(ModelCatalog.Selected("shared-model", "Provider A", true), ModelCatalog.selected(withCurrent, null, null))

            val ambiguous = app.talaria.api.ModelOptions(listOf(provA.copy(is_current = false), provB), model = "shared-model", provider = blank)
            assertEquals(null, ModelCatalog.activeProvider(ambiguous, null, null))
            assertEquals(ModelCatalog.Selected("shared-model", null, true), ModelCatalog.selected(ambiguous, null, null))

            val bothCurrent = app.talaria.api.ModelOptions(listOf(provA, provB.copy(is_current = true)), model = "shared-model", provider = blank)
            assertEquals(null, ModelCatalog.activeProvider(bothCurrent, null, null))
            assertEquals(ModelCatalog.Selected("shared-model", null, true), ModelCatalog.selected(bothCurrent, null, null))
        }
        val explicit = app.talaria.api.ModelOptions(listOf(provA, provB), model = "shared-model", provider = "b")
        assertEquals("b", ModelCatalog.activeProvider(explicit, null, null))
        assertEquals("b", ModelCatalog.activeProvider(explicit, "shared-model", "b"))
        assertEquals(null, ModelCatalog.activeProvider(explicit, "shared-model", null))
        assertEquals("a", ModelCatalog.activeProvider(explicit, "only-a", null))
    }
}

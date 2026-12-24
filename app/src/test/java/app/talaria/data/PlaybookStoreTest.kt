package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.chat.Playbook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #118: playbooks are kept on the phone, one agent each, and go with their agent. */
class PlaybookStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = stringPreferencesKey("playbooks_v1")
    private val ds by lazy { PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "p.preferences_pb") } }
    private val store by lazy { AppStore(ds, SoftCipher()) }
    private fun pb(id: String, agent: String, name: String = id) = Playbook(id, agent, name, listOf(Playbook.Part("Check "), Playbook.Part("Plex", "Service", listOf("Plex", "Immich"))))
    private suspend fun raw() = ds.data.first()[key].orEmpty()

    private suspend fun agents(vararg ids: String) = ids.forEach { store.upsertAgent(AgentConfig(it, it, "https://$it.ts.net", 0L), "k") }

    @Test fun savedInPlaceDeletedAndUndone() = runBlocking {
        agents("a", "b")
        store.savePlaybook(pb("1", "a")); store.savePlaybook(pb("2", "b"))
        store.savePlaybook(pb("1", "a", "Renamed"))
        assertEquals(listOf("Renamed", "2"), store.playbooks.first().map { it.name })
        store.deletePlaybook("1")
        assertEquals(listOf("2"), store.playbooksNow().map { it.id })
        store.savePlaybook(pb("1", "a"))
        assertEquals(listOf("2", "1"), store.playbooksNow().map { it.id })
    }

    @Test fun removingAnAgentRemovesItsPlaybooksOnly() = runBlocking {
        store.upsertAgent(AgentConfig("a", "Homelab", "https://a.ts.net", 0L), "k"); store.upsertAgent(AgentConfig("b", "GPU", "https://b.ts.net", 0L), "k")
        store.savePlaybook(pb("1", "a")); store.savePlaybook(pb("2", "b"))
        store.removeAgent("a")
        assertEquals(listOf("2"), store.playbooksNow().map { it.id })
        assertTrue("nothing of it left in storage", "\"a\"" !in raw())
    }

    @Test fun oneThatCannotBeReadIsKeptUntilItsAgentGoes() = runBlocking {
        store.upsertAgent(AgentConfig("a", "Homelab", "https://a.ts.net", 0L), "k"); store.upsertAgent(AgentConfig("b", "GPU", "https://b.ts.net", 0L), "k")
        val bad = """{"id":"x","agentId":"a","name":7,"parts":"broken"}"""
        ds.updateData { p -> p.toMutablePreferences().also { it[key] = "[$bad]" } }
        assertEquals(emptyList<Playbook>(), store.playbooksNow())
        store.savePlaybook(pb("1", "b"))
        assertTrue("a save keeps what it can't read", "\"broken\"" in raw())
        assertEquals(listOf("1"), store.playbooksNow().map { it.id })
        store.removeAgent("a")
        assertTrue("it went with the agent it names", "\"broken\"" !in raw())
        assertEquals(listOf("1"), store.playbooksNow().map { it.id })
    }

    /** Review r1: a save (an Undo) that comes after its agent was removed saves nothing. */
    @Test fun aSaveAfterItsAgentWasRemovedSavesNothing() = runBlocking {
        agents("a", "b")
        store.savePlaybook(pb("1", "a")); store.deletePlaybook("1")
        store.removeAgent("a")
        assertEquals(false, store.savePlaybook(pb("1", "a")))
        assertEquals(true, store.savePlaybook(pb("2", "b")))
        assertEquals(listOf("2"), store.playbooksNow().map { it.id })
        assertTrue("nothing of the removed agent's written back", "\"a\"" !in raw())
    }

    @Test fun aListThatIsNotAListIsKeptAsideNotWrittenOver() = runBlocking {
        agents("a")
        ds.updateData { p -> p.toMutablePreferences().also { it[key] = "{not a list" } }
        store.savePlaybook(pb("1", "a"))
        assertEquals(listOf("1"), store.playbooksNow().map { it.id })
        assertEquals("{not a list", ds.data.first()[stringPreferencesKey("playbooks_v1_unreadable")]?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) }
            ?.let { (it as kotlinx.serialization.json.JsonArray).single().let { e -> (e as kotlinx.serialization.json.JsonPrimitive).content } })
    }
}

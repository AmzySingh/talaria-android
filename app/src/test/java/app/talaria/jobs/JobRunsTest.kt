package app.talaria.jobs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.data.AppStore
import app.talaria.data.SoftCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The saved record of Run now requests, on real settings storage. */
class JobRunsTest {
    private val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(Files.createTempDirectory("jobruns").toFile(), "p.preferences_pb") }
    private val store = AppStore(ds, SoftCipher())
    private val hold = JobsModel.HOLD_MS
    private var t = 1_000_000L
    private fun runs(boot: String = "7") = JobRuns(store, { t }, boot)

    @Test fun oneAtATimePerAddressAndJob() = runBlocking<Unit> {
        val u = runs().at("u"); val v = runs().at("v")
        assertNotNull(u.reserve("1")); t += hold - 1
        assertNull(u.reserve("1")); assertNull("another entry for the same address", runs().at("u").reserve("1"))
        assertNotNull(u.reserve("2")); assertNotNull(v.reserve("1"))
        t += 1; assertNotNull(u.reserve("1"))
    }

    @Test fun onlyTheRightMarkCrossesItOut() = runBlocking {
        val u = runs().at("u"); val a = u.reserve("1")!!; t += hold; val b = u.reserve("1")!!
        u.clear("1", a); assertEquals(mapOf("1" to hold), u.load()) // late: the record is B's by now
        u.clear("1", b); assertTrue(u.load().isEmpty())
    }

    @Test fun manyAtOnceOnlyOneWins() = runBlocking {
        val won = List(20) { async(Dispatchers.Default) { runs().at("u").reserve("1") } }.mapNotNull { it.await() }
        assertEquals(1, won.size)
    }

    /** The phone was restarted: how long ago that was can't be told, so it counts from the first look. Once. */
    @Test fun aRestartedPhoneHoldsItOnceMoreAndNoLonger() = runBlocking {
        assertNotNull(runs("7").at("u").reserve("1")); t = 5_000 // the count starts again
        assertEquals(mapOf("1" to hold), runs("8").at("u").load()); t += 1_000
        assertEquals(mapOf("1" to hold - 1_000), runs("8").at("u").load()); assertNull(runs("8").at("u").reserve("1"))
        t += hold - 1_000; assertTrue(runs("8").at("u").load().isEmpty()); assertNotNull(runs("8").at("u").reserve("1"))
    }

    /** Looking at one address doesn't shorten what another one holds. */
    @Test fun anotherAddressKeepsItsOwn() = runBlocking {
        assertNotNull(runs("7").at("u").reserve("1")); t = 5_000
        assertTrue(runs("8").at("v").load().isEmpty()); t += 10
        assertEquals(mapOf("1" to hold - 10), runs("8").at("u").load())
    }

    @Test fun whatCantBeReadIsNeverNone() = runBlocking {
        for (bad in listOf("{", "[1]", """{"u|1":"soon 7 x"}""", """{"u|1":"5 x"}""")) {
            ds.edit { it[stringPreferencesKey("job_runs_v2")] = bad }
            assertTrue(bad, runCatching { runs().at("u").load() }.isFailure)
            assertTrue(bad, runCatching { runs().at("u").reserve("1") }.isFailure)
        }
    }

    @Test fun oldOnesDontPileUp() = runBlocking {
        repeat(50) { runs().at("u").reserve("$it"); t += hold }
        assertEquals(0, runs().at("u").load().size)
    }

    /** SEC-5: a removed agent's address goes from this record too, unless another agent has the same one. */
    @Test fun aRemovedAgentsAddressGoesFromHereToo() = runBlocking {
        val key = stringPreferencesKey("job_runs_v2")
        fun agent(id: String, url: String) = app.talaria.data.AgentConfig(id, id, url, 0)
        val one = "https://one.example"; val two = "https://two.example"
        for ((id, url) in listOf("a" to one, "b" to two, "c" to two)) store.upsertAgent(agent(id, url), null)
        assertNotNull(runs().at(one).reserve("1")); assertNotNull(runs().at(two).reserve("1"))
        store.removeAgent("b")
        ds.data.first()[key]!!.let { assertTrue("the other agent there still needs it: $it", two in it && one in it) }
        store.removeAgent("a")
        ds.data.first()[key]!!.let { assertTrue(it, one !in it && two in it) }
        assertNull("still held", runs().at(two).reserve("1"))
    }

    /** SEC-5: an address the agent had before it was edited goes too, and with the last agent the whole record. */
    @Test fun anEditedAgentsOldAddressGoesFromHereToo() = runBlocking {
        val key = stringPreferencesKey("job_runs_v2")
        fun agent(id: String, url: String) = app.talaria.data.AgentConfig(id, id, url, 0)
        store.upsertAgent(agent("a", "https://one.example"), null); store.upsertAgent(agent("b", "https://two.example"), null)
        assertNotNull(runs().at("https://one.example").reserve("1")); assertNotNull(runs().at("https://two.example").reserve("1"))
        store.upsertAgent(agent("a", "https://moved.example"), null)
        store.removeAgent("a")
        ds.data.first()[key]!!.let { assertTrue(it, "one.example" !in it && "two.example" in it) }
        store.upsertAgent(agent("b", "https://moved.example"), null); store.removeAgent("b")
        assertNull(ds.data.first()[key])
    }
}

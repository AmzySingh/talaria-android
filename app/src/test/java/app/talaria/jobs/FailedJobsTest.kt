package app.talaria.jobs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.talaria.api.HermesClient
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import app.talaria.data.Ending
import app.talaria.data.KeyRefused
import app.talaria.data.SecretCipher
import app.talaria.data.SoftCipher
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** OUT-2 (#197): the look at an agent's jobs for "1 failed" on Chats is made once in half an hour, whatever happens in between. */
class FailedJobsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = FakeHermes(); private val moved = FakeHermes()
    private val io = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var refuse = false
    private val cipher = SoftCipher().let { real -> object : SecretCipher by real { override fun encrypt(plain: String): String = if (refuse) throw KeyRefused(java.security.ProviderException()) else real.encrypt(plain) } }
    private val store by lazy { AppStore(PreferenceDataStoreFactory.create(scope = io) { File(tmp.root, "p.preferences_pb") }, cipher) }
    private val agents = MutableStateFlow(listOf(AgentConfig("a", "Cloud", fake.baseUrl, 0xFF5EEAD4)))
    private var elapsed = 5_000_000L; private var wall = 1_800_000_000_000L; private var may = true
    /** Asked this many times more, the app is locked. */
    private var mayFor = Int.MAX_VALUE
    @Before fun setUp() { runBlocking { store.upsertAgent(agents.value[0], fake.apiKey) } }
    @After fun tearDown() { io.cancel(); fake.close(); moved.close() }

    private fun looks(boot: String = "1") = FailedJobs(store, agents, { id -> agents.value.firstOrNull { it.id == id }?.let { HermesClient(it.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()) } }, { may && mayFor-- > 0 }, { elapsed }, boot) { wall }
    private val jobs by lazy { looks() }
    private fun pass(minutes: Long) { elapsed += minutes * 60_000; wall += minutes * 60_000 }
    private fun reads(f: FakeHermes = fake) = f.requests.count { it.path == "/api/jobs" }
    private fun count(j: FailedJobs = jobs) = runBlocking { j.count.first() }
    private fun look(j: FailedJobs = jobs) = runBlocking { j.look() }
    private fun job(id: String, status: String?, at: String = "2026-12-21T06:00:00+00:00", f: FakeHermes = fake) = f.addJob(id, id, extra = buildJsonObject { if (status != null) { put("last_run_at", at); put("last_status", status) } })

    /** Nor does a later run that was cut off take away a failure nobody has seen. */
    @Test fun aRunCutOffAfterAFailureLeavesIt() {
        fake.addJob("aaaaaaaaaaa1", "Backup", extra = buildJsonObject { put("last_run_at", "2026-12-21T06:00:00+00:00"); put("last_status", "error"); put("latest_execution", buildJsonObject { put("id", "x"); put("status", "unknown"); put("claimed_at", "2026-12-22T06:00:00+00:00") }) }); look()
        assertEquals(1, count())
    }

    @Test fun onlyAFailedLastRunCounts() {
        job("aaaaaaaaaaa1", "error"); job("aaaaaaaaaaa2", "failed"); job("aaaaaaaaaaa3", "ok"); job("aaaaaaaaaaa4", null); job("aaaaaaaaaaa5", "unknown"); look()
        assertEquals(2, count())
    }

    @Test fun oneRequestInHalfAnHourWhateverHappens() {
        look(); assertEquals(1, reads()); pass(29); look(); assertEquals("a refresh inside that time", 1, reads())
        runBlocking { listOf(async(Dispatchers.IO) { jobs.look() }, async(Dispatchers.IO) { jobs.look() }).awaitAll() }; assertEquals(1, reads())
        look(looks()); assertEquals("the app closed and opened again", 1, reads())
        wall += 24 * 3_600_000L; look(); assertEquals("the phone's clock set forward", 1, reads()); wall -= 24 * 3_600_000L
        pass(1); runBlocking { listOf(async(Dispatchers.IO) { jobs.look() }, async(Dispatchers.IO) { looks().look() }).awaitAll() }; assertEquals("two at once are one", 2, reads())
        elapsed = 1_000; look(looks(boot = "2")); assertEquals("the phone restarted: by its clock", 2, reads()); wall += 31 * 60_000; look(looks(boot = "2")); assertEquals(3, reads())
    }

    @Test fun aFailedReadSaysNothingAndIsntTriedAgainSooner() {
        job("aaaaaaaaaaa1", "error"); fake.jobsStatus = 500; look(); assertEquals(0, count()); assertEquals(1, reads()); pass(10); look(); assertEquals(1, reads())
        fake.jobsStatus = 200; pass(20); look(); assertEquals(1, count())
        fake.reachable = false; pass(30); look(); assertEquals("what was known stays", 1, count())
    }

    @Test fun neverWhileLockedOrAway() { may = false; look(); assertEquals(0, reads()); may = true; look(); assertEquals("and that cost no turn", 1, reads())
        pass(30); mayFor = 1; look(); assertEquals("locked just before the request", 1, reads()) }

    @Test fun seenOnScheduledIsNoLongerNewsUntilItFailsAgain() {
        job("aaaaaaaaaaa1", "error"); look(); assertEquals(1, count()); runBlocking { jobs.opened(listOf("a")) }; assertEquals(0, count())
        pass(30); look(); assertEquals("the same run", 0, count())
        fake.setJob("aaaaaaaaaaa1", buildJsonObject { put("last_run_at", "2026-12-22T06:00:00+00:00") }); pass(30); look(); assertEquals("a later run failed too", 1, count())
        // Scheduled showed a failure no look had found yet: the next look doesn't call it news.
        job("aaaaaaaaaaa2", "error"); runBlocking { jobs.shown("a", looksAt()) }; assertEquals(0, count()); pass(30); look(); assertEquals(0, count())
    }
    private suspend fun looksAt() = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()).jobs().map(Job::parse)

    @Test fun anotherAddressIsAnotherMachine() {
        job("aaaaaaaaaaa1", "error"); look(); assertEquals(1, count())
        agents.value = listOf(agents.value[0].copy(baseUrl = moved.baseUrl)); assertEquals("the old machine's failures aren't this one's", 0, count())
        look(); assertEquals("still one look in half an hour", 0, reads(moved)); pass(30); look(); assertEquals(1, reads(moved)); assertEquals(0, count())
    }

    @Test fun nothingIsKeptOfAnAgentThatIsGone() {
        job("aaaaaaaaaaa1", "error"); look(); runBlocking { store.removeAgent("a"); assertTrue(store.jobLooks.first().isEmpty()); jobs.look(); assertTrue(store.jobLooks.first().isEmpty()) }; assertEquals("nor asked", 1, reads())
    }

    // ---- #193: how a task ended goes with its unread mark, its words encrypted ----

    private val key = chatKey("a", "s"); private val other = chatKey("a", "t")
    private fun news() = runBlocking { store.news.first() }
    private fun raw() = File(tmp.root, "p.preferences_pb").readBytes().toString(Charsets.ISO_8859_1)

    @Test fun anEndingComesAndGoesWithTheUnreadMark() = runBlocking {
        val e = Ending(Ending.How.Finished, 7, "The zebra line."); store.setEnded(key, e); store.setEnded(other, e)
        assertEquals(setOf(key, other), news().unread); assertEquals(e, news().endings[key]); assertFalse("never in the clear", "zebra" in raw())
        store.setUnread(key, false); assertEquals(setOf(other), news().unread); assertEquals(setOf(other), news().endings.keys)
        store.forgetEndingLines(); assertEquals("cleared with the saved previews", Ending(Ending.How.Finished, 7), news().endings[other])
        store.forgetCounts { it == other }; assertTrue("a chat deleted", news().endings.isEmpty())
        store.setEnded(key, e); store.removeAgent("a"); assertTrue(news().endings.isEmpty()); store.setEnded(key, e); assertTrue("nothing for an agent that is gone", news().endings.isEmpty() && news().unread.isEmpty())
    }

    @Test fun aKeyStoreThatRefusesCostsOnlyTheLine() = runBlocking {
        refuse = true; store.setEnded(key, Ending(Ending.How.Failed, 7, "zebra")); assertEquals(Ending(Ending.How.Failed, 7), news().endings[key]); assertTrue(key in news().unread); assertFalse("zebra" in raw())
    }
}

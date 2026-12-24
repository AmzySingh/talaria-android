package app.talaria.chat

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.talaria.api.HermesClient
import app.talaria.data.AppStore
import app.talaria.data.SoftCipher
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #110 review: /branch's own id is kept, across a lost answer, leaving the chat and a restart, until the copy is known to be there or not. */
class ForksTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = FakeHermes()
    private val store by lazy { AppStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "t.preferences_pb") }, SoftCipher()) }
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
    @After fun tearDown() = fake.close()

    private fun forkIds() = fake.requests.filter { it.method == "POST" && it.path.endsWith("/fork") }.map { it.json()["id"]?.jsonPrimitive?.content }
    private fun chat() = with(fake) { newSession("Web server").also { it.addMessage(msg("user", "q")); it.addMessage(msg("assistant", "a")) } }
    /** The copy is made but its answer is lost, and so is the look for it (a GET is tried again by itself: more than once). */
    private fun Forks.lost(s: FakeHermes.Session): Forks.Outcome {
        fake.forkDropsReply.set(1); fake.sessionGetDropsReply.set(5)
        return make(s).also { fake.sessionGetDropsReply.set(0) }
    }
    private fun Forks.make(s: FakeHermes.Session, c: HermesClient = client) = runBlocking { branch(c, "a1", s.id) }

    @Test fun aLostAnswerIsTriedAgainWithTheSameId() {
        val s = chat(); val forks = Forks(store)
        assertEquals("not yet seen to keep the id: nothing promised", Forks.Outcome.Unknown(again = false), forks.lost(s))
        val made = forks.make(s) // looked for first, and found
        assertTrue("$made", made is Forks.Outcome.Made && made.earlier)
        assertEquals(2, fake.sessions.size)
        assertEquals(forkIds().first(), (made as Forks.Outcome.Made).fork.id)
        assertEquals("the same id both times", 1, forkIds().distinct().size)
    }

    @Test fun theIdOutlivesTheScreenAndTheApp() {
        val s = chat()
        Forks(store).lost(s)
        assertTrue(Forks(store).make(s) is Forks.Outcome.Made) // a new screen, or the app started again: the same storage
        assertEquals(2, fake.sessions.size); assertEquals(1, forkIds().distinct().size)
    }

    /** #159: an earlier try is looked for before anything is posted again; a look without an answer posts nothing. */
    @Test fun aSecondTryLooksBeforeItPosts() {
        val s = chat(); val forks = Forks(store)
        forks.lost(s)
        fake.sessionGetDropsReply.set(5)
        assertTrue(forks.make(s) is Forks.Outcome.Unknown); assertEquals("nothing posted on a guess", 1, forkIds().size)
        fake.sessionGetDropsReply.set(0)
        assertTrue(forks.make(s) is Forks.Outcome.Made); assertEquals("found without a second post", 1, forkIds().size)
    }

    /** The earlier one lands between the look (a 404) and the second post: 409 `session_exists`, then that copy. */
    @Test fun oneThatLandsMeanwhileIsFoundByItsId() {
        val s = chat(); val forks = Forks(store)
        forks.lost(s); fake.sessionGetMisses.set(1)
        val made = forks.make(s)
        assertTrue("$made", made is Forks.Outcome.Made && made.earlier)
        assertEquals(2, forkIds().size); assertEquals(1, forkIds().distinct().size); assertEquals(2, fake.sessions.size)
    }

    /** A first try that never left the phone leaves nothing to look for: the next one is as good as new. */
    @Test fun oneThatNeverLeftIsNotLookedForLater() {
        val s = chat(); val forks = Forks(store)
        val dead = java.net.ServerSocket(0).use { it.localPort }
        assertTrue(forks.make(s, HermesClient("http://127.0.0.1:$dead".toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())) is Forks.Outcome.Refused)
        val made = forks.make(s)
        assertTrue("$made", made is Forks.Outcome.Made && !made.earlier); assertEquals(1, forkIds().size)
        assertTrue("no look for a copy never asked for", fake.requests.none { it.method == "GET" })
    }

    /** Offline is a clear "not sent" for this try only: the earlier one may have made the copy, so its id stays. */
    @Test fun offlineAfterAnUncertainTryKeepsTheId() {
        val s = chat(); val forks = Forks(store)
        forks.lost(s)
        val dead = java.net.ServerSocket(0).use { it.localPort }
        val offline = HermesClient("http://127.0.0.1:$dead".toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        assertTrue(forks.make(s, offline) is Forks.Outcome.Refused)
        assertTrue(forks.make(s) is Forks.Outcome.Made)
        assertEquals(2, fake.sessions.size); assertEquals(1, forkIds().distinct().size)
    }

    /** Review 3: the promise only once this agent has kept the phone's id, and still after a restart. */
    @Test fun thePromiseComesOnceTheAgentKeptAnId() {
        val made = Forks(store).make(chat())
        assertTrue("a fresh copy isn't one made earlier", made is Forks.Outcome.Made && !made.earlier)
        assertEquals(Forks.Outcome.Unknown(again = true), Forks(store).lost(chat()))
    }

    /** Review 3: a copy the list has shown is known to be there: a later /branch of that chat makes a new one, not that again. */
    @Test fun aCopySeenInTheListIsntFoundAgainLater() {
        val s = chat(); val forks = Forks(store)
        forks.lost(s)
        runBlocking { forks.listed("a1", fake.sessions.keys.toList()) }
        val again = forks.make(s)
        assertTrue("$again", again is Forks.Outcome.Made && !again.earlier)
        assertEquals(3, fake.sessions.size); assertEquals(2, forkIds().distinct().size)
    }

    /** Review 3: "it's there", then "no such chat": refused, and the id goes, so /branch isn't stuck on it. */
    @Test fun aContradictionIsARefusal() {
        val s = chat(); val forks = Forks(store)
        fake.forkConflicts.set(1)
        assertTrue(forks.make(s) is Forks.Outcome.Refused)
        assertTrue(forks.make(s) is Forks.Outcome.Made)
        assertEquals(2, forkIds().distinct().size)
    }

    /** An agent that names the copy itself doesn't keep the phone's id: nothing then promises a second try is safe. */
    @Test fun anAgentThatNamesItsOwnCopyIsPromisedNothing() {
        fake.forkIgnoresId = true
        val forks = Forks(store)
        val made = forks.make(chat()) as Forks.Outcome.Made
        assertTrue(made.fork.id != forkIds().single())
        assertEquals(Forks.Outcome.Unknown(again = false), forks.lost(chat()))
    }
}

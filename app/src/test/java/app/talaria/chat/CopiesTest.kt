package app.talaria.chat

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.talaria.api.HermesClient
import app.talaria.data.AppStore
import app.talaria.data.SoftCipher
import app.talaria.fake.FakeHermes
import app.talaria.history.JobWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #159: which copy was made of a chat not started in Talaria, kept on the phone: ids only, gone with its agent and with either chat. */
class CopiesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = FakeHermes()
    private val file by lazy { File(tmp.root, "t.preferences_pb") }
    private val store by lazy { AppStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { file }, SoftCipher()) }
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
    @After fun tearDown() = fake.close()

    private fun chat(title: String) = with(fake) { newSession(title).also { it.addMessage(msg("user", "Secret words")); it.addMessage(msg("assistant", "a")) } }
    private fun copy(of: FakeHermes.Session, agent: String = "a1", keep: Boolean = true) = runBlocking { (Forks(store).branch(client, agent, of.id, keep) as Forks.Outcome.Made).fork.id }
    private fun copies() = runBlocking { store.copies.first() }

    @Test fun onlyIdsAreKeptAndOnlyWhenAsked() {
        val s = chat("Secret title"); val id = copy(s)
        assertEquals(mapOf("a1/${s.id}" to id), copies())
        val raw = file.readBytes().toString(Charsets.ISO_8859_1); assertFalse("Secret title" in raw || "Secret words" in raw)
        copy(chat("Branched"), keep = false); assertEquals("/branch as before", 1, copies().size)
    }

    @Test fun theyGoWithTheAgentAndWithEitherChat() {
        val (a, b, c) = listOf("A", "B", "C").map(::chat); val ofA = copy(a); copy(b); copy(c); val other = copy(chat("D"), agent = "a2")
        runBlocking { store.dropChat("a1/$ofA") }; assertNull("the copy was deleted", copies()["a1/${a.id}"])
        runBlocking { store.dropChat("a1/${b.id}") }; assertNull("the original was", copies()["a1/${b.id}"]); assertEquals(2, copies().size)
        runBlocking { store.removeAgent("a1") }; assertEquals(listOf(other), copies().values.toList())
    }

    /** Its answer was lost, and Chats has listed it since: the id asked for goes, and that there is a copy stays. */
    @Test fun oneListedAfterALostAnswerIsRemembered() {
        val s = chat("A"); fake.forkDropsReply.set(1); fake.sessionGetDropsReply.set(5)
        val forks = Forks(store); assertTrue(runBlocking { forks.branch(client, "a1", s.id, keep = true) } is Forks.Outcome.Unknown); fake.sessionGetDropsReply.set(0)
        val id = fake.sessions.keys.single { it != s.id }
        runBlocking { forks.listed("a1", listOf(id)) }; assertEquals(mapOf("a1/${s.id}" to id), copies())
    }

    /** The owner's own words about those instructions stay whole: only what Hermes alone writes, with the time after it, is taken out. */
    @Test fun wordsAboutTheInstructionsStay() {
        val hint = "[IMPORTANT: You are running as a scheduled cron job. DELIVERY: x.]"
        for (own in listOf("[IMPORTANT: You are running as a scheduled cron job. What does this mean?", hint, "$hint\nWhat is this?", "$hint\n\nWhat is this?", "$hint\n\nWhy?\n\n[CURRENT RUN TIME: now]\n\nx"))
            assertEquals(own, JobWords.asked(own))
        assertFalse(JobWords.instructed("[IMPORTANT: You are running as a scheduled cron job. What…"))
    }

    @Test fun hermessInstructionsAreNoTitle() {
        fun offered(first: String) = FirstTitle.of(app.talaria.api.SessionDto("x", title = "Backup fork", rawPreview = first))
        assertNull(offered("[IMPORTANT: You are running as a scheduled cron job. DELIVER...")); assertEquals("Check the disks", offered("Check the disks"))
    }

    @Test fun aJobsWordsWithoutHermess() {
        assertEquals("As typed", JobWords.asked("As typed")); assertEquals("[IMPORTANT: buy milk]", JobWords.asked("[IMPORTANT: buy milk]"))
        val hint = "[IMPORTANT: You are running as a scheduled cron job. DELIVERY: x. Say \"[SILENT]\" if so.]\n\n"
        assertEquals("Check.", JobWords.asked(hint + "[CURRENT RUN TIME: Tuesday, 2026-12-22 07:00 CET (UTC+01:00)]\n\nCheck.")); assertEquals("Check.", JobWords.asked("[IMPORTANT: The user has invoked the \"x\" skill.]\n\nSkill.\n\n" + hint + "[CURRENT RUN TIME: Tuesday]\n\nCheck."))
        assertEquals(JobWords.NOTHING to "", JobWords.result("NO_REPLY")); assertEquals(null to "Silent night", JobWords.result("Silent night"))
    }
}

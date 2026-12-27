package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Current Hermes answers 500: the app must not ask again for every chat that opens. */
class SkillCatalogTest {
    private val fake = FakeHermes()
    private var client = new()
    private var t = 1_000L
    private val c = SkillCatalog({ client }, { t })
    private fun new() = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
    private fun asks() = fake.requests.count { it.path == "/v1/skills" }
    private fun load() = runBlocking { c.load("a") }
    @After fun tearDown() = fake.close()

    @Test fun aFailureIsNotAskedAgainForAWhile() {
        fake.skillsStatus = 500
        repeat(5) { load() }
        assertEquals(1, asks())
        t += SkillCatalog.AGAIN_MS - 1; load(); assertEquals(1, asks())
        t += 1; load(); assertEquals(2, asks())
        fake.skillsStatus = 200
        load(); assertEquals(2, asks())
        t += SkillCatalog.AGAIN_MS; load(); load()
        assertEquals(3, asks()); assertTrue(c.skills.value.containsKey("a"))
    }

    /** SEND-17: a skill added on the agent shows without restarting the app; until the new list is in (or if it fails), the old one stays. */
    @Test fun aNewSkillShowsWhenTheListHasGrownOld() {
        fun names() = c.skills.value.getValue("a").map { it.name }
        load(); fake.skills = fake.skills + ("code-review" to "Reads a change")
        t += 10 * 60_000L - 1; load(); assertEquals(1, asks()); assertEquals(listOf("disk-report"), names())
        t += 1; fake.skillsStatus = 500; load(); assertEquals(2, asks()); assertEquals("the old list is kept", listOf("disk-report"), names())
        load(); assertEquals("a failure still waits", 2, asks())
        fake.skillsStatus = 200; t += SkillCatalog.AGAIN_MS; load(); assertEquals(listOf("disk-report", "code-review"), names())
    }

    @Test fun aNewAddressOrKeyIsAskedAtOnce() {
        fake.skillsStatus = 500; load(); client = new(); load(); load()
        assertEquals(2, asks())
    }

    @Test fun severalAtOnceAskOnce() {
        fake.skillsStatus = 500
        repeat(20) {
            t += SkillCatalog.AGAIN_MS; val before = asks()
            val gate = java.util.concurrent.CyclicBarrier(8)
            List(8) { kotlin.concurrent.thread { gate.await(); load() } }.forEach { it.join() }
            assertEquals(before + 1, asks())
        }
    }

    @Test fun anotherMachinesSkillsAreNotKeptAndItsOwnAreLoaded() {
        load(); assertTrue(c.skills.value.getValue("a").isNotEmpty())
        fake.skillsStatus = 500; client = new(); load()
        assertEquals(2, asks()); assertTrue("a" !in c.skills.value)
        fake.skillsStatus = 200; t += SkillCatalog.AGAIN_MS; load()
        assertTrue("a" in c.skills.value)
    }

    @Test fun aLateAnswerOfTheOldMachineIsDropped() {
        fake.skillsDelayMs = 500
        val old = kotlin.concurrent.thread { load() }
        while (asks() == 0) Thread.sleep(10)
        fake.skillsStatus = 500; fake.skillsDelayMs = 0; client = new(); load()
        old.join()
        assertTrue("a" !in c.skills.value)
    }

    @Test fun aLateAnswerIsDroppedEvenIfNobodyAskedTheNewMachineYet() {
        fake.skillsDelayMs = 400
        val old = kotlin.concurrent.thread { load() }
        while (asks() == 0) Thread.sleep(10)
        client = new(); old.join()
        assertTrue("a" !in c.skills.value)
        fake.skillsDelayMs = 0; load()
        assertEquals(2, asks()); assertTrue("a" in c.skills.value)
    }

    @Test fun leavingTheChatEarlyDoesntCountAsAsked() = runBlocking {
        fake.skillsDelayMs = 400
        val job = async(kotlinx.coroutines.Dispatchers.IO) { c.load("a") }
        while (asks() == 0) kotlinx.coroutines.delay(10)
        job.cancel(); job.join(); fake.skillsDelayMs = 0
        c.load("a")
        assertEquals(2, asks()); assertTrue("a" in c.skills.value)
    }

    /** Two chats with one agent, the first left while it is still asking: the second one asks then. */
    @Test fun theNextChatAsksWhenTheOneThatAskedIsLeft() = runBlocking {
        fake.skillsDelayMs = 2_000
        val first = async(kotlinx.coroutines.Dispatchers.IO) { c.load("a") }
        while (asks() == 0) kotlinx.coroutines.delay(10)
        val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.load("a") }
        assertEquals("one question at a time", 1, asks())
        fake.skillsDelayMs = 0; first.cancel(); first.join(); second.await()
        assertEquals(2, asks()); assertTrue("a" in c.skills.value)
    }
}

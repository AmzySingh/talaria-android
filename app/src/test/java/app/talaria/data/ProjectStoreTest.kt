package app.talaria.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.api.HermesJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** A Keystore that can refuse to seal, as the real one can (key lookup, init, encryption). */
class RefusingCipher(private val inner: SecretCipher = SoftCipher()) : SecretCipher {
    @Volatile var refuse = false
    override fun encrypt(plain: String): String = if (refuse) throw java.security.ProviderException("Keystore refused") else inner.encrypt(plain)
    override fun decrypt(blob: String) = inner.decrypt(blob)
}

/** #118 review r1: one damaged project hides nothing else, and a refused seal is a save error the owner can retry. */
class ProjectStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = stringPreferencesKey("local_projects_v1")
    private val records = ListSerializer(ProjectRecord.serializer())

    private fun store(cipher: SecretCipher): Pair<AppStore, DataStore<Preferences>> {
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "p.preferences_pb") }
        return AppStore(ds, cipher) to ds
    }
    private suspend fun twoAgents(s: AppStore) {
        s.upsertAgent(AgentConfig("a1", "Homelab", "https://h.ts.net:8443", 0xFF5EEAD4), "k1")
        s.upsertAgent(AgentConfig("a2", "AtomGPU", "https://g.ts.net:8443", 0xFFA5B4FC), "k2")
    }
    private fun project(id: String, name: String, decisions: String = "", s1: String = "s-$id-1", s2: String = "s-$id-2") =
        LocalProject(id, name, listOf(ProjectChat("a1", s1, "Chat $s1"), ProjectChat("a2", s2, "Chat $s2")), decisions)
    private suspend fun damage(ds: DataStore<Preferences>, id: String) = ds.updateData { p ->
        p.toMutablePreferences().also { m ->
            val list = HermesJson.decodeFromString(records, m[key]!!)
            m[key] = HermesJson.encodeToString(records, list.map { if (it.id == id) it.copy(sealed = "garbage") else it })
        }
    }

    @Test fun oneUnreadableProjectLeavesTheOthersUsableAndRemovable() = runBlocking {
        val (s, ds) = store(SoftCipher())
        twoAgents(s)
        s.saveProject(project("good", "Replace the NAS"))
        s.saveProject(project("bad", "Broken one"))
        damage(ds, "bad")
        val shelf = s.projectShelf.first()
        assertEquals(listOf("Replace the NAS"), shelf.projects.map { it.name })
        assertEquals(listOf("bad"), shelf.unreadable)
        assertEquals(listOf("Replace the NAS"), s.projects.first().map { it.name })
        // The healthy one still saves its decisions; the damaged one says so rather than being overwritten.
        s.setProjectDecisions("good", "Keep the old disks")
        assertEquals("Keep the old disks", s.projects.first().single().decisions)
        try { s.setProjectDecisions("bad", "x"); fail("a damaged project isn't overwritten") } catch (_: IOException) { }
        s.removeProjects(setOf("bad"))
        assertEquals(emptyList<String>(), s.projectShelf.first().unreadable)
        assertEquals(listOf("good"), s.projects.first().map { it.id })
    }

    @Test fun removingAnAgentStillSweepsItsUnreadableProjects() = runBlocking {
        val (s, ds) = store(SoftCipher())
        twoAgents(s)
        s.saveProject(project("good", "Replace the NAS"))
        s.saveProject(project("bad", "Broken one", s1 = "other-chat"))
        damage(ds, "bad")
        s.dropChat(chatKey("a1", "other-chat"))
        assertEquals(ProjectShelf(listOf(project("good", "Replace the NAS")), emptyList()), s.projectShelf.first())
        s.saveProject(project("bad2", "Broken two"))
        damage(ds, "bad2")
        s.removeAgent("a2")
        assertEquals(ProjectShelf(emptyList(), emptyList()), s.projectShelf.first())
    }

    @Test fun aRefusedSealIsARetryableSaveErrorThatKeepsTheOldRecord() = runBlocking {
        val cipher = RefusingCipher()
        val (s, _) = store(cipher)
        twoAgents(s)
        s.saveProject(project("p1", "Replace the NAS", "Old note"))
        cipher.refuse = true
        try { s.saveProject(project("p2", "New one")); fail("refused seal") } catch (e: IOException) { assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it is java.security.ProviderException }) }
        try { s.setProjectDecisions("p1", "New note"); fail("refused seal") } catch (_: IOException) { }
        assertEquals(listOf("Old note"), s.projects.first().map { it.decisions })
        cipher.refuse = false
        s.setProjectDecisions("p1", "New note")
        s.saveProject(project("p2", "New one"))
        assertEquals(listOf("New note", ""), s.projects.first().map { it.decisions })
    }

    /** DATA-1: only a change to the projects themselves opens their encrypted copies again. */
    @Test fun savingOtherThingsDoesNotOpenTheProjectsAgain() = runBlocking<Unit> {
        val opened = java.util.concurrent.atomic.AtomicInteger()
        val soft = SoftCipher()
        val (s, _) = store(object : SecretCipher {
            override fun encrypt(plain: String) = soft.encrypt(plain)
            override fun decrypt(blob: String): String? { opened.incrementAndGet(); return soft.decrypt(blob) }
        })
        twoAgents(s)
        s.saveProject(project("p1", "Replace the NAS")); s.saveProject(project("p2", "Move the rack"))
        val seen = java.util.concurrent.CopyOnWriteArrayList<ProjectShelf>()
        val job = CoroutineScope(Dispatchers.IO).launch { s.projectShelf.collect { seen += it } }
        withTimeout(5_000) { while (seen.isEmpty()) delay(10) }
        val before = opened.get()
        repeat(5) { s.setDrafts(mapOf("a1/s1" to ChatDraft("typing $it"))); delay(50) }
        delay(200)
        assertEquals("nothing is opened again", before, opened.get()); assertEquals(1, seen.size)
        s.setProjectDecisions("p1", "Keep the old disks")
        withTimeout(5_000) { while (seen.last().projects.none { it.decisions == "Keep the old disks" }) delay(10) }
        job.cancel()
    }

    /** A key store that refuses for a moment: nothing readable is removed, and the list comes right without anything being saved. */
    @Test fun aBriefRefusalRemovesNothingAndHeals() = runBlocking<Unit> {
        val soft = SoftCipher(); var refuse = false
        val (s, ds) = store(object : SecretCipher {
            override fun encrypt(plain: String) = if (refuse) throw KeyRefused(java.security.ProviderException("refused")) else soft.encrypt(plain)
            override fun decrypt(blob: String): String? = if (refuse) null else soft.decrypt(blob)
        })
        twoAgents(s)
        s.saveProject(project("p1", "Replace the NAS", "Keep the old disks")); s.saveProject(project("p2", "Move the rack"))
        refuse = true
        val seen = java.util.concurrent.CopyOnWriteArrayList<ProjectShelf>()
        val job = CoroutineScope(Dispatchers.IO).launch { s.projectShelf.collect { seen += it } }
        withTimeout(5_000) { while (seen.isEmpty()) delay(10) }
        assertEquals(setOf("p1", "p2"), seen.last().unreadable.toSet())
        val asked = runCatching { s.removeProjects(setOf("p1", "p2")) }
        refuse = false
        withTimeout(10_000) { while (seen.last().projects.size != 2) delay(20) }
        job.cancel()
        assertTrue("said, not taken for damaged", asked.exceptionOrNull() is IOException)
        assertEquals("Keep the old disks", s.projects.first().first { it.id == "p1" }.decisions)
        damage(ds, "p2"); s.removeProjects(setOf("p1", "p2")) // asked for both while both looked damaged: only the one that still is goes
        assertEquals(listOf("p1"), s.projects.first().map { it.id }); assertTrue(s.projectShelf.first().unreadable.isEmpty())
    }

    /** One that is refused a single time, while the key store works for the rest, isn't taken for damaged. */
    @Test fun aSingleRefusalRemovesNothing() = runBlocking<Unit> {
        val soft = SoftCipher(); var refuseOnce = false
        val (s, _) = store(object : SecretCipher {
            override fun encrypt(plain: String) = soft.encrypt(plain)
            override fun decrypt(blob: String): String? = soft.decrypt(blob).let { if (refuseOnce && it != "ok") { refuseOnce = false; null } else it }
        })
        twoAgents(s); s.saveProject(project("p1", "Replace the NAS", "Keep the old disks"))
        refuseOnce = true; s.removeProjects(setOf("p1"))
        assertEquals("it was refused", false, refuseOnce); assertEquals(listOf("p1"), s.projects.first().map { it.id })
    }
}

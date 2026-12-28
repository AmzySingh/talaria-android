package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

/** A software key stands in for the Android Keystore on the JVM; the GCM framing is the same. */
class SoftCipher : SecretCipher {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    override fun encrypt(plain: String) = GcmBox.seal(key, plain)
    override fun decrypt(blob: String) = GcmBox.open(key, blob)
}

class AppStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(cipher: SecretCipher = SoftCipher()): Pair<AppStore, File> {
        val f = File(tmp.root, "t.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { f }
        return AppStore(ds, cipher) to f
    }

    @Test fun settingsThatCannotBeReadCountAsLocked() = runBlocking {
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "bad.preferences_pb") }
        val s = AppStore(ds, SoftCipher())
        assertFalse(s.settings.first().appLock) // never set
        ds.updateData { p -> p.toMutablePreferences().also { it[androidx.datastore.preferences.core.stringPreferencesKey("settings_v1")] = "{broken" } }
        assertTrue(s.settings.first().appLock)
    }

    @Test fun keysAreEncryptedAtRestAndWriteOnly() = runBlocking {
        val (s, file) = store()
        val secret = "hermes-secret-key-0123456789"
        s.upsertAgent(AgentConfig("a1", "Local", "https://h.ts.net:8443", 0xFF5EEAD4), secret)
        assertEquals(secret, s.apiKeyFor("a1", "https://h.ts.net:8443"))
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(secret))
        // Editing without a new key keeps the old one.
        s.upsertAgent(AgentConfig("a1", "Local 2", "https://h.ts.net:8443", 0xFF5EEAD4), null)
        assertEquals(secret, s.apiKeyFor("a1", "https://h.ts.net:8443"))
        assertEquals("Local 2", s.agentsNow().single().name)
        s.removeAgent("a1")
        assertNull(s.apiKeyFor("a1", "https://h.ts.net:8443")); assertTrue(s.agentsNow().isEmpty())
    }

    /** A read that fails while the app is open is read again, not a crash (the screens watch these). */
    @Test fun aReadThatFailsWhileOpenIsReadAgain() = runBlocking {
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "flaky.preferences_pb") }
        AppStore(ds, SoftCipher()).setUnread("a1/s1", true)
        val fails = java.util.concurrent.atomic.AtomicInteger(1)
        val flaky = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = kotlinx.coroutines.flow.flow<androidx.datastore.preferences.core.Preferences> { if (fails.getAndDecrement() > 0) throw java.io.IOException("busy") else emitAll(ds.data) }
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = ds.updateData(transform)
        }
        assertEquals(setOf("a1/s1"), kotlinx.coroutines.withTimeout(15_000) { AppStore(flaky, SoftCipher()).unread.first() })
    }

    /** The same for what is read once, at the start: the replies only the phone holds, and the repeated questions it hides. */
    @Test fun whatAStartCouldNotReadIsReadAgain() = runBlocking {
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "start.preferences_pb") }
        val saved = AppStore(ds, SoftCipher()); val reply = KeptReply("go", 1, "The disk is fine."); saved.setKeptReply("a1/s1|t", reply); saved.addDeferredRows("a1/s1", setOf("7"))
        fun flaky(): AppStore {
            val fails = java.util.concurrent.atomic.AtomicInteger(1)
            return AppStore(object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
                override val data = kotlinx.coroutines.flow.flow<androidx.datastore.preferences.core.Preferences> { if (fails.getAndDecrement() > 0) throw java.io.IOException("busy") else emitAll(ds.data) }
                override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = ds.updateData(transform)
            }, SoftCipher())
        }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> })
        try {
            val kept = KeptReplies(flaky(), scope); val rows = DeferredRows(flaky(), scope)
            kotlinx.coroutines.withTimeoutOrNull(20_000) { while (kept.of("a1/s1").isEmpty() || rows.of("a1/s1").isEmpty()) kotlinx.coroutines.delay(20) }
            assertEquals(mapOf("t" to reply), kept.of("a1/s1")); assertEquals(setOf("7"), rows.of("a1/s1"))
        } finally { scope.cancel() }
    }

    /** The parked push is gone (1.8.26): what an older version saved for it, secrets included, is forgotten. */
    @Test fun oldPushStateIsForgotten() = runBlocking {
        val file = File(tmp.root, "push.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { file }
        val s = AppStore(ds, SoftCipher())
        ds.updateData { p -> p.toMutablePreferences().also { it[androidx.datastore.preferences.core.stringPreferencesKey("push_v1")] = "{\"agent-0\":{\"auth\":\"push-secret-value\"}}"; it[androidx.datastore.preferences.core.stringPreferencesKey("device_id")] = "did-1" } }
        s.forgetPush()
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("push-secret-value"))
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("did-1"))
    }

    /** Removing an agent leaves nothing of its chats on the phone (unsent words, counts, unread marks); another agent's stay. */
    @Test fun removingAnAgentForgetsItsChats() = runBlocking {
        val (s, file) = store()
        s.upsertAgent(AgentConfig("a1", "Local", "https://h.ts.net:8443", 0xFF5EEAD4), "key-one-0123456789abcdef")
        s.upsertAgent(AgentConfig("a2", "Cloud", "https://c.ts.net:8443", 0xFF5EEAD4), "key-two-0123456789abcdef")
        s.setUndelivered("a1/s1", "restart nginx on the old box"); s.setUndelivered("a2/s1", "keep these words")
        s.setUnread("a1/s1", true, marked = true); s.setUnread("a2/s1", true)
        s.noteCounts(mapOf("a1/s1" to 3, "a2/s1" to 4), quiet = { false })
        s.removeAgent("a1")
        assertNull(s.undelivered("a1/s1")); assertEquals("keep these words", s.undelivered("a2/s1"))
        assertEquals(setOf("a2/s1"), s.unread.first())
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("nothing of a1's chats in storage", raw.contains("a1/"))
        assertTrue(raw.contains("a2/s1"))
    }

    /** Words that didn't reach a task wait until they are sent or dismissed: those of a later task join them, however that task ends. */
    @Test fun laterUndeliveredWordsJoinThoseThatWait() = runBlocking {
        val (s, _) = store(); val chat = chatKey("a1", "s1")
        s.removeRun("r1", undelivered = chat to "first"); s.removeRun("r2", undelivered = chat to "second")
        assertEquals("first\n\nsecond", s.undelivered(chat))
        s.replaceRun("r3", ActiveRun(null, "s1", "a1", localId = "r4"), undelivered = chat to "third")
        assertEquals("first\n\nsecond\n\nthird", s.undelivered(chat))
        s.setAdded(chat, emptyList(), undelivered = "fourth")
        assertEquals("each of them once", "first\n\nsecond\n\nthird\n\nfourth", s.undelivered(chat))
        s.removeRun("r4", undelivered = chatKey("a1", "s2") to "elsewhere"); s.removeRun("r5")
        assertEquals("another chat's stay apart", "first\n\nsecond\n\nthird\n\nfourth", s.undelivered(chat))
    }

    @Test fun keyIsOnlyReleasedForTheAddressItWasSavedWith() = runBlocking {
        val (s, _) = store()
        s.upsertAgent(AgentConfig("a1", "Local", "https://old.ts.net:8443", 0xFF5EEAD4), "old-key-0123456789abcdef")
        assertEquals("old-key-0123456789abcdef", s.apiKeyFor("a1", "https://old.ts.net:8443"))
        s.upsertAgent(AgentConfig("a1", "Local", "https://new.ts.net:8443", 0xFF5EEAD4), "new-key-0123456789abcdef")
        assertNull(s.apiKeyFor("a1", "https://old.ts.net:8443")) // a client left over for the old address gets nothing
        assertEquals("new-key-0123456789abcdef", s.apiKeyFor("a1", "https://new.ts.net:8443"))
    }

    @Test fun gcmUsesFreshIvEachTime() {
        val c = SoftCipher()
        assertNotEquals(c.encrypt("x"), c.encrypt("x"))
        assertNull(c.decrypt("garbage"))
    }

    @Test fun activeRunsSurvive() = runBlocking {
        val (s, _) = store()
        s.putRun(ActiveRun("r1", "s1", "a1", "hi", 5))
        assertEquals("hi", s.activeRuns().single().userText)
        s.removeRun("r1")
        assertTrue(s.activeRuns().isEmpty())
    }

    /** 1.9.5: a task saved by an older version, with the chat's title it no longer keeps, still reads. */
    @Test fun anOlderRecordWithATitleStillReads() = runBlocking {
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "old.preferences_pb") }
        ds.updateData { p -> p.toMutablePreferences().also { it[androidx.datastore.preferences.core.stringPreferencesKey("active_runs_v1")] = """[{"runId":"r1","sessionId":"s1","agentId":"a1","userText":"hi","chatTitle":"Disk space"}]""" } }
        assertEquals(listOf("hi"), AppStore(ds, SoftCipher()).activeRuns().map { it.userText })
    }

    @Test fun unreadMarks() = runBlocking {
        val (s, _) = store()
        s.setUnread("a/s", true)
        assertEquals(setOf("a/s"), s.unread.first())
        s.setUnread("a/s", false)
        assertTrue(s.unread.first().isEmpty())
    }

    /** #56: a chat the owner marked unread stays unread whatever reads its count later, until it's opened. */
    @Test fun aMarkedChatStaysUnreadUntilOpened() = runBlocking {
        val (st, _) = store()
        st.setUnread("a|1", true, marked = true)
        st.noteCounts(mapOf("a|1" to 5), { true }, seen = true) // a look that began before the mark, answering late
        assertTrue("still unread", "a|1" in st.unread.first())
        st.setUnread("a|1", false) // opened
        assertFalse("a|1" in st.unread.first())
        st.setUnread("a|1", true) // a reply while away: not a mark of the owner's
        st.noteCounts(mapOf("a|1" to 6), { true }, seen = true)
        assertFalse("seen clears a reply's unread", "a|1" in st.unread.first())
    }

    /** READ-1: read in one write, which says whether a reply waited: not the owner's own mark, but one that ended after it does. */
    @Test fun takingAChatAsReadSaysWhetherSomethingNewWaited() = runBlocking {
        val (st, _) = store()
        st.upsertAgent(AgentConfig("a1", "Local", "https://h.ts.net:8443", 0xFF5EEAD4), "key-one-0123456789abcdef")
        assertFalse("read already", st.takeUnread("a1/s"))
        st.setUnread("a1/s", true); assertTrue(st.takeUnread("a1/s")); assertTrue(st.unread.first().isEmpty()); assertFalse("once", st.takeUnread("a1/s"))
        st.setUnread("a1/s", true, marked = true); assertFalse("marked by hand", st.takeUnread("a1/s")); assertTrue(st.unread.first().isEmpty())
        st.setUnread("a1/s", true, marked = true); st.setEnded("a1/s", Ending(Ending.How.Finished, 1L, "Done")); assertTrue("ended after the mark", st.takeUnread("a1/s"))
    }

    /** #145: only how many were missed is kept, until the chat is read; endings an older version wrote are read as they were. */
    @Test fun howManyWereMissedIsKeptUntilTheChatIsRead() = runBlocking {
        val f = File(tmp.root, "e.preferences_pb"); val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { f }
        val st = AppStore(ds, SoftCipher()); st.upsertAgent(AgentConfig("a1", "Local", "https://h.ts.net:8443", 0xFF5EEAD4), "k")
        val missed = Ending(Ending.How.Finished, 5L, "Left it", approvals = 2, questions = 1)
        st.setEnded("a1/s", missed); assertEquals(missed, st.news.first().endings["a1/s"]); assertFalse("in the clear", "Left it" in f.readBytes().toString(Charsets.ISO_8859_1))
        st.forgetEndingLines(); assertEquals("its words went, not that", missed.copy(line = null), st.news.first().endings["a1/s"])
        st.takeUnread("a1/s"); assertTrue(st.news.first().endings.isEmpty())
        ds.updateData { p -> p.toMutablePreferences().also { it[androidx.datastore.preferences.core.stringPreferencesKey("endings_v1")] = """{"a1/old":{"how":"Finished","atMs":7}}""" } }
        assertEquals(Ending(Ending.How.Finished, 7L), st.news.first().endings["a1/old"])
    }

    /** A chat or an agent that's gone takes its unread mark with it; the marks kept are bounded. */
    @Test fun marksGoWithTheChatAndStayBounded() = runBlocking {
        val (st, _) = store()
        st.setUnread("a|1", true, marked = true); st.setUnread("b|2", true, marked = true)
        st.forgetCounts { it.startsWith("a|") }
        assertFalse("a|1" in st.unread.first()); assertTrue("b|2" in st.unread.first())
        st.noteCounts(mapOf("a|1" to 1), { true }, seen = false); st.setUnread("a|1", true); st.noteCounts(mapOf("a|1" to 2), { true }, seen = true)
        assertFalse("its old mark doesn't hold a new chat with that key", "a|1" in st.unread.first())
        repeat(AppStore.KEPT_MARKS + 20) { st.setUnread("c|$it", true, marked = true) }
        st.noteCounts(mapOf("c|0" to 1, "c|${AppStore.KEPT_MARKS + 19}" to 1), { true }, seen = true)
        assertFalse("the oldest marks aren't kept", "c|0" in st.unread.first())
        assertTrue("the newest are", "c|${AppStore.KEPT_MARKS + 19}" in st.unread.first())
    }

    // ---- DATA-1: a record that can't be read (damaged, or written by a newer version) ----
    private val draftsKey = androidx.datastore.preferences.core.stringPreferencesKey("drafts_v1")
    private val runsKey = androidx.datastore.preferences.core.stringPreferencesKey("active_runs_v1")
    private fun raw(): Triple<AppStore, androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, File> {
        val f = File(tmp.root, "r.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { f }
        return Triple(AppStore(ds, SoftCipher()), ds, f)
    }
    private suspend fun edit(ds: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, change: (String?) -> String, key: androidx.datastore.preferences.core.Preferences.Key<String>) {
        ds.updateData { p -> p.toMutablePreferences().also { it[key] = change(it[key]) } }
    }
    private fun file(c: Char) = app.talaria.attach.Attached(c.toString().repeat(32), "n.txt", app.talaria.attach.Attached.Kind.Text, 3)
    private val damaged = """{"text":"from a newer version","files":[{"id":"${"d".repeat(32)}","shape":2}]}"""

    @Test fun oneDraftThatCantBeReadLosesNoneOfTheOthers() = runBlocking {
        val (s, ds, f) = raw()
        s.setDrafts(mapOf("a1/s1" to ChatDraft("keep me", files = listOf(file('a'))), "a2/s1" to ChatDraft("me too")))
        edit(ds, { it!!.dropLast(1) + ",\"a1/s2\":$damaged}" }, draftsKey)
        assertEquals(mapOf("a1/s1" to "keep me", "a2/s1" to "me too"), s.drafts().mapValues { it.value.text })
        assertEquals("what it names is still its own", setOf("a".repeat(32), "d".repeat(32)), s.attachedIds())
        s.setDrafts(s.drafts() + ("a1/s1" to ChatDraft("changed")))
        s.moveSend(null, emptySet(), s.drafts() - "a2/s1")
        assertEquals(mapOf("a1/s1" to "changed"), s.drafts().mapValues { it.value.text })
        assertTrue("kept as it was", f.readBytes().toString(Charsets.UTF_8).contains("from a newer version"))
        s.removeAgent("a1")
        assertFalse("its agent's going takes it along", f.readBytes().toString(Charsets.UTF_8).contains("from a newer version"))
        assertEquals(emptySet<String>(), s.attachedIds())
    }

    @Test fun oneTaskThatCantBeReadLosesNoneOfTheOthers() = runBlocking {
        val (s, ds, f) = raw()
        s.putRun(ActiveRun("r1", "s1", "a1", "hi", files = listOf(file('a'))))
        edit(ds, { it!!.dropLast(1) + ",{\"runId\":\"r2\",\"agentId\":\"a2\",\"userText\":\"newer\",\"files\":\"a new shape\"}]" }, runsKey)
        assertEquals(listOf("r1"), s.activeRuns().map { it.runId })
        assertEquals("a list of files it can't be made out of names none", setOf("a".repeat(32)), s.attachedIds())
        s.putRun(ActiveRun("r3", "s3", "a1", "more")); s.removeRun("r1"); s.replaceRun("r3", ActiveRun("r4", "s3", "a1", "next"))
        assertEquals(listOf("r4"), s.activeRuns().map { it.runId })
        assertTrue("kept as it was", f.readBytes().toString(Charsets.UTF_8).contains("a new shape"))
        s.removeAgent("a2")
        assertFalse(f.readBytes().toString(Charsets.UTF_8).contains("a new shape"))
        assertEquals(emptySet<String>(), s.attachedIds())
    }

    /** Not even the list can be read: it is kept aside, as it was, until the last agent goes. The files it names are its own. */
    @Test fun aListThatCantBeReadAtAllIsKeptAside() = runBlocking {
        val (s, ds, f) = raw()
        s.upsertAgent(AgentConfig("a1", "Local", "https://h.ts.net:8443", 0xFF5EEAD4), "key-one-0123456789abcdef")
        edit(ds, { "{\"version\":2,\"runs\":[{\"text\":\"newer runs\",\"files\":[{\"id\":\"${"e".repeat(32)}\"}]}]}" }, runsKey)
        edit(ds, { "[\"newer drafts\"" }, draftsKey) // not even JSON: names nothing
        assertTrue(s.activeRuns().isEmpty()); assertTrue(s.drafts().isEmpty()); assertEquals(setOf("e".repeat(32)), s.attachedIds())
        s.putRun(ActiveRun("r1", "s1", "a1", "hi")); s.setDrafts(mapOf("a1/s1" to ChatDraft("typed")))
        assertEquals(listOf("r1"), s.activeRuns().map { it.runId }); assertEquals("typed", s.drafts()["a1/s1"]!!.text)
        val bytes = f.readBytes().toString(Charsets.UTF_8)
        assertTrue(bytes.contains("newer runs")); assertTrue(bytes.contains("newer drafts"))
        assertEquals(setOf("e".repeat(32)), s.attachedIds())
        s.removeAgent("a1")
        assertFalse("nothing of a removed agent stays", f.readBytes().toString(Charsets.UTF_8).let { "newer runs" in it || "newer drafts" in it })
    }

    /** A list that can't be read after one already kept aside is kept as well: neither is lost, and the files of both stay theirs. */
    @Test fun aSecondListThatCantBeReadIsKeptAsWell() = runBlocking {
        val (s, ds, f) = raw()
        s.upsertAgent(AgentConfig("a1", "Local", "https://h.ts.net:8443", 0xFF5EEAD4), "key-one-0123456789abcdef")
        edit(ds, { "{\"one-runs\":[{\"files\":[{\"id\":\"${"e".repeat(32)}\"}]}]}" }, runsKey); s.putRun(ActiveRun("r1", "s1", "a1", "hi"))
        edit(ds, { "{\"two-runs\":[{\"files\":[{\"id\":\"${"f".repeat(32)}\"}]}]}" }, runsKey); s.putRun(ActiveRun("r2", "s2", "a1", "hi"))
        edit(ds, { "{\"one-drafts\"" }, draftsKey); s.setDrafts(emptyMap()); edit(ds, { "{\"two-drafts\"" }, draftsKey); s.setDrafts(emptyMap())
        val bytes = f.readBytes().toString(Charsets.UTF_8)
        for (w in listOf("one-runs", "two-runs", "one-drafts", "two-drafts")) assertTrue(w, bytes.contains(w))
        assertEquals(setOf("e".repeat(32), "f".repeat(32)), s.attachedIds())
        assertEquals(listOf("r2"), s.activeRuns().map { it.runId })
    }

    /** A deleted chat takes its damaged draft and tasks along; one whose agent is named only loosely goes with that agent. */
    @Test fun whatCantBeReadGoesWithItsChatAndAgent() = runBlocking {
        val (s, ds, f) = raw()
        s.setDrafts(mapOf("a1/s1" to ChatDraft("keep me")))
        edit(ds, { it!!.dropLast(1) + ",\"a1/s2\":$damaged}" }, draftsKey)
        fun task(sid: String, c: Char) = "{\"runId\":\"r$c\",\"agentId\":\"a1\",\"sessionId\":\"$sid\",\"userText\":\"task of $sid\",\"files\":[{\"id\":\"${c.toString().repeat(32)}\",\"shape\":2}]}"
        edit(ds, { "[{\"runId\":\"r2\",\"agent\":{\"id\":\"a2\"},\"userText\":\"newer\"},${task("s2", 'c')},${task("s1", 'b')}]" }, runsKey)
        s.dropChat("a1/s2")
        assertFalse(f.readBytes().toString(Charsets.UTF_8).contains("from a newer version")); assertEquals("keep me", s.drafts()["a1/s1"]!!.text)
        assertFalse(f.readBytes().toString(Charsets.UTF_8).contains("task of s2")); assertTrue("another chat's stays", f.readBytes().toString(Charsets.UTF_8).contains("task of s1"))
        assertEquals(setOf("b".repeat(32)), s.attachedIds())
        s.removeAgent("a2")
        assertFalse(f.readBytes().toString(Charsets.UTF_8).contains("newer"))
    }

    /** #110 review: a /branch's own id goes with its chat and with its agent, and only theirs. */
    @Test fun aBranchsIdGoesWithItsChatAndAgent() = runBlocking {
        val (s) = store()
        assertEquals("x1", s.forkId("a1/s1") { "x1" }); assertEquals("x1", s.forkId("a1/s1") { "other" })
        s.forkId("a1/s2") { "x2" }; s.forkId("a2/s1") { "y1" }
        s.dropChat("a1/s1"); assertEquals("new", s.forkId("a1/s1") { "new" })
        s.setKeepsForkIds("a1", true); s.setKeepsForkIds("a2", true)
        s.removeAgent("a1"); assertEquals("gone", s.forkId("a1/s2") { "gone" }); assertFalse(s.keepsForkIds("a1")); assertTrue(s.keepsForkIds("a2"))
        assertEquals("another agent's stays", "y1", s.forkId("a2/s1") { "z" })
        s.clearFork("a2/s1", "not it"); assertEquals("y1", s.forkId("a2/s1") { "z" })
        s.clearFork("a2/s1", "y1"); assertEquals("z", s.forkId("a2/s1") { "z" })
    }
}

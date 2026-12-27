package app.talaria.run

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.talaria.api.HermesClient
import app.talaria.data.ActiveRun
import app.talaria.data.AppStore
import app.talaria.data.SoftCipher
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A killed app replays an unfinished send exactly once and keeps a queued follow-up. */
class RestoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = FakeHermes()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun tearDown() { scope.cancel(); fake.close() }

    private fun registry(file: String = "p"): Pair<RunRegistry, AppStore> {
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "$file.preferences_pb") }
        val store = AppStore(ds, SoftCipher())
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        return RunRegistry(scope, store, { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50, 50, 50), reconnectBackoffMs = listOf(50, 100))) to store
    }

    /** RUN-5: the owner was told Stop didn't get through. The saved record forgets it too, or a later restart would still stop the task. */
    @Test fun aStopThatFailedIsNotKeptForTheNextLaunch() = runBlocking {
        val s = fake.newSession()
        val (reg, store) = registry()
        val t = reg.prepare(app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0L), s.id, "check disks", ModelChoice(null, null, null))
        reg.begin(t)
        withTimeout(5000) { t.state.first { it.runId != null } }
        fake.reachable = false; fake.dropAllConnections()
        assertEquals(RunTracker.Result.Failed, t.stop())
        withTimeout(5000) { t.state.first { !it.stopping } }
        kotlinx.coroutines.delay(500)
        assertEquals(listOf(false), store.activeRuns().map { it.stop })
        t.cancel()
    }

    /** The same when Hermes says there is nothing to stop, and when a page from something in between answers: that isn't Hermes's word, so the owner is told. */
    @Test fun aStopAnsweredGoneIsNotKeptForTheNextLaunch() = runBlocking {
        for (byHermes in listOf(true, false)) {
            val s = fake.newSession()
            val (reg, store) = registry(if (byHermes) "gone" else "proxy")
            val t = reg.prepare(app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0L), s.id, "check disks", ModelChoice(null, null, null))
            reg.begin(t)
            withTimeout(5000) { t.state.first { it.runId != null } }
            if (byHermes) fake.latestRun().status = "unknown" else fake.stopAnswers += 404
            assertEquals(if (byHermes) RunTracker.Result.Gone else RunTracker.Result.Failed, t.stop())
            kotlinx.coroutines.delay(500)
            assertEquals("by Hermes: $byHermes", listOf(false), store.activeRuns().map { it.stop })
            t.cancel()
        }
    }

    @Test fun aFailedSendIsNotSentOnTheNextLaunch() = runBlocking {
        val s = fake.newSession()
        val (reg, store) = registry()
        store.putRun(ActiveRun(runId = null, sessionId = s.id, agentId = "a", userText = "never mind", localId = "F1", idempotencyKey = "k-f", failed = true))
        reg.restore()
        val t = withTimeout(5000) { reg.trackers.first { it.isNotEmpty() } }.single()
        kotlinx.coroutines.delay(500)
        assertTrue(t.state.value.sendFailed)
        assertEquals(0, fake.runs.size)
        reg.discard(t)
        withTimeout(5000) { while (store.activeRuns().isNotEmpty()) kotlinx.coroutines.delay(50) }
    }

    /** RUN-3: words that didn't reach the task are saved in the write that ends it. The app killed right after that write loses nothing. */
    @Test fun undeliveredWordsGoInTheWriteThatEndsTheTask() = runBlocking {
        val s = fake.newSession()
        val inner = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "k.preferences_pb") }
        val runsKey = androidx.datastore.preferences.core.stringPreferencesKey("active_runs_v1")
        val killed = java.util.concurrent.atomic.AtomicBoolean()
        // Nothing is written after the task's record has gone: the app was killed there.
        val ds = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = inner.data
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) =
                if (killed.get()) throw java.io.IOException("killed") else inner.updateData(transform).also { if (it[runsKey] == "[]") killed.set(true) }
        }
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val reg = RunRegistry(scope, AppStore(ds, SoftCipher()), { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50, 50, 50), reconnectBackoffMs = listOf(50, 100), answerGapsMs = listOf(50), endedGapsMs = listOf(50)))
        fake.onRunStarted = { run -> Thread { Thread.sleep(300); run.pendingSteer = "and this"; run.finish(output = "Done.") }.start() }
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0xFF5EEAD4)
        val t = reg.prepare(agent, s.id, "go", ModelChoice(null, null, null))
        reg.begin(t)
        withTimeout(10_000) { t.state.first { it.synced } }
        kotlinx.coroutines.delay(300)
        assertTrue(killed.get())
        assertEquals("and this", AppStore(inner, SoftCipher()).undelivered(app.talaria.data.chatKey("a", s.id)))
    }

    /** The swap to a queued follow-up couldn't be written: the words that didn't reach the finished task go with the swap when it is. */
    @Test fun undeliveredWordsGoWithASwapWrittenLater() = runBlocking {
        val s = fake.newSession()
        val inner = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "w.preferences_pb") }
        val runsKey = androidx.datastore.preferences.core.stringPreferencesKey("active_runs_v1")
        var finished: String? = null
        val ds = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = inner.data
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = inner.updateData { p ->
                transform(p).also { n -> val id = finished; if (id != null && p[runsKey]?.contains(id) == true && n[runsKey]?.contains(id) != true) { finished = null; throw java.io.IOException("No space left on device") } }
            }
        }
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0xFF5EEAD4)
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val reg = RunRegistry(scope, AppStore(ds, SoftCipher()), { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50, 50, 50), reconnectBackoffMs = listOf(50, 100), answerGapsMs = listOf(50), endedGapsMs = listOf(50)), agents = { listOf(agent) })
        val first = java.util.concurrent.atomic.AtomicBoolean(true)
        fake.onRunStarted = { run -> if (first.getAndSet(false)) Thread { Thread.sleep(400); run.pendingSteer = "and this"; run.finish(output = "Done.") }.start() }
        val t = reg.prepare(agent, s.id, "go", ModelChoice(null, null, null))
        reg.begin(t)
        withTimeout(10_000) { t.state.first { it.runId != null } }
        finished = t.localId; assertTrue(reg.queue(t, "next"))
        withTimeout(10_000) { while (fake.runs.size < 2) kotlinx.coroutines.delay(50) }
        val saved = AppStore(inner, SoftCipher())
        withTimeout(10_000) { while (saved.activeRuns().any { it.localId == t.localId }) kotlinx.coroutines.delay(50) }
        assertEquals(null, finished) // the swap did fail once
        assertEquals("and this", saved.undelivered(app.talaria.data.chatKey("a", s.id)))
    }

    /** The swap to a queued message failed; the message went out and ended. After a restart nothing is sent again, and the finished task's record has gone too. */
    @Test fun aSwapThatFailedSendsNothingAgainAfterARestart() = runBlocking {
        val s = fake.newSession()
        val inner = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "q.preferences_pb") }
        val runsKey = androidx.datastore.preferences.core.stringPreferencesKey("active_runs_v1")
        var finished: String? = null
        val ds = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = inner.data
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = inner.updateData { p ->
                transform(p).also { n -> val id = finished; if (id != null && p[runsKey]?.contains(id) == true && n[runsKey]?.contains(id) != true) { finished = null; throw java.io.IOException("No space left on device") } }
            }
        }
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0xFF5EEAD4)
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val timing = Timing(sendBackoffMs = listOf(50, 50, 50), reconnectBackoffMs = listOf(50, 100), answerGapsMs = listOf(50), endedGapsMs = listOf(50))
        val reg = RunRegistry(scope, AppStore(ds, SoftCipher()), { client }, MutableStateFlow(true), timing, agents = { listOf(agent) })
        fake.onRunStarted = { run -> Thread { Thread.sleep(400); run.finish(output = "Done.") }.start() }
        val t = reg.prepare(agent, s.id, "go", ModelChoice(null, null, null))
        reg.begin(t)
        withTimeout(10_000) { t.state.first { it.runId != null } }
        finished = t.localId; assertTrue(reg.queue(t, "next"))
        val saved = AppStore(inner, SoftCipher())
        withTimeout(10_000) { while (fake.runs.size < 2 || saved.activeRuns().isNotEmpty()) kotlinx.coroutines.delay(50) }
        assertEquals(null, finished) // the swap did fail once
        val again = RunRegistry(scope, saved, { client }, MutableStateFlow(true), timing, agents = { listOf(agent) })
        again.restore(); kotlinx.coroutines.delay(1500)
        assertEquals(2, fake.runs.size); assertEquals(emptyList<ActiveRun>(), saved.activeRuns())
    }

    @Test fun aQueuedFollowUpReplacesTheFinishedRunInOneWrite() = runBlocking {
        val (_, store) = registry()
        store.putRun(ActiveRun(runId = "r1", sessionId = "s", agentId = "a", localId = "old", queued = "next"))
        store.replaceRun("old", ActiveRun(runId = null, sessionId = "s", agentId = "a", userText = "next", localId = "new", idempotencyKey = "k"))
        assertEquals(listOf("new"), store.activeRuns().map { it.localId })
    }

    /** #221 */
    @Test fun whenItWasSentIsKeptWithTheTask() = runBlocking {
        val s = fake.newSession(); val (reg, store) = registry(); val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0)
        val before = System.currentTimeMillis(); val t = reg.send(agent, s.id, "hello", ModelChoice(null, null, null))
        val at = withTimeout(5000) { t.state.first { it.runId != null } }.sentAtMs!!; assertTrue(at in before..System.currentTimeMillis())
        withTimeout(5000) { while (store.activeRuns().singleOrNull()?.sentAtMs != at) kotlinx.coroutines.delay(50) }
        val again = RunRegistry(scope, store, { HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()) }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50)), agents = { listOf(agent) })
        again.restore()
        assertEquals(at, withTimeout(5000) { again.trackers.first { it.isNotEmpty() } }.single().state.value.sentAtMs)
    }

    @Test fun sendAdmittedButKilledBeforeTheReplyIsReplayedNotDuplicated() = runBlocking {
        val s = fake.newSession()
        val (reg, store) = registry()
        // The agent admitted it (the app died before saving the run id).
        val key = "idem-restore-1"
        val admitted = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()).startRun(kotlinx.serialization.json.JsonPrimitive("hello"), s.id, key)
        store.putRun(ActiveRun(runId = null, sessionId = s.id, agentId = "a", userText = "hello", localId = "L1", idempotencyKey = key, queued = "and then this", address = fake.baseUrl.trimEnd('/'), posted = true, postedBoot = "", postedAt = System.nanoTime() / 1_000_000))
        fake.onRunStarted = { error("a second run must not start") }
        reg.restore()
        val t = withTimeout(5000) { reg.trackers.first { it.isNotEmpty() } }.single()
        withTimeout(5000) { t.state.first { it.runId != null } }
        assertEquals(admitted.accepted.run_id, t.state.value.runId)
        assertEquals(1, fake.runs.size)
        assertEquals("and then this", t.state.value.queued)
        withTimeout(5000) { while (store.activeRuns().single().runId == null) kotlinx.coroutines.delay(50) }
    }

    private fun bodies() = fake.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }

    /** Nobody knows when that one first left, so nobody knows whether the agent still knows its key (docs/SENDING.md, rule 2). Nothing of it is lost. */
    @Test fun aSendSavedByAMuchOlderVersionMayHaveArrived() = runBlocking {
        val s = fake.newSession()
        val (reg, store) = registry()
        val key = "idem-old-1"
        HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()).startRun(kotlinx.serialization.json.JsonPrimitive("hello"), s.id, key, "m", "p", null)
        // Exactly the JSON 1.1.0 wrote: no "instructions" field at all.
        val old = """{"runId":null,"sessionId":"${s.id}","agentId":"a","userText":"hello","startedAtMs":5,"requestedModel":"m","localId":"L1","idempotencyKey":"$key","provider":"p","queued":"and then this"}"""
        store.putRun(app.talaria.api.HermesJson.decodeFromString(ActiveRun.serializer(), old))
        reg.restore()
        val t = withTimeout(5000) { reg.trackers.first { it.isNotEmpty() } }.single()
        withTimeout(5000) { t.state.first { it.sendFailed && it.maybe && it.tooOld } }
        assertEquals(1, fake.runs.size); assertEquals(1, bodies().size); assertEquals("hello", t.state.value.userText)
        assertEquals("and then this", t.state.value.queued)
    }

    @Test fun aPendingSendKeepsTheNoteItWasPostedWithAcrossAnUpdate() = runBlocking {
        val s = fake.newSession()
        val (reg, store) = registry()
        val key = "idem-new-1"
        val earlier = "An earlier wording of the note.\nWith \"quotes\" and £ signs — exactly."
        HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()).startRun(kotlinx.serialization.json.JsonPrimitive("hello"), s.id, key, instructions = earlier)
        store.putRun(ActiveRun(runId = null, sessionId = s.id, agentId = "a", userText = "hello", localId = "L1", idempotencyKey = key, instructions = earlier, address = fake.baseUrl.trimEnd('/'), posted = true, postedBoot = "", postedAt = System.nanoTime() / 1_000_000))
        reg.restore()
        val t = withTimeout(5000) { reg.trackers.first { it.isNotEmpty() } }.single()
        withTimeout(5000) { t.state.first { it.runId != null } }
        assertEquals(1, fake.runs.size)
        assertEquals(bodies()[0], bodies()[1])
        org.junit.Assert.assertNull("#221: sent before, and nobody here knows when", t.state.value.sentAtMs)
    }

    @Test fun theNoteIsTheSameOnEverySendAndSavedWithIt() = runBlocking {
        val s = fake.newSession()
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "n.preferences_pb") }
        val store = AppStore(ds, SoftCipher())
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0)
        val reg = RunRegistry(scope, store, { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50, 50, 50), reconnectBackoffMs = listOf(50, 100)), agents = { listOf(agent) })
        fake.dropRunPostAfterAdmit.set(1) // the reply is lost: the retry must match
        val a = reg.send(agent, s.id, "one", ModelChoice(null, null, null))
        withTimeout(8000) { a.state.first { it.runId != null } }
        assertEquals(1, fake.runs.size)
        assertTrue(reg.queue(a, "two")) // a queued message is sent with it too
        fake.runs.values.single().finish(output = "ok")
        withTimeout(8000) { while (fake.runs.size < 2) kotlinx.coroutines.delay(50) }
        val notes = bodies().map { (it["instructions"] as kotlinx.serialization.json.JsonPrimitive).content }
        assertEquals(setOf(FormattingNote.TEXT), notes.toSet())
        assertEquals(3, notes.size)
        // Never part of what the owner wrote.
        assertTrue(fake.runs.values.none { "Formatting" in it.input })
    }

    /** #113: one bullet asks for a short progress note now and then on long tasks; the rest of the note is as it was. */
    @Test fun theNoteAsksForCalmProgressNotes() {
        val bullet = FormattingNote.TEXT.lines().single { it.startsWith("- Long tasks") }
        assertTrue(bullet, bullet.contains("every 5 to 8 tool calls") && bullet.contains("done so far") && bullet.contains("next"))
        assertTrue(FormattingNote.TEXT.startsWith("Formatting for this reply: it is shown in Talaria"))
    }

    /** #222: work that outlives the reply gets one helper that waits for it; nothing else does, and what goes to Telegram stays. */
    @Test fun theNoteAsksForAHelperThatWaitsOnlyForWorkThatOutlivesTheReply() {
        val bullet = FormattingNote.TEXT.lines().last()
        assertTrue(bullet, bullet.startsWith("- Only when work must go on after this reply ends") && bullet.endsWith("Don't start helpers for other work because of this."))
        for (part in listOf("give delegate_task one task: wait for that process", "without file paths or raw output", "a helper will report in this chat", "Keep sending any report you already send elsewhere, such as Telegram.")) assertTrue(part, part in bullet)
    }

    /** Review round 1: the note is pinned. Any change to its words is a change to every send's prompt: it has to be meant (update this). */
    @Test fun theNoteIsExactlyThis() {
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(FormattingNote.TEXT.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("52eb3ca09e27ec26f8f5f7b4f7a8cf9f9bc659d10840a53e5db16333eea5d71c", sha)
    }

    /** Answer cards: off, the note is the one above; on, a fixed text follows it. The example in it is a card as the app reads it. */
    @Test fun theNoteForCardsIsAddedOnlyWhileTheyAreOn() {
        assertEquals(FormattingNote.TEXT, FormattingNote.text(false))
        assertEquals("settings saved before there were cards", app.talaria.data.AppSettings(appLock = true), app.talaria.api.HermesJson.decodeFromString(app.talaria.data.AppSettings.serializer(), """{"appLock":true}""")); assertTrue(!app.talaria.data.AppSettings().answerCards)
        val more = FormattingNote.text(true).removePrefix(FormattingNote.TEXT)
        assertTrue(more.length in 100..1300); assertTrue(more.all { it.code < 0x7f }); assertTrue(!Regex("20\\d\\d|\\d{1,2}:\\d\\d").containsMatchIn(more))
        for (part in listOf("full answer in words first", "At most one card", "very last thing", "web page")) assertTrue(part, part in more)
        val block = more.substring(more.indexOf("```talaria-card"), more.lastIndexOf("```") + 3)
        val card = app.talaria.history.AnswerCards.read("The disk is 94% full.\n\n$block").card!!
        assertEquals(2, card.facts.size); assertEquals(2, card.buttons.size)
    }

    /** 0.0.5: two switches, four fixed texts. Off, both are as they were; the example of the suggestion's line is one the app reads, and what is said of it holds. */
    @Test fun theNoteForASuggestionIsAddedOnlyWhileItIsOn() {
        assertEquals(FormattingNote.TEXT, FormattingNote.text(false, false)); assertEquals("a card's text is not touched by it", FormattingNote.text(true), FormattingNote.text(true, false))
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(FormattingNote.text(true).toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("the text for cards is 0.0.4's, byte for byte", "993d83de85662b554e0b909db3ce22a693ae7ca3a5b782e20405e0bdedfaeb4e", sha)
        val texts = listOf(false, true).flatMap { c -> listOf(false, true).map { FormattingNote.text(c, it) } }; assertEquals(4, texts.toSet().size)
        for (cards in listOf(false, true)) {
            val all = FormattingNote.text(cards, true); assertTrue(all.startsWith(FormattingNote.text(cards))); val more = all.removePrefix(FormattingNote.text(cards))
            assertTrue("${more.length}", more.length in 100..1100); assertTrue(more.all { it.code < 0x7f }); assertTrue(!Regex("20\\d\\d|\\d{1,2}:\\d\\d").containsMatchIn(more))
            for (part in listOf("very last thing", "at most 80 characters", "nothing is sent until the reader sends it", "web page", "allow or deny")) assertTrue(part, part in more)
            val block = more.substring(more.indexOf("```talaria-card"), more.lastIndexOf("```") + 3)
            assertEquals(app.talaria.history.CardedReply("It is full.", null, "Remove the old images"), app.talaria.history.AnswerCards.read("It is full.\n\n$block"))
        }
    }

    /** What is sent has the note of the moment, and keeps it: a retry after the switch was turned is the same request. */
    @Test fun aPendingSendKeepsItsNoteWhenTheSwitchIsTurned() = runBlocking {
        val s = fake.newSession(); var on = true
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "c.preferences_pb") }
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()); val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0)
        val reg = RunRegistry(scope, AppStore(ds, SoftCipher()), { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(300, 50, 50), reconnectBackoffMs = listOf(50, 100)), agents = { listOf(agent) }, cards = { on }, suggests = { on })
        fake.dropRunPostAfterAdmit.set(1)
        val a = reg.send(agent, s.id, "one", ModelChoice(null, null, null)); on = false
        withTimeout(8000) { a.state.first { it.runId != null } }
        assertEquals(2, bodies().size); assertEquals(setOf(FormattingNote.text(true, true)), bodies().map { (it["instructions"] as kotlinx.serialization.json.JsonPrimitive).content }.toSet())
        fake.runs.values.single().finish(output = "ok"); withTimeout(8000) { a.state.first { it.synced } }
        reg.send(agent, s.id, "two", ModelChoice(null, null, null)); withTimeout(8000) { while (fake.runs.size < 2) kotlinx.coroutines.delay(50) }
        assertEquals(FormattingNote.TEXT, (bodies().last()["instructions"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    /** The app was updated, or killed, with a send on its way: it is sent again with the words it had, whatever the switches say now. */
    @Test fun aRestoredSendKeepsItsNote() = runBlocking {
        val s = fake.newSession(); val key = "idem-note"
        val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "k.preferences_pb") }
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()); val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0); val store = AppStore(ds, SoftCipher())
        store.putRun(ActiveRun(runId = null, sessionId = s.id, agentId = "a", userText = "hello", localId = "L1", idempotencyKey = key, instructions = "The note of 0.0.4.", address = fake.baseUrl.trimEnd('/')))
        val reg = RunRegistry(scope, store, { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50, 50, 50), reconnectBackoffMs = listOf(50, 100)), agents = { listOf(agent) }, cards = { true }, suggests = { true })
        reg.restore(); withTimeout(8000) { while (bodies().isEmpty()) kotlinx.coroutines.delay(20) }
        assertEquals(setOf("The note of 0.0.4."), bodies().map { (it["instructions"] as kotlinx.serialization.json.JsonPrimitive).content }.toSet())
    }

    /** #108: "Only if successful" survives a restart, and the restored task's end still decides: interrupted, it is kept back. */
    @Test fun aRestoredTaskKeepsOnlyIfSuccessful() = runBlocking {
        val s = fake.newSession()
        val (reg, store) = registry()
        val key = "idem-restore-ifok"
        HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()).startRun(kotlinx.serialization.json.JsonPrimitive("hello"), s.id, key)
        store.putRun(ActiveRun(runId = null, sessionId = s.id, agentId = "a", userText = "hello", localId = "L1", idempotencyKey = key, queued = "and then this", queuedIfOk = true, address = fake.baseUrl.trimEnd('/'), posted = true, postedBoot = "", postedAt = System.nanoTime() / 1_000_000))
        reg.restore()
        val t = withTimeout(5000) { reg.trackers.first { it.isNotEmpty() } }.single()
        withTimeout(5000) { t.state.first { it.runId != null } }
        assertTrue(t.state.value.queuedIfOk)
        fake.runs.values.single().finish("interrupted", output = "", usage = null, error = "Gateway shutdown interrupted the run.", transcript = emptyList())
        withTimeout(10_000) { while (store.held(app.talaria.data.chatKey("a", s.id)) == null) kotlinx.coroutines.delay(50) }
        assertEquals("and then this", store.held(app.talaria.data.chatKey("a", s.id)))
        assertEquals("not sent", 1, fake.runs.size)
    }

    @Test fun theNoteFitsThePromptAndHasNoChangingParts() {
        assertTrue(FormattingNote.TEXT.length < 1500) // #222: with the line on work that outlives the reply
        assertTrue(FormattingNote.TEXT.all { it.code < 0x7f })
        assertTrue(!Regex("20\\d\\d|\\d{1,2}:\\d\\d").containsMatchIn(FormattingNote.TEXT))
    }

    /** Review round 3: one kept back ("Only if successful", and the task failed) is on its way too until it is written down: a delete meanwhile finds it. */
    @Test fun aFollowUpBeingKeptBackIsVisibleUntilItIsWritten() = runBlocking {
        val s = fake.newSession()
        val inner = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "k.preferences_pb") }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            @Volatile var held = false
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) =
                inner.updateData(transform).also { if (held) gate.await() }
        }
        val store = AppStore(slow, SoftCipher())
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0)
        val reg = RunRegistry(scope, store, { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50), reconnectBackoffMs = listOf(50)), agents = { listOf(agent) })
        val t = reg.send(agent, s.id, "one", ModelChoice(null, null, null))
        withTimeout(5000) { t.state.first { it.runId != null } }
        assertTrue(reg.queue(t, "two", onlyIfOk = true))
        kotlinx.coroutines.delay(300)
        try {
            slow.held = true // the write that keeps it back takes its time
            fake.runs.values.single().finish("failed", error = "boom")
            withTimeout(5000) { t.state.first { it.outcome != null && it.queued == null } }
            kotlinx.coroutines.delay(300)
            assertEquals(t, reg.running("a", s.id))
            slow.held = false; gate.complete(Unit)
            withTimeout(5000) { while (reg.running("a", s.id) != null) kotlinx.coroutines.delay(20) }
            assertEquals("two", store.held(app.talaria.data.chatKey("a", s.id)))
            assertEquals("not sent", 1, fake.runs.size)
        } finally { slow.held = false; gate.complete(Unit) }
    }

    /** A queued message on its way to becoming the next task never looks like a chat with nothing running. */
    @Test fun theHandOffOfAQueuedMessageIsVisibleAllTheWay() = runBlocking {
        val s = fake.newSession()
        val inner = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "h.preferences_pb") }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            @Volatile var held = false
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) =
                inner.updateData(transform).also { if (held) gate.await() }
        }
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0)
        val reg = RunRegistry(scope, AppStore(slow, SoftCipher()), { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50), reconnectBackoffMs = listOf(50)), agents = { listOf(agent) })
        val t = reg.send(agent, s.id, "one", ModelChoice(null, null, null))
        withTimeout(5000) { t.state.first { it.runId != null } }
        assertTrue(reg.queue(t, "two"))
        kotlinx.coroutines.delay(300)
        val gaps = java.util.concurrent.atomic.AtomicInteger()
        val watching = java.util.concurrent.atomic.AtomicBoolean(true)
        // Looks all the time, so it is bounded and let go of whatever happens: a test that fails never leaves it spinning.
        val watcher = Thread { val end = System.nanoTime() + 60_000_000_000; while (watching.get() && System.nanoTime() < end) if (reg.running("a", s.id) == null) gaps.incrementAndGet() }.apply { isDaemon = true; start() }
        try {
            slow.held = true // the write that swaps the finished task for its follow-up takes its time
            fake.runs.values.single().finish(output = "ok")
            withTimeout(5000) { t.state.first { it.outcome != null && it.queued == null } }
            kotlinx.coroutines.delay(500)
            assertEquals(t, reg.running("a", s.id)) // gone from the state, not yet a task: still running
            // And too late to take back: it waits for that write, and then there is nothing left. While it waits it can be called
            // off. Not this test's child, so a take-back that can't be is said here at once instead of hanging the run.
            val taking = CoroutineScope(Dispatchers.Default).async { t.withdrawQueue { true } }
            assertEquals(null, kotlinx.coroutines.withTimeoutOrNull(500) { taking.await() })
            taking.cancel(); assertTrue("waiting for the lock, a take-back can be called off", kotlinx.coroutines.withTimeoutOrNull(2_000) { taking.join() } != null)
            slow.held = false; gate.complete(Unit)
            withTimeout(8000) { while (fake.runs.size < 2) kotlinx.coroutines.delay(20) }
            watching.set(false); watcher.join()
            assertEquals(0, gaps.get())
            assertTrue(reg.running("a", s.id).let { it != null && it !== t })
        } finally { watching.set(false); slow.held = false; gate.complete(Unit) }
    }

    private fun quickRegistry(ds: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>): RunRegistry {
        val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
        val agent = app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0)
        return RunRegistry(scope, AppStore(ds, SoftCipher()), { client }, MutableStateFlow(true), Timing(sendBackoffMs = listOf(50), reconnectBackoffMs = listOf(50)), agents = { listOf(agent) })
    }

    /** The screen may drop the finished task the moment it is merged, before its successor is listed. */
    @Test fun droppingTheFinishedTaskEarlyLeavesNoGap() = runBlocking {
        val s = fake.newSession()
        val reg = quickRegistry(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "g.preferences_pb") })
        val t = reg.send(app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0), s.id, "one", ModelChoice(null, null, null))
        withTimeout(5000) { t.state.first { it.runId != null } }
        reg.queue(t, "two")
        val seen = java.util.concurrent.atomic.AtomicReference<RunTracker?>()
        reg.onSettled = { reg.release(it); seen.set(reg.running("a", s.id)) } // called after "synced", before the successor
        fake.runs.values.single().finish(output = "ok")
        withTimeout(8000) { while (fake.runs.size < 2) kotlinx.coroutines.delay(20) }
        assertEquals(t, seen.get())
        val next = reg.running("a", s.id)
        assertTrue(next != null && next !== t)
        fake.latestRun().finish(output = "ok")
        withTimeout(8000) { while (reg.running("a", s.id) != null) kotlinx.coroutines.delay(20) } // and nothing looks running for ever
    }

    @Test fun storageThatCannotBeWrittenNeitherLosesTheMessageNorBlocksTheChat() = runBlocking {
        val s = fake.newSession()
        val inner = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "i.preferences_pb") }
        val full = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            @Volatile var broken = false
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) =
                if (broken) throw java.io.IOException("No space left on device") else inner.updateData(transform)
        }
        val reg = quickRegistry(full)
        val t = reg.send(app.talaria.data.AgentConfig("a", "Local", fake.baseUrl, 0), s.id, "one", ModelChoice(null, null, null))
        withTimeout(5000) { t.state.first { it.runId != null } }
        reg.queue(t, "two"); kotlinx.coroutines.delay(200)
        full.broken = true
        fake.runs.values.single().finish(output = "ok")
        // The message is on screen as "Not sent", ready to retry, and the chat isn't stuck as running.
        val next = withTimeout(8000) { var n: RunTracker? = null; while (n == null) { n = reg.trackers.value.firstOrNull { it !== t && it.state.value.userText == "two" }; kotlinx.coroutines.delay(20) }; n!! }
        withTimeout(8000) { next.state.first { it.sendFailed } }
        withTimeout(8000) { while (reg.running("a", s.id) != null) kotlinx.coroutines.delay(20) }
        assertEquals(1, fake.runs.size)
        full.broken = false
        reg.retry(next)
        withTimeout(8000) { while (fake.runs.size < 2) kotlinx.coroutines.delay(20) }
        assertEquals("two", fake.latestRun().input)
        withTimeout(5000) { while (AppStore(inner, SoftCipher()).activeRuns().map { it.localId } != listOf(next.localId)) kotlinx.coroutines.delay(20) } // the old one is gone: a restart sends nothing twice
    }
}

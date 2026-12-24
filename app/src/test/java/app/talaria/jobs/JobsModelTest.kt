package app.talaria.jobs

import kotlinx.coroutines.launch
import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading jobs, and acting on them at most once. */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class JobsModelTest {
    private val fake = FakeHermes()
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val said = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var key = fake.apiKey
    @Volatile private var now = java.time.Instant.now()
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { key }, HermesClient.defaultHttp())
    @Volatile private var elapsed = 5_000_000L
    /** Time passes, on both clocks. */
    private fun pass(ms: Long) { elapsed += ms; now = now.plusMillis(ms) }
    private val saved = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val marks = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var saveFails = false
    @Volatile private var loadFails = false
    private val intents = object : RunIntents { // the real one is JobRuns, tested in JobRunsTest
        override suspend fun load() = if (loadFails) error("disk") else saved.mapValues { it.value + JobsModel.HOLD_MS - elapsed }.filterValues { it > 0 }
        override suspend fun reserve(jobId: String): String? {
            if (saveFails) error("disk")
            if (saved[jobId]?.let { elapsed - it < JobsModel.HOLD_MS } == true) return null
            val mark = java.util.UUID.randomUUID().toString(); saved[jobId] = elapsed; marks[jobId] = mark; onSave(); return mark
        }
        override suspend fun clear(jobId: String, mark: String) { if (marks[jobId] == mark) saved.remove(jobId) }
    }
    @Volatile private var isCurrent = true
    @Volatile private var onSave: () -> Unit = {}
    private fun model(c: HermesClient = client) = runBlocking { withContext(main) { JobsModel(c, { "Local" }, scope, intents, { isCurrent }, { now }, { elapsed }).also { it.say = { t -> said += t }; it.explain = { t -> said += t } } } }
    private val m = model()
    private val id = "0123456789ab"

    @After fun tearDown() { scope.cancel(); fake.close(); main.close() }

    private fun <T> on(block: suspend () -> T): T = runBlocking { withContext(main) { block() } }
    private fun until(ms: Long = 8000, cond: () -> Boolean) = runBlocking { withTimeout(ms) { while (!withContext(main) { cond() }) delay(10) } }
    private fun load() { on { m.load() }; until { !m.loading && (m.jobs != null || m.problem != null) } }
    private fun job() = m.jobs!!.single { it.id == id }
    private fun act(a: JobAction) { val n = said.size; on { m.act(job(), a) }; until { said.size > n } }
    private fun posts() = fake.requests.filter { it.method == "POST" && it.path.startsWith("/api/jobs") }
    private fun reads() = fake.requests.count { it.method == "GET" && it.path == "/api/jobs" }

    @Test fun listsDisabledJobsToo() {
        fake.addJob(id, "On"); fake.addJob("0123456789ac", "Off", enabled = false)
        load()
        assertEquals(2, m.jobs!!.size)
        assertNull(m.problem)
        assertEquals("true", fake.requests.single { it.path == "/api/jobs" }.query["include_disabled"])
    }

    @Test fun everyProblemIsToldApartAndNeverLooksEmpty() {
        for ((set, want) in listOf<Pair<() -> Unit, JobsProblem>>(
            { fake.jobsStatus = 501 } to JobsProblem.NoScheduler, { fake.jobsStatus = 404 } to JobsProblem.NoScheduler,
            { fake.jobsStatus = 503 } to JobsProblem.Restarting, { fake.jobsStatus = 500 } to JobsProblem.Other,
            { fake.jobsStatus = 200; fake.jobsMalformed = true } to JobsProblem.Other,
            { fake.jobsMalformed = false; key = "wrong" } to JobsProblem.KeyRejected,
            { key = fake.apiKey; fake.reachable = false } to JobsProblem.Offline,
        )) {
            set(); load()
            assertEquals(want, m.problem); assertNull(m.jobs)
        }
        fake.reachable = true
        on { m.load() }; until { m.jobs != null }
        assertEquals(emptyList<Job>(), m.jobs); assertNull(m.problem)
    }

    @Test fun aFailedRefreshKeepsTheListAndSaysSo() {
        fake.addJob(id, "On"); load()
        fake.reachable = false
        on { m.load() }; until { m.problem != null }
        assertEquals(1, m.jobs!!.size); assertEquals(JobsProblem.Offline, m.problem)
    }

    @Test fun pauseAndResumeShowWhatTheAgentThenSays() {
        fake.addJob(id, "On"); load()
        act(JobAction.Pause)
        assertEquals("Paused “On”", said.last()); assertTrue(job().paused)
        act(JobAction.Resume)
        assertEquals("Resumed “On”", said.last()); assertFalse(job().paused)
        assertEquals(listOf("pause", "resume"), posts().map { it.path.substringAfterLast('/') })
        assertEquals(5, reads()) // the list, and before and after each action
    }

    @Test fun aLostReplyIsNotRepeatedButReadBack() {
        fake.addJob(id, "On"); load()
        fake.jobActionDropsReply.set(1)
        act(JobAction.Pause)
        assertEquals(1, posts().size)
        assertEquals("Paused “On”", said.last())
    }

    @Test fun aLostRequestIsNotRepeatedEither() {
        fake.addJob(id, "On"); load()
        fake.jobActionDropsRequest.set(1)
        act(JobAction.Pause)
        assertEquals(1, posts().size); assertTrue(fake.jobActions.isEmpty())
        assertTrue(said.last(), said.last().contains("is not paused"))
        assertTrue(on { m.canAct(job()) })
    }

    private fun delayMs(ms: Long) = runBlocking { delay(ms) }
    private fun runs() = posts().filter { it.path.endsWith("/run") }

    @Test fun runNowAsksOnceAndSaysItWasOnlyAskedFor() {
        fake.addJob(id, "On"); load()
        act(JobAction.RunNow)
        assertEquals("Asked. It starts within a minute.", said.last())
        assertTrue(job().queued); assertFalse(job().running)
        assertEquals("{}", runs().single().body) // no extra prompt
        fake.jobStarts(id); load()
        assertTrue(job().running)
        fake.jobStarts(id, finish = true); load()
        assertFalse(job().running || job().queued); assertEquals("ok", job().lastStatus)
        assertEquals(java.time.OffsetDateTime.parse("2030-01-02T09:00:00+00:00").toInstant(), job().nextRun) // its own schedule is untouched
    }

    /**
     * 1.8.27 regression (emulator jobs13): the "asked just now" hold ended by the clock alone, which nothing on screen watches,
     * so the card kept saying it and Run now didn't come back. Its end is a change the screen sees.
     */
    @Test fun aHoldEndsByItselfWhereTheScreenSeesIt() {
        fake.addJob(id, "On"); load(); act(JobAction.RunNow); fake.jobStarts(id, finish = true); load()
        val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val watch = kotlinx.coroutines.CoroutineScope(main).launch { androidx.compose.runtime.snapshotFlow { m.holding(id) }.collect { seen += it } }
        until { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); seen.isNotEmpty() }
        assertEquals(true, seen.last())
        pass(JobsModel.HOLD_MS + 1)
        until(5_000) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); seen.lastOrNull() == false }
        watch.cancel()
    }

    /** Proven on real Hermes: a request while one waits changes nothing, but one while it runs starts another run. */
    @Test fun itIsNotOfferedWhileOneWaitsOrRunsOrWhileThatCantBeTold() {
        fake.addJob(id, "On"); load()
        assertTrue(on { m.canRun(job()) })
        act(JobAction.RunNow)
        assertFalse(on { m.canRun(job()) }); on { m.act(job(), JobAction.RunNow) }
        fake.jobStarts(id); load()
        assertFalse(on { m.canRun(job()) }); on { m.act(job(), JobAction.RunNow) }
        fake.jobStarts(id, finish = true); load()
        assertFalse("a moment ago", on { m.canRun(job()) }); pass(JobsModel.HOLD_MS + 1); assertTrue(on { m.canRun(job()) })
        assertEquals(1, runs().size)
        fake.addJob("0123456789ac", "Paused", enabled = false); fake.addJob("0123456789ad", "Done", enabled = false, state = "completed", next = null); load()
        for (j in m.jobs!!.filter { it.id != id }) { assertFalse(on { m.canRun(j) }); on { m.act(j, JobAction.RunNow) } }
        assertEquals(1, runs().size)
    }

    @Test fun itActsOnWhatTheAgentSaysNowNotOnAnOldList() {
        fake.addJob(id, "On"); load()
        val old = job()
        for ((change, words) in listOf<Pair<() -> Unit, String>>(
            { fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused") }) } to "It's paused now. Nothing was sent.",
            { fake.setJob(id, buildJsonObject { put("enabled", true); put("state", "scheduled"); put("live_execution", buildJsonObject { put("id", "x") }) }) } to "It's already running.",
            { fake.setJob(id, buildJsonObject { put("live_execution", kotlinx.serialization.json.JsonNull); put("next_run_at", "2026-01-01T00:00:00+00:00"); put("manual_run_at", "2026-01-01T00:00:00+00:00") }) } to "It's already waiting to start.",
            { fake.setJob(id, buildJsonObject { put("manual_run_at", kotlinx.serialization.json.JsonNull); put("next_run_at", java.time.Instant.now().plusSeconds(60).toString()) }) } to "It's about to run by itself. Nothing was sent.",
            { fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "completed") }) } to "It has finished. Nothing was sent.",
            { fake.jobs.clear() } to "That job is no longer on Local.",
        )) {
            change(); val n = said.size
            on { m.act(old, JobAction.RunNow) }; until { said.size > n }
            assertEquals(words, said.last())
        }
        fake.reachable = false; val n = said.size
        on { m.act(old, JobAction.RunNow) }; until { said.size > n }
        assertEquals("Couldn't reach Local. Nothing was sent.", said.last())
        assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty()); assertNull(on { m.busy(id) })
    }

    /** Hermes has no "run only if": one that's about to start by itself could start between the check and the request. */
    @Test fun aJobAboutToRunByItselfIsNotOffered() {
        for ((s, want) in listOf(-60L to false, 0L to false, 119L to false, 180L to true)) {
            fake.jobs.clear(); fake.addJob(id, "Soon", next = now.plusSeconds(s).toString()); load()
            assertEquals("$s", want, on { m.canRun(job()) })
        }
    }

    @Test fun pauseAndResumeAlsoActOnWhatTheAgentSaysNow() {
        fake.addJob(id, "On"); load(); val on = job()
        fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused") })
        val n = said.size; on { m.act(on, JobAction.Pause) }; until { said.size > n }
        assertEquals("It's already paused.", said.last()); val paused = job()
        fake.setJob(id, buildJsonObject { put("enabled", true); put("state", "scheduled") })
        on { m.act(paused, JobAction.Resume) }; until { said.size > n + 1 }
        assertEquals("It's already on.", said.last())
        assertTrue(posts().isEmpty())
    }

    /** The list said the next run was far away; meanwhile it became overdue, and Resume would start it at once. */
    @Test fun resumeAsksAboutAnOverdueRunTheListDidntShow() {
        fake.addJob(id, "Off", enabled = false); load(); val old = job()
        fake.setJob(id, buildJsonObject { put("next_run_at", "2026-01-01T00:00:00+00:00") })
        on { m.act(old, JobAction.Resume) }; until { m.confirmResume != null }
        val due = on { m.confirmResume!! }
        assertEquals(id to java.time.Instant.parse("2026-01-01T00:00:00Z"), due); assertTrue(posts().isEmpty())
        // the owner agrees, but to a run that isn't the one waiting any more: asked again
        fake.setJob(id, buildJsonObject { put("next_run_at", "2026-02-02T00:00:00+00:00") })
        on { m.act(job(), JobAction.Resume, confirmedDue = due.second) }; until { m.confirmResume != null }
        assertTrue(posts().isEmpty())
        on { m.act(job(), JobAction.Resume, confirmedDue = m.confirmResume!!.second) }; until { said.isNotEmpty() }
        assertEquals("Resumed “Off”", said.last()); assertEquals(1, posts().size)
    }

    // ---- never twice: the action outlives the screen and even the app ----

    @Test fun aRestartedAppStillKnowsOfARunThatMayHaveBeenAskedFor() {
        fake.addJob(id, "On"); load()
        val noted = java.util.concurrent.atomic.AtomicReference<Long?>()
        fake.onJobArrives = { noted.set(saved[id]) }
        fake.jobActionDropsRequest.set(1)
        act(JobAction.RunNow)
        assertTrue("saved before it was sent", noted.get() != null); assertTrue(saved.containsKey(id))
        val again = model() // the app was killed and opened again
        on { again.load() }; until { again.jobs != null }
        assertFalse(on { again.canRun(again.jobs!!.single()) }); assertTrue(on { again.holding(id) })
        on { again.act(again.jobs!!.single(), JobAction.RunNow) }; delayMs(300)
        assertEquals(1, runs().size)
        pass(JobsModel.HOLD_MS + 1)
        assertTrue(on { again.canRun(again.jobs!!.single()) })
        val later = model(); on { later.load() }; until { later.jobs != null && later.canRun(later.jobs!!.single()) }
    }

    /** Nobody can shorten or lengthen a hold by setting the phone's clock. */
    @Test fun settingTheClockChangesNoHold() {
        fake.addJob(id, "On"); load(); fake.jobActionDropsRequest.set(1); act(JobAction.RunNow)
        for (d in listOf(86_400L, -172_800L)) { now = now.plusSeconds(d); assertFalse(on { m.canRun(job()) }); assertTrue(on { m.holding(id) }) }
        val x = model(); on { x.load() }; until { x.jobs != null }; assertTrue(on { x.holding(id) })
        elapsed += JobsModel.HOLD_MS + 1
        assertFalse(on { m.holding(id) || x.holding(id) })
    }

    /** Not being able to read the record is not the same as there being none. */
    @Test fun anUnreadableRecordKeepsRunNowOffUntilItCanBeRead() {
        fake.addJob(id, "On"); saved[id] = elapsed; loadFails = true
        val x = model(); on { x.load() }; until { x.jobs != null }
        assertTrue(on { x.notesUnreadable }); assertFalse(on { x.canRun(x.jobs!!.single()) }); assertTrue(on { x.canAct(x.jobs!!.single()) })
        on { x.act(x.jobs!!.single(), JobAction.RunNow) }; delayMs(200); assertTrue(posts().isEmpty())
        loadFails = false; on { x.load() }; until { !x.loading && !x.notesUnreadable }
        assertTrue(on { x.holding(id) }); assertFalse(on { x.canRun(x.jobs!!.single()) })
        pass(JobsModel.HOLD_MS + 1); assertTrue(on { x.canRun(x.jobs!!.single()) })
    }

    /** A key change makes a second model for the same address while the first is still saving its record. */
    @Test fun aModelFromBeforeAKeyChangeCanNeitherSendTooNorForgetTheNewOnesRecord() {
        fake.addJob(id, "On"); load()
        val b = model(); on { b.load() }; until { b.jobs != null && b.canRun(b.jobs!!.single()) } // loaded before A has saved anything
        fake.jobActionDropsRequest.set(1)
        on { b.act(b.jobs!!.single(), JobAction.RunNow) }; until { said.isNotEmpty() }
        assertEquals(1, runs().size); val record = saved[id]; val mark = marks[id]
        act(JobAction.RunNow) // A, which knows nothing of it
        assertEquals("It may have been asked for just now. Nothing was sent.", said.last())
        assertEquals(1, runs().size); assertEquals(record, saved[id]); assertEquals(mark, marks[id])
        assertFalse(on { m.canRun(job()) })
    }

    @Test fun savingThatTakesTooLongSendsNothing() {
        fake.addJob(id, "On"); load()
        onSave = { pass(JobsModel.FRESH_MS + 1) }
        act(JobAction.RunNow)
        assertEquals("That took too long. Nothing was sent.", said.last()); assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty())
        onSave = { elapsed += JobsModel.FRESH_MS + 1; now = now.minusSeconds(3600) } // the clock can't hide how long it took
        act(JobAction.RunNow)
        assertEquals("That took too long. Nothing was sent.", said.last()); assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty())
    }

    /** The list takes its time: what it says may no longer hold, and the record would end too early. */
    @Test fun aSlowListSendsNothing() {
        fake.addJob(id, "On"); load()
        fake.jobsDelayMs = 300; on { m.act(job(), JobAction.RunNow) }; until { reads() == 2 }; elapsed += JobsModel.FRESH_MS + 1
        until { said.isNotEmpty() }
        assertEquals("That took too long. Nothing was sent.", said.last()); assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty())
    }

    /** Third review: two entries for one address. While the first one's list is on its way, the second must not send too. */
    @Test fun theSecondIsRefusedWhileTheFirstOnesListIsOnItsWay() {
        fake.addJob(id, "On"); load(); val b = model(); on { b.load() }; until { b.jobs != null && b.canRun(b.jobs!!.single()) }
        fake.jobsDelayMs = 600
        on { m.act(job(), JobAction.RunNow); b.act(b.jobs!!.single(), JobAction.RunNow) }
        until { said.size == 2 }
        assertTrue("$said", "It may have been asked for just now. Nothing was sent." in said); assertEquals(1, runs().size)
        // and it can't cross out the first one's record, nor send after it
        assertFalse(on { b.canRun(b.jobs!!.single()) })
    }

    /** Reserved first, then read, then sent. */
    @Test fun itIsReservedBeforeTheListIsRead() {
        fake.addJob(id, "On"); load(); val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        onSave = { order += "reserved after ${reads()} reads, ${posts().size} posts" }; act(JobAction.RunNow)
        assertEquals(listOf("reserved after 1 reads, 0 posts"), order.toList()); assertEquals(1, runs().size)
    }

    /** Refused before anything was sent: only its own record goes. */
    @Test fun aRefusalLeavesNoRecordBehind() {
        fake.addJob(id, "On"); load(); val old = job()
        fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused") })
        val n = said.size; on { m.act(old, JobAction.RunNow) }; until { said.size > n }
        assertEquals("It's paused now. Nothing was sent.", said.last()); assertTrue(saved.isEmpty()); assertFalse(on { m.holding(id) })
    }

    @Test fun aJobThatCameCloseWhileSavingIsNotRun() {
        fake.addJob(id, "Soon", next = now.plusSeconds(Job.DUE_SOON_S + 5).toString()); load()
        assertTrue(on { m.canRun(job()) })
        onSave = { pass(6_000) }
        act(JobAction.RunNow)
        assertEquals("It's about to run by itself. Nothing was sent.", said.last()); assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty())
    }

    @Test fun whatCantBeSavedIsntSent() {
        fake.addJob(id, "On"); load(); saveFails = true
        act(JobAction.RunNow)
        assertTrue(said.last(), said.last().contains("Nothing was sent")); assertTrue(posts().isEmpty())
    }

    /** Codex, Run now round 1: what the list shows may be another phone's run, while this request is still on its way. */
    @Test fun anotherPhonesRunDoesNotEndTheCooldown() {
        fake.addJob(id, "On", extra = buildJsonObject { put("latest_execution", buildJsonObject { put("id", "o"); put("status", "completed") }); put("last_run_at", "2026-11-01T00:00:00+00:00") }); load()
        fake.jobActionDropsRequest.set(1); fake.onJobArrives = { fake.jobStarts(id); fake.jobStarts(id, finish = true) } // someone else's, started and finished
        act(JobAction.RunNow)
        assertTrue(on { m.holding(id) }); assertFalse(on { m.canRun(job()) }); assertTrue(saved.containsKey(id))
        val again = model(); on { again.load() }; until { again.jobs != null }; assertFalse(on { again.canRun(again.jobs!!.single()) })
        on { m.act(job(), JobAction.RunNow) }; delayMs(200); assertEquals(1, runs().size)
    }

    /** Every request has its cooldown, also one that was plainly accepted. */
    @Test fun theCooldownFollowsEveryRequest() {
        fake.addJob(id, "On"); load()
        act(JobAction.RunNow); assertTrue(saved.containsKey(id)); fake.jobStarts(id, finish = true); load()
        pass(JobsModel.HOLD_MS - 1_000); assertFalse(on { m.canRun(job()) }); pass(1_001); assertTrue(on { m.canRun(job()) })
        fake.jobActionFails.set(1); fake.jobActionFailStatus = 503; fake.jobActionCode = "gateway_draining"
        act(JobAction.RunNow) // Hermes itself says that it did nothing
        assertEquals("Local is restarting. Nothing changed.", said.last()); assertTrue(saved.isEmpty()); assertTrue(on { m.canRun(job()) })
    }

    /** The model's own hold and the saved one end together: a restart can't make it shorter. */
    @Test fun theSavedHoldIsAsLongAsTheOneOnScreen() {
        fake.addJob(id, "On"); load(); onSave = { pass(JobsModel.FRESH_MS - 1_000) }; fake.jobActionDropsRequest.set(1)
        act(JobAction.RunNow); pass(JobsModel.HOLD_MS - JobsModel.FRESH_MS)
        val again = model(); on { again.load() }; until { again.jobs != null }
        assertTrue(on { m.holding(id) }); assertTrue(on { again.holding(id) }); assertFalse(on { again.canRun(again.jobs!!.single()) })
        // two minutes and more after it was sent, at the latest moment it could be
        assertTrue(JobsModel.HOLD_MS - JobsModel.FRESH_MS >= 120_000 + 45_000)
    }

    @Test fun aListThatIsOutOfDateSendsNothing() {
        fake.addJob(id, "On"); load()
        val old = job()
        for ((change, words) in listOf<Pair<() -> Unit, String>>(
            { fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "completed") }) } to "It has finished. Nothing was sent.",
            { fake.jobs.clear() } to "That job is no longer on Local.",
            { fake.reachable = false } to "Couldn't reach Local. Nothing was sent.",
        )) for (a in listOf(JobAction.Pause, JobAction.Resume)) {
            change(); val n = said.size
            on { m.act(old, a) }; until { said.size > n }
            assertEquals(words, said.last())
        }
        assertTrue(posts().isEmpty()); assertNull(on { m.busy(id) })
    }

    /** Hermes starts an overdue run by itself after a Resume, of a one-off too while it is only just late: always asked. */
    @Test fun resumeNeverStartsARunUnasked() {
        for (kind in listOf("cron", "interval", "once")) for ((s, asks) in listOf(-86_400L to true, -1L to true, 0L to true, 60L to true, 119L to true, 180L to false)) {
            fake.jobs.clear(); val before = posts().size; val n = said.size
            fake.addJob(id, "Off", enabled = false, next = now.plusSeconds(s).toString(), extra = buildJsonObject { put("schedule", buildJsonObject { put("kind", kind) }) }); load()
            on { m.act(job(), JobAction.Resume) }; until { m.confirmResume != null || said.size > n }
            assertEquals("$kind $s", asks, on { m.confirmResume != null }); assertEquals("$kind $s", if (asks) before else before + 1, posts().size)
            on { m.dismissResume() }
        }
    }

    @Test fun eachActionIsPostedExactlyOnceWhateverTheAnswer() {
        fake.addJob(id, "On"); load()
        for (status in listOf(400, 408, 409, 429, 500, 502, 503, 504)) for (a in listOf(JobAction.Pause, JobAction.Resume)) {
            fake.setJob(id, buildJsonObject { put("enabled", a == JobAction.Pause); put("state", if (a == JobAction.Pause) "scheduled" else "paused") }); load()
            fake.jobActionFails.set(1); fake.jobActionFailStatus = status
            val before = posts().size
            act(a)
            assertEquals("$status $a", before + 1, posts().size)
            assertTrue(on { m.canAct(job()) }) // the list could be read: settled
        }
        assertTrue(fake.jobActions.isEmpty())
    }

    /** The client posts these three and nothing else. */
    @Test fun nothingElseCanBePosted() {
        for (x in listOf("trigger", "", "pause/../run", "run?x=1")) assertTrue(x, runCatching { runBlocking { client.jobAction(id, x) } }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(posts().isEmpty())
    }

    // ---- the right machine ----

    @Test fun anAddressChangedBeforeSendingSendsNothing() {
        fake.addJob(id, "On"); load()
        fake.jobsDelayMs = 400
        on { m.act(job(), JobAction.RunNow) }; until { reads() == 2 }
        isCurrent = false
        until { said.isNotEmpty() }
        assertEquals("Local was changed. Nothing was sent.", said.last()); assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty())
    }

    @Test fun anAddressChangedWhileTheRecordIsSavedSendsNothingEither() {
        fake.addJob(id, "On"); load()
        onSave = { isCurrent = false }
        act(JobAction.RunNow)
        assertEquals("Local was changed. Nothing was sent.", said.last()); assertTrue(posts().isEmpty()); assertTrue(saved.isEmpty())
    }

    /** Each on its own: a waiting job also looks due, but must not depend on that. */
    @Test fun everyStateRulesRunNowOutByItself() {
        fake.addJob(id, "On"); load(); val j = job(); val t = now
        assertTrue(j.runnable(t))
        for (x in listOf(j.copy(queued = true), j.copy(running = true), j.copy(enabled = false, state = "paused"), j.copy(state = "completed"), j.copy(state = "error"), j.copy(nextRun = t.plusSeconds(30)))) assertFalse("$x", x.runnable(t))
        assertTrue(j.copy(nextRun = null).runnable(t))
    }

    @Test fun aListFromTheOldAddressIsNotPublished() {
        fake.addJob(id, "On"); load(); val at = on { m.readAt }
        fake.addJob("0123456789ac", "Another machine's")
        fake.jobsDelayMs = 300; on { m.load() }; until { reads() == 2 }
        isCurrent = false; pass(60_000); until { !m.loading }
        assertEquals(1, m.jobs!!.size); assertEquals(at, m.readAt)
    }

    // ---- lost replies ----

    @Test fun aLostReplyIsSettledByTheListAndNeverSentAgain() {
        fake.addJob(id, "On"); load()
        fake.jobActionDropsReply.set(1) // it arrived: the list shows it waiting
        act(JobAction.RunNow)
        assertEquals("Asked. It starts within a minute.", said.last()); assertEquals(1, runs().size)
        fake.jobStarts(id, finish = true); pass(JobsModel.HOLD_MS + 1); load()
        fake.jobActionDropsReply.set(1); fake.onJobAction = { fake.jobStarts(id, finish = true) } // it arrived and even finished meanwhile
        act(JobAction.RunNow)
        assertEquals("It has run since. See the result below.", said.last()); assertEquals(2, runs().size); assertEquals(2, fake.jobRuns.size)
    }

    /** None of these is a run: a missed slot, one whose end nobody knows, or Hermes not being able to read its record. */
    @Test fun aDifferentExecutionIsNotProofThatItRan() {
        val gone = kotlinx.serialization.json.JsonNull
        for (change in listOf(
            buildJsonObject { put("latest_execution", buildJsonObject { put("id", "n"); put("status", "missed") }) },
            buildJsonObject { put("latest_execution", buildJsonObject { put("id", "n"); put("status", "unknown") }) },
            buildJsonObject { put("latest_execution", buildJsonObject { put("id", "n"); put("status", "cancelled") }) },
            buildJsonObject { put("latest_execution", gone) },
            buildJsonObject { put("latest_execution", buildJsonObject { put("id", "n"); put("status", "completed") }) }, // an older run read again: no new last run
        )) {
            fake.jobs.clear(); fake.addJob(id, "On", extra = buildJsonObject { put("latest_execution", buildJsonObject { put("id", "o"); put("status", "completed") }); put("last_run_at", "2026-11-01T00:00:00+00:00") })
            load(); fake.jobActionDropsRequest.set(1); fake.onJobArrives = { fake.setJob(id, change) }
            act(JobAction.RunNow)
            assertTrue("$change ${said.last()}", said.last().contains("may or may not have been asked to run"))
            assertFalse(on { m.canRun(job()) })
            pass(JobsModel.HOLD_MS + 1)
        }
    }

    @Test fun aRequestThatMayStillArriveIsNotOfferedAgainForAWhile() {
        fake.addJob(id, "On"); load()
        fake.jobActionDropsRequest.set(1)
        act(JobAction.RunNow)
        assertTrue(said.last(), said.last().contains("may or may not have been asked to run"))
        assertFalse(on { m.canRun(job()) }); assertTrue(on { m.canAct(job()) }) // Pause still works
        on { m.act(job(), JobAction.RunNow) }; load()
        assertEquals(1, runs().size)
        pass(JobsModel.HOLD_MS + 1)
        assertTrue(on { m.canRun(job()) })
    }

    @Test fun runNowIsPostedExactlyOnceWhateverTheAnswer() {
        fake.addJob(id, "On"); load()
        for (status in listOf(408, 429, 500, 502, 503, 504)) {
            fake.jobActionFails.set(1); fake.jobActionFailStatus = status
            val before = runs().size
            act(JobAction.RunNow)
            assertEquals("$status", before + 1, runs().size)
            assertTrue("$status ${said.last()}", said.last().contains("may or may not")) // a proxy's word isn't Hermes's
            pass(JobsModel.HOLD_MS + 1)
        }
        assertTrue(fake.jobActions.isEmpty())
    }

    @Test fun aScriptThatLeavesNoChatIsStillAResult() {
        fake.addJob(id, "Script", extra = buildJsonObject { put("no_agent", true); put("last_run_at", "2026-11-30T08:00:00+00:00"); put("last_status", "ok") })
        load()
        assertEquals("ok", job().lastStatus)
        act(JobAction.RunNow); fake.jobStarts(id, finish = true); load()
        assertTrue(said.none { it.contains("chat", true) || it.contains("nothing happened", true) })
    }

    @Test fun refusalsAreToldInPlainWords() {
        fake.addJob(id, "On"); load()
        fake.jobActionFails.set(1); fake.jobActionFailStatus = 503; fake.jobActionCode = "gateway_draining"
        act(JobAction.RunNow); assertEquals("Local is restarting. Nothing changed.", said.last())
        fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused") }); load()
        fake.jobActionFails.set(1); fake.jobActionFailStatus = 500; fake.jobActionCode = null; fake.jobActionError = "one-shot time is in the past"
        act(JobAction.Resume); assertEquals("Local refused: one-shot time is in the past", said.last())
        fake.jobs.clear()
        act(JobAction.Pause); assertEquals("That job is no longer on Local.", said.last())
        assertTrue(m.jobs!!.isEmpty())
    }

    @Test fun aSecondTapWhileTheFirstIsOutDoesNothing() {
        fake.addJob(id, "On"); load()
        fake.jobActionDelayMs = 600
        on { val j = job(); m.act(j, JobAction.RunNow); m.act(j, JobAction.RunNow); m.act(j, JobAction.Pause); assertEquals(JobAction.RunNow, m.busy(id)) }
        until { said.isNotEmpty() }
        assertEquals(1, posts().size)
    }

    @Test fun whenTheResultCannotBeReadTheButtonsStayOffUntilItCan() {
        fake.addJob(id, "On"); load()
        fake.jobActionDelayMs = 300
        on { m.act(job(), JobAction.RunNow) }
        until { posts().size == 1 }
        fake.jobsStatus = 500
        until { said.isNotEmpty() }
        assertEquals("Asked. Refresh to see it start.", said.last()) // it was accepted; only the list couldn't be read
        assertFalse(on { m.canAct(job()) }); assertTrue(on { m.unsure(id) })
        on { m.act(job(), JobAction.RunNow) }
        fake.jobsStatus = 200
        on { m.load() }; until { !m.unsure(id) }
        assertTrue(on { m.canAct(job()) })
        assertEquals(1, posts().size)
    }

    @Test fun anOlderReadNeverSettlesANewerAction() {
        fake.addJob(id, "On"); load()
        fake.jobsDelayMs = 800
        on { m.load() } // takes its snapshot before the action
        until { reads() == 2 }
        on { m.act(job(), JobAction.Pause) }
        until { posts().size == 1 && fake.jobActions.size == 1 }
        assertTrue(on { m.unsure(id) })
        until { said.isNotEmpty() }
        assertEquals("Paused “On”", said.last()); assertTrue(job().paused)
    }

    /** A refresh that began before the action ended is not the answer to it. */
    @Test fun aRefreshThatBeganDuringTheActionDoesntSettleIt() {
        fake.addJob(id, "On"); load()
        fake.jobActionDelayMs = 400; on { m.act(job(), JobAction.Pause) }; until { posts().size == 1 }
        fake.jobsDelayMs = 700; on { m.load() }; until { reads() == 3 }
        until { reads() == 4 }; fake.jobsStatus = 500 // the action's own look at the list fails
        until { said.isNotEmpty() }
        assertTrue(on { m.unsure(id) }); assertFalse(on { m.canAct(job()) })
    }

    /** A proxy's word isn't Hermes's: what the list then says is what's told. */
    @Test fun aProxysRefusalIsCheckedAgainstTheList() {
        fake.addJob(id, "On"); load()
        for (status in listOf(408, 429, 502, 503, 504)) {
            fake.jobActionFails.set(1); fake.jobActionFailStatus = status
            act(JobAction.Pause); assertTrue("$status ${said.last()}", said.last().contains("is not paused"))
        }
        fake.jobActionFails.set(1); fake.jobActionFailStatus = 500
        act(JobAction.Pause); assertTrue(said.last(), said.last().startsWith("Local refused"))
    }

    @Test fun aJobWithAnOddIdIsShownButNeverActedOn() {
        fake.addJob("../sessions", "Odd"); load()
        assertFalse(on { m.canAct(m.jobs!!.single()) })
        on { m.act(m.jobs!!.single(), JobAction.Pause) }; delayMs(300)
        assertTrue(posts().isEmpty())
        assertTrue(fake.job("../sessions")["name"].str() == "Odd")
    }

    @Test fun aRunningJobIsReadFromTheLiveExecution() {
        fake.addJob(id, "On", extra = buildJsonObject { put("live_execution", buildJsonObject { put("status", "running") }) })
        load()
        assertTrue(job().running)
    }
}

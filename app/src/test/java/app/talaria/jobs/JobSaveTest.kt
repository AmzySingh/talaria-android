package app.talaria.jobs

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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** #159: making, changing and deleting a job: each at most once, and never over somebody else's change. */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class JobSaveTest {
    private val fake = FakeHermes()
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val said = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
    @Volatile private var elapsed = 5_000_000L
    @Volatile private var isCurrent = true
    @Volatile private var saveFails = false
    private val notes = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()
    private val intents = object : RunIntents { // the real one is JobRuns, tested in JobRunsTest
        override suspend fun load() = notes.mapValues { it.value.first + JobsModel.HOLD_MS - elapsed }.filterValues { it > 0 }
        override suspend fun reserve(jobId: String): String? {
            if (saveFails) error("disk")
            if (notes[jobId]?.let { elapsed - it.first < JobsModel.HOLD_MS } == true) return null
            return java.util.UUID.randomUUID().toString().also { notes[jobId] = elapsed to it }
        }
        override suspend fun clear(jobId: String, mark: String) { if (notes[jobId]?.second == mark) notes.remove(jobId) }
    }
    private fun model() = on { JobsModel(client, { "Local" }, scope, intents, { isCurrent }, elapsed = { elapsed }).also { it.say = { t -> said += t }; it.explain = { t -> said += t } } }
    private val m = model()
    private val forms = JobForms()
    private val id = "0123456789ab"

    @After fun tearDown() { scope.cancel(); fake.close(); main.close() }

    private fun <T> on(block: suspend () -> T): T = runBlocking { withContext(main) { block() } }
    private fun until(cond: () -> Boolean) = runBlocking { withTimeout(8000) { while (!withContext(main) { cond() }) delay(10) } }
    private fun load() { on { m.load() }; until { !m.loading && (m.jobs != null || m.problem != null) } }
    private fun job() = m.jobs!!.single { it.id == id }
    private fun writes(method: String) = fake.requests.filter { it.method == method && it.path.startsWith("/api/jobs") }

    private fun new(change: JobText.() -> JobText = { this }) = on { forms.new("a", listOf("a", "b")); forms.open!!.also { it.text = JobText("Disk check", "Check the disks").change(); it.shown = true } }
    private fun edit(change: JobText.() -> JobText) = on { forms.edit("a", job()); forms.open!!.also { it.text = it.text.change(); it.shown = true } }
    private fun save(f: JobForm, by: JobsModel = m, twinOk: Boolean = false) { on { by.save(f, forms, twinOk) }; until { !f.saving } }

    // ---- what the form sends ----

    @Test fun eachChoiceIsWhatHermesReads() {
        val z = ZoneId.of("Europe/London"); val t = JobText("n", "p", day = LocalDate.of(2030, 7, 1))
        assertEquals("30 7 * * *", t.copy(time = "0730").schedule(z)); assertEquals("0 9 * * *", t.copy(time = "9").schedule(z))
        assertEquals("5 17 * * 1-5", t.copy(kind = JobWhen.Weekdays, time = "17:05").schedule(z))
        assertEquals("every 6h", t.copy(kind = JobWhen.Hours, hours = "6").schedule(z))
        assertEquals("the phone's own offset goes with it", "2030-07-01T09:00:00+01:00", t.copy(kind = JobWhen.Once).schedule(z))
        assertEquals("weekdays at 9am", t.copy(kind = JobWhen.Custom, custom = " weekdays at 9am ").schedule(z))
        for (bad in listOf("", "25:00", "9:60", "9pm")) { assertNull(bad, t.copy(time = bad).schedule(z)); assertNotNull(bad, t.copy(time = bad).missing()) }
        for (bad in listOf("", "0")) assertNull(bad, t.copy(kind = JobWhen.Hours, hours = bad).schedule(z))
        assertTrue(t.copy(kind = JobWhen.Once, day = LocalDate.now().minusDays(1)).missing()!!.contains("has passed"))
        assertEquals("Every 6 hours", t.copy(kind = JobWhen.Hours, hours = "6").words(null)); assertEquals("Weekdays at 09:00 (Asia/Tokyo)", t.copy(kind = JobWhen.Weekdays).words("Asia/Tokyo"))
        assertNull("not guessed at", t.copy(kind = JobWhen.Custom, custom = "every monday 9am").words(null))
    }

    private fun opened(schedule: JsonObject, extra: JsonObject = JsonObject(emptyMap())): Pair<Job, JobText> =
        Job.parse(JsonObject(mapOf("id" to JsonPrimitive(id), "name" to JsonPrimitive("n"), "prompt" to JsonPrimitive("p"), "schedule" to schedule) + extra)).let { it to JobText.of(it, ZoneId.of("UTC")) }
    private fun cron(e: String) = buildJsonObject { put("kind", "cron"); put("expr", e); put("display", e) }

    /** Only a schedule that is exactly one of the choices opens as that; anything else as Hermes wrote it. */
    @Test fun aScheduleTheAppDoesntKnowOpensAsHermesWroteIt() {
        fun of(s: JsonObject) = opened(s).second.let { it.kind to when (it.kind) { JobWhen.Custom -> it.custom; JobWhen.Hours -> it.hours; else -> it.time } }
        assertEquals(JobWhen.Daily to "07:05", of(cron("5 7 * * *"))); assertEquals(JobWhen.Weekdays to "08:00", of(cron("0 8 * * 1-5")))
        for (e in listOf("0 9 1,15 * *", "0 */2 * * *", "0 8 * * 0", "0 9,17 * * *", "99 9 * * *", "0 9 * 1 *", "* * * * *", "0 0 9 * * *")) assertEquals(JobWhen.Custom to e, of(cron(e)))
        fun every(m: Number) = buildJsonObject { put("kind", "interval"); put("minutes", m) }
        assertEquals(JobWhen.Hours to "2", of(every(120))); assertEquals(JobWhen.Custom to "every 45m", of(every(45)))
        assertEquals(JobWhen.Once to "14:05", of(buildJsonObject { put("kind", "once"); put("run_at", "2030-01-02T14:05:33+00:00") }))
        assertEquals("no time zone: whose clock can't be told", JobWhen.Custom to "2030-01-02T14:05:33", of(buildJsonObject { put("kind", "once"); put("run_at", "2030-01-02T14:05:33") }))
        assertEquals(JobWhen.Custom to "when the moon is full", of(buildJsonObject { put("kind", "lunar"); put("display", "when the moon is full") }))
    }

    @Test fun anEditHoldsOnlyWhatWasChanged() {
        val (j, first) = opened(cron("0 9 1,15 * *"), buildJsonObject { put("deliver", "telegram:1"); put("skills", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("a")))); put("repeat", buildJsonObject { put("times", 5); put("completed", 3) }) })
        fun JobText.sent() = changes(j, first).toString()
        assertEquals("{}", first.sent()); assertEquals("Nothing is changed yet.", first.missing(first, j))
        assertEquals("""{"name":"m"}""", first.copy(name = " m ").sent()); assertEquals("""{"skills":[]}""", first.copy(skills = emptyList()).sent())
        assertEquals("empty: for ever", """{"repeat":null}""", first.copy(times = "").sent()); assertEquals("""{"repeat":8}""", first.copy(times = "8").sent())
        assertTrue("it has run 3 times", first.copy(times = "3").missing(first, j)!!.contains("already run 3 times")); assertNull(first.copy(times = "4").missing(first, j))
        // Another choice looked at and left again is no change.
        assertEquals("{}", first.copy(kind = JobWhen.Daily).copy(kind = JobWhen.Custom).sent())
    }

    /** Hermes would give it one run in all, count the ten it has had against that, and never run it. */
    @Test fun aJobThatHasRunCanStillBecomeAOneOff() {
        val (j, first) = opened(cron("0 9 * * *"), buildJsonObject { put("repeat", buildJsonObject { put("times", JsonNull); put("completed", 10) }) })
        assertEquals("11", first.copy(kind = JobWhen.Once).changes(j, first)["repeat"].str()); assertEquals("11", first.copy(kind = JobWhen.Custom, custom = "in 2h").changes(j, first)["repeat"].str())
        assertEquals("a date without dashes is one too", "11", first.copy(kind = JobWhen.Custom, custom = "20300701T090000").changes(j, first)["repeat"].str())
        assertFalse("repeat" in first.copy(kind = JobWhen.Hours).changes(j, first))
    }

    private fun counted(times: Int?, completed: Int) = buildJsonObject { put("repeat", buildJsonObject { put("times", times); put("completed", completed) }) }

    /** The count the app itself sent to make a one-off run isn't one the owner chose: it goes when the job repeats again. */
    @Test fun aOneOffMadeRepeatingAgainGoesOnUntilStopped() {
        val once = buildJsonObject { put("kind", "once"); put("run_at", "2030-01-02T14:05:00+00:00") }
        val (j, first) = opened(once, counted(4, 3)); assertEquals("not shown as chosen", "", first.times)
        assertEquals("""{"schedule":"0 9 * * *","repeat":null}""", first.copy(kind = JobWhen.Daily, time = "9").changes(j, first).toString())
        assertEquals("one the owner sets stays", """{"schedule":"0 9 * * *","repeat":9}""", first.copy(kind = JobWhen.Daily, time = "9", times = "9").changes(j, first).toString())
        assertEquals("""{"name":"m"}""", first.copy(name = "m").changes(j, first).toString())
        opened(once, counted(1, 0)).let { (o, f) -> assertEquals("Hermes does this one itself", """{"schedule":"every 2h"}""", f.copy(kind = JobWhen.Hours).changes(o, f).toString()) }
        // The whole way there and back, by Hermes' own count.
        fake.addJob(id, "Old", extra = counted(null, 3)); load(); save(edit { copy(kind = JobWhen.Once) }); save(edit { copy(kind = JobWhen.Hours) }); assertEquals(2, writes("PATCH").size)
        repeat(3) { assertTrue("run $it", fake.jobDue(id)) }; assertEquals("scheduled", fake.job(id)["state"].str())
    }

    // ---- a new job ----

    @Test fun aNewJobIsPostedOnceAndTheListReadAgain() {
        load(); val f = new { copy(kind = JobWhen.Hours, times = "3", skills = listOf("disk-report")) }
        on { m.save(f, forms); m.save(f, forms) }; until { !f.saving }
        assertEquals("""{"name":"Disk check","prompt":"Check the disks","schedule":"every 2h","skills":["disk-report"],"repeat":3}""", writes("POST").single().body)
        assertEquals("“Disk check” was made", said.last()); assertNull(on { forms.open }); assertEquals("Every 2 hours", m.jobs!!.single().schedule)
        assertTrue("another can be made at once", notes.isEmpty() && !on { m.creating })
    }

    /** The reply is lost but the job is in the list: it was made, and that is all there is to say. */
    @Test fun aLostReplyIsSettledByTheList() {
        load(); val f = new(); fake.jobActionDropsReply.set(1); save(f)
        assertEquals(1, writes("POST").size); assertEquals("“Disk check” was made", said.last()); assertNull(on { forms.open }); assertTrue(notes.isEmpty())
    }

    /** A 500 can come after the job was written. */
    @Test fun aServerErrorIsSettledByTheListToo() {
        load(); val f = new(); fake.jobActionFails.set(1); fake.onJobArrives = { fake.addJob(id, "Disk check", extra = buildJsonObject { put("prompt", "Check the disks") }) }; save(f)
        assertEquals("“Disk check” was made", said.last()); assertEquals(1, writes("POST").size)
    }

    @Test fun aLostCreateIsNeverRepeatedAndHoldsTheNextOneBack() {
        load(); val f = new(); fake.jobActionDropsRequest.set(1); save(f)
        assertEquals(1, writes("POST").size); assertTrue(said.last(), said.last().contains("may or may not have been made")); assertNull(on { forms.open })
        // What was typed is still there, with the warning, but it isn't sent.
        on { forms.new("a", listOf("a", "b")) }; val again = on { forms.open!! }; assertEquals("Disk check", again.text.name); assertNotNull(again.lostAt); assertTrue(on { m.creating })
        save(again); assertTrue(again.problem!!, again.problem!!.contains("may have been made just now"))
        // The app was closed and opened: another model on the same phone.
        val reopened = model(); val g = JobForm("a").also { it.text = again.text; it.shown = true }; save(g, reopened); assertNotNull(g.problem)
        assertEquals(1, writes("POST").size)
        // It did arrive, late: after the wait it is seen, and only a yes makes a second one.
        fake.addJob(id, "disk check", extra = buildJsonObject { put("prompt", "Check the disks") }); elapsed += JobsModel.HOLD_MS + 1
        save(again); assertTrue(again.twins.isNotEmpty()); assertEquals(1, writes("POST").size)
        save(again, twinOk = true); assertEquals(2, writes("POST").size); assertTrue(again.twins.isEmpty())
    }

    /** What may have been made on one agent is never offered for another, nor said of it. */
    @Test fun aLostCreateBelongsToItsAgent() {
        load(); val f = new(); fake.jobActionDropsRequest.set(1); save(f); val both = listOf("a", "b")
        on { forms.new("b", both) }; on { forms.open!! }.let { assertEquals("b", it.agentId); assertNull(it.lostAt); assertEquals("", it.text.name) }
        on { forms.new(null, both) }; on { forms.open!! }.let { assertTrue(it === f); assertEquals("a", it.agentId); assertEquals("Local", it.lostOn) }
        save(f); assertNotNull(f.problem); assertEquals(1, writes("POST").size)
        // A word put right since: still the same job, once it's there.
        fake.addJob(id, "Disk check", extra = buildJsonObject { put("prompt", "Check the disks") }); elapsed += JobsModel.HOLD_MS + 1
        on { f.text = f.text.copy(name = "Disk check, daily") }; save(f); assertEquals(listOf(id), f.twins.map { it.id }); assertEquals(1, writes("POST").size)
        // The agent is gone: so is its form.
        on { forms.lost(f); forms.new(null, listOf("b")) }; assertNull(on { forms.open!! }.lostAt)
    }

    /** One that is over doesn't run beside the new one. */
    @Test fun aFinishedTwinIsntAskedAbout() {
        fake.addJob(id, "Disk check", enabled = false, state = "completed", next = null, extra = buildJsonObject { put("prompt", "Check the disks") }); load(); val f = new(); save(f)
        assertEquals("“Disk check” was made", said.last()); assertEquals(1, writes("POST").size)
    }

    /** Even a 503 that says "try again now" isn't followed by the HTTP layer: for any of the three. */
    @Test fun nothingIsRepeatedAfterABusyAnswer() {
        fake.addJob(id, "Old"); load(); fake.jobActionFailStatus = 503
        fake.jobActionFails.set(1); save(new()); assertEquals(1, writes("POST").size)
        fake.jobActionFails.set(1); save(edit { copy(name = "New") }); assertEquals(1, writes("PATCH").size)
        val n = said.size; fake.jobActionFails.set(1); on { m.delete(job()) }; until { said.size > n }
        assertEquals(1, writes("DELETE").size); assertTrue(said.last(), said.last().contains("is still there"))
    }

    @Test fun aRefusedValueIsSaidPlainlyAndWhatWasTypedStays() {
        load(); val f = new { copy(kind = JobWhen.Custom, custom = "whenever") }; save(f)
        assertTrue(f.problem!!, f.problem!!.startsWith("Local doesn't understand when it should run.")); assertTrue(on { forms.open } === f); assertEquals("whenever", f.text.custom)
        assertTrue("nothing was made, so nothing is held back", notes.isEmpty())
        on { f.text = f.text.copy(custom = "weekdays at 9am") }; save(f); assertEquals("“Disk check” was made", said.last())
    }

    @Test fun oneThatWasSavedButNotSetGoingIsntMadeAgain() {
        load(); fake.jobUnregistered = true; save(new())
        assertTrue(said.last(), said.last().contains("Don't make it again")); assertNull(on { forms.open }); assertEquals(1, writes("POST").size)
    }

    @Test fun nothingIsSentWhereItCantBeNotedReadOrBelongsToAnotherAddress() {
        load(); val f = new()
        saveFails = true; save(f); assertTrue(f.problem!!.endsWith("Nothing was sent.")); saveFails = false
        fake.reachable = false; save(f); assertEquals("Couldn't reach Local. Nothing was sent.", f.problem); fake.reachable = true
        isCurrent = false; save(f); assertEquals("Local was changed. Nothing was sent.", f.problem)
        assertTrue(writes("POST").isEmpty()); assertTrue(notes.isEmpty()); assertEquals("Disk check", on { forms.open!! }.text.name)
    }

    @Test fun aSaveThatEndsWhileAwayIsSaid() {
        load(); val f = new(); on { f.shown = false }; fake.reachable = false; save(f); until { said.isNotEmpty() }
        assertTrue(said.last().contains("Open Scheduled"))
    }

    // ---- an edit ----

    @Test fun anEditSendsOnlyItsChangeOnce() {
        fake.addJob(id, "Old", extra = buildJsonObject { put("deliver", "telegram") }); load()
        val f = edit { copy(name = "New") }; save(f)
        assertEquals("""{"name":"New"}""", writes("PATCH").single().body); assertEquals("Saved", said.last()); assertNull(on { forms.open }); assertEquals("telegram", fake.job(id)["deliver"].str())
    }

    @Test fun aJobChangedSinceIsNotWrittenOver() {
        fake.addJob(id, "Old"); load()
        for (change in listOf("prompt" to JsonPrimitive("something else"), "schedule" to cron("0 7 * * *"), "deliver" to JsonPrimitive("telegram"), "timezone" to JsonPrimitive("Asia/Tokyo"), "script" to JsonPrimitive("x.sh"))) {
            load(); val f = edit { copy(name = "New") }; fake.setJob(id, JsonObject(mapOf(change))); save(f)
            assertTrue(change.first, f.problem!!.contains("was changed on Local since you opened it")); assertNotNull(f.newer); assertEquals("New", f.text.name)
            save(f) // no way round it
        }
        assertTrue(writes("PATCH").isEmpty())
    }

    /** It ran, was paused, or its next run moved: nobody changed what it does. */
    @Test fun aRunIsNotAChange() {
        fake.addJob(id, "Old", extra = buildJsonObject { put("repeat", buildJsonObject { put("times", 5); put("completed", 1) }) }); load(); val f = edit { copy(name = "New") }
        fake.jobStarts(id, finish = true); fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused"); put("next_run_at", "2031-01-01T00:00:00+00:00"); put("repeat", buildJsonObject { put("times", 5); put("completed", 2) }) })
        save(f); assertEquals("Saved. It's still paused.", said.last()); assertEquals(1, writes("PATCH").size)
    }

    @Test fun aLostEditIsSettledByTheList() {
        fake.addJob(id, "Old"); load(); fake.jobActionDropsReply.set(1); save(edit { copy(time = "10:30") })
        assertEquals("Saved", said.last()); assertEquals("Every day at 10:30 (agent's time)", job().schedule)
        val f = edit { copy(prompt = "other") }; fake.jobActionDropsRequest.set(1); save(f)
        assertTrue(f.problem!!, f.problem!!.contains("is as it was")); assertTrue(on { forms.open } === f); assertEquals(2, writes("PATCH").size)
        save(f); assertEquals("a second tap is a second try", 3, writes("PATCH").size); assertEquals("Saved", said.last())
    }

    /** Neither the answer nor the list could be read: the next try finds the change made and sends nothing. */
    @Test fun anEditThatCantBeCheckedIsLookedForFirst() {
        fake.addJob(id, "Old"); load(); val f = edit { copy(name = "New") }
        fake.jobActionDropsReply.set(1); fake.onJobAction = { fake.jobsStatus = 500 }; save(f); assertTrue(f.problem!!, f.problem!!.contains("to check whether"))
        assertFalse("its buttons wait", on { m.canAct(job()) })
        fake.jobsStatus = 200; save(f); assertEquals("Saved", said.last()); assertEquals(1, writes("PATCH").size)
    }

    @Test fun aGoneOrFinishedJobIsntEdited() {
        fake.addJob(id, "Old"); load(); val f = edit { copy(name = "New") }
        fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "completed") }); save(f); assertTrue(f.problem!!.contains("has finished"))
        fake.jobs.clear(); save(f); assertTrue(f.problem!!.contains("no longer on Local")); assertTrue(writes("PATCH").isEmpty())
    }

    /** A new time would take the place of the run that was asked for; new words don't. */
    @Test fun aWaitingRunIsntLostToANewTime() {
        fake.addJob(id, "Old"); load(); on { m.act(job(), JobAction.RunNow) }; until { m.busy(id) == null }
        val f = edit { copy(time = "10:30") }; save(f); assertTrue(f.problem!!, f.problem!!.contains("on its way")); assertTrue(writes("PATCH").isEmpty())
        save(edit { copy(name = "New") }); assertEquals("Saved", said.last()); assertTrue(job().queued)
    }

    /** Hermes throws a one-off away unrun when its count is used up: the run it had while the form was open counts too. */
    @Test fun aRunWhileTheFormWasOpenIsCountedForAOneOff() {
        fake.addJob(id, "Old", extra = counted(null, 3)); load(); val f = edit { copy(kind = JobWhen.Once) }
        assertTrue(fake.jobDue(id)); save(f); assertEquals("Saved", said.last())
        assertEquals("5", writes("PATCH").single().json()["repeat"].str())
        assertTrue("it runs at its time", fake.jobDue(id)); assertEquals("completed", fake.job(id)["state"].str())
    }

    /** A run that is going on would count as the one-off's only run. Another repeating time does no harm. */
    @Test fun aJobThatRunsIsntMadeAOneOff() {
        for (ran in listOf(0, 3)) for (change in listOf<JobText.() -> JobText>({ copy(kind = JobWhen.Once) }, { copy(kind = JobWhen.Custom, custom = "in 2h") })) {
            fake.jobs.clear(); fake.requests.clear(); fake.addJob(id, "Old", extra = counted(null, ran)); fake.jobStarts(id); load(); val f = edit(change); save(f)
            assertTrue(f.problem!!, f.problem!!.contains("on its way")); assertTrue(writes("PATCH").isEmpty())
            fake.jobStarts(id, finish = true); save(f); assertEquals("${ran + 2}", writes("PATCH").single().json()["repeat"].str()); assertTrue(fake.jobDue(id))
        }
        fake.jobs.clear(); fake.requests.clear(); fake.addJob(id, "Old", extra = counted(null, 3)); fake.jobStarts(id); load(); save(edit { copy(time = "10:30") }); assertEquals(1, writes("PATCH").size)
        // About to start by itself: it could be running by the time the request arrives.
        fake.jobs.clear(); fake.requests.clear(); fake.addJob(id, "Old", next = java.time.OffsetDateTime.now().plusSeconds(60).toString()); load()
        val f = edit { copy(kind = JobWhen.Once) }; save(f); assertTrue(f.problem!!, f.problem!!.contains("about to run")); assertTrue(writes("PATCH").isEmpty())
        fake.setJob(id, buildJsonObject { put("enabled", false); put("state", "paused") }); save(f); assertEquals("Saved. It's still paused.", said.last())
    }

    /** A Run now without an answer may still arrive, and a new time would take its place. */
    @Test fun aRunThatMayHaveBeenAskedForHoldsANewTimeBack() {
        fake.addJob(id, "Old"); load(); fake.jobActionDropsRequest.set(1); on { m.act(job(), JobAction.RunNow) }; until { m.busy(id) == null }
        val f = edit { copy(time = "10:30") }; save(f); assertTrue(f.problem!!, f.problem!!.contains("may have been asked for just now")); assertTrue(writes("PATCH").isEmpty())
        fake.jobStarts(id, finish = true); save(f); assertEquals("the list shows that it came", 1, writes("PATCH").size)
        // Never seen to come: until the wait is over.
        elapsed += JobsModel.HOLD_MS + 1; load(); fake.jobActionDropsRequest.set(1); on { m.act(job(), JobAction.RunNow) }; until { m.busy(id) == null }
        val g = edit { copy(time = "11:30") }; save(g); assertNotNull(g.problem); elapsed += JobsModel.HOLD_MS + 1; save(g); assertEquals(2, writes("PATCH").size)
    }

    /** Of "in 2h" Hermes keeps only the moment: whether it was saved can't be told, so it isn't said. */
    @Test fun aLostEditInHermesOwnWordsIsNeverCalledNotSaved() {
        fun lost(custom: String): JobForm { fake.jobs.clear(); fake.requests.clear(); said.clear(); fake.addJob(id, "Old"); load(); fake.jobActionDropsReply.set(1); return edit { copy(kind = JobWhen.Custom, custom = custom) } }
        for (words in listOf("30m", "every 2 hours")) { save(lost(words)); assertEquals(words, "Saved", said.last()) }
        fun maybe() { assertTrue(said.toString(), said.last().contains("may or may not have been saved") && said.last().contains("The list now says: Once, ")); assertNull("the list is shown", on { forms.open }); assertEquals(1, writes("PATCH").size) }
        save(lost("in 2h")); maybe()
        // The list couldn't be read either: still not "not saved", also when the next try can't be made.
        val f = lost("in 2h"); fake.onJobAction = { fake.jobsStatus = 500 }; save(f); assertTrue(f.problem!!, f.problem!!.contains("to check whether"))
        save(f); assertTrue(f.problem!!, f.problem!!.endsWith("This time nothing was saved.")); fake.jobsStatus = 200; save(f); maybe()
        // Something else was written since, or somebody else was there: it can't be told either.
        val g = lost("in 2h"); fake.onJobAction = { fake.jobsStatus = 500 }; save(g); fake.jobsStatus = 200; on { g.text = g.text.copy(custom = "0 7 * * *") }; save(g)
        assertTrue(g.problem!!, g.problem!!.contains("may have been saved, or somebody else")); assertNotNull(g.newer); assertEquals(1, writes("PATCH").size)
        fake.jobs.clear(); fake.addJob(id, "Old"); load(); fake.jobActionDropsRequest.set(1); fake.onJobArrives = { fake.setJob(id, buildJsonObject { put("prompt", "theirs") }) }
        val h = edit { copy(name = "Mine") }; save(h); assertTrue(h.problem!!, h.problem!!.contains("may have been saved, or somebody else")); assertEquals("Mine", h.text.name)
    }

    @Test fun oneThingAtATimePerJob() {
        fake.addJob(id, "Old"); load(); val f = edit { copy(name = "New") }; fake.jobActionDelayMs = 400
        on { m.act(job(), JobAction.Pause); m.save(f, forms); m.delete(job()) }; assertTrue(f.problem!!.contains("on its way"))
        until { m.busy(id) == null }; assertTrue(writes("PATCH").isEmpty() && writes("DELETE").isEmpty())
        on { m.save(f, forms); m.act(job(), JobAction.Resume) }; until { !f.saving }; assertEquals(listOf("pause", "update"), fake.jobActions.map { it.second })
    }

    // ---- delete ----

    private fun delete(j: Job) { val n = said.size; on { m.delete(j) }; until { said.size > n } }

    @Test fun aDeleteIsSentOnceAndALostReplyReadBack() {
        fake.addJob(id, "Old"); load(); fake.jobActionDropsReply.set(1); delete(job())
        assertEquals("Deleted", said.last()); assertEquals(1, writes("DELETE").size); assertTrue(m.jobs!!.isEmpty())
        fake.addJob(id, "Old"); load(); fake.jobActionDropsRequest.set(1); delete(job())
        assertTrue(said.last(), said.last().contains("is still there")); assertEquals(2, writes("DELETE").size); assertEquals(1, m.jobs!!.size)
    }

    @Test fun aJobChangedSinceItWasAskedAboutIsntDeleted() {
        fake.addJob(id, "Old"); load(); val asked = job(); fake.setJob(id, buildJsonObject { put("prompt", "now something precious") }); delete(asked)
        assertTrue(said.last(), said.last().contains("wasn't deleted")); assertTrue(writes("DELETE").isEmpty())
        fake.jobs.clear(); delete(asked); assertEquals("That job is no longer on Local.", said.last()); assertTrue(writes("DELETE").isEmpty())
        // What was read long ago no longer speaks for the job.
        fake.addJob(id, "Old"); load(); fake.jobsDelayMs = 400; fake.requests.clear(); said.clear(); on { m.delete(job()) }; until { fake.requests.isNotEmpty() }; elapsed += JobsModel.FRESH_MS + 1; until { said.isNotEmpty() }
        assertEquals("That took too long. Nothing was deleted.", said.last()); assertTrue(writes("DELETE").isEmpty())
    }
}

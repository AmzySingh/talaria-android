package app.talaria.jobs

import app.talaria.api.HermesJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class JobTest {
    private fun job(json: String) = Job.parse(HermesJson.parseToJsonElement(json).jsonObject)

    @Test fun commonSchedulesInPlainWords() {
        val t = " (agent's time)"
        mapOf(
            "* * * * *" to "Every minute", "*/15 * * * *" to "Every 15 minutes", "0 * * * *" to "Every hour, on the hour", "5 * * * *" to "Every hour, 5 minutes past", "1 * * * *" to "Every hour, 1 minute past", "1 */2 * * *" to "Every 2 hours, 1 minute past$t",
            "0 */6 * * *" to "Every 6 hours, on the hour$t", "0 9 * * *" to "Every day at 09:00$t", "30 7,19 * * *" to "Every day at 07:30 and 19:30$t",
            "0 9 * * 1-5" to "Weekdays at 09:00$t", "0 9 * * mon-fri" to "Weekdays at 09:00$t", "0 10 * * 0,6" to "Weekends at 10:00$t", "0 10 * * 6-7" to "Weekends at 10:00$t", "0 9 * * 0-7" to "Every day at 09:00$t", "0 9 * * 5-7" to "Every Friday, Saturday and Sunday at 09:00$t",
            // Hermes runs these every day, whatever day they name
            "0 9 * * 7-7" to "Custom: 0 9 * * 7-7", "0 9 * * 3-3" to "Custom: 0 9 * * 3-3",
            "0 10 * * 7" to "Every Sunday at 10:00$t", "15 8 * * MON,WED,FRI" to "Every Monday, Wednesday and Friday at 08:15$t",
            "0 3 1 * *" to "The 1st of every month at 03:00$t", "0 3 2,13,23 * *" to "The 2nd, the 13th and the 23rd of every month at 03:00$t",
        ).forEach { (e, w) -> assertEquals(e, w, ScheduleWords.cron(e)) }
        assertEquals("Every day at 09:00 (Europe/London)", ScheduleWords.cron("0 9 * * *", "Europe/London"))
    }

    @Test fun anythingNotFullyUnderstoodIsShownAsItIs() {
        listOf("0 9 1 * 1", "0 9 * 1 *", "*/7 * * * *", "0 9-17 * * *", "0 9 * * 5-2", "61 9 * * *", "0 24 * * *", "0 9 * * 8", "0 0 9 * * *", "@daily", "0 9 L * *", "0 9 * * 1#2", "*/60 * * * *", "")
            .forEach { assertEquals("Custom: $it", ScheduleWords.cron(it)) }
    }

    @Test fun intervalsOneOffsAndUnknowns() {
        fun s(json: String, display: String? = null) = ScheduleWords.of(HermesJson.parseToJsonElement(json).jsonObject, display, null, ZoneId.of("UTC"))
        assertEquals("Every 30 minutes", s("""{"kind":"interval","minutes":30}"""))
        assertEquals("Every hour", s("""{"kind":"interval","minutes":60}"""))
        assertEquals("Every 24 hours", s("""{"kind":"interval","minutes":1440}"""))
        assertEquals("every 1.5m", s("""{"kind":"interval","minutes":1.5}""", "every 1.5m"))
        assertEquals("Once, 4 Mar 2031 09:30", s("""{"kind":"once","run_at":"2031-03-04T09:30:00+00:00"}"""))
        assertEquals("sometimes", s("""{"kind":"new-kind"}""", "sometimes"))
        assertEquals("Unknown schedule", ScheduleWords.of(null, "?", null))
    }

    @Test fun momentsAreInThePhonesTimezone() {
        val now = Instant.parse("2030-06-10T22:30:00Z")
        val z = ZoneId.of("Asia/Kolkata") // 04:00 on the 11th
        fun m(s: String) = ScheduleWords.moment(Job.instant(s)!!, now, z)
        assertEquals("today 14:30", m("2030-06-11T09:00:00+00:00"))
        assertEquals("tomorrow 01:30", m("2030-06-11T13:00:00-07:00"))
        assertEquals("yesterday 23:00", m("2030-06-10T17:30:00Z"))
        assertNull(Job.instant("soon")); assertNull(Job.instant(null))
    }

    // ---- OUT-11: one clock ----

    private fun cron(expr: String, next: String?, more: String = "") = job("""{"id":"0123456789ab","enabled":true,"schedule":{"kind":"cron","expr":"$expr"},"next_run_at":${next?.let { "\"$it\"" }}$more}""")
    private val now = Instant.parse("2030-06-10T22:30:00Z")

    @Test fun whoseClockItIsIsSaidOnlyWhereItIsntThePhones() {
        val berlin = ZoneId.of("Europe/Berlin"); val london = ZoneId.of("Europe/London"); val kolkata = ZoneId.of("Asia/Kolkata")
        val j = cron("55 15 * * *", "2030-06-12T15:55:00+02:00")
        assertEquals("Every day at 15:55", j.scheduleShown(berlin)); assertEquals("", j.yours(berlin)); assertEquals("Every day 15:55", j.scheduleBrief(berlin))
        assertEquals("Every day at 15:55 (agent's time)", j.scheduleShown(london)); assertEquals(" your time", j.yours(london))
        assertEquals("Every day 15:55 (agent's time)", j.scheduleBrief(london)); assertEquals("next Wed 14:55 your time", j.nextBrief(now, london))
        assertEquals("half an hour off is off", " your time", j.yours(kolkata))
        assertEquals("a job with a clock of its own says which", "Every day at 15:55 (Asia/Tokyo)", cron("55 15 * * *", "2030-06-12T15:55:00+09:00", ""","timezone":"Asia/Tokyo"""").scheduleShown(berlin))
        assertEquals("", cron("55 15 * * *", "2030-06-12T15:55:00+09:00", ""","timezone":"Asia/Tokyo"""").yours(ZoneId.of("Asia/Tokyo")))
    }

    /** The same clock in winter, another in summer: what counts is the next run. */
    @Test fun summerTimeThatOnlyOneOfThemHasCounts() {
        val london = ZoneId.of("Europe/London")
        assertTrue(cron("0 8 * * *", "2030-01-12T08:00:00+00:00").sameClock(london)); assertFalse(cron("0 8 * * *", "2030-07-12T08:00:00+00:00").sameClock(london))
        assertEquals("the same day of the month on both", false, cron("0 0 * * *", "2030-06-12T00:00:00+00:00").sameClock(ZoneId.of("Etc/GMT-14")))
    }

    @Test fun schedulesWithSeveralTimesNoneOrNoNextRun() {
        val utc = ZoneId.of("UTC"); val kolkata = ZoneId.of("Asia/Kolkata"); val berlin = ZoneId.of("Europe/Berlin")
        // Every hour: only the minute can differ.
        assertEquals("Every hour", cron("0 * * * *", "2030-06-11T00:00:00+00:00").scheduleBrief(berlin)); assertEquals("", cron("0 * * * *", "2030-06-11T00:00:00+00:00").yours(berlin))
        cron("0 * * * *", "2030-06-11T00:00:00+00:00").let { assertEquals("Every hour, on the hour (agent's time)", it.scheduleShown(kolkata)); assertEquals("next 04:30 your time", it.copy(nextRun = Instant.parse("2030-06-10T23:00:00Z")).nextBrief(now, kolkata)) }
        // Two times a day: an hour off, one of them could look right.
        val twice = cron("0 7,8 * * *", "2030-06-11T07:00:00+00:00")
        assertEquals("Every day at 07:00 and 08:00", twice.scheduleShown(utc)); assertFalse(twice.sameClock(ZoneId.of("Etc/GMT-1")))
        // No next run, or one written on no known clock: it isn't said to be the phone's.
        assertEquals("Every day at 09:00 (agent's time)", cron("0 9 * * *", null).scheduleShown(utc)); assertFalse(cron("0 7,8 * * *", "2030-06-11T05:00:00Z").sameClock(berlin))
        assertTrue("an old record in UTC: one time to compare", cron("0 9 * * *", "2030-06-11T07:00:00Z").sameClock(berlin))
        // No time of day at all: as it was.
        for (e in listOf("*/15 * * * *", "0 9 1 * 1")) cron(e, "2030-06-11T00:00:00+00:00").let { assertEquals(it.schedule, it.scheduleShown(kolkata)); assertEquals("", it.yours(kolkata)) }
        // While a Run now waits in its place, the turn that comes back is the one looked at.
        cron("0 9 * * *", "2030-06-10T22:31:00+00:00", ""","manual_run_at":"2030-06-10T22:31:00+00:00","manual_run_restore_at":"2030-06-11T09:00:00+00:00"""").let { assertTrue(it.queued); assertTrue(it.sameClock(utc)) }
    }

    @Test fun aRowsDaysAndTimes() {
        val utc = ZoneId.of("UTC")
        assertEquals("Fridays 10:00", cron("0 10 * * 5", "2030-06-14T10:00:00+00:00").scheduleBrief(utc)); assertEquals("Weekdays 08:00", cron("0 8 * * 1-5", "2030-06-11T08:00:00+00:00").scheduleBrief(utc))
        fun near(s: String) = ScheduleWords.near(Instant.parse(s), now, utc)
        assertEquals("tomorrow 08:00", near("2030-06-11T08:00:00Z")); assertEquals("Fri 10:00", near("2030-06-14T10:00:00Z"));
        assertEquals("Saturday 06:00", near("2030-06-08T06:00:00Z")); assertEquals("a week on, the date", "Mon 17 Jun 08:00", near("2030-06-17T08:00:00Z")); assertEquals("Mon 3 Jun 08:00", near("2030-06-03T08:00:00Z"))
        assertEquals("23:00", ScheduleWords.soon(Instant.parse("2030-06-10T23:00:00Z"), now, utc))
    }

    // ---- OUT-3: how it is doing ----

    @Test fun howAJobIsDoing() {
        val utc = ZoneId.of("UTC")
        fun h(more: String, state: String = "scheduled", enabled: Boolean = true) = job("""{"id":"0123456789ab","enabled":$enabled,"state":"$state","next_run_at":"2030-06-12T00:00:00Z"$more}""").health(now, utc)
        val at = ""","last_run_at":"2030-06-10T15:55:00Z""""
        assertEquals(JobHealth("Failed today 15:55", bad = true), h("""$at,"last_status":"error""""))
        assertEquals(JobHealth("Failed today 15:55", bad = true), h("""$at,"last_status":"error"""", "paused", enabled = false))
        assertEquals("running again doesn't hide it", JobHealth("Failed today 15:55", bad = true), h("""$at,"last_status":"error","live_execution":{"id":"x"}"""))
        assertEquals(JobHealth("Worked today 15:55", good = true), h("""$at,"last_status":"ok""""))
        assertEquals("ran, but nobody got it", JobHealth("Not delivered today 15:55", bad = true), h("""$at,"last_status":"ok","last_delivery_error":"chat not found""""))
        assertEquals(JobHealth("Not delivered today 15:55", bad = true), h("""$at,"last_status":"delivery_failed""""))
        assertEquals(JobHealth("Can't be scheduled", bad = true), h("""$at,"last_status":"ok"""", "error", enabled = false))
        assertEquals(JobHealth("Result unknown today 15:55", bad = true), h("""$at,"last_status":"unknown""""))
        assertEquals(JobHealth("Not run yet"), h("")); assertEquals(JobHealth("Running"), h(""","live_execution":{"id":"x"}"""))
        assertEquals(JobHealth("Paused"), h("""$at,"last_status":"ok"""", "paused", enabled = false)); assertEquals(JobHealth("Finished"), h("""$at,"last_status":"ok"""", "completed", enabled = false))
        for ((s, w) in mapOf("cancelled" to "Stopped", "missed" to "Missed", "delivery_queued" to "Ran")) assertEquals(JobHealth("$w today 15:55"), h("""$at,"last_status":"$s""""))
        for (s in listOf("error", "failed", "blocked_config", "timeout", "unknown", "delivery_failed", "a_new_word")) h("""$at,"last_status":"$s"""").let { assertTrue(s, it.bad && !it.good) }
    }

    /** As Hermes v1.0.0 sends it: the job's own record keeps the run before (`last_status`), only the newest row says what came of this one. */
    private fun rows(row: String, more: String = "", last: String = "ok", at: String = "2030-06-09T15:55:00+00:00", state: String = "scheduled") = job("""{"id":"0123456789ab","enabled":${state == "scheduled"},"state":"$state",
        "next_run_at":"2030-06-12T00:00:00Z","last_run_at":"$at","last_status":"$last","live_execution":null,"latest_execution":{"id":"x","job_id":"0123456789ab","source":"scheduler",$row}$more}""")
    private val cutOff = """"status":"unknown","claimed_at":"2030-06-10T15:55:00+00:00","started_at":"2030-06-10T15:55:01+00:00","finished_at":"2030-06-10T18:10:00+00:00","error":"Scheduler restarted after this execution's owner exited.""""
    private val passedOver = """"status":"missed","claimed_at":"2030-06-10T15:55:00+00:00","started_at":null,"finished_at":"2030-06-10T15:55:00+00:00","scheduled_instant":"2030-06-10T09:00:00+00:00","error":"missed ×1 (skipped, catch-up off)""""

    @Test fun aRunCutOffIsntTheOneBeforeThatWorked() {
        val utc = ZoneId.of("UTC"); val j = rows(cutOff)
        assertEquals("when it ran, not when that was found out", JobHealth("Result unknown today 15:55", bad = true), j.health(now, utc)); assertFalse(j.worked)
        assertEquals("Scheduler restarted after this execution's owner exited.", j.lastError)
        // Hermes pauses such a job: it isn't put away with those the owner paused.
        val paused = rows(cutOff, ""","paused_reason":"its last run has no known end"""", state = "paused")
        assertEquals(JobHealth("Result unknown today 15:55", bad = true), paused.health(now, utc)); assertFalse(paused.quiet); assertEquals("paused", paused.nextBrief(now, utc))
        // An older delivery's error isn't this run's.
        assertEquals("Result unknown today 15:55", rows(cutOff, ""","last_delivery_error":"chat not found"""").health(now, utc).words)
        // Finished since: the job's own record is the newer one. Hermes writes it just before it closes the row.
        assertEquals(JobHealth("Worked today 18:00", good = true), rows(cutOff, at = "2030-06-10T18:00:00+00:00").health(now, utc))
        // It runs again: that isn't known to be cut off.
        assertEquals("Running", job("""{"id":"0123456789ab","last_run_at":"2030-06-09T15:55:00Z","last_status":"ok","live_execution":{"id":"y","status":"running"},"latest_execution":{"id":"x",$cutOff}}""").health(now, utc).words)
    }

    @Test fun aRunThatWasMissedIsSaidAndNotPutAway() {
        val utc = ZoneId.of("UTC"); val j = rows(passedOver)
        assertEquals("neither good nor bad", JobHealth("Missed today 15:55"), j.health(now, utc)); assertFalse(j.bad); assertFalse(j.worked)
        for (state in listOf("paused", "completed")) rows(passedOver, state = state).let { assertEquals(state, "Missed today 15:55", it.health(now, utc).words); assertFalse(state, it.quiet) }
        assertEquals("paused", rows(passedOver, state = "paused").nextBrief(now, utc))
        assertEquals("a failure before it still counts", JobHealth("Failed yesterday 15:55", bad = true), rows(passedOver, last = "error").health(now, utc))
        assertEquals("no proof that it ran", false, j.ranSince(rows(""""status":"completed","claimed_at":"2030-06-09T15:50:00+00:00"""").copy(lastExecution = "w")))
    }

    /** `_record_run_outcome` leaves an older delivery's error standing while this result is queued, and after a run with nothing to say. */
    @Test fun aResultOnItsWayIsntUndelivered() {
        val utc = ZoneId.of("UTC"); val done = """"status":"completed","claimed_at":"2030-06-10T15:50:00+00:00","finished_at":"2030-06-10T15:55:01+00:00""""
        val old = ""","last_delivery_error":"chat not found""""; val at = "2030-06-10T15:55:00+00:00"
        val queued = rows(done, old, last = "delivery_queued", at = at); assertEquals(JobHealth("Ran today 15:55"), queued.health(now, utc)); assertFalse(queued.bad); assertNull(queued.deliveryError)
        assertEquals(JobHealth("Worked today 15:55", good = true), rows(done, "$old,\"last_run_silent\":true", at = at).health(now, utc))
        assertEquals("this run's own", JobHealth("Not delivered today 15:55", bad = true), rows(done, "$old,\"last_run_silent\":false", at = at).health(now, utc))
        assertEquals(JobHealth("Not delivered today 15:55", bad = true), rows(done, "$old,\"last_run_silent\":true", last = "delivery_failed", at = at).health(now, utc))
    }

    /** After a failure Hermes tries again in some minutes: that turn isn't one of the schedule's, but it is written on the agent's clock. */
    @Test fun aTryAgainInBetweenIsStillOnTheSameClock() {
        val berlin = ZoneId.of("Europe/Berlin"); val j = cron("0 9 * * *", "2030-06-11T09:10:00+02:00")
        assertTrue(j.sameClock(berlin)); assertEquals("Every day at 09:00", j.scheduleShown(berlin)); assertEquals("", j.yours(berlin))
        assertFalse(j.sameClock(ZoneId.of("Europe/London"))); assertTrue(cron("0 7,8 * * *", "2030-06-11T08:15:00+02:00").sameClock(berlin))
        val utc = "2030-01-11T09:10:00+00:00" // London's winter time looks like UTC: Hermes says that it moved the turn itself
        for (mark in listOf(""""unreachable_retry":{"attempt":2,"at":"$utc"}""", """"quota_hold_until":"$utc"""")) assertTrue(mark, cron("0 9 * * *", utc, ",$mark").sameClock(ZoneId.of("Europe/London")))
        assertFalse("written in UTC it says nothing of the agent's clock", cron("0 9 * * *", "2030-06-11T09:10:00Z").sameClock(ZoneId.of("UTC")))
        assertFalse("nor of a clock of the job's own", cron("0 9 * * *", "2030-06-11T09:10:00+02:00", ""","timezone":"Asia/Tokyo"""").sameClock(berlin))
    }

    @Test fun readsEveryStateAndSurvivesOddRecords() {
        val paused = job("""{"id":"0123456789ab","name":"x","enabled":false,"state":"paused","schedule":{"kind":"cron","expr":"0 9 * * *"},"next_run_at":"2020-01-01T00:00:00Z","paused_reason":"why"}""")
        assertTrue(paused.paused && paused.actionable && paused.missedRun(Instant.now()))
        assertFalse(paused.copy(nextRun = Instant.now().plusSeconds(180)).missedRun(Instant.now()))
        val failed = job("""{"id":"0123456789ab","last_status":"error","last_error":"disk full","last_run_at":"2030-01-01T00:00:00+02:00","live_execution":{"status":"running"}}""")
        assertTrue(failed.running); assertEquals("disk full", failed.lastError); assertEquals(Instant.parse("2029-12-31T22:00:00Z"), failed.lastRun)
        val ledgerOnly = job("""{"id":"0123456789ab","latest_execution":{"status":"failed","error":"gone","finished_at":"2030-01-01T00:00:00Z"}}""")
        assertEquals("failed", ledgerOnly.lastStatus); assertEquals("gone", ledgerOnly.lastError)
        val odd = job("""{"id":"../evil","enabled":null,"schedule":"weird","name":""}""")
        assertFalse(odd.actionable); assertEquals("../evil", odd.name); assertEquals("weird", odd.schedule)
        assertEquals("Unnamed job", job("{}").name)
        assertTrue(job("""{"id":"0123456789ab","state":"completed","enabled":false}""").let { it.finished && !it.paused })
    }
}

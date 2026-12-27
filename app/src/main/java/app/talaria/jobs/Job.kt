package app.talaria.jobs

import app.talaria.api.bool
import app.talaria.api.dbl
import app.talaria.api.int
import app.talaria.api.str
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One scheduled job as `GET /api/jobs` lists it (`cron/jobs.py` `list_jobs`). Every field may be missing. */
data class Job(
    val id: String,
    val name: String,
    val schedule: String,
    /** "scheduled", "paused", "completed", "error". */
    val state: String,
    val enabled: Boolean,
    val nextRun: Instant?,
    val lastRun: Instant?,
    val lastStatus: String?,
    val lastError: String?,
    val deliveryError: String?,
    val running: Boolean,
    val pausedReason: String?,
    /** A run that was asked for, here or elsewhere, that Hermes has accepted but not started (`cron/extra_fire.py` `queued`). */
    val queued: Boolean = false,
    /** The newest execution and whether it really ran (`completed`, `failed`): `missed` and `unknown` ones didn't, or can't be told. */
    val lastExecution: String? = null,
    val lastExecutionRan: Boolean = false,
    /** #54: what it does, as Hermes lists it ([instructions]). */
    val instructions: String? = null,
    /** 1.10.0: the run going on now, else the newest one, as far as Hermes records it. */
    val receipt: Receipt? = null,
    /** What it is set to do, for the form, and to tell whether somebody changed it. */
    val def: JobDef = JobDef(),
    /** How many of its scheduled runs it has had, as Hermes counts them against "how many times". */
    val completed: Int = 0,
    /** OUT-11: the times of day it is set to, by the agent's clock; null when its schedule names none. */
    val clock: ScheduleWords.Clock? = null,
    /** Its next turn as the agent wrote it, with that clock's offset; while a Run now waits in its place, the turn that comes back. */
    val slot: OffsetDateTime? = null,
    /** [slot] is one Hermes put in between, some minutes after a failure (`unreachable_retry`, `quota_hold_until`): written on its own clock. */
    val inBetween: Boolean = false,
    /** The very run its own record says failed: also when a later one was cut off, and nobody has seen it yet. */
    val failure: String? = null,
) {
    /**
     * One run of a job (`live_execution`, else `latest_execution`): how it went, and separately whether its result was
     * delivered. Any part Hermes doesn't send is null and isn't shown.
     */
    data class Receipt(val status: String?, val startedAt: Instant?, val finishedAt: Instant?, val delivery: String?, val running: Boolean) {
        /** "Finished in 2m 14s · Delivery queued": how it ran, then what became of its result. Null: nothing worth saying. */
        fun words(now: Instant = Instant.now()): String? {
            val took = startedAt?.let { s -> (if (running) now else finishedAt)?.let { e -> java.time.Duration.between(s, e).takeIf { !it.isNegative } } }
            val ran = when {
                running -> "Running" + (took?.let { " for ${span(it)}" } ?: "")
                status == "completed" -> "Finished" + (took?.let { " in ${span(it)}" } ?: "")
                status == "failed" -> "Failed" + (took?.let { " after ${span(it)}" } ?: "")
                status == "cancelled" -> "Stopped"
                status == "missed" -> "Missed"
                else -> null
            }
            return listOfNotNull(ran, deliveryWords(delivery)).joinToString(" · ").ifEmpty { null }
        }

        companion object {
            fun parse(o: JsonObject?, running: Boolean): Receipt? = o?.let {
                Receipt(it.str("status"), instant(it.str("started_at")), instant(it.str("finished_at")), it.str("delivery_outcome")?.takeIf { d -> d.isNotBlank() }, running)
            }

            /** Delivery told apart from the run: delivered, still to go, held back on purpose (the job is set to say nothing), or failed. Words Hermes may add later aren't guessed at. */
            fun deliveryWords(d: String?): String? = when (d?.lowercase()) {
                "delivered", "sent", "ok", "success" -> "Delivered"
                "queued", "pending", "retrying" -> "Delivery queued"
                "suppressed", "skipped", "silent" -> "Not delivered, on purpose"
                "failed", "error" -> "Delivery failed"
                else -> null
            }

            private fun span(d: java.time.Duration): String = d.seconds.let { s -> if (s >= 3600) "${s / 3600}h ${(s % 3600) / 60}m" else if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s" }
        }
    }

    /**
     * Run now is offered only where one tap is one run. While it's queued a second request changes nothing, but while it
     * runs it would queue another run; on a paused job it would also turn the schedule back on. Hermes has no "run only
     * if", so a job about to start by itself isn't offered either: it could start between the check and the request.
     */
    fun runnable(now: Instant): Boolean = enabled && !paused && !finished && !running && !queued && !dueSoon(now)
    /** Its time passed a while ago and nothing here says it started: it isn't "about to run", and Run now stays off (it could still start). */
    fun overdue(now: Instant): Boolean = !paused && !finished && !running && !queued && nextRun != null && nextRun.isBefore(now.minusSeconds(OVERDUE_S))
    fun dueSoon(now: Instant): Boolean = nextRun != null && nextRun.isBefore(now.plusSeconds(DUE_SOON_S))

    /** A run finished since [before] was read. A missing or different id alone isn't enough (Hermes lists none when its record can't be read). */
    fun ranSince(before: Job): Boolean = lastExecution != null && lastExecution != before.lastExecution && lastExecutionRan &&
        lastRun != null && (before.lastRun == null || lastRun.isAfter(before.lastRun))

    val paused: Boolean get() = !enabled && !finished
    /** It runs at one moment, then it's over. */
    val once: Boolean get() = def.schedule?.str("kind") == "once"
    /** Over for good: Hermes refuses Run now. A repeating job in "error" can still be resumed, but not from here. */
    val finished: Boolean get() = state == "completed" || state == "error"
    /** The id shape Hermes accepts in job URLs (`_JOB_ID_RE`). */
    val actionable: Boolean get() = ID.matches(id)

    /**
     * Resuming may start a run at once: a slot that passed while paused stays due (`resume_job`), and a one-off only just
     * late still runs. Two minutes are added for a phone clock that is behind.
     */
    fun missedRun(now: Instant): Boolean = paused && nextRun != null && !nextRun.isAfter(now.plusSeconds(120))

    /**
     * OUT-11: whether the times in [schedule] are also the phone's, at its next turn (so a summer time that differs then counts).
     * Hermes writes the turn with the offset of the clock it goes by; one written otherwise (an old record in UTC) says it only
     * where there is one time to compare. A turn in between (it tries again some minutes after a failure) fits no time of the
     * schedule, but is on that clock too. Not known: not the same.
     */
    fun sameClock(zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val c = clock ?: return true
        val there = slot?.toLocalDateTime() ?: return c.hours == null
        val here = slot.atZoneSameInstant(zone).toLocalDateTime()
        if (c.hours == null) return there.minute != c.minute || here.minute == c.minute
        if (c.fits(there) || def.timezone == null && (inBetween || slot.offset != java.time.ZoneOffset.UTC)) return here == there
        return c.hours.size == 1 && c.fits(here)
    }

    /** [schedule], saying whose clock it is on only when that isn't the phone's. */
    fun scheduleShown(zone: ZoneId = ZoneId.systemDefault()): String = when {
        clock == null -> schedule
        clock.hours == null -> if (sameClock(zone)) schedule else schedule + clock.where
        else -> if (sameClock(zone)) schedule.removeSuffix(clock.where) else schedule
    }

    /** The same for a row: "Every day 15:55", "Fridays 10:00", "Every hour". */
    fun scheduleBrief(zone: ZoneId = ZoneId.systemDefault()): String =
        scheduleShown(zone).let { if (clock == null) it else it.replace(", on the hour", "").replace(" at ", " ").replace(ONE_DAY, "$1s ") }

    companion object {
        private val ONE_DAY = Regex("^Every (\\w+day) (?=\\d)")
        const val DUE_SOON_S = 120L
        const val OVERDUE_S = 300L
        private val ID = Regex("[a-f0-9]{12}")

        fun parse(o: JsonObject): Job {
            val sched = o["schedule"] as? JsonObject
            val latest = o["latest_execution"] as? JsonObject
            val enabled = o.bool("enabled") ?: true
            val id = o.str("id") ?: ""
            val queued = enabled && o.str("manual_run_at") != null && o.str("manual_run_at") == o.str("next_run_at")
            val own = o.str("last_status"); val ownAt = instant(o.str("last_run_at"))
            val newer = notInRecord(latest.takeIf { o["live_execution"] !is JsonObject }, own, ownAt)
            // An older delivery's error stands in the record until a result is sent again: not said of one still queued, nor of a run that had none.
            val old = newer != null || own == "delivery_queued" || o.bool("last_run_silent") == true && own in OK
            return Job(
                id = id,
                name = o.str("name")?.takeIf { it.isNotBlank() } ?: id.ifBlank { "Unnamed job" },
                schedule = ScheduleWords.of(sched, o.str("schedule_display") ?: o.str("schedule"), o.str("timezone")),
                state = o.str("state") ?: if (enabled) "scheduled" else "paused",
                enabled = enabled,
                nextRun = instant(o.str("next_run_at")),
                lastRun = newer?.let(::began) ?: ownAt ?: instant(latest?.str("finished_at")),
                lastStatus = newer?.str("status") ?: own ?: latest?.str("status"),
                lastError = o.str("last_error")?.takeIf { it.isNotBlank() && newer == null } ?: latest?.str("error")?.takeIf { it.isNotBlank() && (newer != null || own == null) },
                deliveryError = o.str("last_delivery_error")?.takeIf { it.isNotBlank() && !old },
                failure = (own ?: latest?.str("status"))?.takeIf { it == "error" || it == "failed" }?.let { "$id|${ownAt ?: instant(latest?.str("finished_at")) ?: latest?.str("id")}" },
                running = o["live_execution"] is JsonObject,
                pausedReason = o.str("paused_reason")?.takeIf { it.isNotBlank() },
                queued = queued,
                lastExecution = latest?.str("id"),
                lastExecutionRan = latest?.str("status") in setOf("completed", "failed"),
                instructions = instructions(o),
                receipt = Receipt.parse(o["live_execution"] as? JsonObject, running = true) ?: Receipt.parse(latest, running = false),
                def = JobDef.parse(o),
                completed = (o["repeat"] as? JsonObject)?.int("completed") ?: 0,
                clock = sched?.takeIf { it.str("kind") == "cron" }?.str("expr")?.let { ScheduleWords.clock(it, o.str("timezone")) },
                slot = o.str(if (queued) "manual_run_restore_at" else "next_run_at")?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() },
                inBetween = !queued && o.str("next_run_at").let { it != null && (it == (o["unreachable_retry"] as? JsonObject)?.str("at") || it == o.str("quota_hold_until")) },
            )
        }

        /** When a run began, as its row says; one that was missed: when that was found. */
        private fun began(row: JsonObject): Instant? = instant(row.str("started_at")) ?: instant(row.str("claimed_at")) ?: instant(row.str("finished_at"))

        /**
         * The newest run, where the job's own record ([own], [ownAt]) still speaks of the one before: Hermes writes a run that was
         * cut off, or missed, only as a row of its own. One it wrote both ways has begun before the record was. A missed run
         * doesn't cover up a failure before it.
         */
        private fun notInRecord(latest: JsonObject?, own: String?, ownAt: Instant?): JsonObject? = latest?.takeIf {
            val s = it.str("status"); val at = began(it)
            (s == "unknown" || s == "missed" && (own == null || own in OK || own in NO_FAILURE)) && at != null && (ownAt == null || at.isAfter(ownAt))
        }

        /**
         * What a job does, as Hermes runs it (`cron/scheduler.py`): a job that only runs a script never reads its words
         * (`no_agent`); otherwise what it watches (it wakes only on a change), a script it runs first, its skills, then its words.
         */
        fun instructions(o: JsonObject): String? {
            fun s(k: String) = o.str(k)?.trim()?.takeIf { it.isNotEmpty() }
            if (o.bool("no_agent") == true) return s("script")?.let { "Runs a script: $it" }
            val skills = ((o["skills"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty() + listOfNotNull(s("skill"))).distinct()
            return listOfNotNull(
                s("monitor_url")?.let { "Watches $it for changes" },
                s("monitor_script")?.let { "Watches what $it prints, and works only when it changes" },
                s("script")?.let { "Runs $it first" },
                skills.takeIf { it.isNotEmpty() }?.let { if (it.size == 1) "Uses the skill ${it[0]}" else "Uses the skills ${it.joinToString()}" },
                s("prompt"),
            ).joinToString("\n").takeIf { it.isNotEmpty() }
        }

        fun instant(iso: String?): Instant? = iso?.let {
            runCatching { OffsetDateTime.parse(it).toInstant() }.recoverCatching { _ -> Instant.parse(it) }.getOrNull()
        }
    }
}

/** "Every day at 09:00 (agent's time)". Anything it doesn't fully understand is shown as it is, never guessed. */
object ScheduleWords {
    private val hm = DateTimeFormatter.ofPattern("HH:mm")

    fun of(s: JsonObject?, display: String?, timezone: String?, zone: ZoneId = ZoneId.systemDefault()): String = when (s?.str("kind")) {
        "interval" -> s.dbl("minutes")?.let { every(it) }
        "once" -> Job.instant(s.str("run_at"))?.let { "Once, ${moment(it, zone = zone)}" }
        "cron" -> s.str("expr")?.let { cron(it, timezone) }
        else -> null
    } ?: display?.takeIf { it.isNotBlank() && it != "?" } ?: "Unknown schedule"

    private fun every(minutes: Double): String? {
        val m = minutes.toLong()
        return when {
            m <= 0 || m.toDouble() != minutes -> null
            m % 1440 == 0L -> if (m == 1440L) "Every 24 hours" else "Every ${m / 1440} days"
            m % 60 == 0L -> if (m == 60L) "Every hour" else "Every ${m / 60} hours"
            else -> if (m == 1L) "Every minute" else "Every $m minutes"
        }
    }

    /** [hours] null: every hour, at [minute]. [where]: whose clock, as it is said after the time. */
    data class Clock(val hours: Set<Int>?, val minute: Int, val where: String) {
        fun fits(t: java.time.LocalDateTime) = t.minute == minute && (hours == null || t.hour in hours)
    }

    private fun whose(timezone: String?) = " (" + (timezone?.takeIf { it.isNotBlank() } ?: "agent's time") + ")"

    /** The times of day [cron] says. Null where it says none, or shows the schedule as it is. */
    fun clock(expr: String, timezone: String?): Clock? {
        if (plain(expr.trim(), timezone) == null) return null
        val (min, hour) = expr.trim().split(Regex("\\s+"))
        val m = number(min, 0..59) ?: return null
        val hours = if (hour == "*") null else step(hour, 24)?.let { n -> (0..23).filter { it % n == 0 }.toSet() } ?: hour.split(',').mapNotNull { number(it, 0..23) }.toSet()
        return Clock(hours, m, whose(timezone))
    }

    fun cron(expr: String, timezone: String? = null): String = plain(expr.trim(), timezone) ?: "Custom: ${expr.trim()}"

    private fun plain(expr: String, timezone: String?): String? {
        val p = expr.split(Regex("\\s+"))
        if (p.size != 5) return null
        val (min, hour, dom, month, dow) = p
        val where = whose(timezone)
        val anyDay = dom == "*" && month == "*" && dow == "*"
        if (anyDay && hour == "*") {
            if (min == "*" || min == "*/1") return "Every minute"
            step(min, 60)?.let { return "Every $it minutes" }
            number(min, 0..59)?.let { return if (it == 0) "Every hour, on the hour" else "Every hour, ${past(it)}" }
            return null
        }
        val m = number(min, 0..59) ?: return null
        if (anyDay) step(hour, 24)?.let { return "Every $it hours, " + (if (m == 0) "on the hour" else past(m)) + where }
        val times = hour.split(',').map { number(it, 0..23) ?: return null }.distinct().sorted()
            .joinToString(", ") { "%02d:%02d".format(Locale.ROOT, it, m) }.replaceLastComma()
        val days = when {
            month != "*" -> return null
            dom != "*" && dow != "*" -> return null // cron means "either": too easy to misread
            dom != "*" -> dom.split(',').map { number(it, 1..31) ?: return null }.distinct().sorted().let { ds -> ds.joinToString(", ") { ordinal(it) }.replaceLastComma() + " of every month" }
            dow != "*" -> days(dow) ?: return null
            else -> "Every day"
        }
        return "${days.replaceFirstChar { it.uppercase() }} at $times$where"
    }

    private fun past(m: Int) = if (m == 1) "1 minute past" else "$m minutes past"

    private val names = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private fun day(s: String): Int? = number(s, 0..7)?.let { it % 7 } ?: names.indexOfFirst { it.take(3) == s.lowercase() }.takeIf { it >= 0 }

    private fun days(field: String): String? {
        val set = sortedSetOf<Int>()
        for (part in field.split(',')) {
            val ends = part.split('-')
            val a = day(ends[0]) ?: return null
            if (ends.size == 1) { set += a; continue }
            if (ends.size != 2) return null
            val last = day(ends[1]) ?: return null
            val b = if (last == 0 && (a > 0 || ends[1] == "7")) 7 else last // "0-7", "1-7" and "fri-sun" run on to Sunday
            if (b <= a || ends[0] == ends[1]) return null // Hermes takes "3-3" for every day: too easy to misread
            (a..b).forEach { set += it % 7 }
        }
        return when (set.toList()) {
            listOf(0, 1, 2, 3, 4, 5, 6) -> "Every day"
            listOf(1, 2, 3, 4, 5) -> "Weekdays"
            listOf(0, 6) -> "Weekends"
            else -> "Every " + set.sortedBy { (it + 6) % 7 }.joinToString(", ") { names[it].replaceFirstChar { c -> c.uppercase() } }.replaceLastComma()
        }
    }

    private fun step(s: String, whole: Int): Int? = s.removePrefix("*/").takeIf { it != s }?.toIntOrNull()?.takeIf { it in 2 until whole && whole % it == 0 }
    private fun number(s: String, range: IntRange): Int? = s.takeIf { t -> t.isNotEmpty() && t.all { it.isDigit() } }?.toIntOrNull()?.takeIf { it in range }
    private fun String.replaceLastComma(): String = lastIndexOf(", ").let { if (it < 0) this else substring(0, it) + " and " + substring(it + 2) }
    private fun ordinal(n: Int) = "the $n" + when { n in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

    /** A moment in the phone's timezone: "today 14:05", "Wed 09:00", "3 Feb 09:00". */
    fun moment(at: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val t = at.atZone(zone)
        val today: LocalDate = now.atZone(zone).toLocalDate()
        val d = t.toLocalDate()
        val day = when {
            d == today -> "today"
            d == today.plusDays(1) -> "tomorrow"
            d == today.minusDays(1) -> "yesterday"
            d.year == today.year -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(t)
            else -> DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()).format(t)
        }
        return "$day ${hm.format(t)}"
    }

    /** As [moment], and a day of the week alone where it can only be that one: "Fri 09:00" to come, "Sunday 06:00" gone by. */
    fun near(at: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val t = at.atZone(zone)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), t.toLocalDate())
        return when (days) {
            in 2L..6L -> DateTimeFormatter.ofPattern("EEE HH:mm", Locale.getDefault()).format(t)
            in -6L..-2L -> DateTimeFormatter.ofPattern("EEEE HH:mm", Locale.getDefault()).format(t)
            else -> moment(at, now, zone)
        }
    }

    /** As [near]; today, only the time. */
    fun soon(at: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String = near(at, now, zone).removePrefix("today ")
}

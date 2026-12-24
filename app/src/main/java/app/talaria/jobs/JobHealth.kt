package app.talaria.jobs

import java.time.Instant
import java.time.ZoneId

/** OUT-3: how a job is doing, in a word or two ("Failed today 15:55"). [bad] is said in red, [good] in green; the words alone tell it too. */
data class JobHealth(val words: String, val bad: Boolean = false, val good: Boolean = false)

internal val OK = setOf("ok", "success", "completed")
internal val NO_FAILURE = setOf("cancelled", "missed", "claimed", "running", "delivery_queued")

/** Its last run worked, as far as Hermes says. */
val Job.worked: Boolean get() = lastStatus in OK
/** Any failure Hermes names, also a result that couldn't be delivered and a run nobody knows the end of. */
val Job.failed: Boolean get() = lastStatus != null && lastStatus !in OK && lastStatus !in NO_FAILURE
/** It ran; only its result couldn't be sent on. */
val Job.undelivered: Boolean get() = lastStatus == "delivery_failed" || !failed && deliveryError != null
/** Something went wrong: it comes first, whatever else is true of it (paused, running again). "error": Hermes can't schedule it. */
val Job.bad: Boolean get() = failed || deliveryError != null || state == "error"
/** Paused or over, and nothing went wrong or was missed: these sit together in a closed group. */
val Job.quiet: Boolean get() = !bad && !missed && (paused || finished)
/** Its last turn passed without a run: nothing went wrong, but it isn't put away unsaid. */
private val Job.missed: Boolean get() = lastStatus == "missed"

fun Job.health(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): JobHealth {
    val at = lastRun?.let { " " + ScheduleWords.near(it, now, zone) } ?: ""
    return when {
        state == "error" -> JobHealth("Can't be scheduled", bad = true)
        undelivered -> JobHealth("Not delivered$at", bad = true)
        lastStatus == "unknown" -> JobHealth("Result unknown$at", bad = true)
        failed -> JobHealth("Failed$at", bad = true)
        running -> JobHealth("Running")
        queued -> JobHealth("Waiting to start")
        missed -> JobHealth("Missed$at")
        finished -> JobHealth("Finished")
        paused -> JobHealth("Paused")
        worked -> JobHealth("Worked$at", good = true)
        lastStatus == "claimed" || lastStatus == "running" -> JobHealth("Running")
        lastStatus == "cancelled" -> JobHealth("Stopped$at")
        lastRun == null -> JobHealth("Not run yet")
        else -> JobHealth("Ran$at") // its result is on its way, or Hermes doesn't say how it went
    }
}

/** What a row says after the schedule: "next tomorrow 15:55", or why that isn't said. Null: nothing the row doesn't say already. */
fun Job.nextBrief(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? = when {
    finished -> null
    paused -> "paused".takeIf { !quiet }
    running && bad -> "running now"
    queued -> "waiting to start".takeIf { bad }
    nextRun == null -> "next run unknown"
    overdue(now) -> "was due ${ScheduleWords.soon(nextRun, now, zone)}"
    once -> null // its schedule is that very moment
    else -> "next ${ScheduleWords.soon(nextRun, now, zone)}" + yours(zone)
}

/** " your time", where the schedule beside it is on another clock. */
fun Job.yours(zone: ZoneId = ZoneId.systemDefault()): String = if (sameClock(zone)) "" else " your time"

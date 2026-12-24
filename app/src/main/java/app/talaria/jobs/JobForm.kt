package app.talaria.jobs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.bool
import app.talaria.api.dbl
import app.talaria.api.int
import app.talaria.api.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What a job is set to do, as Hermes keeps it, without anything its runs change. Two of these that differ: somebody changed the
 * job. Only fields known to be settings are in it, so a job that runs all the time never looks changed.
 */
data class JobDef(
    val name: String = "", val prompt: String = "", val schedule: JsonObject? = null, val timezone: String? = null,
    val skills: List<String> = emptyList(), val times: Int? = null, val deliver: String? = null,
    /** A job that only runs a script never reads its words; one with a script or something to watch may have none. */
    val script: String? = null, val scriptOnly: Boolean = false, val watches: String? = null,
    /** Where only its failures go, when that was set apart. */
    val failDeliver: String? = null,
) {
    /** Is every setting in [body] (a create or an edit) what this job has? Null: the rest is, but its time can't be told ("in 2h" is kept as a moment). */
    fun has(body: JsonObject): Boolean? = body.map { (k, v) ->
        when (k) {
            "name" -> name.trim() == (v as? JsonPrimitive)?.content
            "prompt" -> prompt.trim() == (v as? JsonPrimitive)?.content
            "skills" -> skills == (v as? JsonArray)?.map { (it as JsonPrimitive).content }
            "repeat" -> times == if (v is JsonNull) null else (v as? JsonPrimitive)?.content?.toIntOrNull()
            "schedule" -> (v as? JsonPrimitive)?.content?.let(::runsAt)
            else -> false
        }
    }.let { all -> if (false in all) false else if (null in all) null else true }

    /** As `parse_schedule` keeps [text]: a repeating time keeps the words or the minutes; of a single one only the moment is left. */
    private fun runsAt(text: String): Boolean? {
        val s = schedule ?: return false
        return when (s.str("kind")) {
            "cron" -> text == s.str("expr") || text == s.str("display")
            "interval" -> text == s.str("display") || EVERY.matchEntire(text)?.let { (it.groupValues[1].ifEmpty { "1" }).toInt() * MINUTES.getValue(it.groupValues[2].lowercase(Locale.ROOT)) == s.dbl("minutes") } == true
            "once" -> Job.instant(text)?.let { it == Job.instant(s.str("run_at")) } ?: if (JobText(kind = JobWhen.Custom, custom = text).oneOff) null else false
            else -> null
        }
    }

    companion object {
        /** `parse_duration`: "30m", "every 2 hours", "hour". */
        private val EVERY = Regex("(?:every\\s+)?(\\d{0,6})\\s*(m|h|d)(?:in|ins|inute|inutes|r|rs|our|ours|ay|ays)?", RegexOption.IGNORE_CASE)
        private val MINUTES = mapOf("m" to 1.0, "h" to 60.0, "d" to 1440.0)

        fun parse(o: JsonObject): JobDef {
            fun s(k: String) = o.str(k)?.takeIf { it.isNotBlank() }
            val repeat = o["repeat"]
            val deliver = (o["deliver"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.joinToString(", ") ?: s("deliver")
            return JobDef(
                name = o.str("name").orEmpty(), prompt = o.str("prompt").orEmpty(), schedule = o["schedule"] as? JsonObject, timezone = s("timezone"),
                skills = ((o["skills"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }.orEmpty() + listOfNotNull(s("skill")?.trim())).filter { it.isNotEmpty() }.distinct(),
                times = (repeat as? JsonObject)?.int("times") ?: o.int("repeat"), deliver = deliver,
                script = s("script"), scriptOnly = o.bool("no_agent") == true, watches = s("monitor_url") ?: s("monitor_script"),
                failDeliver = s("failure_deliver"),
            )
        }
    }
}

/** The choices for when a job runs. Anything else is [Custom]: Hermes' own text, never a guess. */
enum class JobWhen(val label: String) { Daily("Every day at"), Weekdays("Weekdays at"), Hours("Every few hours"), Once("Once"), Custom("Custom") }

/** What is written in the form. */
data class JobText(
    val name: String = "", val prompt: String = "", val kind: JobWhen = JobWhen.Daily, val time: String = "09:00", val hours: String = "2",
    val day: LocalDate = LocalDate.now().plusDays(1), val custom: String = "", val times: String = "", val skills: List<String> = emptyList(),
) {
    /** "09:00", "9:00", "0900" and "9" are all nine o'clock. */
    val clock: LocalTime? get() {
        val m = CLOCK.matchEntire(time.trim()) ?: return null
        return runCatching { LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].ifEmpty { "0" }.toInt()) }.getOrNull()
    }
    private fun moment(zone: ZoneId): Instant? = clock?.let { day.atTime(it).atZone(zone).toInstant() }

    /** For Hermes. Null: not filled in. A one-off carries the phone's own offset, so it is that moment on any machine. */
    fun schedule(zone: ZoneId = ZoneId.systemDefault()): String? = when (kind) {
        JobWhen.Daily -> clock?.let { "${it.minute} ${it.hour} * * *" }
        JobWhen.Weekdays -> clock?.let { "${it.minute} ${it.hour} * * 1-5" }
        JobWhen.Hours -> hours.toIntOrNull()?.takeIf { it in 1..999 }?.let { "every ${it}h" }
        JobWhen.Once -> moment(zone)?.let { ISO.format(it.atZone(zone)) }
        JobWhen.Custom -> custom.trim().ifEmpty { null }
    }

    /** As the list will say it. Null: not filled in, or words only Hermes itself can read. */
    fun words(timezone: String?, zone: ZoneId = ZoneId.systemDefault()): String? = schedule(zone)?.let { s ->
        when (kind) {
            JobWhen.Hours -> ScheduleWords.of(buildJsonObject { put("kind", "interval"); put("minutes", hours.toInt() * 60) }, null, null)
            JobWhen.Once -> ScheduleWords.of(buildJsonObject { put("kind", "once"); put("run_at", s) }, null, null, zone)
            else -> ScheduleWords.cron(s, timezone).takeIf { !it.startsWith("Custom: ") }
        }
    }

    /** One run, then over. For Hermes' own text: "in 2h" or a date, however it is spelled ("2030-07-01", "20300701T090000"). */
    val oneOff: Boolean get() = kind == JobWhen.Once || kind == JobWhen.Custom && custom.trim().lowercase(Locale.ROOT).let { it.startsWith("in ") || DATE.containsMatchIn(it) }

    /** Both run at the same times: another choice's leftovers don't count. */
    fun sameWhen(o: JobText): Boolean = kind == o.kind && when (kind) {
        JobWhen.Daily, JobWhen.Weekdays -> clock == o.clock
        JobWhen.Hours -> hours.toIntOrNull() == o.hours.toIntOrNull()
        JobWhen.Once -> day == o.day && clock == o.clock
        JobWhen.Custom -> custom.trim() == o.custom.trim()
    }

    /** What still has to be put right before it can be saved. [first] and [job]: what an edit began with. */
    fun missing(first: JobText? = null, job: Job? = null, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
        val def = job?.def
        val whenChanged = first == null || !sameWhen(first)
        return when {
            name.isBlank() -> "Give it a name."
            name != first?.name && name.trim().length > NAME_CHARS -> "The name can be at most $NAME_CHARS characters."
            prompt.isBlank() && skills.isEmpty() && def?.script == null && def?.watches == null -> "Say what it should do."
            prompt != first?.prompt && prompt.trim().length > PROMPT_CHARS -> "What it should do can be at most 5,000 characters."
            whenChanged && schedule(zone) == null -> when (kind) {
                JobWhen.Hours -> "Say every how many hours: 1 to 999."
                JobWhen.Custom -> "Write when it should run."
                else -> "Write the time in 24 hours, such as 09:00 or 17:30."
            }
            whenChanged && kind == JobWhen.Once && moment(zone)?.isAfter(now) != true -> "That time has passed. Choose a later one."
            !oneOff && times.isNotEmpty() && times != first?.times && (times.toIntOrNull() ?: 0) < 1 -> "How many times is a whole number, 1 or more."
            !oneOff && times.isNotEmpty() && times != first?.times && times.toInt() <= (job?.completed ?: 0) -> "It has already run ${ran(job!!.completed)}. Write a higher number, or leave it empty."
            first != null && job != null && changes(job, first, zone).isEmpty() -> "Nothing is changed yet."
            else -> null
        }
    }

    fun create(zone: ZoneId = ZoneId.systemDefault()): JsonObject = buildJsonObject {
        put("name", name.trim()); put("prompt", prompt.trim()); put("schedule", schedule(zone)!!)
        if (skills.isNotEmpty()) put("skills", JsonArray(skills.map(::JsonPrimitive)))
        if (!oneOff) times.toIntOrNull()?.let { put("repeat", it) }
    }

    /**
     * Only what was changed here, so nothing the app doesn't show, or somebody else set, is written over. [job]: as it is now, not
     * as the form opened with it: it may have run since, and Hermes holds those runs against it.
     */
    fun changes(job: Job, first: JobText, zone: ZoneId = ZoneId.systemDefault()): JsonObject = buildJsonObject {
        if (name.trim() != first.name.trim()) put("name", name.trim())
        if (prompt.trim() != first.prompt.trim()) put("prompt", prompt.trim())
        if (skills != first.skills) put("skills", JsonArray(skills.map(::JsonPrimitive)))
        val moved = !sameWhen(first)
        if (moved) schedule(zone)?.let { put("schedule", it) }
        // Hermes gives a job turned into a one-off one run in all and keeps the count of those it had: it would then count as
        // used up and never run (`_rederive_repeat_for_schedule_change`, `claim_dispatch`). So one more than it had.
        if (oneOff) { if (moved && !job.once) put("repeat", job.completed + 1) }
        else if (times != first.times) put("repeat", times.toIntOrNull()?.let(::JsonPrimitive) ?: JsonNull)
        // And back again: Hermes itself only lets go of a count of 1, and the job would be over after its next run.
        else if (moved && job.once && job.def.times != null && job.def.times != 1) put("repeat", JsonNull)
    }

    /** The same name and the same words: most likely the same job. */
    fun twinOf(d: JobDef): Boolean = d.name.trim().equals(name.trim(), ignoreCase = true) && d.prompt.trim() == prompt.trim()

    companion object {
        const val NAME_CHARS = 200
        const val PROMPT_CHARS = 5000
        private val CLOCK = Regex("(\\d{1,2})(?:[:.]?(\\d{2}))?")
        private val DATE = Regex("^\\d{4}(-\\d{2}-\\d{2}|\\S*[tT]\\d)")
        private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx", Locale.ROOT)
        private val PLAIN = Regex("(\\d{1,2}) (\\d{1,2}) \\* \\* (\\*|1-5)")

        fun ran(n: Int) = if (n == 1) "once" else "$n times"

        /** A job as the form shows it. A schedule that isn't exactly one of the choices opens as Hermes wrote it. */
        fun of(job: Job, zone: ZoneId = ZoneId.systemDefault()): JobText {
            val d = job.def; val s = d.schedule; val kind = s?.str("kind")
            // A one-off's count is what "once" means, or what the app sent to make it run, not a number the owner chose.
            val t = JobText(d.name, d.prompt, skills = d.skills, times = d.times?.takeIf { kind != "once" }?.toString().orEmpty())
            if (kind == "cron") PLAIN.matchEntire(s.str("expr").orEmpty().trim())?.destructured?.let { (m, h, days) ->
                if (m.toInt() < 60 && h.toInt() < 24) return t.copy(kind = if (days == "*") JobWhen.Daily else JobWhen.Weekdays, time = "%02d:%02d".format(Locale.ROOT, h.toInt(), m.toInt()))
            }
            val minutes = s?.dbl("minutes")?.takeIf { kind == "interval" && it > 0 && it % 1 == 0.0 }?.toLong()
            if (minutes != null && minutes % 60 == 0L && minutes / 60 <= 999) return t.copy(kind = JobWhen.Hours, hours = "${minutes / 60}")
            if (kind == "once") Job.instant(s.str("run_at"))?.atZone(zone)?.let { return t.copy(kind = JobWhen.Once, day = it.toLocalDate(), time = "%02d:%02d".format(Locale.ROOT, it.hour, it.minute)) }
            return t.copy(kind = JobWhen.Custom, custom = when {
                kind == "cron" -> s.str("expr")
                minutes != null -> "every ${minutes}m"
                kind == "once" -> s.str("run_at")
                else -> null
            } ?: s?.str("display").orEmpty())
        }
    }
}

/** One form, new or for [base]: kept by the app, not the screen, so turning the phone, a task's notice or a failed save loses nothing typed. Main thread. */
class JobForm(agentId: String?, val base: Job? = null) {
    val first: JobText = base?.let { JobText.of(it) } ?: JobText()
    var agentId by mutableStateOf(agentId)
    var text by mutableStateOf(first)
    /** On its way: nothing more is taken, it would be lost when the form closes. */
    var saving by mutableStateOf(false)
        internal set
    /** Why it wasn't saved. */
    var problem by mutableStateOf<String?>(null)
        internal set
    /** The job as it is now, once somebody else has changed it: this form no longer saves. */
    var newer by mutableStateOf<Job?>(null)
        internal set
    /** The agent already has this very job, and it isn't over: the screen asks before a second one is made. */
    var twins by mutableStateOf<List<Job>>(emptyList())
    /** Sent then, without a clear answer: it may have been made. From then on this form belongs to that agent. */
    var lostAt by mutableStateOf<Instant?>(null)
        internal set
    /** The name of the agent it went to, and what was in it. */
    var lostOn = ""
        internal set
    internal var lostText: JobText? = null
    /** An edit that was sent without a clear answer: it may have been saved, whatever is written here since. */
    internal var sentText: JobText? = null
    /** In front of the owner: otherwise how a save ended is said wherever they are. */
    var shown = false
    val dirty: Boolean get() = text != first
    /** Something was put right since. */
    internal fun clearProblem() { problem = null }
}

/** The form that is open, and per agent the text of a new job that may or may not have been made there. */
class JobForms {
    var open by mutableStateOf<JobForm?>(null)
    private val lost = LinkedHashMap<String, JobForm>()

    /** [agentId] null: any of [agents], those there are now. A form that may have been made comes back only for its own agent. */
    fun new(agentId: String?, agents: Collection<String>) {
        lost.keys.retainAll(agents.toSet())
        open = (agentId ?: lost.keys.lastOrNull())?.let(lost::remove) ?: JobForm(agentId)
    }
    fun edit(agentId: String, job: Job) { open = JobForm(agentId, job) }
    internal fun done(f: JobForm) { if (open === f) open = null }
    internal fun lost(f: JobForm) { done(f); f.agentId?.let { lost.remove(it); lost[it] = f } }
}

package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.api.SessionDto
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** #222: a `delegate_task` step that sent helpers off, as the chat's saved rows have it. */
data class SentOff(
    /** Hermes's name for it (`delegation_id`). */
    val id: String,
    /** The names its reports come under: that one, or one for each group of helpers (`units`; Hermes has them off by default). */
    val units: List<String> = listOf(id),
    /** What each helper was asked, whole. */
    val goals: List<String> = emptyList(),
    /** When the step was called and when it was answered, in seconds: its helpers began in between. */
    val calledAt: Double? = null, val sentAt: Double? = null,
    /** Its helpers' chats, as far as the phone knows them already. And how many there are. */
    val helpers: List<String> = emptyList(), val count: Int = goals.size.coerceAtLeast(1),
) {
    fun over(ended: Set<String>) = id in ended || ended.containsAll(units)
}

/** #222: one of a step's helpers, found in the agent's list: [nth] of [step]. */
data class FoundHelper(val session: SessionDto, val step: String, val nth: Int, val task: String)

/** #222: what Hermes writes about helpers, in the chat that sent them and in their own (proved on v1.0.0 and v1.0.8: proof-helpers). */
object HelperRows {
    const val KIND = "async_delegation_complete"
    private const val EARLY = "[ASYNC DELEGATION TASK FAILED"
    private val TITLE = Regex("""^\[ASYNC DELEGATION [A-Z ]*COMPLETE — (deleg_[0-9a-f]+(?:-\d+)?)]""")
    private val ID = Regex("""deleg_[0-9a-f]+(?:-\d+)?""")

    /** One helper of several failed while the others go on: its own words come again with the full report. The step isn't over (its row has the same kind and name). */
    fun early(m: MessageDto) = m.display_kind == KIND && m.text.startsWith(EARLY)

    /** The steps a row of the chat ends. By its title; a row written in another way ends those it names. */
    fun ended(m: MessageDto): Set<String> = if (m.role == "user" && m.display_kind == null) JOINED.findAll(m.text).mapNotNullTo(HashSet()) { TITLE.find(m.text.substring(it.range.last + 1).trimStart())?.groupValues?.get(1) } // not told apart from the owner's words ([apart])
        else if (m.display_kind != KIND || early(m)) emptySet() else m.text.let { t -> TITLE.find(t)?.let { setOf(it.groupValues[1]) } ?: ID.findAll(t).mapTo(HashSet()) { it.value } }
    fun ended(rows: List<MessageDto>): Set<String> = rows.flatMap(::apart).flatMapTo(HashSet()) { ended(it) }

    /**
     * A chat that Hermes shortens has a report and the owner's next words in one row, as if the owner had written it all (seen on v1.0.0
     * and v1.0.8): two rows again. The last part keeps the row's id. Where a report's end can't be told it stays as Hermes has it, one with what
     * follows: the owner's words are never hidden in a helper's card.
     */
    fun apart(m: MessageDto): List<MessageDto> {
        val all = if (m.role != "user" || m.display_kind != null) null else (m.content as? JsonPrimitive)?.contentOrNull
        if (all == null || !JOINED.containsMatchIn(all)) return listOf(m)
        val parts = ArrayList<Pair<String, String?>>(); var left: String = all
        while (true) {
            val at = JOINED.find(left) ?: break
            parts += left.substring(0, at.range.first) to null
            val report = left.substring(left.indexOf('[', at.range.first)); val next = JOINED.find(report, 1)?.range?.first ?: report.length
            val body = report.substring(0, next); val task = Transcript.taskLine.findAll(body).lastOrNull()?.range?.last ?: 0
            val last = (if (body.startsWith(EARLY)) EARLY_LAST else LAST_LINE).find(body, task)
            val end = last?.let { body.indexOf("\n\n", it.range.last) }?.takeIf { it >= 0 } ?: body.length
            parts += report.substring(0, end) to KIND.takeIf { last != null }; left = report.substring(end)
        }
        val shown = ArrayList<Pair<String, String?>>()
        for ((text, kind) in parts + (left to null)) { // words that weren't told apart stay one, as they were
            if (text.isBlank()) continue
            if (kind == null && shown.isNotEmpty() && shown.last().second == null) shown += shown.removeAt(shown.lastIndex).first + "\n\n" + text.trim() to null else shown += text.trim() to kind
        }
        return shown.mapIndexed { i, (text, kind) -> m.copy(id = if (i == shown.lastIndex) m.id else JsonPrimitive("${m.key}-part$i"), content = JsonPrimitive(text), display_kind = kind) }
    }
    /** The words of [m] begin with a report: the time of the row is the report's. */
    fun reportFirst(m: MessageDto) = JOINED.matchesAt(m.text, 0)
    private val JOINED = Regex("""(?:^|\n\n)(?=\[ASYNC DELEGATION [A-Z ]*(?:COMPLETE|FAILED) — deleg_)""")
    private val LAST_LINE = Regex("""(?m)^(?:Full live transcript|Live transcript: |The batch did not complete successfully: )""")
    /** An early failure has nothing with an empty line in it after this one, and not always the line about its log. */
    private val EARLY_LAST = Regex("""(?m)^(?:Status: .*   Duration: |Live transcript: )""")

    /** A helper that ended by itself; whether its work went well is only in its words. Else it gave up or was stopped. [last]: its last message. */
    fun finished(last: MessageDto) = last.finish_reason == "stop" && !last.failedTurn && !last.hidden

    /** Hermes was cut off while they worked, and found that out when it started again: no report, only its own log. */
    fun lost(text: String) = TITLE.containsMatchIn(text) && "outcome unknown" in text && ("\n--- ERROR ---\n" in text || "(status=unknown)" in text) && "\nPartial output:\n" !in text && !Transcript.hasTask(text)

    /**
     * What the helpers said in the report [text], each under Hermes's own line over it ([Transcript.taskLine]): without the batch, the
     * words for the model and where its logs are (agent/completion_notices/rendering.py). Written in another way it stays whole, but for
     * the line that names the batch: a report is never lost.
     */
    fun words(text: String): String {
        val tasks = Transcript.taskLine.findAll(text).toList()
        if (tasks.isNotEmpty()) return tasks.mapIndexed { i, t -> t.value + "\n" + said(text.substring(t.range.last + 1, tasks.getOrNull(i + 1)?.range?.first ?: text.length)) }.joinToString("\n\n")
        if (TITLE.containsMatchIn(text)) {
            text.substringAfter("\n--- ERROR ---\n", "").ifBlank { null }?.let { return "Didn't finish\n\n" + it.removePrefix("The batch did not complete successfully: ").trim() }
            text.substringAfter("\n--- RESULT ---\n", "").ifBlank { null }?.let { r ->
                val broken = BROKEN.find(r) ?: return said(r)
                return "Didn't finish\n\n" + said(broken.groupValues[1] + r.substring(broken.range.last + 1).replace(RECOVERED, ""))
            }
        }
        // A line of the helper's own may name a file in ~/.hermes: only here, where its words can't be told apart, do those go.
        return text.lines().filterNot { it.startsWith("[ASYNC DELEGATION") || it.contains("/.hermes/") || it.trimStart().startsWith("Full live transcript") }.joinToString("\n")
    }

    /** One helper's words: what went wrong without Hermes's brackets, and none of the lines it adds for the model. */
    private fun said(block: String): String {
        val b = block.trim().replace(NOTHING) { it.groupValues[1] }.replace(WRONG) { it.groupValues[1] }
        val out = ArrayList<String>(); var tail = false; val lines = b.lines()
        val log = lines.indexOfLast { it.startsWith("Full live transcript") } // the checks come after it: such a line above it is the helper's own
        for ((i, l) in lines.withIndex()) {
            if (OUTPUT_FOLLOWS.containsMatchIn(l)) tail = true // a program's output, up to the next such line
            else if (FOR_THE_MODEL.containsMatchIn(l) || i > log && CHECKS.containsMatchIn(l)) tail = false
            else if (!tail) out += l
        }
        return out.joinToString("\n").trim()
    }
    private val NOTHING = Regex("""^\(no summary — status=[^:)\n]*(?:: ([\s\S]*?))?\)(?=\n|$)""")
    private val WRONG = Regex("""^\([a-z_]+: ([\s\S]*?)\)(?=\nPartial output:\n)""")
    private val BROKEN = Regex("""^(?:The subagent was interrupted before completing(?:: |\.)|The subagent did not complete successfully \(status=[^)\n]*\)\.)([^\n]*)""")
    private val RECOVERED = Regex("""(?m)^(?:Last persisted unit status: .*|Task index \d+ transcript \(may be incomplete\): .*|--- last lines of task \d+ transcript ---\n[\s\S]*?\n--- end ---|Owner working tree at recovery: .*)$\n?""")
    private val OUTPUT_FOLLOWS = Regex("""^(?:Child's process .* but the child never read its result; output tail:|Last transcript tail:)$""")
    private val FOR_THE_MODEL = Regex("""^(?:\s*Full live transcript|\[TRUNCATED — subagent hit its iteration cap|Handed off to you: .* its completion notice will arrive here\.|Child left \d+ background process\(es\) running that were TERMINATED with it|This failure \([a-z_]+\) repeats for the same task on the same model|This model's provider refused the task \(content_policy_blocked\)|Not resumed automatically any more; continue it by hand|Automatic resume of subagent |Subagent \S+ is .*Do not re-dispatch it: )""")
    /** Since Hermes 1.1: the checks it saw the helper run, and the files it changed (agent/subagents/receipts.py). */
    private val CHECKS = Regex("""^(?:Checks it ran — Recorded by Hermes|  \[(?:passed|FAILED|UNVERIFIED \([^)]*\)), (?:current|STALE \([^)]*\))] exit \S+: `|Files it changed \(\d+\)(?: under .+)?: )""")

    /** What a step answered, if it only sent helpers off. */
    fun sent(text: String): SentOff? {
        val o = runCatching { HermesJson.parseToJsonElement(text.trim()).jsonObject }.getOrNull()?.takeIf { it.str("status") == "dispatched" } ?: return null
        val id = o.str("delegation_id") ?: return null
        val units = (o["units"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("delegation_id") }
        return SentOff(id, units.ifEmpty { listOf(id) }, (o["goals"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() })
    }

    /** Every such step in [rows], oldest first. */
    fun sent(rows: List<MessageDto>): List<SentOff> {
        val called = HashMap<String, Double?>()
        return rows.mapNotNull { m ->
            if (m.role == "assistant") ((m.tool_calls as? JsonArray).orEmpty()).forEach { c -> (c as? JsonObject)?.str("id")?.let { called[it] = m.timestamp } }
            if (m.role != "tool" || m.tool_name.let { it != null && it != "delegate_task" && it != WRAPPER }) null
            else sent(m.text)?.copy(calledAt = called[m.tool_call_id], sentAt = m.timestamp)
        }
    }

    /**
     * Whose helper is whose. The list names only the chat: one that began while a step was under way is that step's, and in the
     * order they began they have the order of its tasks. Several can begin at the same moment, so the start of its task, where it
     * says it, counts for more. [SLACK]: the agent's clock can be told a second differently from one answer to the next.
     * [known]: the steps of helpers found before.
     */
    fun match(kids: List<SessionDto>, chat: String, steps: List<SentOff>, known: Map<String, String> = emptyMap()): List<FoundHelper> {
        val left = kids.filter { (it.parent_session_id == chat || it.id in known) && it.id != chat }.sortedBy { it.started_at ?: 0.0 }.toMutableList()
        fun apart(s: SessionDto, d: SentOff): Double {
            val at = s.started_at ?: return Double.MAX_VALUE
            val from = d.calledAt ?: d.sentAt?.minus(30) ?: return Double.MAX_VALUE; val to = d.sentAt ?: (from + 30)
            return if (at < from) from - at else if (at > to) at - to else 0.0
        }
        fun says(s: SessionDto, goal: String) = s.rawPreview?.let(::start)?.takeIf { it.isNotEmpty() }?.let { start(goal).startsWith(it) } == true
        val of = left.associateWith { s -> steps.filter { known[s.id] == it.id || apart(s, it) <= SLACK }
            .minWithOrNull(compareBy<SentOff> { d -> if (d.goals.any { says(s, it) }) 0 else 1 }.thenBy { if (known[s.id] == it.id) 0 else 1 }.thenBy { apart(s, it) }) }
        return steps.flatMap { d ->
            val mine = left.filter { of[it] === d }.toMutableList()
            val byGoal = arrayOfNulls<SessionDto>(maxOf(d.goals.size, mine.size))
            d.goals.forEachIndexed { i, g -> mine.firstOrNull { says(it, g) }?.let { byGoal[i] = it; mine -= it } }
            for (i in byGoal.indices) if (byGoal[i] == null) byGoal[i] = mine.removeFirstOrNull()
            byGoal.mapIndexedNotNull { i, s -> s?.let { FoundHelper(it, d.id, i, d.goals.getOrNull(i)?.trim()?.ifEmpty { null } ?: task(it)) } }
        }
    }
    private const val SLACK = 2.0
    /** As Hermes makes a preview: one line, its first 60 characters. */
    private fun start(s: String) = s.removeSuffix("...").replace(Regex("\\s+"), " ").trim().take(55)

    /** What a helper was asked, from its own first message: without what the agent told it beforehand. */
    fun asked(first: String): String = first.substringAfterLast("\n\nTASK:\n").trim()

    /** The same, from the list, which has only the first words: when those are what it was told beforehand, or it was asked for alone, its title says the task. */
    fun task(s: SessionDto): String {
        val title = s.title.orEmpty().removePrefix("Subagent: ").trim(); val first = asked(s.rawPreview.orEmpty())
        return if (first.isEmpty() || first.startsWith("CONTEXT:") && title.isNotEmpty()) title else first
    }

    /**
     * Whether a finished step of a task at work sent helpers off. Its answer isn't in the live feed, but sending takes a moment; when Hermes
     * can't (as many at work as it allows) the helper works inside the step, and nothing goes on after it.
     */
    fun sendsOff(t: LogItem.Tool): Boolean = t.status == StepStatus.Ok && !t.noResult && (t.tool == "delegate_task" || t.tool == WRAPPER && "delegate_task" in t.label) &&
        if (t.output.isBlank()) (t.durationS ?: 0.0) < INSIDE_S else "\"dispatched\"" in t.output
    private const val INSIDE_S = 5.0

    // ---- a helper's own chat ----

    /** Hermes's tool that calls other tools. */
    private const val WRAPPER = "tool_call"

    /** Its steps and words, oldest first, without what it was asked. [working]: a step without a result is still at it; else nobody knows how that went. */
    fun steps(rows: List<MessageDto>, working: Boolean): List<LogItem> {
        val own = eachNamed((if (rows.firstOrNull()?.let { it.role == "user" && it.display_kind == null } == true) rows.drop(1) else rows).map(::unwrapped))
        val began = HashMap<String, Double>(); val took = HashMap<String, Double>()
        for (m in own) {
            // Steps that ran at once all end with the last of them: none has a time of its own (READ-9).
            if (m.role == "assistant") (m.tool_calls as? JsonArray)?.singleOrNull()?.let { (it as? JsonObject)?.str("id") }?.let { id -> m.timestamp?.let { began[id] = it } }
            if (m.role == "tool") began[m.tool_call_id]?.let { b -> m.timestamp?.let { took[m.tool_call_id!!] = (it - b).coerceAtLeast(0.0) } }
        }
        val out = Transcript.turns(own).flatMap { t ->
            listOfNotNull(t.userText?.takeIf { it.isNotBlank() }?.let { LogItem.You("u-${t.key}", it) }) + t.log +
                listOfNotNull(t.answer.takeIf { it.isNotBlank() }?.let { LogItem.Note("a-${t.key}", it) }, t.notice.takeIf { it.isNotBlank() }?.let { LogItem.Note("f-${t.key}", it) })
        }
        val last = out.lastOrNull { it is LogItem.Tool }
        return out.map { i ->
            if (i !is LogItem.Tool) i else if (!i.noResult) i.copy(durationS = took[i.id])
            else if (working && i === last) i.copy(status = StepStatus.Running) else i.copy(unsure = true)
        }
    }

    /** Some models count their calls from 0 again: each gets the name of its row too, and so does its result. Rows read later, before or after it, change no name. */
    private fun eachNamed(rows: List<MessageDto>): List<MessageDto> {
        val now = HashMap<String, String>()
        return rows.map { m ->
            val calls = (m.tool_calls as? JsonArray)?.takeIf { m.role == "assistant" }
            if (calls != null) m.copy(tool_calls = JsonArray(calls.mapIndexed { i, c ->
                val id = (c as? JsonObject)?.str("id")
                if (c !is JsonObject || id == null) c else JsonObject(c + ("id" to JsonPrimitive("$id@${m.key}-$i".also { now[id] = it })))
            }))
            else m.tool_call_id?.takeIf { m.role == "tool" }?.let { now[it] }?.let { m.copy(tool_call_id = it) } ?: m
        }
    }

    /** The step itself in the place of Hermes's wrapper round it. */
    private fun unwrapped(m: MessageDto): MessageDto {
        val calls = (m.tool_calls as? JsonArray)?.takeIf { l -> l.any { (it as? JsonObject)?.function()?.str("name") == WRAPPER } } ?: return m
        return m.copy(tool_calls = JsonArray(calls.map { c -> (c as? JsonObject)?.let(::inner) ?: c }))
    }
    private fun inner(c: JsonObject): JsonElement? {
        val f = c.function()?.takeIf { it.str("name") == WRAPPER } ?: return null
        val o = f.str("arguments")?.let { runCatching { HermesJson.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return null
        val list = o["calls"].let { if (it is JsonPrimitive) runCatching { HermesJson.parseToJsonElement(it.content) }.getOrNull() else it }
        val first = (list as? JsonArray)?.firstOrNull() as? JsonObject ?: list as? JsonObject ?: o
        val name = first.str("name") ?: return null
        return JsonObject(c + ("function" to buildJsonObject { put("name", name); put("arguments", first["arguments"].let { a -> if (a is JsonPrimitive) a.contentOrNull.orEmpty() else a?.toString().orEmpty() }) }))
    }

    private fun JsonObject.function() = get("function") as? JsonObject
    private fun JsonObject.str(k: String) = (get(k) as? JsonPrimitive)?.contentOrNull
}

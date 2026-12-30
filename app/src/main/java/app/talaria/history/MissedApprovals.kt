package app.talaria.history

import app.talaria.run.AnswerCheck
import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** An approval nobody answered in time: which step ([id], the call's own), and what it was going to do. */
data class Missed(val id: String, val command: String)

/**
 * CMP-1: which steps weren't run because an approval ran out. Told from Hermes's own words on the step itself, in the saved history:
 * the stream says the same of a timeout as of a Deny, and no clock of the phone's is asked. The words are only read at the start of the
 * result's own `error`, for the tools that ask; what a command printed is in another field, so the same words there mean nothing.
 * Proven on Hermes v1.0.0, and the same in 0.23.5's source; [BROWSER] from the source of v1.0.8,
 * which puts all a browser tool returns inside a block ([WRAP]) that says it is data; only that very block is taken off, and only for that tool.
 */
object MissedApprovals {
    /** What the log says of one, live and opened again, on the step and under it. */
    const val WORDS = "Timed out, not run"
    private const val ACTION = "BLOCKED: Action timed out without user response."
    private const val COMMAND = "BLOCKED: Command timed out without user response."
    private const val SCRIPT = "BLOCKED: execute_code script timed out without user response."
    private const val BROWSER = "BLOCKED: browser_exec script timed out without user response."
    private const val WRAP = "<untrusted_tool_result source=\"browser_exec\">\n"
    private const val WRAP_END = "\n</untrusted_tool_result>"
    private const val GUARDED = "BLOCKED: write to protected agent-instruction file(s) ("
    private const val GUARDED_END = ") approval prompt timed out without a user response."

    /** [tool]: the step's. A shortened row (the phone's copy) doesn't read as a result any more, and says nothing. */
    fun says(m: MessageDto, tool: String?): Boolean {
        if (m.role != "tool" || m.talaria_cut != null) return false
        val raw = m.text.trim()
        val text = if (tool == "browser_exec" && raw.startsWith(WRAP) && raw.endsWith(WRAP_END)) raw.substringAfter("\n\n", "").removeSuffix(WRAP_END).trim() else raw
        if (!text.startsWith("{") || "BLOCKED: " !in text) return false
        val o = runCatching { HermesJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
        val error = (o["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        // Something that ran has printed something, or says how it went: then the words are its own.
        fun printed(key: String) = o[key].let { it != null && it !is JsonNull && (it as? JsonPrimitive)?.contentOrNull != "" }
        if (printed("output") || printed("content")) return false
        return when (tool) {
            "terminal" -> error.startsWith(COMMAND) || error.startsWith(ACTION)
            "execute_code" -> "output" !in o && (error.startsWith(SCRIPT) || error.startsWith(ACTION))
            "browser_exec" -> "output" !in o && error.startsWith(BROWSER)
            "write_file", "patch" -> error.startsWith(ACTION) || (error.startsWith(GUARDED) && GUARDED_END in error)
            else -> false
        }
    }

    /** Whether any step here was held back at all: cheap, before anything is worked out. */
    fun any(rows: List<MessageDto>) = rows.any { it.role == "tool" && "BLOCKED: " in it.text }

    /**
     * The missed requests in [rows] (one task's), oldest first. One whose very command came up again later in it, and got another
     * result, isn't missing any more.
     */
    fun of(rows: List<MessageDto>): List<Missed> {
        if (!any(rows)) return emptyList()
        val calls = HashMap<String, Pair<String, String>>()
        val out = LinkedHashMap<String, Missed>()
        for (m in rows) {
            for (c in (m.tool_calls as? JsonArray).orEmpty()) {
                val o = c as? JsonObject ?: continue; val fn = o["function"] as? JsonObject
                val name = ((fn?.get("name") ?: o["name"]) as? JsonPrimitive)?.contentOrNull ?: continue
                (o["id"] as? JsonPrimitive)?.contentOrNull?.let { calls[it] = name to asked(name, (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull) }
            }
            if (m.role != "tool") continue
            val call = calls[m.tool_call_id]
            val tool = m.tool_name ?: call?.first
            val command = call?.second.orEmpty()
            if (says(m, tool)) { if (command.isNotEmpty()) out.values.removeAll { it.command == command }; out[m.tool_call_id ?: m.key] = Missed(m.tool_call_id ?: m.key, command) }
            else if (command.isNotEmpty() && out.isNotEmpty()) out.values.removeAll { it.command == command }
        }
        return out.values.toList()
    }

    /**
     * The missed requests of the chat's last task: what came after the owner's last question. Words added while it worked are no new
     * question (Hermes marks them); whether the task before that one answered says nothing.
     */
    fun ofLast(rows: List<MessageDto>): List<Missed> =
        if (!any(rows)) emptyList() else of(rows.drop(rows.indexOfLast(::starts) + 1))

    /** A row that starts a task: the owner's, or another client's. */
    private fun starts(m: MessageDto) = m.role == "user" && !m.hidden && m.display_kind != "steer" && !m.text.startsWith("[System: The previous response was cut off")

    /**
     * The rows of the task that asked [question], up to the next one's; none if they can't be told for sure. The same words may be asked
     * more than once ("continue"), by another client too. None from before this task began count, and the one from when it was sent (up to
     * [byMs]) is its own; otherwise only its [reply] tells. A long task's question can be above what was read: then all of it is this
     * task's if nobody else's is in between and it ends with its reply.
     */
    internal fun taskRows(rows: List<MessageDto>, question: String, reply: String, startedAtMs: Long = 0, byMs: Long = Long.MAX_VALUE): List<MessageDto> {
        val shown = rows.filterNot { it.hidden }
        fun mine(m: MessageDto) = AnswerCheck.newEnough(m.timestamp, startedAtMs)
        fun replied(own: List<MessageDto>) = AnswerCheck.plain(reply).let { it.isNotEmpty() && it == AnswerCheck.plain(own.lastOrNull { m -> m.role == "assistant" }?.text.orEmpty()) }
        val asked = shown.indices.filter { i -> starts(shown[i]) && mine(shown[i]) && app.talaria.attach.Parts.read(JobWords.asked(shown[i].text)).text.trim() == question.trim() }
        if (asked.isEmpty()) return if (shown.none(::starts) && shown.isNotEmpty() && mine(shown.last()) && replied(shown)) shown else emptyList()
        fun own(i: Int) = shown.drop(i + 1).takeWhile { !starts(it) }
        // One from later may be another client's, with this one's own question above what was read.
        asked.singleOrNull { i -> shown[i].timestamp.let { it == null || it * 1000 <= byMs } }?.let { return own(it) }
        return asked.filter { replied(own(it)) }.minByOrNull { kotlin.math.abs((shown[it].timestamp ?: 0.0) * 1000 - startedAtMs) }?.let(::own).orEmpty()
    }

    /** What was to run, as the approval showed it. */
    private fun asked(tool: String, arguments: String?): String {
        val o = arguments?.let { runCatching { HermesJson.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return ""
        fun of(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (tool) {
            "terminal" -> of("command")
            "execute_code", "browser_exec" -> of("code")
            "write_file", "patch" -> of("path").let { if (it.isEmpty()) "" else "<write to $it>" }
            else -> "" // reads and searches name a path too: they ask for nothing, and answer nothing
        }
    }
}

/**
 * #145: a question of the agent's that ran out, by Hermes's own word on that step: `outcome` is `timed_out` there, and `submitted` for one
 * that was answered or skipped, `cancelled` for a stop, `undelivered` for one that never reached anybody. Recorded on v1.0.0 and v1.0.8.
 */
object MissedQuestions {
    /** What the log says of one, live and opened again. */
    const val WORDS = "Timed out, no answer"

    /** The step's result, if it is one of a question's. */
    private fun result(m: MessageDto, tool: String?): JsonObject? {
        if (tool != "clarify" || m.role != "tool" || m.talaria_cut != null) return null
        return runCatching { HermesJson.parseToJsonElement(m.text) as? JsonObject }.getOrNull()?.takeIf { it["responses"] is JsonArray }
    }
    private fun word(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.ranOut() = word(this, "outcome") == "timed_out" && asked { it == "unanswered" }.isNotEmpty()
    /** The questions in it by how each of them went. */
    private fun JsonObject.asked(how: (String?) -> Boolean) = (this["responses"] as JsonArray).filterIsInstance<JsonObject>().filter { how(word(it, "status")) }.map { word(it, "question").orEmpty() }

    fun says(m: MessageDto, tool: String?): Boolean = result(m, tool)?.ranOut() == true

    /**
     * How many ran out in [rows] (one task's). A step counts as one: Hermes asks its questions one by one, and stops at the first that
     * nobody answers. The same question asked again counts once, and not at all once it was answered or skipped.
     */
    fun count(rows: List<MessageDto>): Int {
        if (rows.none { it.role == "tool" && "timed_out" in it.text }) return 0
        val names = rows.flatMap { (it.tool_calls as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>().associate { word(it, "id") to ((it["function"] as? JsonObject)?.let { f -> word(f, "name") } ?: word(it, "name")) }
        val open = LinkedHashSet<String>()
        for (m in rows) {
            val o = result(m, m.tool_name ?: names[m.tool_call_id]) ?: continue
            open -= o.asked { it == "answered" || it == "skipped" }.toSet()
            if (o.ranOut()) open += o.asked { it == "unanswered" }.first()
        }
        return open.size
    }
}

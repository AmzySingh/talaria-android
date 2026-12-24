package app.talaria.history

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
 * Proven on Hermes v1.0.0, and the same in 0.23.5's source.
 */
object MissedApprovals {
    /** What the log says of one, live and opened again, on the step and under it. */
    const val WORDS = "Timed out, not run"
    private const val ACTION = "BLOCKED: Action timed out without user response."
    private const val COMMAND = "BLOCKED: Command timed out without user response."
    private const val SCRIPT = "BLOCKED: execute_code script timed out without user response."
    private const val GUARDED = "BLOCKED: write to protected agent-instruction file(s) ("
    private const val GUARDED_END = ") approval prompt timed out without a user response."

    /** [tool]: the step's. A shortened row (the phone's copy) doesn't read as a result any more, and says nothing. */
    fun says(m: MessageDto, tool: String?): Boolean {
        if (m.role != "tool" || m.talaria_cut != null) return false
        val text = m.text.trim()
        if (!text.startsWith("{") || "BLOCKED: " !in text) return false
        val o = runCatching { HermesJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
        val error = (o["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        // Something that ran has printed something, or says how it went: then the words are its own.
        fun printed(key: String) = o[key].let { it != null && it !is JsonNull && (it as? JsonPrimitive)?.contentOrNull != "" }
        if (printed("output") || printed("content")) return false
        return when (tool) {
            "terminal" -> error.startsWith(COMMAND) || error.startsWith(ACTION)
            "execute_code" -> "output" !in o && (error.startsWith(SCRIPT) || error.startsWith(ACTION))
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
        if (!any(rows)) emptyList() else of(rows.drop(rows.indexOfLast { it.role == "user" && !it.hidden && it.display_kind != "steer" && !it.text.startsWith("[System: The previous response was cut off") } + 1))

    /** The rows of the task that asked [question], if it is the last one here: what a finished task's own history says about it. */
    fun ofTask(rows: List<MessageDto>, question: String): List<Missed> {
        val shown = rows.filterNot { it.hidden }
        val from = shown.indexOfLast { it.role == "user" && app.talaria.attach.Parts.read(JobWords.asked(it.text)).text.trim() == question.trim() }
        // A long task's question can be above what was read. With nobody else's in between, all of it is this task's.
        if (from < 0 && shown.any { it.role == "user" }) return emptyList()
        return of(shown.drop(from + 1))
    }

    /** What was to run, as the approval showed it. */
    private fun asked(tool: String, arguments: String?): String {
        val o = arguments?.let { runCatching { HermesJson.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return ""
        fun of(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (tool) {
            "terminal" -> of("command")
            "execute_code" -> of("code")
            else -> of("path").let { if (it.isEmpty()) "" else "<write to $it>" }
        }
    }
}

package app.talaria.api

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * An approval or clarify prompt (gateway/session_pending_controls.py). Authority mode sends
 * `prompt_id` + `execution_generation`; the older run owner sends `request_id` and no generation.
 */
data class Prompt(
    val kind: Kind,
    val id: String,
    val generation: Int?,
    val command: String = "",
    val description: String = "",
    val question: String = "",
    val choices: List<String> = emptyList(),
    val multiSelect: Boolean = false,
    val timeoutS: Double? = null,
    val receivedAtMs: Long = 0,
    /** True when [receivedAtMs] comes from the server's event time, so a countdown is trustworthy. */
    val serverTimed: Boolean = false,
    /** #115: an approval's plain-English reading by a second AI, if Hermes sent one. */
    val explanation: Explanation? = null,
    /** #133: when this phone first saw the timed event, on its running clock. */
    val observedElapsedMs: Long? = null,
    /** The file change this approval asks for, if Hermes sent it. In no notice, and never stored: it is read again from the agent. */
    val change: ProposedChange? = null,
) {
    enum class Kind { Approval, Clarify }

    companion object {
        fun parse(o: JsonObject, kindHint: Kind? = null, now: Long = System.currentTimeMillis()): Prompt? {
            val kind = when (o.str("kind")) {
                "approval" -> Kind.Approval
                "clarify" -> Kind.Clarify
                else -> kindHint ?: return null
            }
            val id = o.str("prompt_id") ?: o.str("request_id") ?: o.str("approval_id") ?: return null
            return Prompt(
                kind = kind, id = id, generation = o.int("execution_generation"),
                command = o.str("command") ?: "", description = o.str("description") ?: "",
                question = o.str("question") ?: "",
                choices = o.strList("choices").ifEmpty { if (kind == Kind.Approval) listOf("once", "deny") else emptyList() },
                multiSelect = o.bool("multi_select") ?: false,
                timeoutS = o.dbl("timeout_s"),
                // The event envelope's `timestamp` (epoch s) is when the prompt was raised; a replay keeps it.
                receivedAtMs = o.dbl("timestamp")?.let { (it * 1000).toLong().coerceAtMost(now) } ?: now,
                serverTimed = o.dbl("timestamp") != null,
                explanation = if (kind == Kind.Approval) Explanation.parse(o["explanation"]) else null,
                change = if (kind == Kind.Approval) ProposedChange.parse(o["file_diff"], o.str("command") ?: "") else null,
            )
        }
    }
}

/**
 * #115: what an approval's command does, its risk and why it is needed, written by a second AI on the agent's side.
 * Outside text about a command the owner is deciding on: each part is one plain, bounded line (no invisible or
 * direction characters), never read as markdown or links. Absent, malformed or blank, there is none.
 */
data class Explanation(val summary: String = "", val risk: String = "", val why: String = "") {
    companion object {
        /** A sentence or two each: the command below it is what is decided on. */
        const val MAX = 300

        fun parse(e: JsonElement?): Explanation? = when (e) {
            is JsonObject -> Explanation(part(e["summary"]), part(e["risk"]), part(e["why"]))
            is JsonPrimitive -> Explanation(summary = part(e)) // the older plain-string form
            else -> null
        }?.takeUnless { it.summary.isEmpty() && it.risk.isEmpty() && it.why.isEmpty() }

        private fun part(e: JsonElement?): String =
            (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { app.talaria.links.WebAddress.plain(it, MAX) } ?: ""
    }
}

/** One Runs-API SSE event (api_server_runs.py `_run_event`): `{event, run_id, timestamp, seq, ...}`. */
sealed interface RunEvent {
    data class Delta(val text: String) : RunEvent
    data class Interim(val text: String, val alreadyStreamed: Boolean) : RunEvent
    data class Reasoning(val text: String) : RunEvent
    data class ToolStarted(val tool: String, val preview: String, val callId: String?) : RunEvent
    data class ToolCompleted(
        val tool: String, val callId: String?, val error: Boolean, val durationS: Double?, val preview: String,
    ) : RunEvent
    data class Subagent(val started: Boolean, val preview: String, val fields: JsonObject) : RunEvent
    data class PromptRequest(val prompt: Prompt) : RunEvent
    data class PromptSettled(val kind: Prompt.Kind, val promptId: String?, val generation: Int? = null, val denied: Boolean = false) : RunEvent
    data class Steered(val accepted: Boolean) : RunEvent
    data class Lifecycle(val name: String) : RunEvent
    data class Terminal(
        val status: String,
        val output: String?,
        val error: String?,
        val usage: Usage?,
        val runtime: Runtime?,
        val pendingSteer: String?,
        val exitReason: String?,
    ) : RunEvent
    data class ReplayTruncated(val oldestRetained: Int?, val requested: Int?) : RunEvent
    data class Ignored(val name: String) : RunEvent

    companion object {
        val TERMINAL = setOf("run.completed", "run.failed", "run.cancelled", "run.interrupted")

        /** Its number, what it says, and when the agent sent it (epoch ms, by the agent's clock). Never throws: anything unexpected becomes [Ignored]. */
        fun parse(data: String, now: Long = System.currentTimeMillis()): Triple<Int?, RunEvent, Long?> {
            val o = runCatching { HermesJson.parseToJsonElement(data).jsonObject }.getOrNull()
                ?: return Triple(null, Ignored("malformed"), null)
            val seq = o.int("seq")
            val at = o.dbl("timestamp")?.let { (it * 1000).toLong() }
            val name = o.str("event") ?: o.str("type") ?: return Triple(seq, Ignored("unnamed"), at)
            return Triple(seq, runCatching { fromObject(name, o, now) }.getOrElse { Ignored(name) }, at)
        }

        private fun fromObject(name: String, o: JsonObject, now: Long): RunEvent = when (name) {
            "message.delta" -> Delta(o.str("delta") ?: "")
            "message.interim" -> Interim(o.str("text") ?: "", o.bool("already_streamed") ?: false)
            "reasoning.available" -> Reasoning(o.str("text") ?: "")
            "tool.started" -> ToolStarted(o.str("tool") ?: o.str("name") ?: "tool", o.str("preview") ?: "", o.str("tool_call_id"))
            "tool.completed", "tool.failed" -> ToolCompleted(
                tool = o.str("tool") ?: o.str("name") ?: "tool", callId = o.str("tool_call_id"),
                error = name == "tool.failed" || (o.bool("error") ?: false),
                durationS = o.dbl("duration")?.takeIf { it > 0 }, preview = o.str("preview") ?: "",
            )
            "subagent.start", "subagent.complete" -> Subagent(
                name == "subagent.start", o.str("preview") ?: o.str("goal") ?: o.str("summary") ?: "", o,
            )
            "approval.request" -> Prompt.parse(o, Prompt.Kind.Approval, now)?.let { PromptRequest(it) } ?: Ignored(name)
            "clarify.request" -> Prompt.parse(o, Prompt.Kind.Clarify, now)?.let { PromptRequest(it) } ?: Ignored(name)
            "approval.settled", "approval.responded" -> PromptSettled(Prompt.Kind.Approval, o.str("prompt_id") ?: o.str("request_id"), o.int("execution_generation"), denied = o.str("choice") == "deny")
            "clarify.settled" -> PromptSettled(Prompt.Kind.Clarify, o.str("prompt_id") ?: o.str("request_id"), o.int("execution_generation"))
            "run.steered" -> Steered(o.bool("accepted") ?: true)
            "run.queued", "run.started", "run.stopping", "message.started" -> Lifecycle(name)
            in TERMINAL -> Terminal(
                status = name.removePrefix("run."),
                output = o.str("output"),
                error = o.str("error"),
                usage = (o["usage"] as? JsonObject)?.let { runCatching { HermesJson.decodeFromJsonElement<Usage>(it) }.getOrNull() },
                runtime = (o["runtime"] as? JsonObject)?.let { runCatching { HermesJson.decodeFromJsonElement<Runtime>(it) }.getOrNull() },
                pendingSteer = o["pending_steer"].steerText(),
                exitReason = o.str("turn_exit_reason"),
            )
            "replay.truncated" -> ReplayTruncated(o.int("oldest_retained_seq"), o.int("requested_seq"))
            else -> Ignored(name)
        }
    }
}


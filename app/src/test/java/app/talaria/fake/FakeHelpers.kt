package app.talaria.fake

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** `tool_preview_chars` (Hermes's tool_preview.py): only the results of these tools are cut, a command's output inside its envelope. Never `delegate_task`'s own. */
private val CUT = setOf("terminal", "execute_code", "read_file", "search_files", "process", "tool_call")
internal fun JsonObject.shortened(n: Int): JsonObject {
    val text = (get("content") as? JsonPrimitive)?.contentOrNull ?: return this
    if ((get("role") as? JsonPrimitive)?.contentOrNull != "tool" || (get("tool_name") as? JsonPrimitive)?.contentOrNull !in CUT || text.length <= n) return this
    val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject }.getOrNull()
    val out = (o?.get("output") as? JsonPrimitive)?.contentOrNull
    val cut = if (o != null && out != null) JsonObject(o + ("output" to JsonPrimitive(out.take(n)))).toString() else text.take(n)
    return JsonObject(this + mapOf("content" to JsonPrimitive(cut), "content_truncated" to JsonPrimitive(true), "content_chars" to JsonPrimitive(text.length)))
}

/**
 * #222: helpers as Hermes v1.0.0 and v1.0.8 have them (proof-helpers, 24 Dec 2026). A `delegate_task` step only sends them off; each is a chat of
 * its own that grows while it works; when the last has ended a row comes into the chat that sent them, with no task and no event. Times are
 * in seconds, by the agent's clock; [at]: how long ago.
 */
class FakeHelpers(private val fake: FakeHermes, val chat: FakeHermes.Session, val goals: List<String>, val id: String = "deleg_0a1b2c3d", at: Double = 0.0, private val say: String = "A helper is at work.", rows: Boolean = true) {
    private val now get() = (System.currentTimeMillis() + fake.clockAheadMs) / 1000.0
    private val began = now - at
    val all: List<FakeHermes.Session> = goals.mapIndexed { i, g ->
        fake.newSession("Subagent: $g", "20261224_1551${chat.id.takeLast(2)}_${id.takeLast(4)}$i").let { made ->
            // Its beginning can't be set on one that exists.
            FakeHermes.Session(made.id, made.title, startedAt = began + 0.1 + i * 0.03).also { fake.sessions[it.id] = it; it.source = "subagent"; it.parentId = chat.id; it.lastActive = it.startedAt }
        }.also { s -> row(s, fake.msg("user", g), at) }
    }
    val one get() = all.single()
    /** The step's rows, for a run that ends with them. */
    val sent: List<JsonObject> = listOf(
        stamped(fake.toolCallMsg("call-$id", "delegate_task", buildJsonObject { if (goals.size == 1) put("goal", goals[0]) else put("tasks", buildJsonArray { goals.forEach { g -> add(buildJsonObject { put("goal", g) }) } }) }.toString()), began),
        stamped(fake.toolResultMsg("call-$id", "delegate_task", buildJsonObject {
            put("status", "dispatched"); put("mode", "background"); put("count", goals.size); put("delegation_id", id); put("goals", buildJsonArray { goals.forEach { add(JsonPrimitive(it)) } })
            put("note", "Subagent is running in the background; do not poll."); put("subagent_ids", buildJsonArray { goals.indices.forEach { add(JsonPrimitive("sa-$it-08af66c5")) } })
            put("live_transcripts", buildJsonArray { goals.indices.forEach { add(JsonPrimitive("/root/.hermes/cache/delegation/live/$id/task-$it.log")) } })
        }.toString()), began + 0.2),
        stamped(fake.msg("assistant", say, buildJsonObject { put("finish_reason", "stop") }), began + 0.5))

    init {
        fake.activeDelegations.incrementAndGet()
        if (rows) with(fake) { sent.forEach { chat.addMessage(it) } }
    }

    private fun stamped(m: JsonObject, at: Double) = JsonObject(m + ("timestamp" to JsonPrimitive(at)))
    /** A row of a helper's own chat, written [ago] seconds ago. */
    fun row(s: FakeHermes.Session, m: JsonObject, ago: Double = 0.0) { with(fake) { s.addMessage(stamped(m, now - ago)) }; s.lastActive = now - ago }

    private var calls = 0
    /** A step begins; [ends] gives its result. */
    fun begins(s: FakeHermes.Session, command: String, words: String = "", ago: Double = 0.0): String =
        "hc${++calls}".also { c -> row(s, fake.toolCallMsg(c, "terminal", buildJsonObject { put("command", command) }.toString(), words), ago) }
    fun ends(s: FakeHermes.Session, call: String, output: String, exit: Int = 0, ago: Double = 0.0) =
        row(s, fake.toolResultMsg(call, "terminal", buildJsonObject { put("output", output); put("exit_code", exit); put("error", null as String?) }.toString()), ago)
    fun step(s: FakeHermes.Session, command: String, output: String = "ok", ago: Double = 0.0) = ends(s, begins(s, command, ago = ago), output, ago = ago)

    /** It ended by itself, with its last words; whether the work went well is only in them. */
    fun finishes(s: FakeHermes.Session, words: String, ago: Double = 0.0) { row(s, fake.msg("assistant", words, buildJsonObject { put("finish_reason", "stop") }), ago); s.endedAt = now - ago; s.endReason = "agent_close"; over() }
    /** Its model gave up. */
    fun breaks(s: FakeHermes.Session, ago: Double = 0.0) { row(s, fake.msg("assistant", "This turn did not complete. Some actions may already have run; verify their effects before resending.", buildJsonObject { put("display_kind", "failed_turn") }), ago); s.endedAt = now - ago; s.endReason = "agent_close"; over() }
    private fun over() { if (all.all { it.endedAt != null }) fake.activeDelegations.updateAndGet { (it - 1).coerceAtLeast(0) } }

    /** Hermes was killed: every record stays open for ever, and no helper is at work. */
    fun killed() { fake.activeDelegations.set(0) }

    private val head = "A background fan-out unit you dispatched earlier — ${goals.size} subagent(s) — has finished; its consolidated results are below. You may have moved on since dispatching — act on these or re-dispatch if things have changed.\n\nDispatched: 2026-12-24 15:56:08 (5s ago)\nRole: leaf   Model: m-one"
    private fun tell(text: String) = with(fake) { chat.addMessage(msg("user", text, buildJsonObject { put("display_kind", "async_delegation_complete") })) }
    /** The report comes into the chat, from each helper's last words. A chat that is busy for four minutes never gets it: then nobody calls this. */
    fun reports() = tell("[ASYNC DELEGATION BATCH COMPLETE — $id]\n$head   Total duration: 5.37s\n\n" + all.mapIndexed { i, s ->
        val last = s.messages.last(); val good = (last["finish_reason"] as? JsonPrimitive)?.contentOrNull == "stop"
        "--- ${if (good) "✓" else "✗"} TASK ${i + 1}/${goals.size}: ${goals[i]}  (status=${if (good) "completed" else "failed"}, api_calls=2, 5.19s) ---\n" +
            (if (good) (last["content"] as JsonPrimitive).content else "(no summary — status=failed: HTTP 400: Invalid request made up for the test.)") + "\nFull live transcript (complete tool/assistant trace): /root/.hermes/cache/delegation/live/$id/task-$i.log"
    }.joinToString("\n\n"))
    /** Told while the others still work. */
    fun early(i: Int) = tell("[ASYNC DELEGATION TASK FAILED — $id, task ${i + 1}/${goals.size}]\nOne subagent in a background fan-out you dispatched has failed while its siblings are still running. The batch's consolidated results will still arrive when the last sibling finishes; this is an early warning so you can re-dispatch or investigate now instead of then.\nTask: ${goals[i]}\nStatus: failed   Duration: 4.22s\nError: HTTP 400: Invalid request made up for the test.\nLive transcript: /root/.hermes/cache/delegation/live/$id/task-$i.log")
    /** Some seconds after Hermes started again. */
    fun unknown() = tell(lost(id, goals[0], head))

    companion object {
        fun lost(id: String, goal: String, head: String = "A background fan-out unit you dispatched earlier — 1 subagent(s) — has finished; its consolidated results are below.\n\nDispatched: 2026-12-24 15:59:49 (19s ago)\nRole: leaf   Model: m-one") =
            "[ASYNC DELEGATION BATCH COMPLETE — $id]\n$head   Total duration: ?s\nLast persisted unit status: running (before owner exit; not current liveness). Unrecorded outcomes remain unknown; inspect evidence before retrying side effects.\nTask index 0 transcript (may be incomplete): /root/.hermes/cache/delegation/live/$id/task-0.log\n--- last lines of task 0 transcript ---\n=== Hermes subagent live transcript ===\ndelegation: $id   task: 0\ngoal: $goal\n15:59:50 tool     | -> terminal(sleep 300 + 1 command)\n--- end ---\nOwner working tree at recovery: HEAD @ a6a70598 fix(webapp): keep remote chat pop-outs (0 uncommitted file(s)) in /root/src\n--- ERROR ---\nThe batch did not complete successfully: Delegation owner exited before recording a terminal result; outcome unknown. Its subagents can be continued on their own conversation and worktree: delegate_task(action='continue', subagent_id=..., message=...); check git state and the last tool before re-running side effects."
    }
}

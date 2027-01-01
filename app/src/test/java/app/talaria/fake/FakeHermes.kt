package app.talaria.fake

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A fake Hermes API server for tests. It reproduces the wire shapes in
 * `gateway/platforms/api_server.py`, `api_server_runs.py`, `api_server_authority_runs.py` and
 * `gateway/session_pending_controls.py`: SSE frames are `id: <seq>\ndata: {"event": ..., "seq": ...}`,
 * there is no `event:` line, `replay.truncated` carries no seq, the stream ends with `: stream closed`,
 * and errors use the OpenAI envelope `{"error": {"message", "type", "param", "code"}}`.
 *
 * It is a tiny raw-socket HTTP/1.1 server (not MockWebServer) because a live SSE stream has to stay
 * open and push events while the test drives the run; OkHttp 4's MockWebServer can only send a
 * complete body.
 */
class FakeHermes(val apiKey: String = "test-key-0123456789abcdef", val authority: Boolean = true, port: Int = 0) : AutoCloseable {
    companion object {
        private val open = CopyOnWriteArrayList<FakeHermes>()
        /** Every agent started since the last test ended. */
        fun closeAll() { open.forEach { it.close() } }

        /** What Hermes adds to every question outside its own terminal and desktop (`gateway.clarify.skip_hint`). */
        const val SKIP_HINT = "\nReply \"skip\" to skip this question."
        /** #115: an approval's explanation as Hermes's patch sends it. */
        fun explanation(summary: String = "Updates package lists and upgrades installed packages.", risk: String = "Modifies system packages and may briefly restart running services.",
                        why: String = "Matches your request to make sure everything is updated.") = buildJsonObject { put("summary", summary); put("risk", risk); put("why", why) }
        /** Over 1,500 characters the command has only both ends, under the size and the hash of all that will be written ([payload]). */
        private fun excerpt(body: String, label: String, payload: String): String {
            if (body.length <= 1500) return body
            val bytes = payload.toByteArray(); val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            return "$label: ${bytes.size} bytes, sha256 $hash\n${body.take(750)}\n⚠ partial preview: ${"%,d".format(java.util.Locale.US, body.length - 1500)} characters not shown, check the size and hash above\n${body.takeLast(750)}"
        }
        fun patchCommand(path: String, patch: String) = "patch $path\n" + excerpt(patch.trimEnd('\n'), "full patch", patch)
        /** Hermes draws a patch as one hunk, without its two marks. */
        fun patchDiff(path: String, patch: String): JsonObject {
            val lines = patch.trimEnd('\n').split('\n').filter { it != "*** Begin Patch" && it != "*** End Patch" }.map { if (it.isNotEmpty() && it[0] in "+- ") it else " $it" }
            return fileDiff(path, "@@ -1,${lines.size} +1,${lines.size} @@\n" + lines.joinToString("\n"))
        }

        /** A file change beside an approval, as Hermes v1.1.2 sends it. Over 40,000 characters its middle is left out, by its own rule (`_head_and_tail`). */
        fun fileDiff(path: String, diff: String) = buildJsonObject {
            val half = 20_000
            put("path", path)
            put("diff", if (diff.length <= 2 * half) diff else diff.take(half) + "\n ⋯\n" + diff[diff.lastIndexOf('\n', diff.length - half - 1) + 1] + "⋯" + diff.takeLast(half))
            put("partial", diff.length > 2 * half)
        }
        /** #192: the reason Hermes v1.0.0 gives for [command], as it was recorded from a real one: a kind's name, or a sentence. */
        fun flagged(command: String): String = when {
            command.startsWith("execute_code <<") -> "execute_code script execution. The script can spawn subprocesses or mutate files without passing through terminal command approval; approval is one-shot for this run."
            // From the source of v1.0.8.
            command.startsWith("browser_exec <<") -> "browser_exec script execution. The script runs as Python on this host (never inside the terminal sandbox) and can spawn subprocesses or mutate files without passing through terminal command approval; approval is one-shot for this run."
            command.startsWith("<write to ") -> command.removeSurrounding("<write to ", ">").let { f ->
                if (f.substringAfterLast('/') in listOf("AGENTS.md", "SOUL.md")) "Write to protected agent-instruction file(s): $f. These files steer future agent behavior; approval is always required (not bypassed by auto-approve)."
                else "Write to shell startup file(s): $f. Shell startup files run their commands in every new login shell, so writes require your approval."
            }
            Regex("""\brm\s+(-\S+\s+)*/""").containsMatchIn(command) -> "delete in root path"
            Regex("""\brm\s+-\w*r""").containsMatchIn(command) -> "recursive delete"
            Regex("""\bchmod\s+(-\S+\s+)*777""").containsMatchIn(command) -> "world/other-writable permissions"
            Regex("""\bcurl\b.*\|\s*(ba)?sh\b""").containsMatchIn(command) -> "pipe remote content to shell"
            else -> "stop/restart system service"
        }
    }
    @Volatile var version = "0.23.4"
    /** `GET /v1/skills` answers this (500 on current Hermes: NousResearch/hermes-agent#161321). */
    @Volatile var skillsStatus = 200
    @Volatile var skillsDelayMs = 0L
    /** The skills it has, by name and what they do. */
    @Volatile var skills = listOf("disk-report" to "Disk usage across hosts")
    /** Called on a server thread when a chat's model is set (its name): it may hold the answer; false fails it with 500. */
    @Volatile var onLock: (String?) -> Boolean = { true }

    private val socket = ServerSocket(port, 50, InetAddress.getLoopbackAddress())
    val baseUrl: String = "http://127.0.0.1:${socket.localPort}"
    @Volatile private var running = true
    private val openSockets = CopyOnWriteArrayList<Socket>()
    private val serving = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()

    data class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String) {
        fun json(): JsonObject = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        fun header(name: String) = headers[name.lowercase()]
    }

    val requests = CopyOnWriteArrayList<Req>()
    /** Requests the app has made that have no answer yet; a task's event stream isn't counted. */
    val answering = java.util.concurrent.atomic.AtomicInteger()
    fun requests(method: String, pathPrefix: String) = requests.filter { it.method == method && it.path.startsWith(pathPrefix) }

    // ---------------------------------------------------------------- state
    class Session(val id: String, var title: String? = null, var model: String? = null, var pinned: Boolean = false, var archived: Boolean = false, val startedAt: Double) {
        val messages = CopyOnWriteArrayList<JsonObject>()
        /** Rows a compaction summarised: in the display view (`include_compacted`), before [messages]. */
        val compacted = CopyOnWriteArrayList<JsonObject>()
        /** #223: added to a task that failed before the model had it: Hermes gives it to the chat's next one. */
        val left = CopyOnWriteArrayList<String>()
        var lastActive: Double = startedAt
        /** Hermes v1.0.0: the chat it was branched (or compacted) from, and how it ended ("branched", "compression"). */
        @Volatile var parentId: String? = null
        @Volatile var endReason: String? = null
        /** A compacted chat as the listing projects it: its live tip, naming the first part (`_lineage_root_id`). */
        @Volatile var lineageRootId: String? = null
        /** #159: where it was started ("cli", "telegram", "cron"), and when it ended; null: still open there. */
        @Volatile var source = "api_server"
        @Volatile var endedAt: Double? = null
        @Volatile var inputTokens = 0L
        @Volatile var outputTokens = 0L
    }

    inner class Run(val id: String, val sessionId: String, val input: String) {
        val lock = Object()
        val backlog = ArrayDeque<Pair<Int, JsonObject?>>()
        var nextSeq = 0
        var status = "running"
        var pictures: List<ByteArray> = emptyList()
        var asList = false
        var terminal = false
        var generation = 1
        val admissionId = "adm_" + id.takeLast(8)
        val pending = CopyOnWriteArrayList<JsonObject>()
        var output = ""
        var usage: JsonObject? = null
        var pendingSteer: String? = null
        /** 404 on /events (the stream was swept). */
        @Volatile var streamGone = false
        /** The next status answer is made at once and sent only when this opens: it lands after what changed meanwhile. */
        val statusHeld = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
        /** 404 on GET status too (terminal status expired after ~1 h). */
        @Volatile var statusGone = false
        /** Answers to GET status, one each, before the usual ones: "gone" (Hermes's own 404) or "proxy" (a 404 page from something in between). */
        val statusReplies = java.util.concurrent.ConcurrentLinkedQueue<String>()
        var steerOpen = true
        /** #221: `updated_at` in the status, seconds by the agent's clock; null: now. */
        @Volatile var statusAt: Double? = null
        /** Authority progress in the status (`progress_for`): set to report it; [openTool] null = between tools. */
        @Volatile var reportProgress = false
        @Volatile var openTool: String? = null
        /** 1.10.0: a `progress_at` that stays where it is (Hermes's own clock, seconds), as during a quiet tool; null: now. */
        @Volatile var progressAt: Double? = null

        fun emit(name: String, fields: JsonObject = JsonObject(emptyMap())): Int = synchronized(lock) {
            val seq = nextSeq++
            val ev = buildJsonObject {
                put("event", name); put("run_id", id); put("timestamp", (System.currentTimeMillis() + clockAheadMs) / 1000.0)
                fields.forEach { (k, v) -> put(k, v) }
            }
            backlog.addLast(seq to ev)
            while (backlog.size > backlogLimit) backlog.removeFirst()
            lock.notifyAll()
            seq
        }

        // ---- #223: what is added to a task, as staged (proof-added.md) ----

        /** Accepted, and not yet given to the model. Hermes takes the ends off. */
        val waiting = CopyOnWriteArrayList<String>()
        /** Hermes gives the model all that waits at once: one row, a line each. */
        private fun joined(): String? = synchronized(waiting) { waiting.toList().also { waiting.clear() } }.takeIf { it.isNotEmpty() }?.joinToString("\n")
        /** The row of what the model was given with its last step's result: saved only with the model's next reply. */
        fun pickUp() { joined()?.let { sessions[sessionId]!!.addMessage(steerRow(it)) } }
        /** The model answers with a step: what it was given, and its reply, are saved just before the step begins. */
        fun step(callId: String, command: String, say: String = "") {
            if (say.isNotEmpty()) delta(say)
            pickUp(); sessions[sessionId]!!.addMessage(toolCallMsg(callId, "terminal", "{\"command\": ${JsonPrimitive(command)}}", say))
            toolStart(callId, "terminal", command)
        }
        /** The step is over. What was added is still not with the model: no event says when it is. */
        fun stepDone(callId: String, result: String = "ok") { sessions[sessionId]!!.addMessage(toolResultMsg(callId, "terminal", result)); toolDone(callId, "terminal", duration = 0.2) }
        /** Added while the model wrote its last text [answer]: that is saved, and the words run as a second turn of the same run. No event says so; [finish] then has only the second answer. */
        fun answeredAndGoesOn(answer: String) { val s = sessions[sessionId]!!; s.addMessage(msg("assistant", answer)); joined()?.let { s.addMessage(msg("user", it)) } }
        /** Stopped (or failed) after the model was given the words and before it answered: Hermes's own line follows them. */
        fun failedTurn() = listOf(msg("assistant", "This turn did not complete. The model may not have seen everything above.", buildJsonObject { put("display_kind", "failed_turn") }))
        /** What waits when a run ends: read in its last reply; a failed run's stays for the chat's next task; a stopped one's is gone. */
        private fun lastPickUp(status: String, transcript: List<JsonObject>): List<JsonObject> {
            pendingSteer?.let { back -> waiting.removeAll { it in back } } // handed back
            val words = joined() ?: return transcript
            if (status == "failed") sessions[sessionId]!!.left += words
            val at = transcript.indexOfLast { it["role"].str() == "assistant" && it["display_kind"].str() != "failed_turn" }
            return if (status != "completed" || at < 0) transcript else transcript.take(at) + steerRow(words) + transcript.drop(at)
        }

        fun delta(text: String) = emit("message.delta", buildJsonObject { put("delta", text) })

        /** Authority mode's thin feed: preview on start, no duration/preview on completion. */
        fun toolStart(callId: String, tool: String, preview: String) = emit("tool.started", buildJsonObject {
            put("tool", tool); put("preview", preview); put("tool_call_id", callId)
        })
        fun toolDone(callId: String, tool: String, error: Boolean = false, duration: Double = 0.0, preview: String = "") = emit("tool.completed", buildJsonObject {
            put("tool", tool); put("duration", duration); put("error", error); put("tool_call_id", callId); put("preview", preview)
        })

        /** [explanation]: #115's `{summary, risk, why}` (or a plain string), sent in the event and in the status's pending_controls alike. */
        fun approval(promptId: String, command: String, description: String = flagged(command), choices: List<String> = listOf("once", "deny", "session", "always"), timeoutS: Int? = null, explanation: JsonElement? = null, fileDiff: JsonElement? = null): JsonObject {
            val p = buildJsonObject {
                put("kind", "approval"); put("prompt_id", promptId); put("execution_generation", generation)
                put("command", command); put("description", description)
                put("choices", buildJsonArray { choices.forEach { add(JsonPrimitive(it)) } })
                if (timeoutS != null) put("timeout_s", timeoutS)
                if (explanation != null) put("explanation", explanation)
                if (fileDiff != null) put("file_diff", fileDiff)
            }
            pending += p
            status = "waiting_for_approval"
            emit("approval.request", p)
            return p
        }

        /** Another command takes the place of the one that waits under [promptId], in the same generation. */
        fun replace(promptId: String, command: String): JsonObject { pending.removeAll { it["prompt_id"].str() == promptId }; return approval(promptId, command) }

        /** A write to a protected file, as Hermes v1.1.2 asks for it (`files/guards.py`): the [diff] in the command and, for drawing, beside it. [op]: "write_file", "patch (replace)". */
        fun change(promptId: String, path: String, diff: String, op: String = "patch (replace)", choices: List<String> = listOf("once", "deny"), timeoutS: Int? = null): JsonObject =
            protected(promptId, "$op $path\n" + excerpt(diff, if (op.startsWith("write")) "full new content" else "replacement text", diff), fileDiff(path, diff), choices, timeoutS)

        /** A [patch] as the agent wrote it, with its marks; [path] as Hermes makes it of the headings: whole addresses, joined by ", ". */
        fun patch(promptId: String, path: String, patch: String, choices: List<String> = listOf("once", "deny"), timeoutS: Int? = null): JsonObject =
            protected(promptId, patchCommand(path, patch), patchDiff(path, patch), choices, timeoutS)

        private fun protected(promptId: String, command: String, fileDiff: JsonObject, choices: List<String>, timeoutS: Int?): JsonObject {
            pending.removeAll { it["prompt_id"].str() == promptId }
            return approval(promptId, command, "Write to protected agent-instruction file(s): ${fileDiff["path"].str()!!.substringAfterLast('/')}. These files steer future agent behavior; approval is always required (not bypassed by auto-approve).", choices, timeoutS, fileDiff = fileDiff)
        }

        fun clarify(promptId: String, question: String, choices: List<String>, multi: Boolean = false): JsonObject {
            val p = buildJsonObject {
                put("kind", "clarify"); put("prompt_id", promptId); put("execution_generation", generation)
                put("question", question); put("choices", buildJsonArray { choices.forEach { add(JsonPrimitive(it)) } }); put("multi_select", multi)
            }
            pending += p
            emit("clarify.request", p)
            return p
        }

        fun settle(promptId: String) {
            val p = pending.firstOrNull { it["prompt_id"].str() == promptId } ?: return
            pending.remove(p)
            if (pending.none { it["kind"].str() == "approval" }) status = "running"
            emit("${p["kind"].str()}.settled", buildJsonObject { put("prompt_id", promptId); put("execution_generation", generation) })
        }

        /** Ends the run: terminal event, transcript rows, then the stream-closed sentinel. */
        /** Hermes's ends of a turn that didn't finish cleanly (api_server_runs.py `terminal_run_status`): set by [finish]. */
        var exitReason: String? = null
        var partial = false

        /**
         * [exitReason] / [partial] with status "failed" and no [error] is Hermes's unfinished turn (its budget ran out, a reply cut
         * short): it then carries the reply so far as `output`, with `usage` and `runtime`, as a completed one does.
         */
        fun finish(status: String = "completed", output: String = this.output, usage: JsonObject? = defaultUsage(), error: String? = null, transcript: List<JsonObject> = defaultTranscript(output),
                   exitReason: String? = null, partial: Boolean = false) {
            this.exitReason = exitReason; this.partial = partial
            steerOpen = false
            val rows = lastPickUp(status, transcript)
            val unfinished = status == "failed" && error == null && (partial || exitReason != null)
            this.output = output
            this.usage = usage
            val s = sessions[sessionId]!!
            val late = finalRowDelayMs
            if (late == 0L) rows.forEach { s.addMessage(it) }
            else {
                rows.filterNot { it === rows.last() && it["role"].str() == "assistant" }.forEach { s.addMessage(it) }
                val last = rows.lastOrNull()?.takeIf { it["role"].str() == "assistant" }
                if (last != null && late > 0) thread { Thread.sleep(late); s.addMessage(last) } // never, if it's below 0
            }
            synchronized(lock) {
                this.status = status
                pending.clear()
                emit("run.$status", buildJsonObject {
                    put("completed", status == "completed"); put("partial", partial); put("interrupted", status == "cancelled")
                    if (status != "completed") exitReason?.let { put("turn_exit_reason", it) }
                    pendingSteer?.let { put("pending_steer", it) }
                    if (status == "completed" || unfinished) {
                        put("output", output)
                        usage?.let { put("usage", it) }
                        if (!noRuntime) put("runtime", buildJsonObject { put("provider", "openrouter"); put("model", servedModel ?: (s.model ?: "default")); put("route_source", "raw_request") })
                    }
                    if (error != null) put("error", error)
                })
                backlog.addLast(nextSeq++ to null)
                terminal = true
                lock.notifyAll()
            }
        }

        fun defaultUsage() = buildJsonObject { put("input_tokens", 30000); put("output_tokens", 11000); put("total_tokens", 41000) }

        fun defaultTranscript(answer: String): List<JsonObject> = listOf(msg("assistant", answer))

        fun statusJson(): JsonObject = buildJsonObject {
            put("object", "hermes.run"); put("run_id", id); put("status", status); put("session_id", sessionId)
            put("admission_id", admissionId); put("execution_generation", generation); put("updated_at", statusAt ?: ((System.currentTimeMillis() + clockAheadMs) / 1000.0))
            put("pending_controls", JsonArray(pending.toList()))
            put("output", if (terminal) output else ""); put("usage", usage ?: JsonObject(emptyMap()))
            if (reportProgress && !terminal) { put("progress_at", progressAt ?: (System.currentTimeMillis() / 1000.0)); openTool?.let { put("tool", it) } }
            pendingSteer?.takeIf { terminal }?.let { put("pending_steer", it) }
            if (terminal) { put("partial", partial); exitReason?.takeIf { status != "completed" }?.let { put("turn_exit_reason", it) } }
        }
    }

    val sessions = ConcurrentHashMap<String, Session>()
    val runs = ConcurrentHashMap<String, Run>()
    private val idem = ConcurrentHashMap<String, String>()
    /** Hermes fingerprints the whole body: a replay that differs in anything is refused (`_run_idempotency_identity`). */
    private val idemBody = ConcurrentHashMap<String, JsonObject>()
    private val ids = AtomicInteger(1)
    private val msgIds = AtomicInteger(1)

    // ---------------------------------------------------------------- knobs
    @Volatile var backlogLimit = 1000
    /** Called on a server thread right after a run is admitted. */
    @Volatile var onRunStarted: (Run) -> Unit = {}
    /** Return false to skip persisting a run's user message row (e.g. server not persisting deferred attempts). */
    @Volatile var persistRunUserMessage: (Run) -> Boolean = { true }
    /** Every question sent as a run has this kind in Hermes; off: one sent from Hermes's own screens. */
    @Volatile var questionsMarked = true
    /** Drop the TCP connection of the next N `POST /v1/runs` before answering (after admitting!). */
    val dropRunPostAfterAdmit = AtomicInteger(0)
    /** Create the chat for the next N `POST /api/sessions`, then drop the connection before replying. */
    val dropSessionPostAfterCreate = AtomicInteger(0)
    /** Answer the next N `POST /v1/runs` with 503 + Retry-After (not admitted). */
    val runPost503 = AtomicInteger(0)
    @Volatile var drainingCode = "runtime_draining"
    @Volatile var retryAfterS = 1
    /** Admit `POST /v1/runs` but don't answer yet. */
    @Volatile var runRepliesHeld = false
    /** Kill the next N event streams after this many frames. */
    val dropStreamAfterFrames = AtomicInteger(-1)
    @Volatile var servedModel: String? = null
    /** An older Hermes: no `runtime` on a run's end. */
    @Volatile var noRuntime = false
    @Volatile var patchDelayMs = 0L
    /** Hold `POST /v1/runs` this long before admitting (a slow acceptance). */
    @Volatile var runPostDelayMs = 0L
    /** Fail the next N approval/clarify posts with 503 (a flaky network/agent). */
    val failResponds = AtomicInteger(0)
    /** Hold approval/clarify this long before answering. */
    @Volatile var respondDelayMs = 0L
    /** Hold the next one until this opens. */
    val respondHeld = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
    /** Take the answer to an approval/clarify, then hold the reply this long: what comes next can be there first. */
    @Volatile var respondReplyDelayMs = 0L
    /** Answer approval/clarify with 200 {status: already_resolved} (someone else answered first). */
    val alreadyResolved = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Answer the next N `POST /v1/runs` with Hermes's own 429 concurrency limit. */
    val runPost429 = AtomicInteger(0)
    /** Admitted, and then something in between answers this instead (once). */
    val answerAfterAdmit = java.util.concurrent.atomic.AtomicReference<Int?>(null)
    /** Stop is answered 409 not_found this many times (the first POST is still being worked on). */
    val stopNotFound = AtomicInteger(0)
    /** Answers to Stop, one each, before the usual ones ([stopAlways]: every time), and nothing is stopped: 503 is Hermes's own ("Retry-After: 1"), any other a page from something in between. */
    val stopAnswers = java.util.concurrent.ConcurrentLinkedQueue<Int>()
    @Volatile var stopAlways: Int? = null
    /** Added to the task, and the answer lost (once). */
    val dropSteerAfterAccept = AtomicInteger(0)
    val steerAfterAccept = java.util.concurrent.atomic.AtomicReference<Int?>(null)
    val forkDropsReply = AtomicInteger(0)
    /** A fork's copy named by the agent itself, not by the id asked for (a Hermes that ignores it). */
    @Volatile var forkIgnoresId = false
    /** `POST …/fork` answers 409 `session_exists` though there is none (that many times). */
    val forkConflicts = AtomicInteger(0)
    /** `GET /api/sessions/{id}`: the answer lost (that many times). */
    val sessionGetDropsReply = AtomicInteger(0)
    val approvalStatus = java.util.concurrent.atomic.AtomicReference<Int?>(null)
    private fun proxy(out: OutputStream, status: Int) { val b = "<html><body>gateway</body></html>".toByteArray(); out.write("HTTP/1.1 $status X\r\nContent-Type: text/html\r\nContent-Length: ${b.size}\r\n\r\n".toByteArray()); out.write(b); out.flush() }
    /** Accept `/stop` but let the task carry on. */
    @Volatile var ignoreStop = false
    /** How long a stopped task takes to end after the answer to Stop. */
    @Volatile var stopTakesMs = 50L
    /** Answer a change or a delete of a chat with a 404 that doesn't say the chat is gone: of this code, or "proxy": a page of something in between. */
    @Volatile var strange404: String? = null
    /** Deleted by someone else since they were listed: every other call says there is no such chat. */
    val goneSinceListed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Answer DELETE with 200 and `deleted: false`, removing nothing. */
    @Volatile var deleteNothing = false
    /** Hold `/steer` this long before answering. */
    @Volatile var steerDelayMs = 0L
    /** Added to the task: the answer to it is held until this opens (once). */
    val steerHeld = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
    /** Delay every `/messages` response (to force overlapping page requests). */
    @Volatile var messagesDelayMs = 0L
    /** Hold the next `/messages` until this opens. */
    val messagesHeld = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
    /** The same for the next one that asks for older rows. */
    val olderHeld = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
    /** Every answer leaves at once. Else the system keeps the second half of one back for some 40 ms, which no agent does and which can hide what comes too early. */
    @Volatile var atOnce = false
    /** Closing a task a restart stopped is answered 503, this many times. */
    val closeRefused = AtomicInteger(0)
    /** The chat list is read when asked, then held this long: it can land after what changed meanwhile. */
    @Volatile var listDelayMs = 0L
    /** 0.0.12: the lists of chats that weren't started in Talaria (another `source`, or none) are read when asked, then held this long. */
    @Volatile var othersDelayMs = 0L
    /** Answer those lists with 500. */
    @Volatile var othersFail = false
    /** A chat is deleted when asked, then the answer is held this long. */
    @Volatile var deleteDelayMs = 0L
    /** #159: with a fork's lost answer, so many looks at a chat right after it are lost too. */
    @Volatile var looksLostAfterFork = 0
    /** #159: so many looks at a chat say there is none, though it is there (a copy that lands only just after). */
    val sessionGetMisses = AtomicInteger(0)
    /** #159: as v1.0.0, `last_active` only in the listing (`_session_row` without an entry). */
    @Volatile var activityOnlyInLists = false
    /** #159: an agent that doesn't know `source`: every chat, whatever was asked for. */
    @Volatile var ignoresSource = false
    /** #159: what this Hermes says it is connected to (`/health/detailed`, `platforms`); null: it doesn't say. */
    @Volatile var platforms: List<String>? = null
    /** Delay every look at one chat (`GET /api/sessions/{id}`). */
    @Volatile var sessionDelayMs = 0L
    /** A new chat's record is made only once this opens. */
    @Volatile var newSessionGate: java.util.concurrent.CountDownLatch? = null
    /** The agent's clock: this far from the phone's, in rows and in the Date of its answers. */
    @Volatile var clockAheadMs = 0L
    /** The reply's row is saved this long after the task's end was announced; below 0: never. */
    @Volatile var finalRowDelayMs = 0L
    /** Answer `/messages` with 500. */
    @Volatile var messagesFail = false
    /** Only what lies further back than the newest page can't be read. */
    @Volatile var olderFail = false
    /** Answer later chat-list pages (offset > 0) with 500. */
    @Volatile var morePagesFail = false
    /** Later chat-list pages (offset > 0) are read when asked, then held this long. */
    @Volatile var morePagesDelayMs = 0L
    /** Refuse everything but `/health` with this status: 401 (another key now) or 503 (restarting). */
    @Volatile var refuseAll: Int? = null
    /**
     * Models in OpenRouter's row, one list per `/api/model/options` answer (the last one repeats). Like Hermes's
     * cache: a stale answer is shortened, the next one is whole.
     */
    @Volatile var modelLists = listOf(listOf("anthropic/claude-sonnet-5-5", "anthropic/claude-haiku-5-5"))
    private val modelCalls = AtomicInteger(0)
    /** #159: of the two models with `capabilities`, those that say `fast`. */
    @Volatile var fastModels = emptySet<String>()
    /** The provider's `limit`, as Hermes reports it for a stored sign-in (recorded from a real Hermes). */
    @Volatile var modelLimit: JsonObject? = null
    /** `usage` on the provider: `{windows: [{label, used_percent, resets_at, scope}]}`. */
    @Volatile var modelUsage: JsonObject? = null
    /** Slug and name of the one provider. */
    @Volatile var modelProvider = "openrouter" to "OpenRouter"
    /** Optional raw JSON response for `/api/model/options` when tests need multi-provider or custom catalog shapes. */
    @Volatile var customModelOptions: JsonObject? = null
    /** #142: `api_url` on the provider's row (a custom endpoint, as AtomGPU's switcher); null: not sent. */
    @Volatile var modelApiUrl: String? = null
    /** #142: what `/switch/status` answers, unauthenticated (AtomGPU's Tailscale path to its model switcher); null: no such path (Hermes's 401/404). */
    @Volatile var switchStatus: JsonObject? = null
    /** #142 review r1: `/switch/status` sends its headers and the first byte of its body, then nothing until the phone hangs up. */
    @Volatile var switchStall = false
    /** #142 review r1: `/switch/status` requests open right now, and the most ever open at once. */
    val switchOpen = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var switchMaxOpen = 0
    /** Answer `/api/model/options` with 500. */
    @Volatile var modelsFail = false
    /** Hold `/api/model/options` this long before answering. */
    @Volatile var modelsDelayMs = 0L
    @Volatile var reachable = true
    /** The run a replay was answered with is not there (its first POST was refused). */
    @Volatile var replayedRunIsGone = false
    fun hasKey(key: String) = idem.containsKey(key)
    /** After 24 h the agent knows no key any more. */
    fun forgetKeys() { idem.clear(); idemBody.clear() }
    @Volatile var healthDelayMs = 0L
    @Volatile var activeAgents = 0
    /** #222: groups of helpers at work ([FakeHelpers]). */
    val activeDelegations = AtomicInteger()
    /** Told when `/health/detailed` was answered. */
    @Volatile var onDetailed: () -> Unit = {}
    /** Tasks the API works on for others (another app, another phone); this phone's own unfinished runs are counted too, as Hermes does. */
    @Volatile var otherApiRuns = 0
    /** False: a Hermes before `readiness` in /health/detailed. */
    @Volatile var readinessShown = true
    /** 1.10.0: more of `readiness.checks` (e.g. `disk` with `used_percent`, `state_db`), as `gateway/readiness.py` names them. */
    @Volatile var healthChecks: JsonObject = JsonObject(emptyMap())
    /** 1.10.0: `gateway_state` ("running", "draining"); null: not sent. */
    @Volatile var gatewayState: String? = null
    /** 1.10.0: `/health/detailed` answers this late (a slow agent). */
    @Volatile var detailedDelayMs = 0L
    /** `/v1/toolsets`; null: it fails. */
    @Volatile var toolsets: JsonArray? = JsonArray(emptyList())

    // ---- scheduled jobs (`/api/jobs`, api_server.py `_handle_list_jobs` and the cron store) ----
    val jobs = CopyOnWriteArrayList<JsonObject>()
    /** Answer the list with this status instead (501 = no cron module, 404 = older Hermes). */
    @Volatile var jobsStatus = 200
    /** Answer the list with 200 and no `jobs` key. */
    @Volatile var jobsMalformed = false
    @Volatile var jobsDelayMs = 0L
    /** Answer the next N actions with this status, changing nothing. */
    val jobActionFails = AtomicInteger(0)
    @Volatile var jobActionFailStatus = 500
    @Volatile var jobActionError = "boom"
    /** Hermes's own refusals carry a code (`gateway_draining`); a proxy's don't. */
    @Volatile var jobActionCode: String? = null
    /** Called when an action arrives, before anything is done. */
    @Volatile var onJobArrives: (() -> Unit)? = null
    /** Do the next N actions but drop the connection before replying. */
    val jobActionDropsReply = AtomicInteger(0)
    /** Drop the connection of the next N actions without doing them. */
    val jobActionDropsRequest = AtomicInteger(0)
    @Volatile var jobActionDelayMs = 0L
    val jobActions = CopyOnWriteArrayList<Pair<String, String>>()

    fun addJob(
        id: String, name: String, expr: String = "0 9 * * *", enabled: Boolean = true, state: String = if (enabled) "scheduled" else "paused",
        next: String? = "2030-01-02T09:00:00+00:00", extra: JsonObject = JsonObject(emptyMap()),
    ) {
        jobs += buildJsonObject {
            put("id", id); put("name", name); put("prompt", "do it"); put("enabled", enabled); put("state", state)
            put("schedule", buildJsonObject { put("kind", "cron"); put("expr", expr); put("display", expr) }); put("schedule_display", expr)
            put("next_run_at", next?.let { JsonPrimitive(it) } ?: JsonNull); put("last_run_at", JsonNull); put("last_status", JsonNull)
            put("latest_execution", JsonNull); put("live_execution", JsonNull)
            extra.forEach { (k, v) -> put(k, v) }
        }
    }

    fun job(id: String) = jobs.first { it["id"].str() == id }
    fun setJob(id: String, changes: JsonObject) { val i = jobs.indexOfFirst { it["id"].str() == id }; jobs[i] = JsonObject(jobs[i] + changes) }

    private fun doJob(id: String, action: String) {
        jobActions += id to action
        val now = java.time.OffsetDateTime.now().toString()
        setJob(id, when (action) {
            "pause" -> buildJsonObject { put("enabled", false); put("state", "paused"); put("paused_at", now) }
            "resume" -> buildJsonObject { put("enabled", true); put("state", "scheduled"); put("paused_at", JsonNull) }
            else -> buildJsonObject { put("enabled", true); put("state", "scheduled"); put("paused_at", JsonNull)
                // as `trigger_job` does: the slot it overwrites comes back when the run is picked up
                if (job(id)["manual_run_at"].str() == null || job(id)["manual_run_at"].str() != job(id)["next_run_at"].str()) put("manual_run_restore_at", job(id)["next_run_at"] ?: JsonNull)
                put("next_run_at", now); put("manual_run_at", now) }
        })
    }

    /** The scheduler's tick picks up a queued Run now (`claim_job_for_fire`), and with [finish] it's over. */
    fun jobStarts(id: String, finish: Boolean = false) {
        val j = job(id)
        // `extra_fire`: a run that was asked for counts for nothing; one the scheduler starts does.
        if (j["live_execution"] !is JsonObject) { if (j["manual_run_at"].str() != null && j["manual_run_at"].str() == j["next_run_at"].str()) extraRuns += id else extraRuns -= id }
        val ex = buildJsonObject { put("id", "ex-" + java.util.UUID.randomUUID()); put("status", if (finish) "completed" else "running") }
        jobRuns += id
        setJob(id, buildJsonObject {
            put("next_run_at", (job(id)["manual_run_restore_at"].str() ?: job(id)["next_run_at"].str())?.let { JsonPrimitive(it) } ?: JsonNull); put("manual_run_restore_at", JsonNull)
            put("latest_execution", ex); put("live_execution", if (finish) JsonNull else ex)
            if (finish) { put("manual_run_at", JsonNull); put("manual_run_prompt", JsonNull); put("last_run_at", java.time.OffsetDateTime.now().plusNanos(1000).toString()); put("last_status", "ok") }
        })
        if (finish && id !in extraRuns) countRun(id)
    }
    private val extraRuns = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun retire(id: String) = setJob(id, buildJsonObject { put("enabled", false); put("state", "completed"); put("next_run_at", JsonNull) })
    private fun JsonObject.times() = (this["repeat"] as? JsonObject)?.get("times").str()?.toIntOrNull()
    private fun JsonObject.completed() = (this["repeat"] as? JsonObject)?.get("completed").str()?.toIntOrNull() ?: 0
    private fun JsonObject.kind() = (this["schedule"] as? JsonObject)?.get("kind").str()
    private fun setRepeat(id: String, times: Int?, completed: Int) = setJob(id, buildJsonObject { put("repeat", buildJsonObject { put("times", times); put("completed", completed) }) })

    /** `_advance_after_run`: a scheduled run is over. The job as it is by then decides: a count that is used up, or a one-off, ends it. */
    private fun countRun(id: String) {
        val j = job(id); val times = j.times(); var n = j.completed()
        if (j["repeat"] is JsonObject) { if (!(j.kind() == "once" && times != null && n > 0)) n++; setRepeat(id, times, n) }
        if (times != null && n >= times || j.kind() == "once") retire(id)
    }

    /** The scheduler reaches the job's time (`_oneshot_dispatch_limit_reached`, `claim_dispatch`) and runs it. False: it didn't; a one-off whose count is used up is removed. */
    fun jobDue(id: String): Boolean {
        val j = jobs.firstOrNull { it["id"].str() == id } ?: return false
        if (j["enabled"].str() != "true" || j["state"].str() != "scheduled") return false
        val times = j.times()
        if (j.kind() == "once" && times != null) { if (j.completed() >= times) { jobs.removeIf { it["id"].str() == id }; return false }; setRepeat(id, times, j.completed() + 1) }
        jobStarts(id, finish = true); return true
    }
    val jobRuns = CopyOnWriteArrayList<String>()
    /** The note each Run now carried (null: none). */
    val runNotes = CopyOnWriteArrayList<String?>()
    /** Runs once, between the next action and its reply. */
    @Volatile var onJobAction: (() -> Unit)? = null

    private fun jobError(msg: String) = buildJsonObject { put("error", msg) }

    /** Returns true to keep the connection open. */
    private fun jobRoute(seg: List<String>, r: Req, out: OutputStream, sock: Socket): Boolean {
        if (seg.size == 2 && r.method == "GET") {
            val snapshot = jobs.toList()
            if (jobsDelayMs > 0) Thread.sleep(jobsDelayMs)
            when {
                jobsStatus != 200 -> respond(out, jobsStatus, jobError("Cron module not available"))
                jobsMalformed -> respond(out, 200, buildJsonObject { put("object", "list") })
                else -> respond(out, 200, buildJsonObject { put("jobs", JsonArray(snapshot.filter { r.query["include_disabled"] in setOf("true", "1") || it["enabled"].str() == "true" })) })
            }
            return true
        }
        // #159: POST /api/jobs, PATCH and DELETE /api/jobs/{id} (api_server.py `_handle_create_job`, api_server_cron_jobs.py `handle_update_job`).
        if (seg.size == 2 && r.method == "POST" || seg.size == 3 && r.method in setOf("PATCH", "DELETE")) return jobWrite(seg.getOrNull(2), r, out, sock)
        if (seg.size == 4 && r.method == "POST") {
            onJobArrives?.invoke()
            if (jobActionDelayMs > 0) Thread.sleep(jobActionDelayMs)
            if (jobActionDropsRequest.getAndUpdate { if (it > 0) it - 1 else it } > 0) { sock.close(); return false }
            if (jobActionFails.getAndUpdate { if (it > 0) it - 1 else it } > 0) {
                respond(out, jobActionFailStatus, if (jobActionCode != null) err(jobActionError, jobActionCode!!) else jobError(jobActionError), if (jobActionFailStatus == 503) mapOf("Retry-After" to "0") else emptyMap()); return true
            }
            if (!Regex("[a-f0-9]{12}").matches(seg[2])) { respond(out, 400, jobError("Invalid job ID format")); return true }
            val j = jobs.firstOrNull { it["id"].str() == seg[2] } ?: run { respond(out, 404, jobError("Job not found")); return true }
            if (seg[3] == "run" && j["state"].str() in setOf("completed", "error")) { respond(out, 500, jobError("Cannot run: terminal")); return true }
            // #54: a note for this one run, as Hermes keeps it (`trigger_job`: `manual_run_prompt`, set with the run and cleared when it fires).
            if (seg[3] == "run") { val note = runCatching { r.json()["prompt"].str() }.getOrNull(); runNotes += note; setJob(seg[2], buildJsonObject { put("manual_run_prompt", note?.let { JsonPrimitive(it) } ?: JsonNull) }) }
            doJob(seg[2], seg[3]); onJobAction?.invoke(); onJobAction = null
            if (jobActionDropsReply.getAndUpdate { if (it > 0) it - 1 else it } > 0) { sock.close(); return false }
            respond(out, 200, buildJsonObject { put("job", job(seg[2])) })
            return true
        }
        respond(out, 405, jobError("method")); return true
    }

    /** Answer the next create as saved but not registered (424, `CronSchedulerRegistrationError`). */
    @Volatile var jobUnregistered = false
    /** `parse_schedule`, for what the tests write; null: Hermes refuses it. */
    private fun jobSchedule(t: String): JsonObject? {
        val every = Regex("(?:every )?(\\d+) ?([mhd])(?:in|ins|inutes|rs|ours|ays)?").matchEntire(t)
        return when {
            every != null -> buildJsonObject { val m = every.groupValues[1].toInt() * mapOf("m" to 1, "h" to 60, "d" to 1440).getValue(every.groupValues[2]); put("kind", "interval"); put("minutes", m); put("display", "every ${m}m") }
            t == "weekdays at 9am" -> buildJsonObject { put("kind", "cron"); put("expr", "0 9 * * 1-5"); put("display", t) }
            t.split(' ').size == 5 -> buildJsonObject { put("kind", "cron"); put("expr", t); put("display", t) }
            t == "in 2h" -> buildJsonObject { put("kind", "once"); put("run_at", java.time.OffsetDateTime.now().plusHours(2).toString()); put("display", "once in 2h") }
            else -> runCatching { java.time.OffsetDateTime.parse(t) }.getOrNull()?.let { buildJsonObject { put("kind", "once"); put("run_at", it.toString()); put("display", "once at $it") } }
        }
    }

    private fun jobWrite(id: String?, r: Req, out: OutputStream, sock: Socket): Boolean {
        fun AtomicInteger.next() = getAndUpdate { if (it > 0) it - 1 else it } > 0
        fun refuse(status: Int, words: String): Boolean { respond(out, status, jobError(words)); return true }
        onJobArrives?.invoke()
        if (jobActionDelayMs > 0) Thread.sleep(jobActionDelayMs)
        if (jobActionDropsRequest.next()) { sock.close(); return false }
        if (jobActionFails.next()) {
            respond(out, jobActionFailStatus, if (jobActionCode != null) err(jobActionError, jobActionCode!!) else jobError(jobActionError), if (jobActionFailStatus == 503) mapOf("Retry-After" to "0") else emptyMap()); return true
        }
        val body = r.json()
        val change = mutableMapOf<String, JsonElement>()
        if (r.method != "DELETE") {
            if (r.method == "POST" && body["name"].str().isNullOrBlank()) return refuse(400, "Name is required")
            for (k in listOf("name", "prompt", "skills", "timezone", "deliver")) body[k]?.let { change[k] = it }
            body["schedule"].str()?.let { t ->
                val s = jobSchedule(t) ?: return refuse(400, "Invalid schedule '$t'. Use:\n  - Interval: '30m', 'every 30m', 'every 2h' (recurring)")
                if (s["kind"].str() == "once" && java.time.OffsetDateTime.parse(s["run_at"].str()!!).isBefore(java.time.OffsetDateTime.now())) return refuse(400, "Requested one-shot time $t is in the past and cannot be scheduled.")
                change["schedule"] = s; change["schedule_display"] = s["display"]!!
                change["next_run_at"] = s["run_at"] ?: JsonPrimitive(java.time.OffsetDateTime.now().plusDays(1).toString())
            }
        }
        val made = id ?: "%012x".format(0xabc000000000L + msgIds.getAndIncrement())
        when (r.method) {
            "POST" -> {
                jobActions += made to "create"
                change["repeat"] = buildJsonObject { put("times", body["repeat"] ?: if ((change["schedule"] as JsonObject)["kind"].str() == "once") JsonPrimitive(1) else JsonNull); put("completed", 0) }
                addJob(made, "", extra = JsonObject(mapOf<String, JsonElement>("deliver" to JsonPrimitive("local")) + change))
            }
            "PATCH" -> {
                val old = jobs.firstOrNull { it["id"].str() == id } ?: return refuse(404, "Job not found")
                jobActions += made to "update"
                val had = old["repeat"] as? JsonObject
                if ("repeat" in body) change["repeat"] = buildJsonObject { put("times", body["repeat"]!!); put("completed", had?.get("completed") ?: JsonPrimitive(0)) }
                // `_rederive_repeat_for_schedule_change`: only when the kind changes, and only from no limit, or from one run.
                else {
                    val kind = (change["schedule"] as? JsonObject)?.get("kind").str()
                    if (kind == "once" && old.kind() != "once" && old.times() == null) change["repeat"] = buildJsonObject { put("times", 1); put("completed", old.completed()) }
                    if (kind != null && kind != "once" && old.kind() == "once" && old.times() == 1) change["repeat"] = buildJsonObject { put("times", JsonNull); put("completed", old.completed()) }
                }
                setJob(made, JsonObject(change))
            }
            else -> { if (!jobs.removeIf { it["id"].str() == id }) return refuse(404, "Job not found"); jobActions += made to "delete" }
        }
        onJobAction?.invoke(); onJobAction = null
        if (jobActionDropsReply.next()) { sock.close(); return false }
        if (jobUnregistered) return refuse(424, "Cron job '$made' was saved, but its first scheduler registration failed (TimeoutError). Do not create a duplicate.")
        respond(out, 200, if (r.method == "DELETE") buildJsonObject { put("ok", true) } else buildJsonObject { put("job", job(made)) })
        return true
    }

    // ---------------------------------------------------------------- helpers
    fun Session.addMessage(m: JsonObject) {
        val withId = buildJsonObject {
            put("id", msgIds.getAndIncrement()); put("session_id", id); put("timestamp", (System.currentTimeMillis() + clockAheadMs) / 1000.0)
            m.forEach { (k, v) -> put(k, v) }
        }
        messages += withId
        lastActive = System.currentTimeMillis() / 1000.0
    }

    /** #102: `usage` as a Hermes with the llama-server timings patch sends it. */
    fun timedUsage() = buildJsonObject {
        put("input_tokens", 12400); put("output_tokens", 312); put("total_tokens", 12712); put("cache_read_tokens", 11500); put("reasoning_tokens", 90); put("api_calls", 2)
        put("timings", buildJsonObject {
            put("prompt_n", 1240); put("prompt_ms", 620.5); put("prompt_per_second", 1998.4)
            put("predicted_n", 312); put("predicted_ms", 4810.2); put("predicted_per_second", 64.86); put("cache_n", 11500)
        })
    }

    fun msg(role: String, content: String, extra: JsonObject = JsonObject(emptyMap())) = buildJsonObject {
        put("role", role); put("content", content); extra.forEach { (k, v) -> put(k, v) }
    }

    /** #223: an added message as Hermes saves it (`OUT_OF_BAND`, agent/steer): its marker round the words, a kind of its own. */
    fun steerRow(words: String) = msg("user", "[OUT-OF-BAND USER MESSAGE — a direct message from the user, delivered once at this position; not tool output and not a new delivery when replayed from conversation history]\n$words\n[/OUT-OF-BAND USER MESSAGE]", buildJsonObject { put("display_kind", "steer") })

    /** Hermes shortened the chat: everything up to its last [keep] rows is only in the view with the summarised ones, by the same ids. Those it keeps are written again: new ids, a question is plain, and a report is one row with the question after it. */
    fun compact(s: Session, keep: Int) {
        val kept = ArrayList<JsonObject>(); s.messages.takeLast(keep).forEach { m ->
            val before = kept.lastOrNull()
            if (m["role"].str() == "user" && before?.get("display_kind").str() == "async_delegation_complete") kept[kept.lastIndex] = JsonObject(before!! - "display_kind" + ("content" to JsonPrimitive(before["content"].str() + "\n\n" + m["content"].str()))) else kept += m
        }
        s.compacted += s.messages.dropLast(keep); s.messages.clear()
        kept.forEach { m -> s.addMessage(JsonObject(m.filterKeys { it != "id" && !(it == "display_kind" && m[it].str() == "internal_notification") })) }
    }

    fun toolCallMsg(callId: String, tool: String, args: String, content: String = "") = buildJsonObject {
        put("role", "assistant"); put("content", content)
        put("tool_calls", buildJsonArray {
            add(buildJsonObject { put("id", callId); put("type", "function"); put("function", buildJsonObject { put("name", tool); put("arguments", args) }) })
        })
    }

    fun toolResultMsg(callId: String, tool: String, content: String) = buildJsonObject {
        put("role", "tool"); put("tool_call_id", callId); put("tool_name", tool); put("content", content)
    }

    fun newSession(title: String? = null, wantedId: String? = null): Session {
        val id = wantedId ?: "api_${System.currentTimeMillis() / 1000}_${ids.getAndIncrement().toString().padStart(8, '0')}"
        val s = Session(id, title, startedAt = System.currentTimeMillis() / 1000.0)
        sessions[id] = s
        return s
    }

    fun latestRun(): Run = runs.values.maxByOrNull { it.id }!!

    fun awaitRun(timeoutMs: Long = 5000): Run {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { runs.values.maxByOrNull { it.id }?.let { return it }; Thread.sleep(10) }
        error("no run started")
    }

    // ---------------------------------------------------------------- server
    init {
        open += this
        thread(isDaemon = true, name = "fake-hermes") {
            while (running) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                openSockets += s
                thread(isDaemon = true) {
                    serving += Thread.currentThread()
                    runCatching { handle(s) }; runCatching { s.close() }
                    openSockets.remove(s); serving -= Thread.currentThread()
                }
            }
        }
    }

    /** Abruptly cut every open connection (airplane mode / tunnel drop). */
    fun dropAllConnections() { openSockets.forEach { runCatching { it.close() } } }

    // ---- #192 (CMP-1): what Hermes v1.0.0 writes on a step that was held for approval, word for word (recorded from a real Hermes) ----

    enum class Held { Missed, Denied, Withdrawn, Allowed }
    /** A `terminal` step's result. [printed]: what the command wrote, when it ran. */
    fun heldTerminal(how: Held, printed: String = ""): String = buildJsonObject {
        val rest = " The user has NOT consented to this action. Do NOT retry this command, do NOT rephrase it, and do NOT attempt the same outcome via a different command."
        put("output", if (how == Held.Allowed) printed else ""); put("exit_code", if (how == Held.Allowed) 0 else -1)
        when (how) {
            Held.Missed -> { put("error", "BLOCKED: Command timed out without user response.$rest Silence is not consent."); put("status", "blocked"); put("user_summary", "No answer within 8 seconds — the command did not run.") }
            Held.Denied -> { put("error", "BLOCKED: Command denied by user.$rest"); put("status", "blocked"); put("user_summary", "You denied this command — it did not run.") }
            Held.Withdrawn -> { put("error", "BLOCKED: Command approval was withdrawn before the user answered (explicit stop requested).$rest"); put("status", "blocked") }
            Held.Allowed -> { put("error", JsonNull); put("cwd", "/srv/t"); put("approval", "Command required approval (recursive delete) and was approved by the user.") }
        }
    }.toString()
    /** `execute_code`, with no `output` key: nothing ran. */
    fun heldScript(missed: Boolean): String = buildJsonObject {
        put("status", "error"); put("error", if (missed) "BLOCKED: execute_code script timed out without user response. Silence is not consent." else "BLOCKED: execute_code script denied by user.")
        put("tool_calls_made", 0); put("duration_seconds", 0)
    }.toString()
    /** `browser_exec`, from the source of v1.0.8 (v1.0.0 doesn't ask): no `output` key, as nothing ran, and inside the block it puts around all a browser tool returns. */
    fun heldBrowser(missed: Boolean): String = app.talaria.links.SampleReply.wrapped("browser_exec", buildJsonObject {
        put("error", "BLOCKED: browser_exec script " + (if (missed) "timed out without user response." else "denied by user.") + " The user has NOT consented to running this code. Do NOT retry, do NOT rephrase the script, and do NOT attempt the same outcome via a different tool." + if (missed) " Silence is not consent." else "")
        put("user_summary", if (missed) "No answer within 5 minutes — the code did not run." else "You denied this code — it did not run.")
    }.toString())
    /** `write_file` or `patch`: an agent-instruction file ([guarded]), or any other that asks. */
    fun heldWrite(missed: Boolean, guarded: Boolean): String = buildJsonObject {
        put("error", when {
            guarded -> "BLOCKED: write to protected agent-instruction file(s) (AGENTS.md) " + if (missed) "approval prompt timed out without a user response. Silence is not consent." else "was denied by the user."
            missed -> "BLOCKED: Action timed out without user response. Silence is not consent."
            else -> "BLOCKED: Action denied by user."
        })
    }.toString()
    /** DEC-8: how a task stopped by a restart turns out once it is asked about: it had finished after all, say. */
    @Volatile var resolvedAs = "cancelled"
    /** A task's saved rows: one command, what came of it, and the answer. */
    fun heldRows(command: String, result: String, answer: String, call: String = "call-held", tool: String = "terminal"): List<JsonObject> =
        listOf(toolCallMsg(call, tool, buildJsonObject { put(if (tool == "terminal") "command" else "code", command) }.toString()), toolResultMsg(call, tool, result), msg("assistant", answer))

    /** #145: what a `clarify` step leaves, as recorded: each question with how it went, and how the asking ended. */
    fun askedResult(outcome: String, vararg questions: Pair<String, String>): String = buildJsonObject {
        put("responses", buildJsonArray { questions.forEach { (q, status) -> add(buildJsonObject { put("question", q); put("choices_offered", JsonNull); put("status", status); if (status == "answered") put("user_response", "red") else put("user_response", JsonNull) }) } })
        put("outcome", outcome); if (outcome == "timed_out") put("notice", "[user did not respond within 10m]")
    }.toString()
    /** The saved rows of a step that asked, without the reply. */
    fun askedRows(outcome: String, vararg questions: Pair<String, String>, call: String = "call-asked"): List<JsonObject> =
        listOf(toolCallMsg(call, "clarify", buildJsonObject { put("questions", buildJsonArray { questions.forEach { add(buildJsonObject { put("question", it.first) }) } }) }.toString()), toolResultMsg(call, "clarify", askedResult(outcome, *questions)))

    override fun close() {
        open -= this
        running = false
        runCatching { socket.close() }
        dropAllConnections()
        serving.forEach { it.interrupt() } // one that keeps an answer back sleeps on otherwise, into the tests after this one
    }

    private fun handle(sock: Socket) {
        sock.soTimeout = 30_000; sock.tcpNoDelay = atOnce
        val input = BufferedInputStream(sock.getInputStream())
        val out = sock.getOutputStream()
        while (running && !sock.isClosed) {
            val req = readRequest(input) ?: return
            requests += req
            if (!reachable) { sock.close(); return }
            val stream = req.path.endsWith("/events")
            if (!stream) answering.incrementAndGet()
            val keepOpen = try { route(req, out, sock) } finally { if (!stream) answering.decrementAndGet() }
            if (!keepOpen) return
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8)
            if (b == '\n'.code) return buf.toString(Charsets.UTF_8).trimEnd('\r')
            buf.write(b)
        }
    }

    private fun readRequest(input: InputStream): Req? {
        val line = readLine(input) ?: return null
        if (line.isBlank()) return null
        val (method, target) = line.split(' ').let { it[0] to it[1] }
        val headers = mutableMapOf<String, String>()
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var read = 0
        while (read < len) { val n = input.read(body, read, len - read); if (n < 0) break; read += n }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        return Req(method, path, query, headers, String(body, Charsets.UTF_8))
    }

    private fun respond(out: OutputStream, status: Int, body: JsonElement?, headers: Map<String, String> = emptyMap()) {
        val bytes = (body?.toString() ?: "").toByteArray()
        val sb = StringBuilder("HTTP/1.1 $status ${reason(status)}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n")
        headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        if (clockAheadMs != 0L) sb.append("Date: " + java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(clockAheadMs / 1000)) + "\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray()); out.write(bytes); out.flush()
    }

    private fun reason(code: Int) = when (code) { 200 -> "OK"; 201 -> "Created"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"; 409 -> "Conflict"; 429 -> "Too Many Requests"; 503 -> "Service Unavailable"; else -> "Status" }

    private fun err(message: String, code: String?, type: String = "invalid_request_error") = buildJsonObject {
        put("error", buildJsonObject { put("message", message); put("type", type); put("param", JsonNull); put("code", code?.let { JsonPrimitive(it) } ?: JsonNull) })
    }

    /** Store refusals as `api_server_authority_runs.store_error_response` maps them. */
    private fun refusal(out: OutputStream, reason: String) {
        val status = when (reason) { "invalid_params" -> 400; "runtime_draining", "storage_unavailable", "chain_moved" -> 503; else -> 409 }
        respond(out, status, err(reason, reason), if (status == 503) mapOf("Retry-After" to "1") else emptyMap())
    }

    private fun sessionJson(s: Session, listing: Boolean = false) = buildJsonObject {
        put("id", s.id); put("source", s.source); put("ended_at", s.endedAt?.let { JsonPrimitive(it) } ?: JsonNull); put("model", s.model?.let { JsonPrimitive(it) } ?: JsonNull)
        put("title", s.title?.let { JsonPrimitive(it) } ?: JsonNull); put("started_at", s.startedAt)
        put("input_tokens", s.inputTokens); put("output_tokens", s.outputTokens); put("message_count", s.messages.size); if (listing || !activityOnlyInLists) put("last_active", s.lastActive)
        // Hermes: the first user message (`_sql_preview_raw`).
        if (listing) put("preview", (s.messages.firstOrNull { it["role"].str() == "user" }?.get("content").str() ?: "").replace("\n", " ").trim().let { if (it.length > 60) it.take(60) + "..." else it })
        put("pinned", s.pinned); put("archived", s.archived); put("hidden", false)
        s.parentId?.let { put("parent_session_id", it) }; s.endReason?.let { put("end_reason", it) }
        if (listing) s.lineageRootId?.let { put("_lineage_root_id", it) } // `_session_row`: only a listing entry carries it
        put("has_system_prompt", false); put("has_model_config", s.model != null); put("is_internal_child", s.source == "subagent")
    }

    /** Returns true to keep the connection open for another request. */
    private fun route(r: Req, out: OutputStream, sock: Socket): Boolean {
        val p = r.path
        if (p == "/switch/status") {
            if (switchStall) {
                val open = switchOpen.incrementAndGet(); synchronized(switchOpen) { switchMaxOpen = maxOf(switchMaxOpen, open) }
                try {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{".toByteArray()); out.flush()
                    runCatching { while (sock.getInputStream().read() != -1) Unit } // until the phone closes it (or the fake does)
                } finally { switchOpen.decrementAndGet() }
                return false
            }
            switchStatus?.let { respond(out, 200, it) } ?: respond(out, 404, err("not found", null)); return true
        }
        if (p == "/health") { if (healthDelayMs > 0) Thread.sleep(healthDelayMs); respond(out, 200, buildJsonObject { put("status", "ok"); put("platform", "hermes-agent"); put("version", version) }); return true }
        refuseAll?.let { respond(out, it, if (it == 401) err("Invalid API key", "invalid_api_key") else err(drainingCode, drainingCode)); return true }
        if (r.header("authorization") != "Bearer $apiKey") { respond(out, 401, err("Invalid API key", "invalid_api_key")); return true }
        val seg = p.trim('/').split('/')
        when {
            p == "/v1/capabilities" -> respond(out, 200, buildJsonObject {
                put("object", "hermes.api_server.capabilities"); put("platform", "hermes-agent"); put("model", "hermes-agent")
                put("features", buildJsonObject {
                    put("run_submission", true); put("run_unknown_resolution", authority)
                    put("runs_idempotency", buildJsonObject { put("store", "sqlite") })
                })
                put("endpoints", buildJsonObject { put("runs", buildJsonObject { put("method", "POST"); put("path", "/v1/runs") }) })
            })
            p == "/health/detailed" -> respond(out, 200, buildJsonObject { Thread.sleep(detailedDelayMs); put("status", "ok"); put("version", version); put("active_agents", activeAgents); platforms?.let { l -> put("platforms", buildJsonObject { (l + "api_server").distinct().forEach { put(it, buildJsonObject { put("state", "connected") }) } }) }; put("gateway_busy", activeAgents > 0); put("pid", 4711)
                gatewayState?.let { put("gateway_state", it) }
                if (readinessShown) put("readiness", buildJsonObject { put("status", "ok"); put("checks", buildJsonObject { put("background_queues", buildJsonObject {
                    put("status", "ok"); put("active_api_runs", otherApiRuns + runs.values.count { !it.terminal }); put("process_completions", 0); put("active_delegations", activeDelegations.get()) })
                    healthChecks.forEach { (k, v) -> put(k, v) } }) }); onDetailed() })
            p == "/v1/toolsets" -> toolsets?.let { respond(out, 200, buildJsonObject { put("object", "list"); put("platform", "api_server"); put("data", it) }) } ?: respond(out, 500, err("Failed to enumerate toolsets", "server_error"))
            p == "/api/model/options" && modelsFail -> { respond(out, 500, err("Failed to list model options.", "model_options_failed")) }
            p == "/api/model/options" -> {
                if (modelsDelayMs > 0) Thread.sleep(modelsDelayMs)
                val custom = customModelOptions
                if (custom != null) {
                    modelCalls.incrementAndGet()
                    respond(out, 200, custom)
                } else {
                    val list = modelLists[minOf(modelCalls.getAndIncrement(), modelLists.size - 1)]
                    respond(out, 200, buildJsonObject {
                        put("model", "anthropic/claude-sonnet-5-5"); put("provider", modelProvider.first)
                        put("providers", buildJsonArray {
                            add(buildJsonObject {
                                put("slug", modelProvider.first); put("name", modelProvider.second); put("is_current", true); put("authenticated", true); modelApiUrl?.let { put("api_url", it) }; modelLimit?.let { put("limit", it) }; modelUsage?.let { put("usage", it) }
                                put("models", buildJsonArray { list.forEach { add(JsonPrimitive(it)) } })
                                put("capabilities", buildJsonObject {
                                    put("anthropic/claude-sonnet-5-5", buildJsonObject { put("reasoning", true); put("fast", "anthropic/claude-sonnet-5-5" in fastModels) })
                                    put("anthropic/claude-haiku-5-5", buildJsonObject { put("reasoning", false); put("fast", "anthropic/claude-haiku-5-5" in fastModels) })
                                })
                            })
                        })
                    })
                }
            }
            seg.size >= 2 && seg[0] == "api" && seg[1] == "jobs" -> return jobRoute(seg, r, out, sock)
            p == "/v1/skills" && skillsDelayMs > 0 -> { val now = skillsStatus; Thread.sleep(skillsDelayMs); if (now != 200) respond(out, now, err("x", "server_error")) else respond(out, 200, buildJsonObject { put("object", "list"); put("data", buildJsonArray { add(buildJsonObject { put("name", "old-machine") }) }) }) }
            p == "/v1/skills" && skillsStatus != 200 -> respond(out, skillsStatus, err("Failed to enumerate skills", "server_error"))
            p == "/v1/skills" -> respond(out, 200, buildJsonObject {
                put("object", "list")
                put("data", buildJsonArray {
                    skills.forEach { (name, does) -> add(buildJsonObject { put("name", name); put("description", does); put("category", "ops") }) }
                })
            })
            p == "/api/sessions" && r.method == "GET" -> {
                val limit = (r.query["limit"]?.toIntOrNull() ?: 50).coerceAtMost(200) // no more in one answer
                val offset = r.query["offset"]?.toIntOrNull() ?: 0
                val others = r.query["source"] != "api_server"
                if (others && othersFail) { respond(out, 500, err("boom", null)); return true }
                if (offset > 0 && morePagesFail) { respond(out, 500, err("boom", null)); return true }
                // `source` (#159): only the chats started there; without it, all of them.
                val from = r.query["source"]; val children = r.query["include_children"] == "true"; fun wanted(s: Session) = (from == null || ignoresSource || s.source == from) && (children || s.source != "subagent") // #222: without it no helper is listed
                val all = sessions.values.filter { !it.archived && wanted(it) }.sortedByDescending { it.lastActive }
                // v1.0.0 (`list_sessions_rich`): pinned chats have no page of their own, they count as rows of the page like any
                // other; those the page missed (archived ones too) are added after it, on every page.
                val window = all.drop(offset).take(limit)
                val page = window + sessions.values.filter { it.pinned && wanted(it) && it !in window }.sortedByDescending { it.startedAt }
                val body = buildJsonObject {
                    put("object", "list"); put("data", JsonArray(page.map { sessionJson(it, listing = true) })); put("limit", limit); put("offset", offset)
                    put("has_more", page.count { !it.pinned } >= limit) // `windowed`, api_server.py: only rows that aren't pinned
                }
                if (listDelayMs > 0) Thread.sleep(listDelayMs)
                if (others && othersDelayMs > 0) Thread.sleep(othersDelayMs)
                if (offset > 0 && morePagesDelayMs > 0) Thread.sleep(morePagesDelayMs)
                respond(out, 200, body)
            }
            p == "/api/sessions" && r.method == "POST" -> {
                newSessionGate?.await(20, java.util.concurrent.TimeUnit.SECONDS)
                val wanted = r.json()["id"].str()
                if (wanted != null && sessions.containsKey(wanted)) { respond(out, 409, err("Session already exists: $wanted", "session_exists")); return true }
                if (dropSessionPostAfterCreate.getAndUpdate { if (it > 0) it - 1 else it } > 0) { newSession(r.json()["title"].str(), wanted); sock.close(); return false }
                val s = newSession(r.json()["title"].str(), wanted)
                respond(out, 201, buildJsonObject { put("object", "hermes.session"); put("session", sessionJson(s)) })
            }
            seg.size >= 3 && seg[0] == "api" && seg[1] == "sessions" -> {
                val s = sessions[seg[2]]?.takeIf { it.id !in goneSinceListed } ?: run { respond(out, 404, err("Session not found: ${seg[2]}", "session_not_found")); return true }
                if (seg.size == 3 && r.method != "GET") strange404?.let { if (it == "proxy") proxy(out, 404) else respond(out, 404, err("Not found", it)); return true }
                when {
                    seg.size == 3 && r.method == "GET" -> { if (sessionDelayMs > 0) Thread.sleep(sessionDelayMs); if (sessionGetMisses.getAndUpdate { if (it > 0) it - 1 else it } > 0) { respond(out, 404, err("Session not found: ${seg[2]}", "session_not_found")); return true }; if (sessionGetDropsReply.getAndUpdate { if (it > 0) it - 1 else it } > 0) { sock.close(); return false }; respond(out, 200, buildJsonObject { put("object", "hermes.session"); put("session", sessionJson(s)) }) }
                    seg.size == 3 && r.method == "PATCH" -> {
                        if (patchDelayMs > 0) Thread.sleep(patchDelayMs)
                        val b = r.json()
                        b["title"]?.str()?.trim()?.takeIf { t -> t.isNotEmpty() }?.let { t -> sessions.values.firstOrNull { it !== s && it.title == t }?.let { other -> respond(out, 400, err("Title '$t' is already in use by session ${other.id}", "invalid_title")); return true } }
                        b["title"]?.let { s.title = it.str()?.trim()?.ifEmpty { null } }
                        b["pinned"]?.let { s.pinned = it.str() == "true" }
                        b["archived"]?.let { s.archived = it.str() == "true" }
                        respond(out, 200, buildJsonObject { put("object", "hermes.session"); put("session", sessionJson(s)) })
                    }
                    seg.size == 3 && r.method == "DELETE" -> {
                        if (runs.values.any { it.sessionId == s.id && !it.terminal }) respond(out, 409, err("Session has an active turn", "session_active_turn"))
                        else if (deleteNothing) respond(out, 200, buildJsonObject { put("object", "hermes.session.deleted"); put("id", s.id); put("deleted", false) })
                        else { sessions.remove(s.id); if (deleteDelayMs > 0) Thread.sleep(deleteDelayMs); respond(out, 200, buildJsonObject { put("object", "hermes.session.deleted"); put("id", s.id); put("deleted", true) }) }
                    }
                    seg.getOrNull(3) == "messages" -> {
                        if (messagesFail || olderFail && (r.query["offset"]?.toIntOrNull() ?: 0) > 0) { respond(out, 500, err("boom", null)); return true }
                        if (messagesDelayMs > 0) Thread.sleep(messagesDelayMs)
                        messagesHeld.getAndSet(null)?.await(20, java.util.concurrent.TimeUnit.SECONDS)
                        val limit = (r.query["limit"]?.toIntOrNull() ?: 500).coerceAtMost(500)
                        val offset = r.query["offset"]?.toIntOrNull() ?: 0
                        if (offset > 0) olderHeld.getAndSet(null)?.await(20, java.util.concurrent.TimeUnit.SECONDS)
                        val latest = r.query["order"] == "latest"
                        // #56: a compaction's summarised rows come before the live ones in the display view only.
                        val all = if (r.query["include_compacted"] == "true") s.compacted.toList() + s.messages.toList() else s.messages.toList()
                        seg.getOrNull(4)?.let { one -> // #222: one row, whole; also a summarised one, without asking for those
                            val m = (s.compacted + s.messages).firstOrNull { it["id"].str() == one } ?: run { respond(out, 404, err("Message not found: $one", "message_not_found")); return true }
                            respond(out, 200, buildJsonObject { put("object", "hermes.session.message"); put("data", m) }); return true
                        }
                        val page = (if (latest) all.dropLast(offset).takeLast(limit) else all.drop(offset).take(limit)).map { m -> r.query["tool_preview_chars"]?.toIntOrNull()?.let { m.shortened(it) } ?: m }
                        respond(out, 200, buildJsonObject {
                            put("object", "list"); put("session_id", s.id); put("data", JsonArray(page))
                            put("pagination", buildJsonObject { put("limit", limit); put("offset", offset); put("order", if (latest) "latest" else "oldest"); put("returned", page.size) })
                        })
                    }
                    seg.getOrNull(3) == "model" -> {
                        val b = r.json()
                        val model = b["model"].str()
                        if (model.isNullOrBlank()) respond(out, 400, err("require_model_lock was set but no model/provider was provided", "missing_model"))
                        else if (!onLock(model)) respond(out, 500, err("Could not persist the requested session model lock", "model_lock_persistence_failed"))
                        else {
                            s.model = model
                            respond(out, 200, buildJsonObject {
                                put("object", "hermes.session.model_lock"); put("session_id", s.id)
                                put("runtime", buildJsonObject { put("provider", b["provider"].str() ?: ""); put("model", model); put("route_source", "raw_request"); put("model_lock", "accepted") })
                            })
                        }
                    }
                    seg.getOrNull(3) == "fork" -> { // v1.0.0 `_handle_fork_session`: the id asked for, 409 on a second one; the original ends "branched"
                        val wanted = r.json()["id"].str()?.takeIf { !forkIgnoresId }
                        if (wanted != null && (sessions.containsKey(wanted) || forkConflicts.getAndUpdate { if (it > 0) it - 1 else it } > 0)) { respond(out, 409, err("Session already exists: $wanted", "session_exists")); return true }
                        val f = newSession((s.title ?: "fork") + " #2", wanted)
                        f.parentId = s.id; f.lastActive = s.lastActive // the messages keep their times (`replace_transcript`), and the list goes by the last of them (`_sql_freshest_of`)
                        if (s.endedAt == null) { s.endReason = "branched"; s.endedAt = System.currentTimeMillis() / 1000.0 } // `end_session`: only a chat still open; the first end wins
                        s.messages.forEach { f.messages += it }
                        if (forkDropsReply.getAndUpdate { if (it > 0) it - 1 else it } > 0) { if (looksLostAfterFork > 0) sessionGetDropsReply.set(looksLostAfterFork); sock.close(); return false }
                        respond(out, 201, buildJsonObject { put("object", "hermes.session"); put("session", sessionJson(f)) })
                    }
                    else -> respond(out, 404, err("not found", null))
                }
            }
            p == "/v1/runs" && r.method == "POST" -> {
                if (runPostDelayMs > 0) Thread.sleep(runPostDelayMs)
                if (runPost429.getAndUpdate { if (it > 0) it - 1 else it } > 0) {
                    respond(out, 429, err("Too many concurrent runs (max 1)", "rate_limit_exceeded", "rate_limit_error"), mapOf("Retry-After" to "30")); return true
                }
                if (runPost503.getAndUpdate { if (it > 0) it - 1 else it } > 0) {
                    respond(out, 503, err(drainingCode, drainingCode), mapOf("Retry-After" to retryAfterS.toString())); return true
                }
                val key = r.header("idempotency-key")
                val existing = key?.let { idem[it] }
                if (existing != null && idemBody[key] != r.json()) { respond(out, 409, err("Idempotency-Key was already used with a different request payload", "idempotency_key_conflict")); return true }
                if (existing != null) {
                    respond(out, 202, buildJsonObject { put("run_id", existing); put("status", runs[existing]!!.status); put("replayed", true) }, mapOf("Idempotency-Replayed" to "true"))
                    return true
                }
                val b = r.json()
                val sid = b["session_id"].str() ?: run { respond(out, 400, err("missing session", null)); return true }
                val s = sessions[sid] ?: run { respond(out, 404, err("Session not found", "session_not_found")); return true }
                // As staged (attachments-proof): a list is one user item with parts; what is refused is refused before anything is admitted.
                val parts = (b["input"] as? JsonArray)?.let { l -> ((l.lastOrNull() as? JsonObject)?.get("content") as? JsonArray)?.map { it as JsonObject } ?: run { respond(out, 400, err("bad input", null)); return true } }
                val urls = parts.orEmpty().filter { it["type"].str() == "image_url" }.map { (it["image_url"] as? JsonObject)?.get("url").str().orEmpty() }
                if (r.body.length > 10_000_000) { respond(out, 413, err("Request body too large.", "body_too_large")); return true }
                if (urls.size > 10 || urls.any { !Regex("data:image/(jpeg|png|gif|webp);base64,[A-Za-z0-9+/]+=*").matches(it) }) { respond(out, 400, err("invalid_params", "invalid_params")); return true }
                val input = b["input"].str() ?: parts?.filter { it["type"].str() == "text" }?.joinToString("\n") { it["text"].str().orEmpty() } ?: ""
                val id = "run_" + ids.getAndIncrement().toString().padStart(6, '0') + "0000000000000000000000"
                val run = Run(id, sid, input)
                run.pictures = urls.map { java.util.Base64.getDecoder().decode(it.substringAfter(",")) }; run.asList = parts != null
                run.waiting += s.left; s.left.clear()
                runs[id] = run // whole before a test can see it
                if (key != null) { idem[key] = id; idemBody[key] = r.json() }
                if (persistRunUserMessage(run)) s.addMessage(msg("user", input + (if (urls.isEmpty()) "" else "\n") + run.pictures.joinToString("") { "\n" + pictureHint(it) } + "\n[screenshot]".repeat(urls.size), if (questionsMarked) buildJsonObject { put("display_kind", "internal_notification") } else JsonObject(emptyMap())))
                onRunStarted(run)
                while (runRepliesHeld && running) Thread.sleep(50)
                answerAfterAdmit.getAndSet(null)?.let { proxy(out, it); return true }
                if (dropRunPostAfterAdmit.getAndUpdate { if (it > 0) it - 1 else it } > 0) { sock.close(); return false }
                respond(out, 202, buildJsonObject { put("run_id", id); put("status", "started"); put("replayed", false) })
            }
            seg.size >= 3 && seg[0] == "v1" && seg[1] == "runs" -> {
                val run = runs[seg[2]] ?: run { respond(out, 404, err("Run not found: ${seg[2]}", "run_not_found")); return true }
                when (seg.getOrNull(3)) {
                    null -> when (run.statusReplies.poll()) { "proxy" -> proxy(out, 404); "gone" -> respond(out, 404, err("Run not found: ${run.id}", "run_not_found")); else -> if (run.statusGone || replayedRunIsGone) respond(out, 404, err("Run not found: ${run.id}", "run_not_found")) else run.statusJson().let { j -> run.statusHeld.getAndSet(null)?.await(10, java.util.concurrent.TimeUnit.SECONDS); respond(out, 200, j) } }
                    "events" -> { stream(run, r, out, sock); return false }
                    "approval", "clarify" -> {
                        approvalStatus.getAndSet(null)?.let { proxy(out, it); return true }
                        if (respondDelayMs > 0) Thread.sleep(respondDelayMs)
                        respondHeld.getAndSet(null)?.await(60, java.util.concurrent.TimeUnit.SECONDS)
                        if (failResponds.getAndUpdate { if (it > 0) it - 1 else it } > 0) { refusal(out, "storage_unavailable"); return true }
                        val kind = seg[3]
                        val field = if (kind == "approval") "choice" else "answer"
                        val b = r.json()
                        if (b.keys != setOf("request_id", "execution_generation", field)) { refusal(out, "invalid_params"); return true }
                        val gen = (b["execution_generation"] as? JsonPrimitive)?.content?.toIntOrNull()
                        if (run.terminal || gen != run.generation) { refusal(out, "stale_generation"); return true }
                        val pid = b["request_id"].str()
                        val prompt = run.pending.firstOrNull { it["prompt_id"].str() == pid && it["kind"].str() == kind }
                            ?: run { refusal(out, "approval_not_pending"); return true }
                        if (kind == "approval" && b["choice"].str() !in (prompt["choices"] as JsonArray).map { it.str() }) { refusal(out, "invalid_params"); return true }
                        if (alreadyResolved.get()) { run.pending.remove(prompt); respond(out, 200, buildJsonObject { put("run_id", run.id); put("status", "already_resolved"); put("prompt_id", pid) }); return true }
                        answers += Triple(run.id, pid!!, b[field].str()!!)
                        run.settle(pid)
                        if (respondReplyDelayMs > 0) Thread.sleep(respondReplyDelayMs)
                        respond(out, 200, buildJsonObject { put("run_id", run.id); put("status", "resolved"); put("prompt_id", pid) })
                    }
                    "steer" -> {
                        if (steerDelayMs > 0) Thread.sleep(steerDelayMs)
                        if (run.status != "running" || !run.steerOpen) respond(out, 409, err("Run is not currently accepting steer input: ${run.id}", "run_not_accepting_steer"))
                        else {
                            steers += r.json()["input"].str() ?: ""
                            synchronized(run.waiting) { run.waiting += r.json()["input"].str().orEmpty().trim() }
                            run.emit("run.steered", buildJsonObject { put("accepted", true) })
                            steerHeld.getAndSet(null)?.await(30, java.util.concurrent.TimeUnit.SECONDS)
                            steerAfterAccept.getAndSet(null)?.let { proxy(out, it); return true }
                            if (dropSteerAfterAccept.getAndUpdate { if (it > 0) it - 1 else it } > 0) { sock.close(); return false }
                            respond(out, 200, buildJsonObject { put("object", "hermes.run.steer"); put("run_id", run.id); put("accepted", true) })
                        }
                    }
                    "stop" -> {
                        (stopAnswers.poll() ?: stopAlways)?.let { if (it == 503) refusal(out, "storage_unavailable") else proxy(out, it); return true }
                        if (stopNotFound.getAndUpdate { if (it > 0) it - 1 else it } > 0) { refusal(out, "not_found"); return true }
                        if (run.status == "unknown") { refusal(out, "unknown_execution"); return true }
                        if (run.terminal) { respond(out, 200, run.statusJson()); return true }
                        respond(out, 200, buildJsonObject { put("run_id", run.id); put("status", "stopping"); put("admission_id", run.admissionId) })
                        if (!ignoreStop) thread { Thread.sleep(stopTakesMs); run.finish("cancelled", output = "", usage = null, transcript = emptyList()) }
                    }
                    "resolve-unknown" -> {
                        if (closeRefused.getAndUpdate { if (it > 0) it - 1 else it } > 0) { respond(out, 503, err("try again", null)); return true }
                        val b = r.json()
                        if (b.keys != setOf("admission_id", "execution_generation")) { refusal(out, "invalid_params"); return true }
                        if (b["admission_id"].str() != run.admissionId) { refusal(out, "not_found"); return true }
                        resolved += run.id
                        run.status = resolvedAs; run.terminal = true
                        respond(out, 200, buildJsonObject { put("run_id", run.id); put("status", "resolved"); put("admission_id", run.admissionId) })
                    }
                    else -> respond(out, 404, err("not found", null))
                }
            }
            else -> respond(out, 404, err("not found", null))
        }
        return true
    }

    val answers = CopyOnWriteArrayList<Triple<String, String, String>>()
    val steers = CopyOnWriteArrayList<String>()
    val resolved = CopyOnWriteArrayList<String>()

    /** `_handle_run_events`: attach(last_seq), replay with truncation notice, then live frames + keepalives. */
    private fun stream(run: Run, r: Req, out: OutputStream, sock: Socket) {
        if (run.streamGone) { respond(out, 404, err("Run not found: ${run.id}", "run_not_found")); return }
        val raw = r.header("last-event-id") ?: r.query["last_seq"]
        var last = raw?.trim()?.toIntOrNull()?.coerceAtLeast(-1) ?: -1
        val date = "Date: " + java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(clockAheadMs / 1000)) // aiohttp dates every answer
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\n$date\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(": open\n\n".toByteArray()); out.flush()
        val dropAfter = dropStreamAfterFrames.getAndSet(-1)
        var frames = 0
        var first = true
        while (running && !sock.isClosed) {
            val batch: List<Pair<Int, JsonObject?>>
            synchronized(run.lock) {
                if (run.backlog.none { it.first > last }) run.lock.wait(200)
                batch = run.backlog.filter { it.first > last }
            }
            if (first) {
                first = false
                val oldest = run.backlog.firstOrNull()?.first
                if (oldest != null && oldest > last + 1) {
                    val t = buildJsonObject {
                        put("event", "replay.truncated"); put("run_id", run.id); put("timestamp", System.currentTimeMillis() / 1000.0)
                        put("oldest_retained_seq", oldest); if (raw != null) put("requested_seq", last)
                    }
                    out.write("data: $t\n\n".toByteArray())
                }
            }
            if (batch.isEmpty()) { out.write(": keepalive\n\n".toByteArray()); out.flush(); continue }
            for ((seq, ev) in batch) {
                if (ev == null) { out.write(": stream closed\n\n".toByteArray()); out.flush(); return }
                val payload = buildJsonObject { ev.forEach { (k, v) -> put(k, v) }; put("seq", seq) }
                out.write("id: $seq\ndata: $payload\n\n".toByteArray()); out.flush()
                last = seq
                frames++
                if (dropAfter >= 0 && frames >= dropAfter) { sock.close(); return }
            }
        }
    }
}

fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

/** How a row of Hermes v1.0.0 names a picture it was sent (`gateway/session_api_media.py`): by the sha256 of its bytes. */
fun pictureHint(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.let { "[Image attached at: /srv/hermes/cache/documents/native-inputs/$it/api_${it.take(32)}.jpg]" }

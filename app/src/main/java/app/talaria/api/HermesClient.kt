package app.talaria.api

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why a call failed, in the buckets the UI cares about (§7.11). Never shown raw. */
class ApiException(
    val kind: Kind,
    val status: Int = 0,
    val code: String? = null,
    val retryAfterS: Long? = null,
    /** What the agent itself said, if anything. Untrusted. */
    val said: String? = null,
    cause: Throwable? = null,
) : IOException(said ?: "$kind $status $code", cause) {
    enum class Kind { Network, Unauthorized, NotFound, Conflict, RateLimited, Unavailable, BadRequest, Server }

    /** Hermes's own answer: its JSON error was in it. Something in between can send the same number. */
    val fromAgent: Boolean get() = said != null && status != 0

    /** Hermes's own word that it has no such chat. Any other 404 can be about something else, or come from something in between. */
    val noSuchChat: Boolean get() = kind == Kind.NotFound && fromAgent && code == "session_not_found"

    /** The phone's key store wouldn't give the saved key: nothing was asked, and it may work a moment later. */
    val keyUnreadable: Boolean get() = code == KEY_UNREADABLE

    companion object { const val KEY_UNREADABLE = "key_unreadable" }

}

/**
 * One configured Hermes agent. Every URL is built from [baseUrl] (which may carry `/p/<profile>`),
 * and every request except `/health` carries the agent's bearer key.
 */
class HermesClient(
    val baseUrl: HttpUrl,
    private val key: () -> String?,
    private val http: OkHttpClient,
    /** #203: called (on any thread) after every good answer to a request that carried the key. */
    private val onAnswer: (HermesClient) -> Unit = {},
) {
    // Streams get their own dispatcher: each open stream holds an async slot for its whole life, and the
    // shared default (5 per host) would otherwise starve Stop, approvals and chat requests.
    private val onceHttp = http.newBuilder().retryOnConnectionFailure(false).build()
    private val sseHttp: OkHttpClient = http.newBuilder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 32 })
        .readTimeout(45, TimeUnit.SECONDS) // the server sends a keepalive every 10 s
        .retryOnConnectionFailure(true) // a GET may safely retry on a pooled connection that died
        .build()

    /** After the network drops, idle pooled sockets are dead: close them so the reconnect opens a fresh one. */
    fun evictIdleConnections() { runCatching { http.connectionPool.evictAll() } }

    private fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl {
        val b = baseUrl.newBuilder().addPathSegments(path.trimStart('/'))
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v.toString()) }
        return b.build()
    }

    /** A key with characters HTTP headers can't carry would crash OkHttp: report it as a rejected key instead. */
    private inline fun build(make: () -> Request): Request = try { make() } catch (e: IllegalArgumentException) {
        throw ApiException(ApiException.Kind.Unauthorized, said = "key has characters that can't be sent", cause = e)
    }

    private fun req(url: HttpUrl, auth: Boolean = true): Request.Builder =
        Request.Builder().url(url).header("Accept", "application/json").apply {
            if (auth) key()?.let { header("Authorization", "Bearer $it") }
        }

    /** All network I/O, key lookup, body reading and JSON decoding run off the main thread. */
    private suspend fun execute(request: Request, client: OkHttpClient = http): Pair<String, Response> = withContext(Dispatchers.IO) {
        executeIo(request, client)
    }

    /** How far the agent's clock is ahead of the phone's, if by more than half a minute. From its own answers. */
    @Volatile private var aheadMs = 0L

    /** A body of at most [MAX_BODY]: a wrong address that serves a huge file, or a broken agent, can't fill the phone's memory. */
    private fun limited(b: okhttp3.ResponseBody): String {
        val tooBig = ApiException(ApiException.Kind.Server, said = "The answer was too large (more than ${MAX_BODY / 1_000_000} MB).")
        if (b.contentLength() > MAX_BODY) throw tooBig // said so up front: not read at all
        val src = b.source()
        if (src.request(MAX_BODY + 1)) throw tooBig
        return src.buffer.readUtf8()
    }

    private suspend fun executeIo(request: Request, client: OkHttpClient): Pair<String, Response> {
        val call = client.newCall(request)
        val response = try {
            call.await()
        } catch (e: IOException) {
            throw (e as? ApiException) ?: ApiException(ApiException.Kind.Network, cause = e)
        }
        val body = response.use { r -> runCatching { limited(r.body) }.getOrElse { throw (it as? ApiException) ?: ApiException(ApiException.Kind.Network, cause = it) } }
        // Seconds of difference are nothing; minutes would make a task miss its own rows. Never measured by now: a long answer can take minutes to read.
        response.headers.getDate("Date")?.let { d ->
            // The phone's own clock can be set back or forward in between.
            val sent = response.sentRequestAtMillis; val came = response.receivedResponseAtMillis
            aheadMs = if (d.time in minOf(sent, came) - 30_000..maxOf(sent, came) + 30_000) 0 else d.time - came
        }
        if (!response.isSuccessful) throw errorFor(response, body)
        return body to response
    }

    private suspend inline fun <reified T> get(url: HttpUrl, auth: Boolean = true): T = withContext(Dispatchers.IO) {
        val (body, _) = execute(build { req(url, auth).get().build() })
        decode<T>(body).also { if (auth && body.isNotBlank()) onAnswer(this@HermesClient) }
    }

    private suspend inline fun <reified T> send(method: String, url: HttpUrl, body: JsonElement?, headers: Map<String, String> = emptyMap()): Pair<T, Response> = withContext(Dispatchers.IO) {
        // A one-shot body: no repeat by the HTTP layer (dead connection, 408, 503). What may be repeated is repeated by the caller, with its key.
        val text0 = body?.toString() ?: "{}"
        val rb = if (method == "POST") OnceBody(text0) else text0.toRequestBody(JSON)
        val request = build {
            val builder = req(url).method(method, if (method == "DELETE" && body == null) null else rb)
            headers.forEach { (k, v) -> builder.header(k, v) }
            builder.build()
        }
        val (text, response) = if (method == "POST") execute(request, onceHttp) else execute(request)
        decode<T>(text).also { if (text.isNotBlank()) onAnswer(this@HermesClient) } to response
    }

    private inline fun <reified T> decode(body: String): T = try {
        if (T::class == JsonObject::class) (HermesJson.parseToJsonElement(body.ifBlank { "{}" }).jsonObject as T)
        else HermesJson.decodeFromString(body)
    } catch (e: Exception) {
        throw ApiException(ApiException.Kind.Server, said = "Unexpected response", cause = e)
    }

    // ---- reachability ----
    suspend fun health(): Health = get(url("health"), auth = false)
    suspend fun healthDetailed(): HealthDetailed = get(url("health/detailed"))
    suspend fun toolsets(): ToolsetPage = get(url("v1/toolsets"))
    suspend fun capabilities(): Capabilities = get(url("v1/capabilities"))

    // ---- sessions ----
    /** [source]: where the chats were started; the app's own (and any other API client's) are `api_server`. Null: of every kind. */
    suspend fun listSessions(offset: Int, limit: Int = 30, source: String? = "api_server"): SessionPage =
        get(url("api/sessions", "limit" to limit, "offset" to offset, "source" to source))

    /** #222: the newest helpers, of every chat; without `include_children` Hermes lists none. Their times are the phone's, as the messages' are. */
    suspend fun helpers(limit: Int): List<SessionDto> =
        get<SessionPage>(url("api/sessions", "source" to "subagent", "include_children" to true, "limit" to limit)).data.map(::byPhone)

    /** #222: one helper, the same way. */
    suspend fun helper(id: String): SessionDto = byPhone(getSession(id))

    private fun byPhone(s: SessionDto): SessionDto { val a = aheadMs / 1000.0; return if (a == 0.0) s else s.copy(started_at = s.started_at?.minus(a), ended_at = s.ended_at?.minus(a), last_active = s.last_active?.minus(a)) }

    /** #222: one message, whole. */
    suspend fun message(id: String, message: String): MessageDto = get<MessageEnvelope>(url("api/sessions/${enc(id)}/messages/${enc(message)}")).data.withoutPictureData()

    suspend fun getSession(id: String): SessionDto = get<SessionEnvelope>(url("api/sessions/${enc(id)}")).session

    /** [id] is chosen by the app so a retry after a lost reply can't create a second chat (409 = it exists). */
    suspend fun createSession(id: String? = null, title: String? = null): SessionDto =
        send<SessionEnvelope>("POST", url("api/sessions"), buildJsonObject {
            if (id != null) put("id", id)
            if (title != null) put("title", title)
        }).first.session

    suspend fun patchSession(id: String, title: String? = null, pinned: Boolean? = null, unread: Boolean? = null, archived: Boolean? = null): SessionDto =
        send<SessionEnvelope>("PATCH", url("api/sessions/${enc(id)}"), buildJsonObject {
            title?.let { put("title", it) }
            pinned?.let { put("pinned", it) }
            unread?.let { put("unread", it) }
            archived?.let { put("archived", it) }
        }).first.session

    /** True only if Hermes says it removed the chat: it can answer 200 with `deleted: false`. */
    suspend fun deleteSession(id: String): Boolean =
        send<JsonObject>("DELETE", url("api/sessions/${enc(id)}"), null).first.bool("deleted") == true

    /** [forkId] is chosen by the app, as for [createSession]: a lost answer can be looked up by it, and a repeat is a 409. */
    suspend fun forkSession(id: String, forkId: String): SessionDto =
        send<SessionEnvelope>("POST", url("api/sessions/${enc(id)}/fork"), buildJsonObject { put("id", forkId) }).first.session

    /** Newest-first paging (`order=latest`); each page still comes back in chronological order. */
    /** Times are the phone's, whatever the agent's clock says. */
    /** [includeCompacted]: Hermes's "display" view, with the rows a compaction summarised (#56); its offsets are its own. */
    suspend fun messages(id: String, limit: Int = 30, offsetFromNewest: Int = 0, includeCompacted: Boolean = false, /** #223: long step results cut to so many characters: only the messages are looked at. */ toolPreviewChars: Int? = null): MessagePage {
        val page = get<MessagePage>(url("api/sessions/${enc(id)}/messages", "order" to "latest", "limit" to limit, "offset" to offsetFromNewest,
            "include_compacted" to if (includeCompacted) "true" else null, "tool_preview_chars" to toolPreviewChars))
        val ahead = aheadMs
        return page.copy(data = page.data.map { m -> m.withoutPictureData().let { if (ahead == 0L) it else it.copy(timestamp = it.timestamp?.minus(ahead / 1000.0)) } })
    }

    // ---- models / skills ----
    suspend fun modelOptions(refresh: Boolean = false): ModelOptions =
        get(url("api/model/options", "refresh" to if (refresh) 1 else null))

    /**
     * #142: the model switcher's status, from the agent's own address (AtomGPU forwards `/switch/status` to it). Without the
     * agent's key: it isn't Hermes. Not through [execute], whose clock check is for Hermes's own answers. Throws on anything but 200.
     */
    suspend fun switchStatus(): SwitchStatus {
        // Review r1: the body is read inside the call, so cancelling the coroutine cancels the call (closing its socket) even
        // mid-body; and the whole call, body included, has a short limit, so a stalled or trickling answer can't hold it.
        val call = switchHttp.newCall(Request.Builder().url(switchStatusUrl(baseUrl)).get().build())
        val body = suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(ApiException(ApiException.Kind.Network, cause = e)) }
                override fun onResponse(call: Call, response: Response) {
                    val read = response.use { r ->
                        if (!r.isSuccessful) Result.failure(ApiException(if (r.code == 404) ApiException.Kind.NotFound else ApiException.Kind.Server))
                        else runCatching { limited(r.body) }.recoverCatching { throw if (it is ApiException) it else ApiException(ApiException.Kind.Network, cause = it) }
                    }
                    if (cont.isActive) read.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
                }
            })
        }
        return withContext(Dispatchers.Default) { decode<SwitchStatus>(body) }
    }

    /** #142 review r1: the switcher's small status answer, whole call (body included) within [SWITCH_CALL_TIMEOUT_MS]. */
    private val switchHttp: OkHttpClient by lazy { http.newBuilder().callTimeout(SWITCH_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS).build() }

    suspend fun lockModel(sessionId: String, model: String, provider: String?, modelOptions: JsonObject?) {
        send<JsonObject>("POST", url("api/sessions/${enc(sessionId)}/model"), buildJsonObject {
            put("model", model)
            provider?.takeIf { it.isNotBlank() }?.let { put("provider", it) }
            modelOptions?.let { put("model_options", it) }
        })
    }

    suspend fun skills(): List<Skill> = get<SkillList>(url("v1/skills")).data

    // ---- scheduled jobs ----
    /** Every job, paused and finished ones too. A reply without a `jobs` list is an error, never "no jobs". */
    suspend fun jobs(): List<JsonObject> {
        val o = get<JsonObject>(url("api/jobs", "include_disabled" to true))
        val list = o["jobs"] as? kotlinx.serialization.json.JsonArray ?: throw ApiException(ApiException.Kind.Server, said = "Unexpected response")
        return list.map { it as? JsonObject ?: throw ApiException(ApiException.Kind.Server, said = "Unexpected response") }
    }

    /** `pause`, `resume` or `run`. Posted at most once: no retry on a dead connection, 408 or 503 (a one-shot body). */
    /** [note]: for a run only, words for that one run (Hermes keeps it as `manual_run_prompt` until it fires). */
    suspend fun jobAction(id: String, action: String, note: String? = null) = withContext(Dispatchers.IO) {
        require(action in setOf("pause", "resume", "run"))
        require(note == null || action == "run")
        val body = note?.let { HermesJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.buildJsonObject { put("prompt", kotlinx.serialization.json.JsonPrimitive(it)) }) } ?: "{}"
        val request = build { req(url("api/jobs/${enc(id)}/$action")).post(OnceBody(body)).build() }
        execute(request, onceHttp)
        Unit
    }

    /** #159: each sent at most once, as [jobAction]: also a DELETE carries a one-shot body, or the HTTP layer would repeat it after a 503. */
    suspend fun createJob(body: JsonObject) = jobWrite("POST", url("api/jobs"), body.toString())
    suspend fun updateJob(id: String, body: JsonObject) = jobWrite("PATCH", url("api/jobs/${enc(id)}"), body.toString())
    suspend fun deleteJob(id: String) = jobWrite("DELETE", url("api/jobs/${enc(id)}"), "{}")
    private suspend fun jobWrite(method: String, url: HttpUrl, body: String) = withContext(Dispatchers.IO) {
        execute(build { req(url).method(method, OnceBody(body)).build() }, onceHttp)
        Unit
    }

    // ---- runs ----
    data class Started(val accepted: RunAccepted, val replayed: Boolean)

    suspend fun startRun(
        input: JsonElement, sessionId: String, idempotencyKey: String,
        model: String? = null, provider: String? = null, modelOptions: JsonObject? = null,
        instructions: String? = null,
    ): Started {
        val body = runRequestBody(input, sessionId, model, provider, modelOptions, instructions)
        val (accepted, response) = send<RunAccepted>("POST", url("v1/runs"), body, mapOf("Idempotency-Key" to idempotencyKey))
        val replayed = response.header("Idempotency-Replayed") == "true" || accepted.replayed
        return Started(accepted, replayed)
    }

    /** When it ended (#221) is told by the phone's clock, as the messages' times are. */
    suspend fun runStatus(runId: String): RunStatus =
        get<RunStatus>(url("v1/runs/${enc(runId)}")).let { s -> s.copy(updated_at = s.updated_at?.minus(aheadMs / 1000.0)) }

    suspend fun stop(runId: String): JsonObject = send<JsonObject>("POST", url("v1/runs/${enc(runId)}/stop"), JsonObject(emptyMap())).first

    suspend fun approve(runId: String, prompt: Prompt, choice: String): JsonObject =
        send<JsonObject>("POST", url("v1/runs/${enc(runId)}/approval"), approvalBody(prompt, choice)).first

    suspend fun clarify(runId: String, prompt: Prompt, answer: String): JsonObject =
        send<JsonObject>("POST", url("v1/runs/${enc(runId)}/clarify"), clarifyBody(prompt, answer)).first

    suspend fun steer(runId: String, text: String): JsonObject =
        send<JsonObject>("POST", url("v1/runs/${enc(runId)}/steer"), buildJsonObject { put("input", text) }).first

    suspend fun resolveUnknown(runId: String, admissionId: String, generation: Int): JsonObject =
        send<JsonObject>("POST", url("v1/runs/${enc(runId)}/resolve-unknown"), buildJsonObject {
            put("admission_id", admissionId)
            put("execution_generation", generation)
        }).first

    /**
     * Opens the run's event stream. `Last-Event-ID` resumes after [lastSeq]; the server replays
     * from its 1,000-event backlog. Close the returned [EventSource] to detach.
     */
    fun openEvents(runId: String, lastSeq: Int, listener: EventSourceListener): EventSource {
        val request = build {
            req(url("v1/runs/${enc(runId)}/events")).header("Accept", "text/event-stream").apply {
                if (lastSeq >= 0) header("Last-Event-ID", lastSeq.toString())
            }.build()
        }
        return EventSources.createFactory(sseHttp).newEventSource(request, listener)
    }

    private class OnceBody(text: String) : okhttp3.RequestBody() {
        private val bytes = text.toByteArray()
        override fun contentType() = JSON
        override fun contentLength() = bytes.size.toLong()
        override fun isOneShot() = true
        override fun writeTo(sink: okio.BufferedSink) { sink.write(bytes) }
    }

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        /** The largest answer read (a page of history with long tool outputs is a few MB). */
        const val MAX_BODY = 32L * 1_000_000

        /** Ids go into URL paths: refuse anything that could change the path (e.g. "/" or ".."). */
        private fun enc(segment: String): String {
            if (segment.isEmpty() || segment == "." || segment == ".." || segment.any { it == '/' || it == '\\' || it == '?' || it == '#' || it.isWhitespace() })
                throw ApiException(ApiException.Kind.BadRequest, said = "bad id")
            return segment
        }

        /** API keys are printable ASCII; pasted keys sometimes carry invisible or "smart" characters. */
        fun keyLooksValid(key: String): Boolean = key.isNotEmpty() && key.all { it.code in 0x21..0x7e }

        fun parseBaseUrl(raw: String, allowCleartextLocalhost: Boolean): HttpUrl? {
            val trimmed = raw.trim().trimEnd('/')
            val url = trimmed.toHttpUrlOrNull() ?: return null
            if (url.scheme == "http" && !(allowCleartextLocalhost && url.host in LOCAL_HOSTS)) return null
            return url
        }

        val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

        fun runRequestBody(input: JsonElement, sessionId: String, model: String?, provider: String?, modelOptions: JsonObject?, instructions: String? = null) =
            buildJsonObject {
                put("input", input)
                put("session_id", sessionId)
                model?.takeIf { it.isNotBlank() }?.let { put("model", it) }
                provider?.takeIf { it.isNotBlank() }?.let { put("provider", it) }
                modelOptions?.let { put("model_options", it) }
                instructions?.let { put("instructions", it) }
            }

        /** Authority mode accepts exactly `{request_id, execution_generation, choice}`. */
        fun approvalBody(prompt: Prompt, choice: String): JsonObject = buildJsonObject {
            put("request_id", prompt.id)
            if (prompt.generation != null) put("execution_generation", prompt.generation)
            put("choice", choice)
        }

        /** Exactly `{request_id, execution_generation, answer}`. */
        fun clarifyBody(prompt: Prompt, answer: String): JsonObject = buildJsonObject {
            put("request_id", prompt.id)
            if (prompt.generation != null) put("execution_generation", prompt.generation)
            put("answer", answer)
        }

        fun errorFor(response: Response, body: String): ApiException {
            val parsed = runCatching { HermesJson.parseToJsonElement(body).jsonObject }.getOrNull()
            val err = parsed?.get("error")
            val code = (err as? JsonObject)?.str("code") ?: parsed?.str("code")
            val msg = (err as? JsonObject)?.str("message") ?: (err as? JsonPrimitive)?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.content }
            val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
            val kind = when (response.code) {
                401, 403 -> ApiException.Kind.Unauthorized
                404 -> ApiException.Kind.NotFound
                409 -> ApiException.Kind.Conflict
                429 -> ApiException.Kind.RateLimited
                502, 503, 504 -> ApiException.Kind.Unavailable
                in 400..499 -> ApiException.Kind.BadRequest
                else -> ApiException.Kind.Server
            }
            return ApiException(kind, response.code, code, retryAfter, msg)
        }

        /** #142: `/switch/status` at the agent's host, whatever profile path its address carries. */
        /** #142 review r1: the longest a `/switch/status` call may take, answer included. */
        const val SWITCH_CALL_TIMEOUT_MS = 4_000L

        fun switchStatusUrl(base: HttpUrl): HttpUrl = base.newBuilder().encodedPath("/switch/status").query(null).fragment(null).build()

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, r, _ -> r.close() } // cancelled meanwhile: don't leak the connection
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}


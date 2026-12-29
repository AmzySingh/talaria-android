package app.talaria.api

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant

/** One JSON config for everything: unknown keys and odd values never crash the app (§4.2). */
val HermesJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = false
}

/** Epoch seconds that may arrive as a number or an ISO-8601 string. */
object FlexibleEpochSerializer : KSerializer<Double?> {
    override val descriptor = PrimitiveSerialDescriptor("FlexibleEpoch", PrimitiveKind.DOUBLE)
    override fun deserialize(decoder: Decoder): Double? {
        val el = (decoder as? JsonDecoder)?.decodeJsonElement() ?: return decoder.decodeDouble()
        val p = el as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        p.doubleOrNull?.let { return it }
        val s = p.contentOrNull ?: return null
        return runCatching { Instant.parse(s).toEpochMilli() / 1000.0 }.getOrNull()
    }
    override fun serialize(encoder: Encoder, value: Double?) {
        if (value == null) encoder.encodeNull() else encoder.encodeDouble(value)
    }
}

@Serializable
data class Health(val status: String? = null, val platform: String? = null, val version: String? = null)

/** `/health/detailed`, only what the sealed Hermes proved. */
@Serializable
data class HealthDetailed(val version: String? = null, val active_agents: Int? = null, val readiness: JsonObject? = null, val gateway_state: String? = null,
                          /** #159: by name, what this Hermes is connected to ("telegram", "api_server"). */
                          val platforms: JsonElement? = null) {
    /** Live, unlike [active_agents] (a status file app tasks don't update): the tasks Hermes's API is working on now. Null from a Hermes without it. */
    val activeApiRuns: Int? get() = runCatching { ((readiness?.get("checks") as? JsonObject)?.get("background_queues") as? JsonObject)?.get("active_api_runs")?.jsonPrimitive?.intOrNull }.getOrNull()
    /** #222: groups of helpers at work now, in all chats. 0: none works, whatever a helper's own record says (one that was killed stays open for ever). */
    val activeDelegations: Int? get() = runCatching { ((readiness?.get("checks") as? JsonObject)?.get("background_queues") as? JsonObject)?.get("active_delegations")?.jsonPrimitive?.intOrNull }.getOrNull()
}

@Serializable
data class Toolset(val name: String = "", val label: String? = null, val enabled: Boolean = false, val configured: Boolean = true)

@Serializable
data class ToolsetPage(val data: List<Toolset> = emptyList())

@Serializable
data class Capabilities(
    val model: String? = null,
    val features: JsonObject = JsonObject(emptyMap()),
    val endpoints: JsonObject = JsonObject(emptyMap()),
) {
    fun feature(name: String): Boolean =
        (features[name] as? JsonPrimitive)?.booleanOrNull ?: (features[name] is JsonObject)

    fun hasEndpoint(name: String): Boolean = endpoints.containsKey(name)

    /** Session-authority mode: thin live feed, clarify prompts, `unknown` status. */
    val authorityMode: Boolean get() = feature("run_unknown_resolution")
}

@Serializable
data class SessionDto(
    val id: String,
    val source: String? = null,
    val model: String? = null,
    val title: String? = null,
    @Serializable(FlexibleEpochSerializer::class) val started_at: Double? = null,
    @Serializable(FlexibleEpochSerializer::class) val ended_at: Double? = null,
    val end_reason: String? = null,
    val message_count: Int? = null,
    @Serializable(FlexibleEpochSerializer::class) val last_active: Double? = null,
    @kotlinx.serialization.SerialName("preview") val rawPreview: String? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val hidden: Boolean = false,
    val input_tokens: Long? = null,
    val output_tokens: Long? = null,
    val estimated_cost_usd: Double? = null,
    val actual_cost_usd: Double? = null,
    /** Hermes v1.0.0: the chat this one came from: a branch's original, or for a compacted chat the part before it. */
    val parent_session_id: String? = null,
    /** Hermes v1.0.0, listings only: a compacted chat's first part. Set on a row, its [parent_session_id] is that same chat, not a branch. */
    @kotlinx.serialization.SerialName("_lineage_root_id") val lineageRootId: String? = null,
) {
    /** The first message's words, without what Hermes or the app added about attachments (the agent's paths among them). */
    // #159: nor a scheduled job's instructions from Hermes, which a copy of its chat begins with.
    val preview: String? get() = rawPreview?.takeUnless(app.talaria.history.JobWords::instructed)?.let(app.talaria.attach.Parts::short)

    /** Hermes gives [rawPreview] and [lineageRootId] only in its listing: a record from another reply keeps the ones [old] had. */
    fun keepingPreview(old: SessionDto?): SessionDto =
        if (old?.id != id) this else copy(rawPreview = rawPreview ?: old.rawPreview, lineageRootId = lineageRootId ?: old.lineageRootId)
    /** The answer to a rename or a pin, for the row [old] in the list. Some versions of Hermes leave [last_active] out of it: the row keeps its place. */
    fun editing(old: SessionDto): SessionDto = keepingPreview(old).let { if (old.id != id) it else it.copy(last_active = last_active ?: old.last_active) }
    val activityEpoch: Double get() = last_active ?: started_at ?: 0.0
}

@Serializable
data class SessionPage(
    val data: List<SessionDto> = emptyList(),
    val limit: Int = 0,
    val offset: Int = 0,
    val has_more: Boolean = false,
)

@Serializable
data class SessionEnvelope(val session: SessionDto)

@Serializable
data class MessageDto(
    val id: JsonElement? = null,
    val session_id: String? = null,
    val role: String? = null,
    val content: JsonElement? = null,
    val tool_call_id: String? = null,
    val tool_calls: JsonElement? = null,
    val tool_name: String? = null,
    @Serializable(FlexibleEpochSerializer::class) val timestamp: Double? = null,
    val finish_reason: String? = null,
    val reasoning: String? = null,
    val reasoning_content: String? = null,
    val display_kind: String? = null,
    /** #222: a step's result cut short because so many characters were asked for (`tool_preview_chars`), and how long all of it is. */
    val content_truncated: Boolean = false,
    val content_chars: Int? = null,
    /** Phone cache only: the result was shortened from this many characters, and whether the step had failed. */
    val talaria_cut: Int? = null,
    val talaria_failed: Boolean? = null,
    /** READ-8, phone cache only: the exit code (not 0) and the one line of why, which the shortened text no longer has. */
    val talaria_exit: Int? = null,
    val talaria_why: String? = null,
    /** Phone cache only: the pages this step returned, kept because the shortened text no longer has them. */
    val talaria_pages: List<CachedPage>? = null,
) {
    /** The pages a web step returned ([tool] from the call, when the row doesn't name it). Computed once per row. */
    @kotlinx.serialization.Transient private var pagesCache: List<app.talaria.links.Page>? = null
    fun pages(tool: String?): List<app.talaria.links.Page> = pagesCache ?: (
        talaria_pages?.mapNotNull { p -> app.talaria.links.WebAddress.parse(p.url)?.let { app.talaria.links.Page(it, p.title) } }
            ?: app.talaria.links.StepPages.of(tool ?: tool_name, text)
        ).also { if (talaria_pages != null || (tool ?: tool_name) != null) pagesCache = it }

    @kotlinx.serialization.Transient private var changesCache: List<app.talaria.history.FileChange>? = null
    /** #109: a `patch` row's recorded changes, read once per row (a history is read again on every page and merge). */
    fun changes(): List<app.talaria.history.FileChange> = changesCache ?: app.talaria.history.RecordedChanges.of(text).also { changesCache = it }

    /** A `todo_list` row's plan, read once per row. */
    val plan: app.talaria.history.Plan? by lazy { if (tool_name == "todo_list") app.talaria.history.Plan.parse(text) else null }

    /** Computed once per row: results can be 100,000 characters. */
    val step: app.talaria.history.StepSummary by lazy {
        val s = app.talaria.history.StepOutput.summary(text.trim())
        if (talaria_cut != null) s.copy(length = talaria_cut, failed = talaria_failed == true, exit = talaria_exit, why = talaria_why.orEmpty(), nothing = false, unsure = s.unsure && talaria_exit == null && talaria_failed != true) else s
    }

    /** Its tool calls' labels, read once per row: the arguments can hold a whole file. */
    val callLabels: List<String> by lazy { app.talaria.history.Transcript.callLabels(this) }
    val stepCalls: List<app.talaria.history.StepCall> by lazy { app.talaria.history.Transcript.stepCalls(this) }

    /** #222: the same row, marked as one the phone has only the start of: that start still says how the step went. */
    fun markedShort(): MessageDto = if (!content_truncated || talaria_cut != null) this else step.let { copy(talaria_cut = maxOf(content_chars ?: 0, it.length + 1), talaria_failed = it.failed, talaria_exit = it.exit, talaria_why = it.why) }

    /** Stable key for merging pages. Server ids are integers; fall back to role+time. */
    val key: String get() = (id as? JsonPrimitive)?.contentOrNull ?: "${role}@${timestamp}"
    val numericId: Long? get() = (id as? JsonPrimitive)?.longOrNull
    val hidden: Boolean get() = display_kind == "hidden"
    /** Hermes's own line about a task that failed ("Your request was not processed…"): never the reply. */
    val failedTurn: Boolean get() = display_kind == "failed_turn"

    /** Plain text of the content (string, or the text parts of a parts array). */
    val text: String
        get() = when (val c = content) {
            null, is JsonNull -> ""
            is JsonPrimitive -> c.contentOrNull ?: ""
            is JsonArray -> c.joinToString("") { part ->
                val o = part as? JsonObject ?: return@joinToString ""
                (o["text"] as? JsonPrimitive)?.contentOrNull ?: ""
            }
            is JsonObject -> (c["text"] as? JsonPrimitive)?.contentOrNull ?: ""
        }

    val imageCount: Int
        get() = (content as? JsonArray)?.count { part ->
            val t = ((part as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull ?: ""
            t.contains("image")
        } ?: 0

    /**
     * #159: the same row without its pictures, only that they were there ([imageCount]). A row can hold a whole picture as data;
     * nothing in the app shows one, so neither an open chat nor the phone's copy of it may hold one either.
     */
    fun withoutPictureData(): MessageDto = if (content == null || content is JsonPrimitive) this else copy(content = pictureless(content))
}

/** Of a picture part only its type and any words on it. The parts are a list; a step's can also sit in an object (Hermes's `_multimodal`), under `content`. */
private fun pictureless(c: JsonElement): JsonElement = when {
    c is JsonArray -> JsonArray(c.map(::pictureless))
    c !is JsonObject -> c
    (c["type"] as? JsonPrimitive)?.contentOrNull?.contains("image") == true -> JsonObject(c.filter { (k, v) -> (k == "type" || k == "text") && v is JsonPrimitive })
    else -> c["content"]?.let { JsonObject(c + ("content" to pictureless(it))) } ?: c
}

@Serializable
data class CachedPage(val url: String, val title: String? = null)

@Serializable
data class MessagePage(val session_id: String? = null, val data: List<MessageDto> = emptyList())

@Serializable
data class MessageEnvelope(val data: MessageDto)

@Serializable
data class RunAccepted(val run_id: String, val status: String? = null, val replayed: Boolean = false)

@Serializable
data class Usage(
    val input_tokens: Long? = null,
    val output_tokens: Long? = null,
    val total_tokens: Long? = null,
    val cache_read_tokens: Long? = null,
    val cache_write_tokens: Long? = null,
    val cost_usd: Double? = null,
    val estimated_cost_usd: Double? = null,
    val reasoning_tokens: Long? = null,
    val api_calls: Int? = null,
    /** #102: llama-server's own counts, from a Hermes with the timings patch. Read through [timing]: an odd one is ignored, not the usage. */
    val timings: JsonElement? = null,
) {
    val tokens: Long? get() = total_tokens?.takeIf { it > 0 }
        ?: ((input_tokens ?: 0) + (output_tokens ?: 0)).takeIf { it > 0 }
    val cost: Double? get() = cost_usd ?: estimated_cost_usd
    val timing: Timings? get() = (timings as? JsonObject)?.let { o ->
        fun num(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
        Timings(num("prompt_n")?.toLong(), num("prompt_ms"), num("prompt_per_second"), num("predicted_n")?.toLong(), num("predicted_ms"), num("predicted_per_second"), num("cache_n")?.toLong())
    }
}

/** The model server's own speed counts for the turn (llama-server `timings`; over several calls, counts and times are summed). */
@Serializable
data class Timings(
    val prompt_n: Long? = null,
    val prompt_ms: Double? = null,
    val prompt_per_second: Double? = null,
    val predicted_n: Long? = null,
    val predicted_ms: Double? = null,
    val predicted_per_second: Double? = null,
    val cache_n: Long? = null,
)

@Serializable
data class RuntimePair(val provider: String? = null, val model: String? = null)

@Serializable
data class Runtime(
    val provider: String? = null,
    val model: String? = null,
    val route_source: String? = null,
    val requested: RuntimePair? = null,
)

@Serializable
data class RunStatus(
    val run_id: String? = null,
    val status: String? = null,
    val session_id: String? = null,
    val admission_id: String? = null,
    val execution_generation: Int? = null,
    val output: String? = null,
    val error: String? = null,
    val usage: Usage? = null,
    val runtime: Runtime? = null,
    val model: String? = null,
    val pending_controls: List<JsonObject> = emptyList(),
    val pending_steer: JsonElement? = null,
    /** Authority mode while running: the newest open tool's name (absent between tools) and the last progress time. */
    val tool: String? = null,
    @Serializable(FlexibleEpochSerializer::class) val progress_at: Double? = null,
    /** On an end that isn't a clean finish, as on the terminal event (api_server_runs.py `terminal_run_status`). */
    val turn_exit_reason: String? = null,
    /** #221: when [status] was set: on a finished run, when it ended. */
    @Serializable(FlexibleEpochSerializer::class) val updated_at: Double? = null,
)

@Serializable
data class ProviderOption(
    val slug: String = "",
    val name: String? = null,
    val is_current: Boolean = false,
    val authenticated: Boolean = true,
    val models: List<String> = emptyList(),
    val capabilities: Map<String, ModelCaps> = emptyMap(),
    /** Set when the provider's credential pool is rate-limited: `{scope, resets_at}` or `{scope: "models", models: {id: iso}}`. */
    val limit: JsonObject? = null,
    /** #54: how much of the subscription's allowance is spent, per window (Hermes 0.23.5 `usage.windows`, from its cache). */
    val usage: ProviderUsage? = null,
    /** #142: a custom provider's own endpoint (AtomGPU's model switcher). Its presence is what makes a chat ask whether a model is loading. */
    val api_url: String? = null,
)

/** #142: AtomGPU's model switcher, `GET /switch/status`. While a model loads, [loading] is its name. */
@Serializable
data class SwitchStatus(val current: String? = null, val swapping: Boolean = false, val loading: String? = null)

@Serializable
data class ProviderUsage(val windows: List<UsageWindow> = emptyList())

@Serializable
data class UsageWindow(val label: String? = null, val used_percent: Double? = null, val resets_at: String? = null, val scope: String? = null)

@Serializable
data class ModelCaps(val reasoning: Boolean = true, val fast: Boolean = false)

@Serializable
data class ModelOptions(
    val providers: List<ProviderOption> = emptyList(),
    val model: String? = null,
    val provider: String? = null,
)

@Serializable
data class Skill(val name: String = "", val description: String? = null, val category: String? = null)

@Serializable
data class SkillList(val data: List<Skill> = emptyList())

/** Read helpers for loosely-typed event / prompt objects. */
fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
fun JsonObject.dbl(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

/** `pending_steer` may be a string or a list of strings. */
fun JsonElement?.steerText(): String? = when (this) {
    null, is JsonNull -> null
    is JsonPrimitive -> contentOrNull?.takeIf { it.isNotBlank() }
    is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n").takeIf { it.isNotBlank() }
    is JsonObject -> null
}


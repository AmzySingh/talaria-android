package app.talaria.links

import app.talaria.api.HermesJson
import app.talaria.api.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The pages a web step returned: `web_search` gives `{data: {web: [{title, url}]}}`, `web_extract` gives
 * `{results: [{url, title, error}]}`. Hermes wraps both in an `<untrusted_tool_result>` block, and cuts very long
 * ones, so the JSON may be incomplete.
 */
object StepPages {
    val TOOLS = setOf("web_search", "web_extract")
    private const val MAX = 200
    private val entry = Regex("\\{[^{}]*?(?<!\\\\)\"url\"\\s*:[^{}]*\\}")

    fun of(tool: String?, raw: String): List<Page> {
        if (tool !in TOOLS) return emptyList()
        val start = raw.indexOf('{')
        if (start < 0) return emptyList()
        val end = raw.lastIndexOf('}')
        val whole = if (end > start) runCatching { HermesJson.parseToJsonElement(raw.substring(start, end + 1)).jsonObject }.getOrNull() else null
        val items: List<JsonObject> = if (whole != null) {
            val list = ((whole["data"] as? JsonObject)?.get("web") as? JsonArray) ?: (whole["results"] as? JsonArray) ?: return emptyList()
            list.mapNotNull { it as? JsonObject }
        } else entry.findAll(raw).take(MAX).mapNotNull { m -> runCatching { HermesJson.parseToJsonElement(m.value).jsonObject }.getOrNull() }.toList()
        return items.take(MAX).mapNotNull { o ->
            if (!o.str("error").isNullOrBlank()) return@mapNotNull null // never opened, so it supports nothing
            WebAddress.parse(o.str("url").orEmpty().trim())?.let { Page(it, o.str("title")?.let { t -> WebAddress.plain(t) }?.takeIf { t -> t.isNotEmpty() }) }
        }
    }
}

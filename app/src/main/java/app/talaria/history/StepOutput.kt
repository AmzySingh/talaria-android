package app.talaria.history

import app.talaria.api.HermesJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** A tool result as the work log shows it: a short preview, and the full text only when asked for. */
data class StepSummary(
    val preview: String, val length: Int, val failed: Boolean,
    /** READ-8: the code a command ended with, when that isn't 0 and nothing else went wrong. */
    val exit: Int? = null,
    /** READ-8: one plain line of why it failed or ended with [exit]. */
    val why: String = "",
    /** READ-3: it is known to have printed nothing. */
    val nothing: Boolean = false,
    /** READ-8: moved to a file, and what is left of it doesn't say how it ended. */
    val unsure: Boolean = false,
)

object StepOutput {
    const val PREVIEW = 500
    /** What the viewer lays out and copies at most. */
    const val MAX_SHOWN = 200_000
    /** What the phone's cache keeps of one result. */
    const val MAX_CACHED = 2_000
    private const val CHUNK = 2_000
    private val mainKeys = listOf("output", "content", "result", "stdout", "text", "diff")

    /** A result as Hermes keeps it: its JSON, and what it wrote for the model after that ([tail]: a note after repeated failures, say). */
    private class Raw(val o: JsonObject?, val tail: String = "")

    private fun parse(raw: String): Raw {
        if (!raw.startsWith("{")) return unwrapped(raw)?.let { parse(it) } ?: Raw(null)
        json(raw)?.let { return Raw(it) }
        val end = objectEnd(raw)
        return if (end > 0 && raw.startsWith("\n\n", end)) json(raw.substring(0, end))?.let { Raw(it, raw.substring(end).trim()) } ?: Raw(null) else Raw(null)
    }

    private fun json(s: String) = runCatching { HermesJson.parseToJsonElement(s).jsonObject }.getOrNull()

    /** Where the object [s] starts with ends; -1: nowhere. */
    private fun objectEnd(s: String): Int {
        var deep = 0; var quoted = false; var i = 0
        while (i < s.length) {
            when (s[i]) {
                '\\' -> if (quoted) i++
                '"' -> quoted = !quoted
                '{' -> if (!quoted) deep++
                '}' -> if (!quoted && --deep == 0) return i + 1
            }
            i++
        }
        return -1
    }

    /** A result too long for the chat: Hermes keeps it in a file, with a notice and its start in its place (tools/results.py), or only cuts it. */
    private fun moved(raw: String) = raw.startsWith("<persisted-output>") || raw.startsWith(FACTS) || "Full output could not be saved to sandbox.]" in raw

    /** What Hermes says about such a result before its text begins: a command's exit code or error. Not looked for in the text itself. */
    private fun facts(raw: String): JsonObject? {
        val at = if (raw.startsWith(FACTS)) 0 else raw.indexOf("\nPreview (first ").let { if (it < 0) return null else raw.indexOf('\n', it + 1) + 1 }
        val end = raw.indexOf("</tool-result-metadata>", at)
        return if (at >= 0 && end > 0 && raw.startsWith(FACTS, at)) json(raw.substring(at + FACTS.length, end)) else null
    }
    private const val FACTS = "<tool-result-metadata>"

    /** Hermes puts web results inside an `<untrusted_tool_result>` block with a notice for the model. */
    private fun unwrapped(raw: String): String? =
        if (!raw.startsWith("<untrusted_tool_result")) null
        else raw.substringAfter("\n\n", "").removeSuffix("</untrusted_tool_result>").trim().takeIf { it.startsWith("{") }

    fun summary(raw: String): StepSummary {
        val r = parse(raw)
        val text = readable(raw, r)
        val moved = r.o == null && moved(raw)
        val o = if (moved) facts(raw) else r.o
        val failed = failed(raw, o)
        val code = (o?.get("exit_code") as? JsonPrimitive)?.intOrNull
        val exit = if (failed) null else code?.takeIf { it != 0 }
        return StepSummary(if (text.length > PREVIEW) clip(text, PREVIEW - 3) + "..." else text, text.length, failed, exit,
            why = if (failed || exit != null) why(raw, o) else "", unsure = moved && !failed && code == null,
            nothing = raw.isBlank() || (r.o != null && r.tail.isEmpty() && mainKey(r.o)?.let { r.o.text(it)!!.isBlank() } == true))
    }

    fun readable(raw: String): String = readable(raw, parse(raw))

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun mainKey(o: JsonObject) = mainKeys.firstOrNull { o.text(it) != null }

    /** Hermes wraps most results in JSON, with the printed text as one escaped string: show that text, then the rest. An exit code of 0 says nothing. */
    private fun readable(raw: String, r: Raw): String {
        val o = r.o ?: return raw
        val key = mainKey(o) ?: return raw
        val rest = o.filter { (k, v) -> k != key && v !is JsonNull && !(k == "exit_code" && (v as? JsonPrimitive)?.intOrNull == 0) }.map { (k, v) -> "$k: " + ((v as? JsonPrimitive)?.contentOrNull ?: v.toString()) }
        return (listOf(o.text(key)!!.trimEnd()) + rest + r.tail).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun wrong(o: JsonObject?): Boolean { val e = o?.get("error"); return e != null && e !is JsonNull && (e as? JsonPrimitive)?.contentOrNull?.isNotBlank() != false }

    /**
     * As Hermes v1.0.0 judges it (agent/display.py `_detect_tool_failure`), so a step reads the same live and in the history. But for
     * one thing: a command's exit code alone is no failure here (READ-8, the owner's decision): that is [StepSummary.exit].
     */
    private fun failed(raw: String, o: JsonObject?): Boolean {
        if (o == null) return raw.startsWith("Error")
        fun says(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        if (says("guardrail_refusal") == "true") return false // told not to repeat itself: nothing went wrong
        return wrong(o) || says("success") == "false" || !says("user_summary").isNullOrBlank() || says("status").let { it == "error" || it == "failed" } ||
            (o["results"] as? JsonArray).let { rs -> !rs.isNullOrEmpty() && rs.all { wrong(it as? JsonObject) } }
    }

    /** Hermes's own sentence about it, else the last line of the error, else of what it printed. */
    private fun why(raw: String, o: JsonObject?): String {
        if (o == null) return lastLine(raw)
        val said = listOf("user_summary", "error").firstNotNullOfOrNull { k -> o.text(k)?.takeIf { it.isNotBlank() } }
        return lastLine(said ?: mainKey(o)?.let { o.text(it) }.orEmpty())
    }

    /** One plain line, for reading only. */
    private fun lastLine(s: String) = app.talaria.links.WebAddress.plain(s.trimEnd().let { t -> t.substring(maxOf(t.lastIndexOf('\n'), t.lastIndexOf('\r')) + 1) }, WHY_MAX)
    private const val WHY_MAX = 160

    /** READ-8: how a live step ended, from the little its end says. */
    class Ended(val failed: Boolean, val exit: String?, val why: String, val output: String)

    /**
     * Hermes v1.0.0's stream says only that something was wrong ([error]); its [preview] is empty (an older one sends the start of
     * the result, whole when it is short). For a command that is true of any exit code but 0, and which isn't said: then it isn't
     * called failed. The history, a moment later, has the code or the reason.
     */
    fun ended(tool: String, error: Boolean, preview: String): Ended {
        val s = summary(preview.trim()).takeIf { parse(preview.trim()).o != null }
        val command = app.talaria.run.verbFor(tool) == "Ran"
        return when {
            s != null -> { val exit = s.exit?.takeIf { command }; Ended(s.failed || (error && exit == null), exit?.let { "exit $it" }, s.why.takeIf { s.failed || exit != null }.orEmpty(), s.preview) }
            error && tool == "terminal" && (preview.isBlank() || preview.trimStart().startsWith("{")) -> Ended(false, EXIT_UNKNOWN, "", preview)
            else -> Ended(error, null, if (error) lastLine(preview) else "", preview)
        }
    }
    const val EXIT_UNKNOWN = "exit not 0"

    /** The first [n] characters, never half of a surrogate pair. */
    fun clip(s: String, n: Int): String = if (s.length <= n) s else s.substring(0, if (s[n - 1].isHighSurrogate()) n - 1 else n)

    /** Pieces small enough to lay out one by one, each with where it begins; joined with the separators left out they are the text again. */
    fun pieces(text: String): List<Pair<Int, String>> {
        val out = mutableListOf<Pair<Int, String>>()
        var i = 0
        while (i < text.length) {
            var end = minOf(i + CHUNK, text.length)
            if (end < text.length) {
                val nl = text.lastIndexOf('\n', end - 1)
                if (nl > i) end = nl + 1 else if (text[end - 1].isHighSurrogate()) end--
            }
            out += i to text.substring(i, end).removeSuffix("\n")
            i = end
        }
        return out
    }
}

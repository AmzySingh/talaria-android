package app.talaria.chat

import app.talaria.api.SessionDto
import app.talaria.attach.Parts

/** #7: a chat's first message as its title. Nothing is asked of the agent. */
object FirstTitle {
    /** As long as Hermes's own listing shows of it. */
    private const val MAX = 60
    /** What the phone adds after the owner's words when it sends files. */
    private val markers = listOf("[Image attached", "[screenshot", "===== attached file")

    /**
     * The words of the chat's first message ([first]: Hermes's listing gives its first 60 characters, then "..."; a chat
     * begun here may have only its own first row): without what was attached, at most [MAX] characters, cut at a word
     * with "…". Null when there are no words, or it already is the title.
     */
    fun of(s: SessionDto, first: String? = s.rawPreview): String? {
        var raw = first?.trim()?.takeIf { it.isNotEmpty() && !app.talaria.history.JobWords.instructed(it) } ?: return null // #159: nor Hermes's words to a job
        // Hermes's cut, seen before anything else changes the length.
        var cut = raw.endsWith("...") && raw.codePointCount(0, raw.length) > MAX // Hermes cuts at characters, not UTF-16 units
        if (cut) {
            raw = raw.removeSuffix("...")
            // It may have cut inside what was attached: then the words before it are whole.
            val at = raw.indices.firstOrNull { i -> (i == 0 || raw[i - 1].isWhitespace()) && markers.any { m -> m.startsWith(raw.substring(i)) } }
            if (at != null) { raw = raw.substring(0, at); cut = false }
        }
        val words = Parts.short(raw).takeUnless { it == Parts.NO_WORDS } ?: return null
        var t = words.replace(Regex("\\s+"), " ").trim()
        val over = t.codePointCount(0, t.length) > MAX // characters, as Hermes counts: never half an emoji
        if (cut || over) t = (if (over) t.substring(0, t.offsetByCodePoints(0, MAX)) else t).let { c -> if (' ' in c) c.substringBeforeLast(' ') else c }.trimEnd(',', ';', ':', '-', ' ') + "…"
        return t.takeIf { it.isNotBlank() && it != "…" && it != s.title?.trim() }
    }
}

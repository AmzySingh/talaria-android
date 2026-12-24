package app.talaria.run

import app.talaria.api.Prompt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * What Hermes adds to a question for chat apps that can only reply in text (`skip_hint`, `RECOMMENDED_LABEL`): hidden or
 * shown as a tag here. Display only: what goes back is always the choice exactly as Hermes offered it.
 */
object QuestionText {
    private const val SKIP_HINT = "\nReply \"skip\" to skip this question."
    private const val RECOMMENDED = " (Recommended)"

    /** Hermes's own last line, once. The same words written by the agent itself stay. */
    fun question(p: Prompt): String = p.question.removeSuffix(SKIP_HINT).ifBlank { p.question }

    /** The visible label and whether it carries the tag. Hermes marks the first of several; anything else stays as it is. */
    fun choice(p: Prompt, index: Int): Pair<String, Boolean> {
        val c = p.choices[index]
        if (index != 0 || p.choices.size < 2 || !c.endsWith(RECOMMENDED)) return c to false
        val plain = c.removeSuffix(RECOMMENDED)
        return if (plain.isBlank() || plain in p.choices) c to false else plain to true
    }

    /** Checked on v0.23.4 and v0.23.5: an empty answer is recorded as "skipped". v0.22.5 read it differently. Releases only. */
    fun canSkip(p: Prompt, version: String?): Boolean = p.kind == Prompt.Kind.Clarify && p.generation != null && atLeast(version, 0, 23, 4)

    /** Several picks go back as a list of the exact choices: v0.22.5, v0.23.4 and v0.23.5 all read one (`_clean_answer`). */
    fun several(picked: List<String>): String = JsonArray(picked.map { JsonPrimitive(it) }).toString()

    private fun atLeast(version: String?, vararg want: Int): Boolean {
        val have = version?.trim()?.removePrefix("v")?.let { Regex("^(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})$").find(it) }?.groupValues?.drop(1)?.map { it.toInt() } ?: return false
        for ((h, w) in have.zip(want.toList())) if (h != w) return h > w
        return true
    }
}

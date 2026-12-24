package app.talaria.chat

import app.talaria.home.Shortcuts
import kotlinx.serialization.Serializable

/**
 * 1.11.1 (#118) Personal playbooks: a question the owner asked once, kept on the phone as a little form for one agent. The words
 * the owner marked are fields with choices; the rest is kept exactly as written. Filled in, it goes into a new chat's box for
 * the owner to read and send: a playbook never sends, and asks for no permission of its own.
 */
@Serializable
data class Playbook(val id: String, val agentId: String, val name: String, val parts: List<Part>, val madeAtMs: Long = 0) {
    /** Words as written, or (with a [label]) a field: its [choices], the first the words it was made from. */
    @Serializable
    data class Part(val text: String = "", val label: String? = null, val choices: List<String> = emptyList()) {
        val isField: Boolean get() = label != null
    }

    val fields: List<Part> get() = parts.filter { it.isField }
}

object Playbooks {
    /**
     * A word as written ([whole], between spaces) and the part of it that can be marked ([word]): punctuation at either end
     * ("nas," "slow?" "(Plex)") stays text, so a choice put in its place keeps it. All punctuation: the whole is the word.
     */
    data class Token(val whole: IntRange, val word: IntRange)

    fun tokens(text: String): List<Token> = WORD.findAll(text).map { m ->
        var a = m.range.first; var b = m.range.last
        while (a <= b && text[a] in LEADING) a++
        while (b >= a && text[b] in TRAILING) b--
        Token(m.range, if (a <= b) a..b else m.range)
    }.toList()
    private val WORD = Regex("\\S+")
    private const val LEADING = "\"'([{“‘«¿¡"
    private const val TRAILING = ".,?!:;)]}\"'”’»…"

    /** The words of a question, as places in it: what can be tapped to mark. */
    fun words(text: String): List<IntRange> = tokens(text).map { it.word }

    /** Marked words next to each other are one field (by word number, first to last). */
    fun runs(marked: Set<Int>): List<IntRange> = marked.sorted().fold(mutableListOf<IntRange>()) { acc, i ->
        if (acc.isNotEmpty() && acc.last().last == i - 1) acc[acc.lastIndex] = acc.last().first..i else acc += i..i
        acc
    }

    /** The owner's own words of a question: a quote of the agent's reply at its start ("Ask about this") belongs to that chat, not to a playbook. */
    fun ownWords(question: String): String = app.talaria.history.ReplyQuote.split(question).second.trim()

    /** A name to start from: the question's first line, shortened. */
    fun suggestedName(question: String): String {
        val line = question.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return if (line.length <= NAME_MAX) line else line.take(NAME_MAX).substringBeforeLast(' ').ifBlank { line.take(NAME_MAX) }.trimEnd() + "…"
    }
    const val NAME_MAX = 40

    /**
     * The owner's names and choices follow their field when it grows or shrinks (a word marked or unmarked at either edge): each
     * value, by its run's first word in [before], goes to the first run in [after] that shares a word with that run.
     */
    fun carried(before: List<IntRange>, after: List<IntRange>, values: Map<Int, String>): Map<Int, String> {
        val out = mutableMapOf<Int, String>()
        for (old in before) {
            val v = values[old.first]?.takeIf { it.isNotEmpty() } ?: continue
            val to = after.firstOrNull { it.first <= old.last && old.first <= it.last && it.first !in out } ?: continue
            out[to.first] = v
        }
        return out
    }

    /** What a field offers: its choices; a damaged one with none, the words it was made from (none at all: only Other). */
    fun options(f: Playbook.Part): List<String> = f.choices.ifEmpty { listOfNotNull(f.text.takeIf { it.isNotBlank() }) }

    /** "Immich, Jellyfin": the other choices, as typed, in order, each once. */
    fun choices(typed: String): List<String> = typed.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * The playbook of [question] with the words [marked] (word numbers, see [words]) as fields. [label] and [others] are the
     * owner's for each field (by its run of words); a field without a name is "Field n". The text between fields is kept as it is.
     */
    fun make(id: String, agentId: String, name: String, asked: String, marked: Set<Int>,
             label: (IntRange) -> String = { "" }, others: (IntRange) -> String = { "" }, nowMs: Long = System.currentTimeMillis()): Playbook {
        // Review r1: a quote of the agent's reply is never kept. Given one, its words were counted with the quote: no field is sure.
        val question = ownWords(asked)
        @Suppress("NAME_SHADOWING") val marked = if (question == asked) marked else emptySet()
        val w = words(question)
        val parts = mutableListOf<Playbook.Part>()
        var at = 0
        runs(marked.filter { it in w.indices }.toSet()).forEachIndexed { n, r ->
            val start = w[r.first].first; val end = w[r.last].last + 1
            if (start > at) parts += Playbook.Part(question.substring(at, start))
            val original = question.substring(start, end)
            parts += Playbook.Part(original, label = label(r).trim().ifBlank { "Field ${n + 1}" }, choices = (listOf(original) + choices(others(r))).distinct())
            at = end
        }
        if (at < question.length) parts += Playbook.Part(question.substring(at))
        return Playbook(id, agentId, name.trim().ifBlank { suggestedName(question) }, parts, nowMs)
    }

    /** The request, each field given its value ([values] in the order of [Playbook.fields]; a missing one keeps its first choice). */
    fun assemble(p: Playbook, values: List<String>): String {
        var k = 0
        return p.parts.joinToString("") { part -> if (part.isField) (values.getOrNull(k++) ?: options(part).firstOrNull().orEmpty()) else part.text }
    }

    // ---- launcher shortcuts ----
    const val ACTION = "app.talaria.action.PLAYBOOK"
    const val EXTRA = "app.talaria.extra.PLAYBOOK"
    fun shortcutId(id: String) = "playbook-$id"

    /** The playbook a launcher shortcut asks for; null for any other start. Only an id: nothing in it is ever sent. */
    fun requested(intent: android.content.Intent?): String? = intent?.takeIf { it.action == ACTION }?.getStringExtra(EXTRA)?.takeIf { it.isNotBlank() }

    /**
     * Asks the launcher to pin [p] (Android shows its own confirmation). False when the launcher can't. No permission: a pinned
     * shortcut only opens the app, behind its lock, on this playbook's form.
     */
    fun pin(context: android.content.Context, p: Playbook): Boolean = Shortcuts.pin(context, info(context, p))

    private fun info(context: android.content.Context, p: Playbook) = Shortcuts.info(context, shortcutId(p.id), p.name, p.name,
        android.content.Intent(context, app.talaria.MainActivity::class.java).setAction(ACTION).putExtra(EXTRA, p.id))

    /** A deleted playbook's shortcut stays on the home screen (only the launcher can take it away), greyed, saying so. */
    fun unpin(context: android.content.Context, id: String) = Shortcuts.disable(context, shortcutId(id), "This saved question was deleted.")

    /** Undo of a delete: its shortcut works again. */
    fun repin(context: android.content.Context, p: Playbook) = Shortcuts.enable(context, info(context, p))
}

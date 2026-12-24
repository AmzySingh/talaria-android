package app.talaria.history

import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * #223: a message the owner added to a running task ("Add to the current task") that Hermes accepted. Accepted isn't read: only
 * its row in the chat's history, with a reply after it, says that the model had it (research: proof-added.md).
 */
@Serializable
data class AddedWords(
    val id: String,
    val words: String,
    /** When the owner sent it, by the phone. */
    val sentAtMs: Long,
    /** The task it was added to, or the later one it may still reach. */
    val task: String,
    /** The newest row known when it was added: its own is newer. Null: none was known. */
    val after: Long? = null,
    val state: State = State.Waiting,
    /** Its row in the history: used for these words, and for no others. */
    val row: String? = null,
    /** Its place in the reply: the first step the agent began after it. Null: none. */
    val step: String? = null,
    /** The answer the agent had finished before it: these words then ran as a turn of their own, in the same task. */
    val first: String? = null,
    /** Without [step] in the live log (one the stream didn't give): the item it comes after, "" for none. */
    val pin: String? = null,
    /** Its task is over and it isn't known whether the row is there. True: Hermes can't deliver it any more; false: it still may, in the next task. */
    val over: Boolean? = null,
    /** The question of its task. */
    val asked: String = "",
    /** Its task was over by then, by the clock of the chat's history: a row without a mark that is newer is something else. Null: it still runs. */
    val until: Long? = null,
    /** The answer to "add this" was lost: only a row with Hermes's mark says that it was added after all. */
    val unsure: Boolean = false,
) {
    enum class State {
        /** Not known to be read. */
        Waiting,
        /** Its task failed without it: Hermes may still give it to the next one by itself. */
        Left,
        /** In the chat, but the model failed or was stopped before it answered: it gets it with the next message. */
        InChat,
        Read,
        /** Its task is over, and the chat holds the words, but it can't be told that they are these: "may have been added", and never offered to be sent. */
        Unsure,
    }
    val open: Boolean get() = state == State.Waiting || state == State.Left
}

object AddedRows {
    private const val BEGINS = "[OUT-OF-BAND USER MESSAGE"
    private const val ENDS = "[/OUT-OF-BAND USER MESSAGE]"

    /** The owner's words in a row that Hermes made of an added message, without its marker lines; null for any other row. */
    fun words(m: MessageDto): String? {
        if (m.role != "user" || m.display_kind != "steer") return null
        val lines = m.text.trim().lines()
        val from = if (lines.first().startsWith(BEGINS)) 1 else 0
        val to = if (lines.size > from && lines.last().trim() == ENDS) lines.size - 1 else lines.size
        return lines.subList(from, to).joinToString("\n").trim()
    }

    /**
     * What [rows] (in their order) say about [all] (in the order sent). [over]: their task has ended, so a row nothing follows
     * was never answered. Words whose row isn't there stay as they are. [questions]: what this phone asked in the chat, never taken for something added.
     */
    fun settle(all: List<AddedWords>, rows: List<MessageDto>, over: Boolean = false, questions: Set<String> = emptySet()): List<AddedWords> {
        if (all.none { it.open }) return all
        val shown = rows.filter { !it.hidden && (it.role == "user" || it.role == "assistant" || it.role == "tool") }
        val out = all.associateByTo(LinkedHashMap()) { it.id }
        for ((i, m) in shown.withIndex()) {
            if (m.role != "user") continue
            val steer = words(m)
            val before = shown.getOrNull(i - 1)
            // Added in the last text: a plain row right after the answer it was added during, while its task ran. A question looks the same if it wasn't sent
            // by the API (or Hermes shortened the chat since): so never what this phone asked, and never for words that only may have been added.
            if (steer == null && (m.display_kind != null || before?.role != "assistant" || calls(before).isNotEmpty())) continue
            val open = out.values.filter { it.open && newer(m, it) && (steer != null || (!it.unsure && newer(before!!, it) && inTime(m, it) && it.words.trim() != it.asked.trim() && it.words.trim() !in questions)) }
            if (open.isEmpty()) continue
            val text = left(steer ?: m.text, out.values.filter { it.row == m.key }) ?: continue
            val hits = whole(text, open).ifEmpty { among(text, open) }
            if (hits.isEmpty()) continue
            val after = shown.drop(i + 1).firstOrNull { it.role == "assistant" }
            if (after == null && !over) continue // the reply that had it isn't saved yet
            val state = if (after != null && (!after.failedTurn || shown.drop(i + 1).any { it.role == "assistant" && !it.failedTurn })) AddedWords.State.Read else AddedWords.State.InChat
            val step = shown.drop(i + 1).firstNotNullOfOrNull { r -> calls(r).firstOrNull() }
            val first = if (steer == null) ReplyMarkers.clean(before!!.text).trim() else null
            for (h in hits) out[h.id] = h.copy(state = state, row = m.key, step = step, first = first, over = null)
        }
        return out.values.toList()
    }

    /** What [ended] makes of a task's words: [all] of them but the [lost], which Hermes surely doesn't have. */
    data class Ended(val all: List<AddedWords>, val lost: List<AddedWords>)

    /**
     * The one rule for "Didn't reach the agent in time. Send now?" (#223). A task is over and [rows], the chat back to where they were
     * added, don't settle some of [all]. [gone]: whether Hermes can't deliver one any more; null: it isn't asked about. If a newer row
     * holds the words, however they were joined, it isn't lost: then nobody can say, and it is never offered.
     */
    fun ended(all: List<AddedWords>, rows: List<MessageDto>, gone: (AddedWords) -> Boolean?): Ended {
        val lost = mutableListOf<AddedWords>()
        return Ended(all.mapNotNull { a ->
            val over = if (a.open) gone(a) else null
            if (over == null) a
            else if (held(a, all, rows)) a.copy(state = AddedWords.State.Unsure, over = null)
            else if (over) { lost += a; null }
            else a.copy(state = AddedWords.State.Left, over = false)
        }, lost)
    }

    /** Whether a row newer than [a] holds its words as whole lines, those of messages known to be in it left out. */
    private fun held(a: AddedWords, all: List<AddedWords>, rows: List<MessageDto>): Boolean = rows.any { m ->
        m.role == "user" && newer(m, a) && (words(m) ?: m.text).let { t -> holds(left(t, all.filter { it.row == m.key && !it.unsure }) ?: t, a.words) }
    }

    /** Whether [text] holds [words] as whole lines. */
    fun holds(text: String, words: String): Boolean = plain(words).let { w -> w.isNotEmpty() && cut(plain(text), listOf(w)).any { it.second != null } }

    /** What of a row's [text] isn't [taken]; null if those can't be found in it. */
    private fun left(text: String, taken: List<AddedWords>): String? {
        if (taken.isEmpty()) return plain(text)
        val cut = cut(plain(text), taken.map { plain(it.words) })
        return if (cut.count { it.second != null } != taken.size) null else cut.filter { it.second == null }.joinToString("\n") { it.first }
    }

    /** Whether [rows] go back far enough to say that a row which isn't among them doesn't exist. */
    fun reach(rows: List<MessageDto>, all: List<AddedWords>): Boolean = all.filter { it.open }.all { a -> rows.any { !newer(it, a) } }

    /** Two minutes are left for clocks that differ, as everywhere. */
    private fun newer(m: MessageDto, a: AddedWords): Boolean =
        (a.after == null || m.numericId == null || m.numericId!! > a.after) && (m.timestamp == null || m.timestamp * 1000 >= a.sentAtMs - 120_000)

    private fun inTime(m: MessageDto, a: AddedWords) = a.until == null || m.timestamp == null || m.timestamp * 1000 <= a.until

    private fun calls(m: MessageDto): List<String> = if (m.role != "assistant") emptyList() else (m.tool_calls as? JsonArray)?.mapNotNull { c -> ((c as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull ?: "".takeIf { _ -> c is JsonObject } }.orEmpty()

    private fun plain(s: String) = s.replace("\r\n", "\n").trim()

    /** Hermes joins what waited, in the order sent, a line each: the first run of messages that is exactly the row. */
    private fun whole(text: String, open: List<AddedWords>): List<AddedWords> {
        val want = plain(text)
        for (from in open.indices) {
            val said = StringBuilder()
            for (to in from until open.size) {
                if (to > from) said.append('\n')
                said.append(plain(open[to].words))
                if (said.length > want.length) break
                if (said.contentEquals(want)) return open.subList(from, to + 1)
            }
        }
        return emptyList()
    }

    /** Words from another device, or some whose sending was unsure, are in the row too: only whole messages, at lines' starts and ends. */
    private fun among(text: String, open: List<AddedWords>): List<AddedWords> = cut(plain(text), open.map { plain(it.words) }).mapNotNull { (_, n) -> n?.let { open[it] } }

    /** [text] cut into the messages it holds: each piece, and which of [words] it is (null: none of them). */
    private fun cut(text: String, words: List<String>): List<Pair<String, Int?>> {
        val out = mutableListOf<Pair<String, Int?>>()
        var at = 0
        for ((n, w) in words.withIndex()) {
            if (w.isEmpty()) continue
            val places = Regex.fromLiteral(w).findAll(text, at).filter { (it.range.first == 0 || text[it.range.first - 1] == '\n') && (it.range.last == text.lastIndex || text[it.range.last + 1] == '\n') }
            val mine = places.firstOrNull() ?: continue
            if (mine.range.first > at) out += text.substring(at, mine.range.first).trim('\n') to null
            out += w to n
            at = (mine.range.last + 2).coerceAtMost(text.length)
        }
        if (at < text.length) out += text.substring(at).trim('\n') to null
        return out.filter { it.first.isNotBlank() }
    }

    /** [turns], with a row of [known] words that has no mark of its own (added during the last answer) taken for what it is: the same task goes on there. */
    fun marked(turns: List<Turn>, known: List<AddedWords>): List<Turn> {
        val rows = known.mapNotNullTo(HashSet()) { it.row }
        if (rows.isEmpty() || turns.none { it.userKey in rows && !it.added }) return turns
        return turns.mapIndexed { i, t -> t.copy(added = t.added || t.userKey in rows, goesOn = t.goesOn || turns.getOrNull(i + 1)?.userKey?.let { it in rows } == true) }
    }

    /**
     * [turns] without the messages that a live turn or a card beside them ([live]) shows as read. If Hermes shortened the chat meanwhile,
     * the row has a new id: then the same words, from while that task ran (a row keeps its time). The steps after it stay as they are.
     */
    fun notTwice(turns: List<Turn>, live: List<app.talaria.run.RunUi>): List<Turn> {
        val told = HashSet<String>()
        for (s in live) for ((row, l) in s.added.filter { it.row != null }.groupBy { it.row }) {
            val words = l.joinToString("\n") { plain(it.words) }
            val same = turns.filter { it.key !in told && !it.startsTask && it.userText?.let(::plain) == words }
            val time = (l.first().sentAtMs - 30_000)..(s.endedAtMs?.plus(30_000) ?: Long.MAX_VALUE)
            (same.firstOrNull { it.userKey == row } ?: same.firstOrNull { t -> t.startedAt?.let { (it * 1000).toLong() in time } == true })?.let { told += it.key }
        }
        return if (told.isEmpty()) turns else turns.mapNotNull { t -> if (t.key !in told) t else t.copy(userText = null).takeIf { it.log.isNotEmpty() || it.answer.isNotBlank() || it.notice.isNotBlank() } }
    }

    /**
     * The messages in a history turn, each with when it was sent: the phone's own time for those it sent ([known]), the row's for
     * others. One Hermes joined reads as the messages it was.
     */
    fun messages(turn: Turn, known: List<AddedWords>, present: Set<String> = emptySet()): List<Pair<String, Long?>> {
        val text = turn.userText ?: return emptyList()
        // A shortened chat gives its rows new ids: then the same words, whose own row isn't there any more.
        val mine = known.filter { it.row != null && it.row == turn.userKey }.ifEmpty {
            if (!turn.added) emptyList() else known.filter { it.row != null && it.row !in present }.groupBy { it.row }.values.firstOrNull { g -> g.joinToString("\n") { plain(it.words) } == plain(text) }.orEmpty()
        }
        if (mine.isEmpty()) return listOf(text to turn.sentAtMs)
        val cut = cut(plain(text), mine.map { plain(it.words) })
        if (cut.count { it.second != null } != mine.size) return listOf(text to mine.first().sentAtMs)
        return cut.map { (w, n) -> w to (n?.let { mine[it].sentAtMs } ?: turn.sentAtMs) }
    }

    /** What is left of [text] after [first], or null if it doesn't start with it. Only letters and digits are compared: spacing may differ. */
    fun after(text: String, first: String): String? {
        val want = first.filter(Char::isLetterOrDigit)
        if (want.isEmpty()) return null
        var n = 0
        for ((i, c) in text.withIndex()) {
            if (!c.isLetterOrDigit()) continue
            if (c != want[n]) return null
            if (++n == want.length) {
                // What closes the first answer (a full stop, a bracket) belongs to it.
                val tail = first.substring(first.indexOfLast(Char::isLetterOrDigit) + 1).trimEnd()
                return text.substring(i + 1).let { if (tail.isNotEmpty() && it.startsWith(tail)) it.substring(tail.length) else it }.trimStart()
            }
        }
        return null
    }

    /** One small look while a task runs: its row is second from the end when the next step begins. */
    const val LOOK_ROWS = 10
    private const val WHOLE_ROWS = 200
    private const val WHOLE_PAGES = 5
    const val PREVIEW = 200

    /** The chat back to where [open] were added, summarised messages included; null if that couldn't be read, or is too far back. */
    suspend fun back(client: HermesClient, sessionId: String, open: List<AddedWords>): List<MessageDto>? {
        var rows = emptyList<MessageDto>()
        for (n in 0 until WHOLE_PAGES) {
            val page = client.messages(sessionId, limit = WHOLE_ROWS, offsetFromNewest = n * WHOLE_ROWS, includeCompacted = true, toolPreviewChars = PREVIEW).data
            val seen = rows.mapTo(HashSet()) { it.key }
            rows = page.filter { it.key !in seen } + rows
            if (page.size < WHOLE_ROWS || reach(rows, open)) return rows
        }
        return null
    }
}

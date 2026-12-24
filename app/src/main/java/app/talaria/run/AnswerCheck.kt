package app.talaria.run

import app.talaria.api.MessageDto
import app.talaria.history.ReplyMarkers
import app.talaria.history.Transcript
import app.talaria.history.Turn

/** Does the agent's history hold the reply this task ended with? Nothing the owner has read may be replaced by less. */
object AnswerCheck {
    enum class Result {
        /** It's there, or there was none to expect. */
        There,
        /** There is a complete reply, but with other words: rewritten on the agent. Believed only after asking again. */
        Rewritten,
        Missing,
    }

    /** [others]: the questions of other tasks in the chat. What follows one of those isn't this task's. */
    fun inRows(rows: List<MessageDto>, s: RunUi, others: Set<String> = emptySet()): Result = of(own(rows, s, others).first, s)

    /** What could be read and can't be read in [rows], with the turn it belongs to if that is there. */
    fun unsaved(rows: List<MessageDto>, s: RunUi, others: Set<String>): Pair<String?, String>? {
        val (own, found) = own(rows, s, others)
        return unsaved(own, s)?.let { (if (found) own.last().key else null) to it }
    }

    /** The same for the task's own [turns]. */
    @JvmName("unsavedIn")
    fun unsaved(turns: List<Turn>, s: RunUi): String? = when {
        // A task that failed or was stopped has no reply in other words: what looks like one is Hermes's own line about it.
        s.finalText.isNotBlank() -> s.finalText.takeIf { of(turns, s).let { r -> r == Result.Missing || (r == Result.Rewritten && s.outcome != RunPhase.Done) } }
        else -> s.commentary.takeIf { it.isNotBlank() && (turns.all { t -> t.readable.isBlank() && t.answerImages == 0 } || (s.outcome != RunPhase.Done && !readIn(turns, it))) } // ended without a reply, the steps weren't saved
    }

    /** The task's question is there and nothing to read after it. */
    fun nothingIn(rows: List<MessageDto>, s: RunUi, others: Set<String>): Boolean =
        own(rows, s, others).let { (turns, found) -> found && turns.all { it.readable.isBlank() && it.answerImages == 0 } }

    /** The task's own turns, and whether its question is among them (it can be further back than the page). */
    private fun own(rows: List<MessageDto>, s: RunUi, others: Set<String>): Pair<List<Turn>, Boolean> {
        val all = Transcript.turns(rows)
        val q = s.userText.trim()
        val from = question(all, q, s.startedAtMs)
        fun mine(t: Turn) = t.added || !t.startsTask && t.userText?.trim().let { it == null || (it !in others && (from < 0 || it != q)) }
        // Its question isn't there: earlier tasks' turns aren't its own. What can be: the rest of a turn whose question is further
        // back than the page, and whatever came since it began.
        if (from < 0) return all.filterIndexed { i, t -> (t.startedAt == null || newEnough(if (i == 0 && t.userKey == null) t.endedAt else t.startedAt, s.startedAtMs)) && mine(t) } to false
        return all.subList(from, from + 1) + all.drop(from + 1).takeWhile(::mine) to true
    }

    /** Seconds on the agent's clock against the phone's: two minutes are left for clocks that differ. */
    fun newEnough(at: Double?, startedAtMs: Long): Boolean = (at ?: Double.MAX_VALUE) * 1000 >= startedAtMs - 120_000

    /** The turn that asks [text]: if it was asked more than once, the one nearest to when this task began. -1 if none. */
    fun question(turns: List<Turn>, text: String, startedAtMs: Long): Int {
        // Asked before this task began: an earlier question in the same words. Two minutes are left for clocks that differ.
        val hits = turns.indices.filter { i -> !turns[i].added && turns[i].userText?.trim() == text.trim() && newEnough(turns[i].startedAt, startedAtMs) }
        return hits.filter { turns[it].startedAt != null }.minByOrNull { kotlin.math.abs(turns[it].startedAt!! * 1000 - startedAtMs) } ?: hits.lastOrNull() ?: -1
    }

    /** [turns]: the task's own, from its question on (a steer or a notice in between starts a new one). */
    fun of(turns: List<Turn>, s: RunUi): Result = of(turns, listOf(s.output.orEmpty(), s.answer))

    fun of(turns: List<Turn>, texts: List<String>): Result {
        val wanted = texts.map(::plain).filter { it.isNotEmpty() }
        val seen = turns.filter { it.answerImages > 0 || it.answer.isNotBlank() }
        if (wanted.isEmpty()) return if (texts.all { it.isBlank() } || seen.isNotEmpty()) Result.There else Result.Missing // only symbols or pictures
        val text = plain(turns.joinToString("\n") { it.answer })
        if (wanted.any { it in text }) return Result.There
        val last = turns.lastOrNull()?.takeIf { it.endsWithAnswer }?.let { plain(it.answer) }.orEmpty()
        // A part of what was read (commentary, or the start of it) is not the reply.
        return if (last.isEmpty() || wanted.any { last in it }) Result.Missing else Result.Rewritten
    }

    /** Can [text] be read in one of [turns]? */
    fun readIn(turns: List<Turn>, text: String): Boolean = plain(text).let { want -> want.isNotEmpty() && turns.any { want in plain(it.readable) } }

    /**
     * Letters and digits only: spacing, Markdown and punctuation may differ between the stream and the saved row. #185: never the
     * model's citation markers either (a reply the phone kept before they were taken out still has them).
     */
    fun plain(s: String): String = buildString { ReplyMarkers.clean(s).codePoints().forEach { if (Character.isLetterOrDigit(it)) appendCodePoint(Character.toLowerCase(it)) } }
}

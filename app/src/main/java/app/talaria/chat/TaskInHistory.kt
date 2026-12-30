package app.talaria.chat

import app.talaria.api.MessageDto
import app.talaria.attach.Parts
import app.talaria.data.DeferredRows
import app.talaria.history.Turn
import app.talaria.run.AnswerCheck
import app.talaria.run.RunUi

/**
 * Where a task's own question is in the chat's history, so that nothing is shown twice and no other question with the same words is taken
 * for it: by the last row there was when it was sent, else by its words and time.
 */
class TaskInHistory(
    private val pages: ChatHistory,
    /** The rows shown (of [pages], without superseded duplicates), and the turns they make. */
    private val rows: () -> List<MessageDto>,
    private val turns: () -> List<Turn>,
    /** The rows that are messages added to a task. */
    private val addedRows: () -> Set<String>,
    /** What other tasks asked in this chat since this one began. */
    private val otherQuestions: (RunUi) -> Set<String>,
) {
    /** For runs sent from this screen: the last history row that existed when you pressed Send. */
    private val sendBoundary = mutableMapOf<String, String?>()
    fun sentAfter(task: String, row: String?) { sendBoundary[task] = row }

    /** The history turn for a finished run: only rows newer than what existed at send time can match. */
    fun turnOf(s: RunUi): String? {
        val rows = rows()
        val turns = turns().filterNot { it.added } // #223: never what was added to a task
        if (sendBoundary.containsKey(s.localId)) {
            val b = sendBoundary[s.localId]
            val keys = rows.map { it.key }
            // Not loaded yet, or gone (Hermes shortened the chat: every row has a new id): then its time decides.
            val after = if (b == null) 0 else keys.indexOf(b).let { if (it < 0 && pages.hasOlder) return null else it + 1 }
            val newer = keys.drop(after).toSet()
            // Nothing known from before it was sent (an empty chat, or one not loaded yet): then its time decides.
            if (b == null || after > 0) return turns.lastOrNull {
                it.userKey in newer && it.userText?.trim() == s.userText.trim() && (b != null || AnswerCheck.newEnough(it.startedAt, s.startedAtMs))
            }?.key
        }
        s.deferredBoundary?.let { firstAfter(it, rows) }?.let { after ->
            val newer = rows.drop(after).mapTo(HashSet()) { it.key }
            return turns.lastOrNull { it.userKey in newer && it.userText?.trim() == s.userText.trim() }?.key
        }
        // A restored run (no boundary known): same text, asked around when it started.
        val cutoff = s.startedAtMs / 1000.0 - 120
        // The same words went again later ("Continue from here" twice): a turn from after this task's end is that one's.
        val end = s.endedAtMs?.takeIf { s.userText.trim() in otherQuestions(s) }?.let { it / 1000.0 } ?: Double.MAX_VALUE
        return turns.lastOrNull { it.userText?.trim() == s.userText.trim() && (it.startedAt ?: 0.0) in cutoff..end }?.key
    }

    /** Whether the agent has the question of [s], which [turnOf] didn't find. Null: not known, what is loaded doesn't reach back to it. */
    fun hasQuestion(s: RunUi): Boolean? {
        val history = pages.history
        val before = sendBoundary[s.localId] ?: s.deferredBoundary?.takeIf { it != DeferredRows.SESSION_START }
        return when {
            before != null && history.any { it.key == before } -> false
            // The row from before it is gone, or there are summarised ones: Hermes shortened the chat meanwhile, and the task went on with what it made of it.
            !pages.hasOlder -> before != null || pages.compactedOffered
            before == null && history.firstNotNullOfOrNull { it.timestamp }.let { it != null && it < s.startedAtMs / 1000.0 - 120 } -> false
            else -> null
        }
    }

    /** The rows above the live turn of [first], the oldest task shown live (null: none is): from its own question on, the live turn covers them. */
    fun rowsAbove(first: RunUi?): List<MessageDto> {
        val rows = rows()
        if (first == null) return rows
        fun asks(m: MessageDto) = m.role == "user" && Parts.read(m.text).text.trim() == first.userText.trim()
        if (sendBoundary.containsKey(first.localId)) {
            // Hide only this run's own question (and what follows it) if it shows up after what existed at
            // send time; repeating an earlier question, or a previous task merging late, hides nothing.
            val b = sendBoundary[first.localId]
            val from = if (b == null) 0 else rows.indexOfFirst { it.key == b }.let { if (it < 0) return rows else it + 1 }
            val own = (from until rows.size).firstOrNull { i -> asks(rows[i]) && (b != null || AnswerCheck.newEnough(rows[i].timestamp, first.startedAtMs)) }
            return if (own != null) rows.subList(0, own) else rows
        }
        // #181: reopened or restored mid-retry with a confirmed pre-send boundary — cover only rows strictly after that boundary.
        first.deferredBoundary?.let { firstAfter(it, rows) }?.let { from ->
            val own = (from until rows.size).firstOrNull { i -> asks(rows[i]) }
            return if (own != null) rows.subList(0, own) else rows
        }
        // No boundary known: fail open and cut only from the single latest matching user row (never walk back into earlier turns).
        val cutoff = first.startedAtMs / 1000.0 - 300
        val added = addedRows()
        val idx = rows.indexOfLast { it.key !in added && asks(it) && (it.timestamp ?: 0.0) >= cutoff }
        return if (idx >= 0) rows.subList(0, idx) else rows
    }

    /** The place of the first of [rows] after [boundary]. Null: not known, its time decides (not all is loaded, or it is gone: Hermes shortened the chat, and every row has a new id). */
    private fun firstAfter(boundary: String, rows: List<MessageDto>): Int? =
        if (boundary == DeferredRows.SESSION_START) 0.takeIf { rows.size < ChatModel.TRANSCRIPT_WINDOW }
        else rows.indexOfFirst { it.key == boundary }.takeIf { it >= 0 }?.plus(1)
}

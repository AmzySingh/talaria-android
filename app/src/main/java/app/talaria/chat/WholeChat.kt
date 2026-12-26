package app.talaria.chat

import app.talaria.history.AnswerCards
import app.talaria.history.Turn
import app.talaria.run.LiveParts
import app.talaria.run.RunUi

/**
 * #56, "Copy whole chat": every message in order as plain text, each after a short "You:" or "{agent}:", replies in their
 * full original words; no work-log steps. Only what reached the agent: a send not (yet) accepted isn't part of the chat,
 * and what was added to a task while it worked is.
 */
object WholeChat {
    /** Well under what Android's clipboard can take in one go (about 1 MB), so copying never fails for size. */
    const val MAX_BYTES = 500_000

    /** Why [text] can't go on the clipboard (too long for it), or null when it can. */
    fun tooLongToCopy(text: String): String? = if (text.toByteArray().size > MAX_BYTES) "This message is too long to copy at once. Nothing was copied." else null

    /** The labelled messages, oldest first. */
    fun messages(turns: List<Turn>, live: List<RunUi>, agent: String, /** Answer cards are on: one at the end of a reply is words. */ cards: Boolean = false): List<String> {
        val parts = mutableListOf<String>()
        fun add(who: String, words: String?) { words?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "$who:\n$it" } }
        for (t in turns) {
            if (t.machine) add(agent, AnswerCards.plain(t.result, cards)) else add("You", t.userText)
            add(agent, AnswerCards.plain(t.answer, cards))
        }
        for (s in live.filter { it.runId != null && !it.sendFailed }) {
            add("You", s.userText)
            val parts = LiveParts.of(s) // what was added stands where the agent read it, as in the chat
            for (p in parts.done) { add(agent, AnswerCards.plain(p.said, cards)); p.then.forEach { add("You", it.words) } }
            add(agent, AnswerCards.plain(s.finalText, cards, arriving = s.outcome == null))
            parts.unread.forEach { add("You", it.words) }
        }
        return parts
    }

    /** What goes on the clipboard: all of it, or when that's too long the newest messages that fit ([count] of [of]). */
    data class Copy(val text: String, val count: Int, val of: Int)

    fun forClipboard(turns: List<Turn>, live: List<RunUi>, agent: String, cards: Boolean = false): Copy {
        val all = messages(turns, live, agent, cards)
        var bytes = 0
        var from = all.size
        while (from > 0) {
            val next = all[from - 1].toByteArray().size + if (from < all.size) 2 else 0
            if (bytes + next > MAX_BYTES) break
            bytes += next; from--
        }
        val kept = all.subList(from, all.size)
        return Copy(kept.joinToString("\n\n"), kept.size, all.size)
    }
}

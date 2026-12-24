package app.talaria.run

import app.talaria.history.AddedRows
import app.talaria.history.AddedWords

/** #223: part of a live reply that the agent had finished when it read [then]: its steps, and the answer it had given, if it had. [key]: the row before it. */
data class LivePart(val key: String?, val log: List<LogItem>, val said: String, val then: List<AddedWords>)

/** #223: a live reply as the chat's history will have it: cut where the agent read what was added. [log] and [commentary]: what came after the last of it. */
data class LiveParts(val done: List<LivePart>, val key: String?, val log: List<LogItem>, val commentary: String, val unread: List<AddedWords>) {
    companion object {
        fun of(s: RunUi): LiveParts {
            val unread = s.added.filter { it.state == AddedWords.State.Waiting }
            val read = s.added.filter { it.row != null }.groupBy { it.row }
            if (read.isEmpty()) return LiveParts(emptyList(), null, s.log, s.commentary, unread)
            var rest = s.log
            var key: String? = null
            val done = mutableListOf<LivePart>()
            for ((row, words) in read) {
                val a = words.first()
                // An answer it had finished: the stream ran it together with what it said next.
                val note = a.first?.let { f -> rest.indexOfFirst { it is LogItem.Note && AddedRows.after(it.text, f) != null } } ?: -1
                val before = rest.take(if (note >= 0) note else if (a.first != null && a.step == null) rest.size else placeOf(a, rest, s.historyIncomplete))
                rest = rest.drop(before.size)
                if (note >= 0) (rest.first() as LogItem.Note).let { n ->
                    val next = AddedRows.after(n.text, a.first!!).orEmpty()
                    rest = listOfNotNull(LogItem.Note(n.id + "+", next).takeIf { next.isNotBlank() }) + rest.drop(1)
                }
                done += LivePart(key, before, a.first.orEmpty(), words)
                key = row
            }
            val last = (rest.lastOrNull { it is LogItem.Note } as? LogItem.Note)?.text.orEmpty()
            return LiveParts(done, key, rest, if (s.commentary.isBlank()) "" else last, unread)
        }

        /** Before the step it began next, and before what it said and thought about that one. */
        private fun placeOf(a: AddedWords, log: List<LogItem>, incomplete: Boolean): Int {
            var i = log.indexOfFirst { a.step != null && it.id == a.step }
            if (i >= 0) { while (i > 0 && (log[i - 1] is LogItem.Note || log[i - 1] is LogItem.Thought)) i--; return i }
            return if (a.pin == null) (if (incomplete) 0 else log.size) else log.indexOfFirst { it.id == a.pin } + 1
        }
    }
}

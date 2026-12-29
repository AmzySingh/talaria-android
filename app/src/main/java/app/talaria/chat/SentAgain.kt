package app.talaria.chat

import app.talaria.history.ReplyQuote
import app.talaria.run.RunTracker

/** SEND-13: a turn's words, sent again: what they are in now. */
class Again(internal val said: String) {
    /** Being saved, or being put into a task. */
    @Volatile var placing = false
    /** Their own task, the one they were added to, or ([queued]) the one they wait behind. Null: they didn't go. */
    @Volatile var task: RunTracker? = null
        private set
    @Volatile var queued = false
        private set
    fun at(t: RunTracker?, queued: Boolean = false) { task = t; this.queued = queued; placing = false }
}

/** SEND-13: which turns' words were sent again from this screen: they go once until it is known what became of them. */
class SentAgain(/** Whether words queued behind a task are on their way from it. */ private val handedOn: (RunTracker) -> Boolean) {
    /** By turn (by task, while that is live). */
    private val sent = HashMap<String, Again>()

    fun start(turn: String, text: String): Again = Again(ReplyQuote.split(text).second.trim()).also { sent[turn] = it }
    /** The live turn of [task] is [turn] in the history now. */
    fun merged(task: String, turn: String) { sent[task]?.let { sent[turn] = it } }

    /** Not once their task has ended, failed to go, or they were taken out of the queue. */
    fun onItsWay(turn: String): Boolean {
        val g = sent[turn] ?: return false
        if (g.placing) return true
        val t = g.task ?: return false
        val s = t.state.value
        if (!g.queued) return s.outcome == null && !s.sendFailed
        return s.queued?.let { "\n\n${ReplyQuote.split(it).second.trim()}\n\n".contains("\n\n${g.said}\n\n") } == true || handedOn(t)
    }
}

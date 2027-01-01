package app.talaria.helpers

import app.talaria.api.MessageDto
import app.talaria.history.ReplyMarkers
import app.talaria.history.SentOff
import app.talaria.history.Transcript
import app.talaria.history.Turn

/**
 * #222: the reports Hermes never put in the chat: it tries for four minutes, and a chat that is busy all that time never gets one. Then
 * a helper's own last message is its report. Only shown on this phone, where it would have come; the chat's own row takes its place.
 */
object LateReports {
    /**
     * [turns] with them. [open]: the steps whose report isn't in the chat. [whole]: [turns] go back to the chat's start. [last]: a helper's
     * last row, once it has ended. A step whose own row Hermes has summarised away has its report by the time alone, once it is sure
     * that Hermes's own isn't further up. [shown]: the steps whose report stood here a moment ago. It stays: when Hermes shortens an
     * open chat, older rows count as not loaded until they were asked for, and the report would be gone for that long.
     */
    fun into(
        turns: List<Turn>,
        open: List<SentOff>,
        seen: Helpers,
        whole: Boolean = true,
        shown: Set<String> = emptySet(),
        last: (String) -> MessageDto?,
    ): List<Turn> {
        var out = turns
        for (s in open) {
            val over = seen.overAt(s) ?: continue
            if (seen.atMs - over < Helpers.LATE_MS) continue
            val from = out.indexOfFirst { t -> t.helperIds.any { it in s.units } }
            // All that is loaded is later: if it is shown, then above that, be it words added to a task or a row without a time.
            val above = from < 0 && !whole && turns.firstOrNull()?.startedAt.let { it == null || it * 1000 > over }
            if (above && s.id !in shown) continue
            // By its time, as a row of the chat; never between the parts of one task (#223).
            fun before(t: Turn): Boolean {
                val earlier = (t.startedAt ?: 0.0) * 1000 <= over
                return if (above) own(t) && earlier else t.added || earlier
            }
            var at = from + 1
            while (at < out.size && before(out[at])) at++
            out = out.take(at) + report(s, seen.of(s.id), over, last) + out.drop(at)
        }
        return out
    }

    /** One of these, not a row of the chat. */
    fun own(t: Turn) = t.key.startsWith(KEY)
    /** The step [own] is about. */
    fun step(t: Turn) = t.key.removePrefix(KEY)
    private const val KEY = "helper-"

    private fun report(s: SentOff, all: List<Helper>, overMs: Long, last: (String) -> MessageDto?): Turn {
        val key = KEY + s.id
        val lost = all.all { it.state == HelperState.Restarted }
        return Turn(key, key, null, log = emptyList(), answer = "", startsTask = true, startedAt = overMs / 1000.0, endedAt = overMs / 1000.0, machine = true, lost = lost, report = s.units.first(), fetched = !lost,
            result = if (lost) Transcript.NO_REPORT else words(all, last))
    }

    /** As Hermes would have written it, read as its own rows are: so nothing changes when that row does come. */
    fun words(all: List<Helper>, last: (String) -> MessageDto?): String = ReplyMarkers.clean(Transcript.helperResult("[ASYNC DELEGATION BATCH COMPLETE — deleg_0]\n\n" + all.sortedBy { it.nth }.joinToString("\n\n") { h ->
        val m = last(h.id)
        "--- TASK ${h.nth + 1}/${all.size}: ${h.task.replace(Regex("\\s+"), " ")}  (status=${if (h.state == HelperState.Finished) "completed" else "failed"}) ---\n" + when {
            h.state == HelperState.Restarted -> Transcript.NO_REPORT
            m == null || m.hidden -> ""
            else -> m.text.trim().ifEmpty { if (h.state == HelperState.Finished) NO_WORDS else "" }
        }
    }))
    private const val NO_WORDS = "It ended without a word."
}

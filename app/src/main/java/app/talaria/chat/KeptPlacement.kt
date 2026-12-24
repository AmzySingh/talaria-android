package app.talaria.chat

import app.talaria.history.ReplyMarkers
import app.talaria.history.Turn
import app.talaria.data.KeptReply
import app.talaria.run.AnswerCheck

/**
 * Where replies the agent's history doesn't hold go among the history's turns (§5.3), and when they are settled. Plain lists in,
 * plain lists out: [ChatModel] reads the kept replies and stores what [settle] says.
 *
 * [hasOlder]: the history has older rows that aren't loaded. [questionsSince]: what other tasks asked in this chat from a time
 * on, except the given task, as far as the app knows.
 */
object KeptPlacement {
    /** The local placeholder for a kept reply whose text is missing. The Outline treats it as "not a failure" (#152). */
    const val MISSING = "The agent didn't keep this message."

    /** Where [k] belongs in [turns], or -1. */
    fun placeOf(k: KeptReply, turns: List<Turn>, hasOlder: Boolean): Int =
        if (k.turn == null || (!hasOlder && turns.none { it.key == k.turn })) AnswerCheck.question(turns, k.question, k.startedAtMs) else turns.indexOfFirst { it.key == k.turn }

    /** Where the part of [turns] that can be [k]'s ends: at the next task's question, as far as that is known. */
    fun endOf(task: String, k: KeptReply, at: Int, turns: List<Turn>, all: Map<String, KeptReply>, questionsSince: (atMs: Long, except: String) -> Set<String>): Int {
        val others = questionsSince(k.startedAtMs, task) + all.filter { it.key != task && it.value.startedAtMs >= k.startedAtMs }.map { it.value.question.trim() }
        return (at + 1 until turns.size).firstOrNull { i -> turns[i].key == k.next || turns[i].startsTask || !turns[i].added && turns[i].userText?.trim().let { it != null && it in others } } ?: turns.size
    }

    /** The history has it, or another final reply. Never hides a fuller one from the agent. A steer may have moved it on. */
    fun covered(task: String, k: KeptReply, at: Int, turns: List<Turn>, all: Map<String, KeptReply>, hasOlder: Boolean, questionsSince: (atMs: Long, except: String) -> Set<String>): Boolean =
        // Its place isn't loaded: another task's answer says nothing about it. Only the part of a turn whose question is further back can be its own.
        if (at < 0) k.turn == null && hasOlder && k.text.isNotBlank() && turns.firstOrNull()?.let { t -> t.userKey == null && AnswerCheck.newEnough(t.endedAt, k.startedAtMs) && AnswerCheck.readIn(listOf(t), k.text) } == true
        else AnswerCheck.of(turns.subList(at, at + 1), listOf(k.text)).let { it == AnswerCheck.Result.There || (it == AnswerCheck.Result.Rewritten && !k.cut && k.turn != null) } || AnswerCheck.readIn(turns.subList(at, at + 1), k.text) ||
            turns.subList(at + 1, endOf(task, k, at, turns, all, questionsSince)).any { t -> AnswerCheck.plain(k.text).let { want -> val have = AnswerCheck.plain(t.answer); want == have || (want.length >= 40 && want in have) } } // below a steer it is the whole reply, not words that also occur there

    /** Puts the [kept] replies (by task) into [turns]. [live]: the tasks shown as live turns hold theirs themselves. */
    fun withKept(turns: List<Turn>, kept: Map<String, KeptReply>, live: Set<String>, hasOlder: Boolean, questionsSince: (atMs: Long, except: String) -> Set<String>): List<Turn> {
        val all = kept
        val mine = all.filterKeys { it !in live }.entries.sortedBy { it.value.startedAtMs }
        if (mine.isEmpty()) return turns
        val out = turns.toMutableList()
        val taken = HashSet<Int>()
        val own = mutableListOf<Turn>()
        for ((task, k) in mine) { // always compared with what the agent has, never with another kept reply
            val at = placeOf(k, turns, hasOlder)
            if (covered(task, k, at, turns, all, hasOlder, questionsSince)) continue
            if (at >= 0 && taken.add(at)) { out[at] = turns[at].copy(answer = ReplyMarkers.clean(k.text), cut = k.cut, endsWithAnswer = !k.cut, repliedAtMs = k.repliedAtMs ?: turns[at].repliedAtMs); continue }
            if (at < 0 && k.turn != null && hasOlder) continue // its place is known: further back than what is loaded
            own += Turn("kept-$task", null, k.question, log = emptyList(), answer = ReplyMarkers.clean(k.text), startedAt = k.startedAtMs / 1000.0, endedAt = null, repliedAtMs = k.repliedAtMs, sentAtMs = k.sentAtMs, cut = k.cut,
                notice = if (k.text.isBlank()) MISSING else "")
        }
        for (t in own) { val before = out.indexOfFirst { (it.startedAt ?: 0.0) > t.startedAt!! }; out.add(if (before < 0) out.size else before, t) }
        return out
    }

    /**
     * What to store for the [kept] replies (by task) now that the history's turns are [turns], in order: null to let one go (the
     * history has it), or the reply with its place written in. Tasks in [live] settle when they are merged; one whose place isn't loaded isn't listed.
     */
    fun settle(kept: Map<String, KeptReply>, turns: List<Turn>, live: Set<String>, hasOlder: Boolean, questionsSince: (atMs: Long, except: String) -> Set<String>): List<Pair<String, KeptReply?>> {
        val all = kept // as it is now: one that is settled still marks where another ends
        val out = mutableListOf<Pair<String, KeptReply?>>()
        for ((task, k) in all) {
            if (task in live) continue
            val at = placeOf(k, turns, hasOlder)
            if (covered(task, k, at, turns, all, hasOlder, questionsSince)) out += task to null
            else if (at >= 0) out += task to k.copy(turn = turns[at].key, next = k.next ?: turns.getOrNull(endOf(task, k, at, turns, all, questionsSince))?.key)
        }
        return out
    }
}

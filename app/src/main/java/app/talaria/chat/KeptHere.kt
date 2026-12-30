package app.talaria.chat

import app.talaria.AppGraph
import app.talaria.data.KeptReply
import app.talaria.history.Turn
import app.talaria.run.AnswerCheck
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi

/**
 * A chat's replies that the agent's history doesn't hold: the phone keeps each one until the history has it. Where they are shown is
 * [KeptPlacement]'s to say; this keeps them and lets them go, never one that another screen of the chat still needs.
 */
class KeptHere(
    private val graph: AppGraph,
    private val chat: WhichChat,
    /** The history's turns, as loaded. */
    private val turns: () -> List<Turn>,
    /** The history has older rows that aren't loaded. */
    private val hasOlder: () -> Boolean,
    /** The tasks this screen shows. */
    private val tasks: () -> List<RunTracker>,
    /** The same of the chat's other screens. */
    private val others: () -> List<KeptHere>,
) {
    /** By task. Shown in its turn, or as a turn of its own, until the agent's history has the reply. */
    val replies: Map<String, KeptReply> get() = chat.key?.let { graph.keptReplies.of(it) }.orEmpty()

    /** [turns] with these in them, but for those of the tasks shown [live]. */
    fun shownIn(turns: List<Turn>, live: Set<String>): List<Turn> = KeptPlacement.withKept(turns, replies, live, hasOlder(), ::questionsSince)

    /** The history has more now: those it holds go. */
    fun settle() {
        val all = replies // as it is now: one that is settled still marks where another ends
        if (all.isEmpty()) return
        val turns = turns()
        val live = tasks().mapTo(HashSet()) { it.localId } // those settle when they are merged
        KeptPlacement.settle(all, turns, live, hasOlder(), ::questionsSince).forEach { (task, reply) -> settle(all, task, reply) }
    }

    /** The turn [turnKey] takes the place of the live one of [s] in the same frame, so it must hold what could be read there. */
    fun keepIfMissing(turnKey: String, s: RunUi) {
        val turns = turns()
        val from = turns.indexOfFirst { it.key == turnKey }
        // Its own turns: a steer or a notice starts a new one, the question of another task ends them.
        val questions = graph.runs.otherQuestions(s)
        val own = turns.drop(from).let { l -> l.take(1) + l.drop(1).takeWhile { t -> t.added || !t.startsTask && t.userText?.trim().let { it == null || it !in questions } } }
        val reply = AnswerCheck.unsaved(own, s)?.let {
            KeptReply(s.userText, s.startedAtMs, it, own.last().key, cut = s.outcome != RunPhase.Done, repliedAtMs = s.repliedAtMs, sentAtMs = s.sentAtMs)
        }
        settle(replies, s.localId, reply)
    }

    /** Another screen of this chat may not have the rows this one has just read: a copy it shows, one of [all], stays as it is until it does. */
    private fun settle(all: Map<String, KeptReply>, task: String, reply: KeptReply?) {
        if (task in all && others().any { it.wouldLose(all, task, reply) }) return
        if (reply != replies[task]) chat.key?.let { graph.keptReplies.set(it, task, reply) }
    }

    /** With [reply] kept for [task] instead (null: none), this screen, by the rows it has, would no longer show what could be read. */
    private fun wouldLose(all: Map<String, KeptReply>, task: String, reply: KeptReply?): Boolean {
        if (tasks().any { it.localId == task }) return false // shown live here
        val turns = turns()
        return if (reply != null) reply.turn != null && hasOlder() && turns.none { it.key == reply.turn }
        else KeptPlacement.settle(all, turns, emptySet(), hasOlder(), ::questionsSince).none { (t, r) -> t == task && r == null }
    }

    /** What other tasks asked in this chat from [atMs] on, except [except] (see [KeptPlacement]). */
    private fun questionsSince(atMs: Long, except: String): Set<String> = graph.runs.questionsSince(chat.agentId, chat.sessionId, atMs, except)
}

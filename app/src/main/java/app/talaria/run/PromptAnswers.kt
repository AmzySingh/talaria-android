package app.talaria.run

import app.talaria.api.Prompt
import app.talaria.api.ProposedChange
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import app.talaria.run.RunTracker.OnItsWay
import java.util.concurrent.ConcurrentHashMap

/** Which of a task's prompts have an answer on its way, or are settled: one answer goes to one exact prompt, and a late status brings none back. */
internal class PromptAnswers {
    /** The exact prompt an answer is for: another command or file change under the same id is another one. [command] null: settled before this phone saw it. */
    private data class Exact(val id: String, val generation: Int?, val kind: Prompt.Kind, val command: String?, val change: ProposedChange?) {
        constructor(p: Prompt) : this(p.id, p.generation, p.kind, p.command, p.change)
        fun covers(p: Prompt) = id == p.id && (generation == null || p.generation == null || generation == p.generation) && kind == p.kind && (command == null || (command == p.command && change == p.change))
    }

    /** Prompts with an answer on its way, whatever sent it: a choice, Skip or own words, on any screen. */
    private val answering = ConcurrentHashMap<Exact, OnItsWay>()
    /** Prompts the agent has taken an answer to, or said are settled. */
    private val over = ConcurrentHashMap.newKeySet<Exact>()

    fun same(a: Prompt, b: Prompt) = Exact(a) == Exact(b)

    /** For a screen that opens meanwhile. */
    fun onItsWay(p: Prompt): OnItsWay? = answering[Exact(p)]

    /** This answer may go now. Null: another one is on its way, from whichever screen. [end] follows, always. */
    fun begin(p: Prompt, answer: String): OnItsWay? = OnItsWay(answer).takeIf { answering.putIfAbsent(Exact(p), it) == null }
    /** The agent has taken it. */
    fun taken(p: Prompt) { over += Exact(p) }
    fun end(p: Prompt, sent: OnItsWay, came: RunTracker.Result) {
        answering.remove(Exact(p))
        sent.came.complete(came)
    }

    /** The agent names only its id: what stands under it now ([open]), or what was there last. */
    fun settled(e: RunEvent.PromptSettled, open: List<Prompt>) {
        val any = Exact(e.promptId ?: return, e.generation, e.kind, null, null)
        val now = open.filter(any::covers)
        if (now.isNotEmpty()) now.forEach { over += Exact(it) }
        else if (over.none { it.id == any.id && it.kind == any.kind && (it.generation == null || any.generation == null || it.generation == any.generation) }) over += any
    }

    /** A status answer may have left the agent before the owner's own answer got there: without the questions that are [over] since. */
    fun unanswered(st: RunStatus): RunStatus {
        if (over.isEmpty()) return st
        val left = st.pending_controls.filterNot { o -> Prompt.parse(o)?.let { p -> over.any { it.covers(p) } } == true }
        if (left.size == st.pending_controls.size) return st
        return st.copy(pending_controls = left, status = if (st.status == "waiting_for_approval" && left.none { Prompt.parse(it)?.kind == Prompt.Kind.Approval }) "running" else st.status)
    }
}

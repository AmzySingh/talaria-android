package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.clean

/** WRITE-2: where a message goes while a task runs: into it ("Add now"), after it ("When it's done"), or after it only if it succeeds. */
enum class ComposeMode { Steer, Queue, IfOk }

/** WRITE-2: what Send does now, as the chips, the clock on it and the large box's title say it. */
enum class Goes(val words: String?) { Message(null), Now(null), Done("When it's done"), IfOk("If it succeeds"), Waiting("Add to what's waiting") }

/**
 * WRITE-2: "later", chosen for the words in the box and for the task that ran then. Both have to be the same still: with another task,
 * or none, it counts for nothing, and it goes once the words have gone or are taken out. Never saved.
 */
class Later internal constructor(internal val task: RunTracker, internal val ifOk: Boolean)

/**
 * What a tap on Send does with a message: the choices, the clock on Send, the large box's title and the send itself go by the same one.
 * It is for [task] (null: none runs): words never go into another one than they were shown to go into.
 * [ifOk]: only if that succeeds; with something waiting already they go as one message, by the first one's rule.
 */
data class SendPlan(val goes: Goes, val task: RunTracker? = null, val ifOk: Boolean = false, val made: Later? = null)

/** Decides a chat's [SendPlan], here and nowhere else: from the task at work and what the owner chose for the words in the box. Sends nothing. */
class SendPlans(
    /** The task a message could go into or after. */
    private val atWork: () -> RunTracker?,
) {
    private var later by mutableStateOf<Later?>(null)
    /** #57: what waits for Undo was sent to do this. Only the owner changes it, by a tap in the row. */
    private var sending by mutableStateOf<SendPlan?>(null)
    /** Counts the owner's own choices: what Send does has changed by itself when this hasn't. */
    var choices by mutableStateOf(0)
        private set

    var mode: ComposeMode
        get() = later?.takeIf { it.task === atWork() }.let { if (it == null) ComposeMode.Steer else if (it.ifOk) ComposeMode.IfOk else ComposeMode.Queue }
        set(m) {
            choices++
            later = if (m == ComposeMode.Steer) null else atWork()?.let { Later(it, m == ComposeMode.IfOk) }
            if (sending != null) sending = kept(planFor(atWork(), later)) // tapped while it waits for Undo: that is what happens
        }
    /** A choice tapped as [plan] was drawn: for that task, or for none. */
    fun choose(m: ComposeMode, plan: SendPlan) { if (plan.task === atWork()) mode = m }

    fun now(): SendPlan = sending?.let(::asItStands) ?: planFor(atWork(), later)

    /** #57: Send was tapped as [seen], and waits for Undo. */
    fun hold(seen: SendPlan) { sending = kept(seen) }
    /** That wait is over, or undone. Returns what it was to do by then. */
    fun release(): SendPlan? = sending.also { sending = null }

    /** The box is empty, so nothing is chosen for what is in it. */
    fun boxEmptied() { later = null }
    /** Words went for which [made] was chosen; the box may be on its next message by now. */
    fun went(made: Later) { if (later === made) later = null }

    /** "Later" stays that once it is sent, also if it was only so because the task couldn't take anything in yet. */
    private fun kept(p: SendPlan) =
        if (p.task == null || p.made != null || p.goes == Goes.Now || p.goes == Goes.Message) p else p.copy(made = Later(p.task, p.ifOk))
    /** What [p] comes to with the task as it is now: after another one that runs by then, never into it. */
    private fun asItStands(p: SendPlan): SendPlan {
        val t = atWork() ?: return p
        return if (t === p.task) planFor(t, p.made) else if (p.ifOk && p.task?.state?.value?.clean == false) p else planFor(t, Later(t, false))
    }

    fun planFor(t: RunTracker?, chosen: Later?): SendPlan {
        val s = t?.state?.value
        val c = chosen?.takeIf { it.task === t }
        // One a restart stopped is closed first, and the words go then (DEC-8); it didn't succeed, so what was to wait for that still says so and is kept back.
        if (s == null || s.outcome != null || s.lost && c?.ifOk != true) return SendPlan(Goes.Message, t)
        return when {
            c == null && canAdd(s) -> SendPlan(Goes.Now, t)
            s.queued != null -> SendPlan(Goes.Waiting, t, s.queuedIfOk, c)
            c?.ifOk == true -> SendPlan(Goes.IfOk, t, true, c)
            else -> SendPlan(Goes.Done, t, false, c)
        }
    }
    /** Not accepted yet (no run id), a task can't take anything in; nor one that is being stopped. */
    fun canAdd(s: RunUi): Boolean = s.runId != null && !s.stopping
}

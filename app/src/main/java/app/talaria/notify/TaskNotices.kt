package app.talaria.notify

import android.content.Context
import app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
import app.talaria.api.Prompt
import app.talaria.api.approvalDeadline
import app.talaria.data.AgentConfig
import app.talaria.history.AnswerCards
import app.talaria.run.ModelLimit
import app.talaria.run.QuestionText
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunRegistry
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.endingOf
import app.talaria.ui.chat.failureLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.util.Collections

/**
 * Decides every notice about a task: what it asks, that it was lost sight of, couldn't be sent or stopped, and how it ended. Each is
 * said once, only while nobody is looking, and taken back when it isn't true any more.
 */
class TaskNotices(
    private val context: Context,
    private val runs: RunRegistry,
    private val agents: StateFlow<List<AgentConfig>>,
    private val names: ChatNames,
    private val foreground: StateFlow<Boolean>,
    private val answerCards: StateFlow<Boolean>,
    private val prints: CommandPrints,
    /** The time since the phone started. */
    private val elapsed: () -> Long,
    private val deliver: (kind: NoticeKind, agentId: String) -> Delivery,
    /** With the app away the tasks go on without the phone: Android ended the service, or wouldn't let it start. */
    private val serviceGone: () -> Boolean,
    /** Android started the app only to look at helpers. */
    private val onlyChecking: () -> Boolean,
    /** What the agent reports about the limit of the provider this task went to. */
    private val limitOf: (RunUi) -> ModelLimit?,
) {
    /** The prompts, restarts and undone Stops that were said, or that aren't to be: each once. */
    private val promptNoticed = HashSet<String>()
    /** What the phone was told and what may have to be taken back: questions, unsent messages (by task), and the agents whose tasks it lost sight of. */
    private val asksSaid = HashSet<String>()
    private val unsentSaid = HashSet<String>()
    private val lostSaid = HashSet<String>()
    private val _alone = MutableStateFlow(false)
    /** Away with no service: the tasks go on without the phone, as "Lost touch with …" says. */
    val alone: StateFlow<Boolean> get() = _alone

    /**
     * The screen was left, but Android says the app is away only 1-2 s later (more on a slow phone). What happens in between is
     * said once it is away, or never if the owner is back first: then they see it. Tasks end on another thread: changed only under
     * [endedLeaving]'s lock, so none is lost and none stays behind for a later leaving.
     */
    @Volatile private var leaving = false
    private val endedLeaving = ArrayList<RunTracker>()
    fun leaving(now: Boolean) {
        if (leaving == now) return
        synchronized(endedLeaving) { leaving = now; if (!now) endedLeaving.clear() }
        if (!now) { runs.states.value.let { stopNotices(it); unsentNotices(it) } } // seen: not said when they leave later
    }
    /** The app is away now: the tasks that ended since the screen was left, once. Their end is still to be said ([ended]). */
    fun endedWhileLeaving(): List<RunTracker> = synchronized(endedLeaving) { endedLeaving.toList().also { endedLeaving.clear() } }

    /** Looks at every task, each time one changes and as the app comes and goes. */
    fun onStates(states: List<RunUi>) {
        takeBackAsks(states)
        joinedAsks(states)
        unsentNotices(states)
        lostNotices(states)
        stopNotices(states)
        if (foreground.value) return
        restartNotices(states)
        askNotices(states)
    }

    /** What still waits is to be said again. */
    fun forgetAsks() {
        promptNoticed.clear()
        asksSaid.clear()
        heard.clear()
    }
    /**
     * What was up as Android started the app: said before it closed it, and not read again so far. Looked at once, now: the app may take
     * a notice away itself before its prompt is read, as each task's come one after another.
     */
    private val heard = HashSet(Notifier.abouts(context))
    /** Whether [p] was, once: what is asked under its number after that is new. */
    private fun wasHeard(localId: String, p: Prompt): Boolean {
        val number = numberOf(localId, p)
        val those = heard.filter { it == number || it.startsWith("$number|") }.toSet()
        heard.removeAll(those)
        return those.any { isAbout(it, localId, p) }
    }

    private fun restartNotices(states: List<RunUi>) {
        for (s in states.filter { it.phase == RunPhase.Unknown }) {
            val sid = s.sessionId ?: continue
            if (!promptNoticed.add(s.localId + "|unknown")) continue
            if (deliver(NoticeKind.Trouble, s.agentId) == Delivery.Skip) continue
            Notifier.notice(context, Notifier.CH_ATTENTION,
                names.titled("Agent restarted", s.agentId, sid, s.userText), names.about(s.agentId, "Open the chat to go on."), s.agentId, sid)
        }
    }

    // ---------------------------------------------------------------- approvals and questions

    /** An approval by its command too: another one under the same number is another request, with a notice of its own. */
    private fun askKey(localId: String, p: Prompt): String =
        prints.of(p)?.takeIf { p.kind == Prompt.Kind.Approval }?.let { "${numberOf(localId, p)}|$it" } ?: numberOf(localId, p)
    private fun numberOf(localId: String, p: Prompt) = "$localId|${p.id}|${p.generation}"
    /** [about] is [p], as far as can be told: a notice from an older version, or from before the prints' key was lost, tells only its number. */
    private fun isAbout(about: String, localId: String, p: Prompt): Boolean {
        val number = numberOf(localId, p)
        if (about == number) return true
        val print = about.removePrefix("$number|")
        return print != about && (!prints.knows(print) || print == prints.of(p))
    }
    /** All that waits for the owner in the chat of [s], whichever of its tasks asks. Of a task that wasn't read again yet, what was up. */
    private fun waiting(states: List<RunUi>, s: RunUi): Set<String> {
        val open = states.filter { it.outcome == null && it.agentId == s.agentId && it.sessionId == s.sessionId }
        val unread = open.filter { !it.hadPrompt }.map { it.localId + "|" }
        return open.flatMap { o -> o.prompts.map { askKey(o.localId, it) } }.toSet() + heard.filter { k -> unread.any { k.startsWith(it) } }
    }

    /** The first prompt of each task, and every approval: a question waits for its turn, what may run out does not. */
    private fun askNotices(states: List<RunUi>) {
        for (s in states.filter { it.outcome == null && !it.sendFailed && it.runId != null }) {
            val sid = s.sessionId ?: continue
            for ((n, p) in s.prompts.withIndex()) if (n == 0 || p.kind == Prompt.Kind.Approval) {
                if (!promptNoticed.add(askKey(s.localId, p))) continue
                val quiet = wasHeard(s.localId, p)
                val tapped = promptNoticed.filter { it != askKey(s.localId, p) && isAbout(it, s.localId, p) }
                // Known by its number alone and tapped just now: from here on it is this command, and another one is said.
                if (promptNoticed.removeAll(tapped.toSet())) continue
                if (deliver(NoticeKind.Ask, s.agentId) == Delivery.Skip) continue // never said later either
                askNotice(s, sid, p, waiting(states, s), quiet)
            }
        }
    }

    /** [quiet]: Android closed the app since it was said. It is put up again for what its buttons need, and was heard already. */
    private fun askNotice(s: RunUi, sid: String, p: Prompt, waiting: Set<String>, quiet: Boolean) {
        val key = askKey(s.localId, p)
        val approval = p.kind == Prompt.Kind.Approval
        val title = names.chat(s.agentId, sid, s.userText)
        val tracker = runs.trackers.value.firstOrNull { it.localId == s.localId }
        val line = names.titled(if (approval) "Needs your approval" else "Has a question", s.agentId, sid, s.userText)
        val countdown = if (approval) countdown(p, s.agentId, tracker) else null
        asksSaid.add(key)
        joined.remove(key)
        val asked = if (approval) shortened(p.command.ifBlank { p.description }) else QuestionText.question(p)
        Notifier.notice(context, Notifier.CH_ATTENTION, line, names.agentSays(s.agentId, asked), s.agentId, sid,
            // Only a prompt with a number can be named exactly. Without one there is no Deny.
            deny = if (approval && p.generation != null && s.runId != null && "deny" in p.choices)
                tracker?.address?.let { Notifier.Deny(it, s.runId, p.id, p.generation, title, key, prints.of(p)) } else null,
            // In a place of its own: Android's timer on it can never cancel a later notice of the chat, and in the chat's own place it would
            // replace, or be replaced by, a question that is never said again.
            tag = if (approval) Notifier.approvalTag(p.id, p.generation) else null,
            quiet = quiet, countdown = countdown, about = key, keep = waiting,
            // One question on its own can be answered there; with more waiting, the chat shows which comes first.
            answer = if (s.prompts.size == 1) answerable(p, tracker?.address, s.runId, key, title) else null)
    }

    private fun countdown(p: Prompt, agentId: String, tracker: RunTracker?): Notifier.Countdown? {
        val estimate = agents.value.firstOrNull { it.id == agentId }?.approvalTimeoutMinutes ?: DEFAULT_APPROVAL_TIMEOUT_MINUTES
        val deadline = p.approvalDeadline(estimate) ?: return null
        // Same monotonic elapsedRealtime clock as Prompt.observedElapsedMs (tracker.elapsedMs() is authoritative).
        val left = deadline.atElapsedMs - (tracker?.elapsedMs() ?: elapsed())
        return if (left > 0) Notifier.Countdown(left, estimated = deadline.estimated) else null
    }

    private val joined = HashSet<String>()
    /** #159: another prompt came while a question waits: its notice can't be answered on any more, it only opens the chat, which shows both. */
    private fun joinedAsks(states: List<RunUi>) {
        for (s in states) if (s.outcome == null && s.prompts.size > 1) for (p in s.prompts.filter { it.kind == Prompt.Kind.Clarify }) {
            val k = askKey(s.localId, p)
            if (!joined.add(k) || !Notifier.answerable(context, k)) continue
            Notifier.notice(context, Notifier.CH_ATTENTION, names.titled("Has a question", s.agentId, s.sessionId, s.userText),
                names.agentSays(s.agentId, QuestionText.question(p)), s.agentId, s.sessionId ?: continue, quiet = true, about = k, keep = waiting(states, s))
        }
    }

    /** A question answered elsewhere, or whose task is over, asks for nobody any more: its notice goes, what came in its place stays. */
    private fun takeBackAsks(states: List<RunUi>) {
        if (asksSaid.isEmpty()) return
        val open = states.filter { it.outcome == null }
        // Asked before Android closed the app, and its task not read again so far: it may still be open.
        val unread = states.filter { it.outcome == null && !it.hadPrompt }.map { it.localId + "|" }
        for (k in asksSaid.toList()) {
            if (unread.any { k.startsWith(it) } || open.any { s -> s.prompts.any { isAbout(k, s.localId, it) } }) continue
            asksSaid.remove(k)
            Notifier.withdraw(context, about = k)
        }
    }

    /** Android may have started the app just for a Deny: what it is about, read again, isn't said again meanwhile. False: it is on its way already. */
    fun denyingFromNotice(about: String): Boolean {
        promptNoticed.add(about)
        return denying.add(about)
    }
    fun deniedFromNotice(about: String) { denying.remove(about) }
    /** On their way from a notice. */
    private val denying = HashSet<String>()

    /** #159: the questions answered from their notice since the app started. */
    private val answeredFromNotice = HashSet<String>()
    /**
     * An answer was given on the notice about [about]. False: a second one (a double tap, or two of its buttons), so it isn't sent.
     * The question has been said: it isn't again when its task is read for this, after Android closed the app.
     */
    fun answeringFromNotice(about: String): Boolean {
        promptNoticed.add(about)
        asksSaid.add(about)
        return answeredFromNotice.add(about)
    }

    // ---------------------------------------------------------------- what went wrong

    /** A message that failed to go out while nobody was looking. Said once; sent again, taken back or thrown away, the notice goes. */
    private fun unsentNotices(states: List<RunUi>) {
        val failed = states.filter { it.sendFailed }
        for (id in unsentSaid - failed.map { it.localId }.toSet()) { unsentSaid.remove(id); Notifier.withdraw(context, about = "unsent|$id") }
        if (leaving && foreground.value) return // looked at again once the app is away, or the owner back
        for (s in failed) {
            if (runs.trackers.value.firstOrNull { it.localId == s.localId }?.justFailed != true || !unsentSaid.add(s.localId)) continue
            if (foreground.value || deliver(NoticeKind.Trouble, s.agentId) == Delivery.Skip) continue
            // A new chat isn't on the agent yet: there is only the app to open.
            val open = if (s.sessionId != null) "Open the chat" else "Open Talaria"
            Notifier.notice(context, Notifier.CH_ATTENTION,
                names.titled(if (s.maybe) "Message may not have arrived" else "Message not sent", s.agentId, s.sessionId, s.userText),
                names.about(s.agentId, if (s.maybe) "$open to check." else "$open to try again."), s.agentId, s.sessionId,
                tag = Notifier.UNSENT, about = "unsent|${s.localId}")
        }
    }

    /**
     * Tasks the phone stopped following while away: given up after a long time without the agent, or Android ended the service.
     * Said once for each agent, without sound, until the app is back in front or they are followed again.
     */
    private fun lostNotices(states: List<RunUi>) {
        val alone = !foreground.value && serviceGone()
        _alone.value = alone
        if (onlyChecking()) return
        val lost = if (foreground.value) emptySet() else states.filter {
            // One that waits for an answer has said so already, and one of a restarted agent has its own notice.
            it.outcome == null && !it.sendFailed && it.runId != null && it.prompts.isEmpty() && it.phase != RunPhase.Unknown && (it.parked || alone)
        }.map { it.agentId }.toSet()
        for (a in lostSaid - lost) { lostSaid.remove(a); Notifier.withdraw(context, about = "lost|$a") }
        for (a in lost) {
            val name = agents.value.firstOrNull { it.id == a }?.name ?: continue
            if (!lostSaid.add(a) || deliver(NoticeKind.Trouble, a) == Delivery.Skip) continue
            Notifier.notice(context, Notifier.CH_DONE, "Lost touch with $name", "It may still be working. Open Talaria to check.", a, null,
                tag = Notifier.LOST, quiet = true, about = "lost|$a")
        }
    }

    /** A Stop that nobody waited for and that didn't go through: the task goes on. */
    private fun stopNotices(states: List<RunUi>) {
        if (leaving && foreground.value) return // as for unsent messages
        for (s in states) { // the chat's log says so too
            if (s.outcome != null || s.sendFailed || s.runId == null || !s.stopUndone || !promptNoticed.add(s.localId + "|stop")) continue
            sayStop(s.localId, ends = false) { // it goes on: its end isn't that tap's doing
                val sid = s.sessionId
                // With the app open the chat says it: only "Stopping it." goes, which isn't true any more.
                if (foreground.value || sid == null) Notifier.withdraw(context, about = Notifier.stopAbout(s.localId))
                else Notifier.notice(context, Notifier.CH_DONE, names.titled("Stop didn't go through", s.agentId, sid, s.userText),
                    names.about(s.agentId, "Open the chat to try again."), s.agentId, sid, tag = Notifier.stoppedTag(s.localId), plain = Notifier.Plain.NeedsYou)
            }
        }
    }

    // ---------------------------------------------------------------- a task's end

    /**
     * The tasks stopped from their notice whose end is still to be said, and whether it has come. One tap, one notice: the end takes
     * the place of "Stopping it.", which never comes after it. Tasks end on another thread: only with its own lock held.
     */
    private val stopTaps = LinkedHashMap<String, Boolean>()
    fun stopTapped(localId: String) {
        synchronized(stopTaps) {
            stopTaps.getOrPut(localId) { false }
            if (stopTaps.size > 50) stopTaps.remove(stopTaps.keys.first())
        }
    }
    /** Says ([say]) what became of that tap, unless the task has ended since. [ends]: its end is still to come, in this one's place. */
    fun sayStop(localId: String?, ends: Boolean, say: () -> Unit) {
        synchronized(stopTaps) {
            if (localId != null && stopTaps[localId] == true) return
            if (!ends && localId != null) stopTaps.remove(localId)
            say()
        }
    }

    private val noticed = Collections.synchronizedSet(LinkedHashSet<String>())
    /** One notice per task's end, however often it is seen to end. */
    private fun claimNotice(key: String): Boolean = synchronized(noticed) {
        noticed.add(key).also { if (noticed.size > 500) noticed.remove(noticed.first()) }
    }

    /** The task is over: what it asked goes, and "Done · {chat title}" is said if you're elsewhere (§8). */
    fun ended(t: RunTracker) {
        val s = t.state.value
        val sid = s.sessionId ?: return
        Notifier.withdraw(context, prefix = "${s.localId}|") // its questions are over, also one asked before a restart of the app
        synchronized(stopTaps) {
            val stop = Notifier.stopAbout(s.localId)
            val tapped = s.localId in stopTaps || Notifier.isUp(context, stop) // up: tapped before Android closed the app
            if (tapped) stopTaps[s.localId] = true
            if (!sayEnd(t, s, sid, tapped)) Notifier.withdraw(context, about = stop)
        }
    }

    /** [tapped]: it was stopped from its notice, so its end is said there, always, and quietly if it did stop. False: nothing was said. */
    private fun sayEnd(t: RunTracker, s: RunUi, sid: String, tapped: Boolean): Boolean {
        if (names.gone(s.agentId, sid)) return false // deleted as it ended
        if (synchronized(endedLeaving) { foreground.value.also { if (it && leaving) endedLeaving += t } }) return false // the chat (or the list) shows it; no need to buzz
        if (t.suppressNotice) return false // #181: user cancelled a pending compression retry
        if (!claimNotice("run|${s.runId ?: s.localId}")) return false
        val state = when {
            s.expired -> "Finished" // we didn't see how it ended; the chat shows the real result
            s.outcome == RunPhase.Cancelled -> "Stopped"
            // An empty reply has a failure's card in the chat, and says so in the list.
            s.outcome == RunPhase.Done && s.error !is RunError.Failed -> "Done"
            else -> "Couldn't finish"
        }
        val failed = state == "Couldn't finish"
        val how = deliver(if (failed) NoticeKind.Trouble else NoticeKind.Reply, s.agentId)
        if (how == Delivery.Skip && !tapped) return false
        val quiet = how != Delivery.Post || (tapped && state == "Stopped")
        // Another task of the chat waits for the owner: its approval or question is said once only, so this goes beside it.
        val asks = runs.trackers.value.any { o ->
            o.localId != s.localId && o.state.value.let { it.agentId == s.agentId && it.sessionId == sid && it.outcome == null && it.prompts.isNotEmpty() }
        }
        val tag = if (tapped) Notifier.stoppedTag(s.localId) else if (asks) Notifier.ENDED else null
        if (tag == null) Notifier.cancelEnded(context, s.agentId, sid)
        // By Hermes's own word on the step, the same as its row in the list says. A task that failed, by an empty reply too, says that instead.
        val missed = if (failed) null else endingOf(s, 0) { null }.takeIf { it.missed }?.let { if (it.approvals > 0) "approval" else "question" }
        if (missed != null) {
            Notifier.notice(context, Notifier.CH_DONE, names.chat(s.agentId, sid, s.userText), names.agentSays(s.agentId, "finished, but missed your $missed"),
                s.agentId, sid, tag = tag, quiet = quiet, plain = Notifier.Plain.Finished)
            return true
        }
        val preview = finishedPreview(AnswerCards.plain(s.finalText, answerCards.value))
        Notifier.notice(context, Notifier.CH_DONE, names.titled(state, s.agentId, sid, s.userText),
            if (failed) failedSays(s, preview) else names.agentSays(s.agentId, preview), s.agentId, sid, tag = tag, quiet = quiet,
            plain = when (state) { "Done" -> Notifier.Plain.Finished; "Couldn't finish" -> Notifier.Plain.Failed; else -> Notifier.Plain.Update })
        return true
    }

    /** "{agent}: {why}", why in the words of its card in the chat, then the start of a reply on a line of its own. */
    private fun failedSays(s: RunUi, preview: String?): String {
        val name = names.agent(s.agentId)
        val why = failureLine(s.error, name, limitOf(s)) ?: return names.agentSays(s.agentId, preview)
        // "Homelab is signed out of its model" names the agent already.
        return (if (why.startsWith("$name ")) why else names.agentSays(s.agentId, why)) + preview?.let { "\n$it" }.orEmpty()
    }

    /**
     * Notices still up from before Android closed the app are this one's to take back too, by the same rules. Only once the
     * tasks are followed again: until then an unsent message looks like one that is gone.
     */
    suspend fun takeOverFromBefore() {
        runs.states.first { l -> runs.trackers.value.all { t -> l.any { it.localId == t.localId } } }
        for (about in Notifier.abouts(context)) when {
            about.startsWith("lost|") -> lostSaid += about.removePrefix("lost|")
            about.startsWith("unsent|") -> unsentSaid += about.removePrefix("unsent|")
            // The end of a task that is still followed takes its place ([ended]); of any other none comes.
            about.startsWith("stop|") ->
                if (runs.states.value.none { Notifier.stopAbout(it.localId) == about && it.outcome == null }) Notifier.withdraw(context, about = about)
            about.startsWith("${Notifier.REPORT}|") -> { } // goes when its chat is seen
            else -> asksSaid += about
        }
        runs.states.value.let { takeBackAsks(it); unsentNotices(it); lostNotices(it) }
    }
}

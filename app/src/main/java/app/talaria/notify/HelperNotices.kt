package app.talaria.notify

import android.content.Context
import app.talaria.data.AppStore
import app.talaria.data.chatKey
import app.talaria.helpers.OpenStep
import app.talaria.helpers.StepEnd
import app.talaria.history.AnswerCards
import app.talaria.run.LogItem
import app.talaria.run.RunRegistry
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

/** The notices about helpers (sub-agents): one that finished while its task goes on, and what became of those that outlive it. */
class HelperNotices(
    private val context: Context,
    private val runs: RunRegistry,
    private val store: AppStore,
    private val names: ChatNames,
    private val prefs: StateFlow<NotifyPrefs>,
    private val answerCards: StateFlow<Boolean>,
    private val deliver: (kind: NoticeKind, agentId: String) -> Delivery,
) {
    /** #132: helpers (by task and step) seen working in this process. Only those seen working can be said to have finished: a replay after a restart says nothing. */
    private val working = HashSet<String>()

    /** #132: the helpers that finished since the last look, with their task. Nothing is followed while the owner hasn't asked for them. */
    fun finished(states: List<RunUi>): List<Pair<RunUi, LogItem.Tool>> {
        if (!prefs.value.helpers) { working.clear(); return emptyList() }
        val done = ArrayList<Pair<RunUi, LogItem.Tool>>()
        for (s in states) for (item in s.log) {
            if (item !is LogItem.Tool || !item.helper) continue
            val key = s.localId + "|" + item.id
            when (item.status) {
                // Waiting: an approval came while it worked (the log marks the step under way so): not its end.
                StepStatus.Running, StepStatus.Waiting -> working.add(key)
                // A task that ended closes its steps itself: its own notice says how it ended, not each helper's. So does one the owner is stopping.
                else -> if (working.remove(key) && s.outcome == null && !s.stopping) done += s to item
            }
        }
        if (working.isNotEmpty()) {
            val ids = states.mapTo(HashSet()) { it.localId + "|" }
            working.retainAll { k -> ids.any { k.startsWith(it) } }
        }
        return done
    }

    /** #132: "A helper finished · {chat}", beside the chat's other notice. Only its title: what the helper said stays in the chat. */
    fun sayFinished(done: List<Pair<RunUi, LogItem.Tool>>) {
        for ((s, item) in done) {
            val sid = s.sessionId ?: continue
            val how = deliver(NoticeKind.Helper, s.agentId)
            if (how == Delivery.Skip) continue
            val what = if (item.status == StepStatus.Fail) "A helper couldn't finish" else "A helper finished"
            Notifier.notice(context, Notifier.CH_DONE, names.titled(what, s.agentId, sid, s.userText), names.agentSays(s.agentId, null), s.agentId, sid,
                tag = Notifier.HELPER, quiet = how == Delivery.Quiet)
        }
    }

    /** #222: what became of helpers after their chat's reply. The chat is unread, also with these notices off; an end is never said to have gone well. */
    suspend fun ended(s: OpenStep, end: StepEnd, words: String?) {
        if (names.gone(s.agent, s.chat)) return
        val key = chatKey(s.agent, s.chat)
        if (!runs.endedOffTheList(key)) try { store.setUnread(key, true) } catch (_: IOException) { }
        val how = deliver(NoticeKind.Reply, s.agent)
        if (how == Delivery.Skip) return
        val (state, text) = when (end) {
            StepEnd.Reported -> "Helper reported back" to
                names.agentSays(s.agent, finishedPreview(AnswerCards.plain(words.orEmpty(), answerCards.value)))
            StepEnd.Unfinished -> "Helper didn't finish" to names.about(s.agent, "Open the chat to look.")
            StepEnd.Stopped -> "Helper stopped" to "${names.agent(s.agent)} restarted while it worked. Nobody knows if it finished."
            StepEnd.NoNews -> "Talaria stopped watching" to names.agentSays(s.agent, "no news for a day. Open the chat to look.")
        }
        // A new chat gets its name later, and may not be in the list the phone has saved: the agent, which just answered, has the newest.
        val title = (if (end == StepEnd.NoNews) null else names.now(s.agent, s.chat)) ?: names.chat(s.agent, s.chat, "")
        Notifier.notice(context, Notifier.CH_DONE, "$state · $title", text, s.agent, s.chat, tag = Notifier.reportTag(s.id),
            quiet = how == Delivery.Quiet, about = Notifier.reportAbout(s.key),
            plain = if (end == StepEnd.Unfinished) Notifier.Plain.Failed else Notifier.Plain.Update)
    }
}

package app.talaria.notify

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import app.talaria.AppGraph
import app.talaria.TalariaApp
import app.talaria.api.Prompt
import app.talaria.data.Drafts
import app.talaria.data.SavedAnswer
import app.talaria.data.chatKey
import app.talaria.run.QuestionText
import app.talaria.run.RunTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 1.12.0 (#159): an answer on a question's notice: one of its choices, or typed. Sent once, to exactly that question. Never an approval's. */
class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val graph = (ctx.applicationContext as? TalariaApp)?.graph ?: return
        val tap = AnswerTap.read(i) ?: return
        val pending = goAsync()
        graph.scope.launch {
            try { answerAndSay(ctx, graph, tap) } finally { pending?.finish() }
        }
    }
}

/** What was tapped: about which question ([a]) of which chat, and the answer. [typed]: in the owner's own words, else a choice exactly as offered. */
internal class AnswerTap(val agent: String, val session: String, val a: Notifier.Answer, val words: String, val typed: Boolean) {
    companion object {
        fun read(i: Intent): AnswerTap? {
            val a = Notifier.Answer(i.getStringExtra("address") ?: return null, i.getStringExtra("run") ?: return null, i.getStringExtra("prompt") ?: return null, i.getIntExtra("generation", -1),
                i.getIntExtra("asked", 0), i.getStringExtra("about") ?: return null, i.getStringExtra("chat").orEmpty())
            val typed = i.getBooleanExtra("typed", false)
            // Reply's intent can be filled in: it must still be about what its address says, which can't be.
            val address = i.data?.pathSegments.orEmpty()
            if (address.dropLast(1) != listOf(i.getStringExtra("agent"), a.runId, a.promptId, a.generation.toString(), a.asked.toString()) || (address.last() == "typed") != typed) return null
            val words = if (typed) RemoteInput.getResultsFromIntent(i)?.getCharSequence(Notifier.WORDS)?.toString().orEmpty().trim() else i.getStringExtra("choice").orEmpty()
            return AnswerTap(i.getStringExtra("agent") ?: return null, i.getStringExtra("session") ?: return null, a, words, typed)
        }
    }
}

/** Neither the phone nor its lock screen (also one without a PIN) is in the way. */
internal fun phoneOpen(ctx: Context): Boolean = ctx.getSystemService(KeyguardManager::class.java)?.let { !it.isDeviceLocked && !it.isKeyguardLocked } == true

/** The question and its choices, as a print: the same id asking something else is another question. */
private fun printOf(p: Prompt): Int = listOf(p.question, p.choices, p.multiSelect).hashCode()

/** Android shows three buttons, and cuts long words on them. */
private const val BUTTONS = 3
private const val BUTTON_MAX = 20

/**
 * What the notice of [p] can take: a button for each choice if they are few and short, and the owner's own words where a button
 * is left for that. Null, so only the chat opens: an approval, always; several choices at once; a question that can't be named exactly.
 */
internal fun answerable(p: Prompt, address: String?, runId: String?, about: String, chat: String): Notifier.Answer? {
    if (p.kind != Prompt.Kind.Clarify || p.multiSelect || p.generation == null || p.question.isBlank() || address == null || runId == null) return null
    val labels = p.choices.indices.map { QuestionText.choice(p, it) }
    val buttons = labels.size <= BUTTONS && labels.all { (l, _) -> l.isNotBlank() && l.length <= BUTTON_MAX && '\n' !in l }
    return Notifier.Answer(address, runId, p.id, p.generation, printOf(p), about, chat,
        choices = if (buttons) labels.mapIndexed { i, (l, _) -> l to p.choices[i] } else emptyList(), typed = !buttons || labels.size < BUTTONS,
        detail = labels.joinToString("") { (l, first) -> "\n• " + l.trim().replace(Regex("\\s+"), " ") + if (first) " (recommended)" else "" })
}

/** What became of it. Nothing is called sent, or not sent, that isn't known to be. */
internal enum class Answered(val words: String) {
    Sent("Your answer was sent."),
    Closed("That question has closed. Nothing was sent."),
    /** It closed as the answer was on its way, or the agent didn't take it any more. */
    TooLate("That question had closed. Your answer may not count."),
    Busy("Another answer is on its way. This one wasn't sent."),
    Unreachable("The agent couldn't be reached. Nothing was sent. Open the chat to answer."),
    InChat("Nothing was sent. Open the chat to answer."),
    Unsure("It isn't known whether your answer arrived. Open the chat to check."),
}

/**
 * All that comes before the send has this long, together. Past it nothing is sent. The send has what is left of [ALL_MS]: Android
 * soon ends what a tap on a notice started.
 */
private const val BEFORE_MS = 6_000L
private const val ALL_MS = 8_000L

/** Sends it and says what happened in the chat's notice. Typed words that didn't surely arrive are kept in the chat, as those typed there. */
internal suspend fun answerAndSay(ctx: Context, graph: AppGraph, t: AnswerTap) {
    // A second tap: the first says what became of it. What was typed isn't lost.
    if (!graph.notices.answeringFromNotice(t.a.about)) { if (t.typed) { withTimeoutOrNull(1_000) { graph.drafts.loaded() }; keep(graph, t) }; return }
    val r = answerKeeping(graph, t)
    if (graph.names.gone(t.agent, t.session)) { Notifier.withdraw(ctx, about = t.a.about); return }
    // Its task's next question, or its end, is up already: that says it was sent. Another task's says nothing about it.
    if (r == Answered.Sent && Notifier.wentOn(ctx, t.agent, t.session, t.a.about)) return
    val run = graph.runs.trackers.value.firstOrNull { it.address == t.a.address && it.state.value.runId == t.a.runId }?.state?.value
    val open = run?.prompts.orEmpty().any { t.a.isAbout(it) }
    // Its task asks something else now, or is over: that is about to be said in the question's place, so this goes beside it.
    // While the question is open this takes its place, and its buttons go.
    val next = r != Answered.Sent && run != null && !open && (run.outcome != null || run.prompts.isNotEmpty())
    val kept = when {
        !t.typed || t.words.isBlank() || r == Answered.Sent -> ""
        // Nothing is on its way, so the question's box still holds them when the chat is opened.
        open && (r == Answered.InChat || r == Answered.Unreachable) -> " Your words are there, with the question."
        else -> " Your words are kept in the chat."
    }
    Notifier.notice(ctx, Notifier.CH_DONE, t.a.chat, r.words + kept, t.agent, t.session, tag = if (next) Notifier.ANSWER else null, quiet = r == Answered.Sent, over = t.a.about,
        plain = if (r == Answered.InChat || r == Answered.Unreachable || r == Answered.Unsure) Notifier.Plain.NeedsYou else Notifier.Plain.Update)
}

private fun Notifier.Answer.isAbout(p: Prompt) = p.id == promptId && p.generation == generation
private fun SavedAnswer.isFor(a: Notifier.Answer) = promptId == a.promptId && generation == a.generation

/** After anything typed for that question in the chat. Saved at once: Android may end the app as soon as this is done. */
private suspend fun keep(graph: AppGraph, t: AnswerTap) {
    if (t.words.isBlank()) return
    graph.drafts.update(chatKey(t.agent, t.session)) { d ->
        val had = d.answers.firstOrNull { it.isFor(t.a) && !it.sending }
        d.copy(answers = d.answers - listOfNotNull(had).toSet() + SavedAnswer(t.a.promptId, t.a.generation, Drafts.joined(had?.text.orEmpty(), t.words)))
    }
    withTimeoutOrNull(1_000) { saved(graph) }
}
private suspend fun saved(graph: AppGraph) { try { graph.drafts.flush() } catch (_: java.io.IOException) { } } // a full phone: still in the app

/** As the chat does with an answer typed there: saved before it goes, and dropped only once the agent has it. */
private suspend fun answerKeeping(graph: AppGraph, t: AnswerTap): Answered {
    if (!t.typed || t.words.isBlank()) return answer(graph, t.agent, t.a, t.words, t.typed)
    val key = chatKey(t.agent, t.session)
    val posting = SavedAnswer(t.a.promptId, t.a.generation, t.words, sending = true)
    val r = answer(graph, t.agent, t.a, t.words, typed = true) {
        graph.drafts.loaded()
        if (graph.drafts[key].answers.any { it.isFor(t.a) && it.sending }) return@answer Answered.Busy
        graph.drafts.update(key) { it.copy(answers = it.answers + posting) }
        saved(graph)
        null
    }
    graph.drafts.update(key) { d -> d.copy(answers = d.answers.filterNot { it === posting }) }
    // Also when it is still on its way: what the notice says of them stays true.
    // Sent, the saved copy goes now as well: Android ending the app here would bring the words back as "wasn't confirmed".
    if (r != Answered.Sent) keep(graph, t) else withTimeoutOrNull(1_000) { saved(graph) }
    return r
}

/** The question's task, or why nothing can be sent. */
private class Ready(val no: Answered?, val task: RunTracker? = null)

/**
 * Everything is looked at again now, then it goes the way of the card in the chat ([RunTracker.answer]), which never sends two.
 * [first]: what else comes before the send. Only an answer whose send has begun is ever [Answered.Unsure].
 */
internal suspend fun answer(graph: AppGraph, agentId: String, a: Notifier.Answer, words: String, typed: Boolean, first: suspend () -> Answered? = { null }): Answered {
    val began = android.os.SystemClock.elapsedRealtime()
    fun spent() = android.os.SystemClock.elapsedRealtime() - began
    val ready = try { withTimeoutOrNull(BEFORE_MS) { first()?.let { Ready(it) } ?: lookAgain(graph, agentId, a, words) } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val task = (ready ?: return Answered.InChat).let { it.task ?: return it.no ?: Answered.InChat }
    // From here to the send nothing waits. Both locks again, and the clock: Android may have held the app still meanwhile.
    if (spent() > BEFORE_MS || !phoneOpen(graph.context) || Notifier.private) return Answered.InChat
    val p = task.state.value.prompts.firstOrNull { it.kind == Prompt.Kind.Clarify && a.isAbout(it) }?.takeIf { printOf(it) == a.asked && (typed || words in it.choices) } ?: return Answered.Closed
    if (task.state.value.prompts.size != 1) return Answered.InChat // another came since: the chat shows both
    return try {
        when (withTimeoutOrNull(ALL_MS - spent()) { task.answer(p, words, shown = if (typed) words else QuestionText.choice(p, p.choices.indexOf(words)).first) }) {
            RunTracker.Result.Ok -> Answered.Sent
            RunTracker.Result.Gone -> Answered.TooLate
            RunTracker.Result.Busy -> Answered.Busy
            RunTracker.Result.Failed, null -> Answered.Unsure // lost, never left, or still on its way: it isn't known which
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { Answered.Unsure }
}

private suspend fun lookAgain(graph: AppGraph, agentId: String, a: Notifier.Answer, words: String): Ready {
    val inChat = Ready(Answered.InChat)
    if (words.isBlank()) return inChat // an empty answer would skip the question
    // The phone is locked, or app lock is on (turned on since, or not known yet): nothing is done from a notice.
    suspend fun closed() = !phoneOpen(graph.context) || Notifier.private || runCatching { graph.store.settings.first().appLock }.getOrDefault(true)
    graph.lock.known.first { it }
    for (i in 1..10) if (!phoneOpen(graph.context)) delay(100) // just unlocked for this: the lock screen is still going
    if (closed() || graph.agents.value.none { it.id == agentId && it.baseUrl == a.address }) return inChat
    // After Android closed the app its tasks take a moment to be back, and what they ask must be read.
    val task = graph.runs.trackers.mapNotNull { l -> l.firstOrNull { t -> t.address == a.address && t.state.value.let { it.runId == a.runId && it.agentId == agentId } } }.first()
    if (task.state.value.let { s -> s.outcome == null && s.prompts.none { a.isAbout(it) } } && !task.look()) return Ready(Answered.Unreachable)
    return if (closed()) inChat else Ready(null, task)
}

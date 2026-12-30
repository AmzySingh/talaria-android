package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.Prompt
import app.talaria.data.Drafts
import app.talaria.data.SavedAnswer
import app.talaria.run.RunTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Answering a task's question in the owner's own words (DEC-10): whether the message box holds an answer instead of the draft, and to which
 * question. Each answer is kept with its own question, apart from the draft, until the agent has it.
 */
class OwnWords(
    private val chat: WhichChat,
    private val drafts: Drafts,
    /** The app's: an answer on its way outlives the screen. */
    private val appScope: CoroutineScope,
    private val say: Messages,
    /** The chat's live task. */
    private val active: () -> RunTracker?,
    /** The tasks this screen shows. */
    private val tasks: () -> List<RunTracker>,
    /** Nothing is typed or attached there, or on its way into it. */
    private val boxEmpty: () -> Boolean,
    /** The owner sent one. */
    private val onSend: () -> Unit,
) {
    /** What the working task waits for: the question the box can answer, and whether an approval comes before it. */
    private var question by mutableStateOf<Prompt?>(null)
    private var approvalFirst by mutableStateOf(false)
    /** Stop was tapped: nothing has to be answered first any more, though the card is there until the task ends. */
    private var stopped by mutableStateOf(false)
    /**
     * The question the owner gave the box to, by a tap on its card or by typing its answer, and the draft as it was then:
     * words put into the draft since take the box back, unless an answer is begun.
     */
    private var boxFor by mutableStateOf<Pair<Prompt, String>?>(null)
    private val draft: String get() = drafts[chat.box].text

    /** The box has the cursor: an answer begun earlier doesn't come up under it. */
    var boxInUse = false
        set(on) { field = on; typedIn = on; lookAtPrompts() }
    /** 0.0.9: the same, for what is drawn by it. */
    var typedIn by mutableStateOf(false)
        private set

    /**
     * The box holds the answer to this question instead of the draft. By itself only while the box is empty, and an answer
     * begun earlier only while nobody writes in it either; else once the owner taps the card. Then it keeps the box, also under an approval.
     */
    val answering: Prompt? get() {
        val q = question ?: boxFor?.first ?: return null
        val given = boxFor?.let { (p, was) -> same(p, q) && (was == draft || begun(q)) } == true
        return q.takeIf { given || !stopped && !approvalFirst && !begun(q) && boxEmpty() }
    }
    /** The task waits for an answer that isn't what the box holds: nothing goes out of it meanwhile. */
    val answerFirst: Boolean get() = !stopped && (approvalFirst || question != null && answering == null)

    /** An answer is written, or on its way. */
    private fun begun(p: Prompt) = drafts[chat.box].answers.any { it.isFor(p) && it.text.isNotBlank() }
    private fun same(a: Prompt, b: Prompt) = a.id == b.id && a.generation == b.generation
    private fun SavedAnswer.isFor(p: Prompt) = promptId == p.id && generation == p.generation
    private fun trackerAsking(p: Prompt): RunTracker? = tasks().lastOrNull { t -> t.state.value.prompts.any { same(it, p) } }

    /** The box answers a question until that is settled anywhere; the typed text stays apart. */
    fun dropSettled() { boxFor?.let { (p, _) -> if (trackerAsking(p) == null) boxFor = null } }

    /** What the task asks may have changed. */
    fun lookAtPrompts() {
        val s = active()?.state?.value?.takeIf { !it.lost }
        val stop = s?.stopping == true
        if (stop && !stopped) boxFor = null // what is written next is about what to do now
        stopped = stop
        approvalFirst = s?.approval != null
        question = s?.question
        question?.let { q -> if (!stop && !boxInUse && boxEmpty() && begun(q) && boxFor?.let { same(it.first, q) } != true) boxFor = q to draft }
    }

    fun sayAnswerFirst(inBox: Boolean) = say.show("Answer ${chat.agent?.name ?: "the agent"} first." + if (inBox) " Your words are kept." else "")

    /** The card was tapped: the box is for this question now. The draft waits. */
    fun answerInOwnWords(p: Prompt) { lookAtPrompts(); boxFor = p to draft }

    fun answerText(p: Prompt): String = drafts[chat.box].answers.firstOrNull { it.isFor(p) && !it.sending }?.text.orEmpty()

    /** Typing for one question: a late keystroke after it closed still belongs to it, never to the draft. */
    fun setAnswer(p: Prompt, text: String) {
        if (answering?.let { same(it, p) } == true) boxFor = p to draft // emptied to be written again, it is still the answer
        drafts.update(chat.box) { d ->
            val i = d.answers.indexOfFirst { it.isFor(p) && !it.sending }
            val typed = SavedAnswer(p.id, p.generation, text)
            d.copy(answers = when {
                i < 0 -> if (text.isEmpty()) d.answers else d.answers + typed
                text.isEmpty() -> d.answers - d.answers[i]
                else -> d.answers.toMutableList().also { it[i] = typed }
            })
        }
    }

    /** Answers whose question has closed: kept until the owner reuses or discards them. */
    fun closedAnswers(pending: List<Prompt>): List<SavedAnswer> =
        drafts[chat.box].answers.filter { a -> !a.sending && a.text.isNotBlank() && pending.none { a.isFor(it) } }

    /** Puts it in the message box for review, after anything already there. Sends nothing. */
    fun useAsMessage(a: SavedAnswer) = drafts.update(chat.box) { it.copy(text = Drafts.joined(it.text, a.text), answers = it.answers - a) }

    fun discardAnswer(a: SavedAnswer) = drafts.update(chat.box) { it.copy(answers = it.answers - a) }

    /** The box is given back, if it was for [p], which isn't asked any more. */
    private fun giveBack(p: Prompt) { if (boxFor?.let { same(it.first, p) } == true) boxFor = null; lookAtPrompts() }

    /** Sends the typed answer to its question only. If that has closed, the text stays and nothing is sent. */
    fun sendAnswer(p: Prompt) {
        val body = answerText(p).trim()
        if (chat.agent == null || body.isEmpty()) return
        val t = trackerAsking(p) ?: return giveBack(p)
        if (t.state.value.prompts.any { it.kind == Prompt.Kind.Approval }) return sayAnswerFirst(true)
        val key = chat.box
        // One at a time: the reply to the first decides what becomes of anything typed since.
        if (drafts[key].answers.any { it.isFor(p) && it.sending }) return say.show("Still sending your last answer.")
        val posting = SavedAnswer(p.id, p.generation, body, sending = true)
        drafts.update(key) { d -> d.copy(answers = d.answers.filterNot { it.isFor(p) && !it.sending } + posting) }
        onSend()
        appScope.launch { // the saved copy is only dropped once the agent has it
            val r = t.answer(p, body)
            val open = trackerAsking(p) != null
            drafts.update(key) { d ->
                val newer = d.answers.firstOrNull { it.isFor(p) && !it.sending }
                val rest = d.answers.filterNot { it.isFor(p) }
                val text = if (r == RunTracker.Result.Ok) newer?.text.orEmpty() else Drafts.joined(body, newer?.text.orEmpty())
                d.copy(answers = if (text.isEmpty()) rest else rest + SavedAnswer(p.id, p.generation, text))
            }
            if (!open) giveBack(p)
            when {
                r == RunTracker.Result.Ok -> Unit
                r == RunTracker.Result.Busy -> say.show("Still sending your last answer.")
                r == RunTracker.Result.Gone -> say.show("Question closed. Your answer is kept above.")
                open -> say.show("Not sent. Your answer is back in the box.")
                else -> say.show("Not confirmed. Your answer is kept above.")
            }
        }
    }
}

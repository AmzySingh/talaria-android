package app.talaria.chat

import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.MessageDto
import app.talaria.data.Addition
import app.talaria.history.AddedRows
import app.talaria.history.AddedWords
import app.talaria.history.Turn
import app.talaria.run.RunTracker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

/** #223: the messages added to a chat's tasks while they ran, and what became of each: read, given back, or nobody can tell. */
class AddedToTasks(
    private val graph: AppGraph,
    private val chat: WhichChat,
    /** The chat's rows, as loaded. */
    private val history: () -> List<MessageDto>,
    /** The tasks this screen shows. */
    private val tasks: () -> List<RunTracker>,
    /** Some came back unread: they wait under "Didn't reach the agent in time" now. */
    private val onReturned: () -> Unit,
) {
    val here: List<AddedWords> get() = chat.key?.let { graph.added.of(it) }.orEmpty()
    /** The rows of the history that are messages added to a task. */
    val rows: Set<String> get() = here.mapNotNullTo(HashSet()) { it.row }
    /** For a screen reader: what is added here, and whether it is read. */
    fun states(): Map<String, AddedWords.State> = here.associate { it.id to it.state }
    /** Added and not in the history (yet), for tasks that aren't shown as [live] turns: those have their own, but for what an earlier task left. */
    fun loose(live: Collection<String>): List<AddedWords> = here.filter { it.open && (it.state == AddedWords.State.Left || it.task !in live) }
    /** The owner's messages in [turn], each with when it was sent: what Hermes joined is taken apart again. */
    fun saidIn(turn: Turn): List<Pair<String, Long?>> {
        val all = here
        if (turn.userText == null) return emptyList()
        return if (all.isEmpty() || !turn.added) listOf(turn.userText to turn.sentAtMs) else AddedRows.messages(turn, all, history().mapTo(HashSet()) { it.key })
    }

    /** One that was accepted meanwhile is a message of the task. And one of those that nobody can tell about any more. */
    fun maybeAdded(): List<Addition> =
        unsureInBox() + here.filter { it.state == AddedWords.State.Unsure }.map { Addition(it.id, it.words, it.task, it.asked, it.sentAtMs) }
    private fun unsureInBox(): List<Addition> {
        val unsure = graph.drafts.maybeAdded(chat.box)
        if (unsure.isEmpty()) return unsure
        val ids = here.mapTo(HashSet()) { it.id }
        return unsure.filterNot { it.id in ids }
    }
    fun dismiss(a: Addition) {
        val key = chat.box
        graph.scope.launch {
            graph.drafts.dropAddition(key, a.id)
            if (here.any { it.id == a.id }) graph.added.change(key) { l -> l.filterNot { it.id == a.id } }
        }
    }

    private var settling = false
    private var settleAgain = false
    private val lookedBack = HashSet<String>()
    /** Their task's own end has looked for them just now. */
    fun lookedFor(ids: List<String>) { lookedBack += ids }

    /** What was added to a task that is over: read after all, or surely not (then it is offered to be sent), or still with Hermes for the next one. */
    fun settle() {
        val key = chat.key ?: return
        // Not those of a task that still runs or ends: its own end looks. One that is over and stays as a card doesn't look again.
        fun mine() = here.filter { a -> a.open && (graph.runs.trackers.value + tasks()).none { it.localId == a.task && !it.state.value.synced } }
        fun unsure() = unsureInBox().filter { a -> tasks().none { it.localId == a.task } }
        if (mine().isEmpty() && unsure().isEmpty()) return
        if (settling) { settleAgain = true; return }
        settling = true
        val client = graph.client(chat.agentId)
        val sid = chat.sessionId!!
        graph.scope.launch {
            try {
                val rows = history()
                val asked = graph.runs.questionsSince(chat.agentId, sid, 0, "")
                // One that only may have been added, with its row in the chat, was: it is that message now, and the notice about it goes.
                unsure().map { AddedWords(it.id, it.words, it.atMs, it.task, asked = it.taskText, unsure = true) }.takeIf { it.isNotEmpty() }?.let { new ->
                    val sure = AddedRows.settle((here + new).sortedBy { it.sentAtMs }, rows, over = true, asked).filter { a -> !a.open && new.any { it.id == a.id } }
                    if (sure.isNotEmpty()) { graph.added.change(key) { it + sure }; sure.forEach { graph.drafts.dropAddition(chat.box, it.id) } }
                }
                suspend fun settle(from: List<MessageDto>) {
                    val ids = mine().mapTo(HashSet()) { it.id }
                    graph.added.change(key) { all -> all.zip(AddedRows.settle(all, from, over = true, asked)) { was, now -> if (was.id in ids) now else was } }
                }
                settle(rows)
                val left = mine().filter { it.state == AddedWords.State.Waiting || it.over == true || it.id !in lookedBack } // over and still open: its last task's end couldn't look (away, locked), whatever was looked at before
                if (left.isEmpty() || client == null) return@launch
                graph.runs.looking.first { it } // not behind the lock
                val back = try { AddedRows.back(client, sid, left) } catch (_: ApiException) { null } ?: return@launch // as it is now, until the chat is read again
                settle(back)
                lookedBack += left.map { it.id }
                val ids = left.mapTo(HashSet()) { it.id }
                val end = AddedRows.ended(here, back) { a -> if (a.id in ids) a.over == true else null }
                val now = end.all.associateBy { it.id }
                graph.added.change(key, lost = end.lost.mapTo(HashSet()) { it.id }) { all -> all.map { a -> if (a.id in ids) now[a.id] ?: a else a } }
                if (end.lost.isNotEmpty()) onReturned()
            } catch (_: IOException) { // a full phone: they stand as they are, and are looked at again
            } finally {
                settling = false
                if (settleAgain) { settleAgain = false; settle() }
            }
        }
    }
}

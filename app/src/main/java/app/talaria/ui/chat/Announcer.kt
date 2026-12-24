package app.talaria.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.talaria.api.Prompt
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.asksOwner
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/** What an open chat says to a screen reader: what it didn't know at its last look. Never the words an agent streams. */
internal class Announcements {
    /** [prompt]: about this chat's card, which a sheet or the writing desk may say itself. */
    data class News(val words: String, val prompt: Boolean = false)
    private data class Task(val id: String, val prompts: List<Pair<Any, Prompt.Kind>>, val outcome: RunPhase?, val settled: Boolean) {
        /** A failure counts once it is settled: a task that waits to be tried again by itself hasn't failed. */
        val end get() = outcome?.takeIf { settled || it == RunPhase.Done }
    }
    private var before: List<Task>? = null
    /** Every prompt met so far: one that drops out while the connection is lost and comes back isn't said again. */
    private val met = mutableSetOf<Any>()

    /** [mine] are this chat's tasks, [others] every other one. What is there at the first look isn't news. Nothing is said while [locked];
     *  a prompt that came meanwhile and still waits is news once it opens. [outcomeOf]: how a task that is gone from [mine] ended. */
    fun next(agentName: String, mine: List<RunUi>, others: List<RunUi>, locked: Boolean = false, outcomeOf: (id: String) -> RunPhase? = { null }): List<News> {
        val now = mine.map { s -> Task(s.localId, s.prompts.map { (s.localId to (it.id to it.generation)) to it.kind }, s.outcome, settled = s.outcome == s.phase) }
        val othersNow = others.filter(::asksOwner).flatMap { s -> s.prompts.map { s.localId to (it.id to it.generation) } }
        val was = before
        before = now
        if (locked && was != null) return emptyList()
        val came = now.flatMap { it.prompts }.filter { met.add(it.first) }.map { it.second }
        val elsewhere = othersNow.count(met::add) > 0
        if (was == null) return emptyList()
        val out = mutableListOf<News>()
        if (Prompt.Kind.Approval in came) out += News("$agentName needs your approval", prompt = true)
        else if (came.isNotEmpty()) out += News("$agentName has a question", prompt = true)
        // One that settled and joined the history between two looks is gone from the list: its outcome was seen before, or, if it
        // also ended since the last look (the screen was busy for a moment), is asked for.
        val ended = was.filter { it.end == null }.mapNotNull { b -> val t = now.firstOrNull { it.id == b.id }; if (t != null) t.end else outcomeOf(b.id) ?: b.outcome }
        for (end in ended) when (end) {
            RunPhase.Done -> out += News("$agentName finished")
            RunPhase.Failed -> out += News("$agentName couldn't finish")
            else -> Unit // stopped by the owner
        }
        if (elsewhere) out += News("Another chat needs you")
        return out
    }
}

/**
 * The one place a chat speaks from: always there, so a change in it is read out, and empty again a moment later, so the same
 * words can be said twice. [quiet]: something else on screen says that a prompt came, so it isn't said here as well.
 * [off] (#203): that the agent can't be reached ("" when it can, null while that is being checked): said once, until it changes
 * or the owner asks again ([offAsked]).
 */
@Composable
internal fun Announcer(agentName: String, tasks: List<RunTracker>, mine: List<RunUi>, others: List<RunUi>, quiet: Boolean, locked: Boolean, off: String? = null, offAsked: Int = 0,
    /** #223: the messages added to tasks here, by id. */ added: Map<String, app.talaria.history.AddedWords.State> = emptyMap()) {
    val news = remember { Announcements() }
    val queue = remember { Channel<String>(Channel.UNLIMITED) }
    val known = remember { mutableMapOf<String, RunTracker>() } // [tasks] at the last look
    // Keyed on what can be news, so words that stream in start nothing.
    LaunchedEffect(mine.map { s -> Triple(s.localId, s.phase to s.outcome, s.prompts.map { it.id to it.generation }) }, others.filter(::asksOwner).map { s -> s.localId to s.prompts.map { it.id to it.generation } }, locked) {
        news.next(agentName, mine, others, locked) { known[it]?.state?.value?.outcome }.filterNot { quiet && it.prompt }.forEach { queue.trySend(it.words) }
        known.clear(); tasks.associateByTo(known) { it.localId }
    }
    // #223: only one that was seen unread is news once it is read, and once.
    val unread = remember { mutableSetOf<String>() }
    LaunchedEffect(added, locked) {
        val read = unread.filter { added[it] == app.talaria.history.AddedWords.State.Read }
        unread.clear(); added.forEach { (id, state) -> if (state != app.talaria.history.AddedWords.State.Read) unread += id }
        if (read.isNotEmpty() && !locked) queue.trySend("$agentName has read ${if (read.size == 1) "your added message" else "your added messages"}")
    }
    val offSaid = remember(offAsked) { arrayOf("") }
    LaunchedEffect(off, offSaid, locked) { if (off != null && !locked && off != offSaid[0]) { offSaid[0] = off; if (off.isNotEmpty()) queue.trySend(off) } }
    var said by remember { mutableStateOf("") }
    LaunchedEffect(queue, locked) {
        said = ""
        if (locked) { while (queue.tryReceive().isSuccess) { /* dropped */ }; return@LaunchedEffect }
        delay(500) // just unlocked, the screen is new to a screen reader: words already in it wouldn't be a change
        for (words in queue) { said = words; delay(2000); said = ""; delay(200) }
    }
    Box(Modifier.size(1.dp).testTag("announcer").semantics { liveRegion = LiveRegionMode.Polite; if (said.isNotEmpty()) contentDescription = said })
}

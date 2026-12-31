package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.data.chatKey
import app.talaria.links.WebAddress
import app.talaria.ui.ChatActions
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/** One agent's chats from one [source], newest first, a page at a time: a list can hold tens of thousands (Local's scheduled jobs). */
internal class SourcePages(val source: String, first: List<SessionDto> = emptyList(), more: Boolean = true, private val ask: suspend (from: Int, limit: Int) -> List<SessionDto>) {
    constructor(client: HermesClient, source: String, turn: Semaphore) : this(source, ask = { from, limit -> turn.withPermit { client.listSessions(from, limit, source) }.data })

    /** [first]: its newest, already read with something else. */
    var rows by mutableStateOf(first); private set
    /** There may be older ones. */
    var more by mutableStateOf(more); private set
    var failed by mutableStateOf<ApiException?>(null); private set
    /** The agent's list changed so much since that the next page doesn't join on: older ones could be missed without a word. */
    var moved by mutableStateOf(false); private set
    /** The next page did join on, but not where the last one ended: something came or went further up since. */
    var shifted = false; private set
    /** How many places of the agent's list have been read. */
    private var reached = first.size
    private var busy = false

    suspend fun next(room: Int = PAGE) {
        if (busy || !more || moved) return
        busy = true
        try {
            // A few rows are asked for again: the page has to hold the last one shown, or something in between was skipped.
            val from = (reached - OVERLAP).coerceAtLeast(0)
            val limit = room + reached - from
            // Only what was asked for, should an agent not know `source`.
            val page = ask(from, limit).filter { it.source == null || it.source == source }
            failed = null
            val window = page.take(limit) // after them come the pinned ones from elsewhere in the list
            val last = rows.lastOrNull()
            val at = if (last == null) -1 else window.indexOfFirst { it.id == last.id }
            if (last != null && at < 0) { moved = true; return }
            if (last != null && at != reached - 1 - from) shifted = true
            val known = rows.mapTo(HashSet()) { it.id }
            val new = window.drop(at + 1).filter { !it.archived && known.add(it.id) }
            rows = rows + new
            // Up to the last one of the list itself: after its end Hermes adds the pinned ones from further up, which hold no place here.
            reached = from + window.indexOfLast { it.id == rows.lastOrNull()?.id } + 1
            // Not `has_more`: Hermes leaves pinned ones out of that count. A full page that ends with the last one shown may have more after it, also
            // when nothing in it was new (pushed down by newer ones); one that ends with something else was filled up with pinned ones.
            more = page.size >= limit && window.last().id == rows.lastOrNull()?.id
        } catch (e: ApiException) { failed = e } finally { busy = false }
    }

    companion object { const val PAGE = 30; const val OVERLAP = 5 }
}

/**
 * #159: chats that weren't started in Talaria: what scheduled jobs did ([jobs]), or those of other apps (the terminal,
 * Telegram…). Read when the screen opens, on a refresh and on "Show more", never by itself, and not saved on the phone. The
 * chat list shows those of other apps too, but reads them for itself ([app.talaria.ui.list.OtherLanes]).
 */
class OtherChats(private val graph: AppGraph, val jobs: Boolean) {
    class Row(val agent: AgentConfig, val session: SessionDto) {
        val key get() = chatKey(agent.id, session.id)
        val title = titleOf(session)
    }

    /** One agent, at one address with one key ([client]). */
    private class Part(val client: HermesClient?) {
        var lists by mutableStateOf<List<SourcePages>>(emptyList())
        var reading by mutableStateOf(false)
        /** Why nothing could be read the last time; what was read before stays. */
        var problem by mutableStateOf<ApiException?>(null)
        val why: ApiException? get() = problem ?: lists.firstNotNullOfOrNull { it.failed }
    }
    private val parts = mutableStateMapOf<String, Part>()
    /** Two requests at a time: Stop and approvals share its few connections. */
    private val turn = Semaphore(2)
    var loadingMore by mutableStateOf(false); private set

    /** The screen is in front with these [agents]: those not read yet, or whose address or key changed, are read; a removed one is forgotten. */
    fun open(agents: List<AgentConfig>) {
        parts.keys.filter { id -> agents.none { it.id == id } }.forEach { parts.remove(it) }
        agents.filter { a -> parts[a.id].let { it == null || it.client !== graph.client(a.id) } }.forEach { parts.remove(it.id); read(it) }
    }

    fun refresh(agents: List<AgentConfig>) = agents.forEach(::read)

    private fun read(a: AgentConfig) {
        val client = graph.client(a.id)
        val part = parts[a.id] ?: Part(client).also { parts[a.id] = it }
        if (part.reading) return
        part.reading = true
        graph.scope.launch {
            try {
                client ?: throw ApiException(ApiException.Kind.Network)
                val lists = (if (jobs) listOf("cron") else sources(client)).map { SourcePages(client, it, turn) }
                lists.map { async { it.next() } }.awaitAll()
                lists.firstOrNull()?.failed?.let { e -> if (lists.all { it.failed != null }) throw e }
                part.lists = lists; part.problem = null
            } catch (e: ApiException) { part.problem = e } finally { part.reading = false }
        }
    }

    /**
     * Hermes has no list of sources, and can only be asked for one or for all. So: those among its newest chats of any kind, what
     * it is connected to, and its own computer's. Its newest chats are enough when there are no more than those.
     */
    private suspend fun sources(client: HermesClient): List<String> = coroutineScope {
        val connected = async { try { (client.healthDetailed().platforms as? JsonObject)?.keys.orEmpty() } catch (_: ApiException) { null } }
        val newest = try { client.listSessions(0, NEWEST, source = null).data } catch (e: ApiException) { if (connected.await() == null) throw e; null }
        val seen = newest.orEmpty().mapNotNull { it.source }
        val all = if (newest != null && newest.size < NEWEST) seen else ChatSource.AT_THE_COMPUTER + connected.await().orEmpty() + seen
        all.distinct().filter(ChatSource::isOther).take(MOST_SOURCES)
    }

    private fun lists(agents: List<AgentConfig>) = agents.flatMap { parts[it.id]?.lists.orEmpty() }
    /** The list whose next page comes first: nothing older than its last chat is shown yet, as some of its own may belong above it. */
    private fun holding(agents: List<AgentConfig>) = lists(agents).filter { it.more && !it.moved && it.failed == null && it.rows.isNotEmpty() }.maxByOrNull { it.rows.last().activityEpoch }

    /** Newest first, as far as every list has been read. */
    fun rows(agents: List<AgentConfig>): List<Row> {
        val from = holding(agents)?.rows?.last()?.activityEpoch ?: Double.NEGATIVE_INFINITY
        return agents.flatMap { a -> parts[a.id]?.lists.orEmpty().flatMap { l -> l.rows.map { Row(a, it) } } }
            .filter { it.session.activityEpoch >= from }.distinctBy { it.key }.sortedByDescending { it.session.activityEpoch }
    }
    fun reading(agents: List<AgentConfig>) = agents.any { parts[it.id]?.reading != false }
    fun problem(a: AgentConfig): ApiException? = parts[a.id]?.takeIf { !it.reading }?.why
    fun moved(agents: List<AgentConfig>) = lists(agents).any { it.moved }
    fun hasMore(agents: List<AgentConfig>) = holding(agents) != null

    /** "Show more": a page, or up to [PAGES] when the first ones add little. */
    fun more(agents: List<AgentConfig>) {
        if (loadingMore) return
        loadingMore = true
        graph.scope.launch {
            try {
                val had = rows(agents).size
                var asked = 0
                while (asked++ < PAGES && rows(agents).size < had + ENOUGH) (holding(agents) ?: break).next()
            } finally { loadingMore = false }
        }
    }

    /** Only what couldn't be read is asked for again. */
    fun tryAgain(a: AgentConfig) {
        val part = parts[a.id]
        val broken = part?.lists.orEmpty().filter { it.failed != null }
        if (part == null || part.reading || part.problem != null || broken.isEmpty()) return read(a)
        part.reading = true
        graph.scope.launch { try { broken.map { async { it.next() } }.awaitAll() } finally { part.reading = false } }
    }

    companion object {
        /** The most Hermes gives in one answer. */
        const val NEWEST = 200
        const val MOST_SOURCES = 30
        private const val PAGES = 3
        private const val ENOUGH = 10

        /** Titles are the agent's words: plain, one line. */
        // A job's run gets its title when it ends; until then its first words are Hermes's own instructions.
        fun titleOf(s: SessionDto) = WebAddress.plain(s.title.orEmpty().ifBlank { if (s.source == "cron") "Scheduled job" else s.preview.orEmpty() }).ifBlank { "Untitled chat" }
    }
}

/**
 * #159: one such chat, read only. "Continue in Talaria" is Hermes's fork (v1.0.0 `_handle_fork_session`): a copy under an id of
 * the phone's own ([Forks]), and the original is marked ended **if it was still open**; one that had ended isn't touched.
 * So the chat is asked for right before, and one still open is copied only after the owner was told.
 */
class OtherChat internal constructor(private val graph: AppGraph, val agent: AgentConfig, row: SessionDto) {
    private val client: HermesClient? = graph.client(agent.id)
    internal var pages by mutableStateOf(client?.let { WholeChatPages(it, row.id) }); private set
    var session by mutableStateOf(row); private set
    val source = ChatSource.of(row.source)
    val job = row.source == "cron"
    val key = chatKey(agent.id, row.id)
    val stillOpen get() = session.ended_at == null
    /** A job at work: it can't be copied, and must not be ended. */
    val running get() = job && stillOpen

    /** The agent said this copy isn't there any more. */
    private var lost by mutableStateOf<String?>(null)
    /** Its copy's id: just made, kept on the phone ([saved]), or one the chat list holds ([listed]). */
    internal fun copyId(saved: Map<String, String>, listed: SessionDto?): String? =
        listOf(graph.forks.made[key]?.session?.id, saved[key], listed?.id).firstOrNull { it != null && it != lost && !graph.cache.gone(agent.id, it) }

    /** Something is asked of the agent about this chat, from this screen or an earlier one. */
    val busy get() = key in graph.forks.continuing
    /** Still open: the owner is asked whether it may be ended. */
    var asking by mutableStateOf(false)
    /** The copy to go to, once the app is unlocked. */
    var toOpen by mutableStateOf<SessionDto?>(null)
    /** Its screen is in front. */
    internal var here = false
    /** "Continue in Talaria" was tapped on the chat list: its button here is pressed once, as soon as it can be. */
    internal var goesOn by mutableStateOf(false)

    /** Its agent is still on the phone, at the address and with the key it was read with. */
    fun valid() = client != null && graph.agents.value.any { it.id == agent.id } && graph.client(agent.id) === client

    /** One at a time for a chat in the whole app: left and opened again, it is still the same one that is on its way. */
    private fun once(say: Messages, what: suspend (HermesClient) -> Unit) {
        val client = client ?: return
        if (busy) return
        graph.forks.continuing[key] = true
        graph.scope.launch {
            try { what(client) } catch (e: ApiException) { ChatActions.showError(graph.context, say, agent, e) } finally { graph.forks.continuing.remove(key) }
        }
    }

    /** The agent's record of it now. Only its listing says when a chat was last used. */
    private suspend fun look(client: HermesClient) { session = client.getSession(session.id).let { it.copy(last_active = it.last_active ?: session.last_active) }.keepingPreview(session) }

    /** "Look again": a job that was at work may have ended since. */
    fun lookAgain(say: Messages) = once(say) { client ->
        look(client)
        if (running) say.show("This run still hasn't finished.") else pages = WholeChatPages(client, session.id)
    }

    /** "Open the copy" [id]. [listed]: as the chat list holds it. */
    fun openCopy(say: Messages, id: String, listed: SessionDto?) = once(say) { open(it, say, id, listed) }

    private suspend fun open(client: HermesClient, say: Messages, id: String, listed: SessionDto?) {
        val known = graph.forks.made[key]?.session?.takeIf { it.id == id } ?: listed?.takeIf { it.id == id }
        val copy = try { client.getSession(id).keepingPreview(known) } catch (e: ApiException) {
            if (e.kind == ApiException.Kind.NotFound && e.fromAgent) {
                lost = id
                graph.forks.leftTheList(agent.id, id)
                try { graph.store.dropCopy(key, id) } catch (_: IOException) { }
                return say.show("The copy is no longer on ${agent.name}. You can make a new one.")
            }
            // Not reachable, say: what the phone has of it can still be read.
            known ?: withContext(graph.cacheIo) { graph.cache.sessions(agent.id) }?.firstOrNull { it.id == id } ?: throw e
        }
        if (here && valid()) toOpen = copy
    }

    /** [told]: the owner said yes to ending the original. */
    fun continueHere(say: Messages, told: Boolean = false) {
        if (busy) return
        asking = false
        once(say) { client ->
            if (!told) {
                look(client)
                if (running) return@once say.show("This run hasn't finished yet. Nothing was copied.")
            }
            // Asked right before: a copy may have been made since this screen was drawn.
            val there = graph.forks.made[key]?.session?.id ?: try { graph.store.copyOf(key) } catch (_: IOException) { return@once say.show("Nothing was copied: the phone's storage can't be read.") }
            if (there != null && there != lost && !graph.cache.gone(agent.id, there)) return@once open(client, say, there, null)
            if (!told && stillOpen) { asking = true; return@once }
            if (!valid()) return@once
            when (val r = graph.forks.branch(client, agent.id, session.id, keep = true)) {
                is Forks.Outcome.Made -> {
                    if (!valid()) return@once
                    // Hermes copies the messages with their old times, and its list goes by the last of them: so does this one, from the start.
                    val copy = r.fork.copy(last_active = r.fork.last_active ?: session.last_active)
                    lost = null
                    graph.forks.made[key] = Forks.Copy(copy, client)
                    say.show(if (r.earlier) "Found the copy made earlier." else "Copied. In Chats it stands by the date of its last message.")
                    if (here) toOpen = copy
                }
                Forks.Outcome.Busy -> say.show("A copy of this chat is already being made.")
                Forks.Outcome.Unsaved -> say.show("Nothing was copied: the phone's storage is full.")
                Forks.Outcome.Unread -> say.explain("A copy of this chat was made, but it couldn't be opened. Tap Continue in Talaria again to open it.")
                is Forks.Outcome.Refused -> ChatActions.showError(graph.context, say, agent, r.e)
                // Not sent again by itself: the copy may still be on its way.
                is Forks.Outcome.Unknown -> say.explain(when {
                    r.looked -> "Nothing was sent. A copy of this chat may have been made earlier, and ${agent.name} couldn't be asked about it now. Tap Continue in Talaria again."
                    r.again -> "The answer was lost. A copy of this chat may have been made. Tap Continue in Talaria again: it won't make a second copy."
                    else -> "The answer was lost. A copy of this chat may have been made. Before you tap Continue in Talaria again, look for it in Chats, by the date of this chat's last message."
                })
            }
        }
    }
}

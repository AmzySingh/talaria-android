package app.talaria.ui.list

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
import app.talaria.ui.agents.Reach
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

data class ChatRow(val agent: AgentConfig, val session: SessionDto) {
    val key: String get() = chatKey(agent.id, session.id)
    val title: String get() = session.title?.takeIf { it.isNotBlank() } ?: session.preview?.take(60)?.takeIf { it.isNotBlank() } ?: "New chat"
}

enum class Section(val title: String) { Now("Now"), Pinned("Pinned"), Today("Today"), Earlier("Earlier") }

/** Chat list state (§5.2): one merged list across agents, paged per agent, filtered on the phone. */
class ChatListModel(private val graph: AppGraph, private val scope: CoroutineScope) {
    private val pages = mutableStateMapOf<String, List<SessionDto>>()
    private val hasMore = mutableStateMapOf<String, Boolean>()
    /** Agents whose list couldn't be read the last time, and why. */
    private val failed = mutableStateMapOf<String, ApiException>()
    /** Hidden locally right after Close/Delete, before the server list catches up. */
    private val hidden = mutableStateMapOf<String, Boolean>()
    /** Archived here, and the agent has said so: a list asked for after that which still has one means it was restored elsewhere. Each time its own mark. */
    private val archived = HashMap<String, Any>()
    var refreshing by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var loadedOnce by mutableStateOf(false)
        private set
    var filter by mutableStateOf<String?>(null)
    var search by mutableStateOf("")
    /** #193: the search box is open across the top line; [typeAtOnce]: just asked for, so the keyboard comes with it (once). */
    var searchOpen by mutableStateOf(false)
        private set
    internal var typeAtOnce = false
    fun openSearch() { searchOpen = true; typeAtOnce = true }
    fun closeSearch() { searchOpen = false; typeAtOnce = false; search = "" }
    /** #193: "Show 3 more" under NOW was tapped. */
    internal var allNow by mutableStateOf(false)
    /** The rows as the list last showed them, and what was filtered and searched then (see [NowOrder]). */
    internal val order = NowOrder()
    /** What was in the list, by key, and in which group: so a change of it leaves the owner's place where it is. */
    internal var places: Map<String, Any?> = emptyMap()

    init {
        // A quick first paint from the cache, read off the main thread. An agent's own list, if it came first, is newer.
        scope.launch {
            val saved = kotlinx.coroutines.withContext(graph.cacheIo) { graph.agents.value.mapNotNull { a -> graph.cache.sessions(a.id)?.let { a.id to it } } }
            saved.forEach { (id, l) -> if (id !in pages) pages[id] = l }
        }
        scope.launch { graph.sessionEdits.collect { (a, s) -> if (pages[a]?.any { it.id == s.id } == true) upsertLocal(a, s) } }
    }

    /** The agent the list is filtered on. A filter on an agent that has been removed counts as All. */
    fun filterOn(agents: List<AgentConfig>): String? = filter?.takeIf { f -> agents.any { it.id == f } }

    val searching: Boolean get() = search.isNotBlank()

    /** Every loaded chat the list could show, before the search. */
    private fun loaded(agents: List<AgentConfig>): List<ChatRow> {
        val only = filterOn(agents)
        return agents.filter { only == null || it.id == only }.flatMap { a ->
            (pages[a.id] ?: emptyList()).map { ChatRow(a, it) }
        }.filter { hidden[it.key] != true && !it.session.archived }
            .distinctBy { it.key }
            .sortedByDescending { it.session.activityEpoch }
    }

    /** The title, and the first message's words as far as the agent's list gives them. */
    fun rows(agents: List<AgentConfig>): List<ChatRow> {
        if (!searching) return loaded(agents)
        val q = ChatSearch(search)
        return loaded(agents).filter { q.finds(it.title, it.session.preview.orEmpty()) }
    }

    /** How far the search has looked, in words. Never "all" unless it was. */
    fun searched(agents: List<AgentConfig>): String {
        val scope = filterOn(agents).let { only -> agents.filter { only == null || it.id == only } }
        val n = loaded(agents).size
        val unread = scope.filter { it.id in failed || hasMore[it.id] == null }
        // An agent that answered something else says what (a rejected key, restarting).
        val (answered, away) = unread.partition { a -> failed[a.id]?.let { it.kind != ApiException.Kind.Network } == true }
        return when {
            unread.isNotEmpty() -> (listOf("Searched $n saved or loaded ${chats(n)}.") + listOfNotNull(away.takeIf { it.isNotEmpty() }?.let { l -> "${l.joinToString { it.name }} couldn't be reached." }) +
                answered.map { listWords(it, failed.getValue(it.id)) }).joinToString(" ")
            olderLeft(agents) -> "Searched the newest $n ${chats(n)}."
            else -> "Searched all $n ${chats(n)}."
        }
    }
    private fun chats(n: Int) = if (n == 1) "chat" else "chats"
    /** Some chat of the agents in view isn't loaded yet. */
    fun olderLeft(agents: List<AgentConfig>): Boolean = filterOn(agents).let { only -> agents.any { (only == null || it.id == only) && hasMore[it.id] == true } }

    /** The chats last touched with one agent, from what the list already holds. Asks the agent for nothing. */
    fun recent(a: AgentConfig, limit: Int): List<ChatRow> = (pages[a.id] ?: emptyList()).map { ChatRow(a, it) }
        .filter { hidden[it.key] != true && !it.session.archived && !it.session.hidden }
        .distinctBy { it.key }.sortedByDescending { it.session.activityEpoch }.take(limit)

    fun failures(): Map<String, ApiException> = failed

    /** Some chat of one of [ids] is on the phone (whatever the search or filter). */
    fun anyOf(ids: Collection<String>): Boolean = ids.any { id -> pages[id].orEmpty().any { !it.archived && hidden[chatKey(id, it.id)] != true } }

    /** Agents whose next page failed: not retried by itself, the list shows a retry row. */
    private val moreFailed = mutableStateMapOf<String, Boolean>()
    fun loadMoreFailed(only: String? = null): Boolean = moreFailed.any { (id, f) -> f && hasMore[id] == true && (only == null || id == only) }

    private var lookAgain = false
    private var left = false
    /** The list went off the screen. If it is being read just then, that can be older than the next return, which reads it once more. */
    fun left() { if (refreshing) left = true }
    /**
     * [again]: a return to the app; one load that began before it may not hold what came meanwhile.
     * [only]: just these agents. [fresh]: asked for by the owner: the list starts over. Otherwise it is read again as far as it was loaded (SCR-2).
     */
    fun refresh(withHealth: Boolean = true, again: Boolean = false, fresh: Boolean = false, only: Set<String>? = null) {
        if (refreshing) { if (again || left) lookAgain = true; return }
        refreshing = true; left = false
        scope.launch {
            val agents = graph.agents.value.filter { only == null || it.id in only }
            val health = if (withHealth) async { graph.health.refresh(agents.map { it.id }) } else null
            agents.map { a -> async { loadFirst(a, fresh); if (!withHealth) recheck(a) } }.awaitAll()
            health?.await()
            refreshing = false
            loadedOnce = true
            if (lookAgain) { lookAgain = false; refresh(withHealth = false) }
        }
    }

    /** By agent: how often it had come back when its list was last asked for. */
    private val cameBack = HashMap<String, Int>()
    /** #203: agents that can be reached again, and whose list couldn't be read before they came back: it is read, once. */
    fun readAgain(came: Map<String, Int>) {
        if (refreshing) return // called again once it is over
        val ids = came.keys.filterTo(HashSet()) { id -> failed[id]?.kind == ApiException.Kind.Network && (came[id] ?: 0) > (cameBack[id] ?: 0) }
        if (ids.isNotEmpty()) refresh(withHealth = false, only = ids)
    }

    /** The agent's dot says something else than its list just did (unreachable, though it answered): that one is checked again. */
    private fun recheck(a: AgentConfig) {
        val e = failed[a.id]
        val found = when (e?.kind) { null -> Reach.Online; ApiException.Kind.Network -> Reach.Unreachable; ApiException.Kind.Unauthorized -> Reach.KeyRejected; else -> return }
        val said = graph.health.status.value[a.id]?.reach
        if (said != found && said != Reach.Checking) scope.launch { graph.health.refresh(listOf(a.id)) }
    }

    /**
     * The chats loaded, by agent, newest first in the agent's own order with none missing in between. A pinned chat from further
     * down, which every page brings along, isn't one of them until its place is reached: so what is counted here is where the
     * next page starts, whatever is pinned, unpinned or archived.
     */
    private val reach = HashMap<String, List<String>>()
    private fun reached(agentId: String) = reach[agentId].orEmpty().filter { hidden[chatKey(agentId, it)] != true }
    private val reading = HashMap<String, Mutex>()

    /**
     * The list from its start, as far as it was loaded ([fresh]: only the newest): what was archived, deleted, unpinned or used
     * elsewhere is right again. One request, as always; Hermes gives at most [MOST].
     */
    private suspend fun loadFirst(a: AgentConfig, fresh: Boolean) { reading.getOrPut(a.id) { Mutex() }.withLock {
        val client = graph.client(a.id) ?: return
        cameBack[a.id] = graph.health.cameBack.value[a.id] ?: 0
        meanwhile[a.id] = mutableListOf()
        try {
            val askedAt = System.currentTimeMillis()
            val marked = graph.news.value.unread; val came = graph.returns.value
            val away = HashMap(archived)
            val had = if (fresh) emptyList() else reached(a.id)
            val more = hasMore[a.id] != false
            // Room for a few new ones, so that the oldest loaded are still in it.
            val limit = if (had.size <= PAGE) PAGE else (had.size + if (more) SPARE else PAGE).coerceAtMost(MOST)
            val page = client.listSessions(0, limit)
            var rows = page.data.take(limit) // the pins from further down come after them
            val last = rows.indexOfFirst { it.id == had.lastOrNull() }
            val spare = more && last >= PAGE && last < rows.lastIndex
            if (spare) rows = rows.take(last + 1)
            restored(a.id, page.data, away)
            val ids = rows.mapTo(HashSet()) { it.id }
            val before = pages[a.id].orEmpty()
            val shown = page.data.filter { it.id in ids || it.pinned }
            pages[a.id] = shown
            reach[a.id] = rows.filter { !it.archived }.map { it.id }
            meanwhile.remove(a.id)?.forEach { change(a.id, it) }
            // Hermes (v1.0.0) counts only rows that aren't pinned, though pinned ones take up places in the page: a full page may have more after it.
            hasMore[a.id] = spare || page.has_more || (page.data.size >= limit && page.data.any { it.pinned })
            copies(a.id, client, askedAt, shown, before)
            failed.remove(a.id); readAt[a.id] = came
            moreFailed[a.id] = false
            graph.scope.launch(graph.cacheIo) { graph.cache.putSessions(a.id, page.data.filterIndexed { i, s -> i < PAGE || s.pinned }) }
            graph.unread.counted(a.id, page.data)
            forgetGone(a.id, page.data, before, askedAt, marked)
            graph.scope.launch { graph.forks.listed(a.id, page.data.map { it.id }) } // a /branch's copy listed is known to be there
        } catch (e: ApiException) {
            failed[a.id] = e
        } finally { meanwhile.remove(a.id) }
    } }

    /**
     * #193: a chat that ended lately but isn't among the newest [listed] was deleted or archived elsewhere: its unread mark goes, and with it how it
     * ended and what its reply began with: nobody can read it any more. While there are more chats than those, that is only known of one the list held
     * [before] with a later use than the oldest listed now, both by the agent's own dates: when the phone learned of an end says nothing of its place.
     * Any other may only be further down; so may one that is unread for something else than an end the app saw, unless all of the agent's chats are
     * [listed] ([marked]: unread when they were asked for).
     */
    private fun forgetGone(agentId: String, listed: List<SessionDto>, before: List<SessionDto>, askedAt: Long, marked: Set<String>) {
        val there = (listed + pages[agentId].orEmpty()).filter { !it.archived }.flatMapTo(HashSet()) { s -> listOfNotNull(s.id, s.lineageRootId).map { chatKey(agentId, it) } } // also one brought back while the list was on its way, and one that Hermes shortened under a new id
        graph.forks.made.values.mapTo(there) { chatKey(agentId, it.session.id) } // a copy just made stands by its old messages' date
        val all = hasMore[agentId] != true
        val from = if (all) 0.0 else (listed.filter { !it.pinned }.minOfOrNull { it.activityEpoch } ?: return)
        val last = before.associate { chatKey(agentId, it.id) to it.activityEpoch }
        val news = graph.news.value
        val gone = (news.unread + news.endings.keys).filterTo(HashSet()) { k -> k.startsWith(chatKey(agentId, "")) && k !in there &&
            news.endings[k].let { e -> if (e == null) all && k in marked else e.atMs < askedAt && (all || (last[k] ?: 0.0) > from) } }
        if (gone.isNotEmpty()) graph.scope.launch { runCatching { graph.store.forgetUnread(gone, askedAt) } } // a full phone: at the next list
    }

    /** [only]: just the agents in view ("Search older chats"). */
    fun loadMore(userAsked: Boolean = false, only: String? = null) {
        if (loadingMore) return
        val todo = graph.agents.value.filter { (only == null || it.id == only) && hasMore[it.id] == true && (userAsked || moreFailed[it.id] != true) }
        if (todo.isEmpty()) return
        loadingMore = true
        scope.launch {
            todo.map { a ->
                async {
                    val client = graph.client(a.id) ?: run { moreFailed[a.id] = true; return@async } // said, and not asked for over and over
                    try {
                        // The last chat loaded is asked for again: if the page doesn't start with it, the agent's list has moved
                        // since (one archived, deleted or used elsewhere). Then what is loaded is read again first, so none is skipped.
                        repeat(2) {
                            val askedAt = System.currentTimeMillis()
                            val away = HashMap(archived)
                            val rows = client.listSessions((reached(a.id).size - 1).coerceAtLeast(0), PAGE + 1).data
                            if (rows.isNotEmpty() && rows.first().id == reached(a.id).lastOrNull()) {
                                val known = reached(a.id).toHashSet() // as it was asked for: without those hidden, though one is back now
                                restored(a.id, rows, away)
                                val next = rows.take(PAGE + 1).filter { it.id !in known && !it.archived }
                                // On to the rows as they are now: a rename or an Undo may have landed meanwhile.
                                pages[a.id] = (pages[a.id].orEmpty() + rows).distinctBy { it.id }
                                reach[a.id] = (reach[a.id].orEmpty() + next.map { it.id }).distinct()
                                hasMore[a.id] = next.size >= PAGE // fewer: that was the end (pins from further up, archived ones too, may fill the page)
                                copies(a.id, client, askedAt, rows, emptyList())
                                moreFailed[a.id] = false
                                return@async
                            }
                            loadFirst(a, fresh = false)
                            if (a.id in failed) { moreFailed[a.id] = true; return@async }
                            if (hasMore[a.id] != true) return@async
                        }
                        moreFailed[a.id] = true // the list moved twice: said, with a way to ask again
                    } catch (_: ApiException) {
                        moreFailed[a.id] = true
                    }
                }
            }.awaitAll()
            loadingMore = false
        }
    }

    /**
     * #159: a copy just made stands by its old messages' date, often further down than was read ([listed]): it stays in the list
     * until its place is reached. One that should have been there by now was deleted or archived, or is another agent's: it goes.
     */
    private fun copies(agentId: String, client: HermesClient, askedAt: Long, listed: List<SessionDto>, before: List<SessionDto>) {
        val last = reach[agentId]?.lastOrNull()?.let { session(agentId, it) }?.activityEpoch
        for ((key, c) in graph.forks.made.filterKeys { it.startsWith("$agentId/") }) {
            val id = c.session.id
            if (listed.any { it.id == id }) { graph.forks.made.remove(key); continue }
            val copy = session(agentId, id) ?: before.firstOrNull { it.id == id } ?: c.session
            val further = hasMore[agentId] == true && last != null && c.session.activityEpoch <= last // as it was made: the answer to a rename has no such date
            val stays = c.from === client && !graph.cache.gone(agentId, id) && listed.none { it.lineageRootId == id } && (further || c.at >= askedAt)
            if (!stays) graph.forks.made.remove(key)
            pages[agentId] = pages[agentId].orEmpty().filter { it.id != id } + if (stays) listOf(copy) else emptyList()
        }
    }
    /** The agent has sent its list since the app was opened (not only the phone's saved one). */
    fun listed(agentId: String) = agentId in reach

    /** Chats changed here (Undo, a rename, a pin, a new chat) while the agent's list was on its way: that list can be older. */
    private val meanwhile = HashMap<String, MutableList<(List<SessionDto>) -> List<SessionDto>>>()
    private fun change(agentId: String, how: (List<SessionDto>) -> List<SessionDto>) { meanwhile[agentId]?.add(how); pages[agentId] = how(pages[agentId].orEmpty()) }

    fun upsertLocal(agentId: String, session: SessionDto) = change(agentId) { have ->
        if (have.any { it.id == session.id }) have.map { if (it.id == session.id) session.editing(it) else it } else listOf(session) + have
    }
    /** The agent took another model for a chat: only that changes, on its row as it is by then. */
    fun modelChanged(agentId: String, id: String, model: String) { if (agentId in pages) change(agentId) { have -> have.map { if (it.id == id) it.copy(model = model) else it } } }

    fun hideLocal(row: ChatRow, hide: Boolean) { hidden[row.key] = hide; archived.remove(row.key) }

    /** The agent has archived it. Until then (and for a deleted one) no list brings the row back. */
    fun archived(row: ChatRow) { archived[row.key] = Any() }

    /** What was restored elsewhere is a row again: [listed] as not archived, by a list asked for when it was already [away]. */
    private fun restored(agentId: String, listed: List<SessionDto>, away: Map<String, Any>) {
        for (s in listed) {
            val key = chatKey(agentId, s.id)
            if (s.archived || away[key].let { it == null || it !== archived[key] }) continue
            archived.remove(key); hidden.remove(key)
            // As with Undo: a task that ended in it meanwhile is still to be read.
            if (graph.runs.unarchived(key)) graph.scope.launch { runCatching { graph.store.setUnread(key, true) } }
        }
    }

    /** By agent: how often the app had come to the front when the list it sent last was asked for. */
    private val readAt = mutableStateMapOf<String, Int>()
    /** Its list was read since the app came back for the [returned]th time: what isn't in it is gone. */
    internal fun readSince(agentId: String, returned: Int): Boolean = readAt[agentId] == returned

    /**
     * #193: the chats that are unread because a task in them ended, in NOW's order, then those it ended in more than a day ago, newest first. Whatever is
     * filtered or searched. Not one marked by hand (nothing ended in it), nor one of [busy], where a task is at work or waits.
     */
    internal fun toRead(agents: List<AgentConfig>, unread: Set<String>, endings: Map<String, app.talaria.data.Ending>, busy: Set<String>): List<ChatRow> {
        val rows = agents.flatMap { a -> pages[a.id].orEmpty().map { ChatRow(a, it) } }.distinctBy { it.key }
            .filter { it.key in unread && it.key in endings && it.key !in busy && hidden[it.key] != true && !it.session.archived && !it.session.hidden && !graph.cache.gone(it.agent.id, it.session.id) }
        if (rows.isEmpty()) return rows
        val (now, before) = place(rows, { Doing(ending = endings[it.key]) }).partition { it.section == Section.Now }
        return now.map { it.row } + before.map { it.row }.sortedByDescending { endings.getValue(it.key).atMs }
    }

    /** A loaded chat's record, for naming it elsewhere. */
    fun session(agentId: String, id: String): SessionDto? = pages[agentId]?.firstOrNull { it.id == id }

    companion object {
        private const val PAGE = 30
        private const val SPARE = 5
        private const val MOST = 200

        /** Why an agent's list couldn't be read, when it did answer. */
        fun listWords(a: AgentConfig, e: ApiException): String = when (e.kind) {
            ApiException.Kind.Unauthorized, ApiException.Kind.Unavailable, ApiException.Kind.RateLimited -> app.talaria.ui.ChatActions.errorText(a, e)
            else -> "${a.name} couldn't send its chats."
        }

        private val hm = DateTimeFormatter.ofPattern("HH:mm")
        private fun hm12() = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
        private val dm = DateTimeFormatter.ofPattern("d MMM")
        private val dmy = DateTimeFormatter.ofPattern("d MMM yyyy") // #56: a date from an earlier year says which

        fun section(s: SessionDto, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): Section = when {
            s.pinned -> Section.Pinned
            Instant.ofEpochMilli((s.activityEpoch * 1000).toLong()).atZone(zone).toLocalDate() == today -> Section.Today
            else -> Section.Earlier
        }

        fun timeLabel(epoch: Double, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(), hours24: Boolean = true): String {
            if (epoch <= 0) return ""
            val t = Instant.ofEpochMilli((epoch * 1000).toLong())
            val secs = now.epochSecond - t.epochSecond
            if (secs in 0..59) return "now"
            val d = t.atZone(zone)
            val today = now.atZone(zone).toLocalDate()
            return when {
                d.toLocalDate() == today -> (if (hours24) hm else hm12()).format(d)
                d.toLocalDate().isAfter(today.minusDays(7)) -> d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                d.year == today.year -> dm.format(d)
                else -> dmy.format(d)
            }
        }
    }
}

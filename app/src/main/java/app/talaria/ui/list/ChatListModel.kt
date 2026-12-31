package app.talaria.ui.list

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.SessionDto
import app.talaria.chat.ChatSource
import app.talaria.chat.OtherChats
import app.talaria.data.AgentConfig
import app.talaria.data.chatKey
import app.talaria.ui.agents.Reach
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** [from]: where it was started, if not in Talaria: such a chat can only be read, and continued in a copy. */
data class ChatRow(val agent: AgentConfig, val session: SessionDto, val from: ChatSource? = null) {
    val key: String get() = chatKey(agent.id, session.id)
    val title: String get() = if (from != null) OtherChats.titleOf(session) else session.title?.takeIf { it.isNotBlank() } ?: session.preview?.take(60)?.takeIf { it.isNotBlank() } ?: "New chat"
}

enum class Section(val title: String) { Now("Now"), Pinned("Pinned"), Today("Today"), Earlier("Earlier") }

/**
 * Chat list state (§5.2): one merged list across agents, paged per agent, filtered on the phone. Talaria's own chats are read
 * here; the others beside them ([OtherLanes]) are only ever rows: nothing that asks for an agent's chats elsewhere gets them.
 */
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
    private var chosen by mutableStateOf<String?>(null)
    var filter: String?
        get() = chosen
        set(id) { if (id != chosen) { chosen = id; edge.seen = Seen(); settle() } } // another list: nothing of it is on screen yet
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

    /** The agent the list is filtered on. A filter on an agent that has been removed counts as All. */
    fun filterOn(agents: List<AgentConfig>): String? = filter?.takeIf { f -> agents.any { it.id == f } }

    val searching: Boolean get() = search.isNotBlank()

    // ---- one list out of many ----

    private fun inView(agents: List<AgentConfig>) = filterOn(agents).let { only -> agents.map { it.id }.filter { only == null || it == only } }
    /** Pinned, or a copy just made, whose place may be further down: on the list all the same. */
    private fun always(agentId: String, s: SessionDto) = s.pinned || graph.forks.made.any { (k, c) -> c.session.id == s.id && k.startsWith("$agentId/") }
    private val edge = ListEdge({ inView(graph.agents.value) }, { lanes(graph.agents.value) }, ::always)
    private fun lanes(agents: List<AgentConfig>): List<Lane> = agents.flatMap { a -> listOf(ownLane(a.id)) + otherLanes(a.id) }

    /** By agent: its own list came too late for what is on screen. It shows only so much of it, and nobody waits for it, until the list is at its top. */
    private val behind = mutableStateMapOf<String, Cut>()
    /** Of those: the ones that came late because they couldn't be read before, which the list says until they are all there. */
    private val lost = mutableStateMapOf<String, Boolean>()
    private fun joined(id: String) { behind.remove(id); lost.remove(id) }
    /** No answer after [PATIENCE_MS]: what the phone had saved of it doesn't hold the others any longer. */
    private val slow = mutableStateMapOf<String, Boolean>()
    private fun ownLane(id: String, whole: Boolean = false): Lane {
        val rows = pages[id] ?: return Lane(id, Lane.OWN, emptyList(), Lane.UNREAD, false)
        val floor = if (id in reach) reach[id]?.takeIf { hasMore[id] == true }?.let { r -> r.asReversed().firstNotNullOfOrNull { last -> rows.firstOrNull { it.id == last } } }?.let { Floor(it.activityEpoch) }
            else rows.getOrNull(PAGE - 1)?.let { Floor(it.activityEpoch) } // saved: its first page, then the pinned ones
        return Lane(id, Lane.OWN, rows.filter { hidden[chatKey(id, it.id)] != true && !it.archived }, floor, id !in failed && moreFailed[id] != true && slow[id] != true)
            .let { l -> behind[id]?.takeIf { !whole }?.of(l) ?: l }
    }

    /** #159: the chats not started in Talaria. Asked for only once the screen says they may be ([askOthers]). */
    private val others = OtherLanes(
        edge = { edge },
        ask = { a, from, limit, source -> (graph.client(a) ?: throw ApiException(ApiException.Kind.Network)).listSessions(from, limit, source).data },
        connected = { a -> (graph.client(a)?.healthDetailed()?.platforms as? JsonObject)?.keys.orEmpty() },
        who = { a -> graph.client(a) },
        allowed = { asksOthers && !graph.locked.value }, // the lock itself: the screen that says so may not be there
        keep = { a, them -> graph.scope.launch(graph.cacheIo) { graph.cache.putOthers(a, them) } },
    )
    private var asksOthers = false
    /** [yes]: not from behind the app lock. */
    fun askOthers(yes: Boolean) {
        if (yes == asksOthers) return
        asksOthers = yes
        if (!yes) return
        for (a in graph.agents.value) if (a.id in reach && a.id !in failed && others.unread(a.id)) { waitNoLonger(a.id); readOthers(a.id, fresh = false) }
    }
    private fun readOthers(agentId: String, fresh: Boolean) = scope.launch { others.read(agentId, fresh); settle() }
    /** What the phone had saved of them holds the others for so long, whichever answer takes its time. */
    private fun waitNoLonger(agentId: String) = scope.launch { delay(PATIENCE_MS); others.slow(agentId) }

    /** The copies made on this phone, by the original's key. */
    private var madeCopies by mutableStateOf<Map<String, String>>(emptyMap())

    init {
        // A quick first paint from the cache, read off the main thread. An agent's own list, if it came first, is newer.
        scope.launch {
            val saved = kotlinx.coroutines.withContext(graph.cacheIo) { graph.agents.value.map { a -> Triple(a.id, graph.cache.sessions(a.id), graph.cache.others(a.id)) } }
            saved.forEach { (id, own, theirs) ->
                if (own != null && id !in pages) pages[id] = own
                if (theirs != null) others.saved(id, theirs)
            }
        }
        scope.launch { graph.store.copies.catch { }.collect { madeCopies = it } }
        scope.launch { graph.sessionEdits.collect { (a, s) -> if (pages[a]?.any { it.id == s.id } == true) upsertLocal(a, s) } }
    }

    /** One with a copy in Talaria stands for both, as long as nothing was said in the original since: then the original is there too. */
    private fun otherLanes(agentId: String): List<Lane> {
        val theirs = others.of(agentId).ifEmpty { return emptyList() }
        val own = ownLane(agentId)
        // One that Hermes shortened since has another id, but its first part's parent and start.
        val made = own.rows.filter { it.parent_session_id != null }.groupBy { it.parent_session_id }
        fun copied(s: SessionDto): Boolean {
            val ids = listOfNotNull(s.id, s.lineageRootId)
            val known = ids.flatMap { made[it].orEmpty() }
            if (known.isNotEmpty()) return known.any { s.activityEpoch <= (it.started_at ?: it.activityEpoch) }
            val id = ids.firstNotNullOfOrNull { madeCopies[chatKey(agentId, it)] } ?: return false
            own.rows.firstOrNull { it.lineageRootId == id }?.let { return s.activityEpoch <= (it.started_at ?: it.activityEpoch) }
            // Not on the list, though it would stand above the original there: gone. Else it is only further down than was read.
            val read = agentId in reach && own.floor.let { it == null || s.activityEpoch >= it.at }
            return !read && hidden[chatKey(agentId, id)] != true && !graph.cache.gone(agentId, id)
        }
        return theirs.map { it.lane(agentId) }.map { l -> Lane(l.agent, l.source, l.rows.filterNot(::copied), l.floor, l.holds) }
    }

    /** What is on screen: the chats that stand by their date, from the top. [top]: the list is at its very top. */
    internal fun look(keys: List<String>, top: Boolean) {
        val now = Seen(keys, top && !searching)
        if (now == edge.seen) return
        edge.seen = now
        settle()
    }
    /** What came too late, or would have moved the screen, joins the list as soon as it can. */
    private fun settle() {
        for (a in graph.agents.value) {
            if (a.id in behind && a.id in reach && a.id !in failed && edge.fits(a.id, listOf(ownLane(a.id, whole = true)))) joined(a.id)
            if (others.waits(a.id)) scope.launch { others.settle(a.id) }
        }
    }

    /** Every loaded chat the list could show, before the search: as far down as all of it is there. [busy]: stands in NOW, wherever its date is. */
    private fun loaded(agents: List<AgentConfig>, busy: (String) -> Boolean = { false }): List<ChatRow> {
        val of = agents.associateBy { it.id }
        return Merged(inView(agents), lanes(agents)) { a, s -> always(a, s) || busy(chatKey(a, s.id)) }.shown.map { row(of.getValue(it.agent), it) }
    }
    private fun row(a: AgentConfig, s: Merged.Stand) = ChatRow(a, s.session, if (s.source == Lane.OWN) null else ChatSource.of(s.source))
    /** A chat that is loaded, also one further down than the list goes: it was on screen when a finger came down. */
    internal fun held(agents: List<AgentConfig>): (String) -> ChatRow? {
        val all by lazy { Merged(inView(agents), lanes(agents)).all.associateBy { it.key } }
        return { key -> all[key]?.let { s -> row(agents.first { it.id == s.agent }, s) } }
    }

    /** The title, and the first message's words as far as the agent's list gives them. */
    fun rows(agents: List<AgentConfig>, busy: (String) -> Boolean = { false }): List<ChatRow> {
        if (!searching) return loaded(agents, busy)
        val q = ChatSearch(search)
        return loaded(agents, busy).filter { q.finds(it.title, it.session.preview.orEmpty()) }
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
            asksOthers && scope.any { others.gaps(it.id) || !olderLeft(agents) && others.unsure(it.id) } -> "Searched $n saved or loaded ${chats(n)}."
            olderLeft(agents) -> "Searched the newest $n ${chats(n)}."
            else -> "Searched all $n ${chats(n)}."
        }
    }
    private fun chats(n: Int) = if (n == 1) "chat" else "chats"
    /** Some chat of the agents in view isn't loaded yet. */
    fun olderLeft(agents: List<AgentConfig>): Boolean = filterOn(agents).let { only -> agents.any { (only == null || it.id == only) && (hasMore[it.id] == true || others.more(it.id)) } }

    /** The chats last touched with one agent, from what the list already holds. Asks the agent for nothing. */
    fun recent(a: AgentConfig, limit: Int): List<ChatRow> = (pages[a.id] ?: emptyList()).map { ChatRow(a, it) }
        .filter { hidden[it.key] != true && !it.session.archived && !it.session.hidden }
        .distinctBy { it.key }.sortedByDescending { it.session.activityEpoch }.take(limit)

    fun failures(): Map<String, ApiException> = failed

    /** Some chat of one of [ids] is on the phone (whatever the search or filter). */
    fun anyOf(ids: Collection<String>): Boolean = ids.any { id -> others.of(id).any { it.rows.isNotEmpty() } || pages[id].orEmpty().any { !it.archived && hidden[chatKey(id, it.id)] != true } }

    /** Agents whose next page failed: not retried by itself, the list shows a retry row. */
    private val moreFailed = mutableStateMapOf<String, Boolean>()
    fun loadMoreFailed(only: String? = null): Boolean = graph.agents.value.any { (only == null || it.id == only) && (ownStuck(it.id) || it.id !in failed && others.stuck(it.id)) }
    private fun ownStuck(id: String) = hasMore[id] == true && (moreFailed[id] == true || id in lost || id in failed)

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
            others.forget { id -> graph.agents.value.none { it.id == id } }
            val health = if (withHealth) async { graph.health.refresh(agents.map { it.id }) } else null
            agents.map { a -> async {
                val patience = launch { delay(PATIENCE_MS); if (a.id !in reach) slow[a.id] = true }
                waitNoLonger(a.id)
                loadFirst(a, fresh); patience.cancel(); slow.remove(a.id)
                // Only now: they never keep Talaria's own waiting.
                if (a.id in failed || graph.client(a.id) == null) others.unreachable(a.id) else readOthers(a.id, fresh)
                if (!withHealth) recheck(a)
            } }.awaitAll()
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
    /** By agent: who sent what is loaded. At another address it is another list, and nothing of the old one stays for the screen's sake. */
    private val readFrom = HashMap<String, HermesClient>()

    /**
     * The list from its start, as far as it was loaded ([fresh]: only the newest): what was archived, deleted, unpinned or used
     * elsewhere is right again. One request, as always; Hermes gives at most [MOST].
     */
    private suspend fun loadFirst(a: AgentConfig, fresh: Boolean) { reading.getOrPut(a.id) { Mutex() }.withLock {
        val client = graph.client(a.id) ?: run {
            if (a.id in pages) { behind[a.id] = Cut.ALL; lost[a.id] = true } // nobody waits for it
            return
        }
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
            var data = page.data
            var rows = data.take(limit) // the pins from further down come after them
            val last = rows.indexOfFirst { it.id == had.lastOrNull() }
            val spare = more && last >= PAGE && last < rows.lastIndex
            if (spare) rows = rows.take(last + 1)
            // Hermes (v1.0.0) counts only rows that aren't pinned, though pinned ones take up places in the page: a full page may have more after it.
            var further = spare || page.has_more || (data.size >= limit && data.any { it.pinned })
            fun lane(holds: Boolean) = Lane(a.id, Lane.OWN, rows, rows.lastOrNull()?.takeIf { further }?.let { Floor(it.activityEpoch) }, holds)
            val before = pages[a.id].orEmpty()
            if (readFrom.put(a.id, client).let { it != null && it !== client }) pages.remove(a.id)
            val known = a.id in pages
            // So much came since that what is on screen isn't in it any more: read on, down to there.
            while (further && known && edge.loses(a.id, listOf(lane(ownLane(a.id).holds)))) {
                val next = client.listSessions(rows.size - 1, MOST).data
                if (next.isEmpty() || next.first().id != rows.last().id) break // it moved again
                val ids = rows.mapTo(HashSet()) { it.id }
                val new = next.take(MOST).filter { it.id !in ids } // pins from further up may fill the last page
                data = (data + next).distinctBy { it.id }; rows = rows + new; further = new.size >= MOST - 1
            }
            restored(a.id, data, away)
            val ids = rows.mapTo(HashSet()) { it.id }
            val shown = data.filter { it.id in ids || it.pinned }
            // One nobody waited for may not come in between what is on screen.
            val was = ownLane(a.id)
            if (was.holds && known || edge.fits(a.id, listOf(lane(true)))) joined(a.id)
            else {
                behind[a.id] = if (known) Cut.at(was) else Cut.NOTHING
                if (a.id in failed || moreFailed[a.id] == true) lost[a.id] = true
            }
            pages[a.id] = shown
            reach[a.id] = rows.filter { !it.archived }.map { it.id }
            meanwhile.remove(a.id)?.forEach { change(a.id, it) }
            hasMore[a.id] = further
            copies(a.id, client, askedAt, shown, before)
            failed.remove(a.id); readAt[a.id] = came
            moreFailed[a.id] = false
            graph.scope.launch(graph.cacheIo) { graph.cache.putSessions(a.id, page.data.filterIndexed { i, s -> i < PAGE || s.pinned }) }
            graph.unread.counted(a.id, data)
            forgetGone(a.id, data, before, askedAt, marked)
            graph.scope.launch { graph.forks.listed(a.id, data.map { it.id }) } // a /branch's copy listed is known to be there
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

    /** Where the list ends for now: it goes on from there by itself once the owner comes near. Null: nothing more to ask for. */
    internal val end: Mark? get() = edge.now().let { l -> l.edge.takeIf { l.holding(OtherLanes.ENOUGH).any(::readable) } }
    private fun readable(l: Lane) = if (l.source == Lane.OWN) l.agent in reach else asksOthers && others.readable(l.agent, l.source)

    /** The next older ones, of the lists that hold the end ([only]: of one agent, "Search older chats"). [userAsked]: also of those that failed before. */
    fun loadMore(userAsked: Boolean = false, only: String? = null) {
        if (loadingMore) return
        val agents = graph.agents.value.filter { only == null || it.id == only }
        val again = if (userAsked) agents.filter { ownStuck(it.id) || it.id in behind || others.gaps(it.id) } else emptyList()
        if (again.isEmpty() && end == null) return
        loadingMore = true
        scope.launch {
            try {
                val had = edge.now().shown.size
                again.map { a -> async {
                    if (ownStuck(a.id) || a.id in behind) {
                        if (a.id in failed) loadFirst(a, fresh = false)
                        // As far down as the list is by now, then it goes on with the others.
                        if (a.id in failed) moreFailed[a.id] = true
                        else {
                            // Until it is read down to there it shows only what it did: else it would hold the list again, far above the screen.
                            if (moreFailed[a.id] == true) {
                                behind.getOrPut(a.id) { Cut.at(ownLane(a.id, whole = true)) }
                                lost[a.id] = true
                                ownMore(a)
                            }
                            while (moreFailed[a.id] != true && hasMore[a.id] == true && edge.loses(a.id, listOf(ownLane(a.id, whole = true)))) ownMore(a)
                            if (moreFailed[a.id] != true) joined(a.id)
                        }
                    }
                    others.tryAgain(a.id)
                } }.awaitAll()
                var pages = 0
                while (pages++ < MORE_PAGES && edge.now().shown.size < had + OtherLanes.ENOUGH) {
                    val next = edge.now().holding(OtherLanes.ENOUGH).filter(::readable).groupBy({ it.agent }, { it.source })
                    if (next.isEmpty()) break
                    next.flatMap { (id, of) -> listOfNotNull(
                        agents.firstOrNull { it.id == id && Lane.OWN in of }?.let { async { ownMore(it) } },
                        async { others.further(id, of.toSet()) },
                    ) }.awaitAll()
                }
                settle()
            } finally { loadingMore = false }
        }
    }

    /** One page more of an agent's own chats. */
    private suspend fun ownMore(a: AgentConfig) {
        val client = graph.client(a.id) ?: run { moreFailed[a.id] = true; return } // said, and not asked for over and over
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
                    return
                }
                loadFirst(a, fresh = false)
                if (a.id in failed) { moreFailed[a.id] = true; return }
                if (hasMore[a.id] != true) return
            }
            moreFailed[a.id] = true // the list moved twice: said, with a way to ask again
        } catch (_: ApiException) {
            moreFailed[a.id] = true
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
        private const val MORE_PAGES = 3
        private const val PATIENCE_MS = 2_000L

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

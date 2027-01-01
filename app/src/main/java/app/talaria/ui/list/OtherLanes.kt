package app.talaria.ui.list

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.ApiException
import app.talaria.api.SessionDto
import app.talaria.chat.ChatSource
import app.talaria.chat.OtherChats
import app.talaria.chat.SourcePages
import app.talaria.data.SavedOther
import app.talaria.data.SavedOthers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** One source's chats of one agent in the chat list: as [pages] has read them, or as the phone had [saved] them. */
internal class OtherLane(val source: String, pages: SourcePages?, private val saved: List<SessionDto> = emptyList(), above: Double? = null) {
    var pages by mutableStateOf(pages)
    /** Every chat later than that moment is known, though the source itself may not have been asked. */
    var above by mutableStateOf(above)
    var failed by mutableStateOf(false); private set
    /** Only what the phone had saved is here, and the agent takes long to answer: nobody waits for it, but nothing failed. */
    var late by mutableStateOf(false)
    /** It came too late for what the owner is looking at: it shows only so much, and nobody waits for it. */
    var behind by mutableStateOf<Cut?>(null); private set
    /** Some of it couldn't be read, and isn't here yet. */
    var lost by mutableStateOf(false); private set
    /** Nobody waits for it. */
    val aside get() = failed || late || behind != null

    fun fail() { failed = true; lost = true }
    /** Read as far as the list goes, but for what [cut] leaves out. */
    fun came(cut: Cut? = null) { failed = false; late = false; behind = cut; if (cut == null) lost = false }

    val rows: List<SessionDto> get() = pages?.rows ?: saved
    val floor: Floor? get() {
        val p = pages ?: return above?.let { Floor(it, withIt = false) }
        if (!p.more) return null
        val last = p.rows.lastOrNull()?.activityEpoch
        return above?.takeIf { last == null || it <= last }?.let { Floor(it, withIt = false) } ?: last?.let { Floor(it) } ?: Lane.UNREAD
    }
    fun whole(agent: String) = Lane(agent, source, rows, floor, !failed && !late)
    fun lane(agent: String) = whole(agent).let { l -> behind?.of(l) ?: l }
}

/**
 * 0.0.12: the chats that weren't started in Talaria, for the chat list. Hermes can be asked for one source or for all, and has no
 * list of sources. So its newest 200 of any kind come first: they hold every source's chats down to the last of them, and say
 * which there are. Further down each source is read for itself, and so it is when the list is read again.
 *
 * Always after the agent's own chats, which never wait for these, and only while [allowed] (not from behind the app lock).
 * [who]: the agent at its address with its key; at another one it is read anew.
 */
internal class OtherLanes(
    private val edge: () -> ListEdge,
    private val ask: suspend (agent: String, from: Int, limit: Int, source: String?) -> List<SessionDto>,
    private val connected: suspend (agent: String) -> Set<String>,
    private val who: (agent: String) -> Any?,
    private val allowed: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val page: Int = SourcePages.PAGE,
    private val newest: Int = OtherChats.NEWEST,
    private val keep: (agent: String, SavedOthers) -> Unit = { _, _ -> },
) {
    private class Part(var who: Any?) {
        var lanes by mutableStateOf<List<OtherLane>>(emptyList())
        /** Read, but it would move what the owner looks at: it waits for the top of the list. */
        var waiting: List<OtherLane>? = null
        /** When the newest of any kind were read; 0: not since the app was opened. */
        var looked by mutableStateOf(0L)
        /** Nothing could be read the last time. */
        var failed by mutableStateOf(false)
        /** There may be sources nobody could name. */
        var unsure by mutableStateOf(false)
        /** A look found more than could join, and it was let go: the next one is made as soon as the list is at its top. */
        var dropped by mutableStateOf(false)
        val turn = Mutex()
        /** Asked for once more while it was being read; true: from its start. */
        var again: Boolean? = null
    }
    private val parts = mutableStateMapOf<String, Part>()
    /** Two requests at a time to each agent: Stop and approvals share its few connections. One that hangs is in nobody else's way. */
    private val turns = HashMap<String, Semaphore>()
    private suspend fun list(agent: String, from: Int, limit: Int, source: String?) =
        turns.getOrPut(agent) { Semaphore(2) }.withPermit {
            // Locked while it waited for its turn: that load ends here, and nothing counts as failed.
            if (!allowed()) throw CancellationException("locked")
            bare(ask(agent, from, limit, source))
        }

    fun of(agent: String): List<OtherLane> = parts[agent]?.lanes.orEmpty()

    /** What the phone had saved, for a first look before the agent answers. */
    fun saved(agent: String, s: SavedOthers) {
        if (agent in parts) return
        parts[agent] = Part(null).also { p -> p.lanes = s.rows.filter { ChatSource.isOther(it.source) }.groupBy { it.source }.map { (source, rows) -> OtherLane(source, null, rows.map { it.session() }, s.to) } }
    }

    fun forget(gone: (String) -> Boolean) = parts.keys.filter(gone).forEach { parts.remove(it); turns.remove(it) }

    /** Not to be reached: what is there of it stays, and nobody waits for the rest. */
    fun unreachable(agent: String) { parts[agent]?.lanes?.forEach { it.fail() } }
    /** It takes long: nobody waits any longer for what was only saved. */
    fun slow(agent: String) { parts[agent]?.lanes?.forEach { if (it.pages == null) it.late = true } }

    /** Some couldn't be read, and are still missing. The agent itself did answer. */
    fun stuck(agent: String) = parts[agent]?.let { p -> p.failed || p.lanes.any { it.lost && it.floor != null } } == true
    /** Some are missing further up than the list goes: they couldn't be read, or only wait for the list's top. */
    fun gaps(agent: String) = stuck(agent) || of(agent).any { it.aside && it.floor != null }
    /** Not all of its chats are here. */
    fun more(agent: String) = of(agent).any { it.floor != null }
    /** It can't be said that all were looked at. */
    fun unsure(agent: String) = parts[agent].let { it == null || it.looked == 0L || it.unsure || it.failed || it.waiting != null }

    private fun Part.current(agent: String) = parts[agent] === this && who === who(agent)

    /** The agent's own chats have just been read. [fresh]: from the start, else as far as they were shown. */
    suspend fun read(agent: String, fresh: Boolean) {
        val now = who(agent) ?: return
        val part = parts[agent]?.takeIf { it.who == null || it.who === now } ?: Part(now).also { parts[agent] = it }
        part.who = now
        if (!allowed()) return
        if (!part.turn.tryLock()) { part.again = part.again == true || fresh; return }
        try {
            var anew = fresh
            while (true) {
                part.again = null
                val due = edge().seen.top && now() - part.looked > LOOK_AGAIN_MS
                if (anew || part.failed || part.lanes.isEmpty() || due) look(agent, part) else {
                    // Scrolled before the first answer: no look was made yet, and only a look finds what wasn't saved. The top of the list makes it.
                    if (part.looked == 0L) part.dropped = true
                    reread(agent, part)
                }
                anew = part.again ?: break
                if (!part.current(agent)) break
            }
        } finally { part.turn.unlock() }
    }

    /** The list moved under the eye, or the app was unlocked: what was put off may be possible now. */
    suspend fun settle(agent: String) {
        val part = parts[agent] ?: return
        part.lanes.forEach { l -> if (l.behind != null && !l.failed && !l.late && edge().fits(agent, listOf(l.whole(agent)))) l.came() }
        if (part.dropped && edge().seen.top && part.current(agent) && allowed()) { part.dropped = false; return read(agent, fresh = true) }
        val waiting = part.waiting ?: return
        if (!part.current(agent) || !edge().seen.top && !edge().fits(agent, waiting.map { it.lane(agent) }, all = true) || !part.turn.tryLock()) return
        try { part.waiting?.let { join(agent, part, it) } } finally { part.turn.unlock() }
    }
    fun waits(agent: String) = parts[agent]?.let { p -> p.waiting != null || p.dropped || p.lanes.any { it.behind != null } } == true
    fun readable(agent: String, source: String) = of(agent).any { it.source == source && it.pages != null }
    /** Not read yet in this run of the app. */
    fun unread(agent: String) = parts[agent].let { it == null || it.looked == 0L && it.waiting == null }

    private fun pages(agent: String, source: String, first: List<SessionDto> = emptyList(), more: Boolean = true) = SourcePages(source, first, more) { from, limit -> list(agent, from, limit, source) }
    /** A pin made in Hermes means nothing here: such a chat stands by its date. */
    private fun bare(l: List<SessionDto>) = l.map { if (it.pinned) it.copy(pinned = false) else it }

    /** The newest of any kind. */
    private suspend fun look(agent: String, part: Part) {
        val data = try { list(agent, 0, newest, null) } catch (_: ApiException) {
            part.failed = true; part.lanes.forEach { it.fail() }
            return
        }
        if (!part.current(agent)) return
        val whole = data.size < newest
        val window = data.take(newest) // the pinned ones from further down come after them
        val there = window.filter { !it.archived && !it.hidden && ChatSource.isOther(it.source) }.groupBy { it.source!! }
        // There are more: also of the apps connected now, which may have none among the newest.
        val asks = allowed() // locked meanwhile: they are asked at the next look, which is then due
        val apps = if (whole || !asks) emptySet() else try { connected(agent) } catch (_: ApiException) { emptySet() }
        val sources = if (whole) there.keys else (there.keys + part.lanes.map { it.source } + ChatSource.AT_THE_COMPUTER + apps).filter(ChatSource::isOther).take(OtherChats.MOST_SOURCES)
        val above = if (whole) null else window.minOf { it.activityEpoch }
        val new = sources.map { OtherLane(it, pages(agent, it, there[it].orEmpty(), more = !whole), above = above) }
        if (!part.current(agent)) return
        part.failed = false; part.dropped = false; part.looked = if (whole || asks) now() else 0L; part.unsure = !whole
        join(agent, part, new)
    }

    /**
     * [new] comes into the list in one go, read on until nothing on the screen has to go for it. While the owner reads further
     * down, chats that were never shown wait until the list is back at its top; others are read again as far as they were shown.
     */
    private suspend fun join(agent: String, part: Part, read: List<OtherLane>) {
        var new = read
        while (part.current(agent)) {
            // One that couldn't be read on stays as it was.
            new = new.map { l -> if (!l.failed) l else part.lanes.firstOrNull { it.source == l.source }?.also { it.fail() } ?: l }
            val lanes = new.map { it.lane(agent) }
            if (edge().fits(agent, lanes, all = true)) break
            if (!edge().seen.top && part.lanes.isNotEmpty()) { part.dropped = true; return reread(agent, part) }
            if (!edge().seen.top || !allowed()) { part.waiting = new; return }
            val next = Merged(listOf(agent), lanes).holding(ENOUGH).map { it.source }.toSet()
            if (next.isEmpty()) break
            coroutineScope { new.filter { it.source in next }.map { l -> async { next(agent, l) } }.awaitAll() }
        }
        if (!part.current(agent)) return
        part.waiting = null; part.lanes = new; saves(agent, part)
    }

    private suspend fun next(agent: String, l: OtherLane) {
        val p = l.pages ?: return
        p.next(page)
        if (l.pages !== p) return
        if (p.failed != null) l.fail()
        if (p.moved || p.shifted) again(agent, l) // the list changed further up since
    }

    /**
     * Each source, as far as the list shows it: what is new, gone or used since is right again. One swap for each.
     * Not one that had none: the next look finds its first.
     */
    private suspend fun reread(agent: String, part: Part) {
        val some = part.lanes.filterNot { it.rows.isEmpty() && it.floor == null && !it.failed }
        coroutineScope { some.map { async { again(agent, it) } }.awaitAll() }
        if (part.current(agent)) saves(agent, part)
    }

    /** [asked]: the owner wants the rest of it, wherever it stands. False: another reading of it ended first, and this one counts for nothing. */
    private suspend fun again(agent: String, l: OtherLane, asked: Boolean = false): Boolean {
        val before = l.pages
        val with = !l.aside
        /** How far it is read: as far as the list goes. One left behind, or not in view, only as far as it was, unless the list is at its top. Null: to its end. */
        fun to(): Mark? {
            val now = edge().now()
            val end = now.end(l.lane(agent))
            if (!edge().inView(agent)) return end
            val all = asked || edge().seen.top
            val list = now.edge ?: if (all && !with) now.span(edge().seen.keys)?.endInclusive else null
            return if (with || all) list else listOfNotNull(list, end).minOrNull()
        }
        repeat(2) {
            val p = pages(agent, l.source)
            while (!p.moved && !p.shifted) {
                if (!allowed()) return true
                if (l.pages !== before) return false
                val to = to()
                val read = OtherLane(l.source, p).lane(agent)
                if (!p.more || p.rows.isNotEmpty() && to != null && edge().now().covers(read, to)) {
                    // The rest of one that nobody waited for would come in between what is on screen: not yet.
                    val cut = when {
                        with -> null
                        asked -> Cut.ALL.takeIf { edge().loses(agent, listOf(read)) }
                        else -> if (edge().fits(agent, listOf(read))) null else Cut.at(l.lane(agent))
                    }
                    l.pages = p; l.above = null; l.came(cut)
                    return true
                }
                val had = if (p.rows.isEmpty()) edge().now().all.count { it.agent == agent && it.source == l.source && (to == null || it.mark <= to) } + SPARE else newest
                // Hermes gives at most [newest] in one answer, and the next page begins with some of the last.
                p.next(had.coerceIn(page, if (p.rows.isEmpty()) newest else maxOf(page, newest - SourcePages.OVERLAP)))
                if (p.failed != null) {
                    l.fail()
                    return true
                }
            }
        }
        l.fail() // it changed twice while it was read
        return true
    }

    /** One page more of these [sources], which hold the list. */
    suspend fun further(agent: String, sources: Set<String>): Unit = coroutineScope {
        if (allowed()) of(agent).filter { it.source in sources }.map { l -> async { next(agent, l) } }.awaitAll()
    }

    /** "Tap to try again". */
    suspend fun tryAgain(agent: String) {
        val part = parts[agent] ?: return
        if (!allowed()) return
        if (part.failed || part.lanes.isEmpty()) {
            part.turn.withLock { } // one under way answers this too
            if (part.failed || part.lanes.isEmpty()) read(agent, fresh = false)
        }
        if (part.failed) return
        var due = part.lanes.filter { it.aside }
        while (due.isNotEmpty() && allowed() && part.current(agent)) {
            val done = coroutineScope { due.map { l -> async { l.takeIf { again(agent, l, asked = true) } } }.awaitAll() }.filterNotNull()
            // The list may be read again at the same time, on a return to the app. What that leaves out was asked for all the same.
            val overtaken = due.filter { it !in done || it !in part.lanes }.map { it.source }
            due = part.lanes.filter { it.aside && it.source in overtaken }
        }
    }

    /** Only what may be shown without the agent: no chat with one missing above it. */
    private fun saves(agent: String, part: Part) {
        val all = Merged(listOf(agent), part.lanes.map { l -> Lane(agent, l.source, l.rows, l.floor, true) })
        val more = all.shown.getOrNull(SAVED)?.session?.activityEpoch
        val to = more ?: all.edge?.at
        keep(agent, SavedOthers(all.shown.filter { to == null || it.session.activityEpoch > to }.map { SavedOther.of(it.source, it.session) }, to))
    }

    companion object {
        /** So many more chats than before make a page worth it: a fling doesn't come to its end meanwhile. */
        const val ENOUGH = 30
        /** Room for a few new ones when a list is read again. */
        private const val SPARE = 5
        private const val SAVED = 60
        /** On a return to the app after so long, the newest of any kind are read again: there may be a source not seen before. */
        private const val LOOK_AGAIN_MS = 30 * 60_000L
    }
}

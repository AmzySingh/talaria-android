package app.talaria.ui

import app.talaria.api.ApiException
import app.talaria.api.SessionDto
import app.talaria.chat.ChatSource
import app.talaria.chat.SourcePages
import app.talaria.data.SavedOthers
import app.talaria.data.chatKey
import app.talaria.ui.list.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/**
 * The chat list out of many lists, against made-up agents: what is on screen neither goes nor moves apart, nothing older
 * stands above a place where something isn't loaded, and an agent that can't be reached holds nobody up.
 */
class ListEdgeTest {
    private class Chat(var id: String, val source: String, var at: Double, var pinned: Boolean = false, var root: String? = null)

    /** An agent as Hermes answers: by date, then by id; the pinned ones the page missed after it. */
    private class Agent(val id: String) {
        val chats = ArrayList<Chat>()
        var down = false
        val broken = HashSet<String>()
        fun list(from: Int, limit: Int, source: String?): List<SessionDto> {
            if (down || source in broken) throw ApiException(ApiException.Kind.Network)
            val all = chats.filter { source == null || it.source == source }.sortedWith(compareByDescending<Chat> { it.at }.thenByDescending { it.id })
            val window = all.drop(from).take(limit)
            return (window + all.filter { it.pinned && it !in window }).map { SessionDto(it.id, source = it.source, title = it.id, last_active = it.at, pinned = it.pinned, lineageRootId = it.root) }
        }
    }

    private class World(seed: Int) {
        /** What happened, for the seed that is told in full. */
        val told = ArrayList<String>()
        fun tell(what: String) {
            told += "$what | seen ${edge.seen.top} ${edge.seen.keys.map(::short)} | edge ${edge.now().edge} | " + agents.joinToString(" ") { a -> (listOf(ownLane(a.id)) + others.of(a.id).map { it.lane(a.id) })
                .joinToString(",") { l -> "${a.id}/${l.source.ifEmpty { "own" }}:${l.rows.size}@${l.floor?.at}${if (l.holds) "" else "-"}" } }
        }
        private fun short(k: String) = k.replace("api_server", "own")
        val r = Random(seed)
        val page = r.nextInt(3, 9); val newest = r.nextInt(page, 40)
        val rows = r.nextInt(2, 7) // on screen
        val agents = List(r.nextInt(1, 4)) { a -> Agent("a$a").also { g -> fill(g) } }
        var order = agents.map { it.id }
        /** Changed since the beginning: where such a chat stands is only right once it was read again. */
        val changed = HashSet<String>()
        var clock = 1_000_000.0; var ids = 0; var requests = 0; var restless = 0.0
        /** Agents and sources that couldn't be read at some time. */
        val missed = HashSet<String>()
        var asked = false // what is going on was asked for by the owner
        val savedNow = HashMap<String, SavedOthers>()

        private fun fill(g: Agent) {
            val every = listOf("api_server", "telegram", "local", "discord", "cron", "zork")
            for (s in every) {
                val n = if (r.nextInt(4) == 0) 0 else if (s == "cron") r.nextInt(0, 150) else r.nextInt(0, 45)
                val span = listOf(20, 200, 3000).random(r)
                repeat(n) { i -> g.chats += Chat("$s-$i", s, 1_000.0 - r.nextInt(span) / (if (r.nextBoolean()) 1.0 else 7.0), pinned = r.nextInt(25) == 0) }
            }
        }

        // Talaria's own, as the list model reads them: one request, first.
        inner class Own { var pages: SourcePages? = null; var failed = false; var behind: Cut? = null }
        val own = agents.associate { it.id to Own() }
        fun laneOf(a: String, p: SourcePages?, holds: Boolean) = Lane(a, Lane.OWN, p?.rows.orEmpty(), p?.takeIf { it.more && it.rows.isNotEmpty() }?.let { Floor(it.rows.last().activityEpoch) }, holds)
        fun ownLane(a: String, whole: Boolean = false) = own.getValue(a).let { o -> if (o.pages == null) Lane(a, Lane.OWN, emptyList(), Lane.UNREAD, false) else laneOf(a, o.pages, !o.failed).let { l -> o.behind?.takeIf { !whole }?.of(l) ?: l } }

        val edge = ListEdge({ order }, { agents.map { ownLane(it.id) } + agents.flatMap { a -> others.of(a.id).map { it.lane(a.id) } } })
        val others: OtherLanes by lazy { OtherLanes({ edge }, ::ask, { a -> if (agents.first { it.id == a }.down) throw ApiException(ApiException.Kind.Network) else setOf("telegram", "discord") }, { it }, { true }, { 1L }, page, newest) { a, s -> savedNow[a] = s } }

        suspend fun ask(a: String, from: Int, limit: Int, source: String?): List<SessionDto> {
            requests++; check(requests < 4_000) { "it never ends" }
            val g = agents.first { it.id == a }
            if (r.nextDouble() < restless) mutate()
            if (r.nextInt(3) == 0) yield()
            look("before an answer")
            val l = try { g.list(from, limit, source) } catch (e: ApiException) { missed += "$a ${source ?: "*"}"; throw e }
            if (r.nextInt(3) == 0) yield()
            return l
        }

        suspend fun readOwn(a: String, anew: Boolean = false) {
            val o = own.getValue(a); val had = o.pages?.rows?.size ?: 0
            val p = SourcePages("api_server") { f, l -> ask(a, f, l, "api_server").map { it.copy(pinned = false) } }
            p.next(maxOf(page, had + 3))
            while (p.failed == null && p.more && !p.moved && o.pages != null && edge.loses(a, listOf(laneOf(a, p, ownLane(a).holds)))) p.next(page)
            if (p.failed != null) { o.failed = true; others.unreachable(a); return }
            if (p.moved) return readOwn(a, anew)
            val was = ownLane(a)
            o.behind = if (was.holds && o.pages != null || edge.fits(a, listOf(laneOf(a, p, true)))) null else if (o.pages != null) Cut.at(was) else Cut.NOTHING
            o.pages = p; o.failed = false
            look("own read")
            others.read(a, fresh = anew || r.nextInt(4) == 0 && edge.seen.top)
        }
        suspend fun refresh(anew: Boolean = false) = kotlinx.coroutines.coroutineScope { agents.shuffled(r).map { a -> async { readOwn(a.id, anew) } }.awaitAll(); settle() }
        suspend fun settle() {
            for (a in agents) { own.getValue(a.id).let { o -> if (o.behind != null && !o.failed && edge.fits(a.id, listOf(ownLane(a.id, whole = true)))) o.behind = null }; look("own settled"); others.settle(a.id); look("settled") }
        }
        suspend fun more(): Boolean {
            val h = edge.now().holding(3); if (h.isEmpty()) return false
            kotlinx.coroutines.coroutineScope { h.groupBy { it.agent }.map { (a, l) -> async {
                if (l.any { it.source == Lane.OWN }) own.getValue(a).let { o -> o.pages!!.next(page); if (o.pages!!.failed != null) o.failed = true; if (o.pages!!.shifted || o.pages!!.moved) readOwn(a) }
                others.further(a, l.mapTo(HashSet()) { it.source })
            } }.awaitAll() }
            return true
        }

        // ---- the screen ----
        private var on: List<Merged.Stand> = emptyList()
        fun dated() = edge.now().shown
        fun scroll(to: Int) {
            val l = dated(); val at = to.coerceIn(0, maxOf(0, l.size - rows))
            on = l.drop(at).take(rows); edge.seen = Seen(on.map { it.key }, top = at == 0)
        }
        fun key(m: Merged.Stand) = m.key
        fun look(where: String) {
            tell(where)
            for (a in agents) if (missed.none { it.startsWith("${a.id} ") } && restless == 0.0) assertFalse("$where: nothing of ${a.id} ever failed", others.stuck(a.id))
            val all = edge.now(); val shown = all.shown; val keys = shown.map { it.key }
            // 2. Between what is shown, nothing of a list that is being kept up is missing.
            val end = shown.lastOrNull()?.mark
            for ((i, a) in agents.withIndex()) if (a.id in order && end != null) {
                val lanes = (others.of(a.id).map { it.lane(a.id) } + ownLane(a.id).takeIf { own.getValue(a.id).pages != null }).filterNotNull()
                val have = keys.toHashSet()
                for (l in lanes) for (c in a.chats) if ((if (l.source == Lane.OWN) "api_server" else l.source) == c.source && chatKey(a.id, c.id) !in changed) {
                    val m = Mark(c.at, order.indexOf(a.id), l.source)
                    val gap = all.end(l).let { it == null || m < it }
                    if ((l.holds || gap) && m < end && all.edge.let { it == null || m < it }) assertTrue("$where: ${c.id} of ${a.id} is missing above ${shown.last().key} (list $i)", chatKey(a.id, c.id) in have)
                    if (!l.holds && l.source != Lane.OWN) assertTrue("$where: ${l.source} of ${a.id} is behind for no reason", missed.any { it == "${a.id} *" || it == "${a.id} ${l.source}" || it == "${a.id} api_server" } || edge.seen.keys.isNotEmpty())
                }
            }
            assertEquals("$where: the order", shown.sortedBy { it.mark }.map { it.key }, keys)
            // 1. What is on screen.
            val still = on.filter { it.key !in changed }
            val gone = still.filter { it.key !in keys }
            if (edge.seen.top) assertTrue("$where, at the top: ${gone.map { it.key }} went for nothing (${shown.size} shown, ${on.size} on screen)", gone.isEmpty() || shown.size >= on.size)
            else {
                assertTrue("$where: ${gone.map { it.key }} went from the screen", gone.isEmpty())
                if (still.size > 1 && !asked) {
                    val had = still.mapTo(HashSet()) { it.key }
                    val from = keys.indexOf(still.first().key); val to = keys.indexOf(still.last().key)
                    val between = keys.subList(from, to + 1).filter { it !in had && it !in changed }
                    assertTrue("$where: $between came in between what is on screen", between.isEmpty())
                }
            }
        }

        // ---- the agents' own life ----
        fun mutate() {
            val a = agents.random(r); val c = a.chats.randomOrNull(r)
            when (r.nextInt(5)) {
                0 -> { val s = listOf("api_server", "telegram", "cron", "zork").random(r); a.chats += Chat("new-${ids++}", s, ++clock); changed += chatKey(a.id, a.chats.last().id) }
                1 -> c?.let { a.chats -= it; changed += chatKey(a.id, it.id) }
                2 -> c?.let { changed += chatKey(a.id, it.id); it.root = it.root ?: it.id; it.id = "short-${ids++}"; it.at = ++clock; changed += chatKey(a.id, it.id) }
                else -> c?.let { it.at = ++clock; changed += chatKey(a.id, it.id) }
            }
        }
        /** Own chats and every source the app can know of. */
        fun truth(only: (Agent) -> Boolean) = agents.filter(only).flatMap { a -> a.chats.filter { c -> c.source == "api_server" || ChatSource.isOther(c.source) && others.of(a.id).any { it.source == c.source } }.map { chatKey(a.id, it.id) } }.toSet()
    }

    private suspend fun World.step() {
        asked = false
        when (r.nextInt(12)) {
            0, 1 -> refresh()
            2, 3 -> { scroll(r.nextInt(0, 60)); settle() }
            4 -> { scroll(0); settle() }
            5, 6 -> { scroll(Int.MAX_VALUE); settle(); more() }
            7 -> mutate()
            8 -> { val a = agents.random(r); a.down = !a.down }
            9 -> { val a = agents.random(r); val s = listOf("telegram", "local", "discord").random(r); if (!a.broken.remove(s)) a.broken += s }
            10 -> { order = if (order.size == agents.size) listOf(agents.random(r).id) else agents.map { it.id }; on(this); settle() }
            else -> { asked = true; for (a in agents) { if (own.getValue(a.id).let { it.failed || it.behind != null }) { readOwn(a.id); own.getValue(a.id).let { o -> while (!o.failed && o.pages!!.more && !o.pages!!.moved && edge.loses(a.id, listOf(ownLane(a.id, whole = true)))) { o.pages!!.next(page); o.failed = o.pages!!.failed != null }; o.behind = null } }; others.tryAgain(a.id) }; settle() }
        }
        look("after a step"); scrollStays()
    }
    private fun on(w: World) { w.edge.seen = Seen(); w.scroll(0) }
    /** What the screen shows now is what counts from here on: it stands where its first chat that stayed does. */
    private fun World.scrollStays() { val l = dated().map { it.key }; val at = if (edge.seen.top) 0 else edge.seen.keys.map { l.indexOf(it) }.firstOrNull { it >= 0 } ?: 0; scroll(at) }

    private class Wrong(val seed: Int, message: String, val told: List<String>, why: Throwable) : AssertionError(message, why)

    /** Every one is tried. A few that went wrong are told, and of each kind the one that took the fewest steps with what led to it. */
    private fun all(seeds: IntRange, restless: Double) {
        val wrong = seeds.mapNotNull { s -> runCatching { run(s, restless) }.exceptionOrNull() as Wrong? }
        val kinds = wrong.groupBy { it.message!!.substringAfter(": ").replace(Regex("\\[.*]|\\S*\\d\\S*"), "") }
        if (wrong.isNotEmpty()) throw AssertionError("${wrong.size} of ${seeds.count()} went wrong:\n" + wrong.take(8).joinToString("\n") { it.message!! } + kinds.values.take(6).joinToString("") { k ->
            val w = k.minBy { it.told.size }; "\n\n${k.size} like this: ${w.message}\n" + w.told.takeLast(7).joinToString("\n") { it.take(1_200) }
        })
    }

    private fun run(seed: Int, restless: Double) = runBlocking {
        val w = World(seed)
        try {
            with(w) {
                this.restless = restless
                // Now and then an agent is away from the start, or was there the last time the app was open.
                if (r.nextInt(4) == 0) agents.random(r).down = true
                refresh(); scrollStays()
                repeat(25) { step() }
                // All is quiet and the list is at its top: read again, it is right.
                this.restless = 0.0; agents.forEach { it.broken.clear(); it.down = false }; if (r.nextBoolean()) agents.random(r).down = true
                order = agents.map { it.id }; on(this); refresh(); scroll(0); refresh(anew = true); scroll(0); settle() // a source's first chat is found by a new look
                val up = agents.filter { !it.down }
                for (a in up) for (l in others.of(a.id)) assertTrue("${l.source} of ${a.id} holds again", l.behind == null && !l.failed)
                for (a in up) assertFalse("nothing of ${a.id} is missing", others.stuck(a.id))
                val seen = dated(); val end = seen.lastOrNull()?.mark
                for (a in up) for (c in a.chats) if (chatKey(a.id, c.id) in truth { true }) {
                    val m = Mark(c.at, order.indexOf(a.id), if (c.source == "api_server") Lane.OWN else c.source)
                    if (end != null && m < end) assertTrue("right as it is now: ${c.id} of ${a.id}", seen.any { it.key == chatKey(a.id, c.id) && it.mark == m })
                }
                var n = 0; while (more()) { look("to the end"); check(n++ < 500) { "no end" } }
                val there = dated().map { it.key }
                assertEquals("each once", there.size, there.toSet().size)
                val mine = there.filter { k -> up.any { k.startsWith(chatKey(it.id, "")) } }.toSet()
                assertEquals("everything of who can be reached", truth { it in up }, mine)
            }
        } catch (e: Throwable) { throw Wrong(seed, "seed $seed, restless $restless: ${e.message.orEmpty().take(300)}", w.told, e) }
    }

    @Test fun manyMadeUpAgents() = all(0 until 1500, restless = 0.0)
    @Test fun whileChatsAreUsedElsewhere() = all(5000 until 6500, restless = 0.15)
}

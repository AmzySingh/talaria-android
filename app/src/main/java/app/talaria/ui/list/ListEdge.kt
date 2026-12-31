package app.talaria.ui.list

import app.talaria.api.SessionDto
import app.talaria.data.chatKey

// The chat list is many lists in one: each agent's own chats, and those of every other app it has chats from. Each is read a
// page at a time. How far down they can be shown together, and when one may join, is worked out here. Pure: no Compose, no agent.

/** Where a chat stands, first the newest. Of the same moment: by agent, then Talaria's own, then by source; within one list as its agent sends it. */
internal data class Mark(val at: Double, val agent: Int, val source: String) : Comparable<Mark> {
    override fun compareTo(other: Mark): Int =
        other.at.compareTo(at).takeIf { it != 0 } ?: agent.compareTo(other.agent).takeIf { it != 0 } ?: source.compareTo(other.source)
}

/** How far down a list was read: to its chat of that moment, or ([withIt] false) only to right above that moment. */
internal data class Floor(val at: Double, val withIt: Boolean = true)

/**
 * One agent's chats from one [source] ([OWN]: Talaria's), newest first with none missing in between. [floor]: how far they were
 * read; null: to their end, [UNREAD]: not at all. [holds]: nothing past that is shown, as some of its own may belong there. Not one that can't be read
 * now, nor one that came too late for what the owner is looking at.
 */
internal class Lane(val agent: String, val source: String, val rows: List<SessionDto>, val floor: Floor?, val holds: Boolean) {
    companion object { const val OWN = ""; val UNREAD = Floor(Double.MAX_VALUE) }
}

/** What is on the screen of the list: the chats that stand by their date there ([keys], from the top). [top]: it is at its very top. */
internal data class Seen(val keys: List<String> = emptyList(), val top: Boolean = true)

/** The [lanes] of the agents [order] as one list. [always]: shown however far down (pinned, or a task in it: those stand elsewhere). */
internal class Merged(order: List<String>, lanes: List<Lane>, always: (agent: String, SessionDto) -> Boolean = { _, _ -> false }) {
    class Stand(val agent: String, val source: String, val session: SessionDto, val mark: Mark, val always: Boolean) { val key get() = chatKey(agent, session.id) }

    private val places = order.withIndex().associate { (i, id) -> id to i }
    private val lanes = lanes.filter { it.agent in places }.sortedWith(compareBy({ places[it.agent] }, { it.source }))
    /** Nothing after this is shown; null: all there is. It is where the first of the lists that hold ends. */
    val edge: Mark? = this.lanes.filter { it.holds }.mapNotNull(::end).minOrNull()
    /** Every chat that was read. */
    val all: List<Stand> = this.lanes.flatMap { l ->
        val shortened = l.rows.mapNotNullTo(HashSet()) { s -> s.lineageRootId?.takeIf { it != s.id } } // Hermes goes on with it under another id
        l.rows.filter { it.id !in shortened }.map { s -> Stand(l.agent, l.source, s, Mark(s.activityEpoch, places.getValue(l.agent), l.source), l.source == Lane.OWN && always(l.agent, s)) }
    }.distinctBy { it.key }.sortedBy { it.mark }
    val shown: List<Stand> = all.filter { it.always || reaches(it.mark) }

    private fun reaches(m: Mark) = edge == null || m <= edge
    fun end(l: Lane): Mark? = l.floor?.let { f -> if (f.withIt) Mark(f.at, places[l.agent] ?: Int.MAX_VALUE, l.source) else Mark(f.at, -1, "") }

    /** [l], a list read again, goes down to [to], and with all that this one has of that very moment. */
    fun covers(l: Lane, to: Mark): Boolean {
        val end = end(l) ?: return true
        if (end != to) return end > to
        val read = l.rows.mapTo(HashSet()) { chatKey(l.agent, it.id) }
        return all.none { it.agent == l.agent && it.source == l.source && it.mark == to && it.key !in read }
    }

    /** The first and the last place of [keys] in it. */
    fun span(keys: List<String>): ClosedRange<Mark>? {
        val marks = keys.toHashSet().let { k -> shown.filter { it.key in k && !it.always && reaches(it.mark) }.map { it.mark } }
        return if (marks.isEmpty()) null else marks.first()..marks.last()
    }

    /** The lists whose end is the edge, and those so close behind that it would hardly get further without them. */
    fun holding(enough: Int): List<Lane> {
        val ends = lanes.filter { it.holds && it.floor != null }.map { it to end(it)!! }.sortedBy { it.second }
        val first = ends.firstOrNull()?.second ?: return emptyList()
        val next = all.asSequence().filter { !it.always && it.mark > first }.drop(enough).firstOrNull()?.mark
        return ends.takeWhile { it.second <= first || next == null || it.second < next }.map { it.first }
    }
}

/**
 * As much of a list as was there already, down to that moment ([ids]: those of the moment itself). It was read again, or for the first
 * time, and the rest would come in between what the owner looks at, or take it away: until the list is back at its top it doesn't
 * show more than this, and doesn't hold the others.
 */
internal class Cut private constructor(private val at: Double, private val ids: Set<String>) {
    fun of(l: Lane) = if (this === ALL) Lane(l.agent, l.source, l.rows, l.floor, false) else
        Lane(l.agent, l.source, l.rows.filter { it.activityEpoch > at || it.activityEpoch == at && it.id in ids }, Floor(at), false)

    companion object {
        val ALL = Cut(Double.NEGATIVE_INFINITY, emptySet())
        val NOTHING = Cut(Double.MAX_VALUE, emptySet())
        fun at(l: Lane) = l.floor?.let { f -> Cut(f.at, l.rows.filter { it.activityEpoch == f.at }.mapTo(HashSet()) { it.id }) } ?: ALL
    }
}

/** The list as it is, and as it would be: a list that joins, or holds again, never takes away or moves apart what is on screen. */
internal class ListEdge(private val order: () -> List<String>, private val lanes: () -> List<Lane>, private val always: (String, SessionDto) -> Boolean = { _, _ -> false }) {
    var seen = Seen()

    fun now() = Merged(order(), lanes(), always)
    fun inView(agent: String) = agent in order()

    /** With [new] in the place of [agent]'s lists of the same sources ([all]: of all its lists but its own) both of these are false. */
    fun fits(agent: String, new: List<Lane>, all: Boolean = false): Boolean = With(agent, new, all).let { !it.loses() && !it.splits() }

    /** A chat on screen would be gone, though nothing says that it is: it was only not read. */
    fun loses(agent: String, new: List<Lane>, all: Boolean = false): Boolean = With(agent, new, all).loses()

    private inner class With(private val agent: String, private val new: List<Lane>, private val all: Boolean) {
        private val now = now()
        private fun replaced(l: Lane) = l.agent == agent && if (all) l.source != Lane.OWN else new.any { it.source == l.source }
        private val old = lanes().filter(::replaced)
        private val then = Merged(order(), lanes().filterNot(::replaced) + new, always)
        // At the top also what has just gone down by what came above it, and wasn't drawn again yet.
        private val on = if (inView(agent)) seen.keys.toHashSet().let { k -> (if (seen.top) now.all else now.shown).filter { it.key in k && !it.always } } else emptyList()

        fun loses(): Boolean {
            if (on.isEmpty()) return false
            val there = then.shown.mapTo(HashSet()) { it.key }
            // At the top what comes first is seen, and what was there goes down, not away.
            if (seen.top && then.shown.count { !it.always } >= seen.keys.size) return false
            return on.any { s -> s.key !in there && !(then.edge.let { it == null || it >= s.mark } && s.agent == agent && new.filter { it.source == s.source }.all { l -> then.end(l).let { it == null || it > s.mark } }) }
        }

        /** Chats that were never read before would stand between those on screen. */
        fun splits(): Boolean {
            if (on.isEmpty() || seen.top) return false
            val range = on.first().mark..on.last().mark
            val had = now.all.mapTo(HashSet()) { it.key }
            val ends = old.associate { it.source to now.end(it) }
            return then.shown.any { s -> s.agent == agent && !s.always && s.mark in range && s.key !in had && new.any { it.source == s.source } && (s.source !in ends || ends[s.source].let { it != null && it <= s.mark }) }
        }
    }
}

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
 * read; null: to their end. [holds]: nothing past that is shown, as some of its own may belong there. Not one that can't be read
 * now, nor one that came too late for what the owner is looking at.
 */
internal class Lane(val agent: String, val source: String, val rows: List<SessionDto>, val floor: Floor?, val holds: Boolean) {
    companion object { const val OWN = "" }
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
        val shortened = l.rows.mapNotNullTo(HashSet()) { it.lineageRootId } // Hermes goes on with it under another id
        l.rows.filter { it.id !in shortened }.map { s -> Stand(l.agent, l.source, s, Mark(s.activityEpoch, places.getValue(l.agent), l.source), l.source == Lane.OWN && always(l.agent, s)) }
    }.distinctBy { it.key }.sortedBy { it.mark }
    val shown: List<Stand> = all.filter { it.always || reaches(it.mark) }

    private fun reaches(m: Mark) = edge == null || m <= edge
    fun end(l: Lane): Mark? = l.floor?.let { f -> if (f.withIt) Mark(f.at, places[l.agent] ?: Int.MAX_VALUE, l.source) else Mark(f.at, -1, "") }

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

/** The list as it is, and as it would be: a list that joins, or holds again, never takes away or moves apart what is on screen. */
internal class ListEdge(private val order: () -> List<String>, private val lanes: () -> List<Lane>, private val always: (String, SessionDto) -> Boolean = { _, _ -> false }) {
    var seen = Seen()

    fun now() = Merged(order(), lanes(), always)
    fun inView(agent: String) = agent in order()

    /** With [new] in the place of [agent]'s lists of the same sources ([all]: of all its lists but its own) what is on screen stays. */
    private fun with(agent: String, new: List<Lane>, all: Boolean) =
        Merged(order(), lanes().filter { l -> l.agent != agent || if (all) l.source == Lane.OWN else new.none { it.source == l.source } } + new, always)

    /** At the top what comes first is seen, and what was there goes down, not away. Further down every chat on screen stays. */
    private fun keeps(then: Merged, on: ClosedRange<Mark>): Boolean =
        then.edge.let { it == null || it >= on.endInclusive } || seen.top && then.shown.count { !it.always } >= seen.keys.size

    /** [lane] may hold the list (again). */
    fun mayHold(lane: Lane): Boolean {
        val on = if (inView(lane.agent)) now().span(seen.keys) else null
        return on == null || keeps(with(lane.agent, listOf(Lane(lane.agent, lane.source, lane.rows, lane.floor, true)), all = false), on)
    }

    /** [lane] is new on the list, and may come into it: what is on screen isn't moved apart either. */
    fun mayJoin(lane: Lane): Boolean {
        val on = (if (inView(lane.agent)) now().span(seen.keys) else null) ?: return true
        val then = with(lane.agent, listOf(Lane(lane.agent, lane.source, lane.rows, lane.floor, true)), all = false)
        return keeps(then, on) && (seen.top || then.all.none { it.agent == lane.agent && it.source == lane.source && !it.always && it.mark in on })
    }

    /** All of [agent]'s lists from elsewhere may be [new]. [before]: it had some on the list already, so what differs is what changed. */
    fun fits(agent: String, new: List<Lane>, before: Boolean): Boolean {
        val on = (if (inView(agent)) now().span(seen.keys) else null) ?: return true
        val then = with(agent, new, all = true)
        return keeps(then, on) && (before || seen.top || then.all.none { it.agent == agent && it.source != Lane.OWN && it.mark in on })
    }
}

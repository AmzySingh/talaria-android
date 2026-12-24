package app.talaria.chat

import app.talaria.api.SessionDto

/**
 * #110: chats Hermes records as branched from one another (`parent_session_id`, Hermes v1.0.0). A compaction also leaves a
 * parent behind, but that is the same conversation, not a relative: Hermes's listing shows a compacted chat once, as its
 * live part with `_lineage_root_id`, and its parent then is the part that was summarised. Only chats the list already
 * holds are named; a parent it doesn't hold (an older page, archived) isn't guessed at.
 */
object Related {
    enum class Kind { From, Branch, Sibling }
    data class Link(val session: SessionDto, val kind: Kind)

    /** [self] as the list holds it, if it does (only a listing row says whether it was compacted); [loaded]: that agent's chats the list holds. */
    fun of(self: SessionDto, loaded: List<SessionDto>): List<Link> {
        fun compacted(s: SessionDto) = !s.lineageRootId.isNullOrBlank() && s.lineageRootId != s.id
        val others = loaded.filter { it.id != self.id }.distinctBy { it.id }
        val parent = self.parent_session_id?.takeIf { !compacted(self) }
        // Branched before its original was compacted: the parent named is that one's first part, listed as its live part.
        val from = parent?.let { p -> others.firstOrNull { (it.id == p || it.lineageRootId == p) && it.end_reason != "compression" } }
        // Branched before a compaction: Hermes names the chat's first part, which the listing shows as this, its live part.
        val mine = setOfNotNull(self.id, self.lineageRootId?.takeIf { compacted(self) })
        fun child(of: Set<String?>) = others.filter { it.parent_session_id in of && !compacted(it) }
        return listOfNotNull(from?.let { Link(it, Kind.From) }) +
            child(mine).map { Link(it, Kind.Branch) } +
            (if (from == null) emptyList() else child(setOfNotNull(parent, from.id, from.lineageRootId)).map { Link(it, Kind.Sibling) })
    }
}

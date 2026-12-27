package app.talaria.chat

import app.talaria.api.SessionDto
import org.junit.Assert.assertEquals
import org.junit.Test

/** #110: what Hermes records as branched from what, told apart from its compactions (each sign of one on its own). */
class RelatedTest {
    private fun links(self: SessionDto, vararg loaded: SessionDto) = Related.of(self, loaded.toList() + self).map { it.session.id to it.kind }

    /** Only the listing's `_lineage_root_id` says so: the part before is the same chat. */
    @Test fun aCompactedChatsEarlierPartIsntWhereItCameFrom() {
        val before = SessionDto("p1")
        assertEquals(emptyList<Any>(), links(SessionDto("p2", parent_session_id = "p1", lineageRootId = "p1"), before))
    }

    /** Only the parent's end_reason says so (a listing without the lineage field). */
    @Test fun aPartEndedByCompressionIsntWhereItCameFrom() {
        val before = SessionDto("p1", end_reason = "compression")
        assertEquals(emptyList<Any>(), links(SessionDto("p2", parent_session_id = "p1"), before))
    }

    /** A blank lineage field is no compaction. */
    @Test fun aBlankLineageIsNoCompaction() {
        val from = SessionDto("a", end_reason = "branched")
        assertEquals(listOf("a" to Related.Kind.From), links(SessionDto("b", parent_session_id = "a", lineageRootId = ""), from))
    }

    @Test fun otherBranchesOfTheSameChatAreSiblings() {
        val from = SessionDto("a", end_reason = "branched")
        val other = SessionDto("c", parent_session_id = "a")
        assertEquals(listOf("a" to Related.Kind.From, "c" to Related.Kind.Sibling), links(SessionDto("b", parent_session_id = "a"), from, other))
    }

    /** Branched before a compaction: Hermes names the chat's first part as the original, which the listing shows as its tip. */
    @Test fun aBranchFromBeforeACompactionIsStillThisChats() {
        val branch = SessionDto("b1", parent_session_id = "root")
        assertEquals(listOf("b1" to Related.Kind.Branch), links(SessionDto("tip", parent_session_id = "root", lineageRootId = "root"), branch))
    }

    /** Only a listing carries the lineage: a rename's answer doesn't forget it. */
    @Test fun aRenameKeepsTheLineage() {
        val listed = SessionDto("tip", title = "Old", rawPreview = "hi", lineageRootId = "root")
        val renamed = SessionDto("tip", title = "New").keepingPreview(listed)
        assertEquals("root", renamed.lineageRootId); assertEquals("hi", renamed.rawPreview); assertEquals("New", renamed.title)
    }

    /** Some versions of Hermes say when a chat was last used only in the listing: renamed or pinned, it stays in its place. */
    @Test fun aRenameKeepsWhenItWasLastUsed() {
        val listed = SessionDto("a", started_at = 1.0, last_active = 9.0)
        assertEquals(9.0, SessionDto("a", title = "New", started_at = 1.0).keepingPreview(listed).activityEpoch, 0.0)
        assertEquals("said, it is the newer one", 10.0, SessionDto("a", last_active = 10.0).keepingPreview(listed).activityEpoch, 0.0)
    }

    /** Review 3: branched before its original was compacted: Hermes names the original's first part, listed as its live part. */
    @Test fun aBranchFromBeforeACompactionFindsItsOriginal() {
        val tip = SessionDto("tip", parent_session_id = "root", lineageRootId = "root")
        val before = SessionDto("c", parent_session_id = "root")
        val after = SessionDto("d", parent_session_id = "tip")
        assertEquals(listOf("tip" to Related.Kind.From, "c" to Related.Kind.Sibling, "d" to Related.Kind.Sibling),
            links(SessionDto("b", parent_session_id = "root"), tip, before, after))
    }
}

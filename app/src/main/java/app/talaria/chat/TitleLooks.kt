package app.talaria.chat

/**
 * #56: the one place that decides whether a look at the chat (Hermes's record of it) may set the title shown. Only the
 * newest look started counts (an older one answering late is ignored, even when the newer one is lost), and none that began before an edit here (rename, title from
 * the first message, undo, pin): it may have been read before Hermes had the edit; the next look will say.
 */
class TitleLooks {
    data class Look(val n: Int, val edits: Int)
    private var edits = 0
    private var started = 0

    @Synchronized fun begin(): Look = Look(++started, edits)
    @Synchronized fun edited() { edits++ }
    /** Whether [look]'s answer may set the title: only the newest look started (a newer one may be on its way, or lost). */
    @Synchronized fun mayTake(look: Look): Boolean = look.n == started && look.edits == edits
}

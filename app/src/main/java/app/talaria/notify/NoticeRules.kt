package app.talaria.notify

/**
 * #132: which notices the owner wants (§8.1). Kept apart from the other settings, under its own key: whatever can't be read
 * here is the defaults, and the defaults are exactly what the app did before (every kind on, helpers off, never quiet).
 */
@kotlinx.serialization.Serializable
data class NotifyPrefs(
    /** Approvals and questions. */
    val asks: Boolean = true,
    /** A task that finished or was stopped. A failed task, or an agent restarted mid-task, is said anyway. */
    val replies: Boolean = true,
    /** A helper (sub-agent) that finished while its task goes on: off until the owner turns it on (it wasn't said before). */
    val helpers: Boolean = false,
    /** Stay quiet for a while after leaving the app: replies and helpers arrive without sound or buzz for [QUIET_MS]. */
    val quietAfterApp: Boolean = false,
    /** Agents (by id) whose notices are all off. The working notice is the service's own and stays. */
    val mutedAgents: Set<String> = emptySet(),
)

/** What a notice is about, as the app already knows it: nothing here needs a new event or a new call. */
enum class NoticeKind {
    /** "Needs your approval", "Has a question": urgent. */
    Ask,
    /** "Couldn't finish", "Agent restarted": urgent, and said even with replies off. */
    Trouble,
    /** "Done", "Stopped", "Finished". */
    Reply,
    /** "A helper finished". */
    Helper,
}

enum class Delivery { Post, Quiet, Skip }

/** How long after leaving the app replies and helpers stay quiet, when the owner asked for it (as the official connector's 300 s). */
const val QUIET_MS = 5 * 60_000L

/**
 * Whether a notice of [kind] from [agentId] is posted, posted quietly (no sound, no buzz, no pop-up), or not at all.
 * [sinceLeftMs]: how long ago the app left the screen this time, or null if it hasn't been on screen since it started.
 * Urgent ones (asks, trouble) are never quiet.
 */
fun delivery(kind: NoticeKind, agentId: String, prefs: NotifyPrefs, sinceLeftMs: Long?): Delivery {
    if (agentId in prefs.mutedAgents) return Delivery.Skip
    val wanted = when (kind) {
        NoticeKind.Ask -> prefs.asks
        NoticeKind.Trouble -> true
        NoticeKind.Reply -> prefs.replies
        NoticeKind.Helper -> prefs.helpers
    }
    if (!wanted) return Delivery.Skip
    val urgent = kind == NoticeKind.Ask || kind == NoticeKind.Trouble
    val quiet = !urgent && prefs.quietAfterApp && sinceLeftMs != null && sinceLeftMs in 0 until QUIET_MS
    return if (quiet) Delivery.Quiet else Delivery.Post
}

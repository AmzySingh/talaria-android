package app.talaria.data

import kotlinx.serialization.Serializable

/**
 * #193: how a task ended while nobody was looking, kept until its chat is read (with the unread mark, in the same write).
 * [line]: the reply's first line, or why it couldn't finish; null when nobody saw how it ended.
 */
data class Ending(val how: How, val atMs: Long, val line: String? = null) {
    enum class How { Finished, Failed, Stopped }

    /** As it is stored: the line encrypted. One that can't be read leaves the rest standing. */
    @Serializable
    internal data class Kept(val how: How, val atMs: Long, val line: String? = null)

    companion object {
        /** After this it is old news: the chat goes back to its own place in the list, its mark and words kept. */
        const val NEWS_MS = 24 * 3_600_000L
    }
}

/** What the list marks as new: the unread chats, and how the task of each ended if the app followed it. */
data class News(val unread: Set<String> = emptySet(), val endings: Map<String, Ending> = emptyMap())

/**
 * OUT-2: the last look at an agent's scheduled jobs for the chat list. [at] by the time since the phone started ([boot]: which
 * start), [wall] by its clock. [failed]: the failed last runs it found, [seen]: those the owner has seen on Scheduled. Ids only.
 */
@Serializable
data class JobLook(val at: Long, val boot: String, val wall: Long, val address: String, val failed: Set<String> = emptySet(), val seen: Set<String> = emptySet())

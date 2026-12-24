package app.talaria.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto

/**
 * #56: a chat read in Hermes's display view (`include_compacted`), with what a compaction summarised. Kept apart from the
 * chat's own history: rows stay in the order Hermes gives them (its display order isn't the rows' ids), each older page put
 * before the last, nothing merged into the chat or saved.
 */
class WholeChatPages(private val client: HermesClient, private val sessionId: String) {
    var rows by mutableStateOf<List<MessageDto>>(emptyList()); private set
    var hasMore by mutableStateOf(true); private set
    var loading by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set

    /** The next older page (the first: the newest). */
    suspend fun loadMore() {
        if (loading || !hasMore) return
        loading = true; failed = false
        try {
            val page = client.messages(sessionId, PAGE, offsetFromNewest = fetched, includeCompacted = true).data
            val seen = rows.mapTo(HashSet()) { it.key }
            // Only what comes before the rows already shown: rows added since opening come after them in the page, and put in
            // front they'd be out of order. The page is a snapshot of when it was opened.
            rows = page.takeWhile { it.key !in seen } + rows
            // What was fetched counts, not only what was new: rows added on the agent meanwhile push the older ones back, and
            // the same page must not be asked for again and again (as ChatModel.loadOlderNow).
            fetched = maxOf(rows.size, fetched + page.size)
            hasMore = page.size >= PAGE
        } catch (_: ApiException) { failed = true } finally { loading = false }
    }
    /** How far back from the newest has been fetched. */
    private var fetched = 0

    companion object { const val PAGE = 30 }
}

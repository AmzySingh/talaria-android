package app.talaria.chat

import app.talaria.history.Transcript
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One chat's history as loaded from the agent (§5.3): the newest rows, paged back from there. Owned by [ChatModel], which
 * fetches the newest page, saves it and settles what depends on it.
 */
class ChatHistory {
    /** Every history fetch goes through this lock so offsets are read and advanced one request at a time. */
    val pageLock = Mutex()

    var history by mutableStateOf<List<MessageDto>>(emptyList())
        internal set
    internal var rowsLoaded = 0
    /**
     * #56: the start of the live rows is reached and Hermes's display view holds more (what a compaction summarised): the whole
     * chat can be read in that view on a page of its own ([WholeChatPages]). This chat's history always stays the live view's.
     */
    var compactedOffered by mutableStateOf(false); private set
    var hasOlder by mutableStateOf(false)
        internal set

    /** The agent's rows came: what the phone saved is older, and is no longer taken. */
    private var fetched = false

    /** What the phone saved of this chat, unless the agent's rows came first (it is read off the main thread). True if taken. */
    fun fromCache(cached: List<MessageDto>): Boolean {
        if (fetched) return false
        history = Transcript.merge(emptyList(), cached)
        rowsLoaded = history.size
        hasOlder = history.size >= 30
        return true
    }

    /** The newest [page] of [limit] rows: merged in, or in place of what was loaded if there is a gap. Call with [pageLock] held. */
    fun applyLatest(page: List<MessageDto>, limit: Int) {
        fetched = true
        val wasEmpty = history.isEmpty()
        history = if (wasEmpty || Transcript.overlaps(history, page)) Transcript.merge(history, page)
        else { hasOlder = true; lookedAtCompacted = false; Transcript.merge(emptyList(), page) } // a gap: keep only the newest, page back on scroll (and ask again about summarised ones)
        // Shortened rows older than this page would never be fetched again (paging starts past them):
        // keep the newest run of whole rows and let scrolling load the rest from the agent.
        val lastCut = history.indexOfLast { it.talaria_cut != null }
        if (lastCut >= 0) { history = history.drop(lastCut + 1); hasOlder = true }
        if (wasEmpty && page.size >= limit) hasOlder = true // a full window: older rows may exist
        rowsLoaded = history.size
    }

    /** Returns false if the request failed. [where]: the agent's client and the chat's id, null when either isn't known. [added]: right as the rows join those there were. */
    suspend fun loadOlderNow(limit: Int, where: () -> Pair<HermesClient, String>?, added: (before: List<MessageDto>) -> Unit = {}): Boolean = pageLock.withLock {
        val (client, sid) = where() ?: return@withLock false
        val offset = rowsLoaded
        val page = try { client.messages(sid, limit, offsetFromNewest = rowsLoaded).data } catch (_: ApiException) { return@withLock false }
        withContext(Dispatchers.Default) { Transcript.readAhead(page) }
        fetched = true
        val before = history
        history = Transcript.merge(page, before)
        added(before)
        // Contiguous from the newest end. Rows added on the agent since push the older ones back: what was fetched counts too,
        // or the same page would be asked for again and again.
        rowsLoaded = maxOf(history.size, offset + page.size)
        hasOlder = page.size >= limit
        // At the start of the live rows: does the display view go further back (a compaction summarised earlier messages)?
        offerCompacted(client, sid)
        true
    }

    /** At the start of the live rows: does the display view hold more (a compaction summarised earlier messages)? */
    suspend fun offerCompacted(client: HermesClient, sid: String) {
        // Asked once while the chat is open, yes or no (a chat that grows isn't asked again each time); again after a gap in its
        // history, as a compaction elsewhere makes. A compaction while it's open otherwise shows the next time it's opened.
        if (hasOlder || compactedOffered || lookedAtCompacted) return
        lookedAtCompacted = true
        compactedOffered = try { client.messages(sid, 1, offsetFromNewest = rowsLoaded, includeCompacted = true).data.isNotEmpty() } catch (_: ApiException) { lookedAtCompacted = false; false }
    }
    private var lookedAtCompacted = false
}

package app.talaria.chat

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.MessageDto
import app.talaria.data.AppStore
import app.talaria.history.Missed
import app.talaria.history.MissedApprovals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

/** CMP-1: the approvals of the chat's last task that ran out while the owner was away, until they are dismissed. */
class MissedHere(
    private val store: AppStore,
    private val chat: WhichChat,
    private val appScope: CoroutineScope,
    /** The rows shown. */
    rows: () -> List<MessageDto>,
) {
    /** Dismissed in this chat, as read from the phone. Null: not read yet, so nothing is shown that may have been dismissed. */
    private var seen by mutableStateOf<Pair<String, Set<String>>?>(null)
    private val ofLast by derivedStateOf { MissedApprovals.ofLast(rows()) }

    /** The first request missed in the chat's last task that wasn't dismissed, and how many there are. */
    val first: Pair<Missed, Int>? get() {
        val key = chat.key ?: return null
        val dismissed = seen?.takeIf { it.first == key }?.second ?: return null
        return ofLast.filter { it.id !in dismissed }.let { l -> l.firstOrNull()?.to(l.size) }
    }
    /** There is one, or it may not be known yet whether it was dismissed. */
    val maybe: Boolean get() = ofLast.isNotEmpty() && (seen?.first != chat.key || first != null)

    /** Asked for when there is something to show. */
    suspend fun read() {
        val key = chat.key ?: return
        if (ofLast.isNotEmpty() && seen?.first != key) seen = key to (try { store.missedSeen(key) } catch (_: IOException) { return })
    }
    fun dismiss(m: Missed) {
        val key = chat.key ?: return
        seen = key to (seen?.takeIf { it.first == key }?.second.orEmpty() + m.id)
        appScope.launch { try { store.setMissedSeen(key, m.id) } catch (_: IOException) { } } // a full phone: gone until the chat is opened again
    }
}

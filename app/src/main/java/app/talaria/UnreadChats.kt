package app.talaria

import android.content.Context
import app.talaria.api.SessionDto
import app.talaria.data.AppStore
import app.talaria.data.chatKey
import app.talaria.notify.Notifier
import app.talaria.run.RunRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Which chats have something the owner hasn't read: told from how long each was when it was last looked at. A full phone only misses the mark. */
class UnreadChats(
    private val context: Context,
    private val store: AppStore,
    private val scope: CoroutineScope,
    private val runs: RunRegistry,
    /** The app is in front and unlocked, and nothing else is about to be shown in the chat's place. */
    private val inView: () -> Boolean,
) {
    /**
     * The chats being looked at, by the screen that draws them: from the moment that has found out what is new in it. Drawn alone isn't enough:
     * back in the app a notice may be taking the owner to another chat, and one just left is still drawn until the next frame, while its own reading goes on.
     */
    val looking = ConcurrentHashMap<Any, String>()

    /** The list has been read: chats with more messages than when the app last saw them, and none of its own doing, are unread (#39). */
    fun counted(agentId: String, sessions: List<SessionDto>): Job {
        val counts = sessions.mapNotNull { s -> s.message_count?.let { chatKey(agentId, s.id) to it } }.toMap()
        // Asked when it is written (on this thread): a chat opened meanwhile is the owner's to see, not news.
        val quiet = { k: String ->
            runs.isShown(k) || runs.trackers.value.any { t ->
                t.state.value.let { s -> !s.sendFailed && s.agentId == agentId && s.sessionId != null && chatKey(agentId, s.sessionId) == k }
            }
        }
        return scope.launch { try { store.noteCounts(counts, quiet) } catch (_: IOException) { } }
    }

    /** The chat was on screen with this many messages. Its reply merged while the app is away or locked is counted, but not read yet: [lookedAt]. */
    fun seen(agentId: String, sessionId: String, count: Int?) {
        count ?: return
        val key = chatKey(agentId, sessionId)
        scope.launch { try { store.noteCounts(mapOf(key to count), { true }, seen = inView() && looking.containsValue(key)) } catch (_: IOException) { } }
    }

    /** The chat is on screen, with the app in front and unlocked: what the phone said of it has been seen. */
    fun lookedAt(agentId: String, sessionId: String) {
        Notifier.cancel(context, agentId, sessionId)
        val key = chatKey(agentId, sessionId)
        scope.launch { try { if (key in store.unread.first()) store.setUnread(key, false) } catch (_: IOException) { } }
    }
}

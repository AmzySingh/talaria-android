package app.talaria.chat

import androidx.compose.runtime.mutableStateMapOf
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.Refusals
import app.talaria.api.SessionDto
import app.talaria.data.AppStore
import app.talaria.data.chatKey
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * /branch (#110): Hermes v1.0.0 copies a chat under the id the phone sends (409 `session_exists` if that one is there) and
 * marks the original ended. The id is saved before it is sent, and kept until the copy is known to be there or known not
 * to be: after a lost answer, leaving the chat or a restart, /branch again finds that very copy instead of making a second.
 */
class Forks(private val store: AppStore) {
    sealed interface Outcome {
        /** [earlier]: a copy an earlier /branch of this chat made (its answer was lost), not this one's. */
        data class Made(val fork: SessionDto, val earlier: Boolean = false) : Outcome
        /** Hermes says the copy is there, but it couldn't be read. */
        data object Unread : Outcome
        /** Whether it was made can't be told. [again]: /branch again won't make a second copy (this agent keeps the id). [looked]: only the look for an earlier one went wrong; nothing was sent this time. */
        data class Unknown(val again: Boolean, val looked: Boolean = false) : Outcome
        data class Refused(val e: ApiException) : Outcome
        /** One for this chat is on its way. */
        data object Busy : Outcome
        /** The id couldn't be saved, so nothing was sent. */
        data object Unsaved : Outcome
    }

    private val going: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** #159: the chats not started in Talaria being continued right now, whatever screen asked, and the copies made of them that their agent hasn't listed yet: both by the original's key. Main thread. */
    internal val continuing = mutableStateMapOf<String, Boolean>()
    internal val made = mutableStateMapOf<String, Copy>()
    /** [from]: the agent at that address, with that key. [at]: made then (this phone's clock). A copy the agent has listed since is a chat like any other, and leaves [made]. */
    internal class Copy(val session: SessionDto, val from: HermesClient, val at: Long = System.currentTimeMillis())
    /** That chat was archived or deleted: the chat list doesn't bring it back. */
    fun leftTheList(agentId: String, id: String) { made.filter { (k, c) -> k.startsWith("$agentId/") && c.session.id == id }.keys.forEach { made.remove(it) } }

    /** [keep]: the original isn't in Talaria, so its copy is remembered with it ([AppStore.copies]), in the write that lets go of the id. */
    suspend fun branch(client: HermesClient, agentId: String, sessionId: String, keep: Boolean = false): Outcome {
        val key = chatKey(agentId, sessionId)
        if (!going.add(key)) return Outcome.Busy
        try {
            var fresh = false
            val id = try { store.forkId(key) { fresh = true; newId() } } catch (_: IOException) { return Outcome.Unsaved }
            suspend fun forget(copy: SessionDto? = null) = try { store.clearFork(key, id, copy?.id?.takeIf { keep }) } catch (_: IOException) { }
            suspend fun keeps(yes: Boolean) = try { store.setKeepsForkIds(agentId, yes) } catch (_: IOException) { }
            // #159: an earlier try may have made it. Looked for first: nothing is posted unless the agent says there is none.
            if (!fresh) try {
                val there = client.getSession(id)
                forget(there); keeps(true); return Outcome.Made(there, earlier = true)
            } catch (e: ApiException) {
                if (Refusals.neverLeft(e) || e.keyUnreadable || e.kind == ApiException.Kind.Unauthorized) return Outcome.Refused(e)
                if (!(e.kind == ApiException.Kind.NotFound && e.fromAgent)) return Outcome.Unknown(again = try { store.keepsForkIds(agentId) } catch (_: IOException) { false }, looked = true)
            }
            val fork = try { client.forkSession(sessionId, id) } catch (e: ApiException) {
                // Not sent: an earlier try may still have made the copy, so its id stays. A new id has never been sent: nothing to look for later.
                if (Refusals.neverLeft(e)) { if (fresh) forget(); return Outcome.Refused(e) }
                val exists = e.kind == ApiException.Kind.Conflict && e.code == "session_exists"
                var told = true // Hermes answered the look: the copy, or a 404 for it
                val found = try { client.getSession(id) } catch (g: ApiException) { if (!(g.kind == ApiException.Kind.NotFound && g.fromAgent)) told = false; null }
                if (found != null) { forget(found); keeps(true); return Outcome.Made(found, earlier = exists || !fresh) }
                return when {
                    exists && !told -> Outcome.Unread
                    // A clear no (also "it's there" and then "there's none"): the id goes only once Hermes has said no copy is there.
                    exists || (e.fromAgent && e.status in 400..499) -> { if (told) forget(); Outcome.Refused(e) }
                    else -> Outcome.Unknown(again = try { store.keepsForkIds(agentId) } catch (_: IOException) { false })
                }
            }
            forget(fork); keeps(fork.id == id)
            return Outcome.Made(fork)
        } finally { going.remove(key) }
    }

    /** Hermes listed these chats of [agentId]: a copy among them is known to be there, and a later /branch makes a new one. */
    suspend fun listed(agentId: String, ids: List<String>) = try { store.forgetListedForks(agentId, ids) } catch (_: IOException) { }

    private fun newId() = "api_${System.currentTimeMillis() / 1000}_${java.util.UUID.randomUUID().toString().replace("-", "").take(8)}"
}

package app.talaria.ui

import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.run.RunTracker
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** Rename · Pin · Archive · Delete, shared by the list's swipe and long-press and the chat ⋮ menu (§5.5, §7.10). */
class ChatActions(private val graph: AppGraph, private val toaster: Toaster) {

    // Both tell every screen that shows the chat, the list too. Called in the app's scope: they outlive the screen they were tapped on.
    suspend fun rename(agent: AgentConfig, s: SessionDto, title: String): SessionDto? = change(agent, s) { it.patchSession(s.id, title = title) }

    /** One at a time for each chat, in the order they were tapped: the agent ends up with the last one, and so do the screens. */
    private suspend fun change(agent: AgentConfig, s: SessionDto, ask: suspend (app.talaria.api.HermesClient) -> SessionDto): SessionDto? =
        graph.picksOf(agent.id, s.id).lock.withLock { call(agent) { graph.client(agent.id)?.let { ask(it) } }?.also { graph.sessionEdits.tryEmit(agent.id to it) } }

    /** `/title Some name`: outlives the screen. Refused, what was [typed] is back in that chat's box, below anything typed since. */
    fun titleTyped(agent: AgentConfig, s: SessionDto, title: String, typed: String) = graph.scope.launchSafe {
        if (rename(agent, s, title) == null) graph.drafts.update(app.talaria.data.chatKey(agent.id, s.id)) { it.copy(text = app.talaria.data.Drafts.joined(it.text, typed)) }
    }

    /** #7: the chat's first message as its title. Nothing goes to the agent; Undo puts the old title back. */
    suspend fun titleFromFirst(agent: AgentConfig, s: SessionDto, title: String) {
        val old = s.title
        rename(agent, s, title)?.let {
            toaster.show("Title changed", "Undo") { graph.scope.launchSafe { rename(agent, s, old.orEmpty()) } }
        }
    }

    suspend fun setPinned(agent: AgentConfig, s: SessionDto, pinned: Boolean): SessionDto? =
        change(agent, s) { it.patchSession(s.id, pinned = pinned) }?.also { toaster.show(if (pinned) "Pinned" else "Unpinned") }

    /**
     * #193: "Mark as read" on the list: what opening the chat does to its mark, to how it ended and to what was said of that end, and nothing else: what
     * waits for the owner in it still waits, with its notice. The agent is asked how many messages it has now, as opening does: what comes after is news.
     */
    fun markRead(agentId: String, sessionId: String) {
        val key = app.talaria.data.chatKey(agentId, sessionId)
        val asks = graph.runs.forChat(agentId, sessionId).any { t -> t.state.value.let { it.outcome == null && (it.prompts.isNotEmpty() || app.talaria.run.waitsForOwner(it) || it.runId != null && it.lastSeq < 0 && it.generation == null) } } // the last: not read again since the app started
        app.talaria.notify.Notifier.cancelFinished(graph.context, agentId, sessionId, asks)
        graph.scope.launchSafe {
            // Its message count from before goes too, for the new one below (or the next list's, offline). Else the end just read would be news once more.
            graph.store.forgetCounts { it == key }
            // It ended a moment ago, and storage gets that only now: that end is read too, not a later one.
            val told = graph.runs.justEnded.value[key]
            if (told != null) graph.runs.justEnded.first { it[key] !== told }
            if (told != null && graph.runs.justEnded.value[key] == null && graph.store.news.first().endings[key]?.atMs == told.atMs) graph.store.forgetCounts { it == key }
            val count = try { graph.client(agentId)?.getSession(sessionId)?.message_count } catch (_: ApiException) { null }
            if (count != null) graph.store.noteCounts(mapOf(key to count), { true })
        }
    }

    /** Archive. Returns true when the chat has left the agent's list; the toast offers Undo (`archived: false`), unless it was already gone. */
    suspend fun close(agent: AgentConfig, s: SessionDto, onUndone: (SessionDto) -> Unit): Boolean {
        val ok = try { graph.client(agent.id)?.patchSession(s.id, archived = true) != null } catch (e: ApiException) {
            showError(graph.context, toaster, agent, e)
            val gone = e.kind == ApiException.Kind.NotFound && e.fromAgent // deleted elsewhere: its row doesn't come back, nor can it be read
            if (gone) graph.forks.leftTheList(agent.id, s.id)
            if (e.noSuchChat) graph.sent.forgetChats(agent.id, s.withItsFirstPart())
            if (gone) graph.scope.launchSafe { graph.store.forgetCounts { it == app.talaria.data.chatKey(agent.id, s.id) } }
            return gone
        }
        if (ok) {
            // Off the list, it can't be opened to be read: its mark goes too, and comes back with Undo.
            val key = app.talaria.data.chatKey(agent.id, s.id)
            graph.forks.leftTheList(agent.id, s.id)
            graph.runs.archived(key)
            val ending = graph.news.value.endings[key]
            val unread = runCatching { (key in graph.store.unread.first()).also { if (it) graph.store.setUnread(key, false) } }.getOrDefault(false)
            kotlinx.coroutines.withContext(graph.cacheIo) { graph.cache.dropMessages(agent.id, s.id) }
            lateinit var undo: () -> Unit
            undo = {
                graph.scope.launchSafe {
                    val back = try { graph.client(agent.id)?.patchSession(s.id, archived = false) } catch (e: ApiException) { stillArchived(agent, e, undo); null }
                    back?.let {
                        if (graph.runs.unarchived(key) || unread) graph.scope.launchSafe { if (ending != null) graph.store.setEnded(key, ending); graph.store.setUnread(key, true, marked = unread) }
                        onUndone(it)
                    }
                }
            }
            toaster.archived(undo = undo)
        }
        return ok
    }

    /** Its [undo] failed: it is offered again, with why, unless the agent says that the chat is gone. */
    private fun stillArchived(agent: AgentConfig, e: ApiException, undo: () -> Unit) {
        val gone = e.kind == ApiException.Kind.NotFound && e.fromAgent
        val away = e.kind == ApiException.Kind.Network && !e.keyUnreadable
        if (!gone) toaster.archived(if (away) "Still archived. Can't reach ${agent.name}." else Toaster.ARCHIVED, undo)
        if (!away) showError(graph.context, toaster, agent, e)
    }

    /**
     * Stops the task that was running when the owner was asked, and archives only once the agent confirms it
     * ended (§7.10). A queued message is never sent: it becomes the chat's draft. A newer task is left alone.
     * Returns true when archived; otherwise nothing was archived and the reason has been shown.
     */
    suspend fun stopAndArchive(agent: AgentConfig, s: SessionDto, task: RunTracker, onUndone: (SessionDto) -> Unit): Boolean {
        val key = app.talaria.data.chatKey(agent.id, s.id)
        val newer = { graph.runs.running(agent.id, s.id).let { it != null && it.localId != task.localId } }
        val kept = " The chat wasn't archived."
        if (newer()) { toaster.explain("A newer task has started in this chat, so nothing was stopped.$kept"); return false }
        // In one write, or not at all: then nothing is stopped either.
        val had = task.state.value.queued != null
        val queued = task.withdrawQueue { words -> graph.drafts.move(key, put = { graph.runs.record(task, null) }) { it.copy(text = app.talaria.data.Drafts.joined(it.text, words)) } == app.talaria.data.Drafts.Moved.Yes }
        if (had && queued == null && task.state.value.queued != null) { toaster.explain("The phone couldn't save your queued message, so nothing was stopped.$kept"); return false }
        val moved = if (queued != null) " Your queued message is in the message box." else ""
        // Already over: there is nothing to stop.
        if (graph.runs.running(agent.id, s.id)?.localId == task.localId && task.state.value.outcome == null) {
            toaster.show("Stopping the task…")
            val ended = task.stopAndConfirm()
            if (ended != RunTracker.Ended.Yes) {
                toaster.explain(when (ended) {
                    RunTracker.Ended.Unreachable -> "Can't reach ${agent.name}, so the task may still be running.$kept$moved"
                    RunTracker.Ended.NotYet -> "${agent.name} hasn't confirmed that the task stopped.$kept$moved"
                    else -> "${agent.name} can't say whether the task ended.$kept$moved"
                })
                return false
            }
        }
        // Anything still to come here (also a queued message that had already left) is not ours to stop.
        if (graph.runs.running(agent.id, s.id) != null) { toaster.explain("A newer task has started in this chat.$kept$moved"); return false }
        return close(agent, s, onUndone)
    }

    /** Permanent. Only when the agent says so is the chat gone here too. 409 `session_active_turn` means a task is still running. */
    suspend fun delete(agent: AgentConfig, s: SessionDto): Boolean {
        val client = graph.client(agent.id) ?: return false
        if (graph.runs.running(agent.id, s.id) != null) { toaster.show(STOP_FIRST); return false }
        return try {
            var picturesToo = true // not on the word of something in between: they are nowhere else
            val gone = try { client.deleteSession(s.id) } catch (e: ApiException) { if (e.kind == ApiException.Kind.NotFound) true.also { picturesToo = e.noSuchChat } else throw e }
            if (!gone) { toaster.show("${agent.name} says nothing was deleted."); return false }
            val theirs = graph.attachedTo(agent.id, s.id)
            // Nothing from here on waits: the screen going (Back) can't stop the phone forgetting the chat halfway.
            graph.cache.markDeleted(agent.id, s.id)
            graph.scope.launch(graph.cacheIo) { graph.cache.forgetChat(agent.id, s.id) }
            graph.scope.launchSafe { graph.store.forgetCounts { it == app.talaria.data.chatKey(agent.id, s.id) } }
            graph.drafts.forgetChat(app.talaria.data.chatKey(agent.id, s.id))
            graph.keptReplies.drop(app.talaria.data.chatKey(agent.id, s.id))
            graph.deferredRows.drop(app.talaria.data.chatKey(agent.id, s.id))
            graph.added.drop(app.talaria.data.chatKey(agent.id, s.id))
            val key = app.talaria.data.chatKey(agent.id, s.id)
            graph.helpers.forget(key); graph.openHelpers.drop(key)
            // Also one that is over, its last history still being read: its end would mark the chat unread again.
            graph.runs.forChat(agent.id, s.id).filter { t -> t.state.value.let { it.sendFailed || (it.outcome != null && it.queued == null) } }.forEach { t ->
                val saved = graph.runs.records(t); graph.runs.discard(t)
                graph.scope.launchSafe { saved.forEach { graph.store.removeRun(it) } } // also if its own removal was under way, and is now cut off
            }
            graph.importer.free(theirs)
            if (picturesToo) graph.sent.forgetChats(agent.id, s.withItsFirstPart())
            app.talaria.notify.Notifier.cancel(graph.context, agent.id, s.id) // what it showed of the chat goes with it
            // Each on its own: one that can't be written doesn't keep back the others.
            graph.scope.launchSafe { graph.store.dropChat(key); graph.dropProjectBoxes() }
            graph.scope.launchSafe { graph.store.setUndelivered(key, null) }
            graph.scope.launchSafe { graph.store.dropHeld(key) }
            graph.scope.launchSafe { graph.store.setUnread(key, false) }
            toaster.show("Chat deleted")
            true
        } catch (e: ApiException) {
            if (e.kind == ApiException.Kind.Conflict) toaster.show(STOP_FIRST) else showError(graph.context, toaster, agent, e)
            false
        }
    }

    private suspend fun <T> call(agent: AgentConfig, block: suspend () -> T?): T? = try {
        block()
    } catch (e: ApiException) {
        showError(graph.context, toaster, agent, e)
        null
    }

    /**
     * Hermes can go on under another id once it has shortened a chat, and names its first part: the same chat. Never the parent it names: that is the
     * first part's, so for a copy the chat it was copied from. Parts in between it doesn't name: pictures only they have go with the limit.
     */
    private fun SessionDto.withItsFirstPart() = listOfNotNull(id, lineageRootId)

    companion object {
        const val STOP_FIRST = "Stop the task first"

        /** [errorText] as a toast, with the way to turn Tailscale on if that is what's missing. */
        fun showError(ctx: android.content.Context, toaster: app.talaria.chat.Messages, agent: AgentConfig, e: ApiException) {
            val text = errorText(agent, e, app.talaria.Tailscale.off(ctx))
            if (text == app.talaria.Tailscale.words(agent.name) && !toaster.actionShown) toaster.show(text, app.talaria.Tailscale.OPEN) { app.talaria.Tailscale.openOr(ctx, toaster) }
            else toaster.show(text)
        }

        fun errorText(agent: AgentConfig, e: ApiException, tailscaleOff: Boolean = false): String = when (e.kind) {
            ApiException.Kind.Network -> when {
                e.keyUnreadable -> "Couldn't read the key on this phone. Try again."
                tailscaleOff && "Is Tailscale on?" in errorText(agent, e) -> app.talaria.Tailscale.words(agent.name)
                e.causedBy<java.net.UnknownHostException>() -> "Can't find ${agent.name}'s address. Is Tailscale on?"
                e.causedBy<javax.net.ssl.SSLException>() -> "The secure connection to ${agent.name} failed."
                e.causedBy<java.net.ConnectException>() && generateSequence(e as Throwable) { it.cause }.any { "refused" in it.message.orEmpty() } -> "${agent.name}'s machine is on, but Hermes isn't answering."
                else -> "Can't reach ${agent.name}. Is Tailscale on?"
            }
            ApiException.Kind.Unauthorized -> "${agent.name} rejected the key."
            ApiException.Kind.Unavailable -> "${agent.name} is restarting. Try again soon."
            ApiException.Kind.RateLimited -> "${agent.name} is busy. Try again soon."
            ApiException.Kind.Conflict -> if (e.code == "permission_denied") "This chat belongs to another app: read-only." else "${agent.name} couldn't do that right now."
            ApiException.Kind.NotFound -> "That chat is no longer on ${agent.name}."
            ApiException.Kind.BadRequest -> if (e.code != "invalid_title") "${agent.name} couldn't do that right now."
                else if ("already in use" in e.said.orEmpty()) "Another chat already has that title." else "${agent.name} didn't accept that title."
            else -> "${agent.name} couldn't do that right now."
        }
    }
}

private inline fun <reified T : Throwable> Throwable.causedBy(): Boolean = generateSequence(this) { it.cause }.take(8).any { it is T }

fun kotlinx.coroutines.CoroutineScope.launchSafe(block: suspend () -> Unit) =
    launch { runCatching { block() } }

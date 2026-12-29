package app.talaria.ui.chat

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.talaria.AppGraph
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.FirstTitle
import app.talaria.chat.Related
import app.talaria.chat.WholeChat
import app.talaria.data.AgentConfig
import app.talaria.data.chatKey
import app.talaria.history.Turn
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.Archiver
import app.talaria.ui.ChatActions
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.SheetItem
import app.talaria.ui.common.TextInputDialog
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatRow
import app.talaria.ui.project.projectsLostWith
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** What is done to the chat as a whole: its menu, and what that opens. */
@Composable
internal fun ChatMenu(
    graph: AppGraph, model: ChatModel, agent: AgentConfig?, list: ChatListModel?, live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, actions: ChatActions, archiver: Archiver,
    over: MutableState<ChatOverlay?>, /** This chat is still on the screen: stopping can take a while, and nobody goes back from another one. */ here: State<Boolean>,
    onSaved: () -> Unit, onBack: () -> Unit, onOpenSession: (agentId: String, session: SessionDto) -> Unit,
) {
    var overlay by over
    val toaster = LocalToaster.current
    val clipboard = LocalClipboardManager.current
    val cards = LocalAnswerCards.current
    /** #110: what Hermes records as branched from, or into, this chat; from the chats the list holds (nothing is asked for it). */
    fun related(): List<Related.Link> {
        val me = model.session ?: return emptyList(); val a = agent ?: return emptyList()
        return Related.of(list?.session(a.id, me.id) ?: me, list?.recent(a, Int.MAX_VALUE).orEmpty().map { it.session })
    }
    fun copyWholeChat() {
        val c = WholeChat.forClipboard(turns, live.map { it.second }, agent?.name ?: "Agent", cards)
        fun messages(n: Int) = "$n ${if (n == 1) "message" else "messages"}"
        val older = if (model.hasOlder) " Older ones aren't loaded yet: scroll up to the start first to copy them too." else ""
        when {
            c.of == 0 -> toaster.show("Nothing to copy yet.")
            c.count == 0 -> toaster.explain("The newest message is too long to copy at once. Nothing was copied.") // the clipboard keeps what it had
            runCatching { clipboard.setText(AnnotatedString(c.text)) }.isFailure -> toaster.show("Couldn't copy the chat.")
            c.count < c.of -> toaster.explain("Copied the newest ${messages(c.count)} of the ${c.of} loaded on this phone: all of them are too long to copy at once.$older")
            older.isNotEmpty() -> toaster.explain("Copied the ${messages(c.count)} loaded on this phone.$older")
            else -> toaster.show("Copied ${messages(c.count)}")
        }
    }
    if (overlay == ChatOverlay.Related) RelatedSheet(related(), onOpen = { s -> overlay = null; onOpenSession(model.agentId, s) }, onDismiss = { overlay = null })
    if (overlay == ChatOverlay.Menu) Sheet(onDismiss = { overlay = null }, padding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 26.dp), scrolls = true) {
        val s = model.session
        SheetItem("Rename") { overlay = ChatOverlay.Rename }
        if (s != null && agent != null) FirstTitle.of(s, model.firstWords())?.let { t -> SheetItem("Use my first message as the title") { overlay = null; graph.scope.launch { actions.titleFromFirst(agent, s, t) } } }
        SheetItem(if (s?.pinned == true) "Unpin" else "Pin") {
            overlay = null
            if (s != null && agent != null) graph.scope.launch { actions.setPinned(agent, s, !s.pinned) }
        }
        SheetItem("Saved answers") { overlay = null; onSaved() }
        if (related().isNotEmpty()) SheetItem("Related chats") { overlay = ChatOverlay.Related }
        // #56: come back to it later: unread on the list, as a reply that came while away would be.
        model.sessionId?.let { sid -> SheetItem("Mark as unread") {
            overlay = null
            graph.scope.launch { runCatching { graph.store.setUnread(chatKey(model.agentId, sid), true, marked = true) } }
            onBack()
        } }
        SheetItem("Copy whole chat") { overlay = null; copyWholeChat() }
        SheetItem("Archive") {
            overlay = null
            if (s != null && agent != null) ChatRow(agent, s).let { row ->
                archiver.archive(agent, s, hide = { list?.hideLocal(row, it) }, done = { list?.archived(row); if (here.value) onBack() }, undone = { list?.hideLocal(row, false); list?.upsertLocal(agent.id, it) })
            }
        }
        SheetItem("Delete…", color = T.fail) {
            overlay = null
            if (s != null && graph.runs.running(model.agentId, s.id) != null) toaster.show(ChatActions.STOP_FIRST) else overlay = ChatOverlay.Delete
        }
    }
    if (overlay == ChatOverlay.Rename) {
        TextInputDialog("Rename chat", model.session?.title.orEmpty(), "Save", onConfirm = { t ->
            overlay = null
            val s = model.session
            if (s != null && agent != null) graph.scope.launch { actions.rename(agent, s, t) }
        }, onDismiss = { overlay = null })
    }
    if (overlay == ChatOverlay.Delete) {
        ConfirmDialog("Delete this chat?", "It will be removed from ${agent?.name ?: "the agent"} for good. This can't be undone.${projectsLostWith(graph, agent?.id, model.session?.id)}", "Delete", onConfirm = {
            overlay = null
            val s = model.session
            // Not the screen's scope: leaving while the agent deletes must not stop the phone forgetting the chat.
            if (s != null && agent != null) graph.scope.launch { if (actions.delete(agent, s)) { list?.hideLocal(ChatRow(agent, s), true); if (here.value) onBack() } }
        }, onDismiss = { overlay = null }, destructive = true)
    }
}

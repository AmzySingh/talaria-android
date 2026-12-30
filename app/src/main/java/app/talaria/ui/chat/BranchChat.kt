package app.talaria.ui.chat

import androidx.compose.runtime.State
import app.talaria.AppGraph
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.Forks
import app.talaria.ui.ChatActions
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.launch

/**
 * /branch: Hermes copies the chat and marks the original ended. #110: under an id of the phone's own ([app.talaria.chat.Forks]),
 * on the app's scope: leaving doesn't stop it, and the copy opens only if this chat is still the one shown.
 */
internal fun branch(graph: AppGraph, model: ChatModel, toaster: Toaster, here: State<Boolean>, open: (String, SessionDto) -> Unit) {
    val sid = model.sessionId ?: return toaster.show("Send a message first")
    val agent = model.agent ?: return
    val client = graph.client(agent.id) ?: return
    graph.scope.launch {
        when (val r = graph.forks.branch(client, agent.id, sid)) {
            is Forks.Outcome.Made -> { graph.sent.branched(agent.id, sid, r.fork.id); toaster.show(if (r.earlier) "Found the copy made earlier." else "Chat copied. The original is marked ended."); if (here.value && model.sessionId == sid) open(agent.id, r.fork) }
            Forks.Outcome.Busy -> toaster.show("A copy of this chat is already being made.")
            Forks.Outcome.Unsaved -> toaster.show("Nothing was copied: the phone's storage is full.")
            Forks.Outcome.Unread -> toaster.explain("A copy of this chat was made, but it couldn't be opened. Look for it in the list.")
            is Forks.Outcome.Refused -> ChatActions.showError(graph.context, toaster, agent, r.e)
            // Not sent again by itself: the copy may still be on its way.
            is Forks.Outcome.Unknown -> toaster.explain("The answer was lost. A copy of this chat may have been made: look in the list" +
                if (r.again) ", or use /branch again, which won't make a second copy." else " before you use /branch again.")
        }
    }
}

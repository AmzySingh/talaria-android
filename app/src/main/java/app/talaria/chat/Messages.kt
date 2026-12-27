package app.talaria.chat

import app.talaria.api.ApiException
import app.talaria.data.AgentConfig

/** What a chat says to the owner in passing: a short message (one with an action, such as Undo), or one to read in full. The app's is [app.talaria.ui.common.Toaster]. */
interface Messages {
    fun show(text: String, action: String? = null, onAction: (() -> Unit)? = null)
    /** Something that must be read in full. */
    fun explain(text: String)
    /** "Removed" with Undo ([Removals]). While one still shows, the next joins it, and [undo] gets them all, in the order they were removed. */
    fun removed(what: List<Removed>, undo: (List<Removed>) -> Unit)
    /** A message with an action is up: another one with an action would take its place. */
    val actionShown: Boolean
}

/** How an agent's errors are worded, and said with a way out where there is one (Tailscale). The app's is [app.talaria.AppGraph.apiErrorWords]. */
interface ErrorWords {
    /** What went wrong reaching [agent], in the owner's words. */
    fun text(agent: AgentConfig, e: ApiException): String
    /** The same as a message, with the way to turn Tailscale on if that is what's missing. */
    fun show(say: Messages, agent: AgentConfig, e: ApiException)
}

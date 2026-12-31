package app.talaria.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.run.ModelChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** 1.12.0 (#195): the tabs of Saved. Their names are kept on the phone (the one last used). */
enum class SavedTab { Notes, Answers, Questions }

sealed interface Screen {
    data object FirstRun : Screen
    data object List : Screen
    /** [session] is null for a new chat; [prefill] seeds the composer ("Ask {other} instead"). */
    /** [jumped]: opened over the chat under it (from the tasks sheet, or to ask another agent: KEEP-1), which Back and "Return to" go back to (1.10.0). */
    data class Chat(val agentId: String, val session: SessionDto?, val prefill: String? = null, val nonce: Long = System.nanoTime(), val jumped: Boolean = false,
                    /** #118: a launcher shortcut's playbook, its form opened over the new chat once. */
                    val playbook: String? = null,
                    /** AND-6: what was kept of this chat when the phone closed the app (see [Reopen]). */
                    val back: OpenChat? = null) : Screen {
        /** A new chat in the box for ready-made text. */
        val prefilled: Boolean get() = prefill != null || back?.prefilled == true
        /** A new chat opens ready to type, once. */
        var typingOffered = false
        var playbookOffered = false
        /** A new chat that got its id meanwhile: with whom, and which. */
        var opened: Pair<String, SessionDto>? = null
        /** This screen shows that chat (also a new chat since it got its id). */
        fun isFor(agentId: String, sessionId: String) = (opened?.first ?: this.agentId) == agentId && (opened?.second?.id ?: session?.id) == sessionId
    }
    data object Projects : Screen
    data class Project(val id: String) : Screen {
        /** The tab in view (0 or 1), kept while the room is under another screen. Set from outside, the room goes to that tab. */
        var page by mutableIntStateOf(0)
        /** The chats of its tabs (agent, chat), once the room has read them. */
        var chats: kotlin.collections.List<Pair<String, String>> = emptyList()
    }
    data object Agents : Screen
    data class AgentEdit(val agentId: String?, val firstRun: Boolean = false) : Screen {
        /** Its fields, kept while a chat opened from the home screen is over it. In memory only (the key). */
        internal var form: app.talaria.ui.agents.AgentForm? = null
    }
    data class Jobs(val agentId: String? = null) : Screen {
        /** What the list saves of itself (its place, the job that is open) while another screen is over it is found by this. */
        internal val place = "jobs-${java.util.UUID.randomUUID()}"
    }
    /**
     * #159: chats not started in Talaria: the results of scheduled jobs ([jobs]), else those of other apps. What was read is kept here while
     * another screen is over it. [alone]: only the one [chat], from the chat list, which Back goes to.
     */
    data class OtherChats(val jobs: Boolean, val alone: Boolean = false) : Screen {
        internal var held: app.talaria.chat.OtherChats? = null
        /** One agent only (its id); null: all. */
        var only by mutableStateOf<String?>(null)
        /** The chat being read. */
        internal var chat by mutableStateOf<app.talaria.chat.OtherChat?>(null)
        val at = androidx.compose.foundation.lazy.LazyListState()
    }
    data object Settings : Screen
    data object Colours : Screen
    /** EYES-2: what the phone and the fingers can do with Talaria. */
    data object GetMore : Screen
    /**
     * 1.12.0 (#195): Saved, with its three tabs; [first]: the one it opens on. [capture]: from the Capture tile, on Notes, ready
     * to type. What is open in it is kept here, so a chat opened over it goes back to the same place.
     */
    data class Collected(val capture: Boolean = false, val first: SavedTab = SavedTab.Notes) : Screen {
        var tab by mutableStateOf(if (capture) SavedTab.Notes else first)
        /** The answers of one agent only (its id); null: all. */
        var only by mutableStateOf<String?>(null)
        /** The saved answer opened in full: its agent and its id. */
        var answer by mutableStateOf<Pair<String, String>?>(null)
        /** Where the list of answers is scrolled to. */
        val answersAt = androidx.compose.foundation.lazy.LazyListState()
        /** Review r1: the tile tapped again while this screen is open (also behind the app lock): ready to type again. */
        var asks by mutableIntStateOf(0)
            private set
        fun ask() { answer = null; tab = SavedTab.Notes; asks += 1 }
        /** What is picked, kept while a chat opened from the tasks sheet is over it. (What is typed: `graph.collected.jot`.) */
        var picked by mutableStateOf(emptyList<String>())
    }
}

/**
 * The open chat as the phone's saved state holds it: never what is in it. [sessionId] null: a new chat, [prefilled] in the box
 * for ready-made text. [choice]: the model it goes to; null when the app doesn't know the chat's own. [under]: the chat it was
 * opened over, which Back goes to (KEEP-1). [picked]: the owner picked [choice] in it; else a new chat only shows what a message that failed goes with.
 * [unanswered]: the agent hadn't answered a pick, so [choice] is null and the row the chat is opened from doesn't say its model either: only the agent's record does.
 */
class OpenChat(val agentId: String, val sessionId: String?, val nonce: Long, val prefilled: Boolean = false, val choice: ModelChoice? = null, val under: OpenChat? = null, val picked: Boolean = true, val unanswered: Boolean = false)

/**
 * AND-6: the chat that was open when the phone closed the app (behind the camera, or for room) or built its screen again (a new
 * text size). It opens again once the app is unlocked, under its old [OpenChat.nonce], so what its screen saved is found: also
 * a camera that hasn't answered yet (SEND-3). Other screens come back to the list.
 */
class Reopen(var waiting: OpenChat? = null) {
    lateinit var nav: Navigator
    companion object {
        // Closed again before the unlock: still the same one.
        val Saver = androidx.compose.runtime.saveable.listSaver<Reopen, Any?>(
            save = { r -> (r.waiting ?: r.nav.openChat())?.let { c -> flat(c) + c.under?.let { u -> flat(u) }.orEmpty() }.orEmpty() },
            restore = { l -> val kept = if (l.size % 7 == 0) 7 else if (l.size % 8 == 0) 8 else 9 // one chat or two; 7: saved by a version without Fast, 8: without [OpenChat.picked]
                Reopen(open(l.take(kept), if (l.size > kept) open(l.drop(kept), null) else null)) })
        // [OpenChat.unanswered] has Fast's place where there is no model: a version without it reads nothing there, and nine values as before.
        private fun flat(c: OpenChat): List<Any?> = listOf(c.agentId, c.sessionId, c.nonce, c.prefilled, c.choice?.model, c.choice?.provider, c.choice?.effort, c.choice?.fast == true || c.unanswered, c.picked)
        private fun open(l: List<Any?>, under: OpenChat?) = OpenChat(l[0] as String, l[1] as String?, l[2] as Long, l[3] as Boolean, (l[4] as String?)?.let { ModelChoice(it, l[5] as String?, l[6] as String?, l.getOrNull(7) == true) }, under, l.getOrNull(8) != false, unanswered = l[4] == null && l.getOrNull(7) == true)
    }
}

class Navigator(start: Screen) {
    val stack = mutableStateListOf(start)
    val current: Screen get() = stack.last()
    fun push(s: Screen) {
        if (s is Screen.AgentEdit && current is Screen.AgentEdit) return // a double tap opens an agent's settings once
        // Half typed already, under what was opened over it: that form comes to the front, not an empty second one.
        val begun = if (s is Screen.AgentEdit) stack.lastOrNull { it == s && (it as Screen.AgentEdit).form?.halfTyped == true } else null
        if (begun != null) stack.removeAll { it === begun }
        stack.add(begun ?: s)
    }
    fun replace(s: Screen) { stack[stack.lastIndex] = s; settle() }
    fun reset(s: Screen) { stack.clear(); stack.add(s); settle() }
    /** Screens anywhere in the stack go, e.g. a chat deleted from the list beside it while another is open over it. */
    fun remove(gone: (Screen) -> Boolean) { if (stack.removeAll(gone)) settle() }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); settle(); true } else false

    /**
     * A chat's model lives as long as its screen is on the stack, not as long as it is drawn: Settings, Jobs or an agent's
     * edit screen over it and back, and the chat is as it was, not loaded again (review A1). Its place in the conversation is
     * kept by the screen ([onGone] ends that too); Find closes. By identity: one model per screen pushed.
     */
    private val models = java.util.IdentityHashMap<Screen.Chat, Pair<ChatModel, CoroutineScope>>()

    /** A chat's screen has left the stack: what was kept for it goes. */
    var onGone: (Screen.Chat) -> Unit = {}

    fun modelFor(chat: Screen.Chat, make: (CoroutineScope) -> ChatModel): ChatModel =
        // Main, not immediate: the model is made while the screen is drawn, and its first work runs after that, not inside it.
        models.getOrPut(chat) { val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main); make(scope) to scope }.first

    /** The chat in front, as it is now: with whom (a new chat can change agent before its first message), which, and the model it goes to. */
    fun openChat(): OpenChat? = (current as? Screen.Chat)?.let { c -> kept(c, under(c)?.let { kept(it, null) }) }

    /** The chat [c] was opened over and goes back to, while it is still there. */
    fun under(c: Screen.Chat): Screen.Chat? = if (c.jumped) stack.getOrNull(stack.indexOf(c) - 1) as? Screen.Chat else null

    private fun kept(c: Screen.Chat, under: OpenChat?): OpenChat = models[c]?.first.let { m -> OpenChat(m?.agentId ?: c.agentId, if (m != null) m.sessionId else c.session?.id, c.nonce, c.prefilled, if (m != null) m.choice.takeIf { m.choiceKnown && !m.waitsForAgent } else c.back?.choice, under, if (m != null) m.keepsModel else c.back?.picked != false, if (m != null) m.waitsForAgent else c.back?.unanswered == true) }

    /** The models of chats no longer on the stack are closed (their tasks let go of as before). */
    private fun settle() {
        models.keys.filter { k -> stack.none { it === k } }.forEach { k -> models.remove(k)?.let { (m, scope) -> m.close(); scope.cancel() }; onGone(k) }
    }

    /** The app's screens are gone (the activity ended): every model is closed. */
    fun closeAll() { models.values.forEach { (m, scope) -> m.close(); scope.cancel() }; models.clear() }
}

package app.talaria.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import app.talaria.AppGraph
import app.talaria.Share
import app.talaria.SharedText
import app.talaria.chat.ChatModel
import app.talaria.chat.Playbook
import app.talaria.chat.Playbooks
import app.talaria.data.AgentConfig
import app.talaria.data.Drafts
import app.talaria.helpers.Helpers
import app.talaria.history.Turn
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.Pick
import app.talaria.ui.SWITCHED_OFF
import app.talaria.ui.SavedTicks
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Mark
import app.talaria.ui.common.Signature
import app.talaria.ui.theme.T
import app.talaria.ui.whyNot
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.launch

// What lies over the whole chat, which stays as it is underneath: the outline, the helpers, and the saved questions with their forms.

/** #117 Bird's-eye view, and Find's list of matches for the words in [seek]. */
@Composable
internal fun OutlineOverChat(
    model: ChatModel, live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, place: ReadingPlace, find: FindState, seek: MutableState<String>, matches: FindMatches, over: MutableState<ChatOverlay?>,
) {
    var overlay by over
    val focusManager = LocalFocusManager.current
    // The history's part is worked out once; only the live tasks again as they stream.
    val entries = remember(turns, model.meta.toMap()) { Outline.of(turns, emptyList(), model.meta) } + Outline.of(emptyList(), live.map { it.second })
    OutlineView(entries, here = remember { place.list.readingKey() }, olderNotLoaded = model.hasOlder,
        onClose = { seek.value = ""; overlay = null }, onGo = { key, down ->
            seek.value = ""; overlay = null; model.readerMoved()
            outlineRow(key, model, live, turns, find.open)?.let { row -> place.goTo(row, down) }
        }, words = seek) { words ->
        val states = live.map { it.second }
        FoundList(words, matches.spots(states, turns, words), matches, entries, model, countMessages(states, turns),
            onSummarised = { overlay = ChatOverlay.Whole(words, from = ChatOverlay.Outline) }) { spot ->
            focusManager.clearFocus(); seek.value = ""; overlay = null; place.atBottom.value = false // the bar takes the chat there, and says where it stands then
            find.show(words, spot.key)
        }
    }
}

/** #222: the list of the helpers, or the steps of one. Under a clock kept right, as the chat's own times are. */
@Composable
internal fun HelpersOverChat(graph: AppGraph, model: ChatModel, agent: AgentConfig?, mark: Mark?, helpers: Helpers, over: MutableState<ChatOverlay?>) = CompositionLocalProvider(LocalClockFace provides rememberClockFace()) {
    var overlay by over
    val toaster = LocalToaster.current
    val name = agent?.name ?: "the agent"
    (overlay as? ChatOverlay.Helpers)?.let { o ->
        HelpersView(helpers, o.step, name, model.session?.title?.ifBlank { null } ?: name, { Signature(mark, agent?.let { T.agent(it.color) } ?: T.grey, 11.dp) }, onClose = { overlay = null }) { overlay = ChatOverlay.HelperSteps(it, o) }
    }
    (overlay as? ChatOverlay.HelperSteps)?.let { o ->
        HelperStepsView(helpers.all.firstOrNull { it.id == o.helper.id } ?: o.helper, helpers, name, remember(model.agentId, agent?.baseUrl) { graph.client(model.agentId) }, if (o.from == null) "Back to the chat" else "Back to the helpers",
            onCopied = { toaster.show("Copied") }, onClose = { overlay = o.from })
    }
}

/** #118: "Save this question". */
@Composable
internal fun MakeReusableOverChat(graph: AppGraph, model: ChatModel, agentName: String, o: ChatOverlay.Reusable, over: MutableState<ChatOverlay?>) {
    val toaster = LocalToaster.current
    MakeReusableView(o.text, agentName, o.attached, onClose = { over.value = null }) { name, marked, labels, others ->
        over.value = null
        val pb = Playbooks.make(UUID.randomUUID().toString(), model.agentId, name, o.text, marked, { labels[it.first].orEmpty() }, { others[it.first].orEmpty() })
        graph.scope.launch {
            try { if (graph.store.savePlaybook(pb)) toaster.show("Saved. It's in $agentName's new chats.") else toaster.show("Not saved: its agent has been removed.") }
            catch (_: IOException) { toaster.show("Couldn't save the question: the phone's storage is full.") }
        }
    }
}

/**
 * #118: a saved question's form. [playbooks]: null until read. [editAgain] puts its words in the box as Edit and ask again does; null while a task works.
 * [ticks]: what is chosen in "Add from Saved", where [ChatOverlay.PlaybookOpen.here] came from.
 */
@Composable
internal fun PlaybookOverChat(
    graph: AppGraph, model: ChatModel, agents: List<AgentConfig>, agent: AgentConfig?, playbooks: List<Playbook>?, o: ChatOverlay.PlaybookOpen, ticks: SavedTicks, lockOn: Boolean,
    editAgain: ((String, Int) -> Unit)?, over: MutableState<ChatOverlay?>,
) {
    var overlay by over
    val toaster = LocalToaster.current
    val back = if (o.here) ChatOverlay.FromSaved else null
    val pb = playbooks.orEmpty().firstOrNull { it.id == o.id && (o.here || it.agentId == model.agentId) }
    if (pb == null) return LaunchedEffect(o, playbooks != null) { if (playbooks != null) { overlay = back; toaster.show("That saved question isn't on this phone any more.") } }
    /** Opened from "Add from Saved": into this box, below what is there, once. */
    fun intoThisBox(text: String) {
        if (overlay != o) return
        // Written for another agent's machine, its `@file:` is switched off, as in what is passed across.
        val safe = if (pb.agentId == model.agentId) text else Share.defuse(text)
        whyNot(listOf(Pick(SharedText(safe))), emptyList(), 0, model.draft)?.let { return toaster.show(it) } // stays on the form
        model.draft = Drafts.joined(model.draft, safe)
        if (safe != text) toaster.show(SWITCHED_OFF)
        overlay = if (ticks.ids.isEmpty()) null else back // something still ticked: back to it
    }
    /** Waits while a task works; text in the box: asked first, in a playbook's words. */
    fun asked(text: String) {
        overlay = null
        when {
            editAgain == null -> toaster.show("Wait until ${agent?.name ?: "the agent"} has finished.")
            model.draft.isBlank() -> editAgain(text, 0)
            else -> overlay = ChatOverlay.EditAsk(text, 0, request = true)
        }
    }
    PlaybookForm(pb, (if (o.here) agents.firstOrNull { it.id == pb.agentId } else agent)?.name ?: "the agent", onClose = { overlay = back }, here = o.here,
        onReview = { text -> if (o.here) intoThisBox(text) else asked(text) },
        lockOn = lockOn,
        onPin = { if (!Playbooks.pin(graph.context, pb)) toaster.show("This phone's home screen can't add it.") },
        onDelete = {
            overlay = back
            graph.scope.launch {
                try {
                    graph.store.deletePlaybook(pb.id); Playbooks.unpin(graph.context, pb.id)
                    // An Undo after its agent was removed saves nothing and leaves the shortcut greyed.
                    toaster.show("Question deleted", "Undo") { graph.scope.launch { runCatching { if (graph.store.savePlaybook(pb)) Playbooks.repin(graph.context, pb) } } }
                } catch (_: IOException) { toaster.show("Couldn't delete it: the phone's storage is full.") }
            }
        })
}

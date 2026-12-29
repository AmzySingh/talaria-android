package app.talaria.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.talaria.AppGraph
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.run.RunTracker
import app.talaria.run.RunUi

// What being on the screen means for a chat: coming back to it shows what came meanwhile, seeing it makes it read, and leaving takes a waiting send back.

/** Back on the screen ([returned] counts that): what came meanwhile (a helper's result) shows. Never on a timer. */
@Composable
internal fun LooksAgain(graph: AppGraph, model: ChatModel, returned: Int, hidden: Boolean) {
    // What was looked at is the model's: back from the app being away while another screen covered the chat counts too.
    LaunchedEffect(returned, hidden, model.placing) {
        if (!hidden && !model.placing && returned > model.lookedAtReturns && model.liveRuns(graph.runs.trackers.value).none { !it.second.sendFailed && it.second.outcome == null }) {
            model.lookedAtReturns = returned; model.awaited(); model.refreshLatest()
        }
    }
    DisposableEffect(model) { onDispose { graph.looking.remove(model) } }
    // A chat that couldn't be loaded tries again when it is shown again (its agent may have been fixed meanwhile).
    LaunchedEffect(Unit) { if (model.loadError != null) model.refreshLatest() }
}

/** Leaving the app with a task working keeps the steps it showed, for "N new steps since you looked" on return. */
@Composable
internal fun LeavesTheApp(graph: AppGraph, model: ChatModel, live: List<Pair<RunTracker, RunUi>>) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val liveNow by rememberUpdatedState(live)
    DisposableEffect(lifecycle) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) model.undoSend() // #57: not in front (the share sheet too): taken back
            if (e == Lifecycle.Event.ON_STOP) model.away.leftScreen(liveNow.map { it.second }, graph.locked.value)
        }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
}

/** What the phone said of the chat meanwhile has been seen: its notices go, and it is read. Not while a tapped notice is about to show another chat ([elsewhere]). */
@Composable
internal fun IsLookedAt(graph: AppGraph, model: ChatModel, inFront: Boolean, hidden: Boolean, elsewhere: Boolean, atBottom: State<Boolean>) {
    // The app is put away: a landing is over, and what is on screen stays.
    val wasInFront = remember { booleanArrayOf(false) }
    LaunchedEffect(inFront) { if (wasInFront[0] && !inFront) model.landing = false; wasInFront[0] = inFront }
    // Asked twice, a frame apart: a tapped notice that was just taken up has replaced this screen by then, and its chat wasn't looked at.
    // A reply that came while the app was away starts at the top as well, for a reader who was at the end of the chat. Elsewhere they stay.
    LaunchedEffect(model, inFront, hidden, elsewhere, model.sessionId) {
        graph.looking.remove(model)
        model.sessionId?.let {
            if (inFront && !hidden && !graph.goingElsewhere()) {
                val key = chatKey(model.agentId, it)
                val new = graph.store.isNew(key)
                withFrameNanos { }
                // Looked at only from here on, after both: the messages read on return mark it as read too, and one just left is still drawn until that frame.
                if (!graph.goingElsewhere()) { graph.looking[model] = key; graph.lookedAt(model.agentId, it); if (new && atBottom.value) model.land(back = true) }
            }
        }
    }
}

package app.talaria.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.talaria.AppGraph
import app.talaria.TalariaApp
import app.talaria.run.RunTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Stop" on the working notice: stops exactly the task the notice was about, as the chat's Stop button does. */
class StopReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val graph = (ctx.applicationContext as? TalariaApp)?.graph ?: return
        val agent = i.getStringExtra("agent") ?: return; val session = i.getStringExtra("session") ?: return
        val s = Notifier.Stop(
            address = i.getStringExtra("address") ?: return,
            runId = i.getStringExtra("run").orEmpty(),
            chat = i.getStringExtra("chat").orEmpty(),
            localId = i.getStringExtra("local"),
            cancel = i.getBooleanExtra("cancel", false),
        )
        val pending = goAsync()
        graph.scope.launch {
            try { stopAndSay(ctx, graph, agent, session, s) } finally { pending?.finish() }
        }
    }
}

/**
 * Stops it and says what happened in the task's Stop notice: its own, so an approval notice stays. One tap, one notice: what works
 * says so without a sound, and the task's end then takes its place. A Stop that didn't work sounds, and stays.
 */
internal suspend fun stopAndSay(ctx: Context, graph: AppGraph, agent: String, session: String, s: Notifier.Stop) {
    // Known from the tap itself: the task may end, or only be back after Android closed the app, while the phone is being unlocked.
    s.localId?.let { graph.stopTapped(it) }
    var task: RunTracker? = null // the very one it was sent to
    val said = try { withTimeoutOrNull(8_000) { stop(graph, agent, s) { task = it; graph.stopTapped(it.localId) } } ?: NOT_KNOWN } catch (e: CancellationException) { throw e } catch (_: Exception) { NOT_KNOWN }
    if (gone(graph, agent, session)) return // nothing of a deleted chat or a removed agent is shown again
    val works = said == STOPPING || said == CANCELLED
    // Its end is still to be said: it is stopping, ending by itself, or that isn't known yet.
    val ends = task != null && (said == STOPPING || said == GONE || said == NOT_KNOWN)
    val id = task?.localId ?: s.localId
    graph.sayStop(id, ends) {
        // "Already ended", and its end about to be said: one sound, the end's.
        Notifier.notice(ctx, Notifier.CH_DONE, s.chat, said, agent, session, tag = Notifier.stoppedTag(id), quiet = works || (said == GONE && ends),
            about = if (ends && id != null) Notifier.stopAbout(id) else null, plain = if (works || said == GONE) Notifier.Plain.Update else Notifier.Plain.NeedsYou)
    }
}

/** The agent was removed, or the chat deleted: its notices were taken back, and none comes again. */
internal fun gone(graph: AppGraph, agent: String, session: String) = graph.agents.value.none { it.id == agent } || graph.cache.gone(agent, session)

private const val STOPPING = "Stopping it."
private const val CANCELLED = "Cancelled automatic retry."
private const val GONE = "That task has already ended."
private const val NOT_KNOWN = "It isn't known whether it stopped. Open the chat."

/** What happened, in words. Only a task the app still follows, at the same address, is stopped. [found]: that task, before anything is sent; also one that has ended, while its end is still to be said. */
internal suspend fun stop(graph: AppGraph, agentId: String, s: Notifier.Stop, found: (RunTracker) -> Unit = {}): String {
    val gone = GONE
    // As Deny: the phone is locked, or app lock is on (turned on since): nothing is done from a notice.
    val guard = graph.context.getSystemService(android.app.KeyguardManager::class.java)
    if (guard == null || guard.isDeviceLocked) return "Open the chat to stop it."
    for (i in 1..10) if (guard.isKeyguardLocked) kotlinx.coroutines.delay(100) // just unlocked for this: the lock screen is still going
    if (guard.isKeyguardLocked) return "Open the chat to stop it."
    if (runCatching { graph.store.settings.first().appLock }.getOrDefault(true)) return "Open the chat to stop it."
    graph.restored.await() // Android may have started the app just for this
    val here = graph.agents.value.firstOrNull { it.id == agentId }
    if (here == null || here.baseUrl != s.address) return gone // before [found]: of a task left at an old address no end may ever come
    val task = graph.runs.trackers.value.firstOrNull { t ->
        val st = t.state.value
        st.agentId == agentId && t.address == s.address && !st.synced && !st.sendFailed && (
            (s.runId.isNotEmpty() && st.runId == s.runId) ||
            (s.localId != null && t.localId == s.localId)
        )
    }
    task?.let(found)
    if (task == null || task.state.value.outcome != null) return gone
    if (s.cancel) {
        task.cancelRetry()
        return CANCELLED
    }
    return when (task.stop()) {
        RunTracker.Result.Ok -> STOPPING
        RunTracker.Result.Gone -> gone
        RunTracker.Result.Failed -> "Couldn't reach ${here.name}. Open the chat."
        RunTracker.Result.Busy -> NOT_KNOWN
    }
}

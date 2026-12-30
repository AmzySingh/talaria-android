package app.talaria.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.talaria.AppGraph
import app.talaria.TalariaApp
import app.talaria.api.ApiException
import app.talaria.api.Prompt
import app.talaria.api.Refusals
import app.talaria.run.RunTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Deny" on an approval notice. Sent once, about exactly the prompt the notice was about, also after the app was killed. */
class DenyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val graph = (ctx.applicationContext as? TalariaApp)?.graph ?: return
        val agent = i.getStringExtra("agent") ?: return; val session = i.getStringExtra("session") ?: return
        val d = Notifier.Deny(i.getStringExtra("address") ?: return, i.getStringExtra("run") ?: return, i.getStringExtra("prompt") ?: return, i.getIntExtra("generation", -1), i.getStringExtra("chat").orEmpty(), i.getStringExtra("about"))
        val pending = goAsync()
        graph.scope.launch {
            try { denyAndSay(ctx, graph, agent, session, d) } finally { pending?.finish() }
        }
    }
}

/**
 * Denies it and says what happened: "Denied." without a sound, and gone by itself. Anything else sounds and stays, in the place of the
 * notice that was tapped, but never of a newer one: the agent may have asked for the next thing meanwhile.
 */
internal suspend fun denyAndSay(ctx: Context, graph: AppGraph, agent: String, session: String, d: Notifier.Deny) {
    d.about?.let { graph.notices.denyingFromNotice(it) }
    val said = try { withTimeoutOrNull(8_000) { deny(graph, agent, d) } ?: UNKNOWN } catch (e: CancellationException) { throw e } catch (_: Exception) { UNKNOWN }
    if (graph.names.gone(agent, session)) { Notifier.cancelApprovals(ctx, agent, session); return }
    if (said != DENIED) return Notifier.notice(ctx, Notifier.CH_DONE, d.chat, said, agent, session, over = d.about, plain = if (said == GONE) Notifier.Plain.Update else Notifier.Plain.NeedsYou)
    // From an older version's notice: which one was tapped isn't known, so this takes the chat's place, as it did.
    if (d.about == null) return Notifier.notice(ctx, Notifier.CH_DONE, d.chat, said, agent, session, quiet = true)
    Notifier.withdraw(ctx, about = d.about)
    Notifier.notice(ctx, Notifier.CH_DONE, d.chat, said, agent, session, tag = Notifier.DENIED, quiet = true, goneAfterMs = Notifier.DENIED_MS)
}

private const val DENIED = "Denied."
private const val GONE = "That request is gone. Nothing was denied."
private const val UNKNOWN = "It isn't known whether it was denied. Open the chat."

/** What happened, in words. */
internal suspend fun deny(graph: AppGraph, agentId: String, d: Notifier.Deny): String {
    val gone = GONE
    // Turned on since, or the phone is locked: then nothing is done from a notice.
    val guard = graph.context.getSystemService(android.app.KeyguardManager::class.java)
    if (guard == null || guard.isDeviceLocked) return "Open the chat to answer."
    for (i in 1..10) if (guard.isKeyguardLocked) kotlinx.coroutines.delay(100) // just unlocked for this: the lock screen is still going
    if (guard.isKeyguardLocked) return "Open the chat to answer."
    if (runCatching { graph.store.settings.first().appLock }.getOrDefault(true)) return "Open the chat to answer."
    val here = graph.agents.value.firstOrNull { it.id == agentId }
    if (here == null || here.baseUrl != d.address || d.generation < 0) return gone
    val prompt = Prompt(Prompt.Kind.Approval, d.promptId, d.generation)
    val task = graph.runs.trackers.value.firstOrNull { it.state.value.runId == d.runId && it.state.value.agentId == agentId && it.address == d.address }
    // The app follows it: the same way as the button in the chat, which is never tapped twice either.
    // As it waits there now: an answer is for one exact prompt, its command included, and the notice knows only its id.
    val waiting = task?.state?.value?.prompts?.firstOrNull { it.kind == prompt.kind && it.id == prompt.id && it.generation == prompt.generation }
    if (task != null && waiting != null)
        return when (task.approve(waiting, "deny")) {
            RunTracker.Result.Ok -> DENIED
            RunTracker.Result.Gone -> gone
            RunTracker.Result.Busy -> "It is being answered already."
            RunTracker.Result.Failed -> UNKNOWN // lost, or never left: the task doesn't say which
        }
    return try {
        val r = (graph.client(agentId) ?: return gone).approve(d.runId, prompt, "deny")
        if (r["status"]?.toString()?.contains("already_resolved") == true) gone else DENIED
    } catch (e: ApiException) {
        when { Refusals.promptGone(e) -> gone; Refusals.neverLeft(e) -> "Couldn't reach ${here.name}. Open the chat."; else -> UNKNOWN }
    }
}

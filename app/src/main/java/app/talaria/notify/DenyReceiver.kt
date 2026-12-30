package app.talaria.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.talaria.AppGraph
import app.talaria.TalariaApp
import app.talaria.api.ApiException
import app.talaria.api.Prompt
import app.talaria.api.Refusals
import app.talaria.attach.SentPictures
import app.talaria.run.RunTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the notice of [p] shows as asked, as a print: the same number asking for another command is another request. The agent may put one
 * in the place of the other, and the button says which it was shown for without carrying the command to one more place.
 */
internal fun commandPrint(p: Prompt): String = SentPictures.sha256(p.command.ifBlank { p.description }.toByteArray())

/** "Deny" on an approval notice. Sent once, about exactly the prompt the notice was about, also after the app was killed. */
class DenyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val graph = (ctx.applicationContext as? TalariaApp)?.graph ?: return
        val agent = i.getStringExtra("agent") ?: return; val session = i.getStringExtra("session") ?: return
        val d = Notifier.Deny(i.getStringExtra("address") ?: return, i.getStringExtra("run") ?: return, i.getStringExtra("prompt") ?: return, i.getIntExtra("generation", -1), i.getStringExtra("chat").orEmpty(), i.getStringExtra("about"), i.getStringExtra("asked"))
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
    Notifier.withdraw(ctx, about = d.about)
    Notifier.notice(ctx, Notifier.CH_DONE, d.chat, said, agent, session, tag = Notifier.DENIED, quiet = true, goneAfterMs = Notifier.DENIED_MS)
}

private const val DENIED = "Denied."
private const val GONE = "That request is gone. Nothing was denied."
private const val UNKNOWN = "It isn't known whether it was denied. Open the chat."
private const val IN_CHAT = "Open the chat to answer."
/** Of the time a Deny has, for reading what waits. */
private const val READ_MS = 5_000L

/** What happened, in words. The agent is asked first what waits: only the very command the notice showed is denied. */
internal suspend fun deny(graph: AppGraph, agentId: String, d: Notifier.Deny): String {
    // Turned on since, or the phone is locked: then nothing is done from a notice.
    val guard = graph.context.getSystemService(android.app.KeyguardManager::class.java)
    if (guard == null || guard.isDeviceLocked) return IN_CHAT
    for (i in 1..10) if (guard.isKeyguardLocked) kotlinx.coroutines.delay(100) // just unlocked for this: the lock screen is still going
    suspend fun locked() = !phoneOpen(graph.context) || runCatching { graph.store.settings.first().appLock }.getOrDefault(true)
    if (locked()) return IN_CHAT
    val here = graph.agents.value.firstOrNull { it.id == agentId }
    if (here == null || here.baseUrl != d.address || d.generation < 0) return GONE
    if (d.asked == null) return IN_CHAT // a notice from an older version: which command it shows isn't known
    fun List<Prompt>.sameNumber() = firstOrNull { it.kind == Prompt.Kind.Approval && it.id == d.promptId && it.generation == d.generation }
    val open = withTimeoutOrNull(READ_MS) { waitingNow(graph, agentId, d.runId) } ?: return "Couldn't reach ${here.name}. Open the chat."
    val prompt = open.sameNumber()?.takeIf { commandPrint(it) == d.asked } ?: return GONE
    if (locked()) return IN_CHAT // meanwhile
    val task = graph.runs.trackers.value.firstOrNull { it.state.value.runId == d.runId && it.state.value.agentId == agentId && it.address == d.address }
    // The app follows it: the same way as the button in the chat, which is never tapped twice either.
    val waiting = task?.state?.value?.prompts?.sameNumber()
    if (task != null && waiting != null) {
        if (commandPrint(waiting) != d.asked) return GONE // replaced since that was read
        return when (task.approve(waiting, "deny")) {
            RunTracker.Result.Ok -> DENIED
            RunTracker.Result.Gone -> GONE
            RunTracker.Result.Busy -> "It is being answered already."
            RunTracker.Result.Failed -> UNKNOWN // lost, or never left: the task doesn't say which
        }
    }
    return try {
        val r = (graph.client(agentId) ?: return GONE).approve(d.runId, prompt, "deny")
        if (r["status"]?.toString()?.contains("already_resolved") == true) GONE else DENIED
    } catch (e: ApiException) {
        when { Refusals.promptGone(e) -> GONE; Refusals.neverLeft(e) -> "Couldn't reach ${here.name}. Open the chat."; else -> UNKNOWN }
    }
}

/** What the task [runId] waits for, read from its agent now. Null: it couldn't be read. */
private suspend fun waitingNow(graph: AppGraph, agentId: String, runId: String): List<Prompt>? = try {
    graph.client(agentId)?.runStatus(runId)?.pending_controls.orEmpty().mapNotNull { Prompt.parse(it) }
} catch (e: ApiException) {
    if (e.fromAgent && e.code == "run_not_found") emptyList() else null
}

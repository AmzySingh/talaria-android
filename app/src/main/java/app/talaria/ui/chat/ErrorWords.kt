package app.talaria.ui.chat

import app.talaria.Tailscale
import app.talaria.run.Failure
import app.talaria.run.ModelLimit
import app.talaria.run.RunError
import app.talaria.run.RunUi
import app.talaria.run.Why
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// What a failure is called and why it happened, in plain words: for its card, its notice and its chat's row.

fun errorWords(e: RunError, agent: String, limit: ModelLimit? = null, phoneOffline: Boolean = false, tailscaleOff: Boolean = false): Pair<String, String?> = when (e) {
    RunError.Unreachable -> if (phoneOffline) "Your phone has no internet." to "Nothing was lost. $agent keeps working."
        else if (tailscaleOff) Tailscale.words(agent) to "Nothing was lost. The agent keeps working while you're away."
        else "Can't reach $agent. Is Tailscale on?" to "Nothing was lost. The agent keeps working while you're away."
    RunError.KeyRejected -> "$agent rejected the key." to "Check the API key in the agent's settings."
    RunError.KeyUnreadable -> "Couldn't read $agent's key on this phone." to "Try again in a moment."
    is RunError.RateLimited -> "$agent is limiting requests." to (e.retryAtMs?.let { "Best after ${hhmm(it)}." } ?: "Try again in a few minutes.")
    is RunError.Restarting -> "$agent is restarting." to (if (e.retryAtMs != null) "It will try again by itself in a moment." else "It's taking a while. Try again in a minute.")
    is RunError.Compressing -> "Shortening this chat — retrying in a moment…" to "Your message will send automatically when ready."
    RunError.Busy -> "$agent is busy with other tasks." to "Try again in a moment."
    is RunError.Failed -> failedWords(e, agent, limit)
    RunError.ReadOnly -> "This chat belongs to another Hermes app and is read-only here." to null
    RunError.NotSent -> "Not sent." to null
    is RunError.Unfinished -> "Unfinished" to unfinishedWhy(e) + " What it did is kept."
}

/**
 * Why a task couldn't finish, for its notice, in the words that head its card in the chat ([ErrorCard]), without the full stop.
 * One that ran out of rounds or budget is headed only "Unfinished": the reason under it. Null, so nothing is added, when nobody
 * knows why: the agent's own error never goes on a notice.
 */
fun failureLine(e: RunError?, agent: String, limit: ModelLimit? = null): String? = when {
    e == null || (e is RunError.Failed && e.why == Why.Unknown) -> null
    e is RunError.Unfinished -> unfinishedWhy(e)
    else -> errorWords(e, agent, limit).first
}?.removeSuffix(".")

/** #193: why a task couldn't finish, in one line for its chat's row. Null: nobody said. */
fun failedReason(s: RunUi, agent: String): String? = when (val e = s.error) {
    null -> null
    is RunError.Unfinished -> unfinishedWhy(e)
    is RunError.Failed -> if (e.why == Why.Unknown) Failure.plain(e.reason) else failedWords(e, agent, null).first
    else -> errorWords(e, agent).first
}

/** #108: Hermes's reason in plain words. Its labels are matched, never shown. */
fun unfinishedWhy(e: RunError.Unfinished): String {
    val r = e.exitReason
    return when {
        r.startsWith("max_iterations_reached") -> Regex("""/(\d{1,6})\)""").find(r)?.groupValues?.get(1)?.let { "It reached its limit of $it rounds of work before it could finish." }
            ?: "It reached its limit of rounds of work before it could finish."
        r == "budget_exhausted" || r == "review_input_budget_exhausted" -> "It used up its budget for this task before it could finish."
        r == "guardrail_halt" -> "A safety check on the agent stopped it partway."
        else -> "It stopped before it could finish."
    }
}

private fun failedWords(e: RunError.Failed, agent: String, limit: ModelLimit?): Pair<String, String?> = when (e.why) {
    Why.Limit -> {
        // The service the error names first (the chat's choice now may be another); the agent's report only if it's that one's.
        val named = Failure.named(e.reason)
        val known = limit?.takeIf { named == null || it.provider == named }
        val who = named ?: known?.provider ?: "The model"
        // When it can be used again: as the provider said with the failure, else as the agent reports it.
        val until = e.untilMs?.takeIf { it > System.currentTimeMillis() }
        val over = limitOver(e, limit)
        val title = if (over) "$who's allowance was used up." else if (until != null) "$who's allowance is used up until ${Failure.moment(until)}." else "$who's limit is reached."
        val reset = if (over) "It should have reset ${Failure.moment(e.untilMs!!)}." else if (until != null) null else known?.resetsAtMs?.let { "It resets ${Failure.moment(it)}." } ?: "$agent doesn't know when it resets."
        // Hermes 0.23.5 tries its main route first: another model, from another provider, fails the same way.
        title to listOfNotNull(reset, "On this Hermes version, picking another model doesn't get round it.".takeIf { e.otherModel && !over }).joinToString(" ").ifBlank { null }
    }
    Why.PerMinute -> "Too many requests to the model just now." to "Wait a minute, then send it again."
    Why.Throttled -> "The model's service is refusing requests right now." to null
    Why.Credit -> "The model's account is out of credit." to null
    Why.SignIn -> "$agent is signed out of its model." to "Sign in again on $agent, then send this again."
    Why.BadKey -> "The model service rejected $agent's key." to "Check that key on $agent, or use another model."
    Why.Plan -> "This model isn't in the plan." to null
    Why.Gone -> "This model isn't available." to null
    Why.Refused -> "The model refused this request." to "Other wording may work."
    Why.Compressing -> (if (e.retried) "Still shortening this chat." else "Shortening this chat.") to "Wait a moment, then send again."
    Why.TooLong -> "This chat is too long for the model." to "Go on in a new chat."
    Why.CutOff -> "The reply was cut off." to "What arrived is kept."
    Why.Down -> "The model isn't answering." to (limit?.let { l -> "${l.provider} reports a limit" + (l.resetsAtMs?.let { " until ${Failure.moment(it)}" } ?: "") + "." } ?: "$agent itself is fine. Try again in a while.")
    Why.Restarted -> "$agent restarted before it finished." to null
    Why.Empty -> "The model sent an empty reply." to null
    Why.Unknown -> "$agent couldn't finish this." to Failure.plain(e.reason)
}

private fun hhmm(ms: Long): String = DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

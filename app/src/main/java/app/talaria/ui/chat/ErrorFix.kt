package app.talaria.ui.chat

import app.talaria.run.Failure
import app.talaria.run.ModelLimit
import app.talaria.run.RunError
import app.talaria.run.Why

/** What one tap does about it. One per message. */
enum class Fix(val label: String) {
    Retry("Try again"),
    SendAgain("Send again"),
    ChooseModel("Choose another model"),
    ChangeText("Change the text"),
    NewChat("New chat with this"),
    EditAgent("Edit agent"),
    Continue("Continue from here"),
    /** Another model, for a task that had steps done. */
    ContinueElsewhere("Choose another model"),
    Cancel("Cancel"),
    None(""),
}

fun fixFor(e: RunError, limit: ModelLimit? = null): Fix = when (e) {
    RunError.KeyRejected -> Fix.EditAgent
    RunError.ReadOnly -> Fix.None
    is RunError.Unfinished -> Fix.Continue
    is RunError.Compressing -> Fix.Cancel
    is RunError.Failed -> when {
        limitOver(e, limit) -> Fix.SendAgain
        // Hermes 0.23.5 tries its main route first: another model doesn't help, and nothing else does until it resets.
        e.otherModel && e.why == Why.Limit -> Fix.None
        else -> when (e.why) {
            Why.Limit, Why.Credit, Why.Plan, Why.Gone, Why.BadKey -> Fix.ChooseModel
            Why.Refused -> Fix.ChangeText
            Why.TooLong -> Fix.NewChat
            else -> Fix.SendAgain
        }
    }
    else -> Fix.Retry
}

/** The limit that stopped it should be over by now, by the time that came with the failure, and the agent reports no later one for that service. */
internal fun limitOver(e: RunError.Failed, limit: ModelLimit?): Boolean {
    val now = System.currentTimeMillis()
    val later = limit?.takeIf { l -> Failure.named(e.reason).let { it == null || it == l.provider } }?.resetsAtMs
    return e.why == Why.Limit && e.untilMs != null && e.untilMs <= now && (later == null || later <= now)
}

/**
 * A task that failed after steps that are done goes on from there: the whole request sent again would do them a second time. [e] fails and its
 * fix is of that kind; null: as [fixFor] says. Not one the model refused or a chat that is too long: those need other words, or another chat.
 */
internal fun fixAfterSteps(e: RunError, limit: ModelLimit?): Fix? = when (fixFor(e, limit).takeIf { e is RunError.Failed }) {
    Fix.SendAgain -> Fix.Continue
    Fix.ChooseModel -> Fix.ContinueElsewhere
    Fix.None -> Fix.None
    else -> null
}

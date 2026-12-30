package app.talaria.run

/**
 * #192: what a wider answer to an approval ("In this chat only", "Always, everywhere") lets through, in words. Hermes remembers
 * the reason a command was flagged for, never the command: anything flagged for it later runs unasked, with whatever else is in
 * the same line. So nothing here ever promises a limit ("only deletes", "only this folder"). Proven on Hermes v1.0.0:
 * a real Hermes. Told from the prompt's `command` and `description` alone, never guessed.
 */
enum class ApprovalKind {
    Script, BrowserScript, Other, Several, One;

    /** The words before Hermes's own, or all of them where its own would mislead. */
    val flagged: String get() = when (this) {
        Script -> "Flagged as: running a script"
        BrowserScript -> "Flagged as: running a browser script"
        Other -> "This covers more than what's shown here"
        Several, One -> "Flagged as: "
    }
    /** Whether the description follows [flagged], as it was sent: Hermes's sentence about a script (of either sort) says "one-shot", which isn't true of a wider answer. */
    val named: Boolean get() = this == Several || this == One

    fun allows(agent: String): String = when (this) {
        Script -> "$agent could then run any script it writes, whatever it does, without asking you."
        BrowserScript -> "$agent could then run any browser script it writes, whatever it does on its computer, without asking you."
        Other -> "$agent could then do other things like this without asking you."
        Several -> "$agent could then run any command flagged for any of these, and anything else in the same command, without asking you."
        One -> "$agent could then run any command flagged like this, and anything else in the same command, without asking you."
    }
    fun always(agent: String): String = when (this) {
        Script, BrowserScript -> "$agent will run $about without asking, everywhere, even in scheduled jobs."
        Other, Several, One -> "$agent will stop asking about this everywhere, even in scheduled jobs."
    }
    /** What a wider answer was about, as the log says it. */
    val about: String get() = when (this) {
        Script -> "any script"
        BrowserScript -> "any browser script"
        Other, Several, One -> "this kind"
    }

    companion object {
        /** The first that fits. "; " joins several reasons, but is never split on: a name or a path can hold it too. */
        fun of(command: String, description: String): ApprovalKind = when {
            command.startsWith("execute_code <<") -> Script
            // From v1.0.8 on, and remembered apart from other scripts. A terminal command can start with the same text, so Hermes's own sentence must be there too.
            command.startsWith("browser_exec <<'PY'\n") && description.startsWith("browser_exec script execution.") -> BrowserScript
            command.startsWith("<") || description.isBlank() || ". " in description || (description.length > 110 && "; " !in description) -> Other
            "; " in description -> Several
            else -> One
        }
    }
}

/** What the log says of an answer to an approval: what was tapped, not what holds from now on, which can be changed on the agent itself. */
internal fun approvalLine(choice: String, kind: ApprovalKind, agentName: String) = when (choice) {
    "once" -> "You allowed it once"
    "session" -> "You allowed ${kind.about} in this chat"
    "always" -> "You chose to always allow ${kind.about} on $agentName"
    "deny" -> "You denied it"
    else -> "You chose: $choice"
}

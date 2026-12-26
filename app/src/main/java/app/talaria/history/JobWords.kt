package app.talaria.history

/**
 * #159: what Hermes writes around a scheduled job's own words. Read in the v1.0.0 source (`cron/scheduler_prompt.py`
 * `_build_job_prompt`, handed as it is to `run_conversation` in `cron/scheduler.py`): the stored user row holds Hermes's
 * instructions first (skills' texts, then [HINT]…, then the time), and nothing takes them out or hides them.
 */
object JobWords {
    private const val BEGINS = "[IMPORTANT: "
    private const val HINT = "[IMPORTANT: You are running as a scheduled cron job."
    /** The end of the instructions (one line), then the time of the run, exactly as Hermes writes them. */
    private val end = Regex("[^\\n]*]\\n\\n\\[CURRENT RUN TIME: [^\\]\\n]*](\\n\\n|$)")

    /** [text] begins as they do, whatever follows. */
    fun begins(text: String): Boolean = text.startsWith(BEGINS)

    /** A listing's first words (60 characters) are the beginning of those instructions. */
    fun instructed(preview: String): Boolean = begins(preview) && "$HINT DELIV" in preview

    /** [text], as [asked] gives it, still holds them. */
    fun instructions(text: String): Boolean = begins(text) && HINT in text

    /** What the job was asked, without Hermes's instructions (a skill's text may come before them). Anything else, also words about them, as it is. */
    fun asked(text: String): String {
        val from = if (begins(text)) text.indexOf(HINT) else -1
        return if (from < 0) text else end.matchAt(text, from)?.let { text.substring(it.range.last + 1).trim() } ?: text
    }

    /** Hermes's marks for "nothing new" and "it failed" (`gateway/response_filters.py`, `cron/scheduler_turn_verdict.py`), in words, and what else was said. */
    fun result(text: String): Pair<String?, String> {
        val t = text.trim()
        return when {
            t.uppercase() in setOf("SILENT", "NO_REPLY", "NO REPLY") -> NOTHING to ""
            t.startsWith("[SILENT]", ignoreCase = true) -> NOTHING to t.substring("[SILENT]".length).trim()
            t.lineSequence().first().trim() == "[CRON_FAILURE]" -> FAILED to t.substringAfter('\n', "").trim()
            else -> null to t
        }
    }

    const val NOTHING = "Nothing to report."
    const val FAILED = "This run failed."
    const val NO_ANSWER = "This run ended without an answer."
}

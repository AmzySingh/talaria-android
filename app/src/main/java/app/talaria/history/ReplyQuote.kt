package app.talaria.history

/**
 * #55: a quote of the agent's own words at the start of a message, framed as Hermes frames a reply
 * (gateway/inbound_reply_context.py `reply_pointer`, own_message): `[Replying to your previous message: "…"]`, a blank line,
 * then what's asked. Hermes reads it as reference, not as the request (agent/context_compressor.py strips it from the
 * restated request), so a quoted "restart nginx" isn't taken as an order.
 */
object ReplyQuote {
    const val MAX = 2000
    private val POINTER = Regex("\\A\\[Replying to(?: your previous message)?: \"(.*?)\"\\]\\n\\n", RegexOption.DOT_MATCHES_ALL)

    /**
     * [draft] with [quote] at its start, in place of a quote already there; what was written stays after it. The quote is put on
     * one line: Hermes's pattern ends at the first `"]` and blank line, so one inside the quote would leave the rest of it read
     * as the request.
     */
    fun withQuote(draft: String, quote: String): String {
        // The agent's words may hold what a page or a file said: an `@` word in them mustn't be carried out when quoted back.
        val q = app.talaria.Share.defuse(quote.replace(Regex("\\s+"), " ").trim().let { if (it.length > MAX) StepOutput.clip(it, MAX - 1).trimEnd() + "…" else it }) // last: a cut can't make one again
        return "[Replying to your previous message: \"$q\"]\n\n" + split(draft).second
    }

    /** The quote at the start of [text] (null: none) and the rest. */
    fun split(text: String): Pair<String?, String> =
        POINTER.find(text)?.let { it.groupValues[1] to text.substring(it.range.last + 1) } ?: (null to text)
}

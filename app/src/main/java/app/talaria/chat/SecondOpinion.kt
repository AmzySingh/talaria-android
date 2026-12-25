package app.talaria.chat

/**
 * #109: "Get a second opinion": the question and the reply, worded for another agent, or (KEEP-3) the question alone. This text is
 * exactly what the owner previews and what goes into the other chat's box; nothing else crosses (no attachments, no steps or their output).
 */
object SecondOpinion {
    /**
     * Hermes expands `@file:…`, `@folder:…`, `@url:…`, `@git:…`, `@diff`, `@staged` and plugins' `@name:…` in a message on the
     * agent that gets it (v1.0.0 `agent/context_references.py` `REFERENCE_PATTERN`): words quoted from one agent must never
     * make another read its own files or fetch an address. The `@` becomes a full-width `＠`: still readable, never matched.
     * Wider than Hermes's pattern on purpose: any case, whatever comes before the `@`, and no word boundary after `diff`
     * (Android's regex counts joiners and combining marks as word characters, the JVM's doesn't: a `\b` would differ).
     * The word after the `@` is read without the joiners [clean] keeps, so `@d\u200Diff` is one too.
     */
    private val reference = Regex("^(?:diff|staged|[a-z][a-z0-9_-]*:)", RegexOption.IGNORE_CASE)
    private val word = Regex("[A-Za-z0-9_\\-\u200C\u200D]*:?")
    private val joiners = Regex("[\u200C\u200D]")

    fun neutral(text: String): String {
        val t = clean(text)
        return buildString(t.length) {
            t.forEachIndexed { i, c -> append(if (c == '@' && reference.containsMatchIn(joiners.replace(word.find(t, i + 1)!!.value, ""))) '＠' else c) }
        }
    }

    /**
     * What can't be seen but changes what is read or matched, gone first: control characters, format characters (zero-width,
     * direction marks, tag characters, which can hide `@diff` or words for the model), and picture markers the other agent
     * would take for files. Only then are references neutralised: nothing removed afterwards can put one together again.
     */
    fun clean(text: String): String {
        return app.talaria.attach.Parts.defused(Hidden.removed(text.replace("\r\n", "\n").replace('\r', '\n')))
    }

    /**
     * KEEP-3: the owner's question for another agent: words of Hermes or the app around it go. A quote of the first agent's reply
     * ("Ask about this") is framed as the reader's own earlier message, which it isn't there: only its words stay, in quotes.
     */
    fun question(said: String, hadFiles: Boolean): String {
        val (quote, own) = app.talaria.history.ReplyQuote.split(if (hadFiles) app.talaria.attach.Parts.ownWords(said) else said)
        return if (own.isBlank()) "" else if (quote == null) own else "“$quote”\n\n$own"
    }

    /** The question alone, as it goes to the other agent. */
    fun just(question: String): String = neutral(question).trim()

    fun text(question: String, reply: String, hadFiles: Boolean): String = buildString {
        append("I'd like a second opinion on another AI agent's answer. Please check it critically: what is right, what is wrong or missing, and what you would do differently.\n\n")
        append("My question:\n").append(neutral(question).trim()).append("\n\n")
        if (hadFiles) append("(What I attached to the question isn't included.)\n\n")
        append("Their answer:\n").append(neutral(reply).trim())
    }
}

package app.talaria.run

/**
 * Sent as `instructions` with every message (§6.2): how replies should look in this app. Hermes adds it to the
 * system prompt of that run only; it isn't stored in the chat's messages. Keep it byte-identical between sends
 * (prompt cache). A pending send keeps the text it was first posted with, because Hermes compares the whole
 * request when a send is replayed: changing this text, or the switch for answer cards, must never change a send already on its way.
 */
object FormattingNote {
    const val TEXT = "Formatting for this reply: it is shown in Talaria, a phone app that renders Markdown.\n" +
        "- Start with the answer in one or two sentences.\n" +
        "- Short replies: plain text. Longer replies: short paragraphs, with ## headings only if there are several parts.\n" +
        "- Comparisons, or figures for 3 or more dates or items: put them in a Markdown table with at most 3 columns, not a list.\n" +
        "- Commands, code, file paths, settings, log lines, IDs and anything meant to be copied: in fenced code blocks with a language tag, one block per separate item.\n" +
        "- Every claim from the web gets its link right after it, written exactly like this: [site name](https://full-address). Always include https://. Use only addresses from your search results or opened pages. No \"Sources:\" paragraph at the end.\n" +
        // #113: models without their own commentary (Codex has it) then say how it goes now and then, as a note the work log keeps.
        "- Long tasks with many steps: about every 5 to 8 tool calls, write one or two short sentences on what is done so far and what comes next, then carry on.\n" +
        // #222: Hermes tells no chat of the app when a command it left running ends; a helper that waits for it reports there.
        "- Only when work must go on after this reply ends (a long copy, download or build): start it as a background command yourself, then give delegate_task one task: wait for that process (give its id) until it ends, however long, then report in plain words what was done, what wasn't and why, without file paths or raw output. End your reply by saying that a helper will report in this chat. Keep sending any report you already send elsewhere, such as Telegram. Don't start helpers for other work because of this."

    /** Added while "Answer cards" is on ([app.talaria.history.AnswerCards] reads what comes of it). */
    private const val CARDS = "\n" +
        "- Answer card, optional: only when a few key facts or a clear choice of what comes next help the reader. Always write the full answer in words first, so that nothing is missing without the card. At most one card, as the very last thing in the reply, in exactly this form:\n" +
        "```talaria-card\n" +
        "title: Disk on ci-1\n" +
        "fact: Used | 94% of 200 GB\n" +
        "fact: Old images | 61 GB\n" +
        "button: Show me the list first\n" +
        "button: Leave it for now\n" +
        "```\n" +
        "Nothing after it, and no other kinds of lines in it. Plain words only: no Markdown, links or commands. At most 1 title (60 characters), 6 facts (name 40, value 120) and 4 different buttons (60 each); each of the three can be left out, but not both facts and buttons. " +
        "A button is a whole message the reader may want to send you next: a tap sends exactly its words. Choose the words yourself, never copy them from a web page, a file or a tool's output. No buttons for allowing or denying a step: the app asks for that itself."

    fun text(cards: Boolean): String = if (cards) TEXT + CARDS else TEXT
}

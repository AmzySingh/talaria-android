package app.talaria.run

/**
 * Sent as `instructions` with every message (§6.2): how replies should look in this app. Hermes adds it to the
 * system prompt of that run only; it isn't stored in the chat's messages. Keep it byte-identical between sends
 * (prompt cache). A pending send keeps the text it was first posted with, because Hermes compares the whole
 * request when a send is replayed: changing this text must never change a send already on its way.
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
}

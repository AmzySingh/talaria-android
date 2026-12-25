package app.talaria

import android.content.Intent

/**
 * Text another app shared, waiting for the owner to choose an agent. Empty: there was nothing that could be taken.
 * [collected] (1.11.1, #118): not another app's but picked from the owner's own Collected, with the ids of its photos.
 */
data class SharedText(val text: String, val cut: Boolean = false, val defused: Boolean = false, val files: List<String> = emptyList(), val collected: List<String>? = null) {
    val isEmpty get() = text.isEmpty() && files.isEmpty() && collected.isNullOrEmpty()
}

/**
 * "Share to Talaria". Any app on the phone can send this, so nothing in it is trusted: plain text only, capped, and it
 * never picks an agent or a chat, sends, or fetches anything. The owner does that.
 */
object Share {
    const val MAX = 20_000

    /** Null: not a share at all (or an old one, replayed by the recent-apps list). */
    fun read(intent: Intent?): SharedText? {
        if ((intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_SEND_MULTIPLE) || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val type = intent.type?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val files = files(intent)
        // Text only with what says it is text: next to a file it is a caption nobody asked for.
        val text = if (type == "text/plain" && files.isEmpty()) runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull().orEmpty() else ""
        return clean(text).copy(files = files)
    }

    /** Only their addresses: nothing is opened until the app is unlocked and the owner sees what was shared ([app.talaria.attach.Importer.look]). What they are is decided by their bytes ([app.talaria.attach.Reader]). */
    @Suppress("DEPRECATION")
    private fun files(intent: Intent): List<String> = runCatching {
        val all = if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM).orEmpty() else listOfNotNull(intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
        all.filter { it.scheme == "content" }.map { it.toString() }.filter { it.length <= 2_000 }.distinct().take(app.talaria.attach.Limits.ITEMS + 1)
    }.getOrDefault(emptyList())

    /**
     * Hermes carries out `@file:`, `@folder:`, `@git:`, `@url:`, `@diff`, `@staged` and plugin words like them anywhere in a message and adds
     * what it finds. Not in another app's words: a space after the @ ends that. An address (`a@b`) or a path before the @ isn't one to Hermes either.
     * Always the last change to the text: whatever came after could put such a word together again.
     */
    private val order = Regex("(?<![A-Za-z0-9_/])@(?=\\p{Cf}*(?:diff|staged)(?![A-Za-z0-9_])|\\p{Cf}*[A-Za-z][A-Za-z0-9_-]*:)")

    /** Someone else's words, made safe to send: no `@` word Hermes would carry out, no picture marker. */
    fun defuse(words: String): String = order.replace(app.talaria.attach.Parts.defused(words), "@ ")

    /** Without what can't be seen but changes what is read ([app.talaria.chat.Hidden]), so what the owner sends is what they read. */
    fun clean(raw: String): SharedText {
        val text = app.talaria.chat.Hidden.removed(raw.replace("\r\n", "\n")).trim()
        // Switching a command off adds a space, so the defused text can run past the cap. It is never cut after defusing
        // (review r2: cutting " @diffx" to " @diff" makes a command again): the original is cut shorter, by what it ran
        // over, and defused again, until it fits. Defusing stays the last change; never inside a pair of surrogates.
        var cap = MAX
        while (true) {
            val end = if (text.length <= cap) text.length else if (text[cap - 1].isHighSurrogate()) cap - 1 else cap
            val kept = text.take(end)
            val safe = defuse(kept)
            if (safe.length <= MAX) return SharedText(safe, cut = end < text.length, defused = safe != kept)
            cap = (end - (safe.length - MAX)).coerceAtLeast(1)
        }
    }
}

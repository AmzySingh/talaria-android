package app.talaria.chat

import app.talaria.links.WebAddress

/**
 * #159: where a chat was started, in plain words. [where] goes on from "still open", [from] from "this chat is"; [messaging]:
 * an app you message the agent in, where the next message starts a new chat once this one has ended (Hermes v1.0.0,
 * `gateway/session.py`).
 */
data class ChatSource(val name: String, val where: String, val messaging: Boolean = false, val from: String = "from " + where.removePrefix("in ").removePrefix("from ")) {
    companion object {
        /** Talaria's own, scheduled jobs (a list of their own), and what Hermes itself keeps out of its lists of chats. */
        val NOT_OTHER = setOf("api_server", "cron", "subagent", "kanban", "tool", "oneshot", "unknown")
        /** Asked for on every agent: chats started at its computer. Hermes files some of them under "local". */
        val AT_THE_COMPUTER = listOf("local", "cli", "tui", "desktop")

        private fun app(name: String) = ChatSource(name, "in $name", messaging = true)
        private val terminal = ChatSource("Terminal", "in the terminal")
        private val desktop = ChatSource("Desktop app", "in the desktop app")
        private val known = mapOf(
            "cron" to ChatSource("Scheduled job", "as a scheduled job"),
            "cli" to terminal, "tui" to terminal, "desktop" to desktop, "gui" to desktop,
            "local" to ChatSource("Desktop or terminal", "in the terminal or desktop app"),
            "acp" to ChatSource("Code editor", "in a code editor"),
            "dashboard" to ChatSource("Dashboard", "in the dashboard"),
            "browser" to ChatSource("Browser", "in the browser"), "hermes_browser" to ChatSource("Browser", "in the browser"),
            "webhook" to ChatSource("Webhook", "from a webhook"),
            "telegram" to app("Telegram"), "discord" to app("Discord"), "slack" to app("Slack"), "signal" to app("Signal"),
            "whatsapp" to app("WhatsApp"), "whatsapp_cloud" to app("WhatsApp"), "bluebubbles" to app("iMessage"),
            "mattermost" to app("Mattermost"), "matrix" to app("Matrix"),
            "sms" to ChatSource("Text messages", "in text messages", messaging = true), "email" to ChatSource("Email", "by email", messaging = true, from = "from email"),
        )

        /** One of the chats "Other Hermes chats" shows, by its source as the agent names it. */
        fun isOther(id: String?) = !id.isNullOrBlank() && id.lowercase() !in NOT_OTHER

        /** One the app doesn't know is shown as the agent names it. */
        fun of(id: String?): ChatSource = known[id?.lowercase()]
            ?: WebAddress.plain(id.orEmpty(), 40).ifBlank { "another app" }.let { ChatSource(it, "in $it") }
    }
}

package app.talaria.run

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Why a task failed, as far as Hermes's own words tell (§7.11, tried on a real Hermes). */
enum class Why { Limit, PerMinute, Throttled, Credit, SignIn, BadKey, Plan, Gone, Refused, Compressing, TooLong, CutOff, Down, Restarted, Empty, Unknown }

object Failure {
    /** First match wins. The texts are the provider's or Hermes's and may change: no match is never an error, just [Why.Unknown]. */
    private val shapes: List<Pair<Why, Regex>> = listOf(
        Why.Restarted to "gateway shutdown|shutting down",
        // An allowance by the week, day, hour or session is a limit too, whatever status came with it.
        Why.Limit to "usage[ _]limit|quota exhausted|\\b(weekly|daily|hourly|monthly|session)[ _-]?(usage[ _-]?)?(limit|cap|quota)(?![a-z])|per[-_ /]?day(?=per|\\b)|\\b(rpd|tpd)\\b|monthly limit",
        Why.Plan to "plan does not include|not supported when using|http 403",
        Why.Credit to "http 402|insufficient[ _](credits|quota)|exceeded your current quota|out of credit|billing or credits",
        Why.SignIn to "missing access_token|no \\w+ credentials stored|authentication token (has expired|has been invalidated)|token (is|has) expired|rejected your sign-in|sign in again|use /login",
        // "Wait a minute" only when it says per minute or rate; a bare 429 or "too many requests" says no more than refusing.
        Why.PerMinute to "\\brate[-_ ]limit(?![a-z])|\\bper[-_ /]?min(ute)?\\b|\\b(rpm|tpm)\\b",
        Why.Throttled to "too many requests|http 429|\\b429\\b|\\bquota\\b",
        Why.BadKey to "http 401|incorrect api key|invalid api key|rejected your api key",
        Why.Refused to "content_policy|safety filter",
        Why.TooLong to "context compression (failed|is temporarily paused)|(unable|failed) to compress context",
        Why.Compressing to "\\bcompression (is )?(already )?(in progress|running)\\b|\\bconcurrent compression\\b",
        Why.TooLong to "grown too long|too long for|context (length|window)|maximum context|context compression",
        Why.Gone to "http 404|does not exist or you do not have access|model .{0,80}isn't available",
        Why.CutOff to "response remained truncated|peer closed connection|incomplete chunked|stream (ended|closed) early",
        Why.Down to "http 5\\d\\d|overloaded|connection error|can't reach the model|invalid api response|timed? ?out|didn't respond|service unavailable",
    ).map { (w, r) -> w to Regex(r, RegexOption.IGNORE_CASE) }

    /** "retry after 319581s": how long until it can be used again, in seconds, as the provider or Hermes said. */
    fun retryAfterS(text: String?): Long? = text?.let { Regex("(?i)retry after (\\d{1,9})\\s*s\\b").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    /** The provider route an error names, as Hermes's slug ("Codex provider …" → openai-codex). Null if none is named. */
    fun route(text: String?): String? = if (text != null && Regex("(?i)\\bcodex provider\\b|\\bopenai-codex\\b").containsMatchIn(text)) "openai-codex" else null

    /** The provider an error names, as the owner knows it. */
    fun named(text: String?): String? = when (route(text)) { "openai-codex" -> "ChatGPT"; else -> null }

    fun why(text: String?): Why = if (text.isNullOrBlank()) Why.Unknown else text.take(4_000).let { t -> shapes.firstOrNull { (_, r) -> r.containsMatchIn(t) }?.first ?: Why.Unknown }

    /**
     * One plain line from a text the agent or the provider wrote: no addresses, paths, keys, ids or markup, and short.
     * Null if nothing readable is left.
     */
    /** Looks like a key or a password, not a word: a digit, a capital inside a word with small letters too (not all capitals), or a symbol in it (an end stop, a hyphen don't count). */
    private fun secretLike(raw: String) = raw.trimEnd('.', '!', '?', ':').let { v -> v.any(Char::isDigit) || (v.drop(1).any(Char::isUpperCase) && v.any(Char::isLowerCase)) || v.any { !it.isLetter() && it != '-' && it != '\'' } }

    fun plain(text: String?): String? {
        val line = text?.take(2_000)?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: return null
        val s = line
            // First: an invisible mark can't join a key to its name, nor a tab hide it from the rules below.
            .replace(Regex("\\p{Cf}"), "").replace(Regex("\\p{Cntrl}"), " ")
            .replace(Regex("(?i)\\b[a-z][a-z0-9+.-]*://\\S+"), "…")
            .replace(Regex("[\\w.+-]+@[\\w-]+\\.[\\w.-]+"), "…")
            .replace(Regex("(?<![\\w.])(~|\\.{0,2})?/[\\w.@-]+(/[\\w.@-]*)+"), "…").replace(Regex("[A-Za-z]:\\\\\\S+"), "…")
            .replace(Regex("(?i)\\[?(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}\\]?(?::\\d{2,5})?"), "…") // IPv6, Tailscale's too
            .replace(Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b"), "…")
            .replace(Regex("\\b[A-Za-z][\\w-]*:\\d{2,5}\\b"), "…") // host:port, a bare name too (homelab:11434)
            .replace(Regex("\\b[\\w-]+(\\.[\\w-]+)+(:\\d+)?\\b")) { if (it.value.any(Char::isLetter) && it.value.substringAfterLast('.').length >= 2 && !it.value.first().isDigit() && it.value.lowercase().substringBefore(':').substringAfterLast('.').let { end -> end.length in 2..24 && end.all(Char::isLetter) }) "…" else it.value }
            // Basic or Bearer and a credential, with or without the header's name: first, so no rule below takes "Bearer" for the value
            .replace(Regex("(?i)\\b(?:basic|bearer)\\s+([A-Za-z0-9+/=._-]{4,})")) { m -> if (secretLike(m.groupValues[1]) || '=' in m.groupValues[1]) "…" else m.value }
            // a password's words after : or =, however short or plain, up to the end of the clause or sentence (pwd=tiger, passphrase: open sesame): before the rule below, which would take only the first word
            .replace(Regex("(?i)(?<![a-z0-9])(?:[a-z0-9]+[_-])*(?:password|passwd|pwd|passphrase)[\"']?\\s*[:=]\\s*[^,;)]+?(?=[,;)]|\\.\\s|\\.?$)"), "…")
            // keys and tokens: key=…, "token": "…", Bearer …, and the known prefixes, with or without a word before them
            .replace(Regex("(?i)(?<![a-z0-9])(?:[a-z0-9]+[_-])*(?:api[_-]?key|key|token|secret|password|passwd|bearer|authorization|sk|pk|ghp|xox[a-z])[\"']?(?:(?:\\s+(?:provided|given|used|ending|in|is|was|wrong|invalid|rejected|not|valid)){1,3}\\s*[:=]|[-_ :=]+)\\s*[\"']?(?:(?:bearer|basic)\\s+)?[\\w*./+=-]{6,}[\"']?"), "…")
            // "password is hunter2": a value straight after is/was, if it looks like one (a digit, a capital inside, a symbol): "is disabled" stays
            .replace(Regex("(?i)(?<![a-z0-9])(?:[a-z0-9]+[_-])*(?:api[_-]?key|key|token|secret|password|passwd|passphrase)\\s+(?:is|was)\\s+[\"']?([^\\s\"',;)]{4,})[\"']?")) { m -> if (secretLike(m.groupValues[1])) "…" else m.value }
            // any other key's value after = (token=abc12), or a short one after : if it looks like one (the rule above already takes 6+ characters)
            .replace(Regex("(?i)(?<![a-z0-9])(?:[a-z0-9]+[_-])*(?:api[_-]?key|key|token|secret|cookie|credentials?|auth|pass)[\"']?\\s*([:=])\\s*[\"']?([^\\s\"',;)]+)[\"']?")) { m -> if (m.groupValues[1] == "=" || secretLike(m.groupValues[2])) "…" else m.value }
            .replace(Regex("\\b(?:sk|pk|rk|xai|gsk|nvapi|hf|ghp|gho|ghs|ghu|github_pat|glpat|AIza|xox[a-z])[-_]?[\\w*.-]{8,}"), "…")
            .replace(Regex("[A-Za-z0-9_*.+/=-]{20,}")) { if (it.value.any { c -> c.isDigit() || c == '*' }) "…" else it.value }
            .replace(Regex("\\b[A-Za-z0-9_-]*\\d[A-Za-z0-9_-]*\\b")) { if (it.value.length >= 16) "…" else it.value }
            .replace(Regex("[*_`#<>{}\\[\\]]"), "")
            .replace(Regex("(?i)^(error code:?|http) ?\\d{3}:? ?-? ?"), "").replace(Regex("\\s*\\(\\d{3}\\)"), "").replace(Regex("\\s+"), " ").trim()
        if (s.count(Char::isLetter) < 4) return null
        return if (s.length > 140) app.talaria.history.StepOutput.clip(s, 139).trimEnd() + "…" else s
    }


    /** A reset time in the phone's timezone: "today 14:47", "Sat 5 Dec, 14:47". */
    fun moment(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val at = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()).format(t)
        return when (t.toLocalDate()) {
            today -> "today $at"
            today.plusDays(1) -> "tomorrow $at"
            else -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(t) + ", " + at
        }
    }
}

/** A limit the agent reports for a provider. [resetsAtMs] only if the provider itself gave a time that is still to come. */
data class ModelLimit(val provider: String, val resetsAtMs: Long?, /** As it came, to tell a new one from one that was there before. */ val raw: String)

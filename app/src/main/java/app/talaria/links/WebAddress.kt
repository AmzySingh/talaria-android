package app.talaria.links

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A web address that may be opened: http or https, no user name or password in it. [url] is the parsed form,
 * so the site shown is always the site opened, however the text was written.
 */
class WebAddress private constructor(val url: String, val site: String, val key: String) {
    /** The label says no more than which site it is ("wccftech", "[1]", "source"), so the site alone can stand for it. */
    fun isNamedBy(label: String): Boolean {
        val l = plain(label, 600).lowercase().removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
        return l.isEmpty() || l == site || l == site.substringBeforeLast('.') || l == site.substringBefore('.') && site.count { it == '.' } == 1 ||
            NUMBER_OR_WORD.matches(l) || l.startsWith("$site/")
    }

    /** A site on the public web, as far as its name tells: not an address number, a home network or a tailnet. */
    val isPublicSite: Boolean get() = ':' !in site && '.' in site && site.any { it.isLetter() } && PRIVATE.none { site.endsWith(it) }

    /** For a page whose title isn't known: the site and path as they are. */
    val shown: String get() = plain(url.substringAfter("://").removePrefix("www.").substringBefore('?').substringBefore('#').trimEnd('/'), 120)

    override fun equals(other: Any?) = other is WebAddress && other.url == url
    override fun hashCode() = url.hashCode()
    override fun toString() = url

    companion object {
        fun parse(raw: String): WebAddress? {
            if (raw.length > 4096 || raw.any { it.isWhitespace() || it.isISOControl() || it in INVISIBLE }) return null
            if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
            if (raw.substringAfter("://").firstOrNull()?.let { it.isLetterOrDigit() || it == '[' } != true) return null // OkHttp would skip extra slashes
            if ('\\' in raw.takeWhile { it !in "?#" }) return null // it would be read as "/": another page than the one written
            val u = raw.toHttpUrlOrNull() ?: return null
            // "https://bank.com@evil.com/" goes to evil.com: nobody writes that honestly.
            if (u.username.isNotEmpty() || u.password.isNotEmpty() || raw.substringAfter("://").takeWhile { it !in "/?#" }.contains('@')) return null
            return WebAddress(u.toString(), site(u), key(u))
        }

        /** The host as it is (internationalised names in their xn-- form), with any unusual port. */
        private fun site(u: HttpUrl): String = (if (u.host.startsWith("www.") && u.host.length > 4 && u.host[4] != '.') u.host.drop(4) else u.host).let { if (u.port != HttpUrl.defaultPort(u.scheme)) "$it:${u.port}" else it }

        /** For matching only: ignores http/https, www, a trailing slash, the fragment and tracking parts. */
        private fun key(u: HttpUrl): String {
            // As encoded, so "x=a%26y%3Db" and "x=a&y=b" (or "x" and "x=") stay different pages.
            val q = u.encodedQuery?.split('&').orEmpty()
                .filterNot { p -> p.substringBefore('=').lowercase().let { it.startsWith("utm_") || it in TRACKING } }
                .sortedBy { it.substringBefore('=') }.joinToString("&")
            return site(u) + u.encodedPath.trimEnd('/') + if (q.isEmpty()) "" else "?$q"
        }

        private val NUMBER_OR_WORD = Regex("\\[?\\d{1,3}]?|source|link|here|site")
        private val PRIVATE = listOf(".local", ".lan", ".home", ".internal", ".localhost", ".arpa", ".ts.net", ".test", ".invalid", ".onion")
        private val TRACKING = setOf("gclid", "fbclid", "msclkid", "dclid", "igshid", "mc_cid", "mc_eid", "yclid", "ref_src", "srsltid")
        /** Letters and symbols that draw nothing (Hangul fillers, the blank Braille pattern): text that looks empty. */
        private fun blankLetter(c: Int) = c == 0x115F || c == 0x1160 || c == 0x3164 || c == 0xFFA0 || c == 0x2800
        /** Direction and zero-width characters that can make text look like something it isn't. */
        const val INVISIBLE = "\u200B\u200C\u200D\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2060\u2061\u2062\u2063\u2066\u2067\u2068\u2069\uFEFF\u061C\u00AD"

        /**
         * Outside text (page titles, link labels, an approval's explanation) as one plain, bounded line: every format
         * character (direction, zero-width, tags) and letter that draws nothing goes, every run of spaces, line breaks and
         * controls is one space. One pass that stops past [max], and past a bounded number of characters read, so a huge
         * field costs little. Nothing visible read: nothing, not a lone "…".
         */
        fun plain(s: String, max: Int = 200): String {
            val out = StringBuilder(minOf(s.length, max.coerceAtMost(4096)) + 1)
            val readable = minOf(s.length.toLong(), max.toLong() * 8 + 1024).toInt()
            var space = false
            var i = 0
            while (i < readable && out.length <= max) {
                val c = s.codePointAt(i); i += Character.charCount(c)
                when {
                    Character.getType(c) == Character.FORMAT.toInt() || blankLetter(c) -> Unit
                    Character.isISOControl(c) || Character.isWhitespace(c) || Character.isSpaceChar(c) -> space = out.isNotEmpty()
                    else -> { if (space) { out.append(' '); space = false }; out.appendCodePoint(c) }
                }
            }
            val cut = out.length > max || i < s.length // more was there than was read
            return if (!cut || out.isEmpty()) out.toString() else app.talaria.history.StepOutput.clip(out.toString(), (max - 1).coerceAtMost(out.length)) + "…"
        }

        /** A long site keeps its end: that is the part that says whose it is ("…paypal.com.evil.example"). */
        fun shortSite(site: String, max: Int = 32): String = if (site.length <= max) site else "…" + site.takeLast(max - 1)
    }
}

/** A page one of the turn's web steps returned. */
data class Page(val address: WebAddress, val title: String?)

/** The pages a turn's steps returned, looked up by address. */
class Pages(list: List<Page> = emptyList()) {
    private val byKey = LinkedHashMap<String, Page>().apply { list.forEach { p -> val old = get(p.address.key); if (old == null || (old.title == null && p.title != null)) put(p.address.key, p) } }
    fun find(a: WebAddress): Page? = byKey[a.key]
    val isEmpty: Boolean get() = byKey.isEmpty()

    /** An address written without https://, if a step returned exactly that page. Opens what the step returned. */
    fun findBare(text: String): Page? = WebAddress.parse("https://$text")?.let { find(it) }

    override fun equals(other: Any?) = other is Pages && other.byKey == byKey
    override fun hashCode() = byKey.hashCode()

    companion object { val None = Pages() }
}

object Addresses {
    /** Cuts an address found in running text where the sentence goes on: closing punctuation, unmatched brackets. */
    fun trimEnd(s: String): String {
        // Counted once and walked back with an index: the text is the agent's and can be very long.
        var round = 0; var square = 0
        for (c in s) when (c) { '(' -> round++; ')' -> round--; '[' -> square++; ']' -> square-- }
        var end = s.length
        while (end > 0) {
            val c = s[end - 1]
            when {
                c in ".,;:!?'\"*_~…”’»" -> end--
                c == ')' && round < 0 -> { round++; end-- }
                c == ']' && square < 0 -> { square++; end-- }
                else -> break
            }
            if (end > 0 && s[end - 1] == '\\') end-- // an escaped mark goes whole
        }
        return s.substring(0, end)
    }

    /** Shortened with dots: the rest isn't known, so it must never be opened. */
    fun elided(s: String) = s.contains('…') || s.contains("...")

    /** An escaped mark in an address ("my\_page") and what follows it. Possessive: a repeated group on a long text could else overflow the stack. */
    private const val ESCAPED = "(?:\\\\[!#\\$%&'()*+,\\-./:;=?@\\[\\]^_\\{\\}~][^\\s<>\"`|\\\\]*+)*+"
    val full = Regex("https?://[^\\s<>\"`|\\\\]+$ESCAPED", RegexOption.IGNORE_CASE)
    val bare = Regex("(?<![\\w@/\\\\.:~+=&%#?-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.){1,8}[A-Za-z]{2,24}(?::\\d{2,5})?/[^\\s<>\"`|\\\\]*$ESCAPED")

    /**
     * A bare address that no step returned is opened only if it can hardly be anything else: a lower-case site
     * under a well-known ending, then a path. Never file names, package names, container images or versions.
     */
    fun clearlyWeb(text: String): WebAddress? {
        val host = text.substringBefore('/')
        val path = text.substringAfter('/', "")
        if (elided(text) || host != host.lowercase() || ':' in host || path.isEmpty() || !path.first().isLetterOrDigit() && path.first() !in "@~") return null
        val labels = host.split('.')
        if (labels.last() !in WEB_ENDINGS || labels.first() in REVERSED || labels[labels.size - 2].length < 2) return null
        if (host in IMAGE_HOSTS || labels.first() in setOf("registry", "docker") || Regex(":[\\w.-]+$").containsMatchIn(path) || "@sha256" in path) return null
        return WebAddress.parse("https://$text")
    }

    private val WEB_ENDINGS = ("com org net edu gov mil int info biz io dev eu uk de fr es it nl be ch at se no dk fi pt ie cz gr hu ro bg hr sk si lt lv ee lu is " +
        "ca us mx br ar cl co jp kr cn tw hk sg in au nz za ru ua tr il ae tv me news tech blog site online store wiki ai").split(' ').toSet()
    /** "com.example.app/Main" is a package, not a site. */
    private val REVERSED = setOf("com", "org", "net", "io", "dev", "app", "edu", "gov", "androidx", "kotlin", "java")
    private val IMAGE_HOSTS = setOf("docker.io", "ghcr.io", "quay.io", "gcr.io", "lscr.io", "mcr.microsoft.com", "public.ecr.aws", "k8s.gcr.io")
}

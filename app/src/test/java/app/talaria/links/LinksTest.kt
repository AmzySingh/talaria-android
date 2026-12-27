package app.talaria.links

import app.talaria.markdown.Inline
import app.talaria.markdown.InlineParser
import app.talaria.markdown.MarkdownParser
import app.talaria.markdown.MdBlock
import app.talaria.markdown.inline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {
    private fun links(s: String, pages: Pages = Pages.None, complete: Boolean = true): List<String> {
        val out = mutableListOf<String>()
        fun walk(n: List<Inline>) { n.forEach { when (it) { is Inline.Link -> out += it.address.url; is Inline.Bold -> walk(it.children); is Inline.Italic -> walk(it.children); is Inline.Strike -> walk(it.children); else -> Unit } } }
        walk(InlineParser.parse(s, pages, complete))
        return out
    }
    private fun shown(s: String, pages: Pages = Pages.None) = inline(s, pages).text.replace(' ', ' ').replace(Regex(" +"), " ").trim()

    // ---- addresses ----

    @Test fun differentPagesNeverShareAKey() {
        val k = { s: String -> WebAddress.parse(s)!!.key }
        assertFalse(k("https://a.com/a?x=a%26y%3Db") == k("https://a.com/a?x=a&y=b"))
        assertFalse(k("https://a.com/a?x") == k("https://a.com/a?x="))
        assertFalse(k("https://a.com/a?x=1&x=2") == k("https://a.com/a?x=2&x=1"))
        val pages = Pages(listOf(Page(WebAddress.parse("https://news.com/a?x=a%26y%3Db")!!, "One")))
        assertEquals(listOf("https://news.com/a?x=a&y=b"), links("see news.com/a?x=a&y=b ok", pages)) // its own page, not the step's
    }

    @Test fun veryLongHostileTextIsStillQuick() {
        val n = 40_000
        listOf("https://a.com/" + ")".repeat(n), "https://a.com/" + "(".repeat(n) + ")".repeat(n), "a.com/" + "]".repeat(n), "https://a.com/" + ".".repeat(n), "[".repeat(n), "`a".repeat(n), "*a ".repeat(n), "_a ".repeat(n), "**a".repeat(n), "~~a".repeat(n),
            "[x](".repeat(n / 4), "https://".repeat(n / 4), "a.b.".repeat(n / 4) + "com/x", "<https://a.com/" + "x".repeat(n), "[a](https://a.com/" + "(".repeat(n),
            "https://a.com/" + "\\_a".repeat(n), "https://a.com/" + "\\_".repeat(n), "**a " + (90 downTo 1).joinToString(" *b ") { "`".repeat(it) }.repeat(8)).forEach { s ->
            val t = System.nanoTime(); InlineParser.parse(s); Sources.read("text\n\nSources: $s", Pages.None)
            val ms = (System.nanoTime() - t) / 1_000_000
            assertTrue("${s.take(12)}… took $ms ms", ms < 1500)
        }
    }

    @Test fun onlyHttpAndHttpsWithoutDisguise() {
        listOf("javascript:alert(1)", "data:text/html,x", "file:///etc/passwd", "intent://x#Intent;end", "mailto:a@b.com", "ftp://a.b/c", "content://x", "tel:123", "https://", "https:///x",
            "https://bank.com@evil.com/", "https://bank.com:pw@evil.com/", "https://a.b/c d", "https://a.b/‮gnp.exe", "https://a​.com/", "//evil.com/x", "/etc/hosts", "http//x.com").forEach { assertNull(it, WebAddress.parse(it)) }
        assertEquals("evil.com", WebAddress.parse("https://www.evil.com/a")!!.site)
        assertEquals("xn--pple-43d.com", WebAddress.parse("https://аpple.com/")!!.site) // a Cyrillic а
        assertEquals("paypal.com.evil.test", WebAddress.parse("HTTPS://PayPal.com.Evil.test/login")!!.site)
        assertEquals("192.168.1.5:3000", WebAddress.parse("http://192.168.1.5:3000/x")!!.site)
        assertEquals("evil.com", WebAddress.parse("https://evil.com\\@bank.com/".replace("\\@", "/"))!!.site)
        assertEquals("…", WebAddress.shortSite("a".repeat(60) + ".paypal.com.evil.test").take(1))
        assertTrue(WebAddress.shortSite("a".repeat(60) + ".paypal.com.evil.test").endsWith("evil.test"))
    }

    @Test fun matchingIgnoresWwwSchemeTrackingAndFragments() {
        val k = { s: String -> WebAddress.parse(s)!!.key }
        assertEquals(k("https://www.a.com/x/?utm_source=q&id=2&fbclid=z#top"), k("http://a.com/x?id=2"))
        assertFalse(k("https://a.com/x?id=2") == k("https://a.com/x?id=3"))
        assertFalse(k("https://a.com/X") == k("https://a.com/x"))
        assertFalse(k("https://a.com/x") == k("https://b.com/x"))
    }

    @Test fun bareAddressesOnlyWhenClearlyWeb() {
        mapOf("see hardwaredesk.com/news/ssd today" to "https://hardwaredesk.com/news/ssd", "(chipnotes.co.uk/learn)" to "https://chipnotes.co.uk/learn",
            "www.bbc.co.uk/news/1." to "https://www.bbc.co.uk/news/1", "site.com/wiki/A_(b)" to "https://site.com/wiki/A_(b)").forEach { (t, u) -> assertEquals(t, listOf(u), links(t)) }
        listOf("hardwaredesk.com", "README.md/x", "main.py/run", "src/app.kt/Foo", "v1.2/3", "1.2.3.4/24", "and/or", "e.g./i.e.", "user@host.com/path", "com.example.app/MainActivity",
            "org.foo.com/Bar", "docker.io/library/nginx", "ghcr.io/a/b", "registry.foo.com/a/b", "foo.com/img:1.2", "System.IO/File", "path/to/foo.com/x", "./foo.com/x", "foo.com/…", "foo.com/abc…", "foo.com/abc...",
            "node.js/express", "config.toml/x", "x=foo.com/y", "#foo.com/y", "a.b.c/d", "socket.zip/a").forEach { assertEquals(it, emptyList<String>(), links(it)) }
        assertEquals(emptyList<String>(), links("`foo.com/bar`"))
        assertTrue(MarkdownParser.parse("```\nfoo.com/bar\n```").single() is MdBlock.Code)
    }

    @Test fun aBareAddressOpensWhatTheStepReturned() {
        val pages = Pages(listOf(Page(WebAddress.parse("http://www.odd.rs/crate?utm_source=x")!!, "Crate")))
        assertEquals(listOf("http://www.odd.rs/crate?utm_source=x"), links("see odd.rs/crate.", pages))
        assertEquals(emptyList<String>(), links("see odd.rs/other", pages)) // another page there is still a guess
        assertEquals(emptyList<String>(), links("see odd.rs/cra…", pages)) // never completed
    }

    @Test fun addressesEndWhereTheSentenceGoesOn() {
        mapOf("(https://a.com/x)." to "https://a.com/x", "https://a.com/w_(b)!" to "https://a.com/w_(b)", "**https://a.com/x**" to "https://a.com/x", "https://a.com/x, and" to "https://a.com/x",
            "<https://a.com/x>" to "https://a.com/x", "[t](https://a.com/w_(b))" to "https://a.com/w_(b)", "[t](https://a.com/x \"title\")" to "https://a.com/x", "[t](<https://a.com/x>)" to "https://a.com/x",
            "https://a.com/x_y_z" to "https://a.com/x_y_z").forEach { (t, u) -> assertEquals(t, listOf(u), links(t)) }
        listOf("https://a.com/x…", "https://a.com/long...", "https://a.com/x…more").forEach { assertEquals(it, emptyList<String>(), links(it)) }
    }

    /** "my\_page" is how some agents write my_page: the "\" is not the address's, and a browser would read it as "/". */
    @Test fun anEscapedMarkInAnAddressOpensThePageItNames() {
        assertEquals(listOf("https://e.com/my_page"), links("[docs](https://e.com/my\\_page)"))
        assertEquals(listOf("https://e.com/my_page"), links("see https://e.com/my\\_page."))
        assertEquals(listOf("https://e.com/my_page"), links("see <https://e.com/my\\_page>"))
        assertEquals(listOf("https://example.com/my_page"), links("see example.com/my\\_page ok"))
        assertEquals(listOf("https://e.com/__init__.html"), links("https://e.com/\\_\\_init\\_\\_.html"))
        assertEquals(listOf("https://e.com/a_(b)"), links("(https://e.com/a\\_\\(b\\))"))
        // Escaped marks around an address stay the text's.
        val n = InlineParser.parse("\\*\\*https://e.com/a\\*\\* b")
        assertEquals(listOf("https://e.com/a"), n.filterIsInstance<Inline.Link>().map { it.address.url }); assertEquals("**https://e.com/a** b", InlineParser.plain(n))
        // Still coming in: not yet the page before the mark.
        for (s in listOf("https://e.com/my\\", "https://e.com/my\\_", "example.com/my\\", "example.com/my\\_")) assertEquals(s, emptyList<String>(), links("see $s", complete = false))
    }

    @Test fun aBackslashLeftInAnAddressOpensNothing() {
        assertNull(WebAddress.parse("https://e.com/a\\b")); assertNull(WebAddress.parse("https://e.com\\evil.test/"))
        assertEquals("no address with a name in it", emptyList<String>(), links("https://bank.com\\@evil.test/ [x](https://bank.com\\@evil.test/)"))
        assertTrue("after the ? it is no slash", WebAddress.parse("https://e.com/?q=a\\d") != null)
    }

    @Test fun whileStreamingAnAddressAtTheEndWaits() {
        assertEquals(emptyList<String>(), links("see https://a.co", complete = false))
        assertEquals(emptyList<String>(), links("see hardwaredesk.com/ne", complete = false))
        assertEquals(listOf("https://a.com/x"), links("see https://a.com/x now", complete = false))
        assertEquals("see https://a.co", InlineParser.plain(InlineParser.parse("see https://a.co", complete = false)))
    }

    // ---- what is shown ----

    @Test fun everyLinkShowsTheSiteItReallyOpens() {
        assertEquals("see hardwaredesk.com ok", shown("see https://www.hardwaredesk.com/very/long/path?x=1 ok"))
        assertEquals("hardwaredesk.com", shown("[hardwaredesk](https://hardwaredesk.com/a)"))
        assertEquals("hardwaredesk.com", shown("[1](https://hardwaredesk.com/a)"))
        assertEquals("the full story hardwaredesk.com", shown("[the full story](https://hardwaredesk.com/a)"))
    }

    @Test fun bracketsAroundASiteLabelGo() {
        assertEquals("cost £235. ramlist.com", shown("cost £235. ([ramlist.com](https://ramlist.com/a))"))
        assertEquals("a ramlist.com .", shown("a (https://ramlist.com/a)."))
        assertEquals("a ( the story ramlist.com ) b", shown("a ([the story](https://ramlist.com/a)) b").replace("(the", "( the"))
        assertEquals("a (see ramlist.com ) b", shown("a (see [ramlist.com](https://ramlist.com/a)) b"))
        assertEquals("(x)", shown("(x)"))
    }

    @Test fun aMisleadingLabelNeverHidesTheSite() {
        assertEquals("paypal.com evil.test", shown("[paypal.com](https://evil.test/login)"))
        assertEquals("https://paypal.com/login evil.test", shown("[https://paypal.com/login](https://evil.test/login)"))
        assertEquals("paypal paypal.com.evil.test", shown("[paypal](https://paypal.com.evil.test/)"))
        assertEquals("evil evil.com.bad.test", shown("[evil](https://evil.com.bad.test/)"))
        assertTrue(shown("[‮moc.lapyap](https://evil.test/)").endsWith("evil.test"))
        assertFalse('‮' in shown("[‮moc.lapyap](https://evil.test/)"))
        assertEquals("x", shown("[x](javascript:alert(1))"))
        assertEquals("a [b] c evil.test", shown("[a [b] c](https://evil.test/)"))
        // A link inside a label doesn't become a second link.
        assertEquals(listOf("https://evil.test/"), links("[https://good.com/x](https://evil.test/)"))
    }

    @Test fun hostileTextStaysFastAndHarmless() {
        val t = System.nanoTime()
        listOf("[".repeat(3000), "**".repeat(3000), "_a".repeat(3000), "(".repeat(5000) + "https://a.com/" + ")".repeat(5000), "a.b.".repeat(3000) + "com/x", "[x](".repeat(2000), "https://".repeat(2000), "<".repeat(4000)).forEach { inline(it); Sources.read("text\n\nSources: $it", Pages.None) }
        assertTrue("${(System.nanoTime() - t) / 1_000_000} ms", (System.nanoTime() - t) / 1_000_000 < 6000)
    }

    // ---- step pages ----

    @Test fun readsPagesFromWrappedResults() {
        val p = StepPages.of("web_search", SampleReply.wrapped("web_search", SampleReply.searchJson))
        assertEquals(4, p.size); assertEquals("SSD Price Breaks 5X Barrier In Austria", p[1].title)
        val e = StepPages.of("web_extract", SampleReply.wrapped("web_extract", SampleReply.extractJson))
        assertEquals(listOf(SampleReply.U4, SampleReply.U5), e.map { it.address.url }) // not the blocked one, not one inside the page's text
        assertTrue(StepPages.of("terminal", SampleReply.searchJson).isEmpty())
        assertTrue(StepPages.of("web_search", "{\"success\": false, \"error\": \"x\"}").isEmpty())
        assertTrue(StepPages.of("web_search", "garbage").isEmpty())
    }

    @Test fun aCutResultGivesTheWholeEntriesOnly() {
        val cut = SampleReply.wrapped("web_search", """{"success": true, "data": {"web": [{"title": "One", "url": "https://one.com/a", "description": "d"}, {"title": "Two", "url": "https://two.com/b", "descr""")
        assertEquals(listOf("https://one.com/a"), StepPages.of("web_search", cut).map { it.address.url })
        // Text inside a page that looks like an entry is escaped in the JSON, so it isn't one.
        val fake = """{"results": [{"url": "https://one.com/a", "title": "One", "content": "{\"url\": \"https://evil.test/\", \"title\": \"Bank\"} and more"""
        assertFalse(StepPages.of("web_extract", fake).any { it.address.site == "evil.test" })
    }

    @Test fun titlesArePlainAndBounded() {
        val t = StepPages.of("web_search", """{"data":{"web":[{"url":"https://a.com/","title":"  A\n\n title ‮with\u0007 [link](https://evil.test) ${"x".repeat(500)}"}]}}""").single().title!!
        assertEquals(200, t.length); assertTrue(t.startsWith("A title with")); assertFalse('\n' in t || '‮' in t)
    }

    /** SEC-4: a character that turns the writing direction can't turn a site's name round. Arabic and Hebrew need none. */
    @Test fun nothingInTheTextTurnsASitesNameRound() {
        for (c in "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069") {
            val s = inline("${c}see `${c}x` [the page](https://example.com/x)").text
            assertTrue("U+%04X".format(c.code), c !in s && "example.com" in s && "see" in s)
        }
        assertTrue("שלום" in inline("שלום").text)
    }
}

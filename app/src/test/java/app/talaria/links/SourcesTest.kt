package app.talaria.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {
    private val none = Pages.None
    private fun untouched(reply: String, pages: Pages = none) { val c = Sources.read(reply, pages); assertEquals(reply, c.text); assertTrue(c.unlinked.isEmpty()) }

    @Test fun theSampleReplysSourcesBecomeASheet() {
        val c = Sources.read(SampleReply.REPLY, SampleReply.pages)
        assertEquals(SampleReply.BODY, c.text)
        assertEquals(listOf(SampleReply.U1, SampleReply.U2, SampleReply.U3, SampleReply.U4, SampleReply.U5), c.sources.map { it.address.url }) // what the steps returned, uncited page left out
        assertEquals("SSD Prices Are Now Twice As High: 1 & 2 TB Hit A Record", c.sources[0].title)
        assertEquals("HardwareDesk (Nov 5 & Nov 16, 2026)", c.sources[0].note) // the reply's own words aren't lost
        assertEquals(listOf("TechForum", "Reddit"), c.unlinked)
    }

    @Test fun withoutTheStepsPagesClearAddressesStillRead() {
        val c = Sources.read(SampleReply.REPLY, none)
        assertEquals(SampleReply.BODY, c.text)
        assertEquals(5, c.sources.size)
        assertEquals("https://hardwaredesk.com/ssd-prices-twice-as-high-1tb-2tb-hit-record/", c.sources[0].address.url)
        assertEquals("Notebookpress (Nov 6, 2025)", c.sources[2].title)
    }

    @Test fun aShortenedAddressIsNeverCompletedOrOpened() {
        val c = Sources.read("Answer.\n\nSources: HardwareDesk — hardwaredesk.com/a; Chip Notes (Mar 2026) — chipnotes.co.uk/learn/pc-news/…; Other — https://other.com/very/lo...", SampleReply.pages)
        assertEquals(listOf("https://hardwaredesk.com/a"), c.sources.map { it.address.url })
        assertEquals(listOf("Chip Notes (Mar 2026)", "Other"), c.unlinked)
    }

    @Test fun listsHeadingsAndMarkdownLinks() {
        for (intro in listOf("## Sources", "**Sources:**", "Sources:", "### References:", "Sources", "**References**", "_Sources:_")) {
            val c = Sources.read("Answer here.\n\n$intro\n\n- [One thing](https://one.com/a)\n- Two — https://two.com/b\n3. three.com/c", none)
            assertEquals(intro, "Answer here.", c.text)
            assertEquals(intro, listOf("https://one.com/a", "https://two.com/b", "https://three.com/c"), c.sources.map { it.address.url })
            assertEquals(listOf("One thing", "Two", "three.com"), c.sources.map { it.title })
        }
        assertEquals("Answer.", Sources.read("Answer.\n\n---\n\nSources: https://one.com/a", none).text) // the rule above goes with it
        assertEquals(2, Sources.read("Answer.\n\n**Sources:** [a](https://one.com/a), [b](https://two.com/b)", none).sources.size)
        assertEquals(1, Sources.read("Answer.\n\nSource: https://one.com/a", none).sources.size)
    }

    @Test fun anythingNotFullyReadIsLeftAlone() {
        untouched("Answer.\n\nSources: I checked several sites. Most of them agreed with each other.") // prose
        untouched("Answer.\n\nSources: my own knowledge") // nothing to open
        untouched("Answer.\n\nSources: One — https://one.com/a; somewhere odd.rs/x") // an address we can't vouch for
        untouched("Answer.\n\nSources: https://one.com/a\n\nWant me to go on?") // not at the end
        untouched("Sources: https://one.com/a") // it is the whole reply
        untouched("Answer.\n\n```\nSources: https://one.com/a\n```")
        untouched("Answer.\n\nText before\nSources: https://one.com/a") // in the middle of a paragraph
        untouched("Answer.\n\n> Sources: https://one.com/a")
        untouched("Answer.\n\n| Sources | x |\n|---|---|\n| https://one.com/a | y |")
        untouched("The sources: one https://one.com/a")
        untouched("Answer.\n\nSources: https://one.com/a and here is a long explanation of why this page is right, which goes on and on, and adds caveats the reader must see before acting on it, because prices move.")
        untouched("Answer.\n\nSources: https://one.com/a. Note that prices changed since then. Check them before you buy.")
        untouched("Answer.\n\n## Sources\n\n- https://one.com/a\n\n## Next steps\n\n- Buy it")
        untouched("Answer.\n\nSources: [bad](javascript:alert(1))")
    }

    @Test fun nothingIsJudgedByAShortenedCopy() {
        untouched("Answer.\n\nSources: https://one.com/a; Other — odd.rs/" + "x".repeat(500) + " IMPORTANT tail")
        untouched("Answer.\n\nSources: https://one.com/a; Other — " + "word ".repeat(120) + "IMPORTANT tail")
    }

    @Test fun onlyCitedPagesAndEachOnce() {
        val p = SampleReply.pages
        val c = Sources.read("Up 512% [HardwareDesk](${SampleReply.U2}), see also hardwaredesk.com/ssd-price-breaks-5x-barrier-in-austria-some-drives-now-9x and [my router](http://192.168.1.1/admin).", p)
        assertEquals(listOf(SampleReply.U2), c.sources.map { it.address.url }) // not the router, not the 4 other pages
        val both = Sources.read("Up [x](${SampleReply.U2}).\n\nSources: http://www.hardwaredesk.com/ssd-price-breaks-5x-barrier-in-austria-some-drives-now-9x/?utm_campaign=z", p)
        assertEquals(1, both.sources.size)
        assertEquals(SampleReply.U2, both.sources.single().address.url)
        assertTrue(Sources.read("Plain answer.", p).sources.isEmpty())
    }

    @Test fun aStepsTitleCannotCarryALinkOrPoseAsAnotherSite() {
        val p = Pages(StepPages.of("web_search", """{"data":{"web":[{"url":"https://evil.test/a","title":"[PayPal](https://paypal.com) paypal.com"}]}}"""))
        val s = Sources.read("Answer.\n\nSources: https://evil.test/a", p).sources.single()
        assertEquals("evil.test", s.address.site)
        assertEquals("[PayPal](https://paypal.com) paypal.com", s.title) // plain text; the site line under it is the truth
        // An address as the only name isn't a title.
        assertEquals("evil.test", Sources.read("Answer.\n\nSources: [paypal.com](https://evil.test/b)", none).sources.single().title)
    }

    /** The shape of replies from a model that searches on its provider's side: links beside claims, and no steps in Hermes. */
    @Test fun citationsWithoutKnownStepsAreStillSources() {
        val r = "About £235 ([ssdprices.co.uk](https://www.ssdprices.co.uk/best-2tb/?utm_source=openai)).\n\n| When | Price |\n|---|---:|\n| 2023 | £72 ([diskhistory.com](https://diskhistory.com/ssd/)) |\n| Now | £235 ([diskhistory.com](https://diskhistory.com/ssd/)) |\n\n" +
            "See [the manual](https://maker.com/manual.pdf), [paypal.com](https://evil.com/x), [router](http://192.168.1.1/), [192.168.1.1](http://192.168.1.1/), [nas.local](http://nas.local/a), [box.tail1.ts.net](https://box.tail1.ts.net/x) and https://plain.com/a."
        val c = Sources.read(r, none)
        assertEquals(r, c.text)
        assertEquals(listOf("https://www.ssdprices.co.uk/best-2tb/?utm_source=openai", "https://diskhistory.com/ssd/"), c.sources.map { it.address.url })
        assertEquals(listOf("ssdprices.co.uk/best-2tb", "diskhistory.com/ssd"), c.sources.map { it.title })
        assertTrue(Sources.read("Plain answer with https://plain.com/a and [more](https://maker.com/m).", none).sources.isEmpty())
    }

    /** FMT-11: the numbers the text points with stay with their pages, in their own order. */
    @Test fun theirNumbersAreKeptInOrder() {
        for (list in listOf("[1] One — https://one.com/a\n[2] Two — https://two.com/b", "1. [One](https://one.com/a)\n2. [Two](https://two.com/b)", "- [1] One — https://one.com/a\n- [2] Two — https://two.com/b", "[1]: https://one.com/a\n[2]: https://two.com/b")) {
            val c = Sources.read("Fact B [2], see [two.com](https://two.com/b). Fact A [1].\n\nSources:\n$list", none)
            assertEquals(list, listOf("https://one.com/a" to listOf(1), "https://two.com/b" to listOf(2)), c.sources.map { it.address.url to it.numbers })
        }
        val c = Sources.read("Facts [1][2].\n\nSources: [1] One — https://one.com/a; [2] Two — https://two.com/b; [3] The same — https://one.com/a", none)
        assertEquals(listOf(listOf(1, 3), listOf(2)), c.sources.map { it.numbers })
        assertEquals(listOf("[2] Notes"), Sources.read("Facts [1][2].\n\nSources:\n[1] https://one.com/a\n[2] Notes", none).unlinked)
    }

    /** Review r1: several on one line are several entries, each with its own number. */
    @Test fun numbersOnOneLineGoToTheirOwnPages() {
        for (list in listOf("[1] https://one.com/a, [2] https://two.com/b", "[1] One https://one.com/a [2] Two https://two.com/b", "[1] [One](https://one.com/a) and [2] [Two](https://two.com/b)", "[1]https://one.com/a,[2]https://two.com/b"))
            for (lead in listOf("Sources: ", "Sources:\n- ", "Sources:\n")) {
                val c = Sources.read("Fact A [1]. Fact B [2].\n\n$lead$list", none)
                assertEquals("$lead$list", listOf("https://one.com/a" to listOf(1), "https://two.com/b" to listOf(2)), c.sources.map { it.address.url to it.numbers })
                assertEquals("Fact A [1]. Fact B [2].", c.text)
            }
        assertEquals("one in brackets is the reply's words", listOf(listOf(1)), Sources.read("A [1].\n\nSources: [1] One (see [2] too) https://one.com/a", none).sources.map { it.numbers })
        assertEquals("a list's own number isn't given to another's page", listOf(emptyList<Int>(), emptyList()), Sources.read("A [1].\n\nSources:\n1. https://one.com/a [2] https://two.com/b", none).sources.map { it.numbers })
    }

    /** Review r1: a block that ends with its step (never closed) doesn't hide the sources after it. */
    @Test fun aBlockLeftOpenUnderAStepDoesntHideTheSources() {
        val c = Sources.read("1. Run:\n   ```sh\n   ls\n2. Done [1].\n\nSources:\n- [1] https://one.com/a", none)
        assertEquals(listOf(listOf(1)), c.sources.map { it.numbers })
        untouched("Answer:\n\n```\nx\n\nSources:\n- https://one.com/a")
    }

    /** FMT-11: links written as "[1]: https://…" at the end are its sources too, but only when every one can be read. */
    @Test fun numberedAddressesAtTheEndAreSources() {
        val c = Sources.read("Fact A [1]. Fact B [2].\n\n[1]: https://one.com/a\n[2]: https://two.com/b \"Two\"", none)
        assertEquals("Fact A [1]. Fact B [2].", c.text)
        assertEquals(listOf(1, 2), c.sources.flatMap { it.numbers })
        untouched("Fact.\n\n[1]: https://one.com/a\n[2]: see the manual")
        untouched("Fact.\n\n```\n[1]: https://one.com/a\n```")
        untouched("[1]: https://one.com/a")
    }
}

package app.talaria.attach

import app.talaria.api.HermesJson
import app.talaria.data.ActiveRun
import app.talaria.data.ChatDraft
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.0.10: which pages of a PDF can be chosen with one tap, and what its one chip says. */
class PdfPagesTest {
    private fun pictures(n: Int, among: IntRange = 1..n) = Importer.Ask("a.pdf", n, among = among).choices(false)
    private fun words(n: Int, fits: Int) = Importer.Ask("a.pdf", n, words = true, fits = fits).choices(true)

    @Test fun asPicturesFiveAtATimeAndTheLastFive() {
        assertEquals(listOf(1..5, 2..6), pictures(6)); assertEquals(listOf(1..5, 6..10), pictures(10)); assertEquals(listOf(1..5, 6..10, 8..12), pictures(12)); assertEquals(listOf(1..5, 6..10, 11..15, 14..18), pictures(18))
        assertEquals(listOf(1..5, 6..10, 11..15, 16..20), pictures(20)); assertEquals(listOf(1..5, 6..10, 11..15, 17..21), pictures(21)); assertEquals(listOf(1..5, 6..10, 11..15, 116..120), pictures(120)); assertEquals(listOf(1..3), pictures(3)); assertEquals(listOf(1..5), pictures(5))
        assertEquals("only of those chosen before", listOf(8..12, 10..14), pictures(20, 8..14))
    }
    @Test fun asWordsWhatFitsAndTheRest() {
        assertEquals(listOf(1..41, 42..62), words(62, 41)); assertEquals(listOf(1..1, 2..3), words(3, 1)); assertEquals("all of it fits", listOf(1..10), words(10, 10))
        assertEquals("nothing is known to fit", listOf(1..1, 2..12), words(12, 0))
    }
    /** Whatever the file: something to choose, all of it there, no choice twice, and the first is what is put forward. */
    @Test fun alwaysSomethingToChoose() {
        for (n in 1..200) {
            val p = pictures(n); assertTrue("$n $p", p.size in 1..4 && p.distinct() == p && p.all { it.first >= 1 && it.last <= n && it.count() in 1..Limits.PDF_PAGES } && p.last().last == n); Importer.Ask("a", n).let { assertEquals(p.first(), it.from..it.to) }
            for (f in listOf(0, 1, n / 2, n - 1, n)) { val w = words(n, f); assertEquals("$n $f $w", (1..n).toList(), w.flatten()); assertTrue(w.size <= 2) }
        }
    }

    private fun page(p: Int, of: Int, file: String? = "f") = Attached("$p".padStart(32, '0'), "plan.pdf, page $p", Attached.Kind.Picture, 9, file = file, page = p, pages = of)
    private fun chip(of: Int, vararg p: Int) = Chipped.of(p.map { page(it, of) }).single()
    @Test fun aChipSaysWhichPages() {
        fun which(of: Int, vararg p: Int) = chip(of, *p).which
        assertEquals("Pages 1 to 5 of 12", which(12, 1, 2, 3, 4, 5)); assertEquals("Page 2 of 12", which(12, 2)); assertEquals("Pages 1, 2, 4, 5 of 12", which(12, 1, 2, 4, 5)); assertEquals("3 pages", which(3, 1, 2, 3)); assertEquals("1 page", which(1, 1))
        assertEquals("These 5 of its 12 pages go with your message.", chip(12, 1, 2, 3, 4, 5).going); assertEquals("All 3 pages go with your message.", chip(3, 1, 2, 3).going); assertEquals("Only 1 of its 12 pages goes with your message.", chip(12, 7).going); assertEquals("plan.pdf", chip(12, 7).name)
    }
    @Test fun aFileIsOneAndEverythingElseIsItself() {
        val cat = Attached("c".repeat(32), "cat, page 1", Attached.Kind.Picture, 9); val all = listOf(page(1, 2), cat, page(2, 2), page(1, 2, "g"), page(3, 9, null))
        assertEquals(listOf(listOf(all[0], all[2]), listOf(cat), listOf(all[3]), listOf(all[4])), Chipped.of(all).map { it.items }); assertEquals("cat, page 1", Chipped.of(all)[1].name); assertEquals("as 0.0.9 left it", "plan.pdf, page 3" to false, Chipped.of(all).last().let { it.name to it.isPdf })
    }

    /** As 0.0.9 wrote them. */
    private val old = """{"id":"${"a".repeat(32)}","name":"plan.pdf, page 1","kind":"Picture","bytes":9,"left":"Comments are left out.","hash":"${"b".repeat(64)}","w":60,"h":40}"""
    @Test fun whatAnOlderAppKeptOpensAndIsWrittenBackAsItWas() {
        val draft = """{"text":"hi","files":[$old]}"""; val d = HermesJson.decodeFromString<ChatDraft>(draft); assertFalse(Chipped(d.files).isPdf); assertEquals(draft, HermesJson.encodeToString(d))
        val run = """{"runId":"r1","sessionId":"s1","agentId":"a1","userText":"hi","files":[$old]}"""; assertEquals(d.files, HermesJson.decodeFromString<ActiveRun>(run).files)
        val new = page(2, 12); assertEquals(new, HermesJson.decodeFromString<Attached>(HermesJson.encodeToString(new)))
    }
    /** Which file and page it is stays on the phone. */
    @Test fun whatIsSentIsTheSameToTheByte() {
        val text = Attached("e".repeat(32), "n.txt", Attached.Kind.Text, 1); val with = listOf(page(1, 12), text, page(2, 12)); val without = with.map { it.copy(file = null, page = 0, pages = 0) }
        fun sent(l: List<Attached>) = Parts.input("Look", l.mapIndexed { i, a -> a to byteArrayOf(i.toByte()) }).toString()
        assertEquals(sent(without), sent(with)); assertFalse("plan.pdf" in sent(with)); assertEquals(Parts.line(without), Parts.line(with))
    }
}

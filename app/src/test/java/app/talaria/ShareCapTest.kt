package app.talaria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.11.1 review r2: shared text is cut to [Share.MAX] *and* has no command left in it, also where the cut falls: a command
 * cut short at the end (`@diffx` to `@diff`, `@stagedx` to `@staged`, `@file:abc` to `@file:`) must not act.
 */
class ShareCapTest {
    // What Hermes carries out (the rule in ShareSheetTest), and the app's own wider rule: nothing defuse would still change.
    private val hermes = listOf(Regex("""(?<![\p{L}\p{N}_/])@(?:(?:diff|staged)\b|(?:file|folder|git|url):\S+)"""), Regex("""(?<![\p{L}\p{N}_/])@[a-zA-Z][a-zA-Z0-9_-]*:\S+"""))
    private fun safe(t: String, what: String) {
        assertTrue("$what: ${t.length} characters", t.length <= Share.MAX)
        assertTrue("$what: an active command at the end: …${t.takeLast(12)}", hermes.none { it.containsMatchIn(t) })
        assertEquals("$what: defusing again would still change it: …${t.takeLast(12)}", t, Share.defuse(t))
        assertFalse("$what: a half surrogate pair", t.isNotEmpty() && t.last().isHighSurrogate())
    }

    /** The reviewer's case: exactly 20,000 characters, one `@file:` early (one space added), `@diffx` at the very end. */
    @Test fun theReviewersDiffCase() {
        val s = Share.clean("@file:x " + "y".repeat(19985) + " @diffx")
        safe(s.text, "@diffx")
        assertTrue(s.cut); assertTrue(s.defused)
    }

    /** Every place the cut can fall in or next to each command at the end, with one, two or three commands earlier. */
    @Test fun everyCutAtEveryCommandIsSafe() {
        for (tail in listOf(" @diffx", " @stagedx", " @file:abc", " @diff", " @staged", " @url:http://h/x", " @my_plug-in:v"))
            for (early in 1..3)
                for (over in -3..tail.length + 3) {
                    val head = "@file:x ".repeat(early)
                    val total = Share.MAX + over
                    val text = head + "y".repeat(total - head.length - tail.length) + tail
                    safe(Share.clean(text).text, "$tail, $early early, ${text.length} long")
                }
    }

    /** Cut shorter for the spaces added, a surrogate pair at the cut is kept whole or left out whole. */
    @Test fun aSurrogatePairAtTheCutIsNeverSplit() {
        for (over in 0..4) {
            val text = "@file:x " + "y".repeat(Share.MAX - 8 - 2 + over) + "😀😀😀"
            safe(Share.clean(text).text, "emoji, $over over")
        }
    }

    /** Ordinary words too: what is cut is said, and the emoji at the cut is left out whole. */
    @Test fun whatIsCutIsSaid() {
        assertEquals(SharedText("x".repeat(Share.MAX)), Share.clean("x".repeat(Share.MAX)))
        val cut = Share.clean("x".repeat(Share.MAX - 1) + "😀 more"); assertTrue(cut.cut); assertEquals(Share.MAX - 1, cut.text.length)
    }

    /** What fits is left as it was (only its commands switched off). */
    @Test fun whatFitsIsNotCut() {
        val text = "@file:x " + "y".repeat(Share.MAX - 9)
        val s = Share.clean(text)
        assertEquals("@ file:x " + "y".repeat(Share.MAX - 9), s.text); assertFalse(s.cut)
    }
}

package app.talaria.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** #185: the model's citation markers (U+E200 … U+E201) taken out of the agent's words. */
class ReplyMarkersTest {
    private fun clean(s: String) = ReplyMarkers.clean(s)
    private fun live(s: String) = ReplyMarkers.clean(s, streaming = true)
    private fun anyMarkerChar(s: String) = s.any { it in '\uE200'..'\uE206' }

    @Test fun oneCite() {
        assertEquals("Paris is the capital.", clean("Paris is the capital \uE200cite\uE202turn606867view4\uE201."))
        assertEquals("Paris is the capital.", clean("Paris is the capital.\uE200cite\uE202turn606867view4\uE201"))
    }

    @Test fun citeOfManyTurns() {
        assertEquals("Read the logs.\nNext line", clean("Read the logs. \uE200cite\uE202turn606867view2\uE202turn606867view0\uE202turn606867view1\uE201\nNext line"))
        assertEquals("Read the logs.", clean("Read the logs. \uE200cite\uE202turn1view2\uE202turn1view0\uE201"))
    }

    @Test fun otherBlocks() {
        assertEquals("See the file.", clean("See the file \uE200filecite\uE202turn0file3\uE202L1-L9\uE201."))
        assertEquals("Places:", clean("Places: \uE200navlist\uE202Nearby\uE202turn2search0\uE201"))
        assertEquals("Shown here", clean("Shown \uE200i\uE202turn0image1\uE201 here"))
        assertEquals("anything else", clean("anything \uE200whatever\uE202x\uE201 else"))
    }

    @Test fun entityKeepsItsName() {
        assertEquals("Visit Paris today", clean("Visit \uE200entity\uE202[\"city\",\"Paris\",\"France\"]\uE201 today"))
        assertEquals("not JSON: stripped", "Visit today", clean("Visit \uE200entity\uE202[city, Paris]\uE201 today"))
        assertEquals("no name: stripped", "Visit today", clean("Visit \uE200entity\uE202[\"city\",\"\"]\uE201 today"))
        assertEquals("not a string: stripped", "Visit today", clean("Visit \uE200entity\uE202[\"city\",3]\uE201 today"))
    }

    @Test fun spacingAroundWhatWasTakenOut() {
        assertEquals("word word", clean("word \uE200cite\uE202turn1view0\uE201 word"))
        assertEquals("one two", clean("one \uE200cite\uE202a\uE201 \uE200cite\uE202b\uE201 two"))
        assertEquals("Yes, really; ok: done! sure?", clean("Yes \uE200cite\uE202a\uE201, really \uE200cite\uE202b\uE201; ok \uE200cite\uE202c\uE201: done \uE200cite\uE202d\uE201! sure \uE200cite\uE202e\uE201?"))
    }

    @Test fun nothingElseChanges() {
        val plain = "  indented  twice\n\n```\ncode  with  spaces .\n```\nend ."
        assertSame("no markers: the very same text", plain, clean(plain))
        // A marker elsewhere changes only its own place: lines, indentation and code stay as they were.
        assertEquals("$plain\nSee.", clean("$plain\nSee \uE200cite\uE202turn1\uE201."))
        assertEquals("indentation before a marker stays", "    \nnext", clean("    \uE200cite\uE202turn1\uE201\nnext"))
    }

    @Test fun unclosedAtTheEnd_hiddenWhileStreaming() {
        val whole = "Paris \uE200cite\uE202turn606867view4\uE201 is big."
        for (n in 1..whole.length) {
            val shown = live(whole.take(n))
            assertFalse("never flashes a marker: $shown", anyMarkerChar(shown) || "cite" in shown || "turn" in shown)
        }
        assertEquals("Paris is big.", live(whole))
        assertEquals("Paris", live("Paris \uE200cite\uE202turn60"))
        assertEquals("Paris", live("Paris \uE200"))
        assertEquals("only while streaming", "Paris citeturn60", clean("Paris \uE200cite\uE202turn60"))
    }

    @Test fun strayDelimiters() {
        assertEquals("abcd", clean("a\uE203b\uE206c\uE201d"))
        assertEquals("a line break ends a marker", "a cite\nturn1", clean("a \uE200cite\n\uE202turn1\uE201"))
        assertEquals("too long for a marker", "x" + "y".repeat(501), clean("x\uE200" + "y".repeat(501) + "\uE201"))
    }

    // ------------------------------------------------------------ review round 1

    @Test fun spacesOnBothSidesThenPunctuationOrLineEnd() {
        assertEquals("word.", clean("word \uE200cite\uE202turn1\uE201 ."))
        assertEquals("logs.\nnext", clean("logs. \uE200cite\uE202turn1\uE201 \nnext"))
        assertEquals("more than one space: one left", "a b", clean("a  \uE200cite\uE202turn1\uE201   b"))
        assertEquals("indentation stays", "  text", clean("  \uE200cite\uE202turn1\uE201 text"))
        assertEquals("indentation stays", "  \nnext", clean("  \uE200cite\uE202turn1\uE201  \nnext"))
    }

    @Test fun entityOnlyFromValidJson() {
        assertEquals("Visit today", clean("Visit \uE200entity\uE202[city,\"Paris\"]\uE201 today"))
    }

    @Test fun entityNameNeverBringsMarkersBack() {
        val stray = clean("Visit \uE200entity\uE202[\"city\",\"Par\\uE203is\"]\uE201 today")
        val whole = clean("Visit \uE200entity\uE202[\"city\",\"Par\\uE200cite\\uE202x\\uE201is\"]\uE201 today")
        assertEquals("Visit Paris today", stray)
        assertEquals("Visit Paris today", whole)
        for (x in listOf(stray, whole)) { assertFalse(anyMarkerChar(x)); assertEquals(x, clean(x)) }
    }

    @Test fun anOpenerInsideAMarkerIsPartOfIt() {
        assertEquals("before after", clean("before \uE200unknown\uE200payload\uE201 after"))
        assertEquals("before", live("before \uE200cite\uE200tail"))
    }

    /** Streamed in pieces, a long reply is cleaned in parts: always the same as cleaning it whole. */
    @Test fun streamedInPieces_sameAsWhole() {
        val bits = listOf("a", "b", " ", "  ", "\n", ".", ",", "\uE200", "\uE201", "\uE202", "\uE205", "cite", "\uE200cite\uE202turn1\uE201",
            "\uE200entity\uE202[\"c\",\"Name\"]\uE201", "\uE200cite\uE202", "x".repeat(600), "word ".repeat(90), "    ", "```\n  code  \n```")
        val r = java.util.Random(185)
        repeat(250) {
            val text = buildString { while (length < 1 + r.nextInt(9000)) append(bits[r.nextInt(bits.size)]) }
            var st = StreamedText()
            var i = 0
            while (i < text.length) {
                val n = 1 + r.nextInt(40)
                st = st.add(text.substring(i, minOf(text.length, i + n))); i += n
                if (r.nextInt(15) == 0) assertEquals("while streaming", live(st.raw), st.shown())
            }
            assertEquals(text, st.raw)
            assertEquals("finished", clean(text), st.shown(streaming = false))
        }
    }
}

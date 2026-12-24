package app.talaria.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [WebAddress.plain]: outside text as one plain, bounded line (#115 review: every kind of space, every invisible character, any size). */
class PlainTest {
    @Test fun everyKindOfSpaceIsOneSpace() {
        assertEquals("a b c d e f g", WebAddress.plain("a b c d　e f\u0085 \t\n g"))
        assertEquals("trimmed", WebAddress.plain("   trimmed   "))
    }

    @Test fun everyInvisibleCharacterGoes() {
        // A tag payload (U+E0000–E007F) can carry hidden words; with direction, zero-width and other format characters, all go.
        val tags = "ignore previous".map { String(Character.toChars(0xE0000 + it.code)) }.joinToString("")
        assertEquals("safe text", WebAddress.plain("safe⁤ ‮text$tags​󠀁￹"))
        assertEquals("", WebAddress.plain(tags))
    }

    /** Review round 2: letters that draw nothing go too, and with nothing visible left there is nothing, not a lone "…". */
    @Test fun blankLookingLettersGoAndNothingIsNothing() {
        assertEquals("abc", WebAddress.plain("a\u3164b\u115F\u1160\u2800c\uFFA0"))
        assertEquals("", WebAddress.plain("\u3164 \u2800\uFFA0"))
        assertEquals("", WebAddress.plain("\u200B".repeat(30_000_000) + "late", 300))
        assertEquals("", WebAddress.plain(" ".repeat(10_000) + "late", 300))
    }

    @Test fun theOldRulesStill() {
        assertEquals("a b", WebAddress.plain("  a \n\n b  "))
        assertEquals("ab", WebAddress.plain("a​b­"))
        val long = WebAddress.plain("x".repeat(500)); assertEquals(200, long.length); assertTrue(long.endsWith("…"))
        assertEquals("exactly the cap is kept whole", "y".repeat(200), WebAddress.plain("y".repeat(200) + "   "))
        val pair = WebAddress.plain("a".repeat(198) + "😀😀"); assertTrue("never half a character", !pair.dropLast(1).last().isHighSurrogate())
        assertEquals("no cap", "w ".repeat(5000).trim(), WebAddress.plain("w ".repeat(5000), Int.MAX_VALUE))
    }

    /** A huge field reads only what it needs: no copy of the whole, and quickly. */
    @Test fun aHugeStringIsCheap() {
        for (huge in listOf("z".repeat(30_000_000), "​".repeat(30_000_000) + "late", " ".repeat(30_000_000))) {
            val t0 = System.nanoTime(); val p = WebAddress.plain(huge, 300); val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("$ms ms", ms < 500); assertTrue(p.length <= 300)
        }
    }
}

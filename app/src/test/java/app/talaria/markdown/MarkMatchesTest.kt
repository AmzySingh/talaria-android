package app.talaria.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** #56: what "Find in chat" marks in a message. */
class MarkMatchesTest {
    private val mark = SpanStyle(background = Color.Yellow)
    @Test fun everyMatchAnyCase() {
        val m = markMatches(AnnotatedString("Disk full. The disk on ci-1 (DISK 2)."), "disk", mark)
        assertEquals(listOf(0 to 4, 15 to 19, 29 to 33), m.spanStyles.filter { it.item == mark }.map { it.start to it.end })
    }
    @Test fun noWordsNoMarks() { val s = AnnotatedString("Disk full"); assertSame(s, markMatches(s, "  ", mark)); assertSame(s, markMatches(s, "cpu", mark)) }
    /** CHAT-4: any white space between the words is one space, also the ones that keep a site's label together. */
    @Test fun spacesAreAnyWhiteSpace() {
        val m = markMatches(AnnotatedString("Restart\nnginx, then\u00A0\u00A0example.com"), "restart  nginx, then example.com", mark)
        assertEquals(listOf(0 to 32), m.spanStyles.map { it.start to it.end })
    }
}

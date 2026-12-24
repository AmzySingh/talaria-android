package app.talaria.attach

/** What a document shows with signs and places instead of letters: ticks, raised figures, formulas. Written so that a line of plain text still says it. */
internal object Signs {
    const val LEFT = "Some signs, formulas or tick boxes may be missing or wrong."

    private const val CAPITALS = "ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ"; private const val SMALL = "αβχδεφγηιϕκλμνοπθρστυϖωξψζ"
    private val SYMBOL = mapOf(0x22 to '∀', 0x24 to '∃', 0x27 to '∋', 0x2A to '∗', 0x2D to '−', 0x40 to '≅', 0xA2 to '′', 0xA3 to '≤', 0xA5 to '∞', 0xAB to '↔', 0xAC to '←', 0xAD to '↑', 0xAE to '→', 0xAF to '↓', 0xB0 to '°', 0xB1 to '±', 0xB2 to '″', 0xB3 to '≥', 0xB4 to '×', 0xB5 to '∝', 0xB6 to '∂', 0xB7 to '•', 0xB8 to '÷',
        0xB9 to '≠', 0xBA to '≡', 0xBB to '≈', 0xBC to '…', 0xC4 to '⊗', 0xC5 to '⊕', 0xC6 to '∅', 0xC7 to '∩', 0xC8 to '∪', 0xC9 to '⊃', 0xCA to '⊇', 0xCB to '⊄', 0xCC to '⊂', 0xCD to '⊆', 0xCE to '∈', 0xD1 to '∇', 0xD2 to '®', 0xD3 to '©', 0xD4 to '™', 0xD5 to '∏', 0xD6 to '√', 0xD7 to '⋅', 0xD8 to '¬', 0xD9 to '∧', 0xDA to '∨', 0xDB to '⇔', 0xDE to '⇒', 0xE5 to '∑', 0xF2 to '∫')
    private val WINGDINGS = mapOf(0x28 to '☎', 0x2A to '✉', 0x46 to '☞', 0x4A to '☺', 0x4C to '☹', 0x6C to '●', 0x6D to '○', 0x6E to '■', 0x6F to '☐', 0x71 to '☐', 0x72 to '☐', 0x75 to '◆', 0x76 to '❖', 0x77 to '◆', 0x78 to '☒', 0x9E to '·', 0x9F to '•', 0xA1 to '○', 0xA7 to '▪', 0xA8 to '☐', 0xAB to '★', 0xD8 to '➢',
        0xDF to '←', 0xE0 to '→', 0xE1 to '↑', 0xE2 to '↓', 0xE8 to '➔', 0xF0 to '⇨', 0xFB to '✗', 0xFC to '✓', 0xFD to '☒', 0xFE to '☑') + (1..10).associate { 0x80 + it to '①' + (it - 1) } + (1..10).associate { 0x8B + it to '❶' + (it - 1) }
    private val WINGDINGS2 = mapOf(0x4F to '✗', 0x50 to '✓', 0x51 to '☒', 0x52 to '☑', 0x53 to '☒', 0x54 to '☒', 0xA3 to '☐')
    private val WEBDINGS = mapOf(0x61 to '✓', 0x63 to '☐', 0x67 to '■', 0x72 to '✗')

    private fun table(font: String?): ((Int) -> Char?)? = font?.trim()?.lowercase().let { f -> when {
        f == null -> null
        f == "symbol" -> { c -> if (c in 0x41..0x5A) CAPITALS[c - 0x41] else if (c in 0x61..0x7A) SMALL[c - 0x61] else SYMBOL[c] ?: c.toChar().takeIf { c in 0x21..0x7E } }
        f == "wingdings" -> WINGDINGS::get
        f == "wingdings 2" -> WINGDINGS2::get
        f == "webdings" -> WEBDINGS::get
        f == "wingdings 3" -> { _ -> null }
        else -> null
    } }
    /**
     * [t] as [font] shows it, if that font has signs in the place of letters: only where every sign in it is known here, else its letters stay as they
     * are in the file ([unknown]). A letter the font doesn't have (beyond U+00FF) is shown in another one, so it stays; one from the place of the alphabet kept for
     * signs says nothing by itself: □.
     */
    fun shown(font: String?, t: String, unknown: () -> Unit): String {
        val of = table(font) ?: return t
        var all = true
        val said = t.map { c -> if (c.isWhitespace() || (c.code > 0xFF && c !in '\uF000'..'\uF0FF')) c else of(c.code and 0xFF) ?: c.also { all = false } }
        if (!all) unknown()
        return String((if (all) said else t.map { c -> if (c in '\uF000'..'\uF0FF') of(c.code and 0xFF) ?: '□' else c }).toCharArray())
    }
    /** In a place of the alphabet that every font fills as it likes: nobody can say what it looked like. */
    fun nameless(t: String) = t.any { it in ''..'' }
}

/** Puts raised and lowered figures into a line: 10⁶ as 10^6, never as 106. One for each text that is read, as it knows what it put last. */
internal class Raised {
    private var of: StringBuilder? = null; private var at = -1; private var closed = -1
    /** What was put into [s] last ends in a figure that must stay apart from the next one, as "1/2" does. */
    fun close(s: StringBuilder) { if (of !== s) at = -1; of = s; closed = s.length }
    fun put(s: StringBuilder, t: String, up: Boolean, down: Boolean = false) {
        if (t.isEmpty()) return
        val on = of === s && at == s.length; val last = s.lastOrNull(); val first = t[0]
        if (up && t.isNotBlank()) {
            if (last?.isDigit() == true && t.trim().lowercase() in ORDINALS) { s.append(t); return }
            if (!on && marks(last, t)) { val blank = t.length - t.trimStart().length; s.append(t, 0, blank).append('^').append(t, blank, t.length) } else s.append(t)
            of = s; at = s.length
        } else {
            if ((on || (of === s && closed == s.length)) && first.isLetterOrDigit()) s.append(' ') else if (down && last?.isDigit() == true && first.isDigit()) s.append('_')
            s.append(t)
        }
    }
    companion object {
        private val ORDINALS = setOf("st", "nd", "rd", "th", "er", "re", "tm", "sm")
        /** Only what could be read as part of what stands before it: a figure, a letter, "-1", "(n)"; not a comma, "®" or a note's mark. */
        private fun marks(last: Char?, t: String) = last != null && (last.isLetterOrDigit() || last in ")]") && t.trimStart().firstOrNull().let { it != null && (it.isLetterOrDigit() || it in "+-−–(*∗") } && !(last.isDigit() && t.trim().lowercase() in ORDINALS)
        /** What stands in [s] from [from] on is raised: marked so, if it needs it. */
        fun mark(s: StringBuilder, from: Int): Boolean {
            val last = if (from > 0) s[from - 1] else return false; val t = s.substring(from)
            return marks(last, t).also { if (it) s.insert(from, '^') }
        }
    }
}

/** A formula of Word or PowerPoint on one line: "1/2", "x^2", "√(a+b)". [left]: what of it can't be written so. */
internal class Formula(private val left: () -> Unit) {
    private var shut = false // the last thing written was a raised or lowered figure or a fraction: what follows stands apart, "x_1 2" isn't "x_12"
    private fun text(s: StringBuilder, t: String) { if (t.isEmpty()) return; if (shut && t[0].isLetterOrDigit()) s.append(' '); s.append(t); shut = false }
    /** Of something with an edge of its own. */
    private fun inner(x: Xml): String { shut = false; return read(x) }
    /** Of the tag it stands on. A fraction comes with a space before it: "1" and a half is not "11/2". */
    private fun read(x: Xml): String {
        val s = StringBuilder()
        x.inside { when (x.name) {
            "r" -> x.all { if (x.name == "t") text(s, x.text()) }
            "t" -> text(s, x.text())
            "f" -> { val a = StringBuilder(); val b = StringBuilder(); var bar = true
                x.inside { when (x.name) { "num" -> a.append(inner(x)); "den" -> b.append(inner(x)); "fPr" -> x.inside { if (x.name == "type" && x.attr("val") == "noBar") bar = false } } }
                if (!bar) left(); s.append(' ').append(one(a)).append(if (bar) "/" else " over ").append(one(b)); shut = true }
            "sup" -> { val t = inner(x); if (t.isNotBlank()) s.append('^').append(one(t)); shut = true }
            "sub" -> { val t = inner(x); if (t.isNotBlank()) s.append('_').append(one(t)); shut = true }
            "fName" -> { s.append(read(x)).append(' '); shut = false }
            "rad" -> { val deg = StringBuilder(); val e = StringBuilder(); x.inside { when (x.name) { "deg" -> deg.append(inner(x)); "e" -> e.append(inner(x)) } }; s.append(if (deg.isBlank()) "" else "[${deg.trim()}]").append("√(").append(e.trim()).append(')'); shut = false }
            "d" -> { var a = "("; var z = ")"; var mid = "|"; val e = mutableListOf<String>()
                x.inside { when (x.name) { "dPr" -> x.inside { when (x.name) { "begChr" -> a = x.attr("val").orEmpty(); "endChr" -> z = x.attr("val").orEmpty(); "sepChr" -> mid = x.attr("val").orEmpty() } }; "e" -> e += inner(x) } }
                s.append(a).append(e.joinToString(mid)).append(z); if (z.isNotEmpty()) shut = false }
            "nary" -> { var sign = "∫"; val sub = StringBuilder(); val sup = StringBuilder(); val e = StringBuilder()
                x.inside { when (x.name) { "naryPr" -> x.inside { if (x.name == "chr") sign = x.attr("val").orEmpty() }; "sub" -> sub.append(inner(x)); "sup" -> sup.append(inner(x)); "e" -> e.append(inner(x)) } }
                s.append(sign).append(if (sub.isBlank()) "" else "_" + one(sub)).append(if (sup.isBlank()) "" else "^" + one(sup)).append(' ').append(e.trim()) }
            "m" -> { val rows = mutableListOf<String>(); x.inside { if (x.name == "mr") { val e = mutableListOf<String>(); x.inside { if (x.name == "e") e += inner(x).trim() }; rows += e.joinToString(", ") } }; s.append('[').append(rows.joinToString("; ")).append(']'); shut = false }
            "eqArr" -> { val e = mutableListOf<String>(); x.inside { if (x.name == "e") e += inner(x).trim() }; s.append(e.joinToString("; ")) }
            "acc", "bar", "groupChr", "limLow", "limUpp", "sPre", "phant", "borderBox", "del" -> { left(); if (x.name != "del") s.append(read(x)) }
            else -> if (!x.name.endsWith("Pr")) s.append(read(x))
        } }
        return s.toString()
    }
    private fun one(t: CharSequence): String = t.trim().toString().let { if (it.all { c -> c.isLetterOrDigit() || c in ".,°%" }) it else "($it)" }
    /** After [s], in the same line. */
    fun into(s: StringBuilder, x: Xml, raised: Raised) { val t = inner(x).replace("  ", " "); s.append(if (t.startsWith(" ") && s.lastOrNull()?.let { it.isLetterOrDigit() || it in ".,;:!?" } != true) t.drop(1) else t); if (shut) raised.close(s) }
}

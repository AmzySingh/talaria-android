package app.talaria.chat

/**
 * Characters that can't be seen but change what is read or run. [removed] takes them out of other people's words, and never
 * changes a real word: where the two clash, the word stays. [marked] shows them where the exact text is what the owner
 * decides on: there, one mark too many is better than one missing.
 */
object Hidden {
    /**
     * What Unicode says draws nothing (Default_Ignorable_Code_Point, all of it, with what it keeps for later; `PromptCardsTest`
     * checks it against the platform's own table): joiners, direction marks, selectors, fillers, tag characters.
     */
    internal fun ignorable(c: Int) = c == 0x00AD || c == 0x034F || c == 0x061C || c in 0x115F..0x1160 || c in 0x17B4..0x17B5 || c in 0x180B..0x180F ||
        c in 0x200B..0x200F || c in 0x202A..0x202E || c in 0x2060..0x206F || c == 0x3164 || c in 0xFE00..0xFE0F || c == 0xFEFF || c == 0xFFA0 ||
        c in 0xFFF0..0xFFF8 || c in 0x1BCA0..0x1BCA3 || c in 0x1D173..0x1D17A || c in 0xE0000..0xE0FFF

    private fun control(c: Int) = Character.isISOControl(c) && c != '\n'.code && c != '\t'.code
    private fun type(c: Int) = Character.getType(c).toByte()

    // ---- a command: everything that can't be seen, whatever it is for ----

    /** Symbols that look like plain text until U+FE0F makes them a picture (✔️): only there does that selector show. */
    private const val PICTURED = "©®™ℹ↔↕↩↪▶◀☀☁☎☑☠♥♻⚒⚔⚙⚖⚠✂✈✉✏✒✔✖✳❄❇❣❤➡⤴⤵⬅⬆⬇"

    private fun unseen(cs: IntArray, i: Int): Boolean {
        val c = cs[i]
        if (c == 0xFE0F && i > 0 && cs[i - 1] < 0x10000 && cs[i - 1].toChar() in PICTURED) return false
        return control(c) || ignorable(c) || c == 0x2800 || c == 0xFFFC || c == 0x16FE4 || c == 0x1D159 || // a blank Braille cell, the object mark, a filler, an empty note
            (c != ' '.code && Character.isSpaceChar(c)) ||
            type(c).let { it == Character.FORMAT || it == Character.UNASSIGNED || it == Character.PRIVATE_USE || it == Character.SURROGATE } // no agreed look
    }

    // ---- words: what isn't part of one ----

    private fun mark(c: Int) = type(c).let { it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK || it == Character.ENCLOSING_MARK }
    private fun symbol(c: Int) = c in 0x1F000..0x1FBFF || type(c).let { it == Character.OTHER_SYMBOL || it == Character.MODIFIER_SYMBOL || it == Character.MATH_SYMBOL }
    private fun script(c: Int) = Character.UnicodeScript.of(c)
    /** A letter, mark or digit of a script that isn't Latin: in many of them a joiner or a selector shapes the word. */
    private fun shaped(c: Int) = c >= 0 && (Character.isLetterOrDigit(c) || mark(c)) && script(c).let { it != Character.UnicodeScript.LATIN && it != Character.UnicodeScript.COMMON && it != Character.UnicodeScript.INHERITED }
    /** Two letters, or two pictures (a family), can be written with a joiner between them. */
    private fun joined(c: Int) = c >= 0 && (Character.isLetter(c) || symbol(c))
    /** Draws nothing, in the place of a Korean letter that isn't there. */
    private fun filler(c: Int) = c in 0x115F..0x1160 || c == 0x3164 || c == 0xFFA0
    private fun hangul(c: Int) = c >= 0 && !filler(c) && script(c) == Character.UnicodeScript.HANGUL
    /** England, Scotland and Wales: a black flag, then its letters as tag characters. No other flag is written so. */
    private val flags = listOf("gbeng", "gbsct", "gbwls").map { f -> intArrayOf(0x1F3F4) + f.map { 0xE0000 + it.code } + 0xE007F }

    /** Which of [cs] can't be seen and belong to no word. Each is judged by what was kept before it, so a row of them carries nothing. */
    private fun strays(cs: IntArray): BooleanArray {
        val out = BooleanArray(cs.size)
        // The next character that draws something, worked out once from the end.
        val next = IntArray(cs.size); var seen = -1
        for (i in cs.indices.reversed()) { next[i] = seen; if (!ignorable(cs[i]) || cs[i] in 0x115F..0x1160) seen = cs[i] }
        var last = -1; var base = -1 // the last one kept, and the last kept that draws something and isn't a mark
        var flag = 0
        for ((i, c) in cs.withIndex()) {
            if (c == 0x1F3F4) flag = flags.firstOrNull { f -> i + f.size <= cs.size && f.indices.all { cs[i + it] == f[it] } }?.size ?: 0
            val keep = when {
                flag > 0 -> true
                control(c) || c in 0xFFF9..0xFFFB -> false
                !ignorable(c) -> true // the visible "format" signs too: the end of a verse, a number sign
                filler(c) -> !filler(last) && (hangul(last) || hangul(cs.getOrElse(i + 1) { -1 })) // it holds the place of a Korean letter, beside one; the first of a row
                // Also at the end of a word or before a sign, where Malayalam, Bengali and Persian have one; the first of a row.
                c == 0x200C || c == 0x200D -> last != 0x200C && last != 0x200D && (shaped(base) || shaped(next[i]) || (joined(base) && joined(next[i])))
                c in 0x180B..0x180F -> last >= 0 && script(last) == Character.UnicodeScript.MONGOLIAN && (Character.isLetter(last) || (c == 0x180E && last != c))
                c in 0xFE00..0xFE0F -> last >= 0 && !ignorable(last) && (if (last < 0x80) last.toChar() in "#*0123456789" else !Character.isSpaceChar(last) && script(last) != Character.UnicodeScript.LATIN)
                c in 0xE0100..0xE01EF -> last >= 0 && Character.isIdeographic(last) // the written form of a name in Japanese
                else -> false
            }
            if (flag > 0) flag--
            if (keep) { last = c; if (!ignorable(c) && !mark(c)) base = c } else out[i] = true
        }
        return out
    }

    fun removed(text: String): String {
        val cs = text.codePoints().toArray(); val stray = strays(cs)
        return buildString(text.length) { cs.forEachIndexed { i, c -> if (!stray[i]) appendCodePoint(c) } }
    }

    /** Each written as its number, ⟨U+202E⟩. In a [command] every one of them; in words about it those that [removed] takes out. */
    fun marked(text: String, command: Boolean = true): String {
        val cs = text.codePoints().toArray(); val stray = if (command) BooleanArray(cs.size) { unseen(cs, it) } else strays(cs)
        return buildString(text.length) { cs.forEachIndexed { i, c -> if (stray[i]) append("⟨U+%04X⟩".format(java.util.Locale.ROOT, c)) else appendCodePoint(c) } }
    }

    val mark = Regex("⟨U\\+[0-9A-F]{4,6}⟩")

    /**
     * [line] for reading from left to right: two Hebrew or Arabic names next to each other would be drawn the second first,
     * so what is copied and where to look swapped. Each word keeps its own direction; an invisible mark on either side of it
     * keeps its place. Only for showing, after [marked].
     */
    fun inOrder(line: String): String {
        fun way(c: Int) = when (Character.getDirectionality(c)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> 1
            Character.DIRECTIONALITY_ARABIC_NUMBER -> 2
            Character.DIRECTIONALITY_NONSPACING_MARK -> -1 // goes with its letter
            else -> 0
        }
        var on = 0
        return buildString(line.length) {
            line.codePoints().forEach { c -> val w = way(c).let { if (it < 0) on else it }; if (w != on) append('\u200E'); on = w; appendCodePoint(c) }
            if (on != 0) append('\u200E')
        }
    }
}

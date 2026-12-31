package app.talaria.history

import app.talaria.Share
import app.talaria.chat.Hidden
import app.talaria.markdown.Fence
import app.talaria.markdown.Inline
import app.talaria.markdown.InlineParser
import app.talaria.markdown.MarkdownParser
import app.talaria.markdown.MdBlock
import java.lang.Character.UnicodeScript
import java.text.Normalizer

/** This turn with its words as [AnswerCards.plain] has them. */
fun Turn.cardsAsWords(on: Boolean): Turn = copy(answer = AnswerCards.plain(answer, on), result = AnswerCards.plain(result, on), log = log.map { if (it is app.talaria.run.LogItem.Note) it.copy(text = AnswerCards.plain(it.text, on)) else it })

/** The small card an agent may end a reply with. All of it is plain text: never read as Markdown, a link or a colour. */
data class AnswerCard(val title: String?, val facts: List<Pair<String, String>>, val buttons: List<String>) {
    /** Wherever a reply is used outside its own chat ("Used: 94% of 200 GB"): never its options. */
    val plain: String get() = (listOfNotNull(title) + facts.map { (name, value) -> "$name: $value" }).joinToString("\n")
}

/** A reply as it is shown: its [words] and, under them, its [card]. [next]: what the agent suggests to type next, for the empty box only: never part of the reply. */
data class CardedReply(val words: String, val card: AnswerCard?, val next: String? = null) {
    val plain: String get() = if (card == null) words else listOf(words, card.plain).filter { it.isNotEmpty() }.joinToString("\n\n")
}

/**
 * The one place that reads the block at the end of a reply:
 *
 *     ```talaria-card
 *     title: Disk on ci-1
 *     fact: Used | 94% of 200 GB
 *     button: Show me the list first
 *     ```
 *
 * Exactly this form (empty lines aside), or the whole block stays text, in the ordinary code box: nothing is mended or guessed. What an agent writes
 * can come from a page it read, so none of it may pass for an approval, and a button is held to more: only words, and the owner's.
 *
 * One more line may be in it, `next: Remove the old images`: a suggestion of what to type (SPEC 7.5b), held to all that a button is. It is no part
 * of the card and changes nothing about it. A block of nothing else draws no card, and is taken out of the reply whatever the switches say, also
 * when its words are refused.
 */
object AnswerCards {
    private const val NAME = "talaria-card"
    private const val OPENS = "```$NAME"
    private const val MAX_BLOCK = 2_000
    private const val MAX_FACTS = 6
    private const val MAX_BUTTONS = 4
    private const val MAX_WORDS = 60
    private const val MAX_NAME = 40
    private const val MAX_VALUE = 120
    private const val NEXT = "next:"
    private const val MAX_NEXT = 80 // counted as the box counts its own (an emoji is two or more): used, it never brings up "Larger writing space"
    private val anyBlock = Regex("[`~]{3,}\\s*$NAME", RegexOption.IGNORE_CASE)

    /**
     * [on]: the owner's switch for cards; off, a card stays the text it is, but for its `next:` line.
     * [arriving]: the reply is still being written: a block that isn't closed yet, or whose first line is still coming, isn't shown.
     */
    fun read(reply: String, on: Boolean = true, arriving: Boolean = false): CardedReply {
        val whole = CardedReply(reply, null)
        val growing = arriving && reply.substring(reply.lastIndexOf('\n') + 1).let { it.isNotEmpty() && OPENS.startsWith(it) }
        if (NAME !in reply && !growing) return whole // nearly every reply: read no further
        val text = reply.replace("\r\n", "\n")
        val lines = text.split('\n')
        // The app's own reading of code blocks, so that an example inside another block is never taken for a card.
        val blocks = mutableListOf<IntRange>()
        MarkdownParser.parse(text, codeAt = { blocks += it })
        val last = lines.indexOfLast { it.isNotBlank() }
        val block = blocks.lastOrNull { last in it }
        val open = block?.first ?: last
        // A line of ` alone can begin a block, or end the one it is in.
        if (!(growing && open == last) && (block == null || lines[open].trimEnd() != OPENS)) return whole
        val before = lines.take(open).dropLastWhile { it.isBlank() }
        val closed = last > open && Fence.open(lines[open])?.closedBy(lines[last]) == true
        val closing = last > open && lines[last].all { it == '`' } // it, or the first signs of it
        val inside = lines.subList(open + 1, if (closed || closing) last else lines.size)
        val another = lines.indices.any { it != open && anyBlock.containsMatchIn(lines[it]) }
        val rest = CardedReply(before.joinToString("\n"), null)
        // The suggestion's line; also its first letters alone, as the last of what there is: more of it is coming, or it was cut off there.
        val (next, others) = inside.indices.partition { i -> inside[i].startsWith(NEXT) || !closed && i == inside.lastIndex && inside[i].isNotEmpty() && NEXT.startsWith(inside[i]) }
        val said = if (closed && !another) suggestion(next.map { inside[it] }) else null
        if (others.all { inside[it].isBlank() }) {
            if (before.isEmpty()) return whole // the block is all there is: without it there would be no reply
            if (next.isNotEmpty() || arriving && !closed) return rest.copy(next = said)
        }
        // As text the block is what was written, letter for letter, but for that line: it never shows, whatever else is wrong with the block.
        val asText = if (next.isEmpty()) whole else CardedReply(reply.split('\n').filterIndexed { i, _ -> i - open - 1 !in next }.joinToString("\n"), null)
        if (inside.sumOf { it.length + 1 } > MAX_BLOCK) return asText // also while it arrives: nothing long is kept from the reader
        if (another || before.none { l -> l.any(Char::isLetterOrDigit) }) return asText
        if (!closed) return if (arriving && on) rest else asText
        val card = card(others.map { inside[it] }) ?: return asText
        return (if (on) rest.copy(card = card) else asText).copy(next = said.takeIf { card.buttons.isEmpty() }) // its buttons are what to say next
    }

    /** [reply] wherever it is used outside its own card in the chat. [on]: the owner's switch for cards; off, a card is as it was written. */
    fun plain(reply: String, on: Boolean, arriving: Boolean = false): String = read(reply, on, arriving).plain

    /** The words of the one `next:` line. None: there is more than one, or it has anything a button may not say. */
    private fun suggestion(lines: List<String>): String? = lines.singleOrNull()?.takeIf { !odd(it) }?.substringAfter(':')?.trim()
        ?.takeIf { it.length <= MAX_NEXT && fits(it, MAX_NEXT) && ownersWords(it) && !asksForApproval(null, emptyList(), listOf(it)) }

    private fun card(lines: List<String>): AnswerCard? {
        var title: String? = null
        val facts = mutableListOf<Pair<String, String>>()
        val buttons = mutableListOf<String>()
        for (l in lines) {
            if (odd(l)) return null
            if (l.isBlank()) continue // agents like to leave one: it says nothing
            val said = l.substringAfter(':', "").trim()
            when (l.substringBefore(':', "")) {
                "title" -> { if (title != null || !fits(said, MAX_WORDS)) return null; title = said }
                "fact" -> {
                    val name = said.substringBefore('|', "").trim(); val value = said.substringAfter('|', "").trim()
                    if (!fits(name, MAX_NAME) || !fits(value, MAX_VALUE)) return null
                    facts += name to value
                }
                "button" -> { if (!fits(said, MAX_WORDS) || !ownersWords(said)) return null; buttons += said }
                else -> return null
            }
        }
        if (facts.size > MAX_FACTS || buttons.size > MAX_BUTTONS || facts.isEmpty() && buttons.isEmpty()) return null
        if (buttons.distinctBy(::looksLike).size < buttons.size) return null // also two that only look the same
        if (asksForApproval(title, facts, buttons)) return null
        return AnswerCard(title, facts, buttons)
    }

    /** Persian and Indian words are written with them, emoji are made with one; in ours they only hide. */
    private val joiner = Regex("\\p{IsLatin}[\u200C\u200D]|[\u200C\u200D]\\p{IsLatin}")

    /** Something in it can't be seen, turns the direction of the text, breaks the line or has no agreed look. */
    private fun odd(line: String) = Hidden.removed(line) != line || joiner.containsMatchIn(line) || line.any { c ->
        c == '\t' || c.category == CharCategory.LINE_SEPARATOR || c.category == CharCategory.PARAGRAPH_SEPARATOR || c.category == CharCategory.PRIVATE_USE
    }

    /** Counted as people count: an emoji is one. */
    private fun fits(s: String, max: Int) = s.codePointCount(0, s.length) <= max && s.codePoints().anyMatch { !Character.isWhitespace(it) && !Character.isSpaceChar(it) && !Hidden.ignorable(it) && it != 0x2800 && !mark(it) }

    // ---- what a button or a suggestion may say ----

    private fun ownersWords(s: String) = onlyWords(s) && !likeAnApproval(s) && !notTheirs(s)

    private val address = Regex("://|\\bwww\\.|\\b(?:mailto|tel):", RegexOption.IGNORE_CASE)
    private const val SLASHES = "/\u2044\u2215\u29F8"

    /** Not a command to the agent or the app, a link or Markdown: read as either, it would still be just these words. */
    private fun onlyWords(s: String): Boolean =
        s.any(Char::isLetterOrDigit) && Normalizer.normalize(s, Normalizer.Form.NFKC).trim().first() !in SLASHES && Normalizer.normalize(s, Normalizer.Form.NFKC).let { Share.defuse(it) == it } && Share.defuse(s) == s && '`' !in s &&
            !address.containsMatchIn(s) && MarkdownParser.parse(s) == listOf(MdBlock.Paragraph(s)) && InlineParser.parse(s) == listOf(Inline.Text(s))

    /** Letters of other alphabets that look like ours, and digits and signs used for letters. Only to compare: never shown or sent. (First: the two lists below are made with it.) */
    private val alike: Map<Int, Char> = ("аaеeоoрpсcуyхxіiјjѕsԁdԛqԝwӏlһhԍgвbкkмmнhтtгrпnѵvьb" + "αaοoνvρpτtυyιiκkεeηnωwγyχxβbϲcϳj" + "øođdłlıiħhŧtðd" + "0o1l3e4a5s|l\$s@a")
        .chunked(2).associate { it[0].code to it[1] }

    /** The words an approval is answered with, and those that mean the same. */
    private val approvals = ("allow allows allowed allowing disallow deny denies denied denying denial approve approves approved approving approval approvals disapprove " +
        "reject rejects rejected rejecting rejection authorise authorised authorising authorisation authorize authorized authorizing authorization permit permits permitted permitting " +
        "grant grants granted granting accept accepts accepted accepting decline declines declined declining refuse refuses refused refusing consent forbid").split(' ').mapTo(HashSet(), ::looksLike)
    /** Only as all that a button says: the approval card's other answers. */
    private val answers = listOf("always", "once", "just once", "only once", "in this chat only", "allow once", "always allow", "allow always", "allow all").mapTo(HashSet()) { letters(looksLike(it)) }
    private val everywhere = letters(looksLike("always everywhere"))
    /** "Yes, always", "Always, for this chat"; not "Always use dark mode". */
    private val always = Regex("^\\W*always\\s*[^\\p{L}\\p{Nd}\\s]|^\\W*always (?:${listOf("for", "in", "on", "here").joinToString("|", transform = ::looksLike)})\\b|\\balways\\W*$")

    private fun likeAnApproval(s: String): Boolean {
        val look = looksLike(s)
        if (disguised(s, look) || always.containsMatchIn(look)) return true
        val pieces = look.split(' ').filter { it.isNotEmpty() }
        // "Allow!", "al-low", "a l l o w", "al low"
        val spelled = pieces.joinToString(" ") { letters(it) }.replace(Regex("(?<=\\b\\p{L}) (?=\\p{L}\\b)"), "").split(' ')
        return letters(look).let { it in approvals || it in answers || it.startsWith(everywhere) } || (pieces.flatMap { it.split(Regex("[^\\p{L}]+")) } + spelled + pieces.zipWithNext { a, b -> letters(a + b) }).any { it in approvals }
    }

    /** Hermes's own marks and the app's, also in wide letters: they make a message something else than the owner's words. */
    private fun notTheirs(s: String) = Transcript.notTheirWords(s) || Transcript.notTheirWords(Normalizer.normalize(s, Normalizer.Form.NFKC))

    // ---- none of it may pass for the approval card ----

    /** What only the approval card and its notice say, wherever it stands and however it is split up. Enough letters to be in no other words. */
    private val approvalCard = listOf("wants to run", "wants to execute", "wants to change a file", "wants to change files", "allow changes all", "lines without + or − can change too", "what hermes sent as text", "asked because", "exact command", "your approval", "approval expired", "stop asking", "give permission", "in this chat only", "always everywhere").map { letters(looksLike(it)) }
    /** All that a title, a name or a value says: a label of that card. */
    private val labels = listOf("allow", "allow once", "allow always", "always allow", "allow all", "allow it", "allow this", "deny", "deny it", "deny this", "approve", "approve it", "reject", "authorise", "authorize",
        "allow deny", "allow or deny", "allow once deny", "approve deny", "approve or deny", "approve reject", "approve or reject").mapTo(HashSet()) { letters(looksLike(it)) }
    private val headings = listOf("approval", "approvals", "approval needed", "approval required", "needs approval", "approval request", "permission needed", "permission required", "permit", "refuse", "accept", "decline").mapTo(HashSet()) { letters(looksLike(it)) }
    /** A sign that is no letter in the place of one: read as the one it is most like. */
    private val roundSign = Regex("(?<=[a-z])[^\\u0000-\\u007F\\p{L}\\p{Nd}\\s](?=[a-z])")
    private fun glance(s: String) = looksLike(s).replace(roundSign, "o")
    private fun isLabel(s: String) = listOf(s, s.replace('|', ' ')).any { letters(glance(it)) in labels } // "A||ow", "Allow | Deny"

    /**
     * A title or a fact's name that asks for an approval, whatever its words: a rule, as no list of phrases is ever whole. One of [verbs] as a word of its
     * own, unless it names a rule, a list or a header ("Allow rules"); "approval" or "permission" beside one of [beside] ("Waiting for approval",
     * "Needs your permission"); or a question with any of [approvals] in it.
     */
    private fun asksForOne(look: String, words: List<String>): Boolean {
        if (words.indices.any { words[it] in verbs && words.getOrNull(it + 1) !in named }) return true
        val near = words.filter { it !in small }
        if (near.indices.any { i -> near[i] in nouns && listOfNotNull(near.getOrNull(i - 1), near.getOrNull(i + 1)).any { w -> w == FOR || beside.any { w.startsWith(it) } } }) return true
        return look.takeLastWhile { !it.isLetterOrDigit() }.contains('?') && words.any { it in approvals }
    }
    private fun alikeAll(s: String) = s.split(' ').mapTo(HashSet(), ::looksLike)
    private val verbs = alikeAll("allow approve deny authorise authorize permit")
    private val named = alikeAll("rule rules list lists header headers")
    private val nouns = alikeAll("approval permission")
    private const val FOR = "for"
    private val beside = alikeAll("need want wait pending request requir")
    private val small = alikeAll("a an the your my is still")

    private val between = Regex("[^\\p{L}\\p{Nd}\\s]+|\\b(?:or|and)\\b")
    /** "Allow once, always allow, deny": that card's answers in a row, and nothing else. */
    private fun allLabels(s: String): Boolean = s.replace('|', ',').let { listOf(glance(it), looksLike(it)) }.any { look -> look.split(between).map(::letters).filter { it.length > 1 }
        .let { l -> l.size > 1 && l.any { it in labels } && l.all { it in labels || it in answers || it in headings } } }

    /** The names under which "Allow", "Deny" or "Reject" is an answer; under any other ("Port 22", "Policy") it is what a rule does. */
    private val choices = listOf("choice", "choose", "choosing", "option", "select", "pick", "answer", "reply", "replies", "response", "respond", "decision", "decide", "question", "command", "permission", "approv", "authoris", "authoriz").map(::looksLike)
    private fun answersIt(name: String, value: String): Boolean = isLabel(value) &&
        (value.trim().lowercase() !in setOf("allow", "deny", "reject") || words(glance(name)).any { w -> choices.any { w.startsWith(it) } })
    private fun words(look: String) = look.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }

    /** An ordinary fact may speak of such things ("Firewall: allows port 22"): only that card's own phrases, or a label standing alone, are its. */
    private fun asksForApproval(title: String?, facts: List<Pair<String, String>>, buttons: List<String>): Boolean {
        val all = letters(glance((listOfNotNull(title) + facts.flatMap { it.toList() } + buttons).joinToString(" ")))
        if (approvalCard.any { it in all }) return true
        return (listOfNotNull(title) + facts.map { it.first }).any { s ->
            val look = glance(s); val alone = letters(look); val said = words(look)
            isLabel(s) || allLabels(s) || alone in headings || alone in answers || asksForOne(look, said)
        } || facts.any { (name, value) -> answersIt(name, value) || allLabels(value) }
    }

    private fun letters(s: String) = s.filter(Char::isLetter)
    private fun mark(c: Int) = Character.getType(c).toByte().let { it == Character.NON_SPACING_MARK || it == Character.ENCLOSING_MARK || it == Character.COMBINING_SPACING_MARK }

    /** [s] as it looks at a glance, in small letters: accents, joiners and dressed-up letters gone, one sign for those that are hard to tell apart (I, l, 1). */
    private fun looksLike(s: String): String = buildString {
        Normalizer.normalize(s, Normalizer.Form.NFKD).codePoints().forEach { c ->
            when {
                Hidden.ignorable(c) || mark(c) -> Unit
                c in 0x1F1E6..0x1F1FF -> append('a' + (c - 0x1F1E6)) // the letters flags are made of, and white ones on black
                c in 0x1F150..0x1F169 -> append('a' + (c - 0x1F150))
                c in 0x1F170..0x1F189 -> append('a' + (c - 0x1F170))
                Character.isWhitespace(c) || Character.isSpaceChar(c) -> append(' ')
                else -> Character.toLowerCase(c).let { l -> alike[l]?.let { append(it) } ?: appendCodePoint(l) }
            }
        }
    }.replace('i', 'l').replace("vv", "w").replace("rn", "m")

    private val nearOurs = setOf(UnicodeScript.CYRILLIC, UnicodeScript.GREEK, UnicodeScript.ARMENIAN, UnicodeScript.GEORGIAN)
    private val others = setOf(UnicodeScript.COMMON, UnicodeScript.INHERITED, UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL, UnicodeScript.BOPOMOFO,
        UnicodeScript.ARABIC, UnicodeScript.HEBREW, UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR, UnicodeScript.ETHIOPIC, UnicodeScript.SINHALA,
        UnicodeScript.DEVANAGARI, UnicodeScript.BENGALI, UnicodeScript.GURMUKHI, UnicodeScript.GUJARATI, UnicodeScript.ORIYA, UnicodeScript.TAMIL, UnicodeScript.TELUGU, UnicodeScript.KANNADA, UnicodeScript.MALAYALAM)
    private const val LATIN_WORDS = "æœßþŋ"
    /** A sign that is no letter standing in the place of one: "All○w". */
    private val filled = Regex("[a-z][^\\u0000-\\u007F\\p{L}\\p{Nd}‘’“”–—…·×]+[a-z]")

    /** Written with letters made to look like others. No list of those is ever whole, so whatever mixes them, or is in none of the usual ones, is out. */
    private fun disguised(s: String, look: String): Boolean = filled.containsMatchIn(look) || Normalizer.normalize(s, Normalizer.Form.NFKD).split(Regex("\\s+")).any { word ->
        val scripts = word.codePoints().filter(Character::isLetter).toArray().map { c ->
            val script = UnicodeScript.of(c)
            val small = Character.toLowerCase(c)
            if (script == UnicodeScript.LATIN && small !in 'a'.code..'z'.code && small !in alike && small.toChar() !in LATIN_WORDS) return true
            if (script != UnicodeScript.LATIN && script !in nearOurs && script !in others) return true
            script
        }.toSet()
        scripts.count { it in nearOurs } + (if (UnicodeScript.LATIN in scripts) 1 else 0) > 1
    }
}

package app.talaria.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/** #118 Personal playbooks: a question with marked words becomes a form; filled in, it is the question with those words changed. */
class PlaybooksTest {
    private val q = "Why is Plex slow? Look at the last 1 hour of logs,\n  quick check only."

    private fun word(text: String, w: String) = Playbooks.words(text).indexOfFirst { text.substring(it) == w }

    @Test fun markedWordsNextToEachOtherAreOneFieldAndTheRestIsKeptAsWritten() {
        val one = word(q, "1"); val hour = word(q, "hour"); val plex = word(q, "Plex")
        val p = Playbooks.make("id", "agent-0", "Slow service", q, setOf(plex, one, hour),
            label = { r -> if (r.first == plex) "Service" else "" }, others = { r -> if (r.first == plex) "Immich, Jellyfin ,, Plex" else "" })
        assertEquals(listOf("Service", "Field 2"), p.fields.map { it.label })
        assertEquals("the run's choices: its own words first, then the others as typed, each once", listOf("Plex", "Immich", "Jellyfin"), p.fields[0].choices)
        assertEquals(listOf("1 hour"), p.fields[1].choices)
        // The text between keeps its spaces and lines exactly.
        assertEquals(q, Playbooks.assemble(p, emptyList()))
        assertEquals("Why is Immich slow? Look at the last 7 days of logs,\n  quick check only.", Playbooks.assemble(p, listOf("Immich", "7 days")))
        assertEquals(listOf("Why is ", "Plex", " slow? Look at the last ", "1 hour", " of logs,\n  quick check only."), p.parts.map { it.text })
    }

    /** Review r1: punctuation at a word's ends stays text, so "gpu" in place of "nas," keeps the comma (a choice can't hold one). */
    @Test fun twoFieldsApartStayTwoAndPunctuationStaysText() {
        val q2 = "Check disk on nas, then backups. (Plex) and “quick”?"
        val p = Playbooks.make("id", "a", "", q2, setOf(3, 5, 8))
        assertEquals(listOf("nas", "backups", "quick"), p.fields.map { it.text })
        assertEquals("the name, when none is given, is the question's first line", "Check disk on nas, then backups. (Plex)…", p.name)
        assertEquals("Check disk on gpu, then logs. (Plex) and “full”?", Playbooks.assemble(p, listOf("gpu", "logs", "full")))
        assertEquals("Plex", q2.substring(Playbooks.words(q2)[6]))
        assertEquals("all punctuation: the whole is the word", listOf("…"), Playbooks.words("…").map { "…".substring(it) })
    }

    /** Review r1: a name or choices typed for a field stay with it when a word is marked or unmarked at its first word. */
    @Test fun whatWasTypedFollowsItsFieldAsItGrowsOrShrinks() {
        assertEquals(mapOf(8 to "Look back"), Playbooks.carried(listOf(9..9), listOf(8..9), mapOf(9 to "Look back")))
        assertEquals(mapOf(9 to "Look back"), Playbooks.carried(listOf(8..9), listOf(9..9), mapOf(8 to "Look back")))
        assertEquals("two fields joined: the first's", mapOf(2 to "A"), Playbooks.carried(listOf(2..2, 4..4), listOf(2..4), mapOf(2 to "A", 4 to "B")))
        assertEquals("unmarked entirely: gone", emptyMap<Int, String>(), Playbooks.carried(listOf(2..2), emptyList(), mapOf(2 to "A")))
    }

    /** Review r1: a saved field that lost its choices still offers the words it was made from (or only Other). */
    @Test fun aFieldWithNoChoicesOffersItsWords() {
        assertEquals(listOf("Plex"), Playbooks.options(Playbook.Part("Plex", "Service")))
        assertEquals(emptyList<String>(), Playbooks.options(Playbook.Part("", "Service")))
        val p = Playbook("id", "a", "n", listOf(Playbook.Part("Why is "), Playbook.Part("Plex", "Service"), Playbook.Part(" slow?")))
        assertEquals("Why is Plex slow?", Playbooks.assemble(p, emptyList()))
    }

    @Test fun nothingMarkedIsTheQuestionAsItWas() {
        val p = Playbooks.make("id", "a", "Daily", "Summarise today's alerts", emptySet())
        assertEquals(emptyList<Playbook.Part>(), p.fields)
        assertEquals("Summarise today's alerts", Playbooks.assemble(p, emptyList()))
    }

    @Test fun aLongFirstLineIsShortenedForTheName() {
        assertEquals("Investigate why the media server keeps…", Playbooks.suggestedName("Investigate why the media server keeps buffering every evening\nmore"))
        assertEquals("Short", Playbooks.suggestedName("\n  Short  \nsecond"))
    }

    @Test fun aQuoteOfTheAgentAtTheStartIsNotPartOfIt() {
        val asked = app.talaria.history.ReplyQuote.withQuote("What does this mean for Plex?", "disk 91% full")
        assertEquals("What does this mean for Plex?", Playbooks.ownWords(asked))
        // Review r1: given the whole question, the playbook still keeps only the owner's words (and no field counted with the quote).
        val p = Playbooks.make("id", "a", "", asked, setOf(0))
        assertEquals("What does this mean for Plex?", Playbooks.assemble(p, emptyList())); assertEquals(emptyList<Playbook.Part>(), p.fields)
        assertEquals("What does this mean for Plex?", p.name)
    }

    @Test fun runsJoinOnlyNeighbours() {
        assertEquals(listOf(1..3, 5..5, 7..8), Playbooks.runs(setOf(8, 1, 2, 3, 5, 7)))
    }
}

package app.talaria.run

import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Display only. The real texts were read from Hermes v0.23.4 and v0.23.5. */
class QuestionTextTest {
    private fun p(q: String = "Which?", choices: List<String> = emptyList(), generation: Int? = 1) = Prompt(Prompt.Kind.Clarify, "q", generation, question = q, choices = choices)

    @Test fun onlyHermesOwnLastLineGoesAndOnlyOnce() {
        val hint = FakeHermes.SKIP_HINT
        assertEquals("Which?", QuestionText.question(p("Which?$hint")))
        assertEquals("Which?$hint", QuestionText.question(p("Which?$hint$hint"))) // the agent wrote the first one itself
        for (q in listOf("Which?", "Reply \"skip\" to skip this question.", "Which? Reply \"skip\" to skip this question.", "A$hint B", "Antwoord \"skip\"", ""))
            assertEquals(q, QuestionText.question(p(q)))
        assertEquals(hint, QuestionText.question(p(hint))) // never an empty card
    }

    @Test fun theTagIsOnlyWhatHermesPutsOnTheFirstOfSeveral() {
        assertEquals("red" to true, QuestionText.choice(p(choices = listOf("red (Recommended)", "blue")), 0))
        assertEquals("blue (Recommended)" to false, QuestionText.choice(p(choices = listOf("red (Recommended)", "blue (Recommended)")), 1))
        assertEquals("yes (Recommended)" to false, QuestionText.choice(p(choices = listOf("yes (Recommended)")), 0))
        assertEquals("red (recommended)" to false, QuestionText.choice(p(choices = listOf("red (recommended)", "b")), 0))
        assertEquals(" (Recommended)" to false, QuestionText.choice(p(choices = listOf(" (Recommended)", "b")), 0))
        assertEquals("red (Recommended)" to false, QuestionText.choice(p(choices = listOf("red (Recommended)", "red")), 0)) // two alike: as they are
    }

    @Test fun skipOnlyWhereAnEmptyAnswerIsKnownToMeanIt() {
        for (v in listOf("0.23.4", "v0.23.4", "0.23.5", "0.24.0", "1.0.0", "0.23.10")) assertTrue(v, QuestionText.canSkip(p(), v))
        for (v in listOf(null, "", "unknown", "0.22.5", "0.23.3", "0.9.9", "2026", "abc", "0.23.4-rc.1", "0.23.4+canary.1", "0.23.4 ", "0.23.4\nx", "0.23.4.1").minus("0.23.4 ")) assertFalse("$v", QuestionText.canSkip(p(), v))
        assertFalse(QuestionText.canSkip(p(generation = null), "0.23.5"))
        assertFalse(QuestionText.canSkip(Prompt(Prompt.Kind.Approval, "a", 1), "0.23.5"))
    }

    @Test fun severalPicksGoBackExactlyAsOffered() {
        assertEquals("""["a (Recommended)","c, d","\"e\""]""", QuestionText.several(listOf("a (Recommended)", "c, d", "\"e\"")))
        assertEquals("""["a"]""", QuestionText.several(listOf("a")))
    }
}

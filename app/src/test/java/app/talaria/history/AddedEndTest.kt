package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.history.AddedWords.State
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #223: what the end of a task makes of the words added to it: offered to be sent only if Hermes surely doesn't have them. */
class AddedEndTest {
    private var next = 100L
    private fun row(role: String, text: String, kind: String? = null, call: String? = null, at: Double = 1_000.0) =
        """{"id":${next++},"role":"$role","content":${kotlinx.serialization.json.JsonPrimitive(text)},"timestamp":$at""" + (kind?.let { ""","display_kind":"$it"""" } ?: "") + (call?.let { ""","tool_calls":[{"id":"$it","type":"function","function":{"name":"terminal","arguments":"{}"}}]""" } ?: "") + "}"
    private fun rows(vararg r: String): List<MessageDto> = HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), r.joinToString(",", "[", "]"))
    private fun steer(words: String) = row("user", "[OUT-OF-BAND USER MESSAGE — a direct message from the user]\n$words\n[/OUT-OF-BAND USER MESSAGE]", "steer")
    private fun q(text: String = "go") = row("user", text, "internal_notification")
    private fun a(text: String, call: String? = null) = row("assistant", text, call = call)
    private fun added(id: String, words: String) = AddedWords(id, words, 1_000_000L, "t", 99, asked = "go", until = 1_010_000L)
    private fun settle(all: List<AddedWords>, rows: List<MessageDto>, questions: Set<String> = emptySet()) = AddedRows.settle(all, rows, over = true, questions)
    private fun end(all: List<AddedWords>, rows: List<MessageDto>, gone: Boolean = true) = AddedRows.ended(settle(all, rows), rows) { gone }
    private fun states(l: List<AddedWords>) = l.map { it.state }

    @Test fun offeredOnlyWithoutAnyRow() {
        val w = listOf(added("a", "Which one?"))
        end(w, rows(q(), a("Done."))).let { assertEquals(listOf("a"), it.lost.map { l -> l.id }); assertEquals(emptyList<AddedWords>(), it.all) }
        for (r in listOf(rows(q(), row("user", "Which one?"), a("ok")), rows(q(), a("x"), q("before\nWhich one?\nafter"), a("ok")), rows(q(), a("", "c1"), row("user", "Which one?"), a("ok"))))
            end(w, r).let { assertEquals(emptyList<AddedWords>(), it.lost); assertEquals("held, nobody can say", listOf(State.Unsure), states(it.all)) }
        assertEquals("a part of a line is something else", 1, end(w, rows(q(), a("x"), q("Which one? This one"))).lost.size)
        assertEquals("an older row too", 1, end(listOf(added("a", "Which one?").copy(after = 500)), rows(q("Which one?"), a("x"))).lost.size)
        end(w, rows(q(), a("x")), gone = false).let { assertEquals(listOf(State.Left), states(it.all)); assertEquals(0, it.lost.size) }
    }

    /** Two of the same, one row: the second is surely not there, unless the first only may have been added. */
    @Test fun aRowIsOneMessagesOnly() {
        val r = rows(q(), steer("Hurry"), a("ok")); val two = listOf(added("a", "Hurry"), added("b", "Hurry"))
        end(two, r).let { assertEquals(listOf("b"), it.lost.map { l -> l.id }); assertEquals(listOf(State.Read), states(it.all)) }
        end(listOf(two[0].copy(unsure = true), two[1]), r).let { assertEquals(emptyList<AddedWords>(), it.lost); assertEquals(listOf(State.Read, State.Unsure), states(it.all)) }
    }

    @Test fun whateverIsJoinedIsFound() {
        assertEquals(listOf(State.Read), states(settle(listOf(added("a", "W")), rows(q(), steer("W\nW"), a("ok")))))
        assertEquals(listOf(State.Read), states(settle(listOf(added("a", "two")), rows(q(), a("done"), row("user", "one\ntwo"), a("ok")))))
        // The second is found in what the first left of the row.
        val r = rows(q(), steer("one\ntwo"), a("ok")); val known = settle(listOf(added("b", "two")), r)
        val both = settle(listOf(added("a", "one").copy(unsure = true)) + known, r)
        assertEquals(listOf(State.Read, State.Read), states(both)); assertEquals(1, both.map { it.row }.distinct().size)
        assertEquals("and nothing twice", listOf(State.Read, State.Waiting), states(settle(known + added("c", "two").copy(unsure = true), r)))
    }

    /** A row without Hermes's mark looks like a question from elsewhere, or like an older one that Hermes wrote again. */
    @Test fun aPlainRowCountsOnlyWhileTheTaskRan() {
        fun plain(at: Double = 1_005.0) = rows(q(), a("done"), row("user", "Which one?", at = at), a("ok"))
        val w = added("a", "Which one?")
        assertEquals(listOf(State.Read), states(settle(listOf(w), plain())))
        assertEquals("after its task", listOf(State.Waiting), states(settle(listOf(w), plain(1_020.0))))
        assertEquals("never for an unsure one", listOf(State.Waiting), states(settle(listOf(w.copy(unsure = true)), plain())))
        assertEquals("a question of this phone's", listOf(State.Waiting), states(settle(listOf(w), plain(), setOf("Which one?"))))
        assertEquals("its own task's question", listOf(State.Waiting), states(settle(listOf(w.copy(asked = "Which one?")), plain())))
        assertEquals("a marked one settles an unsure one", listOf(State.Read), states(settle(listOf(w.copy(unsure = true)), rows(q(), a("", "c1"), steer("Which one?"), a("ok")))))
    }

    /** A card that stays shows what its task read; the chat's own row beside it doesn't say it again, also with a new id after a shortening. */
    @Test fun notTwiceBesideItsCard() {
        val card = app.talaria.run.RunUi(localId = "t", agentId = "x", sessionId = "s", userText = "go", startedAtMs = 990_000, endedAtMs = 1_010_000, added = listOf(added("a", "one").copy(state = State.Read, row = "7"), added("b", "two").copy(state = State.Read, row = "7")))
        fun shown(vararg r: String, s: app.talaria.run.RunUi = card) = AddedRows.notTwice(Transcript.turns(rows(*r)), listOf(s)).map { it.userText to it.answer }
        val again = arrayOf(row("user", "one\ntwo"), a("Both are fine."))
        assertEquals("what follows it stays", listOf(null to "Both are fine."), shown(*again))
        assertEquals("alone it goes", emptyList<Any>(), shown(row("user", "one\ntwo")))
        assertEquals("not read in that task", listOf("one\ntwo" to "Both are fine."), shown(*again, s = card.copy(added = card.added.map { it.copy(row = null) })))
        assertEquals("asked later", 1, shown(row("user", "one\ntwo", at = 1_100.0)).size)
        assertEquals("a task's question", 1, shown(q("one\ntwo")).size)
        assertEquals("other words with it", 1, shown(row("user", "one\ntwo\nthree")).size)
    }

    @Test fun wholeLinesOnly() {
        assertTrue(AddedRows.holds("one\nok\ntwo", "ok")); assertTrue(AddedRows.holds("a\nb\nc", "b\nc")); assertFalse(AddedRows.holds("look at it", "ok")); assertFalse(AddedRows.holds("anything", " "))
    }
}

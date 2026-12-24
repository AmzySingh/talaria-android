package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTest {
    private fun rows(json: String) = HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), json)

    private val sample = rows("""[
      {"id":1,"role":"user","content":"Check disk","timestamp":100},
      {"id":2,"role":"assistant","content":"Looking.","tool_calls":[{"id":"c1","type":"function","function":{"name":"terminal","arguments":"{\"command\":\"df -h\"}"}}],"timestamp":101},
      {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"terminal","content":"/dev/sda1 72%","timestamp":103},
      {"id":4,"role":"assistant","content":"","tool_calls":[{"id":"c2","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"/etc/fstab\"}"}}],"timestamp":104},
      {"id":5,"role":"tool","tool_call_id":"c2","content":"{\"error\":\"permission denied\"}","timestamp":105},
      {"id":6,"role":"system","content":"","display_kind":"hidden","timestamp":105},
      {"id":7,"role":"assistant","content":"Disk is at 72%.","timestamp":110},
      {"id":8,"role":"user","content":[{"type":"text","text":"Thanks"},{"type":"image_url","image_url":{"url":"x"}}],"timestamp":200},
      {"id":9,"role":"assistant","content":"You're welcome.","timestamp":201}
    ]""")

    @Test fun turnsFromHistory() {
        val t = Transcript.turns(sample)
        assertEquals(2, t.size)
        val first = t[0]
        assertEquals("Check disk", first.userText)
        assertEquals("Disk is at 72%.", first.answer)
        assertEquals(listOf("Note", "Tool", "Tool"), first.log.map { it::class.simpleName })
        val tools = first.log.filterIsInstance<LogItem.Tool>()
        assertEquals("df -h", tools[0].label); assertEquals("/dev/sda1 72%", tools[0].output); assertEquals(StepStatus.Ok, tools[0].status)
        assertEquals("/etc/fstab", tools[1].label); assertEquals(StepStatus.Fail, tools[1].status)
        assertEquals(10.0, first.endedAt!! - first.startedAt!!, 0.0)
        assertEquals(1, t[1].userImages)
    }

    /** #159: a row can hold a picture and also name where the agent keeps it: that is one picture, not two. */
    @Test fun aPictureHeldAndNamedIsCountedOnce() {
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","content":[{"type":"text","text":"Look\n\n[Image attached at: /srv/a.png]"},{"type":"image_url"}]}]""")).single()
        assertEquals("Look", t.userText); assertEquals(1, t.userImages)
        assertEquals("only named", 2, Transcript.turns(rows("""[{"id":1,"role":"user","content":"Look\n\n[Image attached at: /srv/a.png]\n[Image attached at: /srv/b.png]\n[screenshot]\n[screenshot]"}]""")).single().userImages)
    }

    @Test fun longOutputKeepsAShortPreviewAndPointsAtTheRow() {
        val raw = "{\\\"output\\\":\\\"" + "x".repeat(105_000) + "\\\",\\\"exit_code\\\":0}"
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","content":"q"},
          {"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c","function":{"name":"terminal","arguments":"{}"}}]},
          {"id":3,"role":"tool","tool_call_id":"c","content":"$raw"}]""")).single().log.single() as LogItem.Tool
        assertEquals(500, t.output.length)
        assertEquals("3", t.fullKey)
        assertEquals("an exit code of 0 isn't said (READ-3)", 105_000, t.fullLength)
    }

    @Test fun aShortenedCachedRowNeverReplacesTheFullOne() {
        val full = MessageDto(id = kotlinx.serialization.json.JsonPrimitive(1), role = "tool", content = kotlinx.serialization.json.JsonPrimitive("whole"))
        val cut = full.copy(content = kotlinx.serialization.json.JsonPrimitive("who"), talaria_cut = 5)
        assertEquals("whole", Transcript.merge(listOf(full), listOf(cut)).single().text)
        assertEquals("whole", Transcript.merge(listOf(cut), listOf(full)).single().text)
    }

    @Test fun mergeDedupesAndSorts() {
        val a = sample.subList(4, 9); val b = sample.subList(0, 6)
        assertTrue(Transcript.overlaps(a, b))
        assertEquals((1..9).map { it.toString() }, Transcript.merge(a, b).map { it.key })
        assertTrue(!Transcript.overlaps(sample.subList(0, 2), sample.subList(5, 9)))
    }

    @Test fun previewFallsBackToFirstKnownArg() {
        assertEquals("needle", Transcript.preview("search_files", """{"pattern":"needle"}"""))
        assertEquals("q", Transcript.preview("mystery", """{"query":"q"}"""))
        assertEquals("mystery", Transcript.preview("mystery", """{"zzz":1}"""))
        assertEquals("not json", Transcript.preview("t", "not json"))
    }

    /** Hermes v1.0.0 sends the questions to the owner as a list; before that there was one. */
    @Test fun aQuestionToTheOwnerIsReadFromBothForms() {
        val list = """{"questions":[{"question":"Which server first?","choices":["web","db"]},{"question":"And when?"}]}"""
        assertEquals("Which server first?", Transcript.preview("clarify", list)); assertEquals("Which server first?\nAnd when?", Transcript.whole("clarify", list))
        assertEquals("Now?", Transcript.preview("clarify", """{"question":"Now?"}""")); assertEquals("clarify", Transcript.preview("clarify", """{"questions":[]}"""))
    }
}

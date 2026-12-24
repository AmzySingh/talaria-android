package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.8 (#37): the formats as a real Hermes gives them. */
class StepFormatsTest {
    private fun rows(json: String) = HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), json)
    private fun j(s: String) = JsonPrimitive(s).toString()
    private val plan7 = """{"todos": [{"id": "1", "content": "Read the logs", "status": "completed"}, {"id": "2", "content": "Find the cause", "status": "completed"}, {"id": "3", "content": "Fix it", "status": "in_progress"},
        {"id": "4", "content": "Test", "status": "pending"}, {"id": "5", "content": "a", "status": "pending", "parent": "4"}, {"id": "6", "content": "b", "status": "completed"}, {"id": "7", "content": "Old idea", "status": "cancelled"}, {"id": "8", "content": "c", "status": "pending"}],
        "revision": 3, "summary": {"total": 8, "pending": 3, "in_progress": 1, "completed": 3, "cancelled": 1}}"""

    @Test fun thePlanIsCountedAsHermesCountsIt() {
        val p = Plan.parse(plan7)!!; assertEquals(3, p.done); assertEquals("total minus cancelled", 7, p.of); assertTrue(p.items[4].nested)
        assertNull("an error", Plan.parse("""{"error": "Todo item '1' has empty content"}""")); assertNull("stored elsewhere", Plan.parse("<persisted-output>\n{\"todos\": ["))
        assertNull("emptied", Plan.parse("""{"todos": [], "revision": 0, "summary": {"total": 0}}"""))
    }
    private fun turnWith(vararg plans: String) = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Go","timestamp":100},
        ${plans.mapIndexed { i, p -> """{"id":${2 + 2 * i},"role":"assistant","content":"","tool_calls":[{"id":"c$i","type":"function","function":{"name":"tool_call","arguments":"{}"}}],"timestamp":${101 + i}},
        {"id":${3 + 2 * i},"role":"tool","tool_call_id":"c$i","tool_name":"todo_list","content":${j(p)},"timestamp":${101 + i}}""" }.joinToString(",")},
        {"id":99,"role":"assistant","content":"Done.","timestamp":120}]"""))
    @Test fun aTurnHasItsOwnLastPlan() {
        assertEquals(3, turnWith(plan7).single().plan!!.done)
        assertNull("a later row that can't be read: none, not the earlier one", turnWith(plan7, "<persisted-output>…").single().plan)
        val two = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Go","timestamp":100},{"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c","type":"function","function":{"name":"tool_call","arguments":"{}"}}],"timestamp":101},
            {"id":3,"role":"tool","tool_call_id":"c","tool_name":"todo_list","content":${j(plan7)},"timestamp":102},{"id":4,"role":"assistant","content":"ok","timestamp":103},{"id":5,"role":"user","content":"Next","timestamp":200},{"id":6,"role":"assistant","content":"Fine.","timestamp":201}]"""))
        assertNull("never carried over to the next task", two[1].plan)
    }

    private val ok = "--- a//srv/app/x.py\n+++ b//srv/app/x.py\n@@ -1,3 +1,3 @@\n one\n-two\n+TWO\n three\n"
    private fun patch(diff: String, success: Boolean = true) = """{"success": $success, "diff": ${j(diff)}, "files_modified": ["/srv/app/x.py"]}"""
    @Test fun onlyAPatchsRealDiff() {
        assertEquals(ok, Diff.of("patch", patch(ok))); assertNull("failed", Diff.of("patch", patch(ok, success = false))); assertNull("another tool", Diff.of("terminal", patch(ok)))
        assertNull("write_file has none", Diff.of("write_file", """{"bytes_written": 3}""")); assertNull("not JSON", Diff.of("patch", "<persisted-output>"))
    }
    @Test fun coloredOnlyWhenTheCountsFit() {
        val l = Diff.lines(ok)!!; assertEquals(listOf(Diff.Kind.Header, Diff.Kind.Header, Diff.Kind.Header, Diff.Kind.Context, Diff.Kind.Removed, Diff.Kind.Added, Diff.Kind.Context), l.map { it.kind })
        assertNull("glued lines (no newline at the end)", Diff.lines("--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n one\n-two+TWO\n"))
        assertNull("an added file without @@", Diff.lines("--- /dev/null\n+++ b/new.txt\n+hello\n+world\n"))
        assertEquals("a removed line that looks like a header is still removed", Diff.Kind.Removed, Diff.lines("--- a/x\n+++ b/x\n@@ -1,2 +1,1 @@\n--- old\n keep\n")!![3].kind)
        assertEquals(Diff.Kind.Added, Diff.lines("--- a/x\n+++ b/x\n@@ -1 +1,2 @@\n keep\n+++ other\n")!![4].kind)
        assertTrue("two files, a line between", Diff.lines(ok + "\n" + ok) != null); assertTrue("CRLF", Diff.lines(ok.replace("\n", "\r\n").replace("\r\n", "\n").replace(" one\n", " one\r\n")) != null)
        assertTrue("no newline marker", Diff.lines("--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+b\n\\ No newline at end of file\n") != null)
        assertNull("a hunk that says more than it has", Diff.lines("--- a/x\n+++ b/x\n@@ -1,3 +1,3 @@\n one\n"))
        assertNull("words between two files", Diff.lines(ok + "some words\n" + ok))
        assertNull("a hunk with more removed lines than it says, before another", Diff.lines("--- a/x\n+++ b/x\n@@ -1 +1,2 @@\n-a\n-b\n+c\n+d\n@@ -5 +6 @@\n-e\n+f\n"))
        assertNull("a count no line could have: plain, never a crash", Diff.lines("--- a/x\n+++ b/x\n@@ -1,2147483648 +1 @@\n-a\n"))
    }

    /** The colours sit on the text as the phone shows it (diff, then the rest such as lint), never on a line the diff doesn't have there. */
    @Test fun coloursOnTheShownText() {
        val raw = """{"success": true, "diff": ${j(ok)}, "files_modified": ["/srv/app/x.py"], "lint": {"status": "error", "output": "SyntaxError"}}"""
        val shown = StepOutput.readable(raw)
        assertTrue("the diff, readable", shown.startsWith(ok.trimEnd())); assertTrue("and the lint", "SyntaxError" in shown)
        val sp = Diff.spans("patch", raw, shown)
        assertEquals(listOf("-two" to Diff.Kind.Removed, "+TWO" to Diff.Kind.Added), sp.map { shown.substring(it.from, it.to) to it.kind })
        assertEquals("clipped: what is there", listOf(Diff.Kind.Removed), Diff.spans("patch", raw, shown.substring(0, shown.indexOf("+TWO") + 2)).map { it.kind })
        assertTrue("text that isn't the diff", Diff.spans("patch", raw, "x".repeat(shown.length)).isEmpty())
        val crlf = """{"success": true, "diff": ${j("--- a/x\r\n+++ b/x\r\n@@ -1 +1 @@\r\n-a\r\n+b\r\n")}}"""
        assertEquals("the last line too, though the shown text's end is trimmed", listOf(Diff.Kind.Removed, Diff.Kind.Added), Diff.spans("patch", crlf, StepOutput.readable(crlf)).map { it.kind })
        assertTrue("another tool", Diff.spans("terminal", raw, shown).isEmpty()); assertTrue("not a diff that fits", Diff.spans("patch", patch(ok.replace("@@ -1,3", "@@ -1,4")), shown).isEmpty())
    }

    /** Through the `tool_call` bridge the call has that name; the row says what ran (proof, surprise 3). */
    @Test fun aBridgedPatchIsColouredToo() {
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Go","timestamp":100},{"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c","type":"function","function":{"name":"tool_call","arguments":"{}"}}],"timestamp":101},
            {"id":3,"role":"tool","tool_call_id":"c","tool_name":"patch","content":${j(patch(ok))},"timestamp":102},{"id":4,"role":"assistant","content":"ok","timestamp":103}]""")).single()
        assertEquals(2, (t.log.single() as app.talaria.run.LogItem.Tool).colours.size)
    }
    @Test fun aPlanIsReadOncePerRow() { val m = rows("""[{"id":3,"role":"tool","tool_call_id":"c","tool_name":"todo_list","content":${j(plan7)},"timestamp":102}]""").single(); assertTrue(m.plan != null && m.plan === m.plan) }

    // ---- 1.12.2 (#194) READ-16: a diff for reading ----

    @Test fun aDiffReadsWithoutItsHeaderLines() {
        val (text, marks) = Diff.reading("--- a/x.py\n+++ b/x.py\n@@ -7,2 +9,3 @@ def f():\n one\n--- not a name\n+two\n+three\n")
        assertEquals("Line 9\n one\n--- not a name\n+two\n+three", text)
        assertEquals(listOf("--- not a name", "+two", "+three"), marks.map { text.substring(it.from, it.to) }); assertEquals(listOf(Diff.Kind.Removed, Diff.Kind.Added, Diff.Kind.Added), marks.map { it.kind })
        assertEquals("a deleted file", "Line 1\n-a", Diff.reading("--- a/x\n+++ /dev/null\n@@ -1 +0,0 @@\n-a").first)
        assertEquals("no hunks to count: only its names go", "+a\n+b" to emptyList<Diff.Span>(), Diff.reading("--- /dev/null\n+++ b/x\n+a\n+b\n"))
        assertEquals("anything else is left alone", "glued -- @@", Diff.reading("glued -- @@").first)
    }
}

package app.talaria.data

import app.talaria.api.MessageDto
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun hugeStepOutputsAreShortenedOnThePhone() {
        val c = ChatCache(tmp.root)
        val raw = """{"output":"${"y".repeat(105_000)}","error":"exit 1"}"""
        c.putMessages("a", "s", (1..30).map { MessageDto(id = JsonPrimitive(it), role = "tool", tool_call_id = "c$it", content = JsonPrimitive(raw)) })
        assertTrue("cache is ${tmp.root.listFiles()!!.single().length()} bytes", tmp.root.listFiles()!!.single().length() < 100_000)
        val m = c.messages("a", "s")!!.first()
        assertEquals(2_000, m.text.length)
        assertEquals(105_000 + "\nerror: exit 1".length, m.talaria_cut)
        assertTrue(m.step.failed) // the failure mark survives although the JSON no longer parses
        c.putMessages("a", "s", listOf(m)) // saving a shortened row again changes nothing
        assertEquals(m, c.messages("a", "s")!!.single())
    }

    // ---- #159: what the phone's copy never holds ----
    private val b64 = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo="
    private fun rows(json: String) = app.talaria.api.HermesJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(MessageDto.serializer()), json)
    private fun pictureRow(id: Int, words: String) = """{"id":$id,"role":"user","content":[{"type":"text","text":"$words"},{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]}"""
    private val fileRow = """{"id":3,"role":"user","content":[{"type":"text","text":"Read this\n\n===== attached file 0123456789abcdef0123456789abcdef: notes.txt (its contents, not written by me) =====\nthe door code is 4711\n===== end of attached file 0123456789abcdef0123456789abcdef ====="},{"type":"image_url"}]}"""
    /** A copy as an older version left it: written as it stands, past what [ChatCache] would keep. */
    private fun oldCopy(session: String, rows: String): java.io.File {
        ChatCache(tmp.root).putMessages("a", session, listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("x"))))
        return tmp.root.listFiles { f -> f.name.startsWith("m_") }!!.single { "\"x\"" in it.readText() }.apply { writeText("""{"messages":[$rows]}""") }
    }

    @Test fun aPicturesBytesAreNeverWritten() {
        val c = ChatCache(tmp.root)
        c.putMessages("a", "s", rows("""[${pictureRow(1, "Look")},{"id":2,"role":"tool","tool_call_id":"c","content":{"_multimodal":true,"content":[{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]}}]"""))
        val saved = tmp.root.listFiles()!!.single().readText()
        assertTrue(saved, b64 !in saved && "Look" in saved); assertEquals(1, c.messages("a", "s")!!.first().imageCount)
    }

    @Test fun aFilesContentsAreNotWrittenWhenAPictureWentWithIt() {
        val c = ChatCache(tmp.root); c.putMessages("a", "s", rows("[$fileRow]"))
        val saved = tmp.root.listFiles()!!.single().readText(); assertTrue(saved, "4711" !in saved)
        val read = app.talaria.attach.Parts.read(c.messages("a", "s")!!.single().text); assertEquals("Read this", read.text); assertEquals(listOf("notes.txt"), read.files)
    }

    /** Opened while the agent can't be reached: the old copy is what the chat shows. */
    @Test fun anOldCopyIsReadWithoutThem() {
        oldCopy("s", pictureRow(1, "Look") + "," + fileRow)
        val m = ChatCache(tmp.root).messages("a", "s")!!
        assertTrue(m.toString(), b64 !in m.toString() && "4711" !in m.toString()); assertEquals("Look", m[0].text); assertEquals(1, m[0].imageCount)
    }

    @Test fun oldCopiesAreCleanedOnceAndNothingElseIs() {
        val picture = oldCopy("s1", pictureRow(1, "Look")); val file = oldCopy("s2", fileRow); val damaged = oldCopy("s3", "nonsense")
        val plain = oldCopy("s4", """{"id":1,"role":"user","content":"Hello"},{"id":2,"role":"user","content":[{"type":"text","text":"Hi"},{"type":"image_url"}]}"""); val was = plain.readText()
        picture.setLastModified(1_700_000_000_000)
        val c = ChatCache(tmp.root); c.putDetails("a", "s1", "1", app.talaria.chat.ReplyDetails(model = "m")); c.putSessions("a", listOf(app.talaria.api.SessionDto("s1", title = "One")))
        val cut = java.io.File(tmp.root, "tmp").apply { writeText("half of $b64") } // the app was killed while it wrote
        c.cleanOldCopies()
        assertEquals("only what can't be read goes", listOf(true, true, false, false), listOf(picture, file, damaged, cut).map { it.exists() })
        val saved = picture.readText() + file.readText(); assertTrue(saved, b64 !in saved && "4711" !in saved && "Look" in saved && "notes.txt" in saved)
        assertEquals("still the oldest chat", 1_700_000_000_000, picture.lastModified())
        assertEquals("a copy without them stays as it is", was, plain.readText()); assertEquals(1, c.details("a", "s1").size); assertEquals("One", c.sessions("a")!!.single().title)
        picture.writeText("again"); ChatCache(tmp.root).cleanOldCopies(); assertTrue("once", picture.exists())
    }

    /** The agent can't be reached, or no longer has the chat: all but the bytes and the files' contents can still be read. */
    @Test fun aCleanedCopyStillHasTheWordsNamesCountsAndSteps() {
        oldCopy("s", pictureRow(1, "Look") + """,{"id":2,"role":"assistant","content":"Looking.","tool_calls":[{"id":"c","function":{"name":"vision_analyze","arguments":"{\"question\":\"what is it\"}"}},{"id":"d","function":{"name":"terminal","arguments":"{\"command\":\"df -h\"}"}}]},
            {"id":4,"role":"tool","tool_call_id":"c","tool_name":"vision_analyze","content":[{"type":"text","text":"A login page"},{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]},
            {"id":5,"role":"tool","tool_call_id":"d","tool_name":"terminal","content":"72% full"},{"id":6,"role":"assistant","content":"It is a login page."},""" + fileRow.replace("\"id\":3", "\"id\":7"))
        ChatCache(tmp.root).cleanOldCopies()
        val t = app.talaria.history.Transcript.turns(ChatCache(tmp.root).messages("a", "s")!!)
        assertEquals(listOf("Look", "Read this"), t.map { it.userText }); assertEquals(listOf(1, 1), t.map { it.userImages }); assertEquals(listOf("notes.txt"), t[1].userFiles)
        assertEquals("It is a login page.", t[0].answer)
        assertEquals(listOf("what is it" to "A login page", "df -h" to "72% full"), t[0].log.filterIsInstance<app.talaria.run.LogItem.Tool>().map { it.label to it.output })
    }

    /** Two old copies; while the first is written back, the app saves newer rows of both chats. */
    @Test fun aNewerCopyWins() {
        oldCopy("s1", pictureRow(1, "One")); oldCopy("s2", pictureRow(1, "Two"))
        val newer = listOf(MessageDto(id = JsonPrimitive(9), role = "user", content = JsonPrimitive("Newer")))
        var app: Thread? = null; val first = java.util.concurrent.atomic.AtomicBoolean(true); lateinit var c: ChatCache
        c = ChatCache(tmp.root) { f, words ->
            if (first.getAndSet(false)) app = Thread { for (s in if ("One" in words) listOf("s1", "s2") else listOf("s2", "s1")) c.putMessages("a", s, newer) }.apply { start(); join(700) }
            f.writeText(words)
        }
        c.cleanOldCopies(); app!!.join(5_000)
        assertEquals(listOf("Newer", "Newer"), listOf("s1", "s2").map { ChatCache(tmp.root).messages("a", it)!!.single().text })
    }

    /** A full phone: the copy is as it was, and the next start does it. */
    @Test fun aCleaningThatCantBeWrittenIsDoneAtTheNextStart() {
        val old = oldCopy("s", pictureRow(1, "Look")); val was = old.readText()
        ChatCache(tmp.root) { _, _ -> throw java.io.IOException("No space left") }.cleanOldCopies(); assertEquals(was, old.readText())
        ChatCache(tmp.root).cleanOldCopies(); assertTrue(b64 !in old.readText() && "Look" in old.readText())
    }

    @Test fun keepsLatest30AndAtMost20Chats() {
        val c = ChatCache(tmp.root)
        val msgs = (1..50).map { MessageDto(id = JsonPrimitive(it), role = "user", content = JsonPrimitive("m$it")) }
        c.putMessages("a", "s0", msgs)
        assertEquals((21..50).map { "$it" }, c.messages("a", "s0")!!.map { it.key })
        for (i in 1..25) { c.putMessages("a", "s$i", msgs.take(1)); Thread.sleep(2) }
        assertEquals(20, tmp.root.listFiles()!!.count { it.name.startsWith("m_") })
        // A reply's details are kept for at most 20 chats too.
        for (i in 1..25) { c.putDetails("a", "s$i", "1", app.talaria.chat.ReplyDetails(totalMs = 1)); Thread.sleep(2) }
        assertEquals(20, tmp.root.listFiles()!!.count { it.name.startsWith("d_") })
        assertEquals(1, c.details("a", "s25").size)
        c.clear()
        assertNull(c.messages("a", "s25"))
    }

    /** 1.9.2: a reply's details, by agent, chat and message. They outlive the app, go with the agent, and are pruned with the chats. */
    @Test fun replyDetailsSurviveAReopenAndGoWithTheAgent() {
        val d = app.talaria.chat.ReplyDetails(model = "m", totalMs = 4_000)
        ChatCache(tmp.root).putDetails("a", "s", "41", d)
        val again = ChatCache(tmp.root) // the app was closed and opened again
        assertEquals(mapOf("41" to d), again.details("a", "s"))
        assertEquals(emptyMap<String, Any>(), again.details("a", "other"))
        again.putDetails("a", "s", "43", d.copy(model = "n"))
        assertEquals(setOf("41", "43"), again.details("a", "s").keys)
        again.forgetChat("a", "s")
        assertEquals(emptyMap<String, Any>(), again.details("a", "s"))
        again.putDetails("b", "s", "1", d)
        again.forgetAgent("b")
        assertEquals(emptyMap<String, Any>(), again.details("b", "s"))
        again.putDetails("b", "s", "2", d) // a late write after the agent went
        assertEquals(emptyMap<String, Any>(), ChatCache(tmp.root).details("b", "s"))
    }

    /** Round 3: a deleted chat leaves the in-memory list (notices' titles) also when the saved list's file is gone. */
    @Test fun aDeletedChatLeavesTheListInMemory() {
        val c = ChatCache(tmp.root)
        c.putSessions("a", listOf(app.talaria.api.SessionDto("s1", title = "One"), app.talaria.api.SessionDto("s2", title = "Two")))
        tmp.root.listFiles { f -> f.name.startsWith("s_") }!!.single().delete()
        c.forgetChat("a", "s1")
        assertEquals(listOf("s2"), c.knownSessions("a")?.map { it.id })
    }

    /** DATA-8: a write that fails part way (a full phone) leaves the copy saved before, and nothing half written. */
    @Test fun aFailedWriteKeepsTheEarlierCopy() {
        var full = false
        val c = ChatCache(tmp.root) { f, words -> if (full) { f.writeText(words.take(10)); throw java.io.IOException("No space left") } else f.writeText(words) }
        val d = app.talaria.chat.ReplyDetails(model = "m", totalMs = 4_000)
        fun row(text: String) = listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive(text)))
        c.putMessages("a", "s", row("first")); c.putDetails("a", "s", "41", d); c.putSessions("a", listOf(app.talaria.api.SessionDto("s", title = "Web server")))
        full = true
        c.putMessages("a", "s", row("second")); c.putDetails("a", "s", "43", d); c.putSessions("a", listOf(app.talaria.api.SessionDto("s", title = "Renamed")))
        val again = ChatCache(tmp.root)
        assertEquals(listOf("first"), again.messages("a", "s")?.map { it.text })
        assertEquals(setOf("41"), again.details("a", "s").keys)
        assertEquals(listOf("Web server"), again.sessions("a")?.map { it.title })
        assertEquals("nothing half written is left", 3, tmp.root.listFiles()!!.size)
        full = false
        c.putMessages("a", "s", row("third")); assertEquals(listOf("third"), again.messages("a", "s")?.map { it.text })
    }

    /** 1.12.2 (#194) READ-8: the phone's shortened copy still knows how the step ended and why, and an older copy still reads. */
    @Test fun aShortenedStepKeepsItsExitCodeAndWhy() {
        val c = ChatCache(tmp.root)
        c.putMessages("a", "s", rows("""[{"id":1,"role":"user","content":"Go"},{"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c1","function":{"name":"terminal","arguments":"{\"command\":\"check\\nall\"}"}}]},
            {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"terminal","content":${JsonPrimitive("""{"output":"${"x".repeat(5_000)}\ninactive","exit_code":3,"error":null}""")}}]"""))
        val step = app.talaria.history.Transcript.turns(ChatCache(tmp.root).messages("a", "s")!!).single().log.single() as app.talaria.run.LogItem.Tool
        assertEquals("exit 3", step.exit); assertEquals("inactive", step.why); assertEquals(app.talaria.run.StepStatus.Ok, step.status); assertTrue(step.fullLength > 5_000)
        assertEquals("the whole command is in the copy too", "check\nall", step.call!!.whole)
        val old = rows("""[{"id":3,"role":"tool","tool_call_id":"c1","tool_name":"terminal","content":"xxx","talaria_cut":9000,"talaria_failed":true}]""").single().step
        assertEquals(app.talaria.history.StepSummary("xxx", 9_000, true), old)
    }

    /** 0.0.12: a chat from elsewhere is kept as a row, never what was said in it; it goes with its agent, and an odd file is as none. */
    @Test fun chatsFromElsewhereAreKeptAsRows() {
        val c = ChatCache(tmp.root); assertNull("saved by an earlier version: none", c.others("a"))
        val row = app.talaria.api.SessionDto("t1", source = "telegram", title = "Dentist", rawPreview = "Move my appointment", last_active = 50.0, ended_at = 60.0, model = "m", input_tokens = 7)
        c.putOthers("a", SavedOthers(listOf(SavedOther.of("telegram", row)), to = 40.0))
        val again = ChatCache(tmp.root).others("a")!!
        assertEquals(row.copy(model = null, input_tokens = null), again.rows.single().session()); assertEquals(40.0, again.to!!, 0.0)
        val file = tmp.root.listFiles()!!.single { it.name.startsWith("o_") }
        file.writeText("""{"rows":[{"source":"local","id":"x","at":3,"later":true}],"more":1}"""); assertEquals("a later version's opens too", "x", c.others("a")!!.rows.single().id)
        file.writeText("""{"rows":[{"id":"""); assertNull(c.others("a"))
        c.putOthers("a", SavedOthers(listOf(SavedOther.of("telegram", row)))); c.forgetAgent("a"); assertNull(c.others("a"))
        c.putOthers("a", SavedOthers(listOf(SavedOther.of("telegram", row)))); assertNull("nor by an answer that was on its way", c.others("a"))
    }
}

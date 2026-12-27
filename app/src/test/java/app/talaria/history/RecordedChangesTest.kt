package app.talaria.history

import app.talaria.api.MessageDto
import app.talaria.chat.SecondOpinion
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #109: Recorded changes from Hermes v1.0.0's `patch` results, and the second opinion's text. */
class RecordedChangesTest {
    private fun j(s: String) = JsonPrimitive(s).toString()
    private val edit = "--- a//srv/app/x.py\n+++ b//srv/app/x.py\n@@ -1,3 +1,3 @@\n one\n-old\n+new\n three\n"

    /** Replace mode (`file_operations.py`): one file, its own lint result. */
    @Test fun oneFileWithItsCountsAndLint() {
        val c = RecordedChanges.of("""{"success": true, "diff": ${j(edit)}, "files_modified": ["/srv/app/x.py"], "lint": {"status": "error", "output": "x.py:2: SyntaxError"}}""").single()
        assertEquals(FileChange("/srv/app/x.py", FileChange.Kind.Edited, 1, 1, edit, "x.py:2: SyntaxError"), c)
        assertNull("a clean lint isn't a problem", RecordedChanges.of("""{"success": true, "diff": ${j(edit)}, "files_modified": ["/srv/app/x.py"], "lint": {"status": "ok", "output": ""}}""").single().lint)
    }

    /** V4A (`patch_parser.py`): several files, one diff after another, lint by path, a deletion against /dev/null. */
    @Test fun severalFilesEachWithItsOwnPart() {
        val created = "--- a/new.md\n+++ b/new.md\n@@ -0,0 +1,2 @@\n+# Title\n+text\n"
        val deleted = "--- a/old.txt\n+++ /dev/null\n@@ -1,1 +0,0 @@\n-gone\n"
        val diff = listOf(edit.replace("/srv/app/x.py", "src/a.py"), created, deleted).joinToString("\n")
        val cs = RecordedChanges.of("""{"success": true, "diff": ${j(diff)}, "files_modified": ["src/a.py"], "files_created": ["new.md"], "files_deleted": ["old.txt"],
            "lint": {"src/a.py": {"status": "skipped", "message": "no linter"}, "new.md": {"status": "error", "output": "MD001"}}}""")
        assertEquals(listOf("src/a.py" to FileChange.Kind.Edited, "new.md" to FileChange.Kind.Created, "old.txt" to FileChange.Kind.Deleted), cs.map { it.path to it.kind })
        assertEquals(listOf(1 to 1, 2 to 0, 0 to 1), cs.map { it.added to it.removed })
        assertEquals(listOf(null, "MD001", null), cs.map { it.lint })
        assertTrue(cs[2].diff.startsWith("--- a/old.txt") && "-gone" in cs[2].diff && "+# Title" !in cs[2].diff)
    }

    @Test fun nothingIsGuessed() {
        assertTrue("a failed patch changed nothing", RecordedChanges.of("""{"success": false, "error": "no match", "files_modified": ["a"]}""").isEmpty())
        assertTrue(RecordedChanges.of("not json").isEmpty())
        // A diff whose counts don't fit: listed, but no numbers.
        val odd = RecordedChanges.of("""{"success": true, "diff": "--- a/a\n+++ b/a\n@@ -1,5 +1,5 @@\n-x\n", "files_modified": ["a"]}""").single()
        assertNull(odd.added); assertNull(odd.removed)
        // Named with no diff (a move): listed, no numbers.
        assertNull(RecordedChanges.of("""{"success": true, "files_modified": ["a -> b"]}""").single().added)
        assertTrue("a header with no path names nothing", RecordedChanges.of("""{"success": true, "diff": "--- a/\n+++ b/\n@@ -1 +1 @@\n-x\n+y\n"}""").isEmpty())
    }

    /**
     * Review round 1, from Hermes v1.0.0's own output (patch_parser.py `apply_v4a_operations`, `_apply_add`, `_apply_delete`,
     * `_apply_move`; file_tools.py `patch_tool`, which puts every path the patch named, resolved, into `files_modified`).
     */
    @Test fun aV4aPatchAsHermesWritesIt() {
        val add = "--- /dev/null\n+++ b/notes/new.md\n+# Notes\n+--- not a header\n++++ nor this"
        val upd = "--- a/src/app.py\n+++ b/src/app.py\n@@ -1,3 +1,3 @@\n one\n---- removed, looks like a header\n++++ added, looks like one\n three\n"
        val gone = "# Deleted: big.bin"
        val moved = "# Moved: src/old.py -> src/lib/new.py"
        val diff = listOf(add, upd, gone, moved).joinToString("\n")
        val o = """{"success": true, "diff": ${j(diff)},
            "files_modified": ["/work/notes/new.md", "/work/src/app.py", "/work/big.bin", "/work/src/old.py", "/work/src/lib/new.py"],
            "files_created": ["notes/new.md"], "files_deleted": ["big.bin"],
            "lint": {"src/app.py": {"status": "error", "output": "E1"}, "src/old.py": {"status": "error", "output": "E2"}}}"""
        val cs = RecordedChanges.of(o)
        assertEquals(listOf("notes/new.md" to FileChange.Kind.Created, "src/app.py" to FileChange.Kind.Edited, "big.bin" to FileChange.Kind.Deleted, "src/lib/new.py" to FileChange.Kind.Moved), cs.map { it.path to it.kind })
        assertEquals("a new file's lines, without a hunk header", 3 to 0, cs[0].added to cs[0].removed)
        assertEquals("--- and +++ inside a hunk are its lines", 1 to 1, cs[1].added to cs[1].removed)
        assertEquals(listOf(null, "E1", null, "E2"), cs.map { it.lint })
        assertEquals("# Deleted: big.bin\n", cs[2].diff)
        assertEquals("a move, nothing else", 0 to 0, cs[3].added to cs[3].removed)
    }

    /** A moved and edited file is one row, under its new name; a header with a tab after the path, and a deletion against /dev/null. */
    @Test fun aMovedAndEditedFileCountsOnce() {
        val diff = "# Moved: a.py -> b.py\n--- a/b.py\t2026-01-01\n+++ b/b.py\t2026-01-01\n@@ -1 +1 @@\n-x\n+y\n--- a/c.py\n+++ /dev/null\t1970-01-01\n@@ -1 +0,0 @@\n-z\n"
        val cs = RecordedChanges.of("""{"success": true, "diff": ${j(diff)}, "files_modified": ["a.py -> b.py", "c.py"], "lint": {"a.py": {"status": "error", "output": "E"}}}""")
        assertEquals(listOf("b.py" to FileChange.Kind.Moved, "c.py" to FileChange.Kind.Deleted), cs.map { it.path to it.kind })
        assertEquals(1 to 1, cs[0].added to cs[0].removed); assertEquals("E", cs[0].lint)
        assertTrue(cs[0].diff, cs[0].diff.startsWith("# Moved: a.py -> b.py\n--- a/b.py"))

        // Edited before the move (Hermes applies a patch's operations in order): under the old name, then moved. Still one file.
        val before = "--- a/a.py\n+++ b/a.py\n@@ -1 +1 @@\n-x\n+y\n# Moved: a.py -> b.py\n"
        val one = RecordedChanges.of("""{"success": true, "diff": ${j(before)}, "files_modified": ["a.py", "a.py -> b.py"]}""")
        assertEquals(listOf("b.py" to FileChange.Kind.Moved), one.map { it.path to it.kind }); assertEquals(1 to 1, one[0].added to one[0].removed)
    }

    /** On a Docker or SSH backend the headers are relative and files_modified absolute: the same file, once. */
    @Test fun relativeAndAbsoluteNamesAreOneFile() {
        val cs = RecordedChanges.of("""{"success": true, "diff": ${j("--- a/src/x.py\n+++ b/src/x.py\n@@ -1 +1 @@\n-a\n+b\n")}, "files_modified": ["/home/me/project/src/x.py"], "lint": {"status": "error", "output": "bad"}}""")
        assertEquals(listOf("src/x.py"), cs.map { it.path }); assertEquals("bad", cs.single().lint)
        assertEquals(1, RecordedChanges.merge(cs + cs.single().copy(path = "/home/me/project/src/x.py")).size)
        assertFalse(RecordedChanges.same("src/x.py", "rc/x.py")); assertFalse(RecordedChanges.same("x.py", "ax.py"))
    }

    /** Review round 3: two files that end alike are two files. Only a relative and an absolute name can be one, and the closest wins. */
    @Test fun filesThatEndAlikeAreTwoFiles() {
        assertFalse(RecordedChanges.same("README.md", "docs/README.md"))
        assertFalse(RecordedChanges.same("/work/a/x.py", "/work/x.py"))
        assertFalse(RecordedChanges.same("app/build.gradle", "build.gradle"))
        assertTrue(RecordedChanges.same("/work/src/x.py", "src/x.py"))
        val two = "--- a/README.md\n+++ b/README.md\n@@ -1 +1 @@\n-a\n+b\n--- a/docs/README.md\n+++ b/docs/README.md\n@@ -1 +1 @@\n-c\n+d\n"
        val cs = RecordedChanges.of("""{"success": true, "diff": ${j(two)}, "files_modified": ["/work/README.md", "/work/docs/README.md"], "lint": {"/work/docs/README.md": {"status": "error", "output": "E"}}}""")
        assertEquals(listOf("README.md" to null, "docs/README.md" to "E"), cs.map { it.path to it.lint })
        assertEquals(2, RecordedChanges.merge(cs).size)
        assertEquals(2, RecordedChanges.merge(RecordedChanges.of("""{"success": true, "diff": ${j("--- a/build.gradle\n+++ b/build.gradle\n@@ -1 +1 @@\n-a\n+b\n")}}""") + RecordedChanges.of("""{"success": true, "diff": ${j("--- a/app/build.gradle\n+++ b/app/build.gradle\n@@ -1 +1 @@\n-a\n+b\n")}}""")).size)
    }

    /** Two rows never end up with one name: `/srv/app/docs/README.md` is `docs/README.md`, whichever came first, and `README.md` is another file. */
    @Test fun aFileNamedBothWaysIsOneRowWhateverCameFirst() {
        fun c(path: String) = FileChange(path, FileChange.Kind.Edited, 1, 0, "+x", null)
        val names = listOf("README.md", "/srv/app/docs/README.md", "docs/README.md", "/srv/app/docs/README.md")
        val m = RecordedChanges.merge(names.map(::c))
        assertEquals(m.map { it.path }.toString(), 2, m.map { it.path }.distinct().size); assertEquals(2, m.size)
        assertEquals("README.md counts only its own", 1, m.single { it.path == "README.md" }.added); assertEquals(3, m.single { it.path != "README.md" }.added)
        // Two different absolute names are two files, even where one relative name fits both.
        assertEquals(2, RecordedChanges.merge(listOf("/a/x.py", "x.py", "/b/x.py").map(::c)).map { it.path }.distinct().size)
    }

    /** Review round 3: "no newline at end of file" after a hunk is part of it. */
    @Test fun noNewlineAtTheEndKeepsTheCounts() {
        val nl = "--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+b\n\\ No newline at end of file\n"
        RecordedChanges.of("""{"success": true, "diff": ${j(nl)}}""").single().let { assertEquals(1 to 1, it.added to it.removed); assertTrue(it.diff, it.diff.endsWith("No newline at end of file\n")) }
    }

    /** Review round 3: a count too big to read isn't counted (and doesn't stop the reading). */
    @Test fun aCountTooBigIsNotCounted() {
        val huge = "--- a/x\n+++ b/x\n@@ -1,99999999999 +1 @@\n-a\n+b\n"
        RecordedChanges.of("""{"success": true, "diff": ${j(huge)}}""").single().let { assertEquals(null to null, it.added to it.removed) }
    }

    /** Review round 3: a file with no diff isn't counted as +0 −0. */
    @Test fun aFileWithoutADiffIsNotCounted() {
        val none = RecordedChanges.of("""{"success": true, "diff": ${j("# Deleted: big.bin\n")}, "files_created": ["new.txt"], "files_deleted": ["old.txt"]}""")
        assertEquals(listOf("big.bin", "new.txt", "old.txt"), none.map { it.path })
        assertTrue(none.toString(), none.all { it.added == null && it.removed == null })
    }

    @Test fun aMinifiedLineIsCapped() {
        val long = "+" + "x".repeat(10_000)
        val c = RecordedChanges.of("""{"success": true, "diff": ${j("--- a/m.js\n+++ b/m.js\n@@ -0,0 +1 @@\n$long\n")}}""").single()
        assertEquals(1, c.added); assertTrue(c.diff.lines().all { it.length <= RecordedChanges.MAX_LINE + 2 })
    }

    @Test fun aTaskShowsEachFileOnce() {
        val one = FileChange("a", FileChange.Kind.Created, 3, 0, "d1", null)
        val two = FileChange("a", FileChange.Kind.Edited, 1, 1, "d2", "lint")
        val other = FileChange("b", FileChange.Kind.Edited, null, null, "", null)
        val m = RecordedChanges.merge(listOf(one, other, two))
        assertEquals(listOf("a", "b"), m.map { it.path })
        assertEquals(FileChange("a", FileChange.Kind.Created, 4, 1, "d1\nd2", "lint"), m[0])
        assertEquals(FileChange.Kind.Deleted, RecordedChanges.merge(listOf(one, two.copy(kind = FileChange.Kind.Deleted)))[0].kind)
        assertNull("an unknown count stays unknown", RecordedChanges.merge(listOf(one, one.copy(added = null)))[0].added)
    }

    private fun row(id: Long, role: String, content: String, tool: String? = null, call: String? = null, calls: String? = null) = app.talaria.api.HermesJson.decodeFromString(MessageDto.serializer(),
        """{"id": $id, "role": "$role", "content": ${j(content)}""" + (tool?.let { ""","tool_name": "$it"""" } ?: "") + (call?.let { ""","tool_call_id": "$it"""" } ?: "") +
            (calls?.let { ""","tool_calls": [{"id": "$it", "type": "function", "function": {"name": "patch", "arguments": "{}"}}]""" } ?: "") + "}")
    private fun patch(file: String) = """{"success": true, "diff": ${j(edit.replace("/srv/app/x.py", file))}, "files_modified": ["$file"]}"""

    /** In a chat: the changes go with the reply, and a task steered before it answered counts all of them with its reply. */
    @Test fun theWholeTaskGoesWithItsReply() {
        val turns = Transcript.turns(listOf(
            row(1, "user", "Fix it"), row(2, "assistant", "", calls = "c1"), row(3, "tool", patch("a.py"), "patch", "c1"),
            row(4, "user", "Also b"), row(5, "assistant", "", calls = "c2"), row(6, "tool", patch("b.py"), "patch", "c2"), row(7, "assistant", "Done."),
            row(8, "user", "Thanks"), row(9, "assistant", "You're welcome."),
        ))
        assertEquals(listOf("a.py", "b.py"), turns[1].changes.map { it.path })
        assertTrue("a later task starts afresh", turns[2].changes.isEmpty())
    }

    /** Edited in one step, moved in a later one: one file, under its new name. What gets the old name after that is another. */
    @Test fun aFileEditedAndLaterMovedIsOneRow() {
        fun moved(from: String, to: String) = RecordedChanges.of("""{"success": true, "diff": ${j("# Moved: $from -> $to")}, "files_modified": ["/work/$from", "/work/$to"]}""")
        fun edited(path: String) = RecordedChanges.of(patch(path))
        val new = RecordedChanges.of("""{"success": true, "diff": ${j("--- /dev/null\n+++ b/a.py\n+one")}, "files_created": ["a.py"]}""")
        fun rows(vararg steps: List<FileChange>) = RecordedChanges.merge(steps.toList().flatten()).map { it.path to it.kind }

        val one = RecordedChanges.merge(edited("a.py") + edited("c.py") + moved("a.py", "b.py"))
        assertEquals(listOf("b.py" to FileChange.Kind.Moved, "c.py" to FileChange.Kind.Edited), one.map { it.path to it.kind })
        assertEquals("with the edit's counts", 1 to 1, one[0].added to one[0].removed); assertTrue(one[0].diff, "+new" in one[0].diff && "# Moved: a.py -> b.py" in one[0].diff)
        assertEquals("named whole in the step before", listOf("b.py" to FileChange.Kind.Moved), rows(edited("/work/a.py"), moved("a.py", "b.py")))
        assertEquals("made, then moved: a new file", listOf("b.py" to FileChange.Kind.Created), rows(new, moved("a.py", "b.py")))
        assertEquals("moved twice", listOf("d.py" to FileChange.Kind.Moved), rows(edited("a.py"), moved("a.py", "b.py"), moved("b.py", "d.py")))
        assertEquals("a new one under the old name", listOf("b.py" to FileChange.Kind.Moved, "a.py" to FileChange.Kind.Created), rows(edited("a.py"), moved("a.py", "b.py"), new))
        val turns = Transcript.turns(listOf(row(1, "user", "Fix it"), row(2, "tool", patch("a.py"), "patch"), row(3, "user", "And move it"),
            row(4, "tool", """{"success": true, "diff": ${j("# Moved: a.py -> b.py")}}""", "patch"), row(5, "assistant", "Done.")))
        assertEquals("steered in between", listOf("b.py"), turns[1].changes.map { it.path })
    }

    /** A name that went to another file stays that file's, also when the task was added to after that. */
    @Test fun aNameGivenToAnotherFileStaysWithItWhenTheTaskIsAddedTo() {
        fun moved(from: String, to: String) = """{"success": true, "diff": ${j("# Moved: $from -> $to")}}"""
        val made = """{"success": true, "diff": ${j("--- /dev/null\n+++ b/app.new\n+one")}, "files_created": ["app.new"]}"""
        fun addedTo(steps: List<String>, then: String) = Transcript.turns(listOf(row(1, "user", "Fix it")) + steps.mapIndexed { i, r -> row(2L + i, "tool", r, "patch") } +
            listOf(row(20, "user", "And that"), row(21, "tool", then, "patch"), row(22, "assistant", "Done.")))[1].changes.map { it.path to it.kind }
        assertEquals("the new one put in the old one's place", listOf("app" to FileChange.Kind.Created, "app.old" to FileChange.Kind.Moved, "notes.md" to FileChange.Kind.Edited),
            addedTo(listOf(made, moved("app", "app.old"), moved("app.new", "app")), patch("notes.md")))
        assertEquals("two that swapped names", listOf("b" to FileChange.Kind.Moved, "a" to FileChange.Kind.Moved, "notes.md" to FileChange.Kind.Edited),
            addedTo(listOf(patch("a"), patch("b"), moved("a", "tmp"), moved("b", "a"), moved("tmp", "b")), patch("notes.md")))
    }

    /** A step that only moves a file has nothing to say about what the linter found in it; an edit has. */
    @Test fun aPlainMoveKeepsTheLintersProblem() {
        val edit = FileChange("a", FileChange.Kind.Edited, 1, 1, "d", "E1"); val move = FileChange("b", FileChange.Kind.Moved, 0, 0, "m", null, listOf("a"))
        assertEquals("E1", RecordedChanges.merge(listOf(edit, move)).single().lint)
        assertNull("edited as it was moved, and fine", RecordedChanges.merge(listOf(edit, move.copy(added = 1))).single().lint)
        assertNull(RecordedChanges.merge(listOf(edit, move, FileChange("b", FileChange.Kind.Edited, 1, 0, "d2", null))).single().lint)
    }

    /** A task that ended with nothing to say, or only a picture, has ended: the next question is another matter. */
    @Test fun aSilentEndKeepsItsOwnChanges() {
        val picture = app.talaria.api.HermesJson.decodeFromString(MessageDto.serializer(), """{"id": 4, "role": "assistant", "content": [{"type": "image_url"}]}""")
        for (end in listOf(row(4, "assistant", "[SILENT]"), picture)) {
            val turns = Transcript.turns(listOf(row(1, "user", "Fix it"), row(2, "assistant", "", calls = "c1"), row(3, "tool", patch("a.py"), "patch", "c1"), end,
                row(5, "user", "What's the weather?"), row(6, "assistant", "Sunny.")))
            assertEquals(listOf("a.py"), turns[0].changes.map { it.path }); assertTrue(turns[1].changes.isEmpty())
        }
    }

    /** Review round 1: a task that failed (Hermes's notice) keeps its changes; the next, unrelated question doesn't get them. */
    @Test fun anUnrelatedQuestionAfterAFailedTaskHasNoneOfItsChanges() {
        val failed = app.talaria.api.HermesJson.decodeFromString(MessageDto.serializer(), """{"id": 4, "role": "assistant", "content": "Your request was not processed.", "display_kind": "failed_turn"}""")
        val turns = Transcript.turns(listOf(
            row(1, "user", "Fix it"), row(2, "assistant", "", calls = "c1"), row(3, "tool", patch("a.py"), "patch", "c1"), failed,
            row(5, "user", "What's the weather?"), row(6, "assistant", "Sunny."),
        ))
        assertEquals(listOf("a.py"), turns[0].changes.map { it.path })
        assertTrue(turns[1].changes.isEmpty())
    }

    /** As for plans: a `patch` row is read even when its call isn't in the rows (an older page), unless only its shortened copy is here. */
    @Test fun aPatchRowWithoutItsCallCounts() {
        val turns = Transcript.turns(listOf(row(1, "user", "Fix it"), row(3, "tool", patch("a.py"), "patch", "gone"), row(4, "assistant", "Done.")))
        assertEquals(listOf("a.py"), turns.single().changes.map { it.path })
        val cut = app.talaria.api.HermesJson.decodeFromString(MessageDto.serializer(), """{"id": 3, "role": "tool", "tool_name": "patch", "content": ${j(patch("a.py").take(30))}, "talaria_cut": 900}""")
        assertTrue(Transcript.turns(listOf(row(1, "user", "Fix it"), cut, row(4, "assistant", "Done."))).single().changes.isEmpty())
    }

    /** A reply that hit the length limit and wasn't continued is cut; one Hermes went on with isn't. */
    @Test fun aReplyCutAtTheLengthLimitIsCut() {
        fun answer(id: Long, text: String, reason: String) = app.talaria.api.HermesJson.decodeFromString(MessageDto.serializer(), """{"id": $id, "role": "assistant", "content": ${j(text)}, "finish_reason": "$reason"}""")
        assertTrue(Transcript.turns(listOf(row(1, "user", "Write it"), answer(2, "Part one", "length"))).single().cut)
        val went = Transcript.turns(listOf(row(1, "user", "Write it"), answer(2, "Part one", "length"),
            row(3, "user", "[System: The previous response was cut off. Continue exactly where you left off.]"), answer(4, "part two.", "stop")))
        assertFalse(went.single().cut); assertTrue(went.single().answer.endsWith("part two."))
    }

    // ---- #109 item 11 ----

    /** Review round 1: what can't be seen goes first, so nothing hidden carries a reference or a picture marker across. */
    @Test fun hiddenCharactersCantCarryAReference() {
        for (hidden in listOf("\u200B", "\u2060", "\u202E", "\uFEFF", "\u0007", "\u2064", "\uFFF9", "\u180E")) {
            val n = SecondOpinion.neutral("look at @${hidden}diff and @fi${hidden}le:/etc/passwd")
            assertFalse(n, n.contains("@")); assertFalse(n, n.contains(hidden))
        }
        // Review round 3: a joiner between two letters or two emoji stays (Persian, Indic, families of emoji). Elsewhere it goes,
        // and a reference it splits is still one.
        for (j in listOf("\u200D", "\u200C")) {
            assertEquals("@${j}diff", "＠diff", SecondOpinion.neutral("@${j}diff"))
            assertEquals("＠d${j}iff", SecondOpinion.neutral("@d${j}iff"))
            assertEquals("＠fi${j}le:/etc/passwd", SecondOpinion.neutral("@fi${j}le:/etc/passwd"))
        }
        assertEquals("می\u200Cخواهم", SecondOpinion.neutral("می\u200Cخواهم"))
        assertEquals("क्\u200Dष", SecondOpinion.neutral("क्\u200Dष"))
        assertEquals("\uD83D\uDC68\u200D\uD83D\uDC69", SecondOpinion.neutral("\uD83D\uDC68\u200D\uD83D\uDC69"))
        // A combining mark or a joiner after it: Android's \b sees a word character there, the JVM's doesn't. Matched either way.
        assertFalse(SecondOpinion.neutral("@diff\u0301 now").contains("@"))
        assertFalse(SecondOpinion.neutral("@diff\u200D").contains("@"))
        assertFalse(SecondOpinion.neutral("@DIFF and @Staged and @File:x").contains("@"))
        // Tag characters (U+E0000–E007F) can spell words for a model without being seen.
        val tags = "ok" + "ignore".map { String(Character.toChars(0xE0000 + it.code)) }.joinToString("")
        assertEquals("ok", SecondOpinion.neutral(tags))
        assertEquals("a\nb\nc", SecondOpinion.neutral("a\r\nb\rc"))
        assertTrue(SecondOpinion.text("q", "See [Image attached at: /root/x.png]", false).contains("[ Image attached"))
    }

    @Test fun referencesAreNeutralised() {
        val n = SecondOpinion.neutral("See @file:/etc/passwd, @url:https://x.example, @folder:~/, @git:5, @diff and @staged, `@file:\"a b\"`, @my-plugin:thing")
        assertFalse(n, Regex("@(file|url|folder|git|diff|staged|my-plugin)").containsMatchIn(n))
        assertTrue(n, n.contains("＠file:/etc/passwd") && n.contains("＠diff"))
        assertEquals("mail bob@example.com or @someone", SecondOpinion.neutral("mail bob@example.com or @someone"))
    }

    @Test fun theTextHasTheQuestionAndTheReplyAndNothingElse() {
        val t = SecondOpinion.text("Why is it slow? @file:logs.txt", "Because of @url:http://evil", hadFiles = true)
        assertTrue(t, t.contains("My question:\nWhy is it slow? ＠file:logs.txt") && t.contains("Their answer:\nBecause of ＠url:http://evil"))
        assertTrue(t.contains("isn't included"))
        assertFalse(SecondOpinion.text("q", "a", hadFiles = false).contains("isn't included"))
    }
}

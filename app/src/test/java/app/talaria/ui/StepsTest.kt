package app.talaria.ui

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.fake.FakeHermes
import app.talaria.history.Transcript
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.chat.clock
import app.talaria.ui.chat.doneTitle
import app.talaria.ui.chat.lastUpdateText
import app.talaria.ui.chat.worked
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.12.2 (#194), steps in long replies: READ-3, 8, 9, 10, 16 and 18, as the owner sees them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class StepsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val graph = mutableStateOf<app.talaria.AppGraph?>(null)
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it || "ContentDescription" in it }.joinToString(" | ") { it.trim() }
    override fun until(ms: Long, cond: () -> Boolean) = try { super.until(ms, cond) } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts(), e) }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun clip(): String = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
    private fun j(s: String) = JsonPrimitive(s).toString()
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }

    /** What the row of a step says to a screen reader. */
    private fun said(label: String) = compose.onAllNodes(hasContentDescription(label, substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.single { label in it }
    private fun row(label: String) = compose.onNode(hasContentDescription(label, substring = true))
    private fun textOf(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
    private fun colour(tag: String): androidx.compose.ui.graphics.Color {
        val out = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }
        return out.single().layoutInput.style.color
    }

    private fun sheetBack() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; idle() }

    // ---- a finished task's log, from the rows of its history ----

    private fun call(id: String, command: String) = local.toolCallMsg(id, "terminal", """{"command": ${j(command)}}""")
    private fun result(id: String, output: String, exit: Int = 0, error: String? = null) = local.toolResultMsg(id, "terminal", """{"output": ${j(output)}, "exit_code": $exit, "error": ${error?.let(::j)}}""")
    private fun log(vararg rows: JsonObject): List<LogItem> = Transcript.turns(HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), "[" + (listOf(local.msg("user", "Go")) + rows).mapIndexed { i, r -> JsonObject(r + ("id" to JsonPrimitive(i + 1))) }.joinToString(",") + "]")).single().log
    private fun show(items: List<LogItem>, onShowAll: (LogItem.Tool) -> Unit = {}) {
        compose.setContent {
            val open = remember { mutableStateMapOf<String, Boolean>() }
            TalariaTheme { WorkLog(items, false, doneTitle(20_000, items.size, items.count { it is LogItem.Tool && it.status == StepStatus.Fail }, false), null, null, true, {}, { open[it] == true }, { open[it] = open[it] != true }, onShowAll, onFailedOnly = {}) }
        }
        idle()
    }

    /** READ-3: 600 characters over five lines: every line is there, and Copy gives exactly what was run. */
    @Test fun aStepShowsItsWholeCommandAndCopiesItExactly() {
        val command = "set -e\n  cd /srv/app\nfor f in *.log; do gzip \"\$f\"; done\n# " + "x".repeat(540) + "\n\trsync -a out/ nas:/backup/five"
        show(log(call("c1", command), result("c1", "sent 12 files\n")))
        assertFalse("closed, only its start", has("nas:/backup/five"))
        row("set -e").performClick(); idle()
        assertTrue(texts(), has("nas:/backup/five")); assertTrue("line by line", has("set -e\n  cd /srv/app\nfor f in")); assertTrue(has("Result") && has("sent 12 files")); assertFalse("said nowhere: it went well", has("exit_code"))
        compose.onNodeWithContentDescription("Copy the command").performClick(); idle()
        assertEquals(command, clip())
    }

    @Test fun aStepThatPrintedNothingStillOpens() {
        show(log(call("c1", "docker image prune -f"), result("c1", ""), call("c2", "sleep 100")))
        row("docker image prune -f").performClick(); idle()
        assertTrue(texts(), has("It printed nothing."))
        assertEquals("Expanded", row("docker image prune -f").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        // Its result never came (stopped): what was run is there all the same, and nothing is claimed about what it printed.
        row("sleep 100").performClick(); idle()
        assertEquals(2, compose.onAllNodes(hasContentDescription("Copy the command")).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasText("It printed nothing.")).fetchSemanticsNodes().size)
    }

    /** As on the approval card: what can't be seen is shown, and Copy still gives the command as it is. */
    @Test fun hiddenCharactersInACommandAreShown() {
        val command = "echo safe\u202E; rm -rf /srv"
        show(log(call("c1", command), result("c1", "safe")))
        row("echo safe").performClick(); idle()
        assertTrue(texts(), has("⟨U+202E⟩")); assertTrue(has("This command has hidden characters, shown here in ⟨ ⟩."))
        compose.onNodeWithContentDescription("Copy the command").performClick(); idle()
        assertEquals(command, clip())
    }

    /** 100 KB: the chat lays out its start only, says so, and Copy still gives all of it. */
    @Test fun aHugeCommandDoesntFillTheChat() {
        val command = "cat > big.txt <<EOF\n" + (1..5_000).joinToString("\n") { "a line of it, number $it" } + "\nEOF"
        var all: LogItem.Tool? = null
        show(log(call("c1", command), result("c1", "")), onShowAll = { all = it })
        row("cat > big.txt").performClick(); idle()
        assertTrue(texts().take(2_000), has("a line of it, number 3")); assertFalse(has("a line of it, number 4999"))
        assertTrue("says how much there is", has("Show all · ${"%,d".format(command.length)} characters"))
        compose.onNodeWithContentDescription("Copy the command").performClick(); idle(); assertEquals(command, clip())
        press("showAllCommand"); assertEquals("c1", all?.id) // far below the screen here
    }

    /** The sheet with the whole output says first what was run, whole. */
    @Test fun theWholeOutputBeginsWithTheCommand() {
        val command = "set -e\n  make world"
        val step = log(call("c1", command), result("c1", "line 1\nline 2")).single() as LogItem.Tool
        compose.setContent { TalariaTheme { app.talaria.ui.chat.StepOutputSheet(step, "line 1\nline 2", null, "Local", {}, {}) } }; idle()
        assertTrue(texts(), has(command) && has("Result") && has("line 1\nline 2"))
        press("copySheetCommand"); assertEquals(command, clip())
    }

    /** READ-8: a command that ends with another code than 0 says so where its time is; it has no tick, and isn't a failure. */
    @Test fun anExitCodeIsNotAFailure() {
        show(log(call("c1", "systemctl is-active backup"), result("c1", "inactive\n", exit = 3), call("c2", "ls"), result("c2", "a.txt")))
        assertTrue(texts(), "exit 3" in said("systemctl is-active backup")); assertFalse("failed" in said("systemctl is-active backup"))
        assertEquals("a tick for the other one only", 1, compose.onAllNodes(hasTestTag("stepTick"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue("why, without opening it", has("inactive")); assertFalse(has("failed"))
    }

    @Test fun aFailedStepSaysWhyInOneLine() {
        show(log(call("c1", "apt-get update"), result("c1", "", exit = 100, error = "E: something\nCould not get lock /var/lib/apt/lists/lock\n")))
        assertTrue(texts(), has("Could not get lock /var/lib/apt/lists/lock")); assertFalse("one line of it", has("E: something"))
        assertTrue("failed" in said("apt-get update")); assertTrue(hasContentDescription("1 step failed").let { compose.onAllNodes(it, useUnmergedTree = true).fetchSemanticsNodes().size == 1 })
    }

    /** Hidden characters past the part that is laid out here: Copy takes them too, so they are said. */
    @Test fun hiddenCharactersFurtherOnAreSaid() {
        show(log(call("c1", "echo " + "a".repeat(5_000) + "\u202E; rm x"), result("c1", "a")))
        row("echo aaa").performClick(); idle()
        assertTrue(texts().take(2_000), has("This command has hidden characters, further on: see Show all."))
    }

    /** READ-8: a result Hermes moved to a file, with nothing left of how it ended: no tick and no "done"; it opens as before. */
    @Test fun aResultInAFileClaimsNothing() {
        show(log(call("c1", "make world"), local.toolResultMsg("c1", "terminal", "<persisted-output>\nThis tool result was too large.\nFull output saved to: /x/y.txt\n\nPreview (first 5 chars):\nline 1\n...\n</persisted-output>"), call("c2", "ls"), result("c2", "a.txt")))
        assertEquals(1, compose.onAllNodes(hasTestTag("stepTick"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals("Ran make world", said("make world")); assertFalse(has("failed"))
        row("make world").performClick(); idle(); assertTrue(has("line 1"))
    }

    /** Hermes can write a note for the model after a result: the result is still read. */
    @Test fun aNoteAfterTheResultDoesntHideTheExitCode() {
        val row = local.toolResultMsg("c1", "terminal", """{"output": "none {found}", "exit_code": 1, "error": null}""" + "\n\n[Tool loop warning: repeated; count=3; try something else]")
        show(log(call("c1", "grep x y"), row))
        assertTrue(texts(), "exit 1" in said("grep x y"))
        row("grep x y").performClick(); idle(); assertTrue(has("none {found}")); assertFalse("not as raw JSON", has("\"output\""))
    }

    // ---- in a chat ----

    private fun setUp() { h = UiHarness("Local" to local); graph.value = h.graph; compose.setContent { androidx.compose.runtime.key(graph.value) { TalariaTheme { TalariaRoot(graph.value!!) } } } }
    private fun openChat(title: String, shown: String) { until { has(title) }; compose.onNodeWithText(title).performClick(); until { has(shown) }; idle() }
    private fun startRun(): FakeHermes.Run {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "Earlier")); it.addMessage(msg("assistant", "An older reply.")) } }
        setUp(); openChat("Web server", "An older reply.")
        compose.onNodeWithTag("composer").performTextInput("Build it"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }
        return local.runs.values.single()
    }
    private fun header() = compose.onNodeWithTag("logHeader").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
    private fun inBox() = compose.onAllNodes(hasAnyAncestor(hasTestTag("liveLine")), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    private val clockWords = Regex("\\d+:\\d\\d")
    private fun boxClock() = inBox().singleOrNull { clockWords.matches(it) }
    private fun seconds(s: String) = s.substringBefore(':').toInt() * 60 + s.substringAfter(':').toInt()

    /** READ-8: quiet when the task ended well, red when it didn't. */
    @Test fun theFailedStepsAreRedOnlyWhenTheTaskFailed() {
        with(local) {
            for ((title, end) in listOf("Good one" to msg("assistant", "All done."), "Bad one" to JsonObject(msg("assistant", "Your request was not processed.") + ("display_kind" to JsonPrimitive("failed_turn")))))
                newSession(title).also { s -> listOf(msg("user", "Go $title"), call("c1", "apt-get update"), result("c1", "", 100, "No lock"), end).forEach { s.addMessage(it) } }
        }
        setUp(); openChat("Good one", "All done."); until { hasTag("steps") }
        var fail = androidx.compose.ui.graphics.Color.Unspecified; compose.runOnUiThread { fail = T.fail }
        // READ-2: with an answer it is said under it, and opens from there.
        val pill = compose.onNodeWithTag("steps").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals("1 step · 1 failed", pill.text); assertTrue("the task did its job", pill.spanStyles.none { it.item.color == fail })
        press("steps"); assertNotEquals("the task did its job", fail, colour("failedSteps")); sheetBack()
        compose.onNodeWithContentDescription("Back to chats").performClick(); openChat("Bad one", "Your request was not processed."); until { hasTag("failedSteps") }
        assertEquals(fail, colour("failedSteps"))
    }

    /** READ-9: Hermes sends no times; what this phone saw stays with the step after the task, and after the app was closed. */
    @Test fun aStepKeepsItsTime() {
        val run = startRun()
        run.toolStart("c1", "terminal", "make world"); Thread.sleep(1_300); run.toolDone("c1", "terminal")
        with(local) { run.finish(output = "Built.", transcript = listOf(call("c1", "make world"), result("c1", "ok"), call("c2", "ls"), result("c2", "x"), msg("assistant", "Built."))) }
        until(15_000) { has("Built.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        compose.onAllNodes(hasTestTag("logHeader"))[0].performClick(); idle()
        val time = Regex("""Ran make world, done, (1\.[3-9]|[2-4]\.\d)s""")
        assertTrue(said("Ran make world"), time.matches(said("Ran make world")))
        assertEquals("never seen: no time", "Ran ls, done", said("Ran ls"))
        val before = said("Ran make world")
        h = UiHarness("Local" to local, restartOf = h); compose.runOnUiThread { graph.value = h.graph }; idle()
        openChat("Web server", "Built."); until { hasTag("logHeader") }
        compose.onAllNodes(hasTestTag("logHeader"))[0].performClick(); idle()
        assertEquals(before, said("Ran make world"))
    }

    /** READ-10: the box says what runs now, with that step's own clock; a line that isn't a step has none. */
    @Test fun theBoxHasTheStepsOwnClock() {
        val run = startRun(); until { inBox().any { it == "Thinking…" } }
        until(15_000) { seconds(clockWords.find(header())!!.value) >= 4 }
        assertNull("only the header has the task's", boxClock())
        run.toolStart("c1", "terminal", "make world"); until { inBox().any { it.endsWith("make world") } }
        assertTrue(inBox().toString(), "Running make world" in inBox())
        until { boxClock() != null }
        val step = seconds(boxClock()!!); val task = seconds(clockWords.find(header())!!.value)
        assertTrue("$step of $task", task >= 4 && step <= task - 3)
        run.toolDone("c1", "terminal"); run.toolStart("c2", "read_file", "notes.md"); until { "Reading notes.md" in inBox() }
        until { boxClock() != null }; assertTrue(seconds(boxClock()!!) <= 1)
        // Done: "Ran" again, in the log.
        compose.onNodeWithTag("logHeader").performClick(); idle(); assertTrue(said("make world"), said("make world").startsWith("Ran make world, done"))
    }

    @Test fun aRunningStepHasNoLastUpdate() {
        val quiet = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 0, lastSignMs = 0)
        assertEquals("Last update 40s ago", lastUpdateText(quiet, 40_000))
        assertNull(lastUpdateText(quiet.copy(log = listOf(LogItem.Tool("c1", "terminal", "make world", StepStatus.Running))), 40_000))
        assertNull("nor when only a poll says so", lastUpdateText(quiet.copy(polling = true, statusTool = "terminal"), 40_000))
    }

    /** A live step has only the start of its command; nothing is claimed about what it printed. */
    @Test fun aLiveStepShowsTheStartOfItsCommand() {
        val run = startRun()
        run.toolStart("c1", "terminal", "make world + 3 commands"); run.toolDone("c1", "terminal", error = true)
        until { header().contains("1 step") }; compose.onNodeWithTag("logHeader").performClick(); idle()
        until { hasTag("stepEnd") }; assertTrue(said("make world"), "exit not 0" in said("make world")); assertFalse("which code isn't known, so not that it failed", "failed" in said("make world"))
        row("make world").performClick(); idle()
        assertTrue(texts(), has("Start of the command")); assertEquals("without Hermes's own words", listOf("make world"), textOf("stepCommand")); assertFalse(has("It printed nothing.")); assertFalse("a start alone isn't copied as the command", compose.onAllNodes(hasContentDescription("Copy the command")).fetchSemanticsNodes().isNotEmpty())
    }

    /** READ-8: denied, a command never ran. Live its step failed, also when the end comes before the answer to the owner's tap. */
    @Test fun aDeniedCommandFailed() {
        val run = startRun()
        fun deny(id: String, command: String, wait: Long) {
            local.respondReplyDelayMs = wait
            run.toolStart(id, "terminal", command); run.approval("p$id", command); until { hasTag("choice-deny") }; idle()
            compose.onNodeWithTag("choice-deny").performClick(); until { run.pending.isEmpty() }
            run.toolDone(id, "terminal", error = true); until { header().contains("step") && !hasTag("choice-deny") }
        }
        deny("c1", "rm -rf /srv/x", 0); deny("c2", "rm -rf /srv/y", 1_500)
        compose.onNodeWithTag("logHeader").performClick(); idle()
        for (dir in listOf("x", "y")) until { compose.onAllNodes(hasContentDescription("Ran rm -rf /srv/$dir, failed", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(said("Ran rm -rf /srv/y"), said("Ran rm -rf /srv/y").endsWith("You denied it")); assertFalse(has("exit not 0"))
        assertEquals(0, compose.onAllNodes(hasTestTag("stepTick"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** READ-16: from file to file, without the diff's own header lines; Copy still gives the diff as it was. */
    @Test fun theChangedFilesAreStepsApart() {
        val app = "--- a/app.py\n+++ b/app.py\n@@ -12,3 +12,3 @@\n one\n-old line\n+new line\n three\n"
        val notes = "--- /dev/null\n+++ b/notes.md\n@@ -0,0 +1,2 @@\n+# Notes\n+more\n"
        val s = local.newSession("Fix the bug")
        with(local) {
            listOf(msg("user", "Fix it"), toolCallMsg("c1", "patch", """{"path": "app.py"}"""), toolResultMsg("c1", "patch", """{"success": true, "diff": ${j(app)}, "files_modified": ["app.py"]}"""),
                toolCallMsg("c2", "patch", "{}"), toolResultMsg("c2", "patch", """{"success": true, "diff": ${j(notes)}, "files_created": ["notes.md"]}"""), msg("assistant", "Fixed it.")).forEach { s.addMessage(it) }
        }
        setUp(); openChat("Fix the bug", "Fixed it."); until { hasTag("changes") }
        compose.onNodeWithTag("changes", useUnmergedTree = true).performClick(); idle(); until { hasTag("change") }
        compose.onAllNodes(hasTestTag("change"), useUnmergedTree = true)[0].performClick(); idle(); until { has("+new line") }
        assertTrue(texts(), has("1 of 2") && has("Line 12")); compose.onNodeWithContentDescription("Find in this file").assertExists(); assertFalse(has("+++ b/app.py")); assertFalse(has("@@"))
        press("copyOutput"); assertEquals(app.trimEnd(), clip())
        press("fileNext"); until { has("+# Notes") }; assertTrue(has("2 of 2") && has("Line 1")); assertFalse(has("+new line") || has("/dev/null"))
        press("filePrevious"); until { has("+new line") }; assertTrue(has("1 of 2"))
    }

    // ---- READ-18 ----

    @Test fun fromAnHourOnThereAreHours() {
        assertEquals("2h 4m", worked(7_443_000)); assertEquals("2:04:03", clock(7_443_000)); assertEquals("1h 0m", app.talaria.ui.chat.fmtDuration(3_600.0))
        assertEquals("59m 59s", worked(3_599_000)); assertEquals("59:59", clock(3_599_000)); assertEquals("0:07", clock(7_000))
    }

    @Test fun aHelpersResultIsHeadedInPlainWords() {
        fun result(vararg tasks: String) = Transcript.helperResult("[ASYNC DELEGATION BATCH COMPLETE — deleg_1]\nA background unit has finished.\n\n" + tasks.joinToString("\n\n"))
        assertEquals("There are 42 files.", result("--- ✓ TASK 1/1: count the files  (status=completed, api_calls=1, 6.26s) ---\nThere are 42 files."))
        assertEquals("Didn't finish\n\nPartial output:\n12 so far.", result("--- ✗ TASK 1/1: count the files  (status=interrupted) ---\nPartial output:\n12 so far."))
        assertEquals("1 of 3 · count the files\n\n42.\n\n2 of 3 · size them · Didn't finish",
            result("--- ✓ TASK 1/3: count the files  (status=completed) ---\n42.", "--- ✗ TASK 2/3: size them  (status=error, 3s) ---\n(no summary — status=error)"))
    }

    /** The two totals first; the rest once asked for; every value ends at the right edge. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun theDetailsBeginWithTheTotals() {
        val d = app.talaria.chat.ReplyDetails(model = "m-one", usage = app.talaria.api.Usage(input_tokens = 1_000, output_tokens = 200, total_tokens = 1_200), totalMs = 20_000, toolMs = 5_000, toolSteps = 2)
        compose.setContent { TalariaTheme { app.talaria.ui.chat.ReplyDetailsSheet(d) {} } }; idle()
        assertTrue(texts(), has("Total time") && has("20.0 s") && has("Total tokens") && has("1,200")); assertFalse("closed", has("Tool steps") || has("m-one"))
        press("moreNumbers"); assertTrue(has("Tool steps") && has("m-one") && has("Input"))
        val ends = compose.onAllNodes(hasTestTag("detailValue"), useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot.x + it.size.width }
        assertTrue(ends.size > 5); assertEquals(1, ends.map { it.toInt() }.distinct().size)
    }
}

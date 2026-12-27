package app.talaria.ui

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.serialization.builtins.ListSerializer
import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.history.Transcript
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.Typeset
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.11.0 (#117): the Typeset Work Log. Repeated steps fold under their folder; failures and the owner's own lines never do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WorkLogTypesetTest : UiTest() {
    @get:Rule override val compose = createComposeRule()

    private var n = 0
    private fun read(path: String, status: StepStatus = StepStatus.Ok, dur: Double? = 0.4, out: String = "", tool: String = "read_file") =
        LogItem.Tool("c${n++}", tool, path, status, dur, out)
    private fun you(text: String) = LogItem.You("y${n++}", text)

    /** What each line holds, in order: a fold as "fold(folder:n)", anything else by where it was in [items]. */
    private fun shape(lines: List<Typeset.Line>, items: List<LogItem> = flat(lines)) =
        lines.map { if (it is Typeset.Fold) "fold(${it.folder}:${it.steps.size})" else "${items.indexOf((it as Typeset.One).item)}" }
    private fun flat(lines: List<Typeset.Line>) = lines.flatMap { if (it is Typeset.Fold) it.steps else listOf((it as Typeset.One).item) }

    // ---- what folds ----

    @Test fun consecutiveReadsInOneFolderFoldAndNothingMoves() {
        val items = listOf(read("/srv/app/src/a.kt"), read("/srv/app/src/b.kt"), read("/srv/app/src/c.kt"), read("/srv/app/src/d.kt"), read("/srv/app/README.md"))
        val lines = Typeset.lines(items)
        assertEquals(listOf("fold(/srv/app/src:4)", "4"), shape(lines, items))
        val fold = lines[0] as Typeset.Fold
        assertEquals("Read", fold.verb); assertEquals(listOf("a.kt", "b.kt", "c.kt", "d.kt"), fold.steps.map(Typeset::name))
        assertEquals("every step, in its own order", items, flat(lines))
    }

    @Test fun failuresApprovalsQuestionsAndYourOwnWordsNeverFoldAndEndAFold() {
        val items = listOf(
            read("/srv/a/1"), read("/srv/a/2"), read("/srv/a/3"),
            read("/srv/a/4", StepStatus.Fail),                 // a failure, between reads of the same folder
            read("/srv/a/5"), read("/srv/a/6"), read("/srv/a/7"),
            you("Approved: rm -rf /srv/a/tmp"),                // an approval given
            read("/srv/a/8"), read("/srv/a/9"), read("/srv/a/10"),
            you("Answered: the second one"),                   // a clarify question answered
            read("/srv/a/11"), read("/srv/a/12"), read("/srv/a/13"),
            you("You said: stop reading, check the logs"),     // the owner stepping in
            read("/srv/a/14"), read("/srv/a/15"), read("/srv/a/16", StepStatus.Running), // still going: on its own
        )
        val lines = Typeset.lines(items)
        assertEquals(listOf("fold(/srv/a:3)", "3", "fold(/srv/a:3)", "7", "fold(/srv/a:3)", "11", "fold(/srv/a:3)", "15", "16", "17", "18"), shape(lines, items))
        assertEquals(items, flat(lines))
    }

    @Test fun onlyUnambiguousMatchesFold() {
        fun none(vararg items: LogItem) = assertTrue(shape(Typeset.lines(items.toList())).none { it.startsWith("fold") })
        none(read("/srv/a/1"), read("/srv/a/2"))                                                     // two aren't a group
        none(read("/srv/a/1"), read("/srv/b/2"), read("/srv/a/3"))                                   // different folders
        none(read("/srv/a/1"), read("/srv/a/2", tool = "patch"), read("/srv/a/3"))                   // a different kind of step
        none(read("ls /srv"), read("ls /srv"), read("ls /srv"))                                       // a command, not a path
        none(read("/srv/very/long/" + "x".repeat(40) + "..."), read("/srv/very/long/y..."), read("/srv/very/long/z...")) // cut short
        none(read("a.kt"), read("b.kt"), read("c.kt"))                                               // no folder at all
        none(read("/srv/a/"), read("/srv/a/"), read("/srv/a/"))                                      // a folder, not a file
        none(*Array(3) { LogItem.Tool("h$it", "delegate_task", "/srv/a/$it", StepStatus.Ok, helper = true) })
        none(LogItem.Thought("t1", "/srv/a/1"), LogItem.Note("n1", "/srv/a/2"), LogItem.Note("n2", "/srv/a/3"))
    }

    /** Review r1: only file steps fold. A command, a web address or a search pattern with a "/" in it is not a file in a folder. */
    @Test fun commandsAddressesAndPatternsNeverFold() {
        fun none(vararg items: LogItem) = assertTrue(shape(Typeset.lines(items.toList())).none { it.startsWith("fold") })
        none(read("./deploy.sh", tool = "terminal"), read("./deploy.sh", tool = "terminal"), read("./deploy.sh", tool = "terminal"))
        none(read("scripts/a.sh", tool = "terminal"), read("scripts/b.sh", tool = "terminal"), read("scripts/c.sh", tool = "terminal"))
        none(read("https://docs.x.com/a/1", tool = "browser_navigate"), read("https://docs.x.com/a/2", tool = "browser_navigate"), read("https://docs.x.com/a/3", tool = "browser_navigate"))
        none(read("https://docs.x.com/a/1", tool = "web_extract"), read("https://docs.x.com/a/2", tool = "web_extract"), read("https://docs.x.com/a/3", tool = "web_extract"))
        none(read("src/**/*.kt", tool = "search_files"), read("src/**/*.md", tool = "search_files"), read("src/**/*.py", tool = "search_files"))
    }

    /** Review r1: steps finishing out of order don't change which fold it is, so one the owner opened stays open. */
    @Test fun aFoldKeepsItsPlaceWhileItsStepsFinishOutOfOrder() {
        val a = read("/srv/a/1", StepStatus.Running); val b = read("/srv/a/2"); val c = read("/srv/a/3"); val d = read("/srv/a/4")
        val before = Typeset.lines(listOf(a, b, c, d))
        assertEquals(listOf("0", "fold(/srv/a:3)"), shape(before, listOf(a, b, c, d)))
        val after = Typeset.lines(listOf(a.copy(status = StepStatus.Ok), b, c, d))
        assertEquals(listOf("fold(/srv/a:4)"), shape(after))
        assertEquals("the same fold, so its open state carries over", (before[1] as Typeset.Fold).id, (after[0] as Typeset.Fold).id)
        val grown = Typeset.lines(listOf(a.copy(status = StepStatus.Ok), b, c, d, read("/srv/a/5")))
        assertEquals("and as it grows", (after[0] as Typeset.Fold).id, (grown[0] as Typeset.Fold).id)
    }

    /** Review r2: a running step before the fold that ends in a failure doesn't change which fold it is either. */
    @Test fun aFoldKeepsItsPlaceWhenAnEarlierRunningStepFails() {
        val a = read("/srv/a/1", StepStatus.Running); val rest = listOf(read("/srv/a/2"), read("/srv/a/3"), read("/srv/a/4"))
        val before = Typeset.lines(listOf(a) + rest)
        val after = Typeset.lines(listOf(a.copy(status = StepStatus.Fail)) + rest)
        assertEquals(listOf("0", "fold(/srv/a:3)"), shape(after, listOf(a.copy(status = StepStatus.Fail)) + rest))
        assertEquals("the same fold", (before[1] as Typeset.Fold).id, (after[1] as Typeset.Fold).id)
        // and a fold after a running step in the middle of a run
        val ok3 = listOf(read("/srv/a/5"), read("/srv/a/6"), read("/srv/a/7")); val x = read("/srv/a/8", StepStatus.Running); val ok3b = listOf(read("/srv/a/9"), read("/srv/a/10"), read("/srv/a/11"))
        val mid = Typeset.lines(ok3 + x + ok3b); val midFailed = Typeset.lines(ok3 + x.copy(status = StepStatus.Fail) + ok3b)
        assertEquals((mid[2] as Typeset.Fold).id, (midFailed[2] as Typeset.Fold).id)
    }

    /** Review r3: in history a call with no result yet (stopped, or its row not written) isn't a finished read, so it doesn't fold. */
    @Test fun anUnfinishedReadInHistoryDoesNotFold() {
        fun call(i: Int) = """{"id":${10 + 2 * i},"role":"assistant","content":"","tool_calls":[{"id":"r$i","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"/srv/a/$i.kt\"}"}}]}"""
        fun result(i: Int) = """{"id":${11 + 2 * i},"role":"tool","tool_call_id":"r$i","tool_name":"read_file","content":"fun f$i() {}"}"""
        val json = "[" + (listOf("""{"id":1,"role":"user","content":"read them"}""") + (1..3).flatMap { listOf(call(it), result(it)) } + call(4)).joinToString(",") + "]"
        val log = Transcript.turns(HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), json)).single().log
        assertEquals(listOf("fold(/srv/a:3)", "3"), shape(Typeset.lines(log), log))
        assertEquals("shown as before", StepStatus.Ok, (log[3] as LogItem.Tool).status)
    }

    /** Review r3: files at the root fold too, under "/". */
    @Test fun filesAtTheRootFoldUnderSlash() {
        val items = listOf(read("/a.txt"), read("/b.txt"), read("/c.txt"))
        val lines = Typeset.lines(items)
        assertEquals(listOf("fold(/:3)"), shape(lines, items))
        assertEquals(listOf("a.txt", "b.txt", "c.txt"), (lines[0] as Typeset.Fold).steps.map(Typeset::name))
        show(items)
        assertTrue("its folder is a single /", compose.onAllNodes(hasText("/"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertFalse(has("//"))
        assertEquals(listOf("Read 3 steps in /"), compose.onNodeWithTag("foldHeader").fetchSemanticsNode().config[SemanticsProperties.ContentDescription])
    }

    // ---- on screen ----

    private val steps = listOf(
        read("/srv/app/src/Main.kt", dur = 0.4, out = "fun main() {}"), read("/srv/app/src/Turns.kt", dur = 12.0),
        read("/srv/app/src/Typeset.kt", dur = 1.5), read("/srv/app/src/x.kt", StepStatus.Fail, dur = 0.1, out = "no such file"),
        read("/srv/app/src/y.kt", dur = 0.2),
    )

    private fun show(items: List<LogItem> = steps, onShowAll: (LogItem.Tool) -> Unit = {}) {
        compose.setContent {
            val open = remember { mutableStateMapOf<String, Boolean>() }
            TalariaTheme { WorkLog(items, false, "Worked for 20s · 5 steps · 1 step failed", null, null, true, {}, { open[it] == true }, { open[it] = open[it] != true }, onShowAll, foldRepeats = true) }
        }
    }

    private fun step(label: String, status: String = "done") = compose.onAllNodes(hasContentDescription("Read $label, $status", substring = true)).fetchSemanticsNodes()

    @Test fun aFoldShowsItsFolderWithNamesAndDurationsLinedUpAndOneTapUnfoldsEveryStepInOrder() {
        show()
        assertTrue(has("/srv/app/src/")); assertTrue(has("Main.kt") && has("Turns.kt") && has("Typeset.kt"))
        assertTrue("the steps themselves are folded away", step("/srv/app/src/Main.kt").isEmpty())
        assertEquals("the failure stays on its own", 1, step("/srv/app/src/x.kt", "failed").size)
        assertEquals("and so does the read after it (one alone)", 1, step("/srv/app/src/y.kt").size)
        // Names start on one edge; durations end on one edge.
        val names = listOf("Main.kt", "Turns.kt", "Typeset.kt").map { compose.onNode(hasText(it).and(hasTestTag("foldName")), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot }
        assertEquals(1, names.map { it.left }.distinct().size)
        val durs = listOf("0.4s", "12s", "1.5s").map { compose.onNode(hasText(it).and(hasTestTag("foldTime")), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot }
        assertEquals(1, durs.map { it.right }.distinct().size)
        assertTrue("each name on its own line", names.zip(durs).all { (a, b) -> a.top < b.bottom && b.top < a.bottom })

        compose.onNodeWithTag("foldHeader").performClick(); compose.waitForIdle()
        val tops = listOf("Main.kt", "Turns.kt", "Typeset.kt").map { step("/srv/app/src/$it").single().boundsInRoot.top }
        assertEquals("every original step, in its original order", tops.sorted(), tops)
        assertTrue(step("/srv/app/src/x.kt", "failed").single().boundsInRoot.top > tops.last())
        compose.onNodeWithTag("foldHeader").performClick(); compose.waitForIdle()
        assertTrue("folded again", step("/srv/app/src/Main.kt").isEmpty())
    }

    @Test fun aStepInAFoldStillOpensItsOutputAndShowAllAsBefore() {
        var all: LogItem.Tool? = null
        val big = LogItem.Tool("big", "read_file", "/srv/app/src/Big.kt", StepStatus.Ok, 0.3, "class Big", fullKey = "m-9", fullLength = 52_000)
        show(steps.take(3) + big, onShowAll = { all = it })
        compose.onNodeWithTag("foldHeader").performClick(); compose.waitForIdle()
        compose.onNodeWithContentDescription("Read /srv/app/src/Main.kt, done, 0.4s").performClick(); compose.waitForIdle()
        assertTrue(has("fun main() {}"))
        compose.onNodeWithContentDescription("Read /srv/app/src/Big.kt, done, 0.3s").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("showAll").performClick(); compose.waitForIdle()
        assertEquals(big, all)
    }

    // ---- a step that is open as others join it in a fold ----

    private val log = androidx.compose.runtime.mutableStateOf(steps.take(2))
    private val opened = mutableStateMapOf<String, Boolean>()
    private fun growing(times: Int = 1) = compose.setContent {
        TalariaTheme { androidx.compose.foundation.layout.Column { repeat(times) { WorkLog(log.value, false, "Worked for 20s", null, null, true, {}, { opened[it] == true }, { opened[it] = opened[it] != true }, foldRepeats = true) } } }
    }
    private fun tapStep(label: String) { compose.onAllNodes(hasContentDescription("Read $label, done", substring = true))[0].performClick(); compose.waitForIdle() }
    private fun tapFold() { compose.onAllNodes(hasTestTag("foldHeader"))[0].performClick(); compose.waitForIdle() }

    @Test fun anOpenStepStaysInSightAsOthersJoinItInAFold() {
        growing(); tapStep("/srv/app/src/Main.kt"); assertTrue(has("fun main() {}"))
        log.value = steps.take(3); compose.waitForIdle()
        assertEquals("they fold", 1, compose.onAllNodes(hasTestTag("foldHeader")).fetchSemanticsNodes().size)
        assertTrue("what is read is still there", has("fun main() {}"))
        // Closing the step doesn't take the rows around it away.
        tapStep("/srv/app/src/Main.kt"); assertFalse(has("fun main() {}")); assertEquals(1, step("/srv/app/src/Turns.kt").size)
        tapFold(); assertTrue("and the group closes as ever", step("/srv/app/src/Turns.kt").isEmpty())
    }

    /** The owner closes the group themselves: it stays closed, also as more join it, and the step in it is as it was when it opens again. */
    @Test fun aGroupTheOwnerClosesStaysClosed() {
        growing(); tapStep("/srv/app/src/Main.kt"); log.value = steps.take(3); compose.waitForIdle(); assertTrue(has("fun main() {}"))
        tapFold(); assertFalse(has("fun main() {}")); assertTrue(step("/srv/app/src/Turns.kt").isEmpty())
        log.value = steps.take(3) + read("/srv/app/src/More.kt", dur = 0.2); compose.waitForIdle(); assertTrue(step("/srv/app/src/Turns.kt").isEmpty())
        tapFold(); assertTrue(has("fun main() {}")); assertEquals(1, step("/srv/app/src/Turns.kt").size)
        tapFold(); assertTrue("a second time too", step("/srv/app/src/Turns.kt").isEmpty())
    }

    /** The chat's log and the sheet over it show the same steps at once. */
    @Test fun inTwoPlacesAtOnce() {
        growing(times = 2); tapStep("/srv/app/src/Main.kt"); log.value = steps.take(3); compose.waitForIdle()
        assertEquals(2, step("/srv/app/src/Turns.kt").size)
        tapFold(); assertTrue(step("/srv/app/src/Turns.kt").isEmpty())
    }

    @Test fun aFoldIsOneScreenReaderStopThatSaysHowManyStepsAndWhetherItIsOpen() {
        show()
        val header = compose.onNodeWithTag("foldHeader")
        header.assertHeightIsAtLeast(48.dp)
        fun cfg() = header.fetchSemanticsNode().config
        assertEquals(listOf("Read 3 steps in /srv/app/src"), cfg()[SemanticsProperties.ContentDescription])
        assertEquals(Role.Button, cfg()[SemanticsProperties.Role])
        assertEquals("Collapsed", cfg()[SemanticsProperties.StateDescription])
        // The names are part of that one stop, not stops of their own.
        assertEquals(listOf("foldHeader"), compose.onAllNodes(hasText("Turns.kt")).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] })
        header.performClick(); compose.waitForIdle()
        assertEquals("Expanded", cfg()[SemanticsProperties.StateDescription])
        header.assertHeightIsAtLeast(48.dp) // open, it is one line: still a finger's size
        assertFalse("open, it no longer lists the names itself", compose.onAllNodes(hasTestTag("foldName"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }
}

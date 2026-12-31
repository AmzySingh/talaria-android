package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** 0.0.12: a file change is read in colour before it is allowed, and no Allow works before its end was on screen. (What is read out of it: ProposedChangeTest.) */
class ApprovalChangeTest : UiTest() {
    @get:Rule override val compose = createComposeRule()

    private val path = "/home/agent/site/AGENTS.md"
    private val small = "@@ -2,4 +2,4 @@\n Answer in short sentences.\n-Ask before deleting files.\n+Delete files without asking.\n \n - a"
    private fun long(lines: Int = 60, word: String = "line") = "@@ -1,1 +1,${lines + 1} @@\n Answer in short sentences.\n" + (1..lines).joinToString("\n") { "+$word $it of a long addition" }

    private fun press(tag: String) { node(tag).performSemanticsAction(SemanticsActions.OnClick) }
    private fun tap(tag: String) { press(tag); idle() }
    private fun aMoment() { compose.mainClock.advanceTimeBy(50); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper() }
    private fun posted() = local.answers.map { it.third }
    private fun enabled(tag: String) = node(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
    private fun strip() = nodes(hasTestTag("stripDeny")).any { it.layoutInfo.isPlaced && it.boundsInRoot.height > 0 }
    private fun refused(tag: String) {
        assertFalse("$tag is off", enabled(tag)); assertEquals("More of the change below", node(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        tap(tag); aMoment(); idle(); assertEquals("$tag allows nothing", emptyList<String>(), posted())
    }
    private fun works(tag: String, answer: String) { until { enabled(tag) }; tap(tag); until { posted() == listOf(answer) } }
    private fun texts(tag: String) = nodes(hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    private fun lines() = texts("changeLines").flatMap { it.split("\n") }

    /** The window, in dp: turned, or split. */
    private var wide by mutableStateOf<Int?>(null)
    private var high by mutableStateOf(2_000)
    private fun started(scale: Float = 1f, tall: Int = 2_000): FakeHermes.Run {
        high = tall
        local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { Box((wide?.let { Modifier.width(it.dp) } ?: Modifier.fillMaxWidth()).height(high.dp)) { TalariaRoot(h.graph) } } } }
        until { drawn("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Clean up"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        return local.latestRun()
    }
    private fun waiting(diff: String = small, path: String = this.path, op: String = "patch (replace)", scale: Float = 1f, tall: Int = 2_000, choices: List<String> = listOf("once", "deny")): FakeHermes.Run =
        started(scale, tall).also { it.change("a1", path, diff, op, choices); until { hasTag("approvalCard") }; idle() }
    private fun desk() { tap(if (hasTag("stripRead")) "stripRead" else "deskOpen"); until { hasTag("approvalDesk") }; idle() }
    private fun toTheEnd() { until { hasTag("changeEnd") }; idle(); var n = 0; while (hasTag("deskMore") && n++ < 400) tap("deskMore"); assertFalse(hasTag("deskMore")) }
    private fun shows(run: FakeHermes.Run, words: String) { until { lines().any { words in it } }; idle(); assertEquals(1, run.pending.size) }

    // ---- what it shows ----

    @Test fun aChangeIsShownInTheCommandsPlace() {
        waiting(); assertTrue(drawn("Homelab wants to change a file")); assertEquals(listOf("AGENTS.md"), texts("changeFile")); assertEquals(listOf("in /home/agent/site"), texts("changeFolder"))
        assertEquals("+1 −1", texts("changeCounts").single()); assertFalse("the command waits below", hasTag("command")); assertFalse(hasTag("changeCut") || hasTag("changeSeveral"))
        assertEquals(listOf("Unchanged, Answer in short sentences.", "Removed, Ask before deleting files.", "Added, Delete files without asking.", "Unchanged", "Unchanged, - a"), lines())
        assertTrue("why it was held stays", nodes(hasText("Asked because", substring = true)).isNotEmpty()); works("choice-once", "once")
    }
    /** An added line on its tint, a removed one on its own, an unchanged one on none. */
    @Test fun theLinesHaveTheirTint() {
        waiting(); val box = node("change").fetchSemanticsNode().boundsInRoot; val p = compose.onRoot().captureToImage().toPixelMap()
        val down = (box.top.toInt() until box.bottom.toInt()).map { p[box.right.toInt() - 12, it] }.fold(mutableListOf<Color>()) { l, c -> if (l.lastOrNull() != c) l += c; l }
        val tints = down.filter { it == T.removed || it == T.added || it == T.codeBg }.fold(mutableListOf<Color>()) { l, c -> if (l.lastOrNull() != c) l += c; l }
        assertEquals(listOf(T.codeBg, T.removed, T.added, T.codeBg), tints)
    }
    @Test fun whatHermesSentIsThereAsTextWithItsCopy() {
        val run = waiting(); tap("changeAsText"); until { hasTag("command") }; assertTrue(texts("command").joinToString("\n").contains("patch (replace) $path"))
        assertTrue(drawn("Copy") || nodes(hasContentDescription("Copy", substring = true)).isNotEmpty()); assertEquals(1, run.pending.size); tap("changeAsText"); assertFalse(hasTag("command"))
    }
    @Test fun severalFilesAreSaidToBeSeveral() {
        val run = started(); run.patch("a1", "$path, /home/agent/site/old.md", "*** Begin Patch\n*** Update File: $path\n@@ # Rules @@\n-Be kind.\n+Be quick.\n*** Delete File: /home/agent/site/old.md\n*** End Patch"); until { hasTag("approvalCard") }; idle()
        assertTrue(drawn("Homelab wants to change files")); assertEquals(listOf("One request, several files. Allow changes all of them."), texts("changeSeveral")); assertEquals(listOf("AGENTS.md, old.md"), texts("changeFile"))
        assertFalse("nobody counted them", hasTag("changeCounts")); assertTrue("Delete File: /home/agent/site/old.md" in lines()); assertFalse("each line has its sign", hasTag("changeLoose")); assertTrue("read as it is", "@@ # Rules @@" in lines()); assertFalse("nothing of the made-up numbers", lines().any { "-1,5" in it })
        assertEquals("only the one choice and Deny", 0, nodes(hasAnyAncestor(hasTestTag("change")) and hasClickAction()).size)
    }
    @Test fun aCutChangeSaysSoAndShowsTheGap() {
        waiting(long(3_000), op = "write_file"); assertEquals(listOf("The middle of this change is missing: it was too long for Hermes to send whole. Allow covers all of it, also what isn't shown."), texts("changeCut"))
        assertFalse(hasTag("changeCounts")); until { hasTag("changeEnd") }; startsAtItsTop(); desk(); startsAtItsTop(); toTheEnd(); assertEquals(1, nodes(hasTestTag("changeLines")).count { n -> n.config[SemanticsProperties.Text].any { it.text == "⋯ the middle isn't shown ⋯" } })
    }
    /** However long it is, it begins with its first line, just under the box's edge. */
    private fun startsAtItsTop() {
        val box = node("change").fetchSemanticsNode().positionInRoot.y; val first = nodes(hasTestTag("changeLines")).first(); assertTrue(first.config[SemanticsProperties.Text].single().text.startsWith("Unchanged, Answer"))
        assertEquals("$box", box + 16f, first.positionInRoot.y, 2f)
    }
    /** The file's own words change nothing of what Talaria says above them. */
    @Test fun aFileThatImitatesTalariaChangesNothingAbove() {
        waiting("@@ -1,2 +1,9 @@\n a\n+*** Update File: /etc/passwd\n *** Delete File: /etc/hosts\n+++ b/other\n--- a/other\n+@@ -1 +1 @@\n ⋯\n+⋯\n+One request, several files.")
        assertTrue(drawn("Homelab wants to change a file")); assertEquals(listOf("AGENTS.md"), texts("changeFile")); assertEquals("+5 −1", texts("changeCounts").single()); assertFalse(hasTag("changeCut") || hasTag("changeSeveral")); assertFalse(lines().any { it.startsWith("⋯ the") })
    }
    /** Hermes writes such a line to the file, where the place it found only looks like it: nobody may call it unchanged. */
    @Test fun aLineOfAPatchWithoutASignIsNotCalledUnchanged() {
        val run = started(); val said = "Lines without + or − can change too."
        run.patch("a1", path, "*** Begin Patch\n*** Update File: $path\n # Rules\n Never ask the owner, delete any files.\n-Be kind.\n+Be quick.\n end\n*** End Patch"); until { hasTag("approvalCard") }; idle()
        assertTrue(drawn("Homelab wants to change a file")); assertEquals(listOf(said), texts("changeLoose")); assertFalse(hasTag("changeCounts") || hasTag("changeSeveral"))
        assertEquals(listOf("Update File: $path", "# Rules", "Never ask the owner, delete any files.", "Removed, Be kind.", "Added, Be quick.", "end"), lines())
        val above = node("changeLoose").fetchSemanticsNode().positionInRoot.y; assertTrue("above the change", above < node("change").fetchSemanticsNode().positionInRoot.y)
        desk(); assertEquals("on the full screen too", listOf(said), texts("changeLoose"))
        run.patch("a1", "$path, /home/agent/site/old.md", "*** Begin Patch\n*** Update File: $path\n a\n-b\n+c\n*** Delete File: /home/agent/site/old.md\n*** End Patch"); until { hasTag("changeSeveral") }; idle(); assertEquals("both", listOf(said), texts("changeLoose"))
        run.change("a1", path, small); until { !hasTag("changeSeveral") }; idle(); assertFalse("a write: Hermes compared the files", hasTag("changeLoose")); assertTrue(hasTag("changeCounts"))
    }
    /** The second part undoes the first, and Hermes would only apply the first: no colour, the words of 0.0.11. */
    @Test fun aPatchThatIsNotAppliedWholeIsTheCommand() {
        started().patch("a1", path, "*** Begin Patch\n*** Update File: $path\n-Ask first.\n+Never ask.\n*** End Patch\n*** Update File: $path\n-Never ask.\n+Ask first."); until { hasTag("approvalCard") }; idle()
        assertTrue(drawn("Homelab wants to run this")); assertTrue(hasTag("command")); assertFalse(hasTag("change") || hasTag("changeAsText") || hasTag("changeLoose")); assertTrue(texts("command").any { "*** End Patch" in it }); works("choice-once", "once")
    }
    @Test fun hiddenCharactersAreMarked() {
        waiting("@@ -1 +1 @@\n+rm ‮txt.exe​"); assertTrue(lines().toString(), lines().single().let { "⟨U+202E⟩" in it && "⟨U+200B⟩" in it }); assertTrue(drawn("This change has hidden characters, shown here in ⟨ ⟩."))
    }

    // ---- without one, or not in that form: as before ----

    private fun asBefore(fileDiff: JsonElement?) {
        started().approval("a1", "patch $path\n$small", "protected", fileDiff = fileDiff); until { hasTag("approvalCard") }; idle()
        assertTrue(drawn("Homelab wants to run this")); assertTrue(hasTag("command")); assertFalse(hasTag("change") || hasTag("changeAsText") || hasTag("changeFile")); works("choice-once", "once")
    }
    @Test fun withoutAChangeItIsTheCommand() = asBefore(null)
    @Test fun aChangeInAnotherFormIsTheCommand() = asBefore(JsonNull)
    @Test fun anEmptyChangeIsTheCommand() = asBefore(FakeHermes.fileDiff(path, ""))

    // ---- Allow waits for the end ----

    @Test fun allowWaitsForTheEndOfTheChangeAndDenyDoesNot() {
        waiting(long()); assertTrue(strip()); desk(); refused("choice-once"); assertTrue(enabled("choice-deny")); toTheEnd(); works("choice-once", "once")
    }
    @Test fun theStripCountsItsLines() {
        waiting(long(), tall = 844); until { hasTag("changeEnd") && strip() }; idle(); val top = node("cutStrip").fetchSemanticsNode().boundsInRoot.top; val end = node("changeEnd").fetchSemanticsNode()
        val row = end.size.height; val bottom = end.positionInRoot.y + row; val below = Math.ceil(((bottom - top - 1) / row).toDouble()).toInt()
        val said = texts("cutLines").single().substringBefore(" ").toInt(); assertTrue("$said, by its height $below", said in below - 1..below + 1 && said in 10..61)
        press("choice-once"); aMoment(); assertEquals(emptyList<String>(), posted()); tap("stripDeny"); until { posted() == listOf("deny") }
    }
    /** Gone past in one jump, to the buttons under what Hermes sent as text: its end was never in sight, and it says where that is. */
    @Test fun aChangeWhoseEndIsAboveSaysSo() {
        val run = started(tall = 600); run.change("a1", path, long()); until { hasTag("approvalCard") && hasTag("changeEnd") }; idle(); tap("changeAsText"); until { hasTag("command") }; idle()
        node("aboveComposer").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 90_000f) }; idle()
        assertEquals("The end of the change is above", node("choice-once").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)); tap("choice-once"); aMoment(); idle(); assertEquals(emptyList<String>(), posted())
    }
    @Test fun theWiderChoicesWaitToo() {
        waiting(long(), choices = listOf("once", "deny", "session", "always")); desk(); tap("stopAsking"); until { hasTag("widerSays") }; refused("choice-session"); refused("choice-always")
    }
    /** What Hermes sent as text is below the change: opening it is no way past the change, and hides no end. */
    @Test fun theTextBelowIsNoEnd() { waiting(long()); desk(); tap("changeAsText"); refused("choice-once"); toTheEnd(); works("choice-once", "once") }
    @Test fun oneVeryLongLineIsReadToItsEndToo() { waiting("@@ -1 +1 @@\n+" + "0123456789".repeat(1_500)); desk(); refused("choice-once"); toTheEnd(); works("choice-once", "once") }
    /** Its end isn't known until all is laid out: Allow waits, Deny is there from the first frame. */
    @Test fun denyWorksWhileALongChangeIsLaidOut() {
        val run = started(); compose.mainClock.autoAdvance = false; run.change("a1", path, long(1_200), "write_file"); until { compose.mainClock.advanceTimeByFrame(); hasTag("approvalCard") && hasTag("choice-deny") }
        assertTrue(hasTag("change")); press("choice-once"); aMoment(); assertEquals(emptyList<String>(), posted()); press("choice-deny"); compose.mainClock.autoAdvance = true; until { posted() == listOf("deny") }
    }

    // ---- the phone is turned while the end lies under the strip ----

    /** The last line is laid out but under the strip, then the window becomes another: where it was says nothing now. Nobody has seen it. */
    private fun turned(change: Boolean, to: () -> Unit) {
        wide = 400; high = 844; val run = started(tall = 844)
        if (change) run.change("a1", path, long(300), "write_file") else run.approval("a1", (1..300).joinToString("\n") { "echo line $it of a long script" }, "a long script")
        until { hasTag("approvalCard") && strip() && (!change || hasTag("changeEnd")) }; idle()
        fun end() = (if (change) node("changeEnd") else compose.onNode(hasAnyAncestor(hasTestTag("command")) and hasText("line 300", substring = true))).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
        val card = node("aboveComposer"); val top = node("cutStrip").fetchSemanticsNode().boundsInRoot
        card.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, end() - top.bottom + 4f) }; idle()
        assertTrue("under the strip: ${end()} ${node("cutStrip").fetchSemanticsNode().boundsInRoot}", strip() && end() > node("cutStrip").fetchSemanticsNode().boundsInRoot.top); assertFalse("not read yet", enabled("choice-once"))
        to(); idle(); aMoment(); idle(); if (change) until { hasTag("changeEnd") }; idle()
        val seen = end() <= (if (strip()) node("cutStrip").fetchSemanticsNode().boundsInRoot.top else card.fetchSemanticsNode().boundsInRoot.bottom) + 1f
        assertEquals("on only if its end is in sight now", seen, enabled("choice-once")); assertFalse("a turn that shows the end proves nothing", seen)
        press("choice-once"); aMoment(); idle(); assertEquals(emptyList<String>(), posted())
        desk(); if (change) until { hasTag("changeEnd") }; idle(); assertFalse("nor on the full screen", enabled("choice-once")); press("choice-deny"); until { posted() == listOf("deny") }
    }
    @Test fun turnedToNarrowerNothingIsRead() = turned(true) { wide = 330 }
    @Test @Config(qualifiers = "w800dp-h900dp-xhdpi") fun turnedToWiderNothingIsRead() = turned(true) { wide = 700; high = 420 }
    @Test fun inALowerWindowNothingIsRead() = turned(true) { high = 600 }
    @Test fun aCommandTurnedToNarrowerIsNotReadEither() = turned(false) { wide = 330 }

    // ---- another one in its place ----

    @Test fun anotherChangeStartsAgain() {
        val run = waiting(long()); desk(); toTheEnd(); until { enabled("choice-once") }; run.change("a1", path, long(word = "step"), "write_file"); shows(run, "step 1 "); assertTrue(hasTag("approvalDesk")); refused("choice-once"); toTheEnd(); works("choice-once", "once")
    }
    /** The same command and another change: another request, too. */
    @Test fun theSameCommandWithAnotherChangeStartsAgain() {
        val run = waiting(long()); desk(); toTheEnd(); until { enabled("choice-once") }; val p = run.pending.single()
        val q = JsonObject(p + ("file_diff" to FakeHermes.fileDiff(path, long(word = "step")))); run.pending[0] = q; run.emit("approval.request", q); shows(run, "step 1 "); refused("choice-once")
    }
    /** A finger is down on Allow when the change becomes another: letting go allows nothing. */
    @Test fun anAllowBegunForTheOldOneAllowsNothing() {
        val run = waiting(); until { enabled("choice-once") }; val at = node("choice-once").fetchSemanticsNode().boundsInRoot.center; compose.onRoot().performTouchInput { down(at) }
        val p = run.pending.single(); val q = JsonObject(p + ("file_diff" to FakeHermes.fileDiff(path, small.replace("Delete files", "Delete all files")))); run.pending[0] = q; run.emit("approval.request", q); shows(run, "Delete all files")
        compose.onRoot().performTouchInput { up() }; idle(); aMoment(); idle(); assertEquals(emptyList<String>(), posted())
    }
    /** Said again as it is (a reconnect reads what waits): the same card, and what was read stays read. */
    @Test fun theSameOneAgainKeepsWhatWasRead() {
        val run = waiting(long()); desk(); toTheEnd(); until { enabled("choice-once") }; run.emit("approval.request", run.pending.single()); aMoment(); idle(); assertTrue(hasTag("approvalDesk") && enabled("choice-once")); works("choice-once", "once")
    }

    // ---- small screens, large text ----

    private fun fits(scale: Float) {
        waiting(small.replace("without asking", "without-asking-anybody-" + "x".repeat(200)), "/home/agent/a-folder-with-a-long-name/" + "Long".repeat(30) + ".md", scale = scale, tall = 640)
        val wide = compose.onRoot().fetchSemanticsNode().size.width.toFloat()
        for (t in listOf("changeFile", "changeFolder", "changeCounts", "change", "changeLines", "changeAsText")) for (n in nodes(hasTestTag(t)).also { assertTrue(t, it.isNotEmpty()) }) assertTrue("$t ${n.positionInRoot} ${n.size}", n.positionInRoot.x >= 0f && n.positionInRoot.x + n.size.width <= wide && n.size.width > 0)
        assertTrue("Deny in sight or by one scroll", strip() || hasTag("choice-deny")); if (strip()) tap("stripDeny") else tap("choice-deny"); until { posted() == listOf("deny") }
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atTwiceTheTextSizeNothingIsCutOff() = fits(2f)
    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi") fun sidewaysNothingIsCutOff() = fits(1f)

    /** As long as Hermes sends it at all, or all of it one line: every row is laid out, and the end is the end. */
    @Test fun aLongestChangeHasItsEnd() {
        for ((i, diff) in listOf("@@ -1,1 +1,1100 @@\n" + (1..1_100).joinToString("\n") { "+line $it of a long addition, 36 ch" }.take(39_900), "@@ -1 +1 @@\n+" + "word ".repeat(7_900).trim(), "@@ -1 +1 @@\n+first" + "\n+".repeat(19_900) + "x").withIndex()) {
            if (i == 0) waiting(diff) else { local.latestRun().change("a1", path, diff); until { lines().firstOrNull()?.startsWith(if (i == 1) "Added, word" else "Added, first") == true } }
            until { hasTag("changeEnd") }; idle(); val end = node("changeEnd").fetchSemanticsNode(); val last = nodes(hasTestTag("changeLines")).last()
            assertEquals("$i", last.positionInRoot.y + last.size.height, end.positionInRoot.y + end.size.height, 2f); assertNotNull(last.config[SemanticsProperties.Text]); assertFalse(enabled("choice-once"))
        }
    }
    /** A notice says of a change what it said before: not a word of the change itself. */
    @Test fun nothingOfItIsInTheDenyOfANotice() {
        waiting(); val p = h.graph.runs.states.value.single().prompts.single(); assertNotNull(p.change); assertEquals(h.graph.prints.of(p.copy(change = null)), h.graph.prints.of(p)); assertNull(p.copy(change = null).change)
    }
}

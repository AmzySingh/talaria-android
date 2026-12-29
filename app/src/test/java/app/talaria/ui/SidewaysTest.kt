package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** 0.0.9: a phone on its side with the keyboard open: the chat stands beside the message box. What is typed, and the line that is read, stay. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w844dp-h390dp-land-night-xhdpi", application = TestApp::class)
class SidewaysTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var s: FakeHermes.Session
    private val nav = Navigator(Screen.List)
    private lateinit var focus: FocusManager
    private lateinit var keys: InputModeManager
    /** The window, where a test turns or resizes it. */
    private val window = mutableStateOf<DpSize?>(null)
    @After fun tearDown() { local.close() }

    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun hasTag(t: String) = nodes(t).isNotEmpty()
    private fun nodes(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes()
    private fun rect(t: String) = nodes(t).single().let { Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle() }
    private val model get() = h.graph.runs.shownBy(chatKey("agent-0", s.id)).filterIsInstance<ChatModel>().first()

    // Every paragraph another one, with words of all lengths: lines end elsewhere at every width.
    private fun para(n: Int) = (1..38).joinToString(" ") { i -> "w$n.$i" + "abcdefghij".take((n * 7 + i * 5) % 9) } + "."
    private val long = "Begins here.\n\n" + (1..9).joinToString("\n\n") { if (it == 4) "- ${para(it)}\n- ${para(40)}\n\n```\nls -la /var/log\ndu -sh *\n```" else para(it) } + "\n\nEnds here."

    private fun open(reply: String = long, scale: Float = 1f, title: String = "Web server", unread: Boolean = false) {
        s = with(local) { newSession(title).also { it.addMessage(msg("user", "How is it?")); it.addMessage(msg("assistant", reply)) } }
        h = UiHarness("Local" to local); if (unread) h.write { setUnread(chatKey("agent-0", s.id), true) }
        compose.setContent {
            focus = LocalFocusManager.current; keys = LocalInputModeManager.current; val d = LocalDensity.current; val real = LocalWindowInfo.current; val phone = LocalConfiguration.current; val at = window.value
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
                if (at == null) TalariaTheme { TalariaRoot(h.graph, nav = nav) } else CompositionLocalProvider(
                    LocalWindowInfo provides object : WindowInfo by real { override val containerSize = with(d) { IntSize(at.width.roundToPx(), at.height.roundToPx()) } },
                    LocalConfiguration provides android.content.res.Configuration(phone).apply { screenWidthDp = at.width.value.toInt(); screenHeightDp = at.height.value.toInt() },
                ) { Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(at)) { TalariaTheme { TalariaRoot(h.graph, nav = nav) } } }
            }
        }
        until { has(title) }; idle(); compose.onNodeWithText(title).performClick(); until { hasTag("composer") && hasTag("copyAnswer") || reply === long && hasTag("composer") && has("w9.38") }; idle()
    }
    private val view get() = (compose.onAllNodes(isRoot())[0].fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
    private fun insets(keyboard: Int, side: Int = 0, hole: Int = 0, bar: Int = 24) = WindowInsetsCompat.Builder().apply {
        fun px(v: Int) = v * 2
        setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(keyboard))); setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0)
        setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(bar), 0, 0)); setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, px(side), 0))
        setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(px(hole), 0, 0, 0))
    }.build()
    private fun keyboard(dp: Int, side: Int = 0, hole: Int = 0) { compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, insets(dp, side, hole)) }; idle() }
    private fun type(text: String) { compose.onNodeWithTag("composer").performClick(); compose.onNodeWithTag("composer").performTextInput(text); idle() }
    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun focused() = compose.onNodeWithTag("composer").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true

    /** As drawn: the chat left, the box right, both down to the keyboard. */
    private fun assertBeside(high: Int, wide: Int = 844, from: Int = 0) {
        val c = rect("conversation"); val b = rect("composerSurface"); val half = (from + wide / 2) * 2f
        assertEquals("the chat's half: $c", from * 2f, c.left, 1f); assertEquals("$c", half, c.right, 1f)
        assertTrue("the box in the other: $b", b.left >= half && b.right <= (from + wide) * 2f); assertEquals("on the keyboard", high * 2f - 12f, b.bottom, 1f)
        assertTrue("inside the window: $b", b.top >= 24 * 2f)
    }
    private fun assertBelow() { val c = rect("conversation"); val b = rect("composerContainer"); assertTrue("$b under $c", b.top >= c.bottom - 1); assertEquals(c.left, b.left, 1f); assertEquals(c.right, b.right, 1f) }

    // ---- where the two stand ----

    @Test fun theChatStandsBesideTheBoxWhileTheKeyboardIsOpen() {
        open(); type("Which images"); keyboard(0); val before = rect("conversation") to rect("composerSurface"); assertBelow()
        keyboard(200); assertBeside(190); val c = rect("conversation"); assertEquals("down to the keyboard", 190 * 2f, c.bottom, 1f); assertTrue("as much of it as fits: $c", c.height > 300)
        assertFalse("the list has stepped aside", hasTag("listPane")); assertEquals("Which images", box()); assertTrue(focused())
        keyboard(0); assertBelow(); assertEquals("as it was", before, rect("conversation") to rect("composerSurface")); assertEquals("Which images", box()); assertTrue(hasTag("listPane"))
    }
    /** The keyboard comes up over many frames, and grows and shrinks a little while it is typed on: the two change places once. */
    @Test fun theyChangePlacesOnceAsTheKeyboardSlides() {
        open(); type("Which images"); keyboard(0); val whole = rect("composerSurface").left; val lefts = mutableListOf<Float>()
        fun slide(from: Int, to: Int) {
            val a = android.view.WindowInsetsAnimation(android.view.WindowInsets.Type.ime(), null, 300); val v = view
            val bounds = android.view.WindowInsetsAnimation.Bounds(android.graphics.Insets.NONE, android.graphics.Insets.of(0, 0, 0, maxOf(from, to) * 2))
            compose.runOnUiThread { v.dispatchWindowInsetsAnimationPrepare(a); v.dispatchApplyWindowInsets(insets(to).toWindowInsets()!!); v.dispatchWindowInsetsAnimationStart(a, bounds) }
            for (i in 0..10) {
                val now = from + (to - from) * i / 10
                compose.runOnUiThread { v.dispatchWindowInsetsAnimationProgress(insets(now).toWindowInsets()!!, listOf(a)) }
                compose.waitForIdle(); lefts += rect("composerSurface").left
                assertEquals("$now: on the keyboard", (390 - now) * 2f, rect("composerContainer").bottom, 2f)
            }
            compose.runOnUiThread { v.dispatchWindowInsetsAnimationEnd(a) }; idle()
        }
        slide(0, 200); assertBeside(190); assertEquals("beside from the first frame on: $lefts", 1, lefts.toSet().size); assertTrue(lefts[0] > whole)
        lefts.clear(); slide(200, 0); assertEquals("and over it from the first one on: $lefts", listOf(whole), lefts.toSet().toList()); assertBelow()
        keyboard(200); for (k in listOf(150, 110, 90, 150)) { keyboard(k); assertBeside(390 - k) } // a row more, a row less, one word's height: no swinging
    }
    @Test fun aKeyboardThatLeavesHeightEnoughChangesNothing() { open(); type("Hello"); keyboard(60); assertBelow(); assertTrue(hasTag("listPane")) }
    /** Only its own box: the list's search beside it needs the list. */
    @Test fun typingInTheListLeavesTheListThere() { open(); keyboard(200); assertBelow(); assertTrue(hasTag("listPane")) }

    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun uprightNothingChanges() { open(); type("Hello"); keyboard(300); assertBelow(); assertEquals(544 * 2f - 12f, rect("composerSurface").bottom, 1f); assertTrue(hasTag("picker")) }
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun aTabletHasHeightEnough() { open(); type("Hello"); keyboard(350); assertBelow(); assertTrue(hasTag("listPane")) }
    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi") fun aSmallPhoneWithItsButtonsAndItsCameraAtTheSides() {
        open(); type("Which images are the largest, and which of them can go"); keyboard(170, side = 48, hole = 32); assertBeside(150, wide = 560, from = 32)
        val send = nodes("send").single().boundsInRoot; assertEquals(96f, send.width, 1f); assertEquals(96f, send.height, 1f); assertTrue("$send", send.right <= (640 - 48) * 2f)
    }
    @Test fun inLargeTextTheWordsAndTheButtonsAreThere() {
        open(scale = 2f); type("Which images are the largest"); keyboard(200); assertBeside(190)
        val text = rect("composerTextContent"); val b = rect("composerSurface"); val send = nodes("send").single().boundsInRoot
        assertTrue("a line of the words at least: $text in $b", text.height >= 44 && text.top >= b.top); assertTrue("$send in $b", send.height >= 95f && send.bottom <= b.bottom && send.top >= text.bottom - 1)
    }
    @Test fun turnedWhileTyping() {
        window.value = DpSize(390.dp, 800.dp); open(); type("Half a sen"); keyboard(300); assertBelow(); toMiddle(); val read = lastLine()
        window.value = DpSize(800.dp, 390.dp); keyboard(200); assertBeside(190, wide = 800); assertEquals("Half a sen", box()); assertTrue(focused()); assertInSight(read)
        window.value = DpSize(390.dp, 800.dp); keyboard(300); assertBelow(); assertEquals("Half a sen", box()); assertInSight(read)
    }

    // ---- what is being typed ----

    @Test fun theWordsTheirCursorAndUndoAreKept() {
        open(); type("Which images are large"); compose.onNodeWithTag("composer").performTextInputSelection(TextRange(6)); compose.waitForIdle()
        val field = nodes("composer").single().id
        keyboard(200); assertEquals(TextRange(6), nodes("composer").single().config[SemanticsProperties.TextSelectionRange]); assertTrue(focused())
        compose.onNodeWithTag("composer").performTextInput("old "); idle(); assertEquals("Which old images are large", box())
        keyboard(0); assertEquals(TextRange(10), nodes("composer").single().config[SemanticsProperties.TextSelectionRange]); assertEquals("the same box", field, nodes("composer").single().id); assertTrue(focused())
        assertEquals("Which old images are large", h.graph.drafts[chatKey("agent-0", s.id)].text)
        // Undone after two changes of place: what was typed before them goes, and comes back beside the chat.
        fun ctrl(code: Int) { compose.onNodeWithTag("composer").performKeyPress(androidx.compose.ui.input.key.KeyEvent(object : android.view.KeyEvent(0, 0, ACTION_DOWN, code, 0, META_CTRL_ON or META_CTRL_LEFT_ON) { override fun getUnicodeChar() = 0 })); idle() }
        ctrl(android.view.KeyEvent.KEYCODE_Z); assertEquals("Which images are large", box())
        keyboard(200); ctrl(android.view.KeyEvent.KEYCODE_Y); assertEquals("Which old images are large", box())
    }
    @Test fun aLongTextGrowsUpwardsInItsHalf() {
        open(); type("One"); keyboard(200); val one = rect("composerSurface"); val chat = rect("conversation")
        compose.onNodeWithTag("composer").performTextInput(" two three four five six seven eight nine"); idle(); val two = rect("composerSurface")
        assertTrue("higher: $one, $two", two.height > one.height); assertEquals(one.bottom, two.bottom, 1f); assertEquals(one.left, two.left, 1f)
        compose.onNodeWithTag("composer").performTextInput(" and more of it, on and on,".repeat(20)); idle(); assertBeside(190); assertEquals("the chat has kept its room", chat, rect("conversation"))
        val send = nodes("send").single().boundsInRoot; assertEquals(96f, send.height, 1f)
        // The writing space at half: in its half too. At full it has the screen, as before.
        compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle(); assertTrue(rect("writingDesk").left >= 844f); assertEquals(chat, rect("conversation"))
        compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle(); assertFalse(hasTag("conversation")); assertTrue(rect("writingDesk").width > 700); assertTrue(box().startsWith("One two"))
        compose.onNodeWithTag("writingHalf", useUnmergedTree = true).performClick(); idle(); assertTrue(rect("writingDesk").left >= 844f); assertEquals(chat, rect("conversation"))
    }
    @Test fun whatIsAttachedStandsUnderTheChat() {
        open(); type("Look"); keyboard(200)
        val u = android.net.Uri.parse("content://other.app/notes.txt"); org.robolectric.Shadows.shadowOf(h.context.contentResolver).registerInputStreamSupplier(u) { "Some notes".byteInputStream() }
        compose.runOnUiThread { model.attach(listOf(u)) }; until { hasTag("attachBar") && model.files.isNotEmpty() }; idle()
        assertBeside(190); val a = rect("attachBar"); assertTrue("$a", a.right <= 844f && a.bottom <= 380f && a.top >= rect("conversation").bottom); keyboard(0); assertEquals(1, model.files.size); assertBelow()
    }
    @Test fun theSlashMenuCanBeReadAndUsed() {
        open(); type("/"); keyboard(200); val m = rect("slashMenu"); assertTrue("$m", m.height >= 200 && m.top >= 48 && m.bottom <= 380); assertFalse("not on the box", m.overlaps(rect("composerSurface")))
        compose.onNodeWithTag("composer").performTextClearance(); idle(); assertBeside(190); assertTrue(rect("conversation").height > 300)
    }

    // ---- while a task works ----

    private fun ask(text: String = "check it"): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n && hasTag("liveLine") }; return local.latestRun() }
    @Test fun theChoicesStandUnderTheChatAndTheWordsKeepTheirRoom() {
        open(); ask(); type("Also look at the logs of last week"); keyboard(200); assertBeside(190)
        val q = rect("queueWhen"); assertTrue("$q", q.right <= 844f && q.top >= rect("conversation").bottom - 1); assertEquals("level with the box", rect("composerSurface").bottom, q.bottom, 2f)
        listOf("Add now", "When it’s done", "If it succeeds").forEach { w -> assertTrue(w, has(w) || has(w.replace('’', '\''))) }
        compose.onNodeWithText("If it succeeds").performClick(); idle(); assertBeside(190); assertEquals("Also look at the logs of last week", box())
    }
    /** What needs the whole width has it, and what was typed is there after. */
    @Test fun anApprovalOrAQuestionThatComesHasTheWidth() {
        open(); val run = ask(); type("half typed"); keyboard(200); assertBeside(190)
        run.approval("p1", "docker image prune -a"); until { hasTag("approvalCard") }; idle(); assertTrue("as before", rect("composerSurface").left < 844f && rect("composerSurface").width > 700); assertEquals("half typed", box())
        run.settle("p1"); until { !hasTag("approvalCard") }; idle(); assertBeside(190); assertEquals("half typed", box())
        run.clarify("q1", "Which one?", listOf("This", "That")); until { has("Which one?") }; idle(); assertTrue(rect("composerSurface").width > 700)
        run.settle("q1"); until { !has("Which one?") }; idle(); assertBeside(190); assertEquals("half typed", box())
    }
    @Test fun findHasTheWidth() {
        open(); type("half typed"); keyboard(200); assertBeside(190); compose.runOnUiThread { view.clearFocus() }; keyboard(0); compose.openFindBar("w5"); keyboard(200)
        val c = rect("conversation"); assertTrue("$c", !hasTag("composer") && c.width > 700)
    }

    // ---- the line that is read ----

    private data class Line(val piece: String, val last: Int)
    private fun layout(n: SemanticsNode) = mutableListOf<TextLayoutResult>().also { l -> compose.runOnUiThread { n.config[SemanticsActions.GetTextLayoutResult].action!!(l) } }.single()
    private fun pieces() = compose.onAllNodes(hasText(".", substring = true), useUnmergedTree = true).fetchSemanticsNodes().filter { n -> n.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null && n.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.startsWith("w") == true }
    private fun name(n: SemanticsNode) = n.config[SemanticsProperties.Text].first().text
    private fun edge() = rect("conversation").let { it.bottom - if (it.width < 860 && rect("composerSurface").left >= it.right) 16f else 48f }
    /** The last line that is wholly over the chat's lower edge. */
    private fun lastLine(): Line = pieces().flatMap { n -> val l = layout(n); (0 until l.lineCount).map { i -> Triple(name(n), l.getLineEnd(i, visibleEnd = true) - 1, n.positionInRoot.y + l.getLineBottom(i)) } }.filter { it.third <= edge() + 1 }.maxBy { it.third }.let { Line(it.first, it.second) }
    private fun bottom(l: Line): Float { val n = pieces().single { name(it) == l.piece }; val t = layout(n); return n.positionInRoot.y + t.getLineBottom(t.getLineForOffset(l.last)) }
    private fun assertInSight(l: Line) { val y = bottom(l); assertTrue("$l at $y, the edge at ${edge()}", y in edge() - 46f..edge() + 2f) }
    private fun up(px: Float) { compose.onNodeWithTag("conversation").performTouchInput { val x = centerX; down(androidx.compose.ui.geometry.Offset(x, 20f)); var left = px; while (left > 0) { moveBy(androidx.compose.ui.geometry.Offset(0f, minOf(left, 60f))); left -= 60f; advanceEventTime(30) }; repeat(6) { advanceEventTime(60); moveBy(androidx.compose.ui.geometry.Offset.Zero) }; up() }; idle() }
    private fun toMiddle() { repeat(3) { up(420f) } }

    @Test fun theLineThatIsReadStaysToAndFro() {
        open(); type("x"); keyboard(0)
        for (step in 1..7) {
            up(330f + step * 7); val read = lastLine(); val at = bottom(read) - edge()
            keyboard(200); assertBeside(190); assertInSight(read); assertEquals("as far over the edge", at, bottom(read) - edge(), 2f)
            keyboard(230); assertInSight(read); keyboard(200)
            keyboard(0); assertBelow(); assertInSight(read); assertEquals("$step: exactly where it was", at, bottom(read) - edge(), 2f)
            repeat(3) { keyboard(200); keyboard(0) }; assertEquals("$step: also after some more", at, bottom(read) - edge(), 2f)
        }
    }
    @Test fun atTheEndItStaysAtTheEnd() { open(); type("x"); keyboard(0); repeat(2) { keyboard(200); assertAtEnd(); keyboard(0); assertAtEnd() } }
    private fun assertAtEnd() { val b = nodes("copyAnswer").single().boundsInRoot; val c = rect("conversation"); assertTrue("$b in $c", b.height > 60 && b.bottom <= c.bottom + 1); assertFalse(hasTag("jumpLatest")) }
    /** Opened on a reply not read yet that fits: beside the box it has more lines, and still its end is what shows. */
    @Test @Config(qualifiers = "w800dp-h390dp-land-night-xhdpi") fun aNewReplyThatFitsKeepsItsEnd() {
        open("Begins here. " + para(1).take(250) + "\n\nShall I go on?", unread = true); assertAtEnd()
        type("x"); keyboard(200); assertBeside(190, wide = 800); assertAtEnd(); keyboard(0); assertAtEnd()
    }

    /** Opened at the start of a long one: that is where it stays, beside the box and over it. */
    @Test fun aNewReplyThatIsLongKeepsItsStart() {
        open(unread = true); fun assertAtStart() { val c = rect("conversation"); val first = compose.onNodeWithText("Begins here.", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y; assertTrue("$first in $c", first in c.top..c.top + 120f) }
        assertAtStart(); type("x"); keyboard(200); assertBeside(190); assertAtStart(); keyboard(0); assertAtStart()
    }

    /** Typed in the moment after Send, the chat may stay at the question, whichever way the phone is held: that isn't what is looked at here. */
    private fun toTheEnd() { if (hasTag("jumpLatest")) { compose.onNodeWithTag("jumpLatest").performClick(); idle() } }
    @Test fun aReplyThatIsFollowedGoesOnBeingFollowed() {
        open(); val run = ask("go"); var said = ""; fun say(n: Int) { val w = (if (said.isEmpty()) "" else "\n\n") + para(n); said += w; run.delta(w); until { has("w$n.38") }; idle() }
        type("x"); say(11); say(12); say(13); say(14); val c = { rect("conversation") }
        compose.onNodeWithTag("composer").performClick(); toTheEnd()
        fun atEnd(n: Int) { val y = pieces().single { name(it).startsWith("w$n.") }.let { it.positionInRoot.y + it.size.height }; assertTrue("w$n ends at $y in ${c()}", y in c().top..c().bottom) }
        atEnd(14); keyboard(200); assertBeside(190); atEnd(14); say(15); atEnd(15); keyboard(0); atEnd(15); say(16); atEnd(16)
    }
    @Test fun aReplyThatIsReadWhileItGrowsStaysWhereItIsRead() {
        open(); val run = ask("go"); fun say(n: Int) { run.delta("\n\n" + para(n)); until { has("w$n.38") }; idle() }
        type("x"); (11..18).forEach(::say); toTheEnd(); up(400f); up(300f); val read = lastLine()
        keyboard(200); assertBeside(190); assertInSight(read); say(19); assertInSight(read); say(20); assertInSight(read)
        keyboard(0); assertInSight(read); say(21); assertInSight(read)
        keyboard(200); run.finish(output = (11..21).joinToString("\n\n") { para(it) }); until { h.graph.runs.trackers.value.isEmpty() }; idle(); assertInSight(read)
        keyboard(0); assertTrue("another row by now, which began with its own last line: a line further up at most", bottom(read) in edge() - 96f..edge() + 2f)
    }

    // ---- the full writing space over it: the chat is out of sight, and where it was after ----

    private fun back() { compose.runOnUiThread { (view.context as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }; idle() }
    private fun full() { repeat(2) { compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }; assertFalse("out of sight", hasTag("conversation")); assertTrue(hasTag("writingDesk")) }
    /** Reads in the middle, types, the whole screen for the words; [inside]; Back (the space). */
    private fun overAndBack(inside: (closes: () -> Unit) -> Unit) {
        open(); type("half typed"); keyboard(0); toMiddle(); val read = lastLine(); val at = bottom(read) - edge()
        var shut = false; keyboard(200); val then = bottom(read) - edge(); full(); inside { keyboard(0); shut = true }; back(); assertTrue(hasTag("conversation"))
        assertEquals("the keyboard ${if (shut) "closed" else "open"}", if (shut) at else then, bottom(read) - edge(), 2f)
        keyboard(0); assertEquals("where it was", at, bottom(read) - edge(), 2f); assertEquals("half typed", box())
    }
    @Test fun theFullSpaceKeepsTheLine() = overAndBack { it() }
    @Test fun alsoWithTheKeyboardOpenAllAlong() = overAndBack { }
    @Test @Config(qualifiers = "w800dp-h390dp-land-night-xhdpi") fun alsoInOnePane() = overAndBack { it() }
    @Test @Config(qualifiers = "w800dp-h390dp-land-night-xhdpi") fun alsoInOnePaneWithTheKeyboard() = overAndBack { }
    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun alsoUpright() = overAndBack { it() }
    /** Right at the start of the chat there is nothing over it that a higher list could show. */
    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun alsoAtTheVeryStart() {
        open(); type("half typed"); keyboard(300); repeat(20) { up(420f) }; fun first() = compose.onNodeWithText("How is it?", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        val was = first(); assertTrue(was > 0); full(); keyboard(0); keyboard(300); back(); assertEquals(was, first(), 1f)
    }
    /** The same with the agent out of reach, and one long pull straight to the whole screen: the line that says so keeps its room. */
    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun alsoAtTheVeryStartOutOfReach() {
        open(); type("half typed"); keyboard(0); local.reachable = false; local.dropAllConnections(); h.graph.scope.launch { h.graph.health.refresh(listOf("agent-0")) }
        until { hasTag("reachStrip") }; idle(); repeat(24) { up(420f) }; fun first() = compose.onNodeWithText("How is it?", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        val was = first(); assertTrue(was > 0); compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performTouchInput { down(center); repeat(12) { moveBy(androidx.compose.ui.geometry.Offset(0f, -60f), 16) }; up() }; idle(); assertFalse(hasTag("conversation"))
        back(); assertEquals(was, first(), 1f)
    }

    /** A task whose reply is as long as [n] pieces, and words begun for it. */
    private fun answering(n: IntRange): FakeHermes.Run { open(); val run = ask("go"); type("x"); n.forEach { say(run, it) }; toTheEnd(); return run }
    /** Told to the app, whether it can be seen or not. */
    private fun say(run: FakeHermes.Run, n: Int) { run.delta("\n\n" + para(n)); until { h.graph.runs.trackers.value.any { "w$n.38" in it.state.value.answer } }; idle() }
    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun aReplyThatGrowsUnderItStaysWhereItIsRead() {
        val run = answering(11..14); up(400f); up(300f); val read = lastLine(); val at = bottom(read) - edge()
        full(); say(run, 15); say(run, 16); back(); assertEquals("where it was", at, bottom(read) - edge(), 2f); assertTrue(hasTag("jumpLatest"))
        full(); run.finish(output = (11..16).joinToString("\n\n") { para(it) }); until { h.graph.runs.trackers.value.isEmpty() }; idle(); back(); assertEquals("nor as it ended", at, bottom(read) - edge(), 2f)
    }
    /** For a reader at the end it is followed there too, also one that outgrew the chat meanwhile: nobody saw its start go. */
    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun aReplyThatIsFollowedIsFollowedUnderItToo() {
        val run = answering(11..11); full(); (12..18).forEach { say(run, it) }; back(); assertFalse(hasTag("jumpLatest"))
        fun atEnd(n: Int) { val y = pieces().single { name(it).startsWith("w$n.") }.let { it.positionInRoot.y + it.size.height }; val c = rect("conversation"); assertTrue("w$n ends at $y in $c", y in c.top..c.bottom) }
        atEnd(18); say(run, 19); atEnd(19); assertFalse(hasTag("jumpLatest"))
    }
    /** Nothing of it is read out, and a keyboard's Tab or arrows never go to what can't be seen. */
    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun whatIsUnderItCantBeReached() {
        open("Begins here. " + para(1)); type("half typed")
        fun toRead(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
        assertTrue(toRead("copyAnswer"))
        fun seen() = compose.onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes()
        fun move(d: FocusDirection) { compose.runOnUiThread { focus.moveFocus(d) }; compose.waitForIdle() }
        compose.runOnUiThread { assertTrue(keys.requestInputMode(InputMode.Keyboard)) }; idle() // buttons take the focus only then
        full(); assertFalse(toRead("copyAnswer") || toRead("picker")); assertFalse(has("Begins here."))
        for (d in listOf(FocusDirection.Next, FocusDirection.Previous, FocusDirection.Down, FocusDirection.Up)) repeat(12) { move(d); assertTrue("$d $it: what has the focus can be seen", seen().isNotEmpty()) }
        back(); assertTrue(toRead("copyAnswer")); val all = mutableSetOf<String?>(); repeat(25) { move(FocusDirection.Next); all += seen().map { it.config.getOrNull(SemanticsProperties.TestTag) } }
        assertTrue("and there again after: $all", "copyAnswer" in all)
    }

    // ---- for a screen reader ----

    @Test fun theChatIsReadBeforeTheBox() {
        open(); ask(); type("Also this"); keyboard(200); assertBeside(190)
        fun index(t: String) = generateSequence(nodes(t).single()) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TraversalIndex) } ?: 0f
        assertTrue(index("composer") > index("conversation")); assertTrue("the choices before it too", index("composer") > index("queueWhen")); assertEquals(true, nodes("composerContainer").single().config.getOrNull(SemanticsProperties.IsTraversalGroup))
        for (b in listOf("Stop task", "Voice input", "Send")) assertTrue(b, compose.onAllNodes(hasContentDescription(b)).fetchSemanticsNodes().any { it.boundsInRoot.left >= 844f })
        assertFalse("the list isn't read out", hasTag("listPane"))
    }
}

package app.talaria.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import app.talaria.data.BoardPin
import app.talaria.data.LocalProject
import app.talaria.data.ProjectChat
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 0.0.11: on a tablet what is read outside Chats is as wide as in Chats, in the middle: a project's chat, a job's result, a saved answer. */
@Config(qualifiers = "w1280dp-h800dp-land-night-xhdpi")
class ReadingWidthTest : UiTest() {
    private val nav = Navigator(Screen.List)
    private val long = (1..30).joinToString("\n\n") { n -> "Paragraph $n. " + (1..60).joinToString(" ") { "word$it" } }

    private fun show() {
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { hasTag("newChat") }
    }
    private fun open(screen: Screen) { compose.runOnUiThread { nav.push(screen) }; compose.waitForIdle() }
    /** In dp; the screen has two pixels to one. */
    private fun rect(tag: String): Rect = nodes(hasTestTag(tag)).single().boundsInRoot.let { Rect(it.left / 2, it.top / 2, it.right / 2, it.bottom / 2) }
    private fun paragraph(n: Int): Rect? = nodes(hasText("Paragraph $n. ", substring = true)).firstOrNull { it.boundsInRoot.height > 0 }?.boundsInRoot
        ?.let { Rect(it.left / 2, it.top / 2, it.right / 2, it.bottom / 2) }
    private fun assertAcross(what: String, left: Float, right: Float, r: Rect) { assertEquals("$what: $r", left, r.left, 1f); assertEquals("$what: $r", right, r.right, 1f) }
    /** A finger on the empty left side. */
    private fun dragAtTheSide(up: Boolean) {
        compose.onRoot().performTouchInput { swipe(Offset(80f, if (up) 1200f else 500f), Offset(80f, if (up) 500f else 1200f), durationMillis = 400) }
        idle()
    }

    private fun result(text: String) = with(local) {
        newSession("Nightly report", "run1").also { s ->
            s.source = "cron"; s.addMessage(msg("user", "Sum it up.")); s.addMessage(msg("assistant", text))
            s.lastActive = System.currentTimeMillis() / 1000.0 - 60; s.endedAt = s.lastActive; s.endReason = "cron_complete"
        }
    }

    @Test fun aJobsResultIsReadInTheMiddleAndItsSidesScroll() {
        result(long); h = UiHarness("Local" to local); show(); open(Screen.OtherChats(jobs = true))
        until { hasTag("other-run1") }; compose.onNodeWithTag("other-run1").performClick(); until { hasTag("continueHere") && paragraph(30) != null }; idle()
        assertTrue("its title stays at the left: ${rect("otherTitle")}", rect("otherTitle").left < 80)
        assertAcross("Continue", 276f, 1004f, rect("continueHere")); assertAcross("the row under it", 276f, 1004f, rect("answerActions"))
        assertTrue("${paragraph(30)}", paragraph(30)!!.left >= 275f && paragraph(30)!!.right <= 1005f)
        val before = paragraph(30)!!.top
        dragAtTheSide(up = false); assertTrue("the empty side scrolls", (paragraph(30)?.top ?: 9999f) > before + 50)
    }

    @Test fun soIsASavedAnswer() {
        h = UiHarness("Local" to local); show()
        val pin = BoardPin(board = "Home", sessionId = "s1", turn = "t", text = long, savedAtMs = System.currentTimeMillis() - 60_000)
        val writer = Thread { kotlinx.coroutines.runBlocking { h.graph.pins.save("agent-0", pin) } }.apply { start() }; until { !writer.isAlive }
        open(Screen.Collected(first = SavedTab.Answers).also { it.answer = "agent-0" to pin.id })
        until { hasTag("savedAnswerView") && paragraph(1) != null }; idle()
        assertTrue("its bar stays at the left", nodes(hasText("Saved answer")).first().boundsInRoot.left < 160)
        assertAcross("Use in a chat", 276f, 1004f, rect("savedUse"))
        assertEquals(276f, rect("savedOpenChat").left, 1f); assertEquals(1004f, rect("savedRemove").right, 1f)
        assertTrue("${paragraph(1)}", paragraph(1)!!.left >= 276f && paragraph(1)!!.right <= 1004f)
        val before = paragraph(1)!!.top
        dragAtTheSide(up = true); assertTrue("the empty side scrolls", (paragraph(1)?.top ?: -9999f) < before - 50)
    }

    private fun project() {
        val a = with(local) { newSession("Storage check").also { it.addMessage(msg("user", "Inspect")); it.addMessage(msg("assistant", "The disks are fine.")) } }
        val b = with(cloud) { newSession("Drive quotes").also { it.addMessage(msg("user", "Compare")); it.addMessage(msg("assistant", "The price is 400.")) } }
        h = UiHarness("Local" to local, "Cloud" to cloud)
        h.write { saveProject(LocalProject("p1", "Replace the NAS", listOf(ProjectChat("agent-0", a.id, "Storage check"), ProjectChat("agent-1", b.id, "Drive quotes")))) }
        show(); open(Screen.Project("p1")); until { hasTag("projectHeader") && has("The disks are fine.") }; idle()
    }

    @Test fun aProjectsChatIsAsWideAsInChats() {
        project()
        assertAcross("the chat", 260f, 1020f, rect("conversation")); assertAcross("the box", 260f, 1020f, rect("composerContainer"))
        assertAcross("the tabs keep the width", 12f, 1268f, Rect(rect("projectTab-0").left, 0f, rect("projectTab-1").right, 1f))
        compose.onNodeWithTag("projectTab-1").performClick(); until { has("The price is 400.") }; idle()
        assertAcross("the other one too", 260f, 1020f, rect("conversation"))
        assertTrue("and Back is with it", nodes(androidx.compose.ui.test.hasContentDescription("Back to projects")).single().boundsInRoot.left / 2 in 259f..300f)
    }

    /** A phone on its side that is too narrow for two panes: all of it, as ever. */
    @Test @Config(qualifiers = "w800dp-h390dp-land-night-xhdpi") fun aPhoneOnItsSideIsAsBefore() {
        project(); assertAcross("the chat", 0f, 800f, rect("conversation"))
        compose.runOnUiThread { nav.pop() }; result("All there."); open(Screen.OtherChats(jobs = true))
        until { hasTag("other-run1") }; compose.onNodeWithTag("other-run1").performClick(); until { hasTag("continueHere") }; idle()
        assertAcross("Continue", 16f, 784f, rect("continueHere"))
    }
}

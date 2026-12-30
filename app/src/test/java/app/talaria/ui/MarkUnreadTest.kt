package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Mark as unread" (the list's long press and the chat's menu): the row says Unread. */
class MarkUnreadTest : UiTest() {
    private fun show() { h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { canReach("newChat") } }
    private fun unread() = compose.onAllNodes(hasContentDescription("Unread")).fetchSemanticsNodes().size
    private fun markFromTheChatMenu() {
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Mark as unread") }
        compose.onNodeWithText("Mark as unread").performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun aChatCanBeMarkedUnreadAgain() {
        local.newSession("Disk space on ci-1"); val b = local.newSession("Backup report"); show(); until { has("Backup report") }
        assertEquals(0, unread())
        compose.onNodeWithTag("row-${b.id}").performTouchInput { longClick() }; until { has("Mark as unread") }
        compose.onNodeWithText("Mark as unread").performSemanticsAction(SemanticsActions.OnClick)
        until { unread() == 1 }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { canReach("composer") }
        markFromTheChatMenu()
        until { canReach("newChat") && unread() == 2 }
    }

    /** Marked unread just as a reply finishes: the look that follows it, answering late, doesn't take the mark away. */
    @Test fun aLateLookDoesntUnmarkIt() {
        val s = local.newSession("Disk space on ci-1"); var run: FakeHermes.Run? = null; local.onRunStarted = { run = it }
        show(); until { has("Disk space on ci-1") }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { canReach("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { run != null }
        val looks = { local.requests.count { it.method == "GET" && it.path == "/api/sessions/${s.id}" } }
        val before = looks(); local.sessionDelayMs = 2_000; run!!.finish(output = "All done.")
        until { has("All done.") && looks() > before } // the look after the reply is on its way
        markFromTheChatMenu()
        until { canReach("newChat") && unread() == 1 }
        Thread.sleep(2_500); until { true }
        assertEquals("still unread", 1, unread())
    }
}

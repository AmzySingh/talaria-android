package app.talaria.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runners.MethodSorters

/**
 * One test can't spoil the rest. Compose tells the screen about state changes through one notifier for the whole process,
 * woken by a message on the main thread. Robolectric empties that queue between tests: if the message was in it, the
 * notifier never woke again and every later test ended in AppNotIdleException after 60 s (CI, 2026-11-30). See [TestApp].
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class NotIdleTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private var text by mutableStateOf("before")
    private var other by mutableStateOf("")
    private fun changesArrive() {
        compose.setContent { Text(text) }
        compose.onNodeWithText("before").assertExists()
        text = "after"; compose.waitForIdle()
        compose.onNodeWithText("after").assertExists()
    }

    /** What an earlier test left behind is still changing state while this test ends and the next begins. */
    private fun leak() { changesArrive(); Thread { val end = System.currentTimeMillis() + 120; while (System.currentTimeMillis() < end) { other = "x${System.nanoTime()}"; Thread.yield() } }.start(); Thread.sleep(5) }

    @Test fun a0_itWorks() = changesArrive()
    @Test fun b00_leaks() = leak()
    @Test fun b00_stillWorks() = changesArrive()
    @Test fun b01_leaks() = leak()
    @Test fun b01_stillWorks() = changesArrive()
    @Test fun b02_leaks() = leak()
    @Test fun b02_stillWorks() = changesArrive()
}

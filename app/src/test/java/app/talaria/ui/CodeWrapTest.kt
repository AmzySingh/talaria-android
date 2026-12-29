package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Test

/** Wrapping code: a block can be wrapped, the choice holds while it grows and in the history (1.10.0, #106). */
class CodeWrapTest : UiTest() {
    private fun clip(): String = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Check the disks"): FakeHermes.Run {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }; return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    private val long = "docker run --rm -v /srv/data:/data -e TZ=Europe/London ghcr.io/example/backup:latest --verbose --target /data/archive"

    private fun code(text: String) {
        compose.setContent { CompositionLocalProvider(LocalToaster provides Toaster()) { TalariaTheme { app.talaria.markdown.MarkdownView(text) } } }
        compose.waitForIdle()
    }

    private fun height(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.height

    /** Review: a reply that streams into the block (its text grows) doesn't undo Wrap. */
    @Test fun wrapHoldsWhileTheBlockGrows() {
        var text by mutableStateOf("```sh\n$long\n```")
        compose.setContent { CompositionLocalProvider(LocalToaster provides Toaster()) { TalariaTheme { app.talaria.markdown.MarkdownView(text) } } }
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); compose.waitForIdle()
        assertTrue(hasTag("codeWrapped"))
        text = "```sh\n$long\necho more\n```"; compose.waitForIdle()
        assertTrue("still wrapped", hasTag("codeWrapped"))
    }

    /** Review: plain ASCII is measured on its longest line; a tab or a double-width character isn't one character wide, so then the whole block. */
    @Test fun whatTheWidthIsMeasuredOn() {
        assertEquals("a longer line", app.talaria.markdown.widthSample("short\na longer line\nmid"))
        for (odd in listOf("a longer line\n中文中文中文", "a longer line\n\t\tx", "a longer line\n🙂🙂🙂")) assertEquals(odd, app.talaria.markdown.widthSample(odd))
    }

    /** Review: Wrap set on the finished reply stays on when the turn moves into the history. */
    @Test fun wrapFollowsTheTurnIntoTheHistory() {
        val run = startRun()
        local.messagesDelayMs = 2_000 // the history is slow: Wrap is set on the finished task, before it is the history's
        run.finish(output = "Run this:\n\n```sh\n$long\necho done\n```")
        until { hasTag("wrapCode") }
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); until { hasTag("codeWrapped") }
        assertTrue("still the live turn", h.graph.runs.trackers.value.isNotEmpty())
        local.messagesDelayMs = 0
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue("still wrapped in the history", hasTag("codeWrapped"))
    }

    /** Review: a note that takes another's place is another text: its code starts unwrapped. */
    @Test fun anotherNoteStartsUnwrapped() {
        val run = startRun()
        run.delta("```sh\n$long\n```"); run.toolStart("c1", "terminal", "ls")
        until { hasTag("commentary") && hasTag("wrapCode") }
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); until { hasTag("codeWrapped") }
        run.toolDone("c1", "terminal"); run.delta("```sh\n$long --again\n```"); run.toolStart("c2", "terminal", "pwd")
        until { h.graph.runs.trackers.value.single().state.value.let { it.commentary.contains("--again") && it.answer.isEmpty() } }
        until { has("--again") } // the screen draws it on a later frame
        assertFalse(hasTag("codeWrapped"))
    }

    @Test fun aWideBlockWrapsAndCopyKeepsTheOriginal() {
        code("```sh\n$long\necho done\n```")
        assertTrue(hasTag("wrapCode")); assertFalse(hasTag("codeWrapped"))
        val oneLineEach = height("codeText")
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); compose.waitForIdle()
        assertTrue("wrapped", hasTag("codeWrapped"))
        assertTrue("the long line really is on more lines: ${height("codeWrapped")} > $oneLineEach", height("codeWrapped") > oneLineEach)
        compose.onNodeWithContentDescription("Copy code").performClick(); compose.waitForIdle()
        assertEquals("$long\necho done", clip())
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); compose.waitForIdle(); assertFalse(hasTag("codeWrapped"))
    }

    @Test fun aNarrowBlockHasNoWrap() { code("```\nls -la\n```"); assertFalse(hasTag("wrapCode")) }
}

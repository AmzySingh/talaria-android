@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)
package app.talaria.ui

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** A finished turn on the screen, with steps and a card, isn't composed again at every word of the next reply. */
class FinishedTurnsRestTest : UiTest() {
    private class Seen(val told: (String) -> Unit) : CompositionTracer {
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = told(info)
        override fun traceEventEnd() {}
        override fun isTraceInProgress() = true
    }

    @Test fun whileTheNextReplyComesIn() {
        val s = local.newSession("Web server")
        with(local) {
            s.addMessage(msg("user", "Build it"))
            repeat(5) { s.addMessage(toolCallMsg("s$it", "read_file", "{\"path\": \"/srv/$it/x.kt\"}")); s.addMessage(toolResultMsg("s$it", "read_file", "line $it")) }
            s.addMessage(msg("assistant", "Built.\n\n```talaria-card\nfact: Used | 94%\nbutton: Show me the list\n```"))
        }
        h = UiHarness("Local" to local, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Web server"); idle(); compose.onNodeWithText("Web server").performClick(); waitTag("composer"); idle()
        h.write { updateSettings { it.copy(answerCards = true) } }; until { hasTag("answerCard") }
        compose.onNodeWithTag("composer").performTextInput("Second"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }
        val run = local.latestRun(); run.delta("Go"); waitFor("Go"); idle()
        assertEquals("the finished one is on the screen", 1, nodes(hasTestTag("answerCard")).size)
        val again = mutableListOf<String>()
        Composer.setTracer(Seen { i -> if (listOf("HistoryTurn", "savedParts", "CardView").any { "app.talaria.ui.chat.$it " in i }) again += i })
        try { repeat(10) { run.delta(" w$it"); until { has(" w$it") }; idle(50) } } finally { Composer.setTracer(Seen { }) }
        assertEquals(emptyList<String>(), again)
    }
}

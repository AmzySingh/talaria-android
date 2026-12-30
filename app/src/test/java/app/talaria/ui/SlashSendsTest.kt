package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.api.Skill
import app.talaria.ui.chat.slashItems
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** A skill picked from the slash menu goes as text; a built-in opens what it is for. (What the menu lists and how it behaves: SlashControlsTest, SlashMenuTest.) */
class SlashSendsTest : UiTest() {
    @Test fun noMenuOnceTheNameHasWordsAfterItOrWordsBeforeIt() {
        val skills = listOf(Skill("disk-report", "Disk usage across hosts"), Skill("deploy", "Ship it"))
        assertEquals(emptyList<String>(), slashItems("/disk-report all hosts", skills).map { it.cmd })
        assertEquals(emptyList<String>(), slashItems("hello /x", skills).map { it.cmd })
    }

    @Test fun slashMenuRunsBuiltInsAndInsertsSkills() {
        val s = local.newSession("Ops")
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Ops")
        compose.onNodeWithText("Ops").performClick()
        waitTag("composer")
        compose.onNodeWithTag("composer").performTextInput("/")
        waitFor("disk-report")
        // Once the chat is loaded, what can't work in it leaves the menu, and for 0.8 s after that no tap counts.
        until { ShadowLooper.idleMainLooper(); listOf("/retry", "/stop").all { !hasTag("slash-$it") } }
        compose.mainClock.advanceTimeBy(1000); compose.waitForIdle()
        shot("13-slash-menu")
        compose.onNodeWithTag("slash-/disk-report").performScrollTo().performClick()
        compose.onNodeWithTag("composer").assertTextEquals("/disk-report ")
        compose.onNodeWithTag("composer").performTextInput("for all hosts")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        assertEquals("/disk-report for all hosts", local.runs.values.single().input) // sent as text
        assertEquals(s.id, local.runs.values.single().sessionId)
        local.runs.values.single().finish(output = "ok")
        until { h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithTag("composer").performTextInput("/mod")
        compose.onNodeWithTag("slash-/model").performClick()
        waitFor("Model for this chat")
    }
}

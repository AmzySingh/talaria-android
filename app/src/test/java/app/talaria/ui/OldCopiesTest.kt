package app.talaria.ui

import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** #159: a chat's copy that an older version saved with a picture in it loses it when the updated app starts, without that chat being opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class OldCopiesTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    @Test fun theUpdatedAppCleansThemAtItsStart() {
        val before = UiHarness("Local" to local); until { before.graph.agents.value.isNotEmpty() }
        before.graph.drafts.setText(chatKey("agent-0", "s"), "Not sent yet"); before.graph.drafts.setText(chatKey("agent-0", "t"), "data:image/png;base64,QUJD typed by the owner")
        until { kotlinx.coroutines.runBlocking { before.graph.drafts.flush() } }
        val cache = File(before.folder, "cache"); val done = File(cache, "cleaned")
        until { done.exists() }; done.delete() // as the older version left it
        val old = File(cache, "m_0123").apply { writeText("""{"messages":[{"id":1,"role":"user","content":[{"type":"text","text":"Look"},{"type":"image_url","image_url":{"url":"data:image/png;base64,QUJDREVG"}}]}]}""") }
        val plain = File(cache, "m_4567").apply { writeText("""{"messages":[{"id":1,"role":"user","content":"Hello"}]}""") }
        val asked = local.requests.size
        val now = UiHarness(restartOf = before); until { done.exists() }
        assertTrue(old.readText(), "QUJDREVG" !in old.readText() && "Look" in old.readText())
        assertTrue("a copy without one stays", plain.exists()); assertEquals("nothing is asked of the agent for it", 0, local.requests.drop(asked).count { "/messages" in it.path })
        until { now.graph.drafts[chatKey("agent-0", "s")].text == "Not sent yet" }; assertEquals("data:image/png;base64,QUJD typed by the owner", now.graph.drafts[chatKey("agent-0", "t")].text)
    }
}

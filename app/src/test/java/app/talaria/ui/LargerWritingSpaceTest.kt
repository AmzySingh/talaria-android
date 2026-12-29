package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.talaria.data.Drafts
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LargerWritingSpaceTest : UiTest() {
    /** The larger space is the box itself pulled up (the writing desk): the same draft, which can be sent from there, and is kept when it is closed. */
    @Test fun theLargerSpaceWritesTheSameDraft() {
        h = UiHarness("Homelab" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle()
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle(); assertFalse("short words need none", hasTag("expand")); val k = Drafts.newChat("agent-0"); compose.runOnUiThread { h.graph.drafts.setText(k, "one\ntwo") }; until { hasTag("expand") }
        compose.onNodeWithTag("expand").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("writingDesk") }; idle()
        compose.onNodeWithTag("composer").performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString("one\ntwo\nthree")) }; idle()
        assertEquals("one\ntwo\nthree", h.graph.drafts[k].text); assertTrue("it can send (WRITE-6)", hasTag("send"))
        compose.onNodeWithTag("writingClosed").performSemanticsAction(SemanticsActions.OnClick); until { !hasTag("writingDesk") }; idle()
        assertEquals(0, local.requests.count { it.method == "POST" }); assertEquals("one\ntwo\nthree", h.graph.drafts[k].text)
    }
}

package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import app.talaria.ui.chat.AnswerFooter
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every Copy goes through the one guarded copy: what the clipboard can't take is said, not a crash. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class CopyTest {
    @get:Rule val compose = mainThreadComposeRule()

    private fun copyAnswer(text: String): Pair<Boolean, Toaster> {
        val toaster = Toaster(); var copied = false
        compose.setContent { CompositionLocalProvider(LocalToaster provides toaster) { TalariaTheme { AnswerFooter(text, onCopied = { copied = true }, onEdit = null) } } }
        compose.onNodeWithContentDescription("Copy answer").performClick(); compose.waitForIdle()
        return copied to toaster
    }

    @Test fun aHugeAnswerIsNotCopiedAndSaysSo() {
        val (copied, toaster) = copyAnswer("é".repeat(app.talaria.chat.WholeChat.MAX_BYTES))
        assertFalse(copied)
        assertEquals("This message is too long to copy at once. Nothing was copied.", toaster.notice)
    }

    /** The control: an ordinary answer is copied. */
    @Test fun anOrdinaryAnswerIsCopied() {
        val (copied, toaster) = copyAnswer("Disk is fine.")
        assertTrue(copied); assertEquals(null, toaster.notice)
    }
}

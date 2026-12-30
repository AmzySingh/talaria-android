package app.talaria.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.core.app.ActivityOptionsCompat
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Voice typing: spoken words go in the box and are not sent; no recogniser, or a cancelled one, is said or changes nothing. */
class VoiceTypingTest : UiTest() {
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun box(t: String) = compose.onNodeWithTag("composer").assertTextEquals(t)

    private fun showWithRecogniser(registry: ActivityResultRegistry) {
        h = UiHarness("Local" to local)
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TalariaTheme { TalariaRoot(h.graph) } } }
    }

    @Test fun spokenWordsGoInTheBoxAndAreNotSent() {
        local.newSession("Web server")
        var asked: Intent? = null
        showWithRecogniser(object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked = input as? Intent
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("check the disks", "check the discs")))
            }
        })
        openChat()
        compose.onNodeWithContentDescription("Voice input").performClick()
        waitFor("check the disks")
        box("check the disks")
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, asked!!.action)
        idle(500)
        assertTrue(local.runs.isEmpty())
    }

    @Test fun aPhoneWithoutARecogniserSaysSo() {
        local.newSession("Web server")
        showWithRecogniser(object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { throw ActivityNotFoundException() }
        })
        openChat()
        compose.onNodeWithContentDescription("Voice input").performClick()
        waitFor("No voice typing app.")
    }

    @Test fun cancelledVoiceTypingChangesNothing() {
        local.newSession("Web server")
        showWithRecogniser(object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { dispatchResult(requestCode, Activity.RESULT_CANCELED, null) }
        })
        openChat()
        compose.onNodeWithContentDescription("Voice input").performClick()
        idle(500)
        box("")
    }
}

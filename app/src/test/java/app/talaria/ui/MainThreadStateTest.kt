package app.talaria.ui

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #59, a smoke check: what a screen's models hold changes only on the main thread. (A global write observer sees a state's
 * first write between notifications, so it can miss one: it catches the case that crashed, not every possible one.) A list whose state changes from another thread while it is
 * laid out gives two answers in one pass ("Index 0, size 0").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class MainThreadStateTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    @Test fun theListModelChangesOnlyOnTheMainThread() {
        val main = Thread.currentThread()
        val elsewhere = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val watch = Snapshot.registerGlobalWriteObserver {
            // The screens' own models: what a list is laid out from. (Settings read for display, and the skill list, are
            // collected on the test's dispatcher here; on a phone that is the main thread, and no list's rows hang on them.)
            if (Thread.currentThread() !== main) Thread.currentThread().stackTrace.firstOrNull { f -> f.className.startsWith("app.talaria.ui.list.") }
                ?.let { f -> elsewhere += "${f.className.substringAfterLast('.')}.${f.methodName}:${f.lineNumber}" }
        }
        try {
            val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
            val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
            until { compose.onAllNodes(hasTestTag("row-${s.id}")).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle()
            compose.onAllNodes(hasTestTag("row-${s.id}"))[0].let { it.assertExists(); it.performClickSafe() }
            until { compose.onAllNodes(androidx.compose.ui.test.hasText("Hello")).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() // its history is in
        } finally { watch.dispose() }
        assertEquals("state written off the main thread", emptySet<String>(), elsewhere.toSet())
    }
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performClickSafe() { performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) }
}

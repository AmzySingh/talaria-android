package app.talaria.ui

import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.send
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/** Review P1: a reply's every word reaches its own chat, not the chat list and the app around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class QuietStatesTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val watching = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() { watching.cancel(); local.close() }

    @Test fun streamedWordsDontReachTheList() {
        val h = UiHarness("Local" to local)
        val s = local.newSession("x")
        val quiet = AtomicInteger(); val loud = AtomicInteger()
        watching.launch { h.graph.runs.quietStates.collect { quiet.incrementAndGet() } }
        watching.launch { h.graph.runs.states.collect { loud.incrementAndGet() } }
        lateinit var t: app.talaria.run.RunTracker
        compose.runOnUiThread { t = h.graph.runs.send(h.graph.agents.value.single(), s.id, "go", ModelChoice(null, null, null)) }
        until { local.runs.isNotEmpty() && t.state.value.runId != null }
        val run = local.runs.values.single()
        run.delta("first "); until { t.state.value.answer.isNotEmpty() }; Thread.sleep(300) // working now: the list knows
        val before = h.graph.runs.quietStates.value; val q0 = quiet.get(); val l0 = loud.get()
        repeat(40) { run.delta("word "); Thread.sleep(10) }
        until { t.state.value.answer.length >= 200 }
        Thread.sleep(300)
        assertTrue("the chat itself sees the words (${loud.get() - l0})", loud.get() - l0 >= 10)
        assertEquals("the list's view of the task is the same", before, h.graph.runs.quietStates.value)
        assertTrue("and it wasn't told again and again (${quiet.get() - q0})", quiet.get() - q0 <= 2)
    }
}

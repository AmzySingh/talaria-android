package app.talaria.home

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.talaria.MainActivity
import app.talaria.TalariaApp
import app.talaria.chat.Playbooks
import app.talaria.notify.Notifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** AND-11: opening Talaria from the recent-apps list replays the intent it was last started with. A notice tapped hours ago isn't tapped again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TalariaApp::class)
class RecentAppsIntentTest {
    private val app get() = ApplicationProvider.getApplicationContext<TalariaApp>()
    private fun intent() = Intent(app, MainActivity::class.java)
    private val chat get() = intent().putExtra(Notifier.EXTRA_AGENT, "a").putExtra(Notifier.EXTRA_SESSION, "s")
    private val tasks get() = intent().setAction(Notifier.ACTION_TASKS).putExtra(Notifier.EXTRA_TASKS, true)
    private val playbook get() = intent().setAction(Playbooks.ACTION).putExtra(Playbooks.EXTRA, "p1")
    private val newChat get() = intent().setAction(Shortcuts.ACTION_NEW_CHAT).putExtra(Shortcuts.EXTRA_WITH, "a1")
    private fun open(i: Intent) { Robolectric.buildActivity(MainActivity::class.java, i).create() }
    private fun replay(i: Intent) = open(i.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))

    /** None of them is taken again when Talaria is opened from the list of recent apps (also the Capture tile's, which is only its own tap). */
    @Test fun replayedFromTheRecentAppsListNoneOfThemOpensAgain() {
        replay(chat); assertNull(app.graph.openRequest.value)
        replay(tasks); assertNull(app.graph.tasksRequest.value)
        replay(playbook); assertNull(app.graph.playbookRequest.value)
        replay(newChat); assertNull(app.graph.newChatRequest.value)
        replay(CaptureTile.intent(app)); assertNull(app.graph.captureRequest.value)
    }

    /** 1.11.1 (#118): the Capture tile's tap asks for Collected, and only that. */
    @Test fun theCaptureTilesTapAsksForCollected() {
        open(CaptureTile.intent(app))
        assertNotNull(app.graph.captureRequest.value)
        assertNull("not taken for a notice's tasks sheet", app.graph.tasksRequest.value)
        assertNull(app.graph.shared.value)
    }

    /** OUT-4: the widget. What is tapped after it wins over one still waiting (for the unlock). */
    @Test fun theWidget() {
        val widget = HomeSurfaces.openIntent(app, announces = true)
        open(widget); assertEquals(true, app.graph.homeRequest.value?.announced); assertNull("not the sheet whatever there is", app.graph.tasksRequest.value)
        open(HomeSurfaces.openIntent(app, announces = false)); assertEquals(false, app.graph.homeRequest.value?.announced)
        open(chat); assertNull(app.graph.homeRequest.value); replay(widget); assertNull(app.graph.homeRequest.value)
    }

    @Test fun tappedTheyAllOpen() {
        open(chat); assertEquals("s", app.graph.openRequest.value?.sessionId)
        open(tasks); assertNotNull(app.graph.tasksRequest.value)
        open(playbook); assertEquals("p1", app.graph.playbookRequest.value)
        open(newChat); assertEquals("a1", app.graph.newChatRequest.value?.agentId)
    }
}

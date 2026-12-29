package app.talaria.notify

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import app.talaria.TalariaApp
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunTracker
import app.talaria.run.Timing
import app.talaria.ui.UiHarness
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * What the tests of the notices share: a fake agent ([home]), the app over it ([h]), waiting for the main thread, and reading what is
 * up. [away] puts the app away from the screen, its service running and its notices wired as [app.talaria.AppGraph] does when it watches
 * the process; a tap on a notice's button then goes to the real receiver. A class with a harness of its own sets [h] itself.
 */
abstract class NoticeTest {
    private val homeFake = lazy { FakeHermes() }
    protected val home by homeFake
    protected lateinit var h: UiHarness
    protected open val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50), backgroundGiveUpMs = 700, compressRetryMs = emptyList())
    @After fun tearDown() { Notifier.private = false; UiHarness.closeAll(); if (homeFake.isInitialized()) home.close() }

    protected fun until(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("not in time: $what; shown: ${runCatching { active().map { listOf(it.tag, it.notification.title(), it.notification.text()) } }.getOrNull()}")
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10)
        }
    }
    protected fun until(ms: Long = 10_000, cond: () -> Boolean) = until("", ms, cond)
    protected fun settle(ms: Long = 500) { app.talaria.ui.Quiet.pass(ms) }

    /** [first]: at once as the app starts, before it has read anything back. [open]: it comes up on the screen. [service]: it follows its tasks. */
    protected fun away(prefs: NotifyPrefs = NotifyPrefs(), restartOf: UiHarness? = null, open: Boolean = false, service: Boolean = true, wrap: (androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) -> androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> = { it }, first: () -> Unit = {}) {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<TalariaApp>()
        val own = System.currentTimeMillis() + 10_000 // the app's own start: its lock setting is read, once
        while (Notifier.private && System.currentTimeMillis() < own) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
        h = UiHarness("Homelab" to home, restartOf = restartOf, timing = timing, inFront = false, wrap = wrap)
        val g = h.graph
        TalariaApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(app, g); first()
        until("the agents") { g.agents.value.isNotEmpty() }
        if (prefs != NotifyPrefs()) { h.write { updateNotifyPrefs { prefs } }; until("the switches") { g.notifyPrefs.value == prefs } }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        g.foreground.value = open; g.keepAlive.value = service
        val states = g.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }
        val settled = g.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        g.runs.onSettled = { settled.invoke(g, it) }
        h.scope.launch { g.runs.states.collect { states.invoke(g, it) } }
        h.scope.launch { g.foreground.collect { states.invoke(g, g.runs.states.value) } }
        ShadowLooper.idleMainLooper()
    }
    /** Android closed the app, its notices stay up; it is started again, still away from the screen. */
    protected fun killedAndBack(open: Boolean = false, service: Boolean = true, first: () -> Unit = {}) { h.graph.runs.trackers.value.forEach { it.cancel() }; h.graph.runScope.cancel(); h.scope.cancel(); away(restartOf = h, open = open, service = service, first = first) }

    /** A task on [on]'s agent number [agent], followed by the app. */
    protected fun running(ask: String = "check disks", sid: String = home.newSession("Disks").id, on: FakeHermes = home, agent: Int = 0): Pair<RunTracker, FakeHermes.Run> {
        val before = on.runs.size
        val t = h.graph.runs.prepare(h.graph.agents.value[agent], sid, ask, ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
        until("the task runs") { on.runs.size > before && t.state.value.runId != null }
        return t to on.latestRun()
    }

    protected fun nm(): NotificationManager = h.context.getSystemService(NotificationManager::class.java)
    protected fun guard() = Shadows.shadowOf(h.context.getSystemService(KeyguardManager::class.java))
    protected fun active() = nm().activeNotifications.filter { it.id != Notifier.ONGOING_ID }
    protected fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    protected fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    /** Without sound, buzz or pop-up, whatever its channel says. */
    protected fun Notification.quiet() = group == "silent" && groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY
    protected fun titles() = active().map { it.notification.title() }
    protected fun texts() = active().map { it.notification.text() }
    protected fun titled(part: String): Notification = active().single { part in it.notification.title() }.notification
    protected fun only(): Notification = active().single().notification
    protected fun working(): Notification = Notifier.ongoing(h.context, h.graph.working())

    private fun intentOf(n: Notification, label: String): Intent = Shadows.shadowOf(n.actions.single { it.title.toString() == label }.actionIntent).savedIntent
    /** Stop, as it stands on the working notice of [t]'s chat now. */
    protected fun stopButton(): Intent { until("Stop is offered") { h.graph.working().stop != null }; return intentOf(working(), "Stop") }
    protected fun tapStop(i: Intent = stopButton()) = StopReceiver().onReceive(h.context, i)
    protected fun denyButton(n: Notification): Intent = intentOf(n, "Deny")
    protected fun tapDeny(i: Intent) = DenyReceiver().onReceive(h.context, i)
}

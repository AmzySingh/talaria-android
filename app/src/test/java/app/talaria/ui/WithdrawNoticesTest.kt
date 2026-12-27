package app.talaria.ui

import android.app.Notification
import android.app.NotificationManager
import app.talaria.api.SessionDto
import app.talaria.fake.FakeHermes
import app.talaria.notify.Notifier
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

private typealias Prefs = androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
/** Storage whose writes wait, not yet done, until [gate] opens. */
private class SlowStore(private val inner: Prefs) : Prefs by inner {
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    @Volatile var waiting = 0
    override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences): androidx.datastore.preferences.core.Preferences {
        gate?.let { waiting++; it.await() }; return inner.updateData(transform)
    }
}

/** SEC-4: a deleted chat or a removed agent takes back what its notices show (reply previews, commands, titles). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class WithdrawNoticesTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    @After fun tearDown() { local.close(); other.close() }

    private fun until(cond: () -> Boolean) = compose.waitUntil(10_000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun shown(h: UiHarness): Set<String> = Shadows.shadowOf(h.context.getSystemService(NotificationManager::class.java)).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }.toSet()
    private fun post(h: UiHarness, title: String, agent: String, session: String, tag: String? = null) = Notifier.notice(h.context, Notifier.CH_DONE, title, "the reply starts here", agent, session, tag = tag)
    private fun harness(wrap: (Prefs) -> Prefs = { it }): UiHarness {
        val h = UiHarness("Local" to local, "Cloud" to other, wrap = wrap); until { h.graph.agents.value.size == 2 }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        return h
    }

    @Test fun deletingAChatTakesBackItsNotices() {
        val h = harness(); val gone = local.newSession("gone"); val stays = local.newSession("stays")
        post(h, "gone: done", "agent-0", gone.id); post(h, "gone: stopped", "agent-0", gone.id, Notifier.STOPPED); post(h, "stays: done", "agent-0", stays.id)
        assertEquals(3, shown(h).size)
        var deleted: Boolean? = null
        compose.runOnUiThread { h.scope.launch { deleted = ChatActions(h.graph, Toaster()).delete(h.graph.agents.value[0], SessionDto(gone.id)) } }
        until { deleted != null }
        assertEquals(true, deleted)
        assertEquals(setOf("stays: done"), shown(h))
    }

    /** Deleted just after its task ended, while the phone still reads the last of its history: that end doesn't mark it unread again. */
    @Test fun aChatDeletedAsItsTaskEndsStaysGone() {
        val h = harness(); val gone = local.newSession("gone"); val stays = local.newSession("stays"); val agent = h.graph.agents.value[0]
        var unread = emptySet<String>(); h.scope.launch { h.graph.store.unread.collect { unread = it } }
        fun ends(id: String): java.util.concurrent.CountDownLatch {
            val t = h.graph.runs.prepare(agent, id, "check disks", app.talaria.run.ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
            until { t.state.value.runId != null }
            val held = java.util.concurrent.CountDownLatch(1); local.messagesHeld.set(held); local.latestRun().finish()
            until { t.state.value.outcome != null && local.messagesHeld.get() == null }
            return held
        }
        val held = ends(gone.id); var deleted: Boolean? = null
        compose.runOnUiThread { h.scope.launch { deleted = ChatActions(h.graph, Toaster()).delete(agent, SessionDto(gone.id)) } }
        until { deleted != null }; assertEquals(true, deleted)
        held.countDown(); compose.quiet(3_000)
        assertEquals(emptySet<String>(), unread); assertEquals(0, h.graph.runs.trackers.value.size)
        // Another chat's end is said as ever.
        ends(stays.id).countDown(); until { unread == setOf(app.talaria.data.chatKey("agent-0", stays.id)) }
    }

    /** Deleted while its ended task is being taken out of storage: it is out all the same, or the next start would follow it again. */
    @Test fun aChatDeletedAsItsTaskIsForgottenLeavesNothingSaved() {
        lateinit var slow: SlowStore; val h = harness { SlowStore(it).also { s -> slow = s } }; val gone = local.newSession("gone"); val agent = h.graph.agents.value[0]
        var unread = emptySet<String>(); h.scope.launch { h.graph.store.unread.collect { unread = it } }
        var saved = emptyList<String>(); fun look() { h.scope.launch { saved = h.rawStore.activeRuns().map { it.sessionId } } }
        val t = h.graph.runs.prepare(agent, gone.id, "check disks", app.talaria.run.ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
        until { look(); t.state.value.runId != null && saved == listOf(gone.id) }
        val held = java.util.concurrent.CountDownLatch(1); local.messagesHeld.set(held); local.latestRun().finish()
        until { t.state.value.outcome != null && local.messagesHeld.get() == null }; compose.quiet(500)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); slow.gate = gate; held.countDown(); until { slow.waiting > 0 }
        assertEquals("its end isn't through yet", null, t.state.value.transcript)
        var deleted: Boolean? = null
        compose.runOnUiThread { h.scope.launch { deleted = ChatActions(h.graph, Toaster()).delete(agent, SessionDto(gone.id)) } }
        until { deleted != null }; assertEquals(true, deleted)
        slow.gate = null; gate.complete(Unit); compose.quiet(3_000); look(); compose.quiet(500)
        assertEquals(emptyList<String>(), saved); assertEquals(emptySet<String>(), unread)
    }

    /** Also what was posted before the app was last started: nothing in memory knows of those. */
    @Test fun removingAnAgentTakesBackAllOfItsNotices() {
        val first = harness()
        post(first, "a: done", "agent-0", "s1"); post(first, "a: stopped", "agent-0", "s1", Notifier.STOPPED); post(first, "b needs your approval", "agent-0", "s2"); post(first, "other agent: done", "agent-1", "s3")
        val h = UiHarness("Local" to local, "Cloud" to other, restartOf = first); until { h.graph.agents.value.size == 2 }
        var removed: Boolean? = null
        compose.runOnUiThread { h.scope.launch { removed = h.graph.removeAgent("agent-0") } }
        until { removed != null }
        assertEquals(true, removed)
        assertEquals(setOf("other agent: done"), shown(h))
    }

    /** Notices posted by 1.9.2 don't say whose they are: those of the chats the phone knows of go too. */
    @Test fun removingAnAgentTakesBackOlderNoticesOfItsKnownChats() {
        val h = harness()
        val old = androidx.core.app.NotificationCompat.Builder(h.context, Notifier.CH_DONE).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("from 1.9.2").build()
        val id = "agent-0/s9".hashCode() and 0x7fffffff
        androidx.core.app.NotificationManagerCompat.from(h.context).run { notify(id, old); notify(Notifier.STOPPED, id, old) }
        h.graph.cache.putSessions("agent-0", listOf(SessionDto("s9")))
        var removed: Boolean? = null
        compose.runOnUiThread { h.scope.launch { removed = h.graph.removeAgent("agent-0") } }
        until { removed != null }
        assertEquals(emptySet<String>(), shown(h))
    }

    /** What was typed over a project (it can quote the chat) goes with the project, also when that goes because of its chat or agent. */
    @Test fun whatWasTypedOverAProjectGoesWithItsChatOrAgent() {
        val h = harness(); val gone = local.newSession("gone")
        fun project(id: String, first: String, second: String) = app.talaria.data.LocalProject(id, id, listOf(app.talaria.data.ProjectChat("agent-0", first, "a"), app.talaria.data.ProjectChat("agent-1", second, "b")))
        h.write { saveProject(project("p1", gone.id, "s1")); saveProject(project("p2", "s2", "s3")) }
        for (id in listOf("p1", "p2")) h.graph.projectBoxes[id] = app.talaria.ui.project.ProjectBox()
        compose.runOnUiThread { h.scope.launch { ChatActions(h.graph, Toaster()).delete(h.graph.agents.value[0], SessionDto(gone.id)) } }
        until { h.graph.projectBoxes.keys.toSet() == setOf("p2") }
        var removed: Boolean? = null
        compose.runOnUiThread { h.scope.launch { removed = h.graph.removeAgent("agent-1") } }; until { removed != null }
        assertEquals(emptySet<String>(), h.graph.projectBoxes.keys.toSet())
    }

    /** Stop or Deny tapped on a notice of an agent or chat that has gone meanwhile: no notice about it comes back. */
    @Test fun noResultNoticeForWhatIsGone() {
        val h = harness(); val chat = local.newSession("x")
        var deleted: Boolean? = null
        compose.runOnUiThread { h.scope.launch { deleted = ChatActions(h.graph, Toaster()).delete(h.graph.agents.value[0], SessionDto(chat.id)) } }
        until { deleted != null }
        var removed: Boolean? = null
        compose.runOnUiThread { h.scope.launch { removed = h.graph.removeAgent("agent-1") } }
        until { removed != null }
        var done = 0
        compose.runOnUiThread { h.scope.launch {
            app.talaria.notify.stopAndSay(h.context, h.graph, "agent-0", chat.id, Notifier.Stop(local.baseUrl, "r1", "x")); done++
            app.talaria.notify.stopAndSay(h.context, h.graph, "agent-1", "s1", Notifier.Stop(other.baseUrl, "r1", "y")); done++
            app.talaria.notify.denyAndSay(h.context, h.graph, "agent-1", "s1", Notifier.Deny(other.baseUrl, "r1", "p1", 1, "y")); done++
            app.talaria.notify.stopAndSay(h.context, h.graph, "agent-0", "s2", Notifier.Stop(local.baseUrl, "r1", "still here")); done++
        } }
        until { done == 4 }
        assertEquals(setOf("still here"), shown(h))
    }
}

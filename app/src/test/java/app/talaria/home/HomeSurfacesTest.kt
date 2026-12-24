package app.talaria.home

import app.talaria.data.AgentConfig
import app.talaria.data.AppSettings
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** 1.11.1 (#118): the widget and the tile follow what the app already does, and the app lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class HomeSurfacesTest {
    private val local = FakeHermes()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun tearDown() { local.close(); scope.cancel(); HomeSurfaces.live = null }

    private fun until(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("not in time: $what"); ShadowLooper.idleMainLooper(); Thread.sleep(10) }
    }
    /** A store write from another thread: one waited for on the main thread can hang the test. */
    private fun write(h: UiHarness, change: (AppSettings) -> AppSettings) {
        val t = Thread { runBlocking { h.graph.store.updateSettings(change) } }.apply { start() }
        while (t.isAlive) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
    }
    private fun start(h: UiHarness, s: FakeHermes.Session, text: String): FakeHermes.Run {
        val before = local.runs.size
        h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, text, ModelChoice(null, null, null)))
        until("the task started") { local.runs.size > before && h.graph.runs.states.value.count { it.runId != null } > before }
        return local.latestRun()
    }

    @Test fun itFollowsTheTasksAndTheChatsTheyLeaveUnread() {
        val web = local.newSession("Web server"); val disks = local.newSession("Disk space")
        val h = UiHarness("Local" to local)
        val face = h.graph.home.face
        until("the lock is known off") { !face.value.private }
        assertEquals("Nothing new", face.value.headline)
        val asking = start(h, web, "restart nginx"); asking.approval("a1", "sudo systemctl restart nginx", "Restart it.")
        until("it needs you") { face.value.needYou == 1 }
        assertEquals("1 needs you", face.value.headline)
        val working = start(h, disks, "check the disks"); working.toolStart("c1", "terminal", "df -h")
        until("one works") { face.value.working == 1 }
        assertEquals("1 working", face.value.detail)
        working.finish(output = "Plenty of space.")
        until("its chat is unread") { face.value.working == 0 && face.value.toRead == 1 }
        assertEquals("1 to read", face.value.detail)
        for (w in listOf(face.value.headline, face.value.detail)) assertFalse(w, "nginx" in w || "Disk" in w || "Web" in w || "space" in w)
    }

    @Test fun turningTheLockOnMakesItGenericAtOnceAndOffShowsItAgain() {
        val web = local.newSession("Web server")
        val h = UiHarness("Local" to local)
        val face = h.graph.home.face
        start(h, web, "restart nginx").approval("a1", "sudo systemctl restart nginx", "Restart it.")
        until("it needs you") { face.value.needYou == 1 }
        write(h) { it.copy(appLock = true) }
        until("generic") { face.value == HomeFace.GENERIC }
        write(h) { it.copy(appLock = false) }
        until("shown again") { face.value.needYou == 1 }
    }

    private val oneAsking = listOf(RunUi("q", "a", "s1", runId = "r", userText = "x", phase = RunPhase.WaitingApproval, startedAtMs = 1,
        prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p", 1, receivedAtMs = 2))))
    private val agents = MutableStateFlow(listOf(AgentConfig("a", "Local", "http://x", 0L)))

    @Test fun untilTheLockSettingIsReadItIsGenericAndUnreadableCountsAsOn() {
        val settings = MutableSharedFlow<AppSettings>(replay = 1)
        val s = HomeSurfaces(h(), scope, MutableStateFlow(oneAsking), MutableStateFlow(emptySet()), agents, settings, draw = false)
        ShadowLooper.idleMainLooper()
        assertEquals("not read yet", HomeFace.GENERIC, s.face.value)
        settings.tryEmit(AppSettings(appLock = false)); ShadowLooper.idleMainLooper()
        assertEquals(1, s.face.value.needYou)
        val broken = HomeSurfaces(h(), scope, MutableStateFlow(oneAsking), MutableStateFlow(emptySet()), agents, flow { throw java.io.IOException("full") }, draw = false)
        ShadowLooper.idleMainLooper()
        assertEquals("can't be read", HomeFace.GENERIC, broken.face.value)
        val noUnread = HomeSurfaces(h(), scope, MutableStateFlow(oneAsking), flow { throw java.io.IOException("full") }, agents, MutableStateFlow(AppSettings()), draw = false)
        ShadowLooper.idleMainLooper()
        assertEquals("unread marks that can't be read only count as none", HomeFace(false, needYou = 1), noUnread.face.value)
    }

    @Test fun onlyTheAppsOwnGraphDrawsAndIsAskedLater() {
        assertNull(HomeSurfaces.live)
        HomeSurfaces(h(), scope, MutableStateFlow(oneAsking), MutableStateFlow(emptySet()), agents, MutableStateFlow(AppSettings()), draw = false)
        assertEquals("a test's graph draws nothing", HomeFace.GENERIC, HomeSurfaces.current())
        val app = HomeSurfaces(h(), scope, MutableStateFlow(oneAsking), MutableStateFlow(emptySet()), agents, MutableStateFlow(AppSettings()), draw = true)
        ShadowLooper.idleMainLooper()
        assertEquals(app.face.value, HomeSurfaces.current()); assertEquals(1, HomeSurfaces.current().needYou)
    }

    private fun h() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
}

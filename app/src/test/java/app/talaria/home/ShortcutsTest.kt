package app.talaria.home

import android.content.Intent
import android.content.pm.ShortcutManager
import app.talaria.MainActivity
import app.talaria.chat.Playbook
import app.talaria.chat.Playbooks
import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** 1.12.0 (#159): "New chat with {agent}" when the app's icon is held, beside the playbooks the owner put on the home screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class ShortcutsTest {
    private val ctx = org.robolectric.RuntimeEnvironment.getApplication()
    private val sm = ctx.getSystemService(ShortcutManager::class.java)
    private val local = FakeHermes(); private val cloud = FakeHermes()
    @Before fun setUp() { Shadows.shadowOf(sm).setIsRequestPinShortcutSupported(true) }
    @After fun tearDown() { UiHarness.closeAll(); local.close(); cloud.close() }

    private val three = listOf("a" to "Homelab", "b" to "Cloud", "c" to "Work")
    private fun offered() = sm.dynamicShortcuts.sortedBy { it.rank }
    private fun names() = offered().map { it.longLabel.toString() }
    private fun until(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("not in time: ${names()} ${sm.pinnedShortcuts.map { it.shortLabel }}"); ShadowLooper.idleMainLooper(); Thread.sleep(10) }
    }
    private fun inThread(work: suspend () -> Unit) { val w = Thread { runBlocking { work() } }.apply { start() }; until { !w.isAlive } }

    @Test fun oneForEachAgentWithOnlyItsIdInIt() {
        assertTrue(Shortcuts.publish(ctx, three, lockOn = false))
        assertEquals(listOf("New chat with Homelab", "New chat with Cloud", "New chat with Work"), names())
        assertEquals("Homelab", offered()[0].shortLabel)
        val i = offered()[1].intent!!
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertEquals(setOf(Shortcuts.EXTRA_WITH), i.extras!!.keySet())
        assertEquals("b", Shortcuts.requested(i)?.agentId)
        assertNull("any other start isn't one", Shortcuts.requested(Intent(Intent.ACTION_MAIN).putExtra(Shortcuts.EXTRA_WITH, "b")))
    }

    @Test fun theMostUsedComeFirst() {
        val agents = three.map { (id, name) -> AgentConfig(id, name, "http://$id", 0) }
        assertEquals(listOf("a", "b", "c"), Shortcuts.mostUsed(agents, emptyMap()).map { it.first })
        assertEquals(listOf("c", "a", "b"), Shortcuts.mostUsed(agents, mapOf("c" to 4, "a" to 1, "b" to 1)).map { it.first })
    }

    @Test fun noMoreThanAndroidTakesAndTheOwnersPlaybooksStay() {
        assertTrue(Playbooks.pin(ctx, Playbook("pb1", "a", "Slow service", listOf(Playbook.Part("Why?")))))
        Shadows.shadowOf(sm).setMaxShortcutCountPerActivity(2)
        assertTrue(Shortcuts.publish(ctx, three, lockOn = false))
        assertEquals(listOf("New chat with Homelab", "New chat with Cloud"), names())
        val pinned = sm.pinnedShortcuts.single()
        assertEquals("playbook-pb1", pinned.id); assertTrue(pinned.isEnabled); assertEquals("pb1", Playbooks.requested(pinned.intent))
    }

    @Test fun withTheAppLockOnNoAgentIsNamed() {
        Shortcuts.publish(ctx, three, lockOn = false)
        assertTrue(Shortcuts.publish(ctx, three, lockOn = true))
        assertEquals(listOf("New chat"), names())
        assertNull(Shortcuts.requested(offered().single().intent)!!.agentId)
        assertTrue(Shortcuts.publish(ctx, emptyList(), lockOn = true)); assertEquals("no agent yet", emptyList<String>(), names())
    }

    @Test fun oneOnTheHomeScreenFollowsANewName() {
        val i = Intent(ctx, MainActivity::class.java).setAction(Shortcuts.ACTION_NEW_CHAT).putExtra(Shortcuts.EXTRA_WITH, "a")
        assertTrue(Shortcuts.pin(ctx, Shortcuts.info(ctx, Shortcuts.idFor("a"), "Homelab", "New chat with Homelab", i)))
        assertTrue(Shortcuts.publish(ctx, listOf("a" to "Attic"), lockOn = false))
        assertEquals(listOf("Attic"), sm.pinnedShortcuts.map { it.shortLabel.toString() })
        // Also when it isn't among those offered: others are used more, or the app lock is on.
        Shadows.shadowOf(sm).setMaxShortcutCountPerActivity(1)
        assertTrue(Shortcuts.publish(ctx, listOf("b" to "Cloud", "a" to "Cellar"), lockOn = false))
        assertEquals(listOf("New chat with Cloud"), names()); assertEquals(listOf("Cellar"), sm.pinnedShortcuts.map { it.shortLabel.toString() })
    }

    private fun greyed(): Set<String> {
        val shadow = Shadows.shadowOf(sm)
        val kept = generateSequence<Class<*>>(shadow.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }.first { it.name == "disabledPinnedShortcuts" }.also { it.isAccessible = true }.get(shadow)
        return if (kept is Map<*, *>) kept.keys.map { it.toString() }.toSet() else (kept as Collection<*>).map { (it as? android.content.pm.ShortcutInfo)?.id ?: it.toString() }.toSet()
    }

    /** Put up from a list from before the removal: the removed agent isn't among them, which on a phone would also un-grey the one on the home screen (Robolectric doesn't). */
    @Test fun aListFromBeforeARemovalDoesntBringItBack() {
        val h = UiHarness("Local" to local, "Cloud" to cloud); val before = Shortcuts.mostUsed(h.graph.agents.value, emptyMap())
        assertTrue(Shortcuts.publishNow(ctx, before, lockOn = false, h.graph.agents)); assertEquals(2, names().size)
        inThread { h.graph.removeAgent("agent-1") }
        assertTrue(Shortcuts.publishNow(ctx, before, lockOn = false, h.graph.agents))
        assertEquals(listOf("New chat with Local"), names())
    }

    @Test fun aSettingThatCannotBeReadNamesNoAgent() {
        val h = UiHarness("Local" to local); val g = h.graph; val broken = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = h.scope.launch { Shortcuts.follow(h.context, g.agents, g.store.agentUses, kotlinx.coroutines.flow.flow { emit(false); broken.await(); throw java.io.IOException("storage") }, g.foreground) }
        until { names() == listOf("New chat with Local") }
        broken.complete(Unit); until { names() == listOf("New chat") }
        job.cancel()
    }

    @Test fun pickedForNextTimeIsNotUsed() {
        val h = UiHarness("Local" to local, "Cloud" to cloud); val s = h.graph.store
        inThread { s.setLastAgent("agent-1", used = false) }
        assertEquals("agent-1", runBlocking { s.lastAgentId.first() }); assertFalse("agent-1" in runBlocking { s.agentUses.first() })
        inThread { s.setLastAgent("agent-1") }; assertEquals(1, runBlocking { s.agentUses.first() }["agent-1"])
    }

    /** Only the launcher can take one off the home screen: a removed agent's is greyed there. Robolectric keeps those in a list of its own. */
    @Test fun aRemovedAgentsOnTheHomeScreenIsGreyed() {
        val h = UiHarness("Local" to local, "Cloud" to cloud)
        for (id in listOf("agent-0", "agent-1")) assertTrue(Shortcuts.pin(ctx, Shortcuts.info(ctx, Shortcuts.idFor(id), id, id, Intent(ctx, MainActivity::class.java).setAction(Shortcuts.ACTION_NEW_CHAT))))
        inThread { h.graph.removeAgent("agent-1") }
        assertEquals(setOf("agent-agent-1"), greyed())
    }

    /** Use, a new name, the app lock and a removal, as the app follows them. */
    @Test fun theyFollowWhatTheOwnerDoes() {
        val h = UiHarness("Local" to local, "Cloud" to cloud); val g = h.graph
        val job: Job = h.scope.launch { Shortcuts.follow(h.context, g.agents, g.store.agentUses, g.store.settings.map { it.appLock }, g.foreground) }
        until { names() == listOf("New chat with Local", "New chat with Cloud") }
        inThread { repeat(3) { g.store.setLastAgent("agent-1") } }
        until { names() == listOf("New chat with Cloud", "New chat with Local") }
        inThread { g.store.updateAgent("agent-1") { it.copy(name = "Attic", baseUrl = local.baseUrl) } }
        until { names() == listOf("New chat with Attic", "New chat with Local") }
        assertEquals("agent-1", Shortcuts.requested(offered()[0].intent)?.agentId)
        inThread { g.store.updateSettings { it.copy(appLock = true) } }
        until { names() == listOf("New chat") }
        inThread { g.store.updateSettings { it.copy(appLock = false) } }
        until { names().size == 2 }
        inThread { g.removeAgent("agent-1") }
        until { names() == listOf("New chat with Local") }
        assertFalse("agent-1" in runBlocking { g.store.agentUses.first() })
        job.cancel()
    }
}

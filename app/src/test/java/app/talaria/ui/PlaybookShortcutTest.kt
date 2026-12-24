package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import app.talaria.chat.Playbook
import app.talaria.chat.Playbooks
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** #118: a playbook pinned to the launcher opens its form on a new chat, only once the app is unlocked. It asks for no permission. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class PlaybookShortcutTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private val pb = Playbook("pb1", "agent-0", "Slow service", listOf(Playbook.Part("Why is "), Playbook.Part("Plex", "Service", listOf("Plex", "Immich")), Playbook.Part(" slow?")))

    private fun start() {
        h = UiHarness("Local" to local)
        h.write { savePlaybook(pb) }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
    }

    @Test fun itsFormOpensOnlyOnceUnlocked() {
        start()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle(300)
        compose.runOnUiThread { h.graph.playbookRequest.value = "pb1" }; settle(1000)
        assertFalse("nothing opened behind the lock", hasTag("playbook") || hasTag("composer"))
        assertEquals("pb1", h.graph.playbookRequest.value)
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { hasTag("playbook") }
        assertTrue(has("Slow service") && has("For Local"))
        assertNull(h.graph.playbookRequest.value)
        assertTrue(local.runs.isEmpty())
    }

    @Test fun oneThatIsGoneSaysSo() {
        start()
        compose.runOnUiThread { h.graph.playbookRequest.value = "deleted" }
        until { has("That saved question isn't on this phone any more.") }
        assertFalse(hasTag("playbook"))
    }

    @Test fun theShortcutCarriesOnlyItsIdToTheApp() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val sm = ctx.getSystemService(android.content.pm.ShortcutManager::class.java)
        org.robolectric.Shadows.shadowOf(sm).setIsRequestPinShortcutSupported(true)
        assertTrue(Playbooks.pin(ctx, pb))
        val s = sm.pinnedShortcuts.single()
        assertEquals("playbook-pb1", s.id); assertEquals("Slow service", s.shortLabel)
        val i = s.intent!!
        assertEquals(Playbooks.ACTION, i.action); assertEquals(app.talaria.MainActivity::class.java.name, i.component?.className)
        assertEquals(setOf(Playbooks.EXTRA), i.extras!!.keySet())
        assertEquals("pb1", Playbooks.requested(i))
        assertNull("any other start isn't one", Playbooks.requested(android.content.Intent(android.content.Intent.ACTION_MAIN).putExtra(Playbooks.EXTRA, "pb1")))
    }

    /**
     * Review r1: removing an agent greys its playbooks' home-screen shortcuts (only its). Robolectric's stand-in launcher keeps a
     * greyed shortcut in a list of its own, read here.
     */
    @Test fun removingAnAgentGreysItsShortcutsOnly() {
        val cloud = FakeHermes()
        try {
            h = UiHarness("Local" to local, "Cloud" to cloud)
            val other = pb.copy(id = "pb2", agentId = "agent-1", name = "Cloud check")
            h.write { savePlaybook(pb); savePlaybook(other) }
            val sm = h.context.getSystemService(android.content.pm.ShortcutManager::class.java)
            org.robolectric.Shadows.shadowOf(sm).setIsRequestPinShortcutSupported(true)
            assertTrue(Playbooks.pin(h.context, pb) && Playbooks.pin(h.context, other))
            assertEquals(emptySet<String>(), greyed(sm))
            var done = false
            Thread { runBlocking { h.graph.removeAgent("agent-0") }; done = true }.start()
            val end = System.currentTimeMillis() + 20_000
            while (!done && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
            assertTrue(done)
            assertEquals(setOf("playbook-pb1"), greyed(sm))
            assertEquals(listOf("pb2"), runBlocking { h.graph.store.playbooksNow() }.map { it.id })
        } finally { cloud.close() }
    }

    private fun greyed(sm: android.content.pm.ShortcutManager): Set<String> {
        val shadow = org.robolectric.Shadows.shadowOf(sm)
        val kept = generateSequence<Class<*>>(shadow.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }.firstOrNull { it.name == "disabledPinnedShortcuts" }
            ?.also { it.isAccessible = true }?.get(shadow)
        val inList = when (kept) { is Map<*, *> -> kept.keys.map { it.toString() }; is Collection<*> -> kept.map { (it as? android.content.pm.ShortcutInfo)?.id ?: it.toString() }; else -> emptyList() }
        return (inList + sm.pinnedShortcuts.filter { !it.isEnabled }.map { it.id }).toSet()
    }
}

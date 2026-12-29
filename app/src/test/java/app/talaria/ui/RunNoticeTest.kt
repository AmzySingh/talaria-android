package app.talaria.ui

import android.app.NotificationManager
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunUi
import app.talaria.run.send
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows

/** A task that ends while the app is in the background: its notice (opened out, naming the chat), and what the "working" notice says. */
class RunNoticeTest : UiTest() {
    private fun parkedState(h: UiHarness, parked: Boolean) = h.graph.runs.trackers.value.single().let { t ->
        t.javaClass.getDeclaredField("_state").apply { isAccessible = true }.let { f -> @Suppress("UNCHECKED_CAST") (f.get(t) as MutableStateFlow<RunUi>).update { it.copy(parked = parked) } }
    }

    @Test fun aFinishedNoticeOpensOutAndTheWorkingOneNamesTheChat() {
        val s = local.newSession("Backups")
        val h = UiHarness("Local" to local)
        h.graph.foreground.value = false
        h.graph.keepAlive.value = true // the foreground service keeps the stream attached
        h.graph.runs.onSettled = { t -> h.graph.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }.invoke(h.graph, t) }
        app.talaria.notify.Notifier.channels(h.context)
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val agent = h.graph.agents.value.first()
        val reply = "Backups checked.\n\n" + (1..120).joinToString(" ") { "disk$it ok" }
        var run: FakeHermes.Run? = null
        local.onRunStarted = { run = it }
        h.graph.runs.send(agent, s.id, "Check backups", ModelChoice(null, null, null))
        until(10000) { run != null && h.graph.runs.states.value.any { it.runId != null } }
        val working = h.graph.working().title
        assertTrue(working, working.startsWith("Working · ") && working.length > "Working · ".length)
        // A task waiting on the owner (parked, or after a restart) isn't working: as the service counts.
        parkedState(h, true)
        until(5000) { h.graph.runs.states.value.single().parked }
        assertEquals("Talaria", h.graph.working().title)
        parkedState(h, false)
        run!!.finish(output = reply)
        val nm = h.context.getSystemService(NotificationManager::class.java)
        until(10000) { Shadows.shadowOf(nm).allNotifications.isNotEmpty() }
        val n = Shadows.shadowOf(nm).allNotifications.single()
        assertEquals("Done · Check backups", n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
        val big = n.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(big, big.startsWith("Local: Backups checked.\ndisk1 ok") && big.endsWith("…") && big.length in 500..608)
    }
}

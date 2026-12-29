package app.talaria.notify

import android.app.Notification
import android.app.NotificationManager
import app.talaria.run.RunPhase
import app.talaria.ui.QUICK
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** #133: approval notification countdown, isolated prompt-tag auto-timeout, approximate estimate label, and app-lock redaction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class ApprovalNoticeTimerTest : NoticeTest() {
    override val timing = QUICK
    @Volatile private var bootElapsed = 5_000_000L
    private val now = 1_700_000_000_000L

    private fun harness(): java.lang.reflect.Method {
        h = UiHarness("Homelab" to home, timing = timing, boot = { "b1" to bootElapsed })
        until { h.graph.agents.value.isNotEmpty() }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(h.context)
        h.graph.keepAlive.value = true
        val g = h.graph
        val states = g.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }
        h.scope.launch { g.runs.states.collect { states.invoke(g, it) } }
        return states
    }
    private fun posted(): List<Notification> = Shadows.shadowOf(nm()).allNotifications
    private fun sub(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
    private fun notices(): NotificationManager {
        val ctx = RuntimeEnvironment.getApplication(); Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(ctx)
        return ctx.getSystemService(NotificationManager::class.java)
    }
    /** An approval's notice with [remainingMs] to go, as the notifier builds it (no app, no task). */
    private fun approval(remainingMs: Long, estimated: Boolean = false, at: Long = now, tag: String? = Notifier.approvalTag("p1", 1), chat: String = "s1"): Notification {
        val manager = notices()
        Notifier.notice(RuntimeEnvironment.getApplication(), Notifier.CH_ATTENTION, "Server needs your approval", "ls -la", "a1", chat, tag = tag, countdown = Notifier.Countdown(remainingMs, estimated), nowMs = at)
        return Shadows.shadowOf(manager).allNotifications.last()
    }
    private fun counts(n: Notification) = n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)

    @Test fun aConfirmedDeadlineCountsDownAndTimesOutAnEstimateOnlyCountsDownAndSaysSo() {
        val confirmed = approval(90_000L)
        assertTrue(counts(confirmed)); assertEquals(now + 90_000L, confirmed.`when`); assertEquals(90_000L, confirmed.timeoutAfter); assertNull(confirmed.deleteIntent); assertNull(sub(confirmed))
        val estimated = approval(300_000L, estimated = true, tag = null, chat = "s2")
        assertTrue(counts(estimated)); assertEquals(now + 300_000L, estimated.`when`); assertEquals(0L, estimated.timeoutAfter); assertNull(estimated.deleteIntent); assertEquals("Estimate", sub(estimated))
    }

    @Test fun appLockRedactsAllCountdownAndTimeoutMetadata() {
        Notifier.private = true
        val n = approval(90_000L)
        assertEquals("A task needs you", n.title()); assertNull(n.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)); assertFalse(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(0L, n.timeoutAfter); assertNull(sub(n))
    }

    @Test fun zeroOrOverflowingRemainingOmitsCountdownAndTimeout() {
        for (n in listOf(approval(0L, tag = null), approval(60_000L, at = Long.MAX_VALUE - 10_000L, tag = null, chat = "s2"))) {
            assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)); assertEquals(0L, n.timeoutAfter); assertNull(sub(n))
        }
    }

    @Test fun timedApprovalUsesIsolatedTagSoLaterNoticesNeverShareItsTimeoutSlot() {
        val ctx = RuntimeEnvironment.getApplication(); val nm = notices()
        val tag1 = Notifier.approvalTag("p1", 1)
        val tag2 = Notifier.approvalTag("p2", 2)
        assertNotEquals(tag1, tag2)

        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Chat needs your approval", "rm -rf build", "a1", "s1",
            tag = tag1, countdown = Notifier.Countdown(120_000L, estimated = false), nowMs = now)
        assertEquals(listOf(tag1), nm.activeNotifications.map { it.tag })

        // A Stop or helper notice sits beside the tagged approval without cancelling it.
        Notifier.notice(ctx, Notifier.CH_DONE, "Chat", "Stopping it.", "a1", "s1", tag = Notifier.STOPPED)
        assertEquals(setOf(tag1, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())

        // A second timed approval replaces the first on a brand-new tag.
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Chat needs your approval", "df -h", "a1", "s1",
            tag = tag2, countdown = Notifier.Countdown(60_000L, estimated = false), nowMs = now)
        assertEquals(setOf(tag2, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())

        // A Deny result / question / done on the default slot cancels the old tagged approval and uses tag=null (different slot).
        Notifier.notice(ctx, Notifier.CH_DONE, "Chat", "Denied.", "a1", "s1")
        assertEquals(setOf<String?>(null, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())
        val denyNotice = nm.activeNotifications.single { it.tag == null }.notification
        assertEquals(0L, denyNotice.timeoutAfter)

        // A new timed approval also clears the prior main-slot notice (while keeping STOPPED beside it), so one chat never stacks two main notices.
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Chat needs your approval", "ls", "a1", "s1",
            tag = tag1, countdown = Notifier.Countdown(120_000L, estimated = false), nowMs = now)
        assertEquals(setOf<String?>(tag1, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())

        // Opening the chat cancels tagged approval notices too.
        Notifier.cancel(ctx, "a1", "s1")
        assertTrue("all notices cleared: ${nm.activeNotifications.map { it.tag }}", nm.activeNotifications.isEmpty())
    }

    @Test fun backgroundApprovalWithServerTimeoutPostsCountdownAndNeverDenies() {
        harness()
        val (_, r) = running()
        h.graph.foreground.value = false
        val beforeMs = System.currentTimeMillis()
        r.approval("apr_srv", "df -h", "Check disk space", timeoutS = 120)
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingApproval } }
        until { posted().isNotEmpty() }
        val afterMs = System.currentTimeMillis()
        val sbn = active().single()
        val n = sbn.notification
        assertTrue("uses prompt-specific tag: ${sbn.tag}", sbn.tag?.startsWith(Notifier.ASK_PREFIX) == true)
        assertTrue(counts(n))
        assertTrue("when=${n.`when`} expected ~${beforeMs + 120_000L}", n.`when` in (beforeMs + 115_000L)..(afterMs + 125_000L))
        assertEquals(120_000L, n.timeoutAfter)
        assertNull("no dismiss callback that could send Deny", n.deleteIntent)
        assertNull(sub(n))
        assertTrue(home.requests.none { "/approval" in it.path || "/decide" in it.path })
    }

    @Test fun backgroundApprovalWithoutServerTimeoutUsesAgentEstimateWithoutAutoTimeout() {
        harness()
        val agent = h.graph.agents.value.first()
        h.write { upsertAgent(agent.copy(approvalTimeoutMinutes = 7), null) }
        until { h.graph.agents.value.first().approvalTimeoutMinutes == 7 }
        val (_, r) = running()
        h.graph.foreground.value = false
        val beforeMs = System.currentTimeMillis()
        r.approval("apr_est", "df -h", "Check disk space", timeoutS = null)
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingApproval } }
        until { posted().isNotEmpty() }
        val afterMs = System.currentTimeMillis()
        val n = posted().single()
        assertTrue(counts(n))
        assertTrue("when=${n.`when`} expected ~${beforeMs + 420_000L}", n.`when` in (beforeMs + 415_000L)..(afterMs + 425_000L))
        assertEquals(0L, n.timeoutAfter)
        assertNull(n.deleteIntent)
        assertEquals("Estimate", sub(n))
    }

    @Test fun turningAppLockOnWhileTimedNoticeIsShowingRepostsWithoutTiming() {
        val states = harness()
        val (_, r) = running()
        h.graph.foreground.value = false
        r.approval("apr_lock", "df -h", "Check disk space", timeoutS = 120)
        until { posted().isNotEmpty() }
        val before = posted().single()
        assertTrue(before.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(120_000L, before.timeoutAfter)

        // AppLock.apply sets Notifier.private = true before invoking lock.onTurnedOn.
        Notifier.private = true
        val repostBeforeMs = System.currentTimeMillis()
        h.graph.lock.onTurnedOn()
        assertTrue("onTurnedOn cancels existing notices", posted().isEmpty())
        states.invoke(h.graph, h.graph.runs.states.value)
        until { posted().isNotEmpty() }
        val repostAfterMs = System.currentTimeMillis()

        val after = posted().single()
        assertEquals("A task needs you", after.title())
        assertNull(after.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertFalse(after.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(after.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(0L, after.timeoutAfter)
        assertNull(sub(after))
        assertTrue("default when=${after.`when`}, not future deadline", after.`when` <= repostAfterMs + 1_000L && after.`when` >= repostBeforeMs - 1_000L)
    }

    @Test fun alreadyExpiredServerDeadlinePostsWithoutCountdownOrTimeout() {
        val states = harness()
        val (_, r) = running()
        r.approval("apr_old", "df -h", "Check disk space", timeoutS = 30)
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingApproval } }
        // Advance monotonic clock past the 30s limit before backgrounding.
        bootElapsed += 35_000L
        h.graph.foreground.value = false
        states.invoke(h.graph, h.graph.runs.states.value)
        until { posted().isNotEmpty() }
        val n = posted().single()
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(0L, n.timeoutAfter)
        assertNull(sub(n))
    }

    @Test fun backgroundQuestionNoticeHasNoCountdownOrTimeout() {
        harness()
        val (_, r) = running()
        h.graph.foreground.value = false
        r.clarify("q1", "Which disk?", listOf("sda", "sdb"))
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingAnswer } }
        until { posted().isNotEmpty() }
        val n = posted().single()
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(0L, n.timeoutAfter)
        assertNull(sub(n))
    }
}

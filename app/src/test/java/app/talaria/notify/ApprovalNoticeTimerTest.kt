package app.talaria.notify

import android.app.Notification
import android.app.NotificationManager
import android.service.notification.StatusBarNotification
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.Timing
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** #133: approval notification countdown, isolated prompt-tag auto-timeout, approximate estimate label, and app-lock redaction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class ApprovalNoticeTimerTest {
    private val home = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @Volatile private var bootElapsed = 5_000_000L

    @After fun tearDown() {
        Notifier.private = false
        UiHarness.closeAll()
        home.close()
    }

    private fun until(ms: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out")
            ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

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

    private fun nm(): NotificationManager = h.context.getSystemService(NotificationManager::class.java)
    private fun posted(): List<Notification> = Shadows.shadowOf(nm()).allNotifications
    private fun active(): List<StatusBarNotification> = nm().activeNotifications.toList()

    private fun started(ask: String = "check disks"): FakeHermes.Run {
        val agent = h.graph.agents.value.first()
        val before = home.runs.size
        home.newSession("Chat $ask").let { s ->
            ShadowLooper.idleMainLooper()
            h.graph.runs.begin(h.graph.runs.prepare(agent, s.id, ask, ModelChoice(null, null, null)))
        }
        until { home.runs.size > before && h.graph.runs.states.value.any { it.runId == home.latestRun().id } }
        return home.latestRun()
    }

    @Test fun confirmedDeadlineSetsCountdownAndTimeoutWithoutEstimateLabel() {
        val ctx = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(ctx)
        val nowMs = 1_700_000_000_000L
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Server needs your approval", "ls -la", "a1", "s1",
            tag = Notifier.approvalTag("p1", 1),
            countdown = Notifier.Countdown(remainingMs = 90_000L, estimated = false), nowMs = nowMs)
        val n = Shadows.shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(nowMs + 90_000L, n.`when`)
        assertEquals(90_000L, n.timeoutAfter)
        assertNull(n.deleteIntent)
        assertNull(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    @Test fun estimatedDeadlineMarksApproximateAndDoesNotAutoTimeout() {
        val ctx = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(ctx)
        val nowMs = 1_700_000_000_000L
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Server needs your approval", "ls -la", "a1", "s1",
            countdown = Notifier.Countdown(remainingMs = 300_000L, estimated = true), nowMs = nowMs)
        val n = Shadows.shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(nowMs + 300_000L, n.`when`)
        assertEquals(0L, n.timeoutAfter)
        assertNull(n.deleteIntent)
        assertEquals("Estimate", n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
    }

    @Test fun appLockRedactsAllCountdownAndTimeoutMetadata() {
        val ctx = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(ctx)
        Notifier.private = true
        val nowMs = 1_700_000_000_000L
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Server needs your approval", "ls -la", "a1", "s1",
            tag = Notifier.approvalTag("p1", 1),
            countdown = Notifier.Countdown(remainingMs = 90_000L, estimated = false), nowMs = nowMs)
        val n = Shadows.shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("A task needs you", n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertNull(n.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(0L, n.timeoutAfter)
        assertNull(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    @Test fun zeroOrOverflowingRemainingOmitsCountdownAndTimeout() {
        val ctx = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(ctx)
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Server needs your approval", "ls -la", "a1", "s1",
            countdown = Notifier.Countdown(remainingMs = 0L, estimated = false), nowMs = 1_700_000_000_000L)
        val zero = Shadows.shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertFalse(zero.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(0L, zero.timeoutAfter)
        assertNull(zero.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Server needs your approval", "ls -la", "a1", "s2",
            countdown = Notifier.Countdown(remainingMs = 60_000L, estimated = false), nowMs = Long.MAX_VALUE - 10_000L)
        val overflow = Shadows.shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.last()
        assertFalse(overflow.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(0L, overflow.timeoutAfter)
        assertNull(overflow.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    @Test fun timedApprovalUsesIsolatedTagSoLaterNoticesNeverShareItsTimeoutSlot() {
        val ctx = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val tag1 = Notifier.approvalTag("p1", 1)
        val tag2 = Notifier.approvalTag("p2", 2)
        assertNotEquals(tag1, tag2)

        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Chat needs your approval", "rm -rf build", "a1", "s1",
            tag = tag1, countdown = Notifier.Countdown(120_000L, estimated = false), nowMs = 1_700_000_000_000L)
        assertEquals(listOf(tag1), nm.activeNotifications.map { it.tag })

        // A Stop or helper notice sits beside the tagged approval without cancelling it.
        Notifier.notice(ctx, Notifier.CH_DONE, "Chat", "Stopping it.", "a1", "s1", tag = Notifier.STOPPED)
        assertEquals(setOf(tag1, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())

        // A second timed approval replaces the first on a brand-new tag.
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Chat needs your approval", "df -h", "a1", "s1",
            tag = tag2, countdown = Notifier.Countdown(60_000L, estimated = false), nowMs = 1_700_000_000_000L)
        assertEquals(setOf(tag2, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())

        // A Deny result / question / done on the default slot cancels the old tagged approval and uses tag=null (different slot).
        Notifier.notice(ctx, Notifier.CH_DONE, "Chat", "Denied.", "a1", "s1")
        assertEquals(setOf<String?>(null, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())
        val denyNotice = nm.activeNotifications.single { it.tag == null }.notification
        assertEquals(0L, denyNotice.timeoutAfter)

        // A new timed approval also clears the prior main-slot notice (while keeping STOPPED beside it), so one chat never stacks two main notices.
        Notifier.notice(ctx, Notifier.CH_ATTENTION, "Chat needs your approval", "ls", "a1", "s1",
            tag = tag1, countdown = Notifier.Countdown(120_000L, estimated = false), nowMs = 1_700_000_000_000L)
        assertEquals(setOf<String?>(tag1, Notifier.STOPPED), nm.activeNotifications.map { it.tag }.toSet())

        // Opening the chat cancels tagged approval notices too.
        Notifier.cancel(ctx, "a1", "s1")
        assertTrue("all notices cleared: ${nm.activeNotifications.map { it.tag }}", nm.activeNotifications.isEmpty())
    }

    @Test fun backgroundApprovalWithServerTimeoutPostsCountdownAndNeverDenies() {
        harness()
        val r = started()
        h.graph.foreground.value = false
        val beforeMs = System.currentTimeMillis()
        r.approval("apr_srv", "df -h", "Check disk space", timeoutS = 120)
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingApproval } }
        until { posted().isNotEmpty() }
        val afterMs = System.currentTimeMillis()
        val sbn = active().single()
        val n = sbn.notification
        assertTrue("uses prompt-specific tag: ${sbn.tag}", sbn.tag?.startsWith(Notifier.ASK_PREFIX) == true)
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertTrue("when=${n.`when`} expected ~${beforeMs + 120_000L}", n.`when` in (beforeMs + 115_000L)..(afterMs + 125_000L))
        assertEquals(120_000L, n.timeoutAfter)
        assertNull("no dismiss callback that could send Deny", n.deleteIntent)
        assertNull(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertTrue(home.requests.none { "/approval" in it.path || "/decide" in it.path })
    }

    @Test fun backgroundApprovalWithoutServerTimeoutUsesAgentEstimateWithoutAutoTimeout() {
        harness()
        val agent = h.graph.agents.value.first()
        h.write { upsertAgent(agent.copy(approvalTimeoutMinutes = 7), null) }
        until { h.graph.agents.value.first().approvalTimeoutMinutes == 7 }
        val r = started()
        h.graph.foreground.value = false
        val beforeMs = System.currentTimeMillis()
        r.approval("apr_est", "df -h", "Check disk space", timeoutS = null)
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingApproval } }
        until { posted().isNotEmpty() }
        val afterMs = System.currentTimeMillis()
        val n = posted().single()
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertTrue("when=${n.`when`} expected ~${beforeMs + 420_000L}", n.`when` in (beforeMs + 415_000L)..(afterMs + 425_000L))
        assertEquals(0L, n.timeoutAfter)
        assertNull(n.deleteIntent)
        assertEquals("Estimate", n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
    }

    @Test fun turningAppLockOnWhileTimedNoticeIsShowingRepostsWithoutTiming() {
        val states = harness()
        val r = started()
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
        assertEquals("A task needs you", after.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertNull(after.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertFalse(after.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(after.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(0L, after.timeoutAfter)
        assertNull(after.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertTrue("default when=${after.`when`}, not future deadline", after.`when` <= repostAfterMs + 1_000L && after.`when` >= repostBeforeMs - 1_000L)
    }

    @Test fun alreadyExpiredServerDeadlinePostsWithoutCountdownOrTimeout() {
        val states = harness()
        val r = started()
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
        assertNull(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    @Test fun backgroundQuestionNoticeHasNoCountdownOrTimeout() {
        harness()
        val r = started()
        h.graph.foreground.value = false
        r.clarify("q1", "Which disk?", listOf("sda", "sdb"))
        until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingAnswer } }
        until { posted().isNotEmpty() }
        val n = posted().single()
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(0L, n.timeoutAfter)
        assertNull(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }
}

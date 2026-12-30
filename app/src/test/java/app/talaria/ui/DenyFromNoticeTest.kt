package app.talaria.ui

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import app.talaria.notify.Notifier
import app.talaria.notify.commandPrint
import app.talaria.notify.deny
import app.talaria.notify.shortened
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Deny on an approval's notice: it denies exactly that prompt, once, and nothing else; never from a locked phone or app. */
class DenyFromNoticeTest : UiTest() {
    private val other = FakeHermes()
    @After fun tearDown() { Notifier.private = false; local.close(); other.close() }

    private fun harness() { h = UiHarness("Homelab" to local, "AtomGPU" to other, timing = timing); until { h.graph.agents.value.size == 2 } }
    private class Asked(val run: FakeHermes.Run, val session: FakeHermes.Session)
    private fun asked(): Asked {
        harness(); val s = local.newSession("x"); compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "go", ModelChoice(null, null, null))) }
        until { local.runs.isNotEmpty() }; val r = local.latestRun(); r.approval("apr_1", "rm -rf ./build", "Delete the build folder"); until { h.graph.runs.trackers.value.any { it.state.value.phase == RunPhase.WaitingApproval } }
        return Asked(r, s)
    }
    private fun about(a: Asked, prompt: String = "apr_1", generation: Int = 1, address: String = local.baseUrl, command: String? = "rm -rf ./build") = Notifier.Deny(address, a.run.id, prompt, generation, asked = command?.let { commandPrint(Prompt(Prompt.Kind.Approval, prompt, generation, it)) })
    private fun said(d: Notifier.Deny, on: UiHarness = h, agent: String = "agent-0"): String { var r: String? = null; on.scope.launch { r = deny(on.graph, agent, d) }; until { ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS); r != null }; return r!! }
    private fun posts() = local.requests.count { it.method == "POST" && it.path.endsWith("/approval") }
    private val gone = "That request is gone. Nothing was denied."
    private val unknown = "It isn't known whether it was denied. Open the chat."

    @Test fun denyDeniesThatPromptOnce() { val a = asked(); assertEquals("Denied.", said(about(a))); assertEquals(listOf(Triple(a.run.id, "apr_1", "deny")), local.answers.toList()); assertEquals(gone, said(about(a))); assertEquals(1, local.answers.size) }
    @Test fun denyWorksAfterTheAppWasKilled() { val a = asked(); val again = UiHarness("Homelab" to local, restartOf = h, timing = timing); again.graph.runs.trackers.value.forEach { again.graph.runs.release(it) }; assertEquals("Denied.", said(about(a), again)); assertEquals(listOf(Triple(a.run.id, "apr_1", "deny")), local.answers.toList()) }
    @Test fun aReplacedPromptIsNotDeniedInItsPlace() { val a = asked(); a.run.settle("apr_1"); a.run.approval("apr_2", "other", "Other"); until { h.graph.runs.trackers.value.single().state.value.prompts.any { it.id == "apr_2" } }; assertEquals(gone, said(about(a))); assertTrue(local.answers.isEmpty()); assertEquals(1, a.run.pending.size) }
    @Test fun withoutAGenerationNothingIsDenied() { val a = asked(); assertEquals(gone, said(about(a, generation = -1))); assertEquals(0, posts()) }
    @Test fun anotherAddressGetsNothing() { val a = asked(); assertEquals(gone, said(about(a, address = other.baseUrl))); assertEquals(0, posts()); assertTrue(other.requests.none { it.method == "POST" }) }
    /** The same number, asking for something else (SeveralAsksTest: the notices of it), and a notice that doesn't say what it showed. */
    @Test fun anotherCommandIsNotDenied() { val a = asked(); assertEquals(gone, said(about(a, command = "rm -rf ./logs"))); a.run.replace("apr_1", "rm -rf ./logs"); assertEquals(gone, said(about(a))); assertEquals(0, posts()) }
    @Test fun whatItShowedMustBeKnown() { val a = asked(); assertEquals("Open the chat to answer.", said(about(a, command = null))); assertEquals(0, posts()) }
    // These two ask an agent what waits: it has none like it.
    @Test fun anotherGenerationIsNotDenied() { val a = asked(); assertEquals(gone, said(about(a, generation = 2))); assertTrue(local.answers.isEmpty()) }
    @Test fun anotherAgentsTaskIsNotTouched() { val a = asked(); assertEquals(gone, said(about(a, address = other.baseUrl), agent = "agent-1")); assertTrue(local.answers.isEmpty()) }
    @Test fun withoutAnyAgentLeftItIsGoneAtOnce() { val a = asked(); val d = about(a); var done = false; h.scope.launch { h.graph.store.removeAgent("agent-0"); h.graph.store.removeAgent("agent-1"); done = true }; until { done && h.graph.agents.value.isEmpty() }; assertEquals(gone, said(d)); assertEquals(0, posts()) }
    @Test fun answeredElsewhereIsNotClaimed() { val a = asked(); local.alreadyResolved.set(true); assertEquals(gone, said(about(a))) }
    @Test fun answeredElsewhereIsNotClaimedAfterAKillEither() { val a = asked(); h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; local.alreadyResolved.set(true); assertEquals(gone, said(about(a))) }
    @Test fun aLostAnswerIsNotCalledDenied() { val a = asked(); h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; local.approvalStatus.set(502); assertEquals(unknown, said(about(a))); assertEquals("never tried twice", 1, posts()) }
    @Test fun aLostAnswerIsNotCalledDeniedInAFollowedTaskEither() { val a = asked(); local.approvalStatus.set(502); assertEquals(unknown, said(about(a))); assertEquals(1, posts()) }

    // ---- the lock ----
    @Test fun withTheLockOnNothingIsDenied() { val a = asked(); var done = false; h.scope.launch { h.graph.store.updateSettings { it.copy(appLock = true) }; done = true }; until { done }; assertEquals("Open the chat to answer.", said(about(a))); assertEquals(0, posts()) }
    private fun guard() = Shadows.shadowOf(h.context.getSystemService(android.app.KeyguardManager::class.java))
    /** Deny asks for the PIN first: the lock screen is still going away when it arrives. */
    @Test fun rightAfterUnlockingItIsDenied() { val a = asked(); guard().setKeyguardLocked(true); var r: String? = null; h.scope.launch { r = deny(h.graph, "agent-0", about(a)) }; assertEquals(null, r); guard().setKeyguardLocked(false); until { ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS); r != null }; assertEquals("Denied.", r) }
    @Test fun aLockedDeviceIsRefusedAtOnce() { val a = asked(); guard().setIsDeviceLocked(true); var r: String? = null; h.scope.launch { r = deny(h.graph, "agent-0", about(a)) }; until { r != null }; assertEquals("Open the chat to answer.", r); assertEquals(0, posts()) }
    @Test fun onALockedPhoneNothingIsDenied() { val a = asked(); guard().setKeyguardLocked(true); assertEquals("Open the chat to answer.", said(about(a))); assertEquals(0, posts()) }

    // ---- the notice itself (its buttons: AnswerNoticeTest, NoticeWordsTest) ----
    private fun posted(): List<Notification> = Shadows.shadowOf(h.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
    private fun notice(deny: Notifier.Deny?) { harness(); Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context); Notifier.notice(h.context, Notifier.CH_ATTENTION, "x needs your approval", "rm -rf ./build", "agent-0", "s1", deny) }
    @Test @Config(sdk = [30]) fun beforeAndroid12ThereIsNoDeny() { notice(Notifier.Deny("http://a", "r", "apr_1", 1)); assertEquals(listOf("Review"), posted().single().actions.map { it.title.toString() }) }
    @Test fun theNoticeHasDenyAndReviewAndNeverAllow() { notice(Notifier.Deny("http://a", "r", "apr_1", 1)); val n = posted().single(); assertEquals(listOf("Deny", "Review"), n.actions.map { it.title.toString() }); assertTrue("not from a locked phone", n.actions[0].isAuthenticationRequired); assertEquals("rm -rf ./build", n.extras.getString(Notification.EXTRA_TEXT)) }
    @Test fun withTheLockOnTheNoticeOnlyOpens() { Notifier.private = true; notice(Notifier.Deny("http://a", "r", "apr_1", 1)); val n = posted().single(); assertEquals(listOf("Review"), n.actions.map { it.title.toString() }); assertFalse("rm -rf" in n.extras.toString()) }
    @Test fun otherNoticesHaveNoButtons() { notice(null); assertTrue(posted().single().actions.isNullOrEmpty()) }
    @Test fun twoPromptsTwoDenies() {
        notice(Notifier.Deny("http://a", "r", "apr_1", 1)); val one = posted().single().actions[0].actionIntent
        Notifier.notice(h.context, Notifier.CH_ATTENTION, "t", "x", "agent-0", "s1", Notifier.Deny("http://a", "r", "apr_1", 2)); val two = posted().single().actions[0].actionIntent
        assertFalse(one == two); assertEquals(1, Shadows.shadowOf(one).savedIntent.getIntExtra("generation", -1)); assertEquals(2, Shadows.shadowOf(two).savedIntent.getIntExtra("generation", -1))
    }
    /** Android hands out the same button for the same address: another command has another. */
    @Test fun twoCommandsTwoDenies() {
        notice(Notifier.Deny("http://a", "r", "apr_1", 1, asked = "x")); val one = posted().single().actions[0].actionIntent
        Notifier.notice(h.context, Notifier.CH_ATTENTION, "t", "x", "agent-0", "s1", Notifier.Deny("http://a", "r", "apr_1", 1, asked = "y")); val two = posted().single().actions[0].actionIntent
        assertFalse(one == two); assertEquals("x", Shadows.shadowOf(one).savedIntent.getStringExtra("asked")); assertEquals("y", Shadows.shadowOf(two).savedIntent.getStringExtra("asked"))
    }
    @Test fun aLongCommandIsShortened() { assertEquals("a b c", shortened(" a\n  b\tc ")); val s = shortened("x".repeat(500)); assertEquals(160, s.length); assertTrue(s.endsWith("…")) }
}

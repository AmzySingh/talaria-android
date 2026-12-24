package app.talaria.ui

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.talaria.fake.FakeHermes
import app.talaria.notify.NotifyPrefs
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #132: Settings → Notifications: a switch per kind, quiet after leaving, and one per agent when there are several. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class NotifySettingsScreenTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val home = FakeHermes()
    private val gpu = FakeHermes()
    @After fun tearDown() { UiHarness.closeAll(); home.close(); gpu.close() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun saved(h: UiHarness) = runBlocking { h.graph.store.notifyPrefs.first() }
    private fun show(h: UiHarness) { compose.setContent { TalariaTheme { app.talaria.ui.settings.SettingsScreen(h.graph, onBack = {}, onConfirm = { it() }) } }; until { hasTag("notify-asks") } }

    @Test fun theSwitchesShowTheDefaultsAndSaveWhatIsChanged() {
        val h = UiHarness("Homelab" to home, "AtomGPU" to gpu); show(h)
        compose.onNodeWithTag("notify-asks").performScrollTo().assertIsOn(); compose.onNodeWithTag("notify-replies").assertIsOn()
        compose.onNodeWithTag("notify-helpers").assertIsOff(); compose.onNodeWithTag("notify-quiet").assertIsOff()
        val gpuId = h.graph.agents.value.first { it.name == "AtomGPU" }.id
        compose.onNodeWithTag("notify-agent-$gpuId").performScrollTo().assertIsOn()

        for ((tag, title) in listOf(
            "notify-asks" to "Approvals and questions", "notify-replies" to "Replies", "notify-helpers" to "Helper agents",
            "notify-quiet" to "Quiet after I leave the app", "notify-agent-$gpuId" to "From AtomGPU",
            "notify-agent-${h.graph.agents.value.first { it.name == "Homelab" }.id}" to "From Homelab",
        )) compose.onNodeWithTag(tag).performScrollTo().assertTextContains(title)
        compose.onNodeWithTag("notify-asks").performScrollTo().performClick(); until { !saved(h).asks }
        compose.onNodeWithTag("notify-replies").performScrollTo().performClick(); until { !saved(h).replies }
        compose.onNodeWithTag("notify-helpers").performScrollTo().performClick(); until { saved(h).helpers }
        compose.onNodeWithTag("notify-quiet").performScrollTo().performClick(); until { saved(h).quietAfterApp }
        compose.onNodeWithTag("notify-agent-$gpuId").performScrollTo().performClick(); until { gpuId in saved(h).mutedAgents }
        assertEquals(NotifyPrefs(asks = false, replies = false, helpers = true, quietAfterApp = true, mutedAgents = setOf(gpuId)), saved(h))
        compose.waitForIdle(); compose.onNodeWithTag("notify-agent-$gpuId").assertIsOff()
        compose.onNodeWithTag("notify-agent-$gpuId").assertTextContains("Nothing from AtomGPU, not even approvals or failures.") // EYES-4: more than chatter goes
        compose.onNodeWithTag("notify-agent-$gpuId").performClick(); until { saved(h).mutedAgents.isEmpty() }
        compose.waitForIdle(); compose.onNodeWithTag("notify-agent-$gpuId").assertTextContains("Notices from this agent.")
    }

    /** With one agent, its own switch would be the same as all of them: it isn't shown. */
    @Test fun oneAgentHasNoSwitchOfItsOwn() {
        val h = UiHarness("Homelab" to home); show(h)
        assertFalse(hasTag("notify-agent-${h.graph.agents.value.single().id}"))
    }
    @Test fun aMutedSoleAgentCanAlwaysBeTurnedBackOn() {
        val h = UiHarness("Homelab" to home, "AtomGPU" to gpu); show(h)
        val homeId = h.graph.agents.value.first { it.name == "Homelab" }.id
        val gpuId = h.graph.agents.value.first { it.name == "AtomGPU" }.id
        val tag = "notify-agent-$homeId"
        compose.onNodeWithTag(tag).performScrollTo().performClick(); until { homeId in saved(h).mutedAgents }
        h.write { removeAgent(gpuId) }
        until { h.graph.agents.value.size == 1 }
        compose.onNodeWithTag(tag).performScrollTo().assertIsOff().assertTextContains("From Homelab")
        compose.onNodeWithTag(tag).performClick(); until { saved(h).mutedAgents.isEmpty() && !hasTag(tag) }
        assertEquals(app.talaria.notify.Delivery.Post, app.talaria.notify.delivery(app.talaria.notify.NoticeKind.Ask, homeId, saved(h), null))
    }

    /** #197, OUT-9: what the lock screen can show is said while it can, and only then. */
    @Test fun whatTheLockScreenCanShowIsSaidWhileTheLockIsOff() {
        val h = UiHarness("Homelab" to home); show(h)
        val words = "Commands and chat names can show on your lock screen. Turn on Lock the app to hide them."
        until { hasTag("notify-lockscreen") }; compose.onNodeWithTag("notify-lockscreen").performScrollTo().assertTextContains(words)
        h.write { updateSettings { it.copy(appLock = true) } }; until { !hasTag("notify-lockscreen") }
        h.write { updateSettings { it.copy(appLock = false) } }; until { hasTag("notify-lockscreen") }
    }

    // ---- AND-9: what Android's own settings have turned off ----

    private fun nm(h: UiHarness) = h.context.getSystemService(android.app.NotificationManager::class.java)
    private fun allowed(h: UiHarness) = org.robolectric.Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    private fun has(tag: String, words: String) = compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(hasTestTag(tag)).or(hasTestTag(tag)).and(androidx.compose.ui.test.hasText(words, substring = true))).fetchSemanticsNodes().isNotEmpty()
    private val off = "Turned off in your phone's settings."

    @Test fun soundAndLockScreenOpenThePhonesOwnSettings() {
        val h = UiHarness("Homelab" to home); allowed(h); show(h)
        val row = compose.onNodeWithTag("notify-phone").performScrollTo()
        row.assertTextContains("Sound and lock screen")
        assertEquals(true, row.fetchSemanticsNode().let { it.size.height / it.layoutInfo.density.density >= 48 })
        row.performClick()
        val i = org.robolectric.Shadows.shadowOf(h.context).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS, i.action)
        assertEquals(h.context.packageName, i.getStringExtra(android.provider.Settings.EXTRA_APP_PACKAGE))
    }

    @Test fun aKindTurnedOffInAndroidIsSaidInItsRow() {
        val h = UiHarness("Homelab" to home); allowed(h)
        app.talaria.notify.Notifier.channels(h.context)
        nm(h).deleteNotificationChannel(app.talaria.notify.Notifier.CH_ATTENTION)
        nm(h).createNotificationChannel(android.app.NotificationChannel(app.talaria.notify.Notifier.CH_ATTENTION, "Needs you", android.app.NotificationManager.IMPORTANCE_NONE))
        show(h)
        until { has("notify-asks", off) }
        assertFalse(has("notify-replies", off)); assertFalse(has("notify-helpers", off))
    }

    /** All of the app's notices off in Android, though the permission is there. */
    @Test fun allTurnedOffInAndroidOffersToAllowThem() {
        val h = UiHarness("Homelab" to home); allowed(h)
        org.robolectric.Shadows.shadowOf(nm(h)).setNotificationsEnabled(false)
        show(h)
        until { compose.onAllNodes(androidx.compose.ui.test.hasText("Allow notifications")).fetchSemanticsNodes().isNotEmpty() }
    }
}

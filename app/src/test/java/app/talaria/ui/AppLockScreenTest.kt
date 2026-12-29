package app.talaria.ui

import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import app.talaria.ui.settings.SettingsScreen
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The app lock as the owner meets it: the lock screen, its setting in Settings, and a sheet over a secure window. */
class AppLockScreenTest : UiTest() {
    @get:Rule override val compose = createComposeRule()

    @Test fun beforeTheLockSettingIsKnownNothingShowsAndNobodyIsAskedToUnlock() {
        local.newSession("Secret chat")
        val h = UiHarness("Local" to local)
        h.graph.lock.known.value = false
        h.graph.locked.value = true
        var unlockCalls = 0
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, onUnlock = { unlockCalls++ }) } }
        compose.mainClock.advanceTimeBy(1000)
        assertTrue(!has("Secret chat") && !has("Talaria is locked"))
        assertEquals(0, unlockCalls)
        h.graph.locked.value = false
        h.graph.lock.known.value = true
        waitFor("Secret chat")
        assertEquals(0, unlockCalls)
    }

    @Test fun lockedAppShowsOnlyTheLockScreen() {
        local.newSession("Secret chat")
        val h = UiHarness("Local" to local)
        h.graph.locked.value = true
        var unlockCalls = 0
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, onUnlock = { unlockCalls++ }) } }
        waitFor("Talaria is locked")
        assertTrue(!has("Secret chat"))
        compose.onNodeWithTag("unlock").performClick()
        assertTrue(unlockCalls >= 2) // once on show, once on tap
        h.graph.locked.value = false
        waitFor("Secret chat")
    }

    /** With app lock on the window is secure, and a sheet opened over it is too (Compose's own dialogs take it). */
    @Test fun aSheetOverASecureWindowIsSecure() {
        val s = local.newSession("Disk space on ci-1"); with(local) { s.addMessage(msg("user", "Why is ci-1 running out of disk?")); s.addMessage(msg("assistant", "**/var** is 91% full.")) }
        h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Disk space on ci-1"); compose.onNodeWithText("Disk space on ci-1").performClick(); waitFor("91% full")
        val act = (compose as AndroidComposeTestRule<*, *>).activity
        compose.runOnUiThread { act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
        compose.onNodeWithContentDescription("Chat options").performClick(); waitFor("Rename")
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()!!
        assertTrue("the sheet's window is secure", d.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    private fun settings(onConfirm: (() -> Unit) -> Unit) {
        compose.setContent { TalariaTheme { SettingsScreen(h.graph, onBack = {}, onConfirm = onConfirm) } }
        until { canReach("lockAfter-300") }
    }
    private fun lockAfter() = runBlocking { h.graph.store.settings.first().lockAfterS }

    /** With app lock on, Settings offers how long away before it asks again. Weakening it (off, or a longer wait) asks for the phone's own lock first; not given, nothing changes. Tightening doesn't ask. */
    @Test fun theLockDelayIsChosenInSettingsAndWeakeningItAsksFirst() {
        h = UiHarness("Local" to local)
        h.write { updateSettings { it.copy(appLock = true, lockAfterS = 30) } }
        h.graph.lock.unlocked()
        val asked = java.util.Collections.synchronizedList(mutableListOf<() -> Unit>())
        settings { asked += it }
        chosen(compose.onNodeWithTag("lockAfter-30"), true); chosen(compose.onNodeWithTag("lockAfter-300"), false)
        compose.onNodeWithTag("lockAfter-300").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("appLockSwitch").performClick(); compose.waitForIdle()
        Thread.sleep(300); compose.waitForIdle()
        val now = runBlocking { h.graph.store.settings.first() }
        assertEquals("both asked first", 2, asked.size); assertTrue("still on", now.appLock); assertEquals("still 30 s", 30, now.lockAfterS)
        compose.runOnUiThread { asked[0]() } // given: the longer wait is kept, and chosen
        until { lockAfter() == 300 }; compose.waitForIdle(); chosen(compose.onNodeWithTag("lockAfter-300"), true); chosen(compose.onNodeWithTag("lockAfter-30"), false)
        compose.onNodeWithTag("lockAfter-0").performClick() // tighter: no asking
        until { lockAfter() == 0 }
        assertEquals(2, asked.size)
        compose.runOnUiThread { asked[1]() } // given: off
        until { !runBlocking { h.graph.store.settings.first().appLock } }
    }

    /** A switch tapped just before leaving: the phone is still saving it when the screen goes. */
    @Test fun leavingSettingsAtOnceKeepsTheChoice() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); var slow = false; val asked = java.util.concurrent.atomic.AtomicInteger()
        h = UiHarness("Local" to local, wrap = { inner -> object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences): androidx.datastore.preferences.core.Preferences {
                if (slow) { asked.incrementAndGet(); gate.await() }
                return inner.updateData(transform)
            }
        } })
        h.write { updateSettings { it.copy(appLock = true, answerCards = false) } }; h.graph.lock.unlocked()
        val open = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { TalariaTheme { if (open.value) SettingsScreen(h.graph, onBack = {}, onConfirm = { it() }) } }
        until { canReach("lockAfter-300") }; compose.waitForIdle()
        slow = true
        compose.onNodeWithTag("answerCardsSwitch").performClick(); compose.onNodeWithTag("appLockSwitch").performClick(); until { asked.get() >= 2 }
        compose.runOnUiThread { open.value = false }; compose.waitForIdle(); gate.complete(Unit)
        until { runBlocking { h.rawStore.settings.first() }.let { it.answerCards && !it.appLock } }
    }
}

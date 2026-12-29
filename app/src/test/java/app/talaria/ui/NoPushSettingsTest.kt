package app.talaria.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Settings offer no push service: only the quiet notification. */
class NoPushSettingsTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private fun settings() { h = UiHarness("Local" to local, "Cloud" to cloud, timing = timing) }
    private fun showSettings() { compose.setContent { TalariaTheme { app.talaria.ui.settings.SettingsScreen(h.graph, onBack = {}) } }; until { has("Storage") || has("STORAGE") || has("Notifications") || has("NOTIFICATIONS") }; idle() }
    @Test fun noPushSettings() { settings(); showSettings(); assertFalse(hasTag("push-agent-0")); assertFalse(has("ntfy")); assertTrue("no Turn on button", compose.onAllNodes(hasText("Turn on")).fetchSemanticsNodes().isEmpty()); assertTrue(has("keeps a quiet notification")) }
}

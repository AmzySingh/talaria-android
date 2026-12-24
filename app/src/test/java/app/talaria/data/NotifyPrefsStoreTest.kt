package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.notify.NotifyPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** #132: which notices the owner wants is kept under its own key; what can't be read is the defaults (the notices as before). */
class NotifyPrefsStoreTest {
    private val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(Files.createTempDirectory("notify").toFile(), "p.preferences_pb") }
    private val store = AppStore(ds, SoftCipher())
    private val key = stringPreferencesKey("notify_v1")

    @Test fun nothingSavedIsTheDefaults() = runBlocking {
        assertEquals(NotifyPrefs(), store.notifyPrefs.first()); assertEquals(NotifyPrefs(), store.notifyPrefsNow())
    }

    @Test fun whatIsSavedIsReadBackAndTheOtherSettingsAreUntouched() = runBlocking {
        store.updateSettings { it.copy(askedNotifications = true, lockAfterS = 60) }
        val want = NotifyPrefs(asks = false, replies = false, helpers = true, quietAfterApp = true, mutedAgents = setOf("gpu"))
        store.updateNotifyPrefs { want }
        assertEquals(want, store.notifyPrefs.first()); assertEquals(want, store.notifyPrefsNow())
        store.settings.first().let { assertEquals(true, it.askedNotifications); assertEquals(60, it.lockAfterS) }
        store.updateSettings { it.copy(askedNotifications = false) }
        assertEquals("another setting's save keeps it", want, store.notifyPrefs.first())
    }

    @Test fun whatCantBeReadIsTheDefaults() = runBlocking {
        for (bad in listOf("{", "", "[]", "7", "null", """{"mutedAgents":7}""")) {
            ds.edit { it[key] = bad }
            assertEquals(bad, NotifyPrefs(), store.notifyPrefs.first()); assertEquals(bad, NotifyPrefs(), store.notifyPrefsNow())
        }
        ds.edit { it[key] = """{"replies":false,"later":"a newer version's"}""" }
        assertEquals("a newer version's field is passed over", NotifyPrefs(replies = false), store.notifyPrefs.first())
    }

    /** Nothing of a removed agent's stays: not its "off" either. Other agents' stay off. */
    @Test fun removingAnAgentForgetsItsSwitch() = runBlocking {
        store.upsertAgent(AgentConfig("gpu", "AtomGPU", "https://gpu.example", 0L), "k1")
        store.upsertAgent(AgentConfig("home", "Homelab", "https://home.example", 0L), "k2")
        store.updateNotifyPrefs { it.copy(helpers = true, mutedAgents = setOf("gpu", "home")) }
        store.removeAgent("gpu")
        assertEquals(NotifyPrefs(helpers = true, mutedAgents = setOf("home")), store.notifyPrefs.first())
    }
    @Test fun removingAnAgentCleansAnUnreadableMuteRecordThatNamesIt() = runBlocking {
        store.upsertAgent(AgentConfig("gpu", "AtomGPU", "https://gpu.example", 0L), "k1")
        store.upsertAgent(AgentConfig("home", "Homelab", "https://home.example", 0L), "k2")
        ds.edit { it[key] = """{"mutedAgents":["gpu"],"helpers":oops}""" }
        store.removeAgent("gpu")
        assertEquals(null, ds.data.first()[key])
        assertEquals(NotifyPrefs(), store.notifyPrefsNow())
        ds.edit { it[key] = "{" }
        store.removeAgent("home")
        assertEquals("the last agent also clears unidentifiable settings", null, ds.data.first()[key])
    }

}

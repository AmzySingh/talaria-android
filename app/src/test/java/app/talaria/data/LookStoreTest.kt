package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.talaria.AppLock
import app.talaria.notify.Notifier
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palettes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** A damaged choice of colours costs the colours, and nothing else: the app lock is kept in the same record. */
class LookStoreTest {
    private val ds = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(Files.createTempDirectory("look").toFile(), "p.preferences_pb") }
    private val store = AppStore(ds, SoftCipher())
    private val key = stringPreferencesKey("settings_v1")
    @After fun back() { Notifier.private = false }
    private fun saved(raw: String): AppSettings = runBlocking { ds.edit { it[key] = raw }; store.settings.first() }

    @Test fun aDamagedChoiceIsTheDefaultAndTheLockStaysOn() = runBlocking {
        for (bad in listOf("\"\"", "\"|||\"", "\"Pink|Nope|None\"", "\"System\"", "7", "true", "null", "[]", "{}", "{\"mode\":\"Dark\"}", "[\"Light\"]", "\"\\u0000|\\n\"", "\"light|night gold|marble\"", "\"${"x".repeat(50_000)}\"")) {
            val s = saved("""{"appLock":true,"askedNotifications":true,"look":$bad,"attachNoted":["a"]}""")
            assertEquals(bad.take(40), AppSettings(appLock = true, askedNotifications = true, attachNoted = setOf("a")), s)
            assertEquals(bad.take(40), Look(), s.look)
            val lock = AppLock(store.settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), active = true)
            lock.known.first { it }; assertTrue(bad.take(40), lock.locked.value)
            // another setting is changed: the lock isn't lost with it
            store.updateSettings { it.copy(askedNotifications = false) }; assertTrue(store.settings.first().appLock)
        }
    }
    @Test fun whatIsKnownOfItIsKept() {
        assertEquals(Look(Look.Mode.Dark, Palettes.Laurel), saved("""{"look":"Dark|Laurel|Gone"}""").look)
        assertEquals(Look(Look.Mode.System, light = Palettes.Daylight), saved("""{"look":"Sepia|Gone|Daylight|more"}""").look)
    }
    /** 0.0.3: a look chosen in 0.0.2 reads as it was; one that this version doesn't know (a later version's) is the usual one, and the lock beside it stays on. */
    @Test fun aLookOfTheLastVersionAndOneOfALater() {
        for (d in listOf("Night Gold", "Obsidian", "Graphite", "Ember", "Aegean", "Laurel", "Amethyst")) saved("""{"appLock":true,"lockAfterS":30,"look":"Dark|$d|Marble"}""").let { assertEquals(d, it.look.dark.name); assertTrue(it.appLock); assertEquals(30, it.lockAfterS) }
        assertEquals(Palettes.Lilac, saved("""{"appLock":true,"look":"Dark|Lilac|Marble"}""").look.dark)
        saved("""{"appLock":true,"lockAfterS":30,"look":"Dark|Moonstone|Marble"}""").let { assertEquals(Look(Look.Mode.Dark), it.look); assertTrue(it.appLock); assertEquals(30, it.lockAfterS) }
    }
    /** A record nobody can read counts as locked, as before, and has the usual colours. */
    @Test fun unreadableSettingsStayLocked() { for (raw in listOf("{", "", "[]", """{"appLock":true,"look":"""")) saved(raw).let { assertTrue(raw, it.appLock); assertEquals(Look(), it.look) } }
    /** 1.9.3: the lenient reader took `"appLock":null` for its default, the lock off. It is unreadable: locked, at once, also after another setting changes. */
    @Test fun aLockThatIsntTrueOrFalseIsLocked() = runBlocking {
        for (raw in listOf("""{"appLock":null}""", """{"appLock":null,"lockAfterS":300}""", """{"appLock":"maybe","lockAfterS":300}""")) {
            saved(raw).let { assertTrue(raw, it.appLock); assertEquals(raw, 0, it.lockAfterS) }
            store.updateSettings { it.copy(askedNotifications = true) }
            store.settings.first().let { assertTrue(raw, it.appLock); assertEquals(raw, 0, it.lockAfterS); assertTrue(raw, it.askedNotifications) }
        }
    }
    /** 0.0.4: a value of the answer cards' switch that can't be read never opens the lock. */
    @Test fun aBadCardsSwitchLeavesTheLock() = runBlocking {
        saved("""{"appLock":true,"answerCards":"x"}""").let { assertTrue(it.appLock); assertFalse(it.answerCards) }
        saved("""{"appLock":null,"answerCards":true}""").let { assertTrue(it.appLock); assertTrue("the rest is kept", it.answerCards) }
        // 0.0.5: the same for suggestions. Never turned on by itself.
        saved("""{"appLock":true,"suggestNext":"x"}""").let { assertTrue(it.appLock); assertFalse(it.suggestNext) }
        saved("""{"appLock":true,"answerCards":true}""").let { assertTrue(it.answerCards); assertFalse("it has a switch of its own", it.suggestNext) }
    }
    /** Review: only the lock is taken as locked; the colours are kept through another setting's save. A string isn't true or false either. */
    @Test fun aBadLockKeepsTheRest() = runBlocking {
        saved("""{"appLock":null,"look":"Dark|Laurel"}""").let { assertTrue(it.appLock); assertEquals(0, it.lockAfterS); assertEquals(Look(Look.Mode.Dark, Palettes.Laurel), it.look) }
        store.updateSettings { it.copy(askedNotifications = true) }
        store.settings.first().let { assertTrue(it.appLock); assertEquals(Look(Look.Mode.Dark, Palettes.Laurel), it.look) }
        assertTrue(saved("""{"appLock":"false"}""").appLock)
    }
    /** The record as the last version wrote it, and as this one does. */
    @Test fun earlierSettingsAreReadAndChoicesComeBack() {
        saved("""{"appLock":true,"attachNoted":["a"]}""").let { assertTrue(it.appLock); assertEquals(Look(), it.look); assertEquals(setOf("a"), it.attachNoted) }
        for (m in Look.Mode.entries) for (d in Palettes.dark) for (l in Palettes.light) runBlocking { store.updateSettings { it.copy(look = Look(m, d, l)) }; assertEquals(Look(m, d, l), store.settings.first().look); assertTrue(store.settings.first().appLock) }
        runBlocking { assertTrue(ds.data.first()[key]!!, "\"look\":\"Dark|Lilac|Daylight\"" in ds.data.first()[key]!!) }
    }
}

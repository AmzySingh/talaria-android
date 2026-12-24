package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 1.12.0 (#195): every agent's saved answers read at once, for the Saved screen; what can't be read is said, never hidden or lost. */
class ShelfTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun close() { scope.cancel() }

    @Test fun eachAgentIsReadOnItsOwnAndSaysWhatCouldNotBeRead() = runBlocking {
        val cipher = SoftCipher()
        val store = AppStore(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "prefs.preferences_pb") }, cipher)
        for (id in listOf("whole", "part", "none")) store.upsertAgent(AgentConfig(id, id, "https://$id.example", 0), null)
        val dir = File(tmp.root, "pins"); val pins = PinStore(dir, cipher, store, scope)
        fun pin(text: String) = BoardPin(board = "Home", sessionId = "s", turn = "t", text = text, savedAtMs = 1)
        suspend fun fileOf(agent: String, text: String): File { val before = dir.listFiles().orEmpty().toSet(); pins.save(agent, pin(text)); return (dir.listFiles()!!.toSet() - before).single() }
        fileOf("whole", "one"); val part = fileOf("part", "two"); fileOf("none", "three").writeText("damaged")
        part.writeText(cipher.encrypt(cipher.decrypt(part.readText())!!.replaceFirst("[", "[{\"id\":\"later\"},")))
        val all = pins.watchAll(listOf("whole", "part", "none", "removed")).first()
        assertEquals(mapOf("whole" to (listOf("one") to false), "part" to (listOf("two") to true), "none" to (emptyList<String>() to true), "removed" to (emptyList<String>() to false)),
            all.mapValues { (_, s) -> s.pins.map { it.text } to s.damaged })
    }

    @Test fun theTitleIsTheFirstWordsWithoutMarks() {
        fun title(s: String) = app.talaria.ui.savedTitle(s)
        assertEquals("Port list for web-1", title("\n---\n## Port list for **web-1**\n\n22"))
        assertEquals("Restart nginx", title("> 1. Restart `nginx`\n2. Look")); assertEquals("Disk · Size", title("| Disk | Size |\n|---|---|"))
        assertEquals("df -h", title("```bash\ndf -h\n```")); assertEquals("-5 degrees", title("-5 degrees")); assertEquals("🎉", title("🎉"))
    }
}

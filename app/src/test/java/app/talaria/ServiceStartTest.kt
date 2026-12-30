package app.talaria

import app.talaria.notify.startsService
import app.talaria.run.RunUi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The service that keeps tasks followed starts when a send begins, also just after the app left the screen; never again and again after Android refused it. */
class ServiceStartTest {
    private val sending = listOf(RunUi(localId = "l", agentId = "a", sessionId = "s", userText = "go", startedAtMs = 0))

    /** A send held for undo goes out after Home was pressed: it is still tried (Android allows it for a few seconds). */
    @Test fun nothingAboutTheScreenStopsIt() = assertTrue(startsService(sending, keepAlive = false, refused = false))
    @Test fun notAgainAfterARefusal() = assertFalse(startsService(sending, keepAlive = false, refused = true))
    @Test fun notWhenItIsRunning() = assertFalse(startsService(sending, keepAlive = true, refused = false))
    @Test fun notForNothing() = assertFalse(startsService(emptyList(), keepAlive = false, refused = false))
}

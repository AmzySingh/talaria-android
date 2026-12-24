package app.talaria.notify

import org.junit.Assert.assertEquals
import org.junit.Test

/** #132: the rules for which notices are posted, quiet or not at all (§8.1). */
class NoticeRulesTest {
    private val min = 60_000L

    /** The defaults are what the app did before: every kind it posted is posted, at once and with sound; helpers weren't said. */
    @Test fun theDefaultsAreTheOldBehaviour() {
        val d = NotifyPrefs()
        for (k in listOf(NoticeKind.Ask, NoticeKind.Trouble, NoticeKind.Reply)) for (since in listOf(null, 0L, min, 10 * min))
            assertEquals("$k $since", Delivery.Post, delivery(k, "a", d, since))
        assertEquals(Delivery.Skip, delivery(NoticeKind.Helper, "a", d, null))
    }

    @Test fun aMutedAgentPostsNothingAtAll() {
        val p = NotifyPrefs(helpers = true, mutedAgents = setOf("gpu"))
        for (k in NoticeKind.values()) { assertEquals(k.name, Delivery.Skip, delivery(k, "gpu", p, null)); assertEquals(k.name, Delivery.Post, delivery(k, "home", p, null)) }
    }

    @Test fun eachKindHasItsOwnSwitchButTroubleIsAlwaysSaid() {
        assertEquals(Delivery.Skip, delivery(NoticeKind.Ask, "a", NotifyPrefs(asks = false), null))
        assertEquals(Delivery.Skip, delivery(NoticeKind.Reply, "a", NotifyPrefs(replies = false), null))
        assertEquals(Delivery.Post, delivery(NoticeKind.Helper, "a", NotifyPrefs(helpers = true), null))
        val allOff = NotifyPrefs(asks = false, replies = false, helpers = false)
        assertEquals(Delivery.Post, delivery(NoticeKind.Trouble, "a", allOff, null))
        assertEquals(Delivery.Post, delivery(NoticeKind.Reply, "a", NotifyPrefs(asks = false), null))
    }

    /** Quiet: replies and helpers within 5 minutes of leaving the app; asks and trouble never; not before the app was on screen. */
    @Test fun quietIsForRepliesAndHelpersInTheFirstFiveMinutesOnly() {
        val q = NotifyPrefs(helpers = true, quietAfterApp = true)
        for (k in listOf(NoticeKind.Reply, NoticeKind.Helper)) {
            assertEquals(Delivery.Quiet, delivery(k, "a", q, 0))
            assertEquals(Delivery.Quiet, delivery(k, "a", q, QUIET_MS - 1))
            assertEquals(Delivery.Post, delivery(k, "a", q, QUIET_MS))
            assertEquals("never on screen since the start", Delivery.Post, delivery(k, "a", q, null))
            assertEquals("a clock that went back", Delivery.Post, delivery(k, "a", q, -1))
            assertEquals("off", Delivery.Post, delivery(k, "a", q.copy(quietAfterApp = false), min))
        }
        for (k in listOf(NoticeKind.Ask, NoticeKind.Trouble)) assertEquals(k.name, Delivery.Post, delivery(k, "a", q, min))
        assertEquals(5 * min, QUIET_MS)
    }
}

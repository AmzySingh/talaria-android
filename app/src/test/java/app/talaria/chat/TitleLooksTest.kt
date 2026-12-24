package app.talaria.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #56: which look may set the chat's title. */
class TitleLooksTest {
    @Test fun aLookSetsIt() { val t = TitleLooks(); assertTrue(t.mayTake(t.begin())) }
    @Test fun anOlderLookAnsweringLateDoesnt() {
        val t = TitleLooks(); val a = t.begin(); val b = t.begin()
        assertTrue(t.mayTake(b)); assertFalse("older than one taken", t.mayTake(a))
    }
    /** A newer look started (still on its way, or lost): an older one answering doesn't set it. */
    @Test fun anOlderLookDoesntWhileANewerIsOnItsWayOrLost() {
        val t = TitleLooks(); val a = t.begin(); t.begin() // b: pending, or failed and never answered
        assertFalse(t.mayTake(a))
    }
    @Test fun aLookFromBeforeAnEditHereDoesnt() {
        val t = TitleLooks(); val a = t.begin(); t.edited()
        assertFalse(t.mayTake(a)); assertTrue("the next look does", t.mayTake(t.begin()))
    }
}

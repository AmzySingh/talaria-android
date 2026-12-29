package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading while a long reply grows: Jump to latest, a reply that stays at its start, and a reader who scrolled away. */
class LongReplyScrollTest : UiTest() {
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun type(t: String) = compose.onNodeWithTag("composer").performTextInput(t)
    private fun back() = compose.onNodeWithContentDescription("Back to chats").performClick()

    private fun longChat() = with(local) {
        newSession("Web server").also { s -> repeat(12) { i -> s.addMessage(msg("user", "Question $i")); s.addMessage(msg("assistant", "Answer $i. " + "More words to fill the screen. ".repeat(20))) } }
    }

    private fun scrollUp() {
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 200) }
        waitTag("jumpLatest")
    }

    /** A long chat with a long reply under way: eight parts in, and the reader left at its start. */
    private fun longReplyUnderWay(): FakeHermes.Run {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        return local.runs.values.single().also { run -> repeat(8) { i -> run.delta("Part $i of the reply. " + "More words about the setup. ".repeat(25) + "\n\n"); idle(300) } }
    }
    /** The rest of the reply, to its end: the end is in sight. */
    private fun followedToTheEnd(run: FakeHermes.Run) {
        repeat(3) { i -> run.delta("Later part $i. " + "Still more about it. ".repeat(25) + "\n\n"); idle(300) }
        run.delta("The very end."); waitFor("The very end."); idle(800)
        compose.onNodeWithText("The very end.", substring = true).assertIsDisplayed()
    }

    @Test fun jumpToLatestAppearsOnlyWhenScrolledUp() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        idle(300)
        assertTrue(!canReach("jumpLatest"))
        scrollUp()
        shot("19-jump-to-latest")
        compose.onNodeWithTag("jumpLatest").performClick()
        waitGone("jumpLatest")
        waitFor("Answer 11.")
    }

    @Test fun aTaskStartedElsewhereDoesNotMoveTheReader() {
        val s = longChat(); show(); openChat(); waitFor("Answer 11.")
        scrollUp()
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "from elsewhere", app.talaria.run.ModelChoice(null, null, null))
        until { local.runs.isNotEmpty() }
        local.latestRun().delta("A long reply arriving. ".repeat(40))
        idle(1500)
        assertTrue(canReach("jumpLatest") && !has("from elsewhere"))
    }

    @Test fun atTheBottomNewWorkStaysInView() {
        val s = longChat(); show(); openChat(); waitFor("Answer 11.")
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "from elsewhere", app.talaria.run.ModelChoice(null, null, null))
        waitFor("from elsewhere")
        assertTrue(!canReach("jumpLatest"))
    }

    /** #55: at the bottom, a long reply grows below your question instead of the screen following its end (§5.3). */
    @Test fun aLongReplyStaysAtItsStart() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Explain the whole setup"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        // in small pieces, as replies come: it outgrows the list by a few pixels at a time
        val parts = List(8) { i -> listOf("Part $i of the reply. ") + List(12) { "More words about the setup, piece $it. " } + "\n\n" }.flatten() + "The very end."
        parts.forEach { run.delta(it); idle(40) }
        waitFor("The very end."); idle(800)
        val question = compose.onNode(hasText("Explain the whole setup") and hasTestTag("userBubble"), useUnmergedTree = true)
        question.assertIsDisplayed()
        val listTop = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot.top
        val top = question.fetchSemanticsNode().boundsInRoot.top
        assertTrue("near the top: ${top - listTop}", top - listTop < 80f)
        compose.onNodeWithText("The very end.", substring = true).assertIsNotDisplayed()
        waitTag("jumpLatest")
        // and it stays there once the reply is finished
        run.finish(output = parts.joinToString("")); until { h.graph.runs.trackers.value.all { it.state.value.synced } }; idle(1500)
        // the finished reply takes the live one's place without moving what you read
        val after = compose.onNode(hasText("Explain the whole setup") and hasTestTag("userBubble"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("moved by ${after - top}", kotlin.math.abs(after - top) <= 4f)
        compose.onNodeWithText("The very end.", substring = true).assertIsNotDisplayed()
    }

    /** Once you've gone to its end ("Jump to latest"), the rest of that reply is followed as before. */
    @Test fun afterJumpingToTheEndTheReplyIsFollowed() {
        val run = longReplyUnderWay()
        waitTag("jumpLatest"); compose.onNodeWithTag("jumpLatest").performClick(); waitGone("jumpLatest"); idle(500)
        followedToTheEnd(run)
    }

    /** A reply already taller than the screen when you come to it is followed as before: its start is already out of view. */
    @Test fun aReplyAlreadyLongerThanTheScreenIsFollowed() {
        val run = longReplyUnderWay()
        // #83: left only once the reply is on screen. Under load the words can still be on their way; reopened, it would be drawn
        // short first and held at its start as it grew (§5.3: harmless, but not this case).
        waitFor("Part 7 of the reply")
        // reopened with the reply drawn in full
        back(); waitFor("Web server"); openChat(); waitFor("Part 7 of the reply"); idle(800)
        followedToTheEnd(run)
    }

    /** Scrolled down to its end by hand, the rest of the reply is followed too. */
    @Test fun scrollingDownToTheEndFollowsTheReply() {
        val run = longReplyUnderWay()
        waitTag("jumpLatest")
        repeat(6) { compose.onNodeWithTag("conversation").performTouchInput { swipeUp(durationMillis = 200) }; idle(300) }
        waitGone("jumpLatest"); idle(500)
        followedToTheEnd(run)
    }

    /** Scrolling up past a long reply that is still coming leaves you where you scrolled to. */
    @Test fun scrollingUpPastALongReplyStaysPut() {
        val run = longReplyUnderWay()
        waitTag("jumpLatest")
        repeat(4) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 200) }; idle(300) }
        until { has("Answer 1.") }; idle(800)
        val at = compose.onNodeWithText("Answer 1.", substring = true).fetchSemanticsNode().boundsInRoot.top
        run.delta("A little more."); idle(800)
        val after = compose.onNodeWithText("Answer 1.", substring = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("moved by ${after - at}", kotlin.math.abs(after - at) <= 4f)
    }

    /** A short reply is followed as before: nothing to keep in view, the end shows. */
    @Test fun aShortReplyIsFollowedToItsEnd() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        type("Quick one"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        local.runs.values.single().delta("Done, all fine."); waitFor("Done, all fine."); idle(800)
        compose.onNodeWithText("Done, all fine.", substring = true).assertIsDisplayed()
        assertTrue(!canReach("jumpLatest"))
    }

    @Test fun theOwnersSendJumpsDown() {
        longChat(); show(); openChat(); waitFor("Answer 11.")
        scrollUp()
        type("new question")
        compose.onNodeWithTag("send").performClick()
        waitFor("new question")
        waitGone("jumpLatest")
    }
}

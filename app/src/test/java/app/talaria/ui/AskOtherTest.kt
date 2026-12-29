package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.talaria.data.Drafts
import app.talaria.data.LocalProject
import app.talaria.data.ProjectChat
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config

/** KEEP-3 (#195): one sheet to ask another agent, from the picker and from More, in a chat and in a project. */
class AskOtherTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val office = FakeHermes(); private val lab = FakeHermes()
    private lateinit var nav: Navigator
    private val font = mutableFloatStateOf(1f)
    @After fun tearDown() { local.close(); office.close(); lab.close() }

    private fun settle(ms: Long = 300) { compose.mainClock.advanceTimeBy(800); val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end }; compose.waitForIdle() }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(t: String) { until { hasTag(t) }; compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).onLast().performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun words(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { it.text }
    private fun isOn(t: String) = compose.onNodeWithTag(t).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected)
    private fun prefilled(agent: String = "agent-1") = h.graph.drafts[Drafts.newChat(agent, prefilled = true)].text
    private fun sentNothing() = assertTrue(local.runs.isEmpty() && office.runs.isEmpty() && lab.runs.isEmpty())

    private fun show(vararg agents: Pair<String, FakeHermes> = arrayOf("Homelab" to local, "Office" to office)) {
        h = UiHarness(*agents); nav = Navigator(Screen.List)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font.floatValue)) { TalariaTheme { TalariaRoot(h.graph, nav) } } }
        until { h.graph.agents.value.size == agents.size }
    }
    private fun chat(title: String = "Web server", vararg rows: kotlinx.serialization.json.JsonObject): FakeHermes.Session {
        val s = local.newSession(title); rows.forEach { with(local) { s.addMessage(it) } }; return s
    }
    private fun q(t: String) = local.msg("user", t)
    private fun a(t: String) = local.msg("assistant", t)
    private fun open(title: String = "Web server", shown: String) { until { drawn(title) }; compose.onAllNodesWithText(title).onFirst().performClick(); until { drawn(shown) }; settle() }
    /** The one on the screen: a project keeps its other chat beside it while that one's box has the cursor. */
    private fun fromPicker(agent: String = "agent-1") {
        val all = compose.onAllNodesWithTag("picker"); val wide = compose.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().size.width
        all[all.fetchSemanticsNodes().indexOfFirst { it.positionInRoot.x >= 0 && it.positionInRoot.x < wide }].performClick(); press("askOther-$agent")
    }
    private fun fromMore() { press("answerMore"); press("secondOpinion") }

    // ---- the picker ----

    @Test fun thePickersWayShowsTheCleanedQuestionFirstAndSendsNothing() {
        chat(rows = arrayOf(q("Read @file:notes.txt and​ @diff"), a("It says hello.")))
        show(); open(shown = "It says hello."); fromPicker(); until { hasTag("opinionPreview") }
        assertEquals("Ask Office", words("opinionTitle"))
        assertEquals("Read ＠file:notes.txt and ＠diff", words("opinionPreview"))
        assertEquals(true, isOn("opinionQuestion")); assertEquals(false, isOn("opinionBoth"))
        assertEquals("nothing is in any box yet", "", prefilled()); assertFalse(drawn("Office is ready"))
        press("opinionBoth"); assertTrue(words("opinionPreview").let { "Their answer:\nIt says hello." in it && "＠file:notes.txt" in it })
        press("opinionQuestion"); press("opinionOpen"); until { drawn("Office is ready") }
        assertEquals("Read ＠file:notes.txt and ＠diff", prefilled()); sentNothing()
    }

    @Test fun fromMoreItOpensOnTheQuestionAndTheAnswer() {
        chat(rows = arrayOf(q("Is it up?"), a("Yes, since noon.")))
        show(); open(shown = "Yes, since noon."); fromMore(); until { hasTag("opinionPreview") }
        assertEquals(true, isOn("opinionBoth")); assertTrue(drawn("My question and Homelab’s answer, for a second opinion"))
        assertTrue("Yes, since noon." in words("opinionPreview"))
        assertFalse("not in a project", drawn("Goes to"))
        press("opinionQuestion"); assertEquals("Is it up?", words("opinionPreview"))
        press("opinionOpen"); until { drawn("Office is ready") }; assertEquals("Is it up?", prefilled()); sentNothing()
    }

    /** #223: words added to a task are no question of their own, and neither are the app's "continue" and Hermes's own rows. */
    @Test fun itIsTheQuestionAskedNeverMachineWords() {
        fun kind(t: String, k: String) = local.msg("user", t, buildJsonObject { put("display_kind", k) })
        chat("Added", q("Check the disks"), a("On it."), local.steerRow("Also check /var"), a("Both are fine."))
        chat("Helper", q("Count the files"), a("I sent a helper."), kind("[helper done] deleg_0a1b result", "async_delegation_complete"), a("There are 12."))
        chat("Machine", q("Restart nginx"), a("Done."), kind("Hermes went on by itself", "auto_continue"), a("Went on."), q("[System: Your last reply was empty.]"), a("Sorry."))
        chat("Continued", q("Update ten servers"), a("Half of them."), q(app.talaria.chat.ChatModel.CONTINUE), a("All ten are done."))
        show()
        for ((title, last, want) in listOf(Triple("Added", "Both are fine.", "Check the disks"), Triple("Helper", "There are 12.", "Count the files"), Triple("Machine", "Sorry.", "Restart nginx"), Triple("Continued", "All ten are done.", "Update ten servers"))) {
            open(title, last); fromPicker(); until { hasTag("opinionPreview") }
            assertEquals(title, want, words("opinionPreview"))
            press("opinionBoth"); assertTrue(title, "My question:\n$want\n" in words("opinionPreview"))
            compose.runOnUiThread { nav.reset(Screen.List) }; until { hasTag("newChat") }; settle()
        }
        open("Machine", "Sorry.")
        val more = compose.onAllNodes(hasTestTag("answerMore"), useUnmergedTree = true) // of the newest reply, the lowest one
        more[more.fetchSemanticsNodes().let { l -> l.indexOf(l.maxBy { it.positionInRoot.y }) }].performSemanticsAction(SemanticsActions.OnClick); until { hasTag("share") }; assertFalse("no opinion on what nobody asked", hasTag("secondOpinion"))
    }

    /** A quote of the first agent's reply is no message of the second one's. */
    @Test fun aQuoteGoesAsAQuoteNotAsHermessOwnMessage() {
        chat(rows = arrayOf(q("Is it up?"), a("Port 443 is open."), q(app.talaria.history.ReplyQuote.withQuote("Why that one?", "Port 443")), a("It is the usual one.")))
        show(); open(shown = "It is the usual one."); fromPicker(); until { hasTag("opinionPreview") }
        assertEquals("“Port 443”\n\nWhy that one?", words("opinionPreview"))
    }

    @Test fun aChatWithNoQuestionYetOpensAnEmptyNewChat() {
        chat(rows = arrayOf(a("Hello, I am ready.")))
        show(); open(shown = "Hello, I am ready."); fromPicker(); until { drawn("Office is ready") }
        assertFalse(hasTag("opinionPreview")); assertEquals("", prefilled()); sentNothing()
    }

    /** Not answered (here: out of reach, never sent): the question alone, with nothing to choose. */
    @Test fun aQuestionWithoutAWholeReplyGoesAlone() {
        chat(rows = arrayOf(q("Is it up?"), a("Yes."))); show(); open(shown = "Yes.")
        compose.onNodeWithTag("composer").performTextInput("And now?"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        fromPicker(); until { hasTag("opinionPreview") }
        assertEquals("And now?", words("opinionPreview")); assertFalse(hasTag("opinionBoth")); assertFalse(hasTag("opinionQuestion"))
        local.latestRun().finish()
    }

    // ---- which box ----

    /** What waited in that box is never lost, joined or moved without a word. */
    @Test fun whatWasInTheBoxIsKeptAndSaid() {
        chat(rows = arrayOf(q("Is it up?"), a("Yes."))); show(); open(shown = "Yes.")
        compose.runOnUiThread { h.graph.drafts.setText(Drafts.newChat("agent-1", prefilled = true), "Half a thought") }
        fromPicker(); press("opinionOpen"); until { drawn("Office is ready") }
        assertEquals("Is it up?", prefilled()); assertEquals("Half a thought", h.graph.drafts[Drafts.newChat("agent-1")].text)
        assertTrue(drawn("What was in this box now waits in your next new chat with Office."))
    }

    @Test fun whatItComesBelowInTheNextNewChatIsSaidToo() {
        chat(rows = arrayOf(q("Is it up?"), a("Yes."))); show(); open(shown = "Yes.")
        compose.runOnUiThread { h.graph.drafts.setText(Drafts.newChat("agent-1", prefilled = true), "Half a thought"); h.graph.drafts.setText(Drafts.newChat("agent-1"), "Draft A") }
        fromPicker(); press("opinionOpen"); until { drawn("Office is ready") }
        assertEquals("Is it up?", prefilled()); assertEquals("Draft A\n\nHalf a thought", h.graph.drafts[Drafts.newChat("agent-1")].text)
        assertTrue(drawn("What was in this box now waits in your next new chat with Office, below what was already there."))
    }

    @Test fun twoTapsPutItThereOnce() {
        val (s, o) = project(); compose.runOnUiThread { h.graph.drafts.setText(chatKey("agent-1", o.id), "Mine") }
        fromPicker(); until { hasTag("opinionOpen") }; twoTapsAtOnce(compose.onNodeWithTag("opinionOpen")); settle()
        assertEquals("Mine\n\nIs it up?", h.graph.drafts[chatKey("agent-1", o.id)].text); assertNotNull(s)
    }

    @Test fun ofThreeAgentsTheOnePickedIsShownAndCanBeChanged() {
        chat(rows = arrayOf(q("Is it up?"), a("Yes."))); show("Homelab" to local, "Office" to office, "Lab" to lab); open(shown = "Yes.")
        press("answerMore"); assertEquals("Ask another agent", words("secondOpinion")); press("secondOpinion"); until { hasTag("opinionTitle") }
        assertEquals("Ask another agent", words("opinionTitle"))
        compose.onNode(hasText("Office") and hasAnyAncestor(hasTestTag("opinionAgents"))).assertIsSelected()
        compose.onNode(hasText("Lab") and hasAnyAncestor(hasTestTag("opinionAgents"))).performSemanticsAction(SemanticsActions.OnClick); settle()
        press("opinionQuestion"); press("opinionOpen"); until { drawn("Lab is ready") }
        assertEquals("Is it up?", prefilled("agent-2")); assertEquals("", prefilled("agent-1")); sentNothing()
        // Asked again from the picker, for the other one: not what was picked before.
        compose.runOnUiThread { nav.pop() }; until { drawn("Yes.") }; settle(); fromPicker("agent-1"); until { hasTag("opinionTitle") }
        compose.onNode(hasText("Office") and hasAnyAncestor(hasTestTag("opinionAgents"))).assertIsSelected()
    }

    /** Behind the lock it is gone from the screen and does nothing; unlocked it is as it was. */
    @Test fun theAppLockHidesItAndNothingIsPlaced() {
        chat(rows = arrayOf(q("Is it up?"), a("Yes."))); show(); open(shown = "Yes."); fromPicker(); until { hasTag("opinionOpen") }
        val tap = compose.onNodeWithTag("opinionOpen").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true; tap() }; until { !hasTag("opinionPreview") }; settle()
        assertEquals("", prefilled())
        compose.runOnUiThread { h.graph.locked.value = false }; until { hasTag("opinionPreview") }; assertEquals("Is it up?", words("opinionPreview"))
    }

    // ---- in a project ----

    private fun project(third: Boolean = false): Pair<FakeHermes.Session, FakeHermes.Session> {
        val s = chat("Web server", q("Is it up?"), a("Yes, since noon."))
        val o = with(office) { newSession("Status page").also { it.addMessage(msg("user", "Draw it")); it.addMessage(msg("assistant", "Drawn.")) } }
        if (third) show("Homelab" to local, "Office" to office, "Lab" to lab) else show()
        h.write { saveProject(LocalProject("p1", "Website", listOf(ProjectChat("agent-0", s.id, "Web server"), ProjectChat("agent-1", o.id, "Status page")))) }
        until { drawn("Status page") }; compose.runOnUiThread { nav.push(Screen.Project("p1")) }
        until { hasTag("projectHeader") && drawn("Yes, since noon.") }; settle(); return s to o
    }

    @Test fun inAProjectItGoesToTheOtherChatBelowWhatIsThere() {
        val (_, o) = project(); val key = chatKey("agent-1", o.id)
        fromMore(); until { hasTag("opinionGoesTo") }
        assertTrue(drawn("Goes to")); assertTrue(drawn("Website project: “Status page”")); assertEquals("chosen by itself", true, isOn("opinionProjectChat")); assertEquals(false, isOn("opinionNewChat"))
        val shown = words("opinionPreview"); press("opinionOpen"); until { drawn("Drawn.") }
        assertEquals(shown, h.graph.drafts[key].text); assertFalse("nothing was there", drawn("Added below")); assertEquals("no third chat", "", prefilled())
        compose.onNodeWithTag("projectTab-0").performClick(); until { drawn("Yes, since noon.") }; settle()
        fromPicker(); press("opinionOpen"); until { drawn("Added below what was already in the box.") }
        assertEquals("$shown\n\nIs it up?", h.graph.drafts[key].text); sentNothing()
    }

    /** DEC-10: an answer begun there keeps that box until its question is closed: where the words are is said. */
    @Test fun behindABegunAnswerItIsSaidWhereItIs() {
        val (_, o) = project(); val key = chatKey("agent-1", o.id)
        compose.onNodeWithTag("projectTab-1").performClick(); until { drawn("Drawn.") }; settle()
        compose.onNodeWithTag("composer").performTextInput("Draw more"); compose.onNodeWithTag("send").performClick(); until { office.runs.isNotEmpty() }
        office.latestRun().clarify("q1", "Which colour?", listOf("blue")); until { drawn("Or type your own answer…") }; settle()
        compose.onNodeWithTag("composer").performTextInput("Gre"); settle()
        for ((words, box) in listOf("It's in the box, and shows once Office's question is answered." to "Is it up?", "Added below your other words there. They show once Office's question is answered." to "Is it up?\n\nIs it up?")) {
            compose.onNodeWithTag("projectTab-0").performClick(); until { drawn("Yes, since noon.") }; settle()
            fromPicker(); press("opinionOpen"); until { drawn(words) }
            assertEquals(box, h.graph.drafts[key].text); assertEquals("Gre", h.graph.drafts[key].answers.single().text); settle()
        }
        assertEquals("nothing more was sent", 1, office.runs.size)
    }

    @Test fun inAProjectANewChatCanBeChosen() {
        val (_, o) = project(); fromPicker(); press("opinionNewChat"); press("opinionOpen"); until { drawn("Office is ready") }
        assertEquals("Is it up?", prefilled()); assertEquals("", h.graph.drafts[chatKey("agent-1", o.id)].text); sentNothing()
    }

    /** The project has no chat with a third agent: only a new one, and nothing of it in the project's. */
    @Test fun anAgentOutsideTheProjectGetsANewChat() {
        val (_, o) = project(third = true); fromMore(); until { hasTag("opinionGoesTo") }
        compose.onNode(hasText("Lab") and hasAnyAncestor(hasTestTag("opinionAgents"))).performSemanticsAction(SemanticsActions.OnClick); settle()
        assertFalse(hasTag("opinionGoesTo")); press("opinionOpen"); until { drawn("Lab is ready") }
        assertTrue(prefilled("agent-2").isNotEmpty()); assertEquals("", h.graph.drafts[chatKey("agent-1", o.id)].text); sentNothing()
    }

    // ---- how it looks ----

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atTwiceTheTextOnASmallPhoneEverythingIsWithinReach() {
        font.floatValue = 2f
        val (_, o) = project(); fromMore(); until { hasTag("opinionGoesTo") }
        val wide = 320 * 2f
        for (t in listOf("opinionBoth", "opinionQuestion", "opinionPreview", "opinionWhere", "opinionNewChat", "opinionProjectChat", "opinionOpen")) {
            compose.onNodeWithTag(t, useUnmergedTree = true).performScrollTo(); compose.waitForIdle()
            val n = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode(); val b = n.boundsInRoot
            assertTrue("$t $b", b.height > 0 && b.left >= 0 && b.right <= wide + 1)
            if (t != "opinionPreview" && t != "opinionWhere") assertTrue("$t is 48 dp: ${n.size}", n.size.height >= 95)
        }
        assertEquals("", h.graph.drafts[chatKey("agent-1", o.id)].text)
    }
}

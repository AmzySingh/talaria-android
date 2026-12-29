package app.talaria.ui

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import app.talaria.AppGraph
import app.talaria.data.Drafts
import app.talaria.data.LocalProject
import app.talaria.data.ProjectChat
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.run.ModelChoice
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** Going from one screen to another: tasks, projects, notices, a pin's chat, and coming back after the phone closed the app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class BetweenScreensTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var nav: Navigator
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close(); other.close() }

    private val haiku = "anthropic/claude-haiku-5-5" // the agents' last-used model is claude-sonnet-5-5 (UiHarness)
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun settle(ms: Long = 400) { compose.mainClock.advanceTimeBy(800); compose.quiet(ms) }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun chat(f: FakeHermes, title: String, reply: String, model: String? = null) = with(f) { newSession(title).also { it.model = model; it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", reply)) } }
    private fun show(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local)) {
        h = UiHarness(*agents); nav = Navigator(Screen.List)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            TalariaTheme { TalariaRoot(h.graph, nav = nav) }
        }
        until { hasTag("newChat") }
    }
    private fun task(f: FakeHermes, agent: Int, s: FakeHermes.Session, text: String): FakeHermes.Run {
        val before = f.runs.size
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[agent], s.id, text, ModelChoice(null, null, null))) }
        until { f.runs.size > before && h.graph.runs.states.value.any { it.sessionId == s.id && it.runId != null } }
        return f.latestRun()
    }
    private fun idOf(s: FakeHermes.Session) = h.graph.runs.states.value.single { it.sessionId == s.id }.localId
    private fun pickerShows(model: String) = compose.onAllNodes(hasTestTag("picker") and hasText(model, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** IDEA-4 */
    @Test fun aPinsSourceChatKeepsItsOwnModel() {
        val pinned = chat(local, "Backup reference", "The blue drive.", model = haiku); chat(local, "Other", "Something else.")
        show(); until { has("Other") && has("Backup reference") }
        apart { h.graph.pins.save("agent-0", app.talaria.data.BoardPin(board = "Home", sessionId = pinned.id, turn = "t", text = "A saved answer", savedAtMs = System.currentTimeMillis())) }
        compose.onNodeWithText("Other").performClick(); until { has("Something else.") }; settle()
        assertTrue(pickerShows("claude-sonnet-5-5"))
        compose.openSavedAnswers(); until { has("Open its chat") }; settle()
        compose.onNodeWithText("Open its chat").performScrollTo().performClick()
        until { has("The blue drive.") }; settle()
        assertTrue("its own model", pickerShows("claude-haiku-5-5"))
        compose.onNodeWithTag("composer").performTextInput("And now?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        assertEquals(haiku, local.requests.last { it.method == "POST" && it.path == "/v1/runs" }.json()["model"].str())
    }

    /** IDEA-4: a pin mostly points at an old chat, which neither the list nor the phone holds: the agent's own record says its model. */
    @Test fun anOldPinsSourceChatGetsItsModelFromTheAgent() {
        val pinned = chat(local, "Backup reference", "The blue drive.", model = haiku).also { it.lastActive = 1_000.0 }
        repeat(40) { i -> chat(local, "Chat $i", "Reply $i.").lastActive = 2_000.0 + i }
        show(); until { has("Chat 39") }
        apart { h.graph.pins.save("agent-0", app.talaria.data.BoardPin(board = "Home", sessionId = pinned.id, turn = "t", text = "A saved answer", savedAtMs = System.currentTimeMillis())) }
        compose.onNodeWithText("Chat 39").performClick(); until { has("Reply 39.") }; settle()
        compose.openSavedAnswers(); until { has("Open its chat") }; settle()
        compose.onNodeWithText("Open its chat").performScrollTo().performClick()
        until { has("The blue drive.") }; settle()
        assertTrue("its own model", pickerShows("claude-haiku-5-5"))
    }

    /** AND-10 */
    @Test fun aNoticesChatIsNotUnderTheTasksSheet() {
        val s = chat(local, "Web server", "Hello."); show(); until { has("Web server") }
        h.graph.tasksRequest.value = Any(); until { hasTag("tasksTitle") }
        h.graph.openRequest.value = AppGraph.OpenRequest("agent-0", s.id)
        until { hasTag("composer") }; settle()
        assertFalse(hasTag("tasksTitle"))
        h.graph.tasksRequest.value = Any(); until { hasTag("tasksTitle") }
        h.graph.captureRequest.value = Any(); until { hasTag("captureNote") }; settle()
        assertFalse(hasTag("tasksTitle"))
        apart { h.graph.store.savePlaybook(app.talaria.chat.Playbook("pb1", "agent-0", "Slow service", listOf(app.talaria.chat.Playbook.Part("Why is "), app.talaria.chat.Playbook.Part("Plex", "Service", listOf("Plex", "Immich"))))) }
        h.graph.tasksRequest.value = Any(); until { hasTag("tasksTitle") }
        h.graph.playbookRequest.value = "pb1"; until { hasTag("playbook") }; settle()
        assertFalse(hasTag("tasksTitle"))
    }

    private lateinit var a: FakeHermes.Session
    private lateinit var b: FakeHermes.Session
    private fun project() {
        a = chat(local, "Storage check", "Two disks are full."); b = chat(other, "Drive quotes", "The quoted price is 400.")
        chat(local, "Web server", "Hello from the web server.")
        show("Homelab" to local, "AtomGPU" to other); until { has("Storage check") && has("Drive quotes") && has("Web server") }
        apart { h.graph.store.saveProject(LocalProject("p", "Replace the NAS", listOf(ProjectChat("agent-0", a.id, "Storage check"), ProjectChat("agent-1", b.id, "Drive quotes")))) }
        compose.runOnUiThread { nav.push(Screen.Projects); nav.push(Screen.Project("p")) }
        until { hasTag("projectHeader") && has("Two disks are full.") }; settle()
    }

    /** IDEA-6 */
    @Test fun theOtherTabsTaskOpensInTheProject() {
        project()
        task(other, 1, b, "order them").approval("a1", "order 4 drives", "Buy them.")
        until { hasTag("needsYou") }
        compose.onNodeWithTag("needsYou").performClick(); until { hasTag("tasksTitle") }; settle()
        press("task-${idOf(b)}"); until { hasTag("approvalCard") }; settle()
        assertTrue("still in the project", hasTag("projectHeader"))
        chosen(compose.onNodeWithTag("projectTab-1"), true)
        // and by hand back to the first tab: nothing pulls it back
        compose.onNodeWithTag("projectTab-0").performClick(); until { has("Two disks are full.") }; settle(800)
        chosen(compose.onNodeWithTag("projectTab-0"), true)
    }

    /** IDEA-6 */
    @Test fun anotherChatsTaskOpensOverTheProject() {
        project()
        val web = local.sessions.values.single { it.title == "Web server" }
        task(local, 0, web, "restart nginx").approval("a1", "systemctl restart nginx", "Restart it.")
        until { hasTag("needsYou") }
        compose.onNodeWithTag("needsYou").performClick(); until { hasTag("tasksTitle") }; settle()
        press("task-${idOf(web)}"); until { hasTag("approvalCard") }; settle()
        assertFalse(hasTag("projectHeader"))
        compose.runOnUiThread { backs.onBackPressed() }
        until { hasTag("projectHeader") }
    }

    /** IDEA-2 */
    @Test fun aWaitingTaskIsSaidAboveTheOtherScreens() {
        val s = chat(local, "Web server", "Hello."); show(); until { has("Web server") }
        val run = task(local, 0, s, "restart nginx")
        for (screen in listOf(Screen.Jobs("agent-0"), Screen.Settings, Screen.Agents, Screen.Collected())) {
            compose.runOnUiThread { nav.reset(Screen.List); nav.push(screen) }; settle()
            assertFalse("$screen: working is not said", has("1 working"))
        }
        run.approval("a1", "systemctl restart nginx", "Restart it.")
        until { has("1 needs you") }
        for (screen in listOf(Screen.Agents, Screen.AgentEdit("agent-0"), Screen.Collected(), Screen.Projects, Screen.Jobs("agent-0"), Screen.Settings)) {
            compose.runOnUiThread { nav.reset(Screen.List); nav.push(screen) }; settle()
            assertTrue("$screen", has("1 needs you"))
        }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        assertFalse("not over the lock", has("1 needs you"))
        compose.runOnUiThread { h.graph.lock.unlocked() }; until { has("1 needs you") }
        compose.onNodeWithText("1 needs you").assertIsDisplayed().performClick(); until { hasTag("tasksTitle") }; settle()
        press("task-${idOf(s)}"); until { hasTag("approvalCard") }
    }

    /** IDEA-2: the bar over Collected leads to the task and back, and what was being typed is still there. */
    @Test fun aNoteBeingTypedSurvivesTheBar() {
        val s = chat(local, "Web server", "Hello."); show(); until { has("Web server") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }
        compose.runOnUiThread { nav.push(Screen.Collected(capture = true)) }; until { hasTag("captureNote") }
        compose.onNodeWithTag("captureNote").performTextInput("half a thought")
        task(local, 0, s, "restart nginx").approval("a1", "systemctl restart nginx", "Restart it."); until { has("1 needs you") }; settle()
        compose.onNodeWithText("1 needs you").performClick(); until { hasTag("tasksTitle") }; settle()
        press("task-${idOf(s)}"); until { hasTag("approvalCard") }
        assertEquals("open once", 1, nav.stack.count { it is Screen.Chat })
        compose.runOnUiThread { backs.onBackPressed() }; until { hasTag("captureNote") }
        assertTrue(has("half a thought"))
    }

    /** AND-14 */
    @Test fun backOnTheLockScreenLeavesTheAppAndClosesNothing() {
        val s = chat(local, "Web server", "Hello.")
        val away = object : androidx.activity.ComponentActivity() { var times = 0; override fun moveTaskToBack(nonRoot: Boolean): Boolean { times++; return true } }
        h = UiHarness("Local" to local); nav = Navigator(Screen.List)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            CompositionLocalProvider(LocalActivity provides away) { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        }
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        compose.runOnUiThread { backs.onBackPressed() }; settle()
        assertEquals(1, away.times); assertEquals(2, nav.stack.size)
        compose.runOnUiThread { h.graph.lock.unlocked() }; settle()
        compose.runOnUiThread { backs.onBackPressed() }; until { hasTag("newChat") }
        assertEquals("unlocked, Back is Back", 1, away.times)
    }

    // ---- the phone closed the app, or built its screen again ----

    private class Camera : ActivityResultRegistry() {
        var launched: Pair<Int, Uri>? = null
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { if (input is Uri) launched = requestCode to input } // the app may ask for notifications too
    }
    private fun restorable(camera: Camera = Camera(), two: Boolean = false): StateRestorationTester {
        h = if (two) UiHarness("Local" to local, "Cloud" to other) else UiHarness("Local" to local); apart { h.graph.store.updateSettings { it.copy(attachNoted = setOf("agent-0")) } }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = camera }
        return StateRestorationTester(compose).also { r ->
            r.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TalariaTheme { TalariaRoot(h.graph, nav = androidx.compose.runtime.remember { Navigator(Screen.List).also { nav = it } }) } } }
            until { hasTag("newChat") }
        }
    }

    /** Android may close the app behind the phone's speech screen: an answer dictated there is still an answer, never the message. */
    @Test fun wordsSpokenForAQuestionAreItsAnswerAfterARestart() {
        var code = 0; val phone = object : ActivityResultRegistry() { override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { code = requestCode } }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = phone }
        val heard = mutableListOf<Pair<app.talaria.api.Prompt?, String>>(); var mic: (app.talaria.api.Prompt?) -> Unit = {}
        val there = androidx.compose.runtime.mutableStateOf(true); var drawn = 0
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
            val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder() // what is saved comes back, and nothing else
            if (there.value) saved.SaveableStateProvider("chat") {
                mic = app.talaria.ui.chat.rememberVoiceTyping({ p, said -> heard += p to said }, {})
                androidx.compose.runtime.DisposableEffect(Unit) { drawn++; onDispose { drawn-- } }
            }
        } }; until { drawn == 1 }
        fun speak(p: app.talaria.api.Prompt?, words: String) {
            compose.runOnUiThread { mic(p) }; there.value = false; until { drawn == 0 }; there.value = true; until { drawn == 1 }
            compose.runOnUiThread { phone.dispatchResult(code, android.app.Activity.RESULT_OK, android.content.Intent().putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS, arrayListOf(words))) }; compose.waitForIdle()
        }
        val question = app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Clarify, "q", 2, question = "Which port?")
        speak(question, "twenty two"); val (target, words) = heard.single()
        assertEquals("q" to 2, target?.let { it.id to it.generation })
        h = UiHarness("Local" to local); until { h.graph.agents.value.isNotEmpty() }
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(local.newSession("Web server").id))
        compose.runOnUiThread { m.addSpoken(target, words) }; assertEquals("twenty two", m.ownWords.answerText(question)); assertEquals("", m.draft)
        speak(null, "for the message"); assertEquals(null to "for the message", heard.last())
    }

    /** The words can be there before what was saved of the same answer is read: they are added to it, not kept beside it. */
    @Test fun wordsSpokenBeforeTheSavedAnswerIsReadAreAddedToIt() {
        val s = local.newSession("Web server"); val key = chatKey("agent-0", s.id); val read = kotlinx.coroutines.CompletableDeferred<Unit>()
        val before = UiHarness("Local" to local); before.write { setDrafts(mapOf(key to app.talaria.data.ChatDraft(answers = listOf(app.talaria.data.SavedAnswer("q", 2, "Port"))))) }
        h = UiHarness("Local" to local, restartOf = before, wrap = { ds -> object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by ds {
            override val data = kotlinx.coroutines.flow.flow { if (Throwable().stackTrace.any { it.methodName == "drafts" }) read.await(); ds.data.collect { emit(it) } } // only the drafts are slow to be read
        } })
        until { h.graph.agents.value.isNotEmpty() }; assertFalse(h.graph.drafts.loaded)
        val question = app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Clarify, "q", 2, question = "Which port?")
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        compose.runOnUiThread { app.talaria.ui.chat.spoken(h.graph, m, question, "twenty two") }; assertFalse(h.graph.drafts.loaded)
        read.complete(Unit); until { h.graph.drafts.loaded && h.graph.drafts[key].answers.any { "twenty two" in it.text } }
        assertEquals(listOf("Port twenty two"), h.graph.drafts[key].answers.map { it.text })
    }

    /** AND-6 */
    @Test fun theOpenChatOpensAgain() {
        val s = chat(local, "Web server", "Hello from the web server."); chat(local, "Other", "Something else.")
        val r = restorable(); until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle()
        r.emulateSavedInstanceStateRestore()
        until { hasTag("composer") && has("Hello from the web server.") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; settle()
        r.emulateSavedInstanceStateRestore(); until { hasTag("newChat") }; settle()
        assertFalse("from the list, the list", hasTag("composer"))
    }

    // ---- KEEP-1: another agent asked from a chat, and back ----

    private fun openWebServer(): FakeHermes.Session {
        val s = local.sessions.values.single { it.title == "Web server" }; until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle(); return s
    }
    private fun askCloud() { compose.onNodeWithTag("picker").performClick(); until { has("Ask Cloud instead") }; settle(); press("askOther-agent-1"); until { hasTag("opinionOpen") }; settle(); press("opinionOpen"); until { has("Cloud is ready") }; settle() }

    @Test fun anotherAgentAskedOpensOverTheChatWhichIsTheWayBack() {
        chat(local, "Web server", "Hello from the web server."); show("Local" to local, "Cloud" to other); val s = openWebServer()
        askCloud(); assertTrue(has("Return to “Web server”")); assertEquals(3, nav.stack.size); assertTrue("nothing sent", other.runs.isEmpty())
        compose.onNodeWithTag("returnTo").performClick(); until { has("Hello from the web server.") }; settle()
        assertTrue((nav.current as Screen.Chat).isFor("agent-0", s.id)); assertFalse(hasTag("returnTo"))
        askCloud(); compose.runOnUiThread { backs.onBackPressed() }; until { has("Hello from the web server.") }
        assertTrue("Back goes there too", (nav.current as Screen.Chat).isFor("agent-0", s.id)); assertEquals(2, nav.stack.size)
        compose.runOnUiThread { backs.onBackPressed() }; until { hasTag("newChat") }
    }

    @Test fun aSecondOpinionOpensOverTheChatToo() {
        chat(local, "Web server", "Hello from the web server."); show("Local" to local, "Cloud" to other); val s = openWebServer()
        compose.onNodeWithTag("answerMore").performClick(); until { hasTag("secondOpinion") }; settle(); press("secondOpinion"); until { hasTag("opinionOpen") }; press("opinionOpen")
        until { has("Cloud is ready") && has("Return to “Web server”") }
        compose.runOnUiThread { backs.onBackPressed() }; until { has("Hello from the web server.") }
        assertTrue((nav.current as Screen.Chat).isFor("agent-0", s.id))
    }

    /** Only one chat is kept under another: from a chat that was itself opened over one, it is the one just left. */
    @Test fun fromAChatOpenedOverAnotherTheOneJustLeftIsKept() {
        chat(local, "Web server", "Hello from the web server."); val o = chat(local, "Other", "Something else.")
        show("Local" to local, "Cloud" to other); openWebServer()
        task(local, 0, o, "go on").approval("a1", "ls", "List."); until { hasTag("needsYou") }
        compose.onNodeWithTag("needsYou").performClick(); until { hasTag("tasksTitle") }; settle(); press("task-${idOf(o)}"); until { hasTag("approvalCard") && has("Return to “Web server”") }; settle()
        askCloud(); assertTrue(has("Return to “Other”")); assertEquals("the list, Other and the new chat", 3, nav.stack.size)
        compose.onNodeWithTag("returnTo").performClick(); until { hasTag("approvalCard") }; assertEquals(2, nav.stack.size)
    }

    /** The phone closed the app meanwhile: the new chat is back, and the way back with it. */
    @Test fun theWayBackSurvivesTheAppBeingClosed() {
        chat(local, "Web server", "Hello from the web server."); val r = restorable(two = true); val s = openWebServer(); askCloud()
        r.emulateSavedInstanceStateRestore(); until { has("Cloud is ready") && has("Return to “Web server”") }; settle()
        assertEquals(3, nav.stack.size); assertEquals("its text is still in the box", "hi", h.graph.drafts[Drafts.newChat("agent-1", prefilled = true)].text)
        compose.onNodeWithTag("returnTo").performClick(); until { has("Hello from the web server.") }; settle()
        assertTrue((nav.current as Screen.Chat).isFor("agent-0", s.id)); assertEquals(2, nav.stack.size)
    }

    /** AND-6: a chat behind the lock is not loaded or marked read until it is unlocked, as with a notice. */
    @Test fun theOpenChatOpensAgainOnlyOnceUnlocked() {
        val s = chat(local, "Web server", "Hello from the web server.")
        val r = restorable(); until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        fun loads() = local.requests.count { "/messages" in it.path }
        val before = loads()
        r.emulateSavedInstanceStateRestore(); settle(800)
        r.emulateSavedInstanceStateRestore(); settle(800) // closed again before it was unlocked
        assertEquals("nothing is loaded behind the lock", before, loads())
        val key = chatKey("agent-0", s.id); apart { h.graph.store.setUnread(key, true) }; settle()
        assertTrue("still unread", unread(key))
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { hasTag("composer") && has("Hello from the web server.") }; until { !unread(key) }
    }
    private fun unread(key: String) = key in apart { h.graph.store.unread.first() }

    private fun model() = nav.modelFor(nav.current as Screen.Chat) { error("not open") }
    private fun sentModel(): String? { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput("And now?"); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }
        return local.requests.last { it.method == "POST" && it.path == "/v1/runs" }.json()["model"].str() }

    /** AND-6: the chat that comes back goes on with its own model: one older than what the phone keeps of the list. */
    @Test fun anOldChatComesBackWithItsOwnModel() {
        val s = chat(local, "Backup reference", "The blue drive.", model = haiku).also { it.lastActive = 1_000.0 }
        repeat(35) { i -> chat(local, "Chat $i", "Reply $i.").lastActive = 2_000.0 + i }
        val r = restorable(); until { has("Chat 34") }
        for (i in listOf(28, 36)) until(20_000) { runCatching { compose.onNodeWithTag("chatList").performScrollToIndex(i) }.isSuccess }; settle()
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("The blue drive.") }; settle()
        assertTrue(pickerShows("claude-haiku-5-5"))
        r.emulateSavedInstanceStateRestore(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").assertExists(); assertEquals(haiku, model().choice.model); settle()
        assertEquals(haiku, sentModel())
    }

    /** AND-6: a model just chosen, in a chat and in a new one that has no message yet; the effort too. */
    @Test fun aModelJustChosenComesBack() {
        val s = chat(local, "Web server", "Hello from the web server.", model = haiku); val opus = "anthropic/claude-opus-5-5"
        val r = restorable(); until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
        compose.runOnUiThread { model().pickModel(opus, "openrouter"); model().pickEffort("high") }; settle()
        r.emulateSavedInstanceStateRestore(); until { hasTag("composer") }; settle()
        assertEquals(ModelChoice(opus, "openrouter", "high"), model().choice)
        compose.runOnUiThread { nav.reset(Screen.List) }; until { hasTag("row-${s.id}") }; settle()
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle()
        compose.runOnUiThread { model().pickModel(opus, "openrouter") }
        r.emulateSavedInstanceStateRestore(); until { has("Hello from the web server.") }; settle()
        assertEquals(opus, model().choice.model); assertEquals(opus, sentModel())
    }

    /** #159: what a version without Fast saved, with the chat under it, still opens. */
    @Test fun whatAnOlderVersionSavedStillOpens() {
        val o = Reopen.Saver.restore(listOf("a", "s", 1L, false, haiku, "p", "high", "a", null, 2L, true, haiku, "q", null))!!.waiting!!
        assertEquals(ModelChoice(haiku, "p", "high"), o.choice); assertEquals(2L, o.under!!.nonce); assertEquals(ModelChoice(haiku, "q", null), o.under!!.choice); assertTrue(o.picked && o.under!!.picked)
        // 0.0.1: with Fast, without who chose the model; alone and with a chat under it.
        val one = listOf("a", null, 1L, false, haiku, "p", "high", true); val under = listOf("b", "s", 2L, true, null, null, null, false)
        for (l in listOf(one, one + under)) Reopen.Saver.restore(l)!!.waiting!!.let { assertEquals(ModelChoice(haiku, "p", "high", fast = true), it.choice); assertTrue(it.picked); assertEquals(if (l.size == 8) null else "s", it.under?.sessionId) }
        // 0.0.8: nine, picked is picked, as it was; and a chat whose model it didn't know.
        val eight = one + true; val below = under + false
        for (l in listOf(eight, eight + below)) Reopen.Saver.restore(l)!!.waiting!!.let { assertEquals(ModelChoice(haiku, "p", "high", fast = true), it.choice); assertTrue(it.picked); assertFalse(it.unanswered); assertEquals(if (l.size == 9) null else "s", it.under?.sessionId); assertTrue(it.under?.let { u -> !u.unanswered && !u.picked && u.choice == null } != false) }
    }
    /** What this version saves comes back as it was, alone and with a chat under it, whichever of the two waits for an answer; and 0.0.8 can read it: nine values a chat, and no model where it isn't known. */
    @Test fun whatIsSavedComesBackAsItWas() {
        val c = ModelChoice(haiku, "p", "high", fast = true)
        for (u in listOf(false, true)) for (under in listOf(null, OpenChat("b", "s", 2L, true, if (u) c else null, picked = false, unanswered = !u))) {
            val l = with(Reopen.Saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(Reopen(OpenChat("a", "t", 1L, false, if (u) null else c, under, unanswered = u))) } as List<*>; val o = Reopen.Saver.restore(l)!!.waiting!!
            assertEquals(if (under == null) 9 else 18, l.size); assertEquals(if (u) null else haiku, l[4])
            fun same(want: OpenChat, got: OpenChat) = assertEquals(listOf(want.agentId, want.sessionId, want.nonce, want.prefilled, want.choice, want.picked, want.unanswered), listOf(got.agentId, got.sessionId, got.nonce, got.prefilled, got.choice, got.picked, got.unanswered))
            same(OpenChat("a", "t", 1L, false, if (u) null else c, unanswered = u), o); if (under == null) assertEquals(null, o.under) else same(under, o.under!!)
        }
    }
    /** 0.0.8's own reader and writer, both ways, alone and with a chat under it: nothing crashes, and it never gets a model that may have been refused. */
    @Test fun whatIsSavedAnd008() {
        fun flat(c: OpenChat): List<Any?> = listOf(c.agentId, c.sessionId, c.nonce, c.prefilled, c.choice?.model, c.choice?.provider, c.choice?.effort, c.choice?.fast == true, c.picked)
        fun open(l: List<Any?>, under: OpenChat?) = OpenChat(l[0] as String, l[1] as String?, l[2] as Long, l[3] as Boolean, (l[4] as String?)?.let { ModelChoice(it, l[5] as String?, l[6] as String?, l.getOrNull(7) == true) }, under, l.getOrNull(8) != false)
        fun restore(l: List<Any?>): OpenChat { val kept = if (l.size % 7 == 0) 7 else if (l.size % 8 == 0) 8 else 9; return open(l.take(kept), if (l.size > kept) open(l.drop(kept), null) else null) }
        val x = ModelChoice(haiku, "p", "high", fast = true); val all = listOf(OpenChat("a", "s", 1, unanswered = true), OpenChat("a", "s", 1, choice = x), OpenChat("a", "s", 1, picked = false), OpenChat("a", null, 1, true, x, picked = false))
        for (o in all) for (u in all + null) {
            val c = OpenChat(o.agentId, o.sessionId, o.nonce, o.prefilled, o.choice, u, o.picked, o.unanswered); val r = restore((with(Reopen.Saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(Reopen(c)) } as List<*>))
            assertEquals(listOf(o.choice, o.picked, u?.choice, u?.picked), listOf(r.choice, r.picked, r.under?.choice, r.under?.picked))
            val n = Reopen.Saver.restore(flat(c) + u?.let { flat(it) }.orEmpty())!!.waiting!!; assertEquals(listOf(o.choice, o.picked, false, u?.choice, u?.picked, u?.let { false }), listOf(n.choice, n.picked, n.unanswered, n.under?.choice, n.under?.picked, n.under?.unanswered))
        }
    }
    /** The phone closes the app while the agent still thinks about a model just picked, and it is refused: the chat comes back, and goes on, with its own. */
    @Test fun aModelRefusedWhileTheAppWasClosedIsNotTheChats() {
        val s = chat(local, "Web server", "Hello from the web server.", model = haiku); val opus = "anthropic/claude-opus-5-5"; val held = java.util.concurrent.CountDownLatch(1)
        try {
            val r = restorable(); openWebServer(); local.onLock = { held.await(20, java.util.concurrent.TimeUnit.SECONDS); false }; compose.runOnUiThread { model().pickModel(opus, "openrouter") }
            fun asked() = local.requests.count { it.method == "POST" && it.path.endsWith("/model") }
            until { asked() == 1 }
            val next = UiHarness("Local" to local, restartOf = h); until { next.graph.agents.value.size == 1 }; local.onLock = { it != opus }; h = next
            r.emulateSavedInstanceStateRestore(); until { hasTag("composer") && has("Hello from the web server.") }; until { model().choiceKnown }; settle()
            assertEquals("not asked again", 1, asked()); assertTrue(pickerShows("claude-haiku-5-5")); assertEquals(haiku, model().choice.model); assertEquals(haiku, s.model); assertEquals(haiku, sentModel())
        } finally { held.countDown() }
    }

    /** Two first messages failed, each with its own model: after the phone built the app again the one tried again still goes with its own, not with the other's that the bar shows. */
    @Test fun ofTwoFailedFirstMessagesEachKeepsItsModelWhenTheAppComesBack() {
        val opus = "anthropic/claude-opus-5-5"; val r = restorable()
        fun fails(text: String, model: String, level: String, n: Int) {
            compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; until { h.graph.models.options.value["agent-0"] != null }; compose.runOnUiThread { model().pickModel(model, "openrouter"); model().pickEffort(level) }
            local.refuseAll = 401; compose.runOnUiThread { model().draft = text; model().send() }; until(20_000) { h.graph.runs.trackers.value.let { l -> l.size == n && l.all { it.state.value.sendFailed } } }; local.refuseAll = null; settle(); compose.runOnUiThread { nav.reset(Screen.List) }; until { hasTag("newChat") }; settle()
        }
        fails("one", haiku, "high", 1); fails("two", opus, "low", 2)
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; settle(); assertEquals("the last one's", listOf(opus, "low"), model().choice.let { listOf(it.model, it.effort) })
        r.emulateSavedInstanceStateRestore(); until { hasTag("composer") }; settle(); assertEquals(listOf(opus, "low"), model().choice.let { listOf(it.model, it.effort) })
        compose.runOnUiThread { model().retrySend(h.graph.runs.trackers.value.first { it.state.value.userText == "one" }) }; until(15_000) { local.runs.isNotEmpty() }
        val b = local.requests.last { it.method == "POST" && it.path == "/v1/runs" }.json(); assertEquals("one", local.latestRun().input); assertEquals(haiku, b["model"].str()); assertTrue(b["model_options"].toString(), "\"high\"" in b["model_options"].toString())
        settle(); assertEquals("the bar", listOf(haiku, "high"), model().choice.let { listOf(it.model, it.effort) })
    }

    /** #159: Fast chosen in a new chat that has no message yet. */
    @Test fun fastJustChosenComesBack() {
        local.fastModels = setOf(haiku); val r = restorable(); until { hasTag("newChat") }
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; until { h.graph.models.options.value["agent-0"] != null }
        compose.runOnUiThread { model().pickModel(haiku, "openrouter"); model().pickFast(true) }; settle()
        r.emulateSavedInstanceStateRestore(); until { hasTag("composer") }; settle()
        assertEquals(ModelChoice(haiku, "openrouter", null, fast = true), model().choice)
    }

    /** AND-6: what was tapped before the unlock wins: the old chat isn't opened first, so it stays unread. */
    @Test fun aNoticeTappedBeforeTheUnlockWins() {
        val s = chat(local, "Web server", "Hello from the web server."); val o = chat(local, "Other", "Something else."); val key = chatKey("agent-0", s.id)
        val asks = listOf<() -> Unit>({ h.graph.openRequest.value = AppGraph.OpenRequest("agent-0", o.id) }, { h.graph.shared.value = app.talaria.SharedText("words") }, { h.graph.tasksRequest.value = Any() })
        val shows = listOf<() -> Boolean>({ has("Something else.") }, { hasTag("shareSheet") }, { hasTag("tasksTitle") })
        val r = restorable()
        fun loads() = local.requests.count { "/api/sessions/${s.id}" in it.path }
        for (i in asks.indices) {
            compose.runOnUiThread { nav.reset(Screen.List); nav.push(Screen.Chat("agent-0", app.talaria.api.SessionDto(s.id))) }; until { has("Hello from the web server.") }; settle()
            compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
            r.emulateSavedInstanceStateRestore(); settle(800) // the list is read behind the lock, so the chat could open at once
            apart { h.graph.store.setUnread(key, true) }; val before = loads()
            compose.runOnUiThread { asks[i]() }; settle()
            compose.runOnUiThread { h.graph.lock.unlocked() }; until { shows[i]() }; settle(800)
            assertEquals("$i: not opened", before, loads()); assertTrue("$i: still unread", unread(key))
            compose.runOnUiThread { h.graph.shared.value = null }
        }
    }

    /** AND-6: the Capture tile isn't another chat: Collected opens, and Back leads to the chat, which is only then opened. */
    @Test fun theCaptureTileOpensOverTheChatThatComesBack() {
        val s = chat(local, "Web server", "Hello from the web server.")
        val r = restorable(); until { hasTag("row-${s.id}") }
        for (locked in listOf(true, false)) {
            compose.runOnUiThread { nav.reset(Screen.List); nav.push(Screen.Chat("agent-0", app.talaria.api.SessionDto(s.id))) }; until { has("Hello from the web server.") }; settle()
            if (locked) compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }
            settle()
            r.emulateSavedInstanceStateRestore()
            compose.runOnUiThread { h.graph.captureRequest.value = Any(); if (locked) h.graph.lock.unlocked() }
            until { hasTag("captureNote") }; settle(800)
            assertEquals("$locked", listOf(true, true), nav.stack.drop(1).map { (it as? Screen.Chat)?.isFor("agent-0", s.id) ?: (it is Screen.Collected) })
            compose.runOnUiThread { nav.pop() }; until { hasTag("composer") && has("Hello from the web server.") }
        }
    }

    /** AND-6: only a chat whose agent is still here. */
    @Test fun aRemovedAgentsChatIsNotOpenedAgain() {
        val s = chat(local, "Web server", "Hello from the web server.")
        val r = restorable(); until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        r.emulateSavedInstanceStateRestore(); settle()
        assertTrue(apart { h.graph.removeAgent("agent-0") })
        compose.runOnUiThread { h.graph.lock.unlocked() }; settle(800)
        assertFalse(hasTag("composer"))
    }

    private fun picture(): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    /** FileProvider keeps the folders it was first set up with, for the whole JVM: each test has its own (another test's are gone). */
    private fun freshFileProvider() = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
    private fun shoot(camera: Camera): Pair<Int, File> {
        camera.launched = null
        compose.onNode(hasContentDescription("Attach")).performClick(); until { has("Camera") }; settle()
        compose.onNodeWithText("Camera").performSemanticsAction(SemanticsActions.OnClick); settle()
        val (rc, uri) = camera.launched ?: error("the camera wasn't asked")
        return rc to File(File(h.context.cacheDir, "camera"), uri.lastPathSegment!!).also { it.writeBytes(picture()) }
    }

    /** SEND-3: the chat's own box gets it, also when the app is locked as the camera answers. */
    @Test fun aPhotoTakenWhileThePhoneClosedTheAppStillReachesItsChat() {
        freshFileProvider()
        val s = chat(local, "Web server", "Hello from the web server."); val camera = Camera()
        val r = restorable(camera); until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle()
        val (rc, f) = shoot(camera)
        r.emulateSavedInstanceStateRestore()
        compose.runOnUiThread { camera.dispatchResult(rc, Activity.RESULT_OK, null) }
        val key = chatKey("agent-0", s.id)
        until { h.graph.drafts[key].files.size == 1 }; until { !f.exists() }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = false }
        val (rc2, f2) = shoot(camera)
        compose.runOnUiThread { h.graph.locked.value = true }; settle()
        r.emulateSavedInstanceStateRestore()
        compose.runOnUiThread { camera.dispatchResult(rc2, Activity.RESULT_OK, null) }; settle()
        assertTrue("it waits for the unlock", f2.exists())
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { h.graph.drafts[key].files.size == 2 }; until { !f2.exists() }
        assertTrue("nothing is sent", local.runs.isEmpty())
    }

    /** SEND-3: the notice tapped before the unlock is this very chat's: the photo on its way still finds it. */
    @Test fun aNoticeOfTheSameChatKeepsItsPhoto() {
        freshFileProvider()
        val s = chat(local, "Web server", "Hello from the web server."); val camera = Camera()
        val r = restorable(camera); until { hasTag("row-${s.id}") }
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Hello from the web server.") }; settle()
        val (rc, f) = shoot(camera)
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        r.emulateSavedInstanceStateRestore(); settle()
        compose.runOnUiThread { camera.dispatchResult(rc, Activity.RESULT_OK, null); h.graph.openRequest.value = AppGraph.OpenRequest("agent-0", s.id) }; settle()
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { h.graph.drafts[chatKey("agent-0", s.id)].files.size == 1 }; until { !f.exists() }
        assertEquals("open once", 1, nav.stack.count { it is Screen.Chat }); assertEquals(null, h.graph.openRequest.value)
    }

    /** SEND-3: a new chat with ready-made words comes back with them, and its photo doesn't join another draft. */
    @Test fun aNewChatWithReadyMadeWordsComesBackWithThem() {
        freshFileProvider()
        chat(local, "Web server", "Hello from the web server."); val camera = Camera(); val r = restorable(camera)
        compose.runOnUiThread { h.graph.drafts.setText(Drafts.newChat("agent-0"), "words one"); nav.push(Screen.Chat("agent-0", null, prefill = "the question")) }
        until { hasTag("composer") && has("the question") }; settle()
        val (rc, f) = shoot(camera)
        r.emulateSavedInstanceStateRestore()
        compose.runOnUiThread { camera.dispatchResult(rc, Activity.RESULT_OK, null) }
        until { !f.exists() }; until { hasTag("composer") }; settle()
        val asked = h.graph.drafts[Drafts.newChat("agent-0", prefilled = true)]
        assertEquals("the question", asked.text); assertEquals(1, asked.files.size); assertTrue(has("the question"))
        assertEquals("words one", h.graph.drafts[Drafts.newChat("agent-0")].text); assertTrue(h.graph.drafts[Drafts.newChat("agent-0")].files.isEmpty())
    }
}

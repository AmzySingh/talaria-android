package app.talaria.ui

import android.app.Notification
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.attach.Attached
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.history.ReplyQuote
import app.talaria.notify.Notifier
import app.talaria.run.ModelChoice
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.TestHost
import app.talaria.run.Timing
import app.talaria.run.Why
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.chat.Fix
import app.talaria.ui.chat.errorWords
import app.talaria.ui.chat.fixFor
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * #181: concurrent context compression gets its own calm handling — quiet automatic retry with Cancel,
 * then a clean "Send again" fallback (never "New chat with this", never redundant raw text).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class CompressingRetryTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness

    @After fun tearDown() {
        Notifier.private = false
        T.palette = Palettes.NightGold
        local.close()
    }

    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun jpg(): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()
    private fun awaitChatLoaded(sid: String, harness: UiHarness = h) {
        until(10_000) {
            hasTag("composer") &&
                (harness.graph.runs.shownBy(chatKey("agent-0", sid)).firstOrNull() as? app.talaria.chat.ChatModel)
                    ?.let { !it.refreshing && !it.loadingFirst } == true
        }
        idle()
    }

    private fun posts() = local.requests("POST", "/v1/runs")
    private fun defer(run: FakeHermes.Run) = run.finish(
        status = "failed",
        output = COMPRESSING_MSG,
        usage = null,
        error = null,
        transcript = emptyList(),
        partial = true,
    )

    // ---- timing defaults & card rendering ----

    @Test fun defaultBackoffCoversSixRetriesAround150Seconds() {
        val schedule = Timing().compressRetryMs
        assertEquals(listOf(10_000L, 15_000L, 20_000L, 30_000L, 30_000L, 45_000L), schedule)
        assertEquals(6, schedule.size)
        assertEquals(150_000L, schedule.sum())
    }

    @Test fun compressingCardHidesRawTextAndUsesSendAgainEvenWithPictures() {
        var clicked: Fix? = null
        compose.setContent {
            TalariaTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ErrorCard(RunError.Failed(COMPRESSING_MSG, Why.Compressing, retried = false), "Local", pictures = true) { clicked = it }
                    ErrorCard(RunError.Failed(COMPRESSING_MSG, Why.Compressing, retried = true), "Local", pictures = true) {}
                    ErrorCard(RunError.Compressing(System.currentTimeMillis() + 10_000L), "Local", pictures = true) {}
                }
            }
        }
        assertTrue(has("Shortening this chat."))
        assertTrue(has("Still shortening this chat."))
        assertTrue(has("Wait a moment, then send again."))
        assertTrue(has("Shortening this chat — retrying in a moment…"))
        assertFalse("raw Hermes output must not be duplicated", hasTag("errorSaid"))
        assertFalse("never New chat with this even with pictures", has("New chat with this"))
        assertFalse("never picture blame copy", has("It may be the picture"))
        assertEquals(Fix.SendAgain, fixFor(RunError.Failed(COMPRESSING_MSG, Why.Compressing)))
        assertEquals(Fix.Cancel, fixFor(RunError.Compressing(System.currentTimeMillis() + 10_000L)))

        // TalkBack label & >= 48 dp touch target on Cancel
        val cancelBounds = compose.onNodeWithContentDescription("Cancel automatic retry").getBoundsInRoot()
        assertTrue("Cancel >= 48 dp tall: $cancelBounds", (cancelBounds.bottom - cancelBounds.top).value >= 47.5f)
        assertTrue("Cancel >= 48 dp wide: $cancelBounds", (cancelBounds.right - cancelBounds.left).value >= 47.5f)

        compose.onAllNodes(hasText("Send again"))[0].performClick()
        assertEquals(Fix.SendAgain, clicked)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun compressingCardsFitNarrowHugeTextAndReducedMotion() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        android.provider.Settings.Global.putFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            compose.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 2.0f)) {
                    TalariaTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            ErrorCard(RunError.Compressing(System.currentTimeMillis() + 10_000L), "AtomGPU") {}
                            ErrorCard(RunError.Failed(COMPRESSING_MSG, Why.Compressing, retried = true), "AtomGPU") {}
                        }
                    }
                }
            }
            for (tag in listOf("cancelRetry", "fix")) {
                val b = compose.onNodeWithTag(tag).performScrollTo().getBoundsInRoot()
                assertTrue("$tag bounds $b", b.left.value >= 0f && b.right.value <= 320.5f && (b.bottom - b.top).value >= 47.5f)
            }
        } finally {
            android.provider.Settings.Global.putFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    // ---- auto-retry lifecycle ----

    @Test fun autoRetriesWithFreshKeyAndPreservesAttachmentsQuoteModelAndEffort() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(40L, 40L, 40L, 40L, 40L, 40L),
        )
        val s = local.newSession("Work")
        h = UiHarness("Local" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        val agent = h.graph.agents.value.single()
        val pic = h.graph.attached.put("snap.png", Attached.Kind.Picture, jpg())
        val quotedText = ReplyQuote.withQuote("Check the error log", "Earlier reply snippet")
        val choice = ModelChoice("anthropic/claude-haiku-5-5", "openrouter", "high")

        val attempt = AtomicInteger(0)
        local.onRunStarted = { run ->
            Thread {
                val n = attempt.incrementAndGet()
                if (n <= 2) defer(run)
                else {
                    run.delta("All clear.")
                    run.finish(output = "All clear.", transcript = listOf(local.msg("assistant", "All clear.")))
                }
            }.start()
        }

        val tracker = h.graph.runs.prepare(agent, s.id, quotedText, choice, listOf(pic))
        h.graph.runs.begin(tracker)

        until(10_000) { tracker.state.value.synced }
        val done = tracker.state.value
        assertEquals(RunPhase.Done, done.phase)
        assertEquals("All clear.", done.finalText)
        assertEquals(null, done.error)

        val reqs = posts()
        assertEquals(3, reqs.size)
        val keys = reqs.mapNotNull { it.header("idempotency-key") }
        assertEquals("each retry uses a fresh idempotency key", 3, keys.toSet().size)

        // Every attempt preserved the exact text/quote, picture attachment, model, provider, effort, and session.
        for (req in reqs) {
            val body = req.json()
            assertEquals(s.id, body["session_id"].str())
            assertEquals("anthropic/claude-haiku-5-5", body["model"].str())
            assertEquals("openrouter", body["provider"].str())
            assertTrue("effort preserved: $body", "high" in body.toString())
            assertTrue("quote and text preserved: $body", "Check the error log" in body.toString() && "Earlier reply snippet" in body.toString())
        }
        assertEquals("all 3 runs carried the picture", 3, local.runs.values.count { it.pictures.size == 1 })
    }

    /** #223: words an earlier, failed task left with Hermes weren't added to this one: it still tries again by itself, and has them. */
    @Test fun wordsLeftFromAnEarlierTaskDontStopTheRetry() {
        val s = local.newSession("Work")
        h = UiHarness("Local" to local, timing = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), compressRetryMs = listOf(40L, 40L)))
        until { h.graph.agents.value.isNotEmpty() }
        val chat = chatKey("agent-0", s.id)
        runBlocking { h.graph.added.change(chat) { listOf(app.talaria.history.AddedWords("w", "Also check /var", System.currentTimeMillis() - 5_000, "earlier", state = app.talaria.history.AddedWords.State.Left, over = false)) } }
        val attempt = AtomicInteger(0)
        local.onRunStarted = { run -> Thread {
            if (attempt.incrementAndGet() == 1) { Thread.sleep(300); defer(run) }
            else { Thread.sleep(300); run.waiting += "Also check /var"; run.step("c1", "df -h"); run.stepDone("c1"); run.finish(output = "All clear.") }
        }.start() }
        val t = h.graph.runs.prepare(h.graph.agents.value.single(), s.id, "Check the error log", ModelChoice("anthropic/claude-haiku-5-5", "openrouter", null))
        h.graph.runs.begin(t); until(10_000) { t.state.value.synced }
        assertEquals("tried again by itself", 2, posts().size); assertEquals("All clear.", t.state.value.finalText)
        assertEquals(listOf(app.talaria.history.AddedWords.State.Read), h.graph.added.of(chat).map { it.state })
    }

    @Test fun noPrematureFailureNoticeWhileRetryingAndDoneNoticeWhenRetrySucceeds() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(60L, 60L, 60L, 60L, 60L, 60L),
        )
        val s = local.newSession("GPU Chat")
        h = UiHarness("AtomGPU" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(h.context)
        h.graph.keepAlive.value = true
        h.graph.foreground.value = false
        val g = h.graph
        val settled = g.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        g.runs.onSettled = { t -> settled.invoke(g, t) }

        val nm = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        val seenFailureNotice = java.util.concurrent.atomic.AtomicBoolean(false)
        val attempt = AtomicInteger(0)
        local.onRunStarted = { run ->
            Thread {
                val n = attempt.incrementAndGet()
                if (n <= 2) {
                    defer(run)
                    Thread.sleep(25)
                    if (nm.allNotifications.any { "Couldn't finish" in it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }) {
                        seenFailureNotice.set(true)
                    }
                } else {
                    run.delta("Finished cleanly.")
                    run.finish(output = "Finished cleanly.", transcript = listOf(local.msg("assistant", "Finished cleanly.")))
                }
            }.start()
        }

        val tracker = h.graph.runs.prepare(h.graph.agents.value.single(), s.id, "Run checks", ModelChoice(null, null, null))
        h.graph.runs.begin(tracker)

        until(10_000) {
            nm.allNotifications.any { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.startsWith("Done · ") == true }
        }
        assertFalse("must never post premature couldn't finish notice during retries", seenFailureNotice.get())
        assertTrue(nm.allNotifications.none { "Couldn't finish" in it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() })
    }

    @Test fun exhaustsSixRetriesAndFallsBackToStillShorteningCard() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L, 30L, 30L, 30L, 30L),
        )
        val s = local.newSession("Long chat")
        h = UiHarness("Local" to local, timing = fast)
        val failAll = java.util.concurrent.atomic.AtomicBoolean(true)
        local.onRunStarted = { run ->
            Thread {
                if (failAll.get()) defer(run)
                else {
                    run.delta("Now ready.")
                    run.finish(output = "Now ready.", transcript = listOf(local.msg("assistant", "Now ready.")))
                }
            }.start()
        }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Long chat") }; idle()
        compose.onNodeWithText("Long chat").performClick()
        awaitChatLoaded(s.id)
        compose.onNodeWithTag("composer").performTextInput("Summarize please")
        compose.onNodeWithTag("send").performClick()

        until(15_000) { has("Still shortening this chat.") }
        assertEquals("1 initial + 6 automatic retries", 7, posts().size)
        assertEquals("all 7 keys distinct", 7, posts().mapNotNull { it.header("idempotency-key") }.toSet().size)
        assertTrue(has("Wait a moment, then send again."))
        assertTrue(has("Send again"))
        assertTrue("user message kept", has("Summarize please"))
        assertFalse(hasTag("errorSaid"))
        assertFalse(has("New chat with this"))

        // Exhausting all 6 retries collapses deferred user rows into a single logical user bubble (S2)
        until(10_000) { h.graph.runs.trackers.value.isEmpty() }; idle()
        assertEquals("only one user bubble after 6 automatic deferrals", 1, compose.onAllNodes(hasText("Summarize please")).fetchSemanticsNodes().size)

        // Manual "Send again" works once compression finishes
        failAll.set(false)
        compose.onNode(hasText("Send again") and androidx.compose.ui.test.hasClickAction()).performClick()
        until(10_000) { has("Now ready.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertEquals(8, posts().size)
        assertEquals("1 collapsed failed turn + 1 manual resend (never 8)", 2, compose.onAllNodes(hasText("Summarize please")).fetchSemanticsNodes().size)

        // Navigating away and reopening the chat still shows exactly 2 user bubbles (never 8)
        compose.onNodeWithContentDescription("Back to chats").performClick()
        until { hasTag("newChat") }; idle()
        compose.onNodeWithText("Long chat").performClick()
        until { has("Now ready.") }; idle()
        assertEquals("still 2 user bubbles after reopening chat", 2, compose.onAllNodes(hasText("Summarize please")).fetchSemanticsNodes().size)
    }

    @Test fun cancelDuringRetryWaitWorksAfterNavigatingAwayAndBack() {
        val slow = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L),
        )
        local.newSession("Long chat")
        h = UiHarness("Local" to local, timing = slow)
        val failFirst = java.util.concurrent.atomic.AtomicBoolean(true)
        local.onRunStarted = { run ->
            Thread {
                if (failFirst.get()) defer(run)
                else {
                    run.delta("Worked on retry.")
                    run.finish(output = "Worked on retry.", transcript = listOf(local.msg("assistant", "Worked on retry.")))
                }
            }.start()
        }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Long chat") }; idle()
        compose.onNodeWithText("Long chat").performClick()
        until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("Keep this safe")
        compose.onNodeWithTag("send").performClick()

        until(10_000) { hasTag("compressingCard") && hasTag("cancelRetry") }
        assertTrue(has("Shortening this chat — retrying in a moment…"))
        assertEquals(1, posts().size)

        // Navigate away to the chat list, then come back to the same chat
        compose.onNodeWithContentDescription("Back to chats").performClick()
        until { hasTag("newChat") }; idle()
        compose.onNodeWithText("Long chat").performClick()
        until { hasTag("compressingCard") && hasTag("cancelRetry") }

        // Tap Cancel -> falls back cleanly without losing the message and never auto-retries
        compose.onNodeWithTag("cancelRetry").performClick()
        until(10_000) { has("Shortening this chat.") && has("Send again") }
        assertFalse("not Still shortening when cancelled before exhausting", has("Still shortening this chat."))
        assertTrue(has("Wait a moment, then send again."))
        assertTrue("user message preserved", has("Keep this safe"))
        assertFalse(hasTag("errorSaid"))
        assertEquals("no automatic retry after Cancel", 1, posts().size)

        // User can tap Send again to recover
        failFirst.set(false)
        compose.onNode(hasText("Send again") and androidx.compose.ui.test.hasClickAction()).performClick()
        until(10_000) { has("Worked on retry.") }
        assertEquals(2, posts().size)
    }

    @Test fun doesNotAutoRetryWhenPartialAnswerOrToolCallArrived() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L, 30L, 30L, 30L, 30L),
        )
        val s = local.newSession("Work")
        h = UiHarness("Local" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        val agent = h.graph.agents.value.single()

        // Case A: partial answer arrived
        local.onRunStarted = { run ->
            Thread {
                run.delta("Partial text")
                Thread.sleep(50)
                defer(run)
            }.start()
        }
        val t1 = h.graph.runs.prepare(agent, s.id, "First", ModelChoice(null, null, null))
        h.graph.runs.begin(t1)
        until(10_000) { t1.state.value.synced }
        assertEquals("must not auto-retry after partial text", 1, posts().size)
        val e1 = t1.state.value.error as RunError.Failed
        assertEquals(Why.Compressing, e1.why)
        assertFalse(e1.retried)
        assertEquals("Partial text", t1.state.value.answer)

        // Case B: tool call arrived
        local.onRunStarted = { run ->
            Thread {
                run.toolStart("call_1", "terminal", "uptime")
                Thread.sleep(50)
                defer(run)
            }.start()
        }
        val t2 = h.graph.runs.prepare(agent, s.id, "Second", ModelChoice(null, null, null))
        h.graph.runs.begin(t2)
        until(10_000) { t2.state.value.synced }
        assertEquals("must not auto-retry after tool call", 2, posts().size)
        val e2 = t2.state.value.error as RunError.Failed
        assertEquals(Why.Compressing, e2.why)
        assertFalse(e2.retried)
    }

    @Test fun sendingAnotherMessageCancelsPendingCompressionRetry() {
        val slow = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L),
        )
        local.newSession("Long chat")
        h = UiHarness("Local" to local, timing = slow)
        local.onRunStarted = { run ->
            Thread {
                if (run.input == "First question") defer(run)
                else {
                    run.delta("Second answer.")
                    run.finish(output = "Second answer.", transcript = listOf(local.msg("assistant", "Second answer.")))
                }
            }.start()
        }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Long chat") }; idle()
        compose.onNodeWithText("Long chat").performClick()
        until { hasTag("composer") }

        compose.onNodeWithTag("composer").performTextInput("First question")
        compose.onNodeWithTag("send").performClick()
        until(10_000) { hasTag("compressingCard") }

        // User sends a different message instead of waiting for the retry
        compose.onNodeWithTag("composer").performTextInput("Second question")
        compose.onNodeWithTag("send").performClick()
        until(10_000) { has("Second answer.") }
        assertFalse("compressing card cleared when cancelled by new send", hasTag("compressingCard"))
        assertEquals("only First + Second sent, never auto-retried First", listOf("First question", "Second question"), posts().map { it.json()["input"].str() })
    }

    @Test fun restoredRunDoesNotAutoRetryOnCompressing() {
        val s = local.newSession("Restored")
        val existingRun = local.Run("run_restored_1", s.id, "Earlier ask").also { local.runs[it.id] = it }
        val host = TestHost()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L),
        )
        val http = app.talaria.api.HermesClient.defaultHttp().newBuilder().readTimeout(5, TimeUnit.SECONDS).build()
        val client = app.talaria.api.HermesClient(local.baseUrl.toHttpUrl(), { local.apiKey }, http)
        try {
            val t = RunTracker(
                RunUi("local-r", "agent-1", s.id, runId = existingRun.id, userText = "Earlier ask", phase = RunPhase.Running, startedAtMs = host.now(), unseen = true),
                { client },
                host,
                scope,
                fast,
            )
            t.startFollow()
            defer(existingRun)
            val done = runBlocking { withTimeout(8_000) { t.state.first { it.synced } } }
            assertEquals(Why.Compressing, (done.error as RunError.Failed).why)
            assertFalse((done.error as RunError.Failed).retried)
            assertEquals("restored run must never auto-retry", 0, posts().size)
        } finally {
            scope.cancel()
        }
    }

    // ---- B1: Cancel handoff races (before POST, during mayHaveLeft persist, while HTTP response held, after acceptance) ----

    @Test fun cancelWhilePersistingMayHaveLeftAbortsBeforeHttpPost() {
        val s = local.newSession("Persist race")
        val enteredMayHaveLeft = java.util.concurrent.CountDownLatch(1)
        val resumePersist = java.util.concurrent.CountDownLatch(1)
        var trackerRef: RunTracker? = null
        val host = object : app.talaria.run.RunHost {
            override val foreground = kotlinx.coroutines.flow.MutableStateFlow(true)
            override fun now(): Long = System.currentTimeMillis()
            override suspend fun persist(state: RunUi) {
                val t = trackerRef
                if (t != null && state.deferredAttempts == 1 && t.posted && state.runId == null) {
                    enteredMayHaveLeft.countDown()
                    resumePersist.await(10, TimeUnit.SECONDS)
                }
            }
            override suspend fun forget(state: RunUi) {}
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fast = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), compressRetryMs = listOf(40L, 40L))
        val http = app.talaria.api.HermesClient.defaultHttp().newBuilder().readTimeout(5, TimeUnit.SECONDS).build()
        val client = app.talaria.api.HermesClient(local.baseUrl.toHttpUrl(), { local.apiKey }, http)
        local.onRunStarted = { run -> Thread { defer(run) }.start() }
        try {
            val t = RunTracker(RunUi("local-b1a", "agent-1", s.id, userText = "Check race", startedAtMs = host.now()), { client }, host, scope, fast)
            trackerRef = t
            t.startSend()
            assertTrue("reached mayHaveLeft() persist for retry 1", enteredMayHaveLeft.await(8, TimeUnit.SECONDS))
            // Invoke Cancel while mayHaveLeft() is suspended after setting posted = true
            t.cancelRetry()
            resumePersist.countDown()
            val done = runBlocking { withTimeout(8_000) { t.state.first { it.synced } } }
            assertEquals("no second HTTP POST after Cancel during mayHaveLeft", 1, posts().size)
            assertEquals(Why.Compressing, (done.error as RunError.Failed).why)
            assertFalse((done.error as RunError.Failed).retried)
            assertFalse(done.stopping)
            assertTrue("notice suppressed on cancelled retry", t.suppressNotice)
        } finally {
            resumePersist.countDown()
            scope.cancel()
        }
    }

    @Test fun cancelWhileRetryHttpAcceptanceHeldStopsAdmittedRunAndSuppressesNotice() {
        val fast = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), compressRetryMs = listOf(40L, 40L))
        val s = local.newSession("Held reply")
        h = UiHarness("AtomGPU" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(h.context)
        h.graph.keepAlive.value = true
        h.graph.foreground.value = false
        val g = h.graph
        val settled = g.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        g.runs.onSettled = { t -> settled.invoke(g, t) }

        val attempt = AtomicInteger(0)
        local.onRunStarted = { run ->
            val n = attempt.incrementAndGet()
            if (n == 1) {
                Thread { defer(run) }.start()
            } else if (n == 2) {
                local.runRepliesHeld = true // hold attempt 2's HTTP 202 response after admission!
            }
        }
        val t = h.graph.runs.prepare(h.graph.agents.value.single(), s.id, "Cancel at boundary", ModelChoice(null, null, null))
        h.graph.runs.begin(t)

        until(10_000) { local.runs.size == 2 } // retry 1 admitted, HTTP 202 response held
        t.cancelRetry()
        local.runRepliesHeld = false

        until(10_000) { t.state.value.synced }
        val stopReqs = local.requests.filter { it.method == "POST" && it.path.endsWith("/stop") }
        assertTrue("admitted retry must be stopped once identified", stopReqs.isNotEmpty())
        assertTrue("notice suppressed after Cancel", t.suppressNotice)
        val nm = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        assertTrue("no failure or stopped notice posted after Cancel: ${nm.allNotifications.map { it.extras.getCharSequence(Notification.EXTRA_TITLE) }}",
            nm.allNotifications.none { n ->
                val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                "Couldn't finish" in title || title.startsWith("Stopped")
            })
    }

    // ---- B2 end-to-end: steered, orphan tool, run.stopping, replay.truncated, separate partial output + error ----

    @Test fun doesNotAutoRetryOnSteerOrphanToolStoppingTruncatedOrSeparateOutput() {
        val fast = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), compressRetryMs = listOf(30L, 30L))
        val s = local.newSession("Zero work guards")
        h = UiHarness("Local" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        val agent = h.graph.agents.value.single()

        fun runCase(label: String, drive: (FakeHermes.Run) -> Unit) {
            val before = posts().size
            local.onRunStarted = { run -> Thread { drive(run) }.start() }
            val t = h.graph.runs.prepare(agent, s.id, label, ModelChoice(null, null, null))
            h.graph.runs.begin(t)
            until(10_000) { t.state.value.synced }
            assertEquals("$label must never auto-retry", before + 1, posts().size)
            assertEquals(Why.Compressing, (t.state.value.error as RunError.Failed).why)
            assertFalse((t.state.value.error as RunError.Failed).retried)
        }

        runCase("steered") { run ->
            run.emit("run.steered", buildJsonObject { put("accepted", true) })
            Thread.sleep(40)
            defer(run)
        }
        runCase("orphan tool completed") { run ->
            run.toolDone("orphan_call", "terminal", error = false, preview = "ok")
            Thread.sleep(40)
            defer(run)
        }
        runCase("observed run.stopping") { run ->
            run.emit("run.stopping")
            Thread.sleep(40)
            defer(run)
        }
        runCase("separate partial output with compression error") { run ->
            run.output = "Half done already."
            synchronized(run.lock) {
                run.status = "failed"
                run.emit("run.failed", buildJsonObject {
                    put("completed", false); put("partial", true); put("interrupted", false)
                    put("output", "Half done already."); put("error", COMPRESSING_MSG)
                })
                run.backlog.addLast(run.nextSeq++ to null)
                run.terminal = true
                run.lock.notifyAll()
            }
        }
        runCase("stream gone / incomplete history") { run ->
            run.streamGone = true
            defer(run)
        }
    }

    // ---- B3: picture retry + lost HTTP acceptance response -> manual same-key retry & process restart recovery ----

    private fun onDisk(harness: UiHarness = h): Int =
        java.io.File(UiHarness::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(harness) as java.io.File, "attached").list().orEmpty().size

    @Test fun pictureRetryWithLostResponseRemainsRecoverableByManualSameKeyRetry() {
        val fast = Timing(
            sendBackoffMs = listOf(20L, 20L),
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            confirmGapsMs = listOf(20, 20),
            compressRetryMs = listOf(40L, 40L),
        )
        val s = local.newSession("Pic recovery")
        h = UiHarness("Local" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        val agent = h.graph.agents.value.single()
        val imgBytes = jpg()
        val pic = h.graph.attached.put("snap.png", Attached.Kind.Picture, imgBytes)

        val attempt = AtomicInteger(0)
        local.onRunStarted = { run ->
            val n = attempt.incrementAndGet()
            if (n == 1) {
                Thread { defer(run) }.start()
            } else if (n == 2) {
                // Drop retry 1's HTTP acceptance response and fail automatic retries so failSend() runs.
                local.dropRunPostAfterAdmit.set(1)
                local.reachable = false
            }
        }

        val t = h.graph.runs.prepare(agent, s.id, "Inspect photo", ModelChoice(null, null, null), listOf(pic))
        h.graph.runs.begin(t)

        until(15_000) { t.state.value.sendFailed }
        assertTrue("retry 1 was admitted on server", local.runs.size == 2)
        assertTrue("uncertain failed send", t.state.value.maybe)
        assertEquals("attachment bytes re-persisted and kept while uncertain", 1, onDisk())
        val retryKey = t.idempotencyKey
        val retryRun = local.latestRun()
        assertEquals("retry 1 carried the picture", 1, retryRun.pictures.size)

        // Restore network and manually retry with the SAME key — must NOT fail with attachment_gone or 409!
        local.dropRunPostAfterAdmit.set(0)
        local.reachable = true
        h.graph.runs.retry(t)
        until(10_000) { t.state.value.runId == retryRun.id }
        assertEquals("same idempotency key replayed, no 3rd run created", 2, local.runs.size)
        assertEquals(retryKey, t.idempotencyKey)
        until(10_000) { onDisk() == 0 }

        retryRun.delta("Photo looks crisp.")
        retryRun.finish(output = "Photo looks crisp.", transcript = listOf(local.msg("assistant", "Photo looks crisp.")))
        until(10_000) { t.state.value.synced }
        assertEquals(RunPhase.Done, t.state.value.phase)
        assertEquals("Photo looks crisp.", t.state.value.finalText)
    }

    @Test fun pictureRetryWithLostResponseRecoversAcrossProcessRestart() {
        val fast = Timing(
            sendBackoffMs = listOf(20L, 20L),
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            confirmGapsMs = listOf(20, 20),
            compressRetryMs = listOf(40L, 40L),
        )
        val s = local.newSession("Pic restart")
        h = UiHarness("Local" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        val agent = h.graph.agents.value.single()
        val pic = h.graph.attached.put("snap.png", Attached.Kind.Picture, jpg())

        val attempt = AtomicInteger(0)
        local.onRunStarted = { run ->
            val n = attempt.incrementAndGet()
            if (n == 1) {
                Thread { defer(run) }.start()
            } else if (n == 2) {
                local.dropRunPostAfterAdmit.set(1)
                local.reachable = false
            }
        }

        val t = h.graph.runs.prepare(agent, s.id, "Check after kill", ModelChoice(null, null, null), listOf(pic))
        h.graph.runs.begin(t)

        until(15_000) { t.state.value.sendFailed }
        assertEquals(2, local.runs.size)
        assertEquals("attachment preserved on disk for restart recovery", 1, onDisk())
        val retryRun = local.latestRun()
        val savedRuns = runBlocking { h.graph.store.activeRuns() }
        assertEquals(1, savedRuns.size)
        assertEquals(1, savedRuns.single().files.size)

        // Simulate process death and cold restart
        compose.runOnUiThread { h.graph.runs.release(t) }
        local.dropRunPostAfterAdmit.set(0)
        local.reachable = true
        val restarted = UiHarness("Local" to local, restartOf = h, timing = fast)
        until(10_000) { restarted.graph.runs.trackers.value.size == 1 && restarted.graph.runs.trackers.value.single().state.value.sendFailed }
        assertEquals("attachment survived startup sweep", 1, onDisk(restarted))

        val restoredTracker = restarted.graph.runs.trackers.value.single()
        restarted.graph.runs.retry(restoredTracker)
        until(10_000) { restoredTracker.state.value.runId == retryRun.id }
        assertEquals("replayed exact payload and key; still 2 runs total", 2, local.runs.size)
        until(10_000) { onDisk(restarted) == 0 }

        retryRun.delta("Recovered after restart.")
        retryRun.finish(output = "Recovered after restart.", transcript = listOf(local.msg("assistant", "Recovered after restart.")))
        until(10_000) { restoredTracker.state.value.synced }
        assertEquals(RunPhase.Done, restoredTracker.state.value.phase)
    }

    // ---- S1: real RunService during wait, multi-task count, Cancel/Stop action, and exhaustion ----

    @Test @Config(application = app.talaria.TalariaApp::class)
    fun runServicePreservesRetryingChatCountAndCancelActionThroughRealService() {
        val slow = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30_000L, 30_000L),
        )
        val s1 = local.newSession("GPU Chat")
        val s2 = local.newSession("Second Chat")
        h = UiHarness("AtomGPU" to local, timing = slow)
        until { h.graph.agents.value.isNotEmpty() }

        val talaria = androidx.test.core.app.ApplicationProvider.getApplicationContext<app.talaria.TalariaApp>()
        app.talaria.TalariaApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(talaria, h.graph)
        Shadows.shadowOf(talaria).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(talaria)
        val nm = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        val settled = h.graph.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        h.graph.runs.onSettled = { t -> settled.invoke(h.graph, t) }

        local.onRunStarted = { run ->
            if (run.sessionId == s1.id) Thread { defer(run) }.start()
        }
        val t1 = h.graph.runs.prepare(h.graph.agents.value.single(), s1.id, "Compress me", ModelChoice(null, null, null))
        h.graph.runs.begin(t1)
        val svc = org.robolectric.Robolectric.buildService(app.talaria.notify.RunService::class.java).create().startCommand(0, 1)
        h.graph.foreground.value = false

        // During compression wait: real service shows chat title, status, clock, destination, and Cancel action (never generic "Talaria")
        until(10_000) { t1.state.value.error is RunError.Compressing && nm.getNotification(Notifier.ONGOING_ID)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "AtomGPU · Shortening this chat…" }
        val w1 = h.graph.working()
        assertTrue("chat title preserved (not generic Talaria): ${w1.title}", w1.title.startsWith("Working · ") && w1.title.length > "Working · ".length)
        assertEquals("AtomGPU · Shortening this chat…", w1.text)
        assertEquals(s1.id, w1.sessionId)
        assertTrue(w1.startedAtMs > 0)
        assertTrue("Cancel action present", w1.stop?.cancel == true)
        val ongoing1 = nm.getNotification(Notifier.ONGOING_ID)!!
        assertEquals("Cancel", ongoing1.actions.single().title.toString())

        // With a second active chat, retrying chat is included in task count (2 tasks)
        val t2 = h.graph.runs.prepare(h.graph.agents.value.single(), s2.id, "Other work", ModelChoice(null, null, null))
        h.graph.runs.begin(t2)
        until(10_000) { h.graph.working().title == "2 working" }
        assertTrue(h.graph.working().tasks)

        // Finish second chat -> back to lone retrying chat -> invoke Cancel action via StopReceiver
        local.runs.values.first { it.sessionId == s2.id }.finish(output = "Done 2.", transcript = listOf(local.msg("assistant", "Done 2.")))
        until(10_000) { t2.state.value.synced && h.graph.working().text == "AtomGPU · Shortening this chat…" }
        val cancelStop = h.graph.working().stop!!
        var cancelResult: String? = null
        h.scope.launch { cancelResult = app.talaria.notify.stop(h.graph, "agent-0", cancelStop) }
        until(10_000) { cancelResult != null && t1.state.value.synced }
        assertEquals("Cancelled automatic retry.", cancelResult)
        assertTrue(t1.suppressNotice)
        assertTrue("no couldn't finish notice on Cancel", nm.allNotifications.none { "Couldn't finish" in it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() })

        // Real service stops after grace period
        repeat(4) { ShadowLooper.idleMainLooper(app.talaria.notify.RunService.STOP_GRACE_MS / 2, TimeUnit.MILLISECONDS) }
        until(10_000) { Shadows.shadowOf(svc.get()).isStoppedBySelf }
        assertFalse(h.graph.keepAlive.value)
        svc.destroy()
    }

    @Test @Config(application = app.talaria.TalariaApp::class)
    fun runServiceStaysAliveThroughExhaustionPostsFinalFailureAndStops() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L),
        )
        val s = local.newSession("Exhaust Chat")
        h = UiHarness("AtomGPU" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }

        val talaria = androidx.test.core.app.ApplicationProvider.getApplicationContext<app.talaria.TalariaApp>()
        app.talaria.TalariaApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(talaria, h.graph)
        Shadows.shadowOf(talaria).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifier.channels(talaria)
        val nm = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        val settled = h.graph.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        h.graph.runs.onSettled = { t -> settled.invoke(h.graph, t) }

        local.onRunStarted = { run -> Thread { defer(run) }.start() }
        val t = h.graph.runs.prepare(h.graph.agents.value.single(), s.id, "Still busy", ModelChoice(null, null, null))
        h.graph.runs.begin(t)
        val svc = org.robolectric.Robolectric.buildService(app.talaria.notify.RunService::class.java).create().startCommand(0, 1)
        h.graph.foreground.value = false

        until(10_000) {
            t.state.value.synced &&
                nm.allNotifications.any { "Couldn't finish" in it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }
        }
        assertEquals(3, posts().size)
        assertTrue((t.state.value.error as RunError.Failed).retried)

        repeat(4) { ShadowLooper.idleMainLooper(app.talaria.notify.RunService.STOP_GRACE_MS / 2, TimeUnit.MILLISECONDS) }
        until(10_000) { Shadows.shadowOf(svc.get()).isStoppedBySelf }
        assertFalse(h.graph.keepAlive.value)
        svc.destroy()
    }

    @Test fun staleStopFromPriorRunCancelsCompressionWaitByLocalId() {
        val slow = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), compressRetryMs = listOf(30_000L))
        val s = local.newSession("Stale stop")
        h = UiHarness("Local" to local, timing = slow)
        until { h.graph.agents.value.isNotEmpty() }

        val firstRunId = java.util.concurrent.atomic.AtomicReference<String?>(null)
        local.onRunStarted = { run ->
            firstRunId.set(run.id)
        }
        val t = h.graph.runs.prepare(h.graph.agents.value.single(), s.id, "Stop race", ModelChoice(null, null, null))
        h.graph.runs.begin(t)
        until(10_000) { t.state.value.runId != null }
        val priorStop = h.graph.working().stop!!
        assertEquals(firstRunId.get(), priorStop.runId)
        assertEquals(t.localId, priorStop.localId)

        // Run 1 now defers into compression wait (runId cleared), and the stale Stop action arrives
        defer(local.latestRun())
        until(10_000) { t.state.value.error is RunError.Compressing && t.state.value.runId == null }

        var result: String? = null
        h.scope.launch { result = app.talaria.notify.stop(h.graph, "agent-0", priorStop) }
        until(10_000) { result != null && t.state.value.synced }
        assertEquals("Stopping it.", result)
        assertEquals("never posted retry after stale Stop", 1, posts().size)
    }

    // ---- S2: single logical user bubble across deferrals, merge, reopen, and restart while preserving legitimate repeats ----

    @Test fun autoRetryCollapsesDeferredUserRowsAcrossReopenAndRestartWithoutHidingLegitimateRepeats() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L, 30L),
        )
        val s = local.newSession("Dedup chat")
        h = UiHarness("Local" to local, timing = fast)
        val calls = AtomicInteger(0)
        local.onRunStarted = { run ->
            Thread {
                when (calls.incrementAndGet()) {
                    1 -> {
                        run.delta("pong 1")
                        run.finish(output = "pong 1", transcript = listOf(local.msg("assistant", "pong 1")))
                    }
                    2, 3 -> defer(run) // two deferrals on the 2nd logical send
                    else -> {
                        run.delta("pong 2")
                        run.finish(output = "pong 2", transcript = listOf(local.msg("assistant", "pong 2")))
                    }
                }
            }.start()
        }

        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Dedup chat") }; idle()
        compose.onNodeWithText("Dedup chat").performClick()
        until { hasTag("composer") }

        // 1st legitimate send: "ping" -> "pong 1"
        compose.onNodeWithTag("composer").performTextInput("ping")
        compose.onNodeWithTag("send").performClick()
        until(10_000) { has("pong 1") && h.graph.runs.trackers.value.isEmpty() }; idle()

        // 2nd legitimate send with identical text: defers twice, succeeds on 3rd attempt -> "pong 2"
        compose.onNodeWithTag("composer").performTextInput("ping")
        compose.onNodeWithTag("send").performClick()
        until(10_000) { has("pong 2") && h.graph.runs.trackers.value.isEmpty() }; idle()

        assertEquals("server saw 4 POSTs (1 normal + 2 deferrals + 1 success)", 4, posts().size)
        assertEquals("only 2 user bubbles (legitimate repeat kept, 2 deferrals collapsed)", 2, compose.onAllNodes(hasText("ping")).fetchSemanticsNodes().size)

        // Close and reopen chat -> still 2 bubbles
        compose.onNodeWithContentDescription("Back to chats").performClick()
        until { hasTag("newChat") }; idle()
        compose.onNodeWithText("Dedup chat").performClick()
        until { has("pong 2") }; idle()
        assertEquals("still 2 user bubbles after reopening chat", 2, compose.onAllNodes(hasText("ping")).fetchSemanticsNodes().size)

        // Persisted in AppStore so a cold restart also sees 2 visible turns
        val savedHidden = runBlocking { h.graph.store.deferredRows() }[chatKey("agent-0", s.id)].orEmpty()
        assertEquals("exact 2 deferred row keys persisted", 2, savedHidden.size)
    }

    // ---- R1: Cancel intent survives failed-send recovery AND process restart ----

    @Test fun cancelWhileRetryUncertainPreservesStopAndSuppressesNoticeAcrossFailedSendRecoveryAndRestart() {
        val fast = Timing(
            sendBackoffMs = listOf(10L, 10L, 10L),
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            confirmGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L),
        )
        val s1 = local.newSession("R1 same process")
        h = UiHarness("Local" to local, timing = fast)
        until { h.graph.agents.value.isNotEmpty() }
        val agent = h.graph.agents.value.single()
        val nm = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        val settledMethod = h.graph.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        h.graph.runs.onSettled = { t -> settledMethod.invoke(h.graph, t) }
        h.graph.keepAlive.value = true
        h.graph.foreground.value = false

        val calls1 = AtomicInteger(0)
        val retryAdmitted1 = java.util.concurrent.CountDownLatch(1)
        val cancelled1 = java.util.concurrent.CountDownLatch(1)
        local.onRunStarted = { run ->
            val n = calls1.incrementAndGet()
            if (n == 1) {
                Thread { defer(run) }.start()
            } else if (n == 2) {
                local.dropRunPostAfterAdmit.set(1)
                local.reachable = false
                retryAdmitted1.countDown()
                cancelled1.await(5, TimeUnit.SECONDS)
            }
        }

        val t1 = h.graph.runs.prepare(agent, s1.id, "Cancel across recovery", ModelChoice(null, null, null))
        h.graph.runs.begin(t1)
        assertTrue(retryAdmitted1.await(10, TimeUnit.SECONDS))
        t1.cancelRetry()
        cancelled1.countDown()

        until(15_000) { t1.state.value.sendFailed }
        assertEquals("retry 1 admitted on server", 2, local.runs.size)
        val admittedRun1 = local.latestRun()
        val saved1 = runBlocking { h.graph.store.activeRuns() }.single()
        assertTrue(saved1.failed)
        assertTrue("stop persisted in failed record", saved1.stop)
        assertTrue("retryCancelled persisted in failed record", saved1.retryCancelled)
        assertEquals(1, saved1.deferredAttempts)

        // Restore connectivity and tap same-key retry in the same process
        local.dropRunPostAfterAdmit.set(0)
        local.reachable = true
        h.graph.runs.retry(t1)

        until(10_000) {
            local.requests("POST", "/v1/runs/${admittedRun1.id}/stop").isNotEmpty() && t1.state.value.synced
        }
        assertEquals("recovered same admitted run (no 3rd run)", 2, local.runs.size)
        assertEquals(RunPhase.Cancelled, t1.state.value.outcome)
        assertTrue("notice suppressed after same-process recovery", t1.suppressNotice)
        assertTrue("no failure/stopped/done notice posted", nm.allNotifications.none {
            val title = it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            "Couldn't finish" in title || title.startsWith("Stopped") || title.startsWith("Done")
        })

        // Repeat with a genuine cold restart after sendFailed
        val s2 = local.newSession("R1 restart")
        val calls2 = AtomicInteger(0)
        val retryAdmitted2 = java.util.concurrent.CountDownLatch(1)
        val cancelled2 = java.util.concurrent.CountDownLatch(1)
        local.onRunStarted = { run ->
            val n = calls2.incrementAndGet()
            if (n == 1) {
                Thread { defer(run) }.start()
            } else if (n == 2) {
                local.dropRunPostAfterAdmit.set(1)
                local.reachable = false
                retryAdmitted2.countDown()
                cancelled2.await(5, TimeUnit.SECONDS)
            }
        }

        val t2 = h.graph.runs.prepare(agent, s2.id, "Cancel across restart", ModelChoice(null, null, null))
        h.graph.runs.begin(t2)
        assertTrue(retryAdmitted2.await(10, TimeUnit.SECONDS))
        t2.cancelRetry()
        cancelled2.countDown()

        until(15_000) { t2.state.value.sendFailed }
        assertEquals(4, local.runs.size)
        val admittedRun2 = local.latestRun()
        val saved2 = runBlocking { h.graph.store.activeRuns() }.single { it.sessionId == s2.id }
        assertTrue(saved2.failed && saved2.stop && saved2.retryCancelled)

        // Simulate process kill & cold restart
        compose.runOnUiThread { h.graph.runs.release(t2) }
        local.dropRunPostAfterAdmit.set(0)
        local.reachable = true
        val restarted = UiHarness("Local" to local, restartOf = h, timing = fast)
        restarted.graph.keepAlive.value = true
        restarted.graph.foreground.value = false
        val restartedSettled = restarted.graph.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        restarted.graph.runs.onSettled = { t -> restartedSettled.invoke(restarted.graph, t) }

        until(10_000) { restarted.graph.runs.trackers.value.size == 1 && restarted.graph.runs.trackers.value.single().state.value.sendFailed }
        val restored = restarted.graph.runs.trackers.value.single()
        assertTrue("stop restored onto failed tracker", restored.stopOrdered)
        assertTrue("retryCancelled restored onto failed tracker", restored.cancelRetryOrdered)
        assertEquals(1, restored.state.value.deferredAttempts)

        restarted.graph.runs.retry(restored)
        until(10_000) {
            local.requests("POST", "/v1/runs/${admittedRun2.id}/stop").isNotEmpty() && restored.state.value.synced
        }
        assertEquals("recovered same admitted run after restart (still 4 runs)", 4, local.runs.size)
        assertEquals(RunPhase.Cancelled, restored.state.value.outcome)
        assertTrue("notice suppressed after restart recovery", restored.suppressNotice)
        assertTrue("no failure/stopped/done notice posted after restart", nm.allNotifications.none {
            val title = it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            "Couldn't finish" in title || title.startsWith("Stopped") || title.startsWith("Done")
        })
    }

    // ---- R2: zero & partial persistence of deferred rows beside earlier empty or [SILENT] repeat ----

    @Test fun zeroAndPartialDeferredRowPersistenceNeverHidesEarlierEmptyOrSilentRepeat() {
        val fast = Timing(
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L, 30L),
        )
        val s = local.newSession("Boundary chat")
        // Seed an earlier legitimate empty user row AND an earlier legitimate [SILENT] turn before opening the chat.
        with(local) {
            s.addMessage(msg("user", "ping"))
            s.addMessage(msg("user", "ping"))
            s.addMessage(msg("assistant", "[SILENT]"))
        }
        h = UiHarness("Local" to local, timing = fast)

        val calls = AtomicInteger(0)
        // Call 1: deferred, NOT persisted (zero persistence)
        // Call 2: succeeds -> "pong 2"
        // Call 3: deferred, NOT persisted (partial persistence attempt 0)
        // Call 4: deferred, PERSISTED (partial persistence attempt 1)
        // Call 5: succeeds -> "pong 3"
        local.persistRunUserMessage = { _ ->
            val next = calls.get() + 1
            next != 1 && next != 3
        }
        local.onRunStarted = { run ->
            val n = calls.incrementAndGet()
            Thread {
                when (n) {
                    1, 3, 4 -> defer(run)
                    2 -> {
                        run.delta("pong 2")
                        run.finish(output = "pong 2", transcript = listOf(local.msg("assistant", "pong 2")))
                    }
                    else -> {
                        run.delta("pong 3")
                        run.finish(output = "pong 3", transcript = listOf(local.msg("assistant", "pong 3")))
                    }
                }
            }.start()
        }

        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Boundary chat") }; idle()
        compose.onNodeWithText("Boundary chat").performClick()
        until(10_000) { hasTag("composer") && compose.onAllNodes(hasText("ping")).fetchSemanticsNodes().size == 2 }; idle()

        // Send #1 (zero persistence on deferred attempt): both earlier legitimate "ping" bubbles must survive!
        compose.onNodeWithTag("composer").performTextInput("ping")
        compose.onNodeWithTag("send").performClick()
        until(10_000) { has("pong 2") && h.graph.runs.trackers.value.isEmpty() }; idle()

        assertEquals("2 earlier repeats + 1 new send = 3 user bubbles (none hidden)", 3, compose.onAllNodes(hasText("ping")).fetchSemanticsNodes().size)
        assertEquals("zero hidden keys persisted when server did not persist deferred row", emptySet<String>(), runBlocking { h.graph.store.deferredRows() }[chatKey("agent-0", s.id)].orEmpty())

        // Send #2 (partial persistence: 1 of 2 deferred rows persisted): ONLY the 1 persisted deferred row is collapsed!
        compose.onNodeWithTag("composer").performTextInput("ping")
        compose.onNodeWithTag("send").performClick()
        until(10_000) { has("pong 3") && h.graph.runs.trackers.value.isEmpty() }; idle()

        assertEquals("2 earlier repeats + send #1 + send #2 = 4 user bubbles", 4, compose.onAllNodes(hasText("ping")).fetchSemanticsNodes().size)
        assertEquals("exact 1 persisted deferred row hidden", 1, runBlocking { h.graph.store.deferredRows() }[chatKey("agent-0", s.id)].orEmpty().size)

        // Close and reopen chat -> still exactly 4 user bubbles (earlier empty & [SILENT] repeats intact)
        compose.onNodeWithContentDescription("Back to chats").performClick()
        until { hasTag("newChat") }; idle()
        compose.onNodeWithText("Boundary chat").performClick()
        until(10_000) { has("pong 3") }; idle()
        assertEquals("still 4 user bubbles after reopening", 4, compose.onAllNodes(hasText("ping")).fetchSemanticsNodes().size)
    }

    // ---- R3: cold restart before settlement AND manual same-key recovery still collapse deferred rows ----

    @Test fun coldRestartBeforeSettlementAndManualSameKeyRecoveryStillCollapseDeferredUserRow() {
        val fast = Timing(
            sendBackoffMs = listOf(10L, 10L, 10L),
            answerGapsMs = listOf(20),
            endedGapsMs = listOf(20),
            confirmGapsMs = listOf(20),
            compressRetryMs = listOf(30L, 30L),
        )

        // Part A: Cold restart while automatic retry 1 is running (before settlement)
        val s1 = local.newSession("Restart mid-retry")
        h = UiHarness("Local" to local, timing = fast)
        val calls1 = AtomicInteger(0)
        local.onRunStarted = { run ->
            if (calls1.incrementAndGet() == 1) Thread { defer(run) }.start()
        }

        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Restart mid-retry") }; idle()
        compose.onNodeWithText("Restart mid-retry").performClick()
        awaitChatLoaded(s1.id)

        compose.onNodeWithTag("composer").performTextInput("Restart bubble")
        compose.onNodeWithTag("send").performClick()

        // Wait until retry 1 is accepted and running (2 user rows on server, not yet settled)
        until(10_000) {
            local.runs.size == 2 &&
                h.graph.runs.trackers.value.singleOrNull()?.state?.value?.runId == local.latestRun().id
        }
        val runA2 = local.latestRun()
        val savedA = runBlocking { h.graph.store.activeRuns() }.single()
        assertEquals(1, savedA.deferredAttempts)
        assertEquals(app.talaria.data.DeferredRows.SESSION_START, savedA.deferredBoundary)

        // Genuine cold restart before settlement
        compose.runOnUiThread { h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) } }
        val restartedA = UiHarness("Local" to local, restartOf = h, timing = fast)
        until(10_000) { restartedA.graph.runs.trackers.value.size == 1 }
        val restoredA = restartedA.graph.runs.trackers.value.single()
        assertEquals(1, restoredA.state.value.deferredAttempts)
        assertEquals(app.talaria.data.DeferredRows.SESSION_START, restoredA.state.value.deferredBoundary)

        runA2.delta("Restarted answer.")
        runA2.finish(output = "Restarted answer.", transcript = listOf(local.msg("assistant", "Restarted answer.")))
        until(10_000) { restoredA.state.value.synced }

        val hiddenA = runBlocking { restartedA.graph.store.deferredRows() }[chatKey("agent-0", s1.id)].orEmpty()
        assertEquals("deferred user row collapsed and saved after cold restart", 1, hiddenA.size)
        assertEquals("2 raw user rows minus 1 hidden = 1 visible user turn", 1, s1.messages.count { it["role"].str() == "user" && it["id"].str() !in hiddenA })

        // Part B: Lost acceptance response -> sendFailed -> cold restart -> manual same-key recovery -> collapse!
        val s2 = local.newSession("Lost reply collapse")
        val agent = restartedA.graph.agents.value.single()
        val calls2 = AtomicInteger(0)
        local.onRunStarted = { run ->
            val n = calls2.incrementAndGet()
            if (n == 1) {
                Thread { defer(run) }.start()
            } else if (n == 2) {
                local.dropRunPostAfterAdmit.set(1)
                local.reachable = false
            }
        }

        val tB = restartedA.graph.runs.prepare(
            agent, s2.id, "Manual recovery bubble", ModelChoice(null, null, null),
            boundary = app.talaria.data.DeferredRows.SESSION_START,
        )
        restartedA.graph.runs.begin(tB)
        until(15_000) { tB.state.value.sendFailed }
        val runB2 = local.latestRun()
        assertEquals(1, tB.state.value.deferredAttempts)

        // Cold restart while failed, then manual same-key retry
        compose.runOnUiThread { restartedA.graph.runs.release(tB) }
        local.dropRunPostAfterAdmit.set(0)
        local.reachable = true
        val restartedB = UiHarness("Local" to local, restartOf = restartedA, timing = fast)
        until(10_000) { restartedB.graph.runs.trackers.value.size == 1 && restartedB.graph.runs.trackers.value.single().state.value.sendFailed }
        val restoredB = restartedB.graph.runs.trackers.value.single()
        assertEquals(1, restoredB.state.value.deferredAttempts)
        assertEquals(app.talaria.data.DeferredRows.SESSION_START, restoredB.state.value.deferredBoundary)

        restartedB.graph.runs.retry(restoredB)
        until(10_000) { restoredB.state.value.runId == runB2.id }
        runB2.delta("Recovered cleanly.")
        runB2.finish(output = "Recovered cleanly.", transcript = listOf(local.msg("assistant", "Recovered cleanly.")))
        until(10_000) { restoredB.state.value.synced }

        val hiddenB = runBlocking { restartedB.graph.store.deferredRows() }[chatKey("agent-0", s2.id)].orEmpty()
        assertEquals("deferred user row collapsed after lost-response restart + manual retry", 1, hiddenB.size)
        assertEquals("2 raw user rows minus 1 hidden = 1 visible user turn", 1, s2.messages.count { it["role"].str() == "user" && it["id"].str() !in hiddenB })
    }

    companion object {
        const val COMPRESSING_MSG =
            "Context compression is already running for this session. Please retry in a moment — your next message will be processed once the concurrent compression finishes."
    }
}

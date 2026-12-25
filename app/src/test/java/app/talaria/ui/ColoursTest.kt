package app.talaria.ui

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.fake.MockupSeed
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palette
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Settings → Colours on the screens themselves. With TALARIA_SHOTS set, every screen is also written in every look to
 * app/build/colours (not kept in the repo): `TALARIA_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ColoursTest'`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
abstract class ColoursScreens(rule: androidx.compose.ui.test.junit4.ComposeContentTestRule) {
    @get:Rule val compose = rule
    protected val homelab = FakeHermes()
    protected val gpu = FakeHermes()
    protected lateinit var h: UiHarness
    protected var phone by mutableStateOf<Int?>(null)
    @Before fun still() { android.provider.Settings.Global.putFloat(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f) }
    @After fun tearDown() { homelab.close(); gpu.close(); T.palette = Palettes.NightGold }

    protected fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    protected fun has(t: String) = compose.onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().isNotEmpty()
    protected fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(); cond() }
    protected fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    protected fun <R> apart(f: suspend () -> R): R { var out: Result<R>? = null; val t = Thread { out = runCatching { runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    protected fun tap(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick(); idle() }

    /** As MainActivity does it: the theme is given the owner's choice. [phone] is what the phone itself is set to. */
    protected fun show(scale: Float = 1f, again: UiHarness? = null, screen: Navigator? = null) {
        h = UiHarness("Homelab" to homelab, "AtomGPU" to gpu, restartOf = again)
        compose.setContent { App(h, scale, screen) }
        idle()
    }
    @androidx.compose.runtime.Composable protected fun App(h: UiHarness, scale: Float, screen: Navigator?) {
        val c = LocalConfiguration.current
        val set = phone?.let { Configuration(c).apply { uiMode = it } } ?: c
        val look by h.graph.look.collectAsState()
        val d = LocalDensity.current
        CompositionLocalProvider(LocalConfiguration provides set, LocalDensity provides Density(d.density, scale)) {
            TalariaTheme(look) { TalariaRoot(h.graph, nav = screen ?: androidx.compose.runtime.remember { Navigator(Screen.List) }) }
        }
    }
    protected fun look(p: Palette) {
        val l = if (p.light) Look(Look.Mode.Light, light = p) else Look(Look.Mode.Dark, dark = p)
        apart { h.graph.store.updateSettings { it.copy(look = l) } }
        until { T.palette === p }; idle()
    }
    protected fun selected(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.let { assertEquals(Role.RadioButton, it[SemanticsProperties.Role]); it[SemanticsProperties.Selected] }

    // ---- every screen, in every look, switched while it's open ----

    /** Drawn straight from the view: captureToImage waits here for a frame that never comes. */
    protected fun shots() = compose.onAllNodes(isRoot()).fetchSemanticsNodes().map { n ->
        val v = (n.root as androidx.compose.ui.platform.ViewRootForTest).view
        android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888).also { b -> compose.runOnUiThread { v.draw(android.graphics.Canvas(b)) } }
    }
    /** None of [old]'s own colours is still on the screen. A few pixels may mix to one by chance. */
    protected fun leftovers(old: Palette, name: String) {
        val now = T.palette.let { p -> listOf(p.bg, p.surface, p.surface2, p.surface3, p.raised, p.codeBg, p.bubble, p.text, p.text2, p.gold, p.heading, p.onGold, p.ok, p.fail, p.amber) }
        val own = mapOf("bg" to old.bg, "raised" to old.raised, "code" to old.codeBg, "bubble" to old.bubble, "text" to old.text, "gold" to old.gold, "ok" to old.ok, "fail" to old.fail, "heading" to old.heading, "handle" to old.handle, "chosen" to old.chosen, "chosenRow" to old.chosenRow, "surface" to old.surface) +
            (if (old.light != T.palette.light) T.agentPalette.take(2).mapIndexed { i, c -> "agent$i" to old.agent(c) } else emptyList())
        for (b in shots()) {
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val by = own.filterValues { it !in now }.mapValues { (_, c) -> c.toArgb().let { argb -> px.count { it == argb } } }.filter { (k, n) -> n > if (k.startsWith("agent")) 60 else 12 } // the soft edge of a dot on black is its darker shade
            assertTrue("$name: still ${old.name}'s $by after ${T.palette.name}", by.isEmpty())
        }
    }
    protected fun inAllNine(name: String, palettes: List<Palette> = Palettes.all) {
        var last: Palette? = null
        // Dark and light in turn, so that every change is a big one.
        for (p in palettes.sortedBy { palettes.filter { o -> o.light == it.light }.indexOf(it) }) {
            look(p); last?.let { leftovers(it, name) }; last = p
            if (SHOTS) shots().forEachIndexed { i, b -> save(b, "$name${if (i > 0) "-$i" else ""}", p) }
        }
    }
    /** One picture each, and all nine beside each other. */
    protected fun save(b: android.graphics.Bitmap, name: String, p: Palette) {
        File("build/colours").mkdirs(); write(b, "$name-${p.name.replace(" ", "")}")
        val sheet = sheets.getOrPut(name) { android.graphics.Bitmap.createBitmap(1600, 2 * (320 * b.height / b.width), android.graphics.Bitmap.Config.ARGB_8888) }
        val at = Palettes.all.indexOf(p); val h = sheet.height / 2
        android.graphics.Canvas(sheet).drawBitmap(b, null, android.graphics.Rect(at % 5 * 320, at / 5 * h, at % 5 * 320 + 316, at / 5 * h + h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        write(sheet, "all-$name")
    }
    protected val sheets = HashMap<String, android.graphics.Bitmap>()
    protected fun write(b: android.graphics.Bitmap, name: String) = File("build/colours/$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    protected fun seeded() { MockupSeed.seed(homelab, gpu) }
    protected fun openChat(title: String) {
        until { has(title) || has("PINNED") }
        scrollTo(title); compose.onAllNodes(hasText(title))[0].performClick(); until { hasTag("composer") }; idle()
    }
    /** Row by row, with the main thread let through in between: performScrollToNode asks again and again without that, and on a slow machine never ends. */
    protected fun scrollTo(text: String) { var row = 0; until(30_000) { has(text) || run { if (runCatching { compose.onNodeWithTag("chatList").performScrollToIndex(row) }.isSuccess) row++ else row = 0; false } } }
    protected fun ask(): FakeHermes.Run { val n = homelab.runs.size; compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { homelab.runs.size > n && hasTag("liveLine") }; return homelab.latestRun() }

    protected fun homeWaits(scale: Float = 1f) {
        seeded(); show(scale); openChat("Disk space on ci-1"); ask().approval("a1", "ls", "List"); until { hasTag("approvalCard") }
        compose.onNodeWithContentDescription("Back to chats").performClick()
        until { has("Needs your approval") || (hasTag("chatList") && has("PINNED")) }
        scrollTo("Needs your approval")
        if (scale == 1f) homelab.sessions.values.first { "Tailscale" in it.title.orEmpty() }.let { s -> h.graph.drafts.setText(chatKey("agent-0", s.id), "x"); until { compose.onAllNodes(hasTestTag("draft-${s.id}"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }; idle()
    }
    protected companion object {
        val SHOTS = System.getenv("TALARIA_SHOTS") != null
        const val REPLY = "## Disk space\n\nYou have **54 GB** free, see [the guide](https://example.com/guide) and run `df -h`.\n\n### High: old backups\n\nThey use 38 GB.\n\n### Medium: logs\n\n### Critical: root\n\n> Only a quote.\n\n| Folder | Size |\n|---|---:|\n| backups | 38 GB |\n| logs | 4 GB |\n\n```sh\ndu -sh /backups\n```\n\n- one\n- two https://example.org/"
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ColoursTest : ColoursScreens(mainThreadComposeRule()) {
    // ---- choosing ----

    @Test fun itFollowsThePhoneWhileOpen() {
        show(); assertEquals(Palettes.NightGold, T.palette)
        phone = Configuration.UI_MODE_NIGHT_NO; idle(); assertEquals(Palettes.Marble, T.palette); leftovers(Palettes.NightGold, "home")
        phone = Configuration.UI_MODE_NIGHT_YES; idle(); assertEquals(Palettes.NightGold, T.palette); leftovers(Palettes.Marble, "home")
        look(Palettes.Daylight); phone = Configuration.UI_MODE_NIGHT_YES; idle(); assertEquals("not when a mode is chosen", Palettes.Daylight, T.palette)
    }
    @Test @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi") fun onALightPhoneItStartsLight() { show(); assertEquals(Palettes.Marble, T.palette); leftovers(Palettes.NightGold, "home") }
    /** The first frame: nothing has run yet but the composition itself. */
    @Test fun theFirstFrameAlreadyHasTheChosenColours() {
        h = UiHarness("Homelab" to homelab); apart { h.graph.store.updateSettings { it.copy(look = Look(Look.Mode.Light)) } }
        val seen = mutableListOf<Palette>(); val second = UiHarness("Homelab" to homelab, restartOf = h); assertEquals("before anything has run", Look(Look.Mode.Light), second.graph.look.value)
        compose.setContent { val look by second.graph.look.collectAsState(); TalariaTheme(look) { seen += T.palette } }; idle()
        assertEquals(setOf(Palettes.Marble), seen.toSet())
    }

    /** Every screen in all nine: many big pictures. Only with TALARIA_SHOTS, one test at a time: a whole class of them runs out of memory. */
    private fun onlyForPictures() = org.junit.Assume.assumeTrue(SHOTS)
    @Test fun home() { homeWaits(); inAllNine("home") }
    @Test fun chat() { onlyForPictures(); seeded(); show(); openChat("Fleet security review"); until { hasTag("logHeader") }; inAllNine("chat"); compose.onNodeWithTag("logHeader").performScrollTo().performClick(); idle(); inAllNine("steps") }
    @Test fun reply() { onlyForPictures();
        with(homelab) { newSession("Reply").also { s -> s.addMessage(msg("user", "How full is it?")); s.addMessage(msg("assistant", REPLY)) } }
        show(); openChat("Reply"); until { has("Disk space") }; inAllNine("reply")
        // Links kept with their colours would show here: none of the pictures' other parts is as small.
        look(Palettes.NightGold); look(Palettes.Marble)
        val spans = compose.onAllNodes(hasText("the guide", substring = true)).fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.flatMap { it.spanStyles }.map { it.item.color }.filter { it.alpha > 0f && it != androidx.compose.ui.graphics.Color.Unspecified }
        assertTrue(spans.isNotEmpty()); assertTrue("$spans", spans.all { it == Palettes.Marble.text || it == Palettes.Marble.text2 })
    }
    @Test fun approval() { onlyForPictures();
        seeded(); show(); openChat("Disk space on ci-1"); ask().approval("a1", "rm -rf /var/cache/builds", "Homelab wants to delete old builds."); until { hasTag("approvalCard") }; idle(); inAllNine("approval")
        // Allow is filled, Deny only outlined with red words, whatever the look.
        for (p in Palettes.all) { look(p); val once = pixels("choice-once"); val deny = pixels("choice-deny")
            assertTrue(p.name, once.getValue(p.gold.toArgb()) > once.values.sum() / 2); assertTrue("${p.name} ${deny[p.gold.toArgb()]}", (deny[p.gold.toArgb()] ?: 0) == 0); assertTrue(p.name, (deny[p.fail.toArgb()] ?: 0) > 8) }
    }
    private fun pixels(tag: String): Map<Int, Int> {
        val r = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot; val b = shots()[0]
        return IntArray(r.width.toInt() * r.height.toInt()).also { b.getPixels(it, 0, r.width.toInt(), r.left.toInt(), r.top.toInt(), r.width.toInt(), r.height.toInt()) }.toList().groupingBy { it }.eachCount()
    }
    @Test fun error() { onlyForPictures(); seeded(); show(); openChat("Disk space on ci-1"); ask().finish("failed", output = "", usage = null, error = "The usage limit has been reached", transcript = listOf(homelab.msg("user", "go"))); until { hasTag("errorCard") }; idle(); inAllNine("error") }
    @Test fun question() { onlyForPictures(); seeded(); show(); openChat("Disk space on ci-1"); ask().clarify("q1", "Which hosts should I check?", listOf("web-1 (Recommended)", "db-1"), multi = true); until { hasTag("questionCard") }; idle(); compose.onNodeWithText("db-1").performClick(); idle(); inAllNine("question") }
    @Test fun picker() { onlyForPictures(); seeded(); show(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("picker") }; idle(); compose.onNodeWithTag("picker").performClick(); until { has("claude-haiku-5-5") }; idle(); inAllNine("picker") }
    @Test fun newChat() { onlyForPictures(); seeded(); show(); until { has("Disk space on ci-1") }; compose.onNodeWithTag("newChat").performClick(); until { has("What shall we work on?") }; idle(); inAllNine("new") }
    @Test fun jobs() { onlyForPictures();
        homelab.addJob("aaaaaaaaaaa1", "Morning fleet check", "0 8 * * 1-5", extra = buildJsonObject { put("last_status", "ok") })
        homelab.addJob("aaaaaaaaaaa2", "Backup report", "30 2 * * *", extra = buildJsonObject { put("last_status", "error"); put("last_error", "Backup disk is 97% full") })
        show(screen = Navigator(Screen.Jobs("agent-0"))); until { hasTag("job-aaaaaaaaaaa2") }; idle(); inAllNine("jobs")
    }
    @Test fun settings() { onlyForPictures(); show(screen = Navigator(Screen.Settings)); inAllNine("settings") }
    @Test fun colours() { onlyForPictures(); show(screen = Navigator(Screen.Colours)); for (p in Palettes.all) { look(p); if (SHOTS) save(shots()[0], "colours", p) } }
    @Test fun agents() { onlyForPictures(); show(screen = Navigator(Screen.AgentEdit("agent-0"))); inAllNine("agent") }
    @Test fun lock() { onlyForPictures(); seeded(); show(); h.graph.lock.known.value = true; h.graph.locked.value = true; until { hasTag("unlock") }; idle(); inAllNine("lock") }
    @Test fun dialog() { onlyForPictures(); seeded(); show(); openChat("Disk space on ci-1"); compose.onNodeWithContentDescription("Chat options").performClick(); idle(); inAllNine("menu"); compose.onNodeWithText("Delete…").performClick(); until { has("Delete this chat?") }; idle(); inAllNine("dialog") }
    @Test fun share() { onlyForPictures(); show(); h.graph.shared.value = app.talaria.SharedText("Read this", false, true, emptyList()); until { hasTag("shareSheet") }; idle(); inAllNine("share") }

    // ---- what waits is told by more than a colour ----

    @Test fun whatWaitsIsBolderThanWhatWorks() {
        homeWaits()
        fun weight() = compose.onAllNodes(hasText("Needs your approval", substring = true), useUnmergedTree = true).fetchSemanticsNodes().single().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].let { a -> mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { a.action!!(it) }.single().layoutInput.let { l -> l.text.spanStyles.firstOrNull()?.item?.fontWeight ?: l.style.fontWeight } }
        assertEquals(androidx.compose.ui.text.font.FontWeight.SemiBold, weight())
        compose.onNodeWithTag("newChat").performClick(); until { has("What shall we work on?") && has("Needs your approval") }; idle()
        assertEquals("on a new chat too", androidx.compose.ui.text.font.FontWeight.SemiBold, weight())
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun homeFitsASmallScreenWithHugeText() { homeWaits(2f); compose.onNodeWithTag("newChat").assertIsDisplayed(); inAllNine("small-home", listOf(Palettes.NightGold, Palettes.Marble)) }
}

/** With the ordinary rule: the other one never comes to rest while it scrolls. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ColoursSmallTest : ColoursScreens(androidx.compose.ui.test.junit4.createComposeRule()) {
    // ---- small screens ----

    @Test fun whatIsChosenAppliesAtOnceAndIsKept() {
        show(); compose.fromListMenu("Agents"); idle(); assertFalse("only in the list's menu", has("App settings"))
        compose.onNodeWithContentDescription("Back").performClick(); idle(); compose.fromListMenu("App settings"); idle()
        assertTrue("says what is on, and when", has("Follows your phone: Night Gold when dark, Marble when light")); tap("colours")
        assertTrue(selected("mode-System")); assertTrue(selected("look-Night Gold")); assertTrue(selected("look-Marble")); assertFalse(selected("look-Ember"))
        tap("look-Ember"); until { T.palette === Palettes.Ember }; assertTrue(selected("look-Ember")); assertFalse(selected("look-Night Gold"))
        tap("look-Daylight"); until { selected("look-Daylight") }; assertEquals("it's dark now", Palettes.Ember, T.palette)
        tap("mode-Light"); until { T.palette === Palettes.Daylight }
        compose.onNodeWithContentDescription("Back").performClick(); idle(); assertTrue(has("Daylight"))
        assertEquals(Look(Look.Mode.Light, Palettes.Ember, Palettes.Daylight), apart { h.rawStore.settings.first() }.look)
        // the app is killed and opened again: the first thing it knows
        assertEquals(Look(Look.Mode.Light, Palettes.Ember, Palettes.Daylight), UiHarness("Homelab" to homelab, restartOf = h).graph.look.value)
    }
    @Test fun everyChoiceCanBeHeardAndTapped() {
        show(screen = Navigator(Screen.Colours))
        for (t in Palettes.all.map { "look-${it.name}" } + Look.Mode.entries.map { "mode-$it" }) {
            compose.onNodeWithTag(t).performScrollTo(); val n = compose.onNodeWithTag(t).fetchSemanticsNode(); selected(t)
            assertTrue(t, t.substringAfter('-') in n.config[SemanticsProperties.Text].map { it.text })
            compose.onNodeWithTag(t).getBoundsInRoot().let { assertTrue("$t $it", (it.bottom - it.top).value >= 48) }
        }
    }
    /** Leaving at once doesn't lose it; a full phone says so. */
    @Test fun aFullPhoneSaysSo() {
        h = UiHarness("Homelab" to homelab, wrap = { ds -> object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> { override val data = ds.data
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = throw java.io.IOException("full") } })
        compose.setContent { App(h, 1f, Navigator(Screen.Colours)) }; idle(); compose.onNodeWithTag("look-Ember").performScrollTo().performClick()
        until { has("Couldn't save that.") }; assertTrue(selected("look-Night Gold"))
    }
    private fun small(light: Boolean) {
        show(2f, screen = Navigator(Screen.Colours)); look(if (light) Palettes.Marble else Palettes.NightGold)
        for (t in Palettes.all.map { "look-${it.name}" } + Look.Mode.entries.map { "mode-$it" }) {
            compose.onNodeWithTag(t).performScrollTo().assertIsDisplayed(); compose.onNodeWithTag(t).getBoundsInRoot().let { assertTrue("$t $it", it.left.value >= 0 && it.right.value <= 320.5f && (it.bottom - it.top).value >= 48) }
            val text = compose.onAllNodes(hasText(t.substringAfter('-')), useUnmergedTree = true).fetchSemanticsNodes().map { n -> mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { n.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(it) }.single() }
            assertTrue(t, text.isNotEmpty() && text.none { it.didOverflowHeight || (it.didOverflowWidth && it.size.width >= it.layoutInput.constraints.maxWidth) }); assertTrue("$t: no word is cut in two", text.all { l -> (1 until l.lineCount).all { l.layoutInput.text[l.getLineStart(it) - 1] == ' ' } })
        }
        inAllNine("small-colours", listOf(if (light) Palettes.Marble else Palettes.NightGold))
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun coloursFitASmallScreenWithHugeTextInTheDark() = small(false)
    @Test @Config(qualifiers = "w320dp-h640dp-notnight-xhdpi") fun coloursFitASmallScreenWithHugeTextInTheLight() = small(true)

}

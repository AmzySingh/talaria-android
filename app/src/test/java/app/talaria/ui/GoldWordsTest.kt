package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.common.NewWords
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.SwitchRow
import app.talaria.ui.common.Warning
import app.talaria.ui.theme.Palette
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.0.4: gold words can be tapped, or an agent is waiting; and what can be tapped has an edge that can be seen. On the screens themselves. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class GoldWordsTest : ColoursScreens(mainThreadComposeRule()) {
    private val some = listOf(Palettes.NightGold, Palettes.Graphite, Palettes.Marble)

    private fun tagged(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().first()
    private fun words(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().first()
    /** What is drawn where [n] is, in its own window. */
    private inner class Seen(n: SemanticsNode, around: Float = 0f) {
        val at = n.boundsInRoot.inflate(around); val w = at.width.toInt(); val h = at.height.toInt()
        val px = IntArray(w * h).also { out ->
            val v = (n.root as ViewRootForTest).view
            val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888).also { b -> compose.runOnUiThread { v.draw(android.graphics.Canvas(b)) } }
            b.getPixels(out, 0, w, at.left.toInt(), at.top.toInt(), w, h)
        }
        fun count(c: Color) = c.toArgb().let { argb -> px.count { it == argb } }
        fun across(c: Color) = px.indices.filter { px[it] == c.toArgb() }.map { it % w }.let { if (it.isEmpty()) 0 else it.max() - it.min() + 1 }
        /** On the left side, half way down. */
        fun edge() = Color(px[h / 2 * w])
        fun edgeIs(c: Color) = c.toArgb().let { argb -> (0..3).any { px[h / 2 * w + it] == argb } }
    }
    private fun layout(n: SemanticsNode) = mutableListOf<TextLayoutResult>().also { l -> compose.runOnUiThread { n.config[SemanticsActions.GetTextLayoutResult].action!!(l) } }.single()

    private fun warns(where: String, n: SemanticsNode, p: Palette) {
        val s = Seen(n); assertEquals("$where, ${p.name}: no gold", 0, s.count(p.gold)); assertTrue("$where, ${p.name}: the sign ${s.count(p.amber)}", s.count(p.amber) > 4)
        assertEquals("$where, ${p.name}: quiet words", p.text2, layout(n).layoutInput.style.color)
    }

    @Test fun whatIsSharedWarnsQuietly() {
        show(); h.graph.shared.value = app.talaria.SharedText("Read this", cut = true, defused = true); until { hasTag("shareSheet") }; idle()
        for (p in some) { look(p); warns("too long", words("It was too long"), p); warns("switched off", words("They are switched off"), p); assertTrue("${p.name}: still to tap", Seen(words("Save for later")).count(p.gold) > 4) }
    }
    @Test fun anAgentsTroubleWarnsQuietly() {
        homelab.healthChecks = buildJsonObject { put("disk", buildJsonObject { put("status", "ok"); put("used_percent", 96.0) }) }
        h = UiHarness("Local" to homelab); compose.setContent { App(h, 1f, null) }; until { hasTag("newChat") }; idle()
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; compose.onNodeWithTag("picker").performClick(); until { compose.onAllNodes(hasTestTag("agentWarning-agent-0"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }; idle()
        for (p in some) { look(p); warns("picker", tagged("agentWarning-agent-0"), p) }
    }
    @Test fun aDraftIsAmberAndTheChosenFilterIsWhite() {
        homeWaits(); val draft = compose.onAllNodes(hasText("Draft"), useUnmergedTree = true).fetchSemanticsNodes().first { it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith("draft-") }.config[SemanticsProperties.TestTag]
        for (p in some) { look(p)
            assertEquals(p.name, p.amber, layout(tagged(draft)).layoutInput.style.color)
            assertEquals("${p.name}: what waits stays gold", true, Seen(words("Needs your approval")).count(p.gold) > 4)
            val all = layout(words("All")).layoutInput.style; assertEquals(p.name, p.text to FontWeight.SemiBold, all.color to all.fontWeight)
            val other = layout(words("AtomGPU")).layoutInput.style; assertTrue(p.name, other.color == p.text2 && other.fontWeight != FontWeight.SemiBold)
            val chip = Seen(compose.onAllNodes(hasText("All")).fetchSemanticsNodes().first()); val ground = p.goldTint.compositeOver(p.bg)
            assertTrue("${p.name}: its ground tells it, ${chip.count(ground)}", chip.px.count { near(Color(it), ground) } > chip.px.size / 3)
        }
    }
    /** Bolder words are wider: there is always room for them. */
    @Test fun nothingMovesWhenAnotherIsChosen() {
        seeded(); show()
        // An agent still being looked at says "checking…" on its chip after a while, and that makes it wider.
        until { hasTag("filter-AtomGPU") && h.graph.health.status.value.let { all -> all.size == 2 && all.values.none { it.reach == app.talaria.ui.agents.Reach.Checking } } }; idle()
        fun places() = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.RadioButton)).fetchSemanticsNodes().map { it.boundsInRoot }
        val before = places(); assertTrue("${before.size}", before.size >= 3)
        compose.onNodeWithTag("filter-AtomGPU").performClick(); idle()
        assertEquals(FontWeight.SemiBold, layout(words("AtomGPU")).layoutInput.style.fontWeight); assertEquals(before, places())
    }
    /** Large text on a narrow phone: words that fit on one line, but not when they are bolder, have the bolder ones' room from the start. */
    @Test @Config(qualifiers = "w320dp-h800dp-night-xhdpi") fun aChipKeepsItsSizeAlsoWhereOnlyTheBolderWordsWrap() {
        var wide by mutableFloatStateOf(240f)
        compose.setContent { val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) { TalariaTheme { Column(Modifier.width(wide.dp)) {
                SelectChip("Every weekday morning", false, {}, Modifier.testTag("unchosen")); SelectChip("Every weekday morning", true, {}, Modifier.testTag("chosen"))
            } } }
        }
        var only = 0; val moved = mutableListOf<String>()
        while (wide <= 320f) { compose.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; idle()
            val (a, b) = listOf("unchosen", "chosen").map { tagged(it).boundsInRoot.size }; if (a != b) moved += "$wide: $a, $b"
            val (one, two) = compose.onAllNodes(hasText("Every weekday morning"), useUnmergedTree = true).fetchSemanticsNodes().filter { SemanticsActions.GetTextLayoutResult in it.config }.map { layout(it).lineCount }; if (one < two) { only++
                val s = Seen(tagged("unchosen")); val rows = (0 until s.h).filter { y -> (0 until s.w).any { x -> s.px[y * s.w + x] == T.text2.toArgb() } }
                assertTrue("$wide: in the middle, ${rows.first()} above and ${s.h - 1 - rows.last()} below", kotlin.math.abs(rows.first() - (s.h - 1 - rows.last())) <= 16)
            }
            wide += 0.5f
        }
        assertTrue("some widths where only the bolder words wrap", only > 0); assertEquals(emptyList<String>(), moved)
    }
    private fun near(a: Color, b: Color) = listOf(a.red - b.red, a.green - b.green, a.blue - b.blue).all { kotlin.math.abs(it) <= 1.5f / 255 }

    @Test fun aQuestionsChoicesHaveAnEdgeAndRecommendedIsQuiet() {
        seeded(); show(); openChat("Disk space on ci-1"); ask().clarify("q1", "Which hosts?", listOf("web-1 (Recommended)", "db-1"), multi = true); until { hasTag("questionCard") }; idle()
        val chosen = compose.onAllNodes(hasText("web-1", substring = true)).fetchSemanticsNodes().first { SemanticsActions.OnClick in it.config }
        val other = compose.onAllNodes(hasText("db-1")).fetchSemanticsNodes().first { SemanticsActions.OnClick in it.config }
        for (p in some) { look(p)
            assertEquals(p.name, 0, Seen(tagged("recommended")).count(p.gold)); assertEquals(p.name, p.text2, layout(tagged("recommended")).layoutInput.style.color)
            for (n in listOf(chosen, other)) assertTrue("${p.name} ${Seen(n).edge()}", Seen(n).edgeIs(p.lineTap))
        }
    }
    @Test fun denyHasAnEdgeAndTheCardsStandsOutMore() {
        seeded(); show(); openChat("Disk space on ci-1"); ask().approval("a1", "ls", "List"); until { hasTag("approvalCard") }; idle()
        for (p in some + Palettes.Lilac) { look(p); assertTrue("${p.name}: Deny", Seen(tagged("choice-deny")).edgeIs(p.lineTap))
            assertTrue("${p.name}: the card", Seen(tagged("approvalCard"), around = 28f).edgeIs(p.askBorder)) } // its tag is on what is within its 14 dp
    }

    /** An answer card's buttons: the edge of what can be tapped, and half of it while they rest. */
    @Test fun anAnswerCardsButtonsToo() {
        h = UiHarness("Local" to homelab); apart { h.graph.store.updateSettings { it.copy(look = app.talaria.ui.theme.Look(app.talaria.ui.theme.Look.Mode.Dark)) } }
        compose.setContent {
            val look by h.graph.look.collectAsState()
            TalariaTheme(look) { Column(Modifier.fillMaxSize().background(T.bg).padding(16.dp)) {
                for (state in listOf(app.talaria.ui.chat.CardState(live = true), app.talaria.ui.chat.CardState(rests = true)))
                    app.talaria.ui.chat.CardView(app.talaria.history.AnswerCard("Disk", listOf("Used" to "94%"), listOf("Show me the list")), state, { 0 }, {}, {})
            } }
        }
        idle()
        for (p in Palettes.all) { look(p)
            assertTrue("${p.name}: live", Seen(tagged("cardButton0")).edgeIs(p.lineTap))
            val rest = Seen(tagged("cardRest0")); val edge = if (p.light) p.lineTap else p.lineTap.copy(alpha = 0.5f).compositeOver(p.bg)
            assertTrue("${p.name}: at rest ${rest.edge()}", (0..3).any { near(Color(rest.px[rest.h / 2 * rest.w + it]), edge) })
        }
    }

    /** The parts by themselves: in every look, and what grows with the text. */
    @Test fun theSharedParts() {
        var scale by mutableFloatStateOf(1f)
        h = UiHarness("Local" to homelab); apart { h.graph.store.updateSettings { it.copy(look = app.talaria.ui.theme.Look(app.talaria.ui.theme.Look.Mode.Dark)) } }
        compose.setContent {
            val look by h.graph.look.collectAsState(); val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme(look) {
                Column(Modifier.fillMaxSize().background(T.bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Warning("Nothing is wrong yet, but these words go on for more than one line of a narrow phone.", Modifier.testTag("warning"))
                    Warning("12 of 20 characters", Modifier.testTag("fine"), warns = false)
                    NewWords("3 new steps since you looked", Modifier.testTag("new"), fontSize = 13.5.sp)
                    PillButton("On", {}, Modifier.testTag("on")); PillButton("Off", {}, Modifier.testTag("off"), enabled = false)
                    SelectChip("One", true, {}, Modifier.testTag("chosen")); SelectChip("Two", false, {}, Modifier.testTag("unchosen"))
                    androidx.compose.foundation.layout.Box(Modifier.testTag("box")) { TickBox(false) }
                    SwitchRow("Title", "Words", false, "switch") {}
                }
            } }
        }
        idle()
        for (p in Palettes.all) { look(p)
            warns("warning", tagged("warning"), p)
            assertEquals("${p.name}: nothing wrong, no sign", 0, Seen(tagged("fine")).count(p.amber)); assertEquals(p.name, p.text3, layout(tagged("fine")).layoutInput.style.color)
            val dot = Seen(tagged("new")); assertTrue("${p.name}: a gold dot, 6 dp wide: ${dot.across(p.gold)}", dot.across(p.gold) in 9..13); assertEquals(p.name, p.text2, layout(tagged("new")).layoutInput.style.color)
            assertTrue("${p.name} button", Seen(tagged("on")).edgeIs(p.lineTap)); assertTrue("${p.name} chip", Seen(tagged("unchosen")).edgeIs(p.lineTap)); assertTrue("${p.name} tick box", Seen(tagged("box")).edgeIs(p.lineTap))
            assertTrue("${p.name} switch", Seen(tagged("switch")).count(p.lineTap) > 40)
            val faded = Seen(tagged("off")); if (p.light) assertTrue(p.name, faded.edgeIs(p.lineTap)) else assertTrue("${p.name}: as faded as its words", (0..3).any { near(Color(faded.px[faded.h / 2 * faded.w + it]), p.lineTap.copy(alpha = 0.5f).compositeOver(p.bg)) })
            val s = Seen(tagged("chosen")); assertTrue(p.name, s.edgeIs(p.gold)); val name = layout(words("One")).layoutInput.style; assertEquals(p.name, p.text to FontWeight.SemiBold, name.color to name.fontWeight)
        }
        // One stop: the words' own, with the sign in it.
        val n = tagged("warning"); assertTrue(n.children.isEmpty()); assertTrue("the sign is within what is touched", layout(n).size.width < n.size.width - 40)
        look(Palettes.NightGold); val small = Seen(tagged("warning")).across(T.amber); scale = 2f; idle(); val large = Seen(tagged("warning")).across(T.amber)
        assertTrue("it grows with the text: $small, $large", large > small * 1.8f)
    }
}

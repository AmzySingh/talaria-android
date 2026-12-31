package app.talaria.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import app.talaria.data.AgentConfig
import app.talaria.ui.agents.AgentStatus
import app.talaria.ui.agents.Reach
import app.talaria.ui.agents.dotColor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Settings → Colours: every text can be read on everything it stands on, in all ten looks, and no colour is left outside them. */
class PaletteTest {
    @After fun back() { T.palette = Palettes.NightGold }

    /** Text, and every surface it appears on. A new place for a text gets its line here. */
    private fun pairs(p: Palette): List<Triple<String, Color, Color>> {
        val tintOnBg = p.goldTint.compositeOver(p.bg); val tintOnSheet = p.goldTint.compositeOver(p.surface); val tintOnCard = p.goldTint.compositeOver(p.raised)
        fun on(name: String, fg: Color, vararg bgs: Pair<String, Color>) = bgs.map { Triple("$name on ${it.first}", fg, it.second) }
        val bg = "bg" to p.bg; val surface = "surface" to p.surface; val surface2 = "surface2" to p.surface2; val surface3 = "surface3" to p.surface3
        val raised = "raised" to p.raised; val code = "code" to p.codeBg; val bubble = "bubble" to p.bubble; val err = "error" to p.errorBg
        val tBg = "tint/bg" to tintOnBg; val tSheet = "tint/surface" to tintOnSheet; val tCard = "tint/raised" to tintOnCard
        val chosen = "chosen" to p.chosen; val row = "chosenRow" to p.chosenRow
        val sev = listOf("critical" to p.sevCritical, "high" to p.sevHigh, "medium" to p.sevMedium, "low" to p.sevLow)
        return on("text", p.text, bg, surface, surface2, surface3, raised, code, bubble, err, tBg, tSheet, tCard, chosen, row) +
            on("text2", p.text2, "unread bubble" to p.bubble.copy(alpha = 0.5f).compositeOver(p.bg), bg, surface, surface2, surface3, raised, code, bubble, err, tBg, tSheet, tCard, chosen) +
            on("text3", p.text3, bg, surface, surface2, surface3, raised, code, bubble, tBg, tSheet, chosen) +
            on("heading", p.heading, bg, surface) + on("note", p.note, bg) + on("placeholder", p.placeholder, surface, surface2) +
            on("gold", p.gold, bg, surface, surface2, surface3, raised, code, bubble, tBg, tSheet, tCard, chosen) +
            on("ok", p.ok, bg, surface, raised, surface2, code) + on("fail", p.fail, bg, surface, surface2, raised, err, bubble, code, tCard) + on("amber", p.amber, bg, surface, surface3, raised, chosen) +
            // The lines of a file change, their signs, the marks of what can't be seen, and the words in the gap.
            on("text", p.text, "added" to p.added, "removed" to p.removed) + on("ok", p.ok, "added" to p.added) + on("fail", p.fail, "added" to p.added, "removed" to p.removed) + on("amber", p.amber, code) +
            on("onGold", p.onGold, "gold" to p.gold) + on("bg", p.bg, "text" to p.text) + // filled buttons, toasts
            sev.flatMap { (n, s) -> on(n, s.first, "its tint" to s.second.compositeOver(p.bg), "its tint/surface" to s.second.compositeOver(p.surface)) } +
            T.tiles.mapIndexed { i, c -> Triple("letter on tile $i", p.bg, c) }
    }
    private fun faded(p: Palette, c: Color) = Color(p.bg.red + (c.red - p.bg.red) * p.fade, p.bg.green + (c.green - p.bg.green) * p.fade, p.bg.blue + (c.blue - p.bg.blue) * p.fade)

    @Test fun everyTextIsReadableInAllTen() {
        assertEquals(10, Palettes.all.size)
        val low = Palettes.all.flatMap { p -> T.palette = p; pairs(p).filter { contrast(it.second, it.third) < READABLE }.map { "${p.name}: ${it.first} ${contrast(it.second, it.third)}" } }
        assertEquals("", low.joinToString("\n"))
    }
    /** An added and a removed line of a file change stand out from the unchanged ones, each in its own colour; the sign in front of it says the same. */
    @Test fun aChangedLineStandsOut() = Palettes.all.forEach { p ->
        for (c in listOf(p.added, p.removed)) assertTrue("${p.name} ${contrast(c, p.codeBg)}", contrast(c, p.codeBg) >= 1.15f)
        assertTrue(p.name, p.removed.red - p.removed.green > p.codeBg.red - p.codeBg.green + 0.03f && p.added.green - p.added.red > p.codeBg.green - p.codeBg.red + 0.03f)
    }
    /** VIS-2: a card stands out from the page in every look: lighter in the dark, white in the light. */
    @Test fun aCardStandsOutFromThePage() = Palettes.all.forEach { p -> assertTrue("${p.name} ${contrast(p.raised, p.bg)}", contrast(p.raised, p.bg) >= 1.05f) }

    /** 0.0.3: a reply's card is quieter than an approval, whose edge is its look's own colour. On true black it is only an outline. */
    @Test fun anApprovalStandsOutFromTheReplies() = Palettes.all.forEach { p ->
        assertEquals(p.name, if (p.bg == Color.Black) Color.Transparent else p.surface, p.reply)
        assertTrue("${p.name} ${contrast(p.askBorder, p.raised)}", contrast(p.askBorder, p.raised) >= 2f && contrast(p.askBorder, p.raised) > 1.5f * contrast(p.lineSoft, p.surface))
    }
    /** 0.0.4: the edge of what can be tapped is seen on every card in a dark look, as near to `line` as that allows; the light looks keep theirs. */
    @Test fun whatCanBeTappedHasAnEdgeThatCanBeSeen() {
        for (p in Palettes.dark) for ((n, on) in listOf("a card" to p.raised, "the page" to p.bg, "a sheet" to p.surface)) assertTrue("${p.name} on $n ${contrast(p.lineTap, on)}", contrast(p.lineTap, on) >= 3f)
        for (p in Palettes.dark) assertTrue("${p.name}: no louder than that ${contrast(p.lineTap, p.raised)}", contrast(p.lineTap, p.raised) < 3.1f && contrast(p.lineStrong, p.raised) < 1.6f)
        fun hex(c: Color) = "%06X".format(c.toArgb() and 0xFFFFFF)
        assertEquals("636162 6F6A77", hex(Palettes.NightGold.lineTap) + " " + hex(Palettes.Lilac.lineTap))
        assertEquals("the light looks are as they were", "D0C4B0 D0C4B0 BFCCDE BFCCDE", Palettes.light.joinToString(" ") { hex(it.lineStrong) + " " + hex(it.lineTap) })
    }
    /** 0.0.4: the same on an error's card, where the edge stays reddish and quieter than Deny's red words. In the light it was clear enough. */
    @Test fun anErrorsButtonsHaveAnEdgeThatCanBeSeen() = Palettes.all.forEach { p ->
        val c = contrast(p.errorTap, p.errorBg); val said = "${p.name} $c"
        if (p.light) { assertEquals(said, p.errorLine, p.errorTap); assertTrue(said, c >= 1.6f) } else assertTrue(said, c >= 3f && c < 3.1f && contrast(p.errorLine, p.errorBg) < 1.8f)
        assertTrue("$said: reddish", p.errorTap.red > p.errorTap.green && p.errorTap.red > p.errorTap.blue)
        assertTrue("$said: quieter than Deny ${contrast(p.fail, p.raised)}", contrast(p.errorTap, p.raised) < 0.6f * contrast(p.fail, p.raised))
    }
    /** A look whose colours never get there still opens, with the strongest edge they give. (The looks there are all do: above.) */
    @Test fun coloursThatNeverStandOutGiveTheStrongest() = assertEquals(Color(0xFF202020), clearEdge(Color(0xFF101010), Color(0xFF202020), Color(0xFF101010), SEEN))
    /** 0.0.4: an approval's own edge still stands out most, also from its buttons'. Only Lilac's had to be a little stronger for that. */
    @Test fun anApprovalStandsOutFromItsButtons() = Palettes.all.forEach { p ->
        assertTrue("${p.name} ${contrast(p.askBorder, p.raised)} ${contrast(p.lineTap, p.raised)}", contrast(p.askBorder, p.raised) >= 1.1f * contrast(p.lineTap, p.raised))
        if (p == Palettes.Lilac) assertEquals("FF8663B1", "%08X".format(p.askBorder.toArgb())) else assertEquals(p.name, Color(p.raised.red + (p.gold.red - p.raised.red) * 0.55f, p.raised.green + (p.gold.green - p.raised.green) * 0.55f, p.raised.blue + (p.gold.blue - p.raised.blue) * 0.55f), p.askBorder)
    }
    /** 0.0.4: a chosen filter has no edge and its words are no longer the look's colour: its ground still tells it from the page, in Graphite too. */
    @Test fun aChosenFilterStandsOutFromThePage() = Palettes.all.forEach { p -> val c = contrast(p.goldTint.compositeOver(p.bg), p.bg); assertTrue("${p.name} $c", c >= 1.1f) }

    /** 0.0.3: the light on the box's edge is shades of the look's own colour, from dark to light; Lilac has the four of its picture. */
    @Test fun theEdgesLightIsTheLooksOwn() = Palettes.all.forEach { p ->
        if (p == Palettes.Lilac) return@forEach assertEquals(listOf("6200EE", "7C4DFF", "BB86FC", "E040FB"), p.glow.map { "%06X".format(it.toArgb() and 0xFFFFFF) })
        assertEquals(p.name, 4, p.glow.size); assertTrue(p.name, p.gold in p.glow)
        assertEquals("${p.name}: from dark to light", p.glow.sortedBy { contrast(it, Color.Black) }, p.glow)
        for (c in p.glow) if (hue(p.gold) != 0f) assertEquals("${p.name}: one colour", hue(p.gold), hue(c), 2.5f)
        if (p.light) assertTrue("${p.name} looks meant", contrast(p.glow[0], p.bg) >= 3f && contrast(p.gold, p.bg) >= 3f)
    }
    /** What an agent says on the way is shown paler: everything in it still has to be readable. */
    @Test fun fadedWordsStayReadable() = Palettes.all.forEach { p ->
        for (on in listOf(p.bg, p.surface, p.codeBg)) for (fg in listOf(p.text, p.text2, p.text3, p.heading)) assertTrue("${p.name} ${contrast(faded(p, fg), faded(p, on))}", contrast(faded(p, fg), faded(p, on)) >= READABLE)
        assertTrue(contrast(faded(p, p.text2), faded(p, p.surface3)) >= READABLE)
    }
    /** A pinned copy due for another look is paler too, over its card. */
    @Test fun aFadedPinStaysReadable() = Palettes.all.forEach { p -> T.palette = p
        val a = app.talaria.ui.chat.copyAlpha(due = true); fun over(c: Color) = c.copy(alpha = a).compositeOver(p.surface)
        for ((n, fg) in listOf("text" to p.text, "text2" to p.text2, "text3" to p.text3, "heading" to p.heading)) assertTrue("${p.name} $n ${contrast(over(fg), p.surface)}", contrast(over(fg), p.surface) >= READABLE)
        for ((n, fg) in listOf("text" to p.text, "text3" to p.text3)) assertTrue("${p.name} $n in code ${contrast(over(fg), over(p.codeBg))}", contrast(over(fg), over(p.codeBg)) >= READABLE)
    }
    /** Selected text: the mark lies over whatever the text stands on. */
    @Test fun selectedTextStaysReadable() = Palettes.all.forEach { p ->
        for ((n, on) in listOf("bg" to p.bg, "surface" to p.surface, "surface2" to p.surface2, "surface3" to p.surface3, "code" to p.codeBg, "bubble" to p.bubble)) {
            val marked = p.gold.copy(alpha = SELECTED).compositeOver(on); assertTrue("${p.name} text on $n ${contrast(p.text, marked)}", contrast(p.text, marked) >= READABLE)
            if (n != "bubble" && n != "surface3") assertTrue("${p.name} text2 on $n ${contrast(p.text2, marked)}", contrast(p.text2, marked) >= READABLE)
        }
    }
    /** What can't be tapped now can still be read in the light (in the dark it is as it was in 1.6). */
    @Test fun whatIsOffCanBeReadInTheLight() = Palettes.light.forEach { p -> for (on in listOf(p.bg, p.surface, p.raised)) assertTrue(p.name, contrast(p.text3, on) >= READABLE) }
    /** Not text: 3:1. An unreachable agent also says so in words. */
    @Test fun greyDotsCanBeSeen() = Palettes.all.forEach { p -> for (on in listOf(p.bg, p.surface, p.chosen)) assertTrue("${p.name} ${contrast(p.grey, on)}", contrast(p.grey, on) >= 3f) }

    @Test fun nightGoldIsTodaysColoursExactly() {
        fun hex(c: Color) = "%08X".format(c.toArgb())
        val p = Look().dark
        assertEquals("FF07070D FF0F0F18 FF13131D FF161622 FF12121C FF0B0B13 FF1A1A26 FF22222F FF1C1C28 FF1F1F2C FF2A2A3A FF24243A", listOf(p.bg, p.surface, p.surface2, p.surface3, p.raised, p.codeBg, p.bubble, p.line, p.lineSoft, p.lineCard, p.lineStrong, p.logRule).joinToString(" ", transform = ::hex))
        assertEquals("FFE8E4DC FFC9C5BD FF9A968E FFA8A49C FF8F8B84 FFFFD700 1AFFD700 FF3A3420", listOf(p.text, p.text2, p.text3, p.note, p.placeholder, p.gold, p.goldTint, p.goldBorder).joinToString(" ", transform = ::hex))
        assertEquals("FF5EEAD4 FFA5B4FC FF5EEAD4 FFFB7185 FFFDBA74 FF6B6860 FF170F14 FF3A1F2A A8030308", listOf(p.local, p.cloud, p.ok, p.fail, p.amber, p.grey, p.errorBg, p.errorBorder, p.scrim).joinToString(" ", transform = ::hex))
        assertEquals("FFFDA4AF 24FB7185 FFFDBA74 21FDBA74 FFFDE68A 1CFDE68A FFC9C5BD 1AC9C5BD", listOf(p.sevCritical, p.sevHigh, p.sevMedium, p.sevLow).joinToString(" ") { hex(it.first) + " " + hex(it.second) })
        // what stood in the screens themselves
        assertEquals("FFFFFFFF FF07070D FF2E2E3E FF14141E FF171722 FF3A2A33", listOf(p.heading, p.onGold, p.handle, p.chosen, p.chosenRow, p.errorLine).joinToString(" ", transform = ::hex))
        assertEquals("FF5EEAD4 FFA5B4FC FFF0B37E FFF3A6C0 FF93C5FD FFC4B5FD", T.tiles.joinToString(" ", transform = ::hex))
    }
    /** The approved values are the ones in the app. Night Gold is today's, which the mock-up only came close to. */
    @Test fun theMockUpsValuesAreKept() {
        val file = Json.parseToJsonElement(File("../docs/design/palettes/palettes.json").readText()).jsonArray.map { it.jsonObject }
        assertEquals(Palettes.all.map { it.name }, file.map { it["n"]!!.jsonPrimitive.content })
        for ((p, j) in Palettes.all.zip(file).drop(1)) {
            val t = j["t"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
            val mine = mapOf("bg" to p.bg, "surface" to p.surface, "surface2" to p.surface3, "code" to p.codeBg, "bubble" to p.bubble, "line" to p.line, "text" to p.text, "text2" to p.text2, "text3" to p.text3, "accent" to p.gold, "onaccent" to p.onGold,
                "a1" to p.local, "a2" to p.cloud, "ok" to p.ok, "fail" to p.fail, "errbg" to p.errorBg, "errline" to p.errorBorder, "amber" to p.amber, "badge" to p.sevCritical.first)
            assertEquals(p.name, t, mine.mapValues { "#%06x".format(it.value.toArgb() and 0xFFFFFF) })
        }
    }
    /** What the phone shows before the app can draw is each look's own background. */
    @Test fun theStartColoursAreTheLooksOwn() {
        val res = File("src/main/res/values/colors.xml").readText()
        for (p in Palettes.all) assertTrue(p.name, "name=\"bg_${p.name.replace(" ", "").lowercase()}\">#%08X<".format(p.bg.toArgb()) in res)
        val night = File("src/main/res/values-night/themes.xml").readText(); val day = File("src/main/res/values/themes.xml").readText()
        for (d in Palettes.dark) for (l in Palettes.light) {
            val name = "name=\"Splash.${l.name}.${d.name.replace(" ", "")}\""
            assertTrue("$name by night", night.lines().single { name in it }.contains("bg_${d.name.replace(" ", "").lowercase()}<"))
            assertTrue("$name by day", day.lines().single { name in it }.contains("bg_${l.name.lowercase()}<"))
        }
        val all = Look.Mode.entries.flatMap { m -> Palettes.dark.flatMap { d -> Palettes.light.map { l -> Look(m, d, l) } } }
        assertEquals("every choice has its own", 16 + 8 + 2, all.map(::startTheme).distinct().size)
        for (d in Palettes.dark) assertEquals("R.style.Splash_${d.name.replace(" ", "")}", startTheme(Look(Look.Mode.Dark, d)), app.talaria.R.style::class.java.getField("Splash_" + d.name.replace(" ", "")).getInt(null))
    }

    // ---- agents ----

    private fun hue(c: Color): Float { val (r, g, b) = c; val hi = maxOf(r, g, b); val d = hi - minOf(r, g, b); return if (d == 0f) 0f else (60 * (when (hi) { r -> (g - b) / d; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }) + 360) % 360 }
    @Test fun inTheDarkAnAgentKeepsItsColourAndInTheLightItIsADarkerShadeOfItself() = Palettes.light.forEach { p ->
        for (d in Palettes.dark) for (c in T.agentPalette) assertEquals(Color(c), d.agent(c))
        for (c in T.agentPalette) {
            val shown = p.agent(c)
            for (on in listOf(p.bg, p.surface, p.surface3, p.raised, p.chosen)) assertTrue("${p.name} ${"%X".format(c)}", contrast(shown, on) >= READABLE)
            assertEquals("same hue", hue(Color(c)), hue(shown), 2.5f)
        }
        assertEquals("still eight different ones", 8, T.agentPalette.map { p.agent(it) }.distinct().size)
    }
    @Test fun onlyWhatIsShownChanges() {
        val a = AgentConfig("a", "Homelab", "x", T.agentPalette[0]); T.palette = Palettes.Marble
        assertEquals(Palettes.Marble.agent(a.color), dotColor(a, AgentStatus(Reach.Online))); assertEquals(T.agentPalette[0], a.color)
        assertEquals("the choices are the same ones", 0xFF5EEAD4, T.agentPalette[0]); assertNotEquals(Color(a.color), dotColor(a, null))
    }

    /** Never by colour alone, but the colours are far apart too. */
    @Test fun allowAndDenyAreNotAlike() = Palettes.all.forEach { p ->
        val (h, s) = hue(p.fail) to p.fail; assertTrue("${p.name}: Deny is red, $h", h > 330 || h < 15)
        assertTrue(p.name, listOf(p.gold.red - s.red, p.gold.green - s.green, p.gold.blue - s.blue).sumOf { Math.abs(it).toDouble() } > 0.28)
    }

    // ---- nothing outside the theme ----

    private val sources = File("src/main/java").walk().filter { it.extension == "kt" && "theme" !in it.parentFile.name }.toList()
    private fun lines() = sources.flatMap { f -> f.readLines().filterNot { it.trim().startsWith("import ") || it.trim().startsWith("*") || it.trim().startsWith("//") }.map { f.name to it.trim() } }
    @Test fun noColourIsWrittenOutsideTheTheme() {
        assertTrue(sources.size > 50)
        val bad = lines().filter { (f, l) ->
            Regex("""Color\(\s*(0x|red)|#[0-9A-Fa-f]{6}\b|parseColor|Color\.(White|Black|Red|Green|Blue|Gray|LightGray|DarkGray|Yellow|Cyan|Magenta)\b""").containsMatchIn(l) &&
                !(f == "Icons.kt" && "SolidColor(Color.White)" in l) // a shape's mask: StrokeIcon tints it
        }
        assertEquals("", bad.joinToString("\n"))
        assertEquals("an agent's own colour goes through T.agent", "", lines().filter { (_, l) -> Regex("""(?:[^.]|graphics\.)\bColor\((\w+\.)?(color|c)\)""").containsMatchIn(l) }.joinToString("\n"))
    }
    /**
     * 0.0.4: gold words can be tapped, or an agent is waiting for the owner. Nothing else: a warning is a [app.talaria.ui.common.Warning]. A new gold
     * word gets its line here, and with it the question which of the two it is.
     */
    @Test fun goldWordsMeanOneThing() {
        val tap = """
            ChatListScreen.kt Show ${'$'}folded more
            TopLine.kt returnTo
            Conversation.kt Show the whole chat, with summarised messages
            LatestNavigation.kt Retry
            AgentScreens.kt Where do I find these?
            ApprovalDesk.kt MORE_BELOW
            CardView.kt Undo
            CollectedScreen.kt Keep it
            Composer.kt Undo
            GetMoreScreen.kt Add
            HelperReport.kt Show less
            JobsScreen.kt Last run
            JobsScreen.kt Add a note for this run
            ListTop.kt Details
            MarkdownView.kt Wrap
            MatchingResultsSheet.kt Show all
            NeedsYou.kt Show
            PickerSheet.kt Ask ${'$'}{o.name} instead
            ProjectRoom.kt confirmLabel
            ShareSheet.kt Choose another chat…
            ShareSheet.kt if (keeping)
            SlashMenu.kt c.cmd
            StepBody.kt Show all · ${'$'}{
            StepsSheet.kt failedWords(failed)
            Toast.kt OK
            Turns.kt if (opened)
            Turns.kt All steps
            Widgets.kt confirm
            Widgets.kt confirm
        """
        val waits = """
            ApprovalHeader.kt val color = if (last)
            ChatListScreen.kt val ink = when
            Composer.kt Waiting for you · tap to see
            Composer.kt Your answer
            NeedsYou.kt ${'$'}{agent?.name ?:
            NeedsYou.kt rememberTimeToAnswer(
            NewChat.kt app.talaria.run.rowWords(run, agentName)
            Waiting.kt words
        """
        val wanted = (tap + waits).lines().map { it.trim() }.filter { it.isNotEmpty() }.map { it.substringBefore(' ') to it.substringAfter(' ') }
        val left = wanted.toMutableList()
        // What is gold and has no words: marks, edges, grounds, the cursor.
        val wordless = Regex("""cursorBrush = \S*SolidColor\(T\.gold\)|fill == T\.gold|fill = T\.gold|colors = SwitchDefaults.*|setColor\(T\.gold|val (gold|light) = (SolidColor\()?T\.gold|(background|border|drawRoundRect)\((1(\.5)?\.dp, |2\.dp, )?(if \((\w+)\) )?T\.gold[^)]*|background = if \([^)]*\) (T\.surface3 else )?T\.gold|(StrokeIcon|Spinner|Dot)\([^)]*T\.gold|color: Color = T\.gold|Said\(null, T\.gold""")
        val more = lines().filter { (_, l) -> "T.gold" in l.replace(Regex("T\\.gold(Tint|Border)"), "").replace(wordless, "").replace("T.gold.copy(alpha = 0.4f)", "") }
            .filterNot { (f, l) -> left.firstOrNull { it.first == f && it.second in l }?.let(left::remove) == true }
        assertEquals("a gold word that isn't on the list", "", more.joinToString("\n") { "${it.first}: ${it.second.take(160)}" })
        assertEquals("on the list, but not in the app", "", left.joinToString("\n"))
    }
    /** A kept colour is the last look's: no top-level val, and no remember that doesn't know of the palette. */
    @Test fun noColourIsKept() {
        val c = """(\bT\.(?!agentPalette)(?!pill|card|bubbleShape|chip|small|row|code\b|sheet)[a-z]|\b(Label|MonoStyle|cardTitle|cardBody|linkSpan|pillSpan)\b)"""
        val bad = sources.flatMap { f ->
            f.readLines().filter { l -> (Regex("^(private |internal |public )?va[lr] \\w+(: [\\w<>]+)? = ").containsMatchIn(l) && Regex(c).containsMatchIn(l)) ||
                (Regex("\\b(remember|derivedStateOf|lazy|staticCompositionLocalOf|compositionLocalOf)\\b[^{]*\\{[^}]*$c").containsMatchIn(l) && "T.palette)" !in l) }.map { "${f.name}: ${it.trim()}" }
        }
        assertEquals("", bad.joinToString("\n"))
        val md = File("src/main/java/app/talaria/markdown/MarkdownView.kt").readText()
        assertTrue("a reply's links are cached with their colours", "remember(text, ctx, growing, T.palette) { inline(" in md)
    }
}

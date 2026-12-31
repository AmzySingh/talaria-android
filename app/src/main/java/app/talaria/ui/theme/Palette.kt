package app.talaria.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Every colour of one look (docs/SPEC.md §5.1). Screens read them through [T]. */
@Immutable
class Palette(
    val name: String, val about: String, val light: Boolean,
    val bg: Color, val surface: Color, val surface2: Color, val surface3: Color, val raised: Color, val codeBg: Color, val bubble: Color,
    val line: Color, val lineSoft: Color, val lineCard: Color, val lineStrong: Color, val logRule: Color,
    val text: Color, val text2: Color, val text3: Color, val heading: Color, val note: Color, val placeholder: Color,
    val gold: Color, val onGold: Color, val goldTint: Color, val goldBorder: Color,
    val local: Color, val cloud: Color, val ok: Color, val fail: Color, val amber: Color, val grey: Color,
    val errorBg: Color, val errorBorder: Color, val errorLine: Color, val scrim: Color,
    /** A sheet's handle, the chosen agent and the chosen model in the picker. */
    val handle: Color, val chosen: Color, val chosenRow: Color,
    val sevCritical: Pair<Color, Color>, val sevHigh: Pair<Color, Color>, val sevMedium: Pair<Color, Color>, val sevLow: Pair<Color, Color>,
    ownGlow: List<Color>? = null,
) {
    /** The light on the message box's edge, darkest first (0.0.3): shades of the look's own accent, or the look's own four. */
    val glow: List<Color> = ownGlow ?: if (light) listOf(mix(gold, Color.Black, 0.2f), gold, mix(gold, Color.White, 0.25f), mix(gold, Color.White, 0.5f))
        else listOf(mix(gold, Color.Black, 0.46f), mix(gold, Color.Black, 0.22f), gold, mix(gold, Color.White, 0.6f))
    /** What a reply's card is filled with. On true black it has only its outline: a fill would light up the pixels that are off. */
    val reply: Color = if (bg == Color.Black) Color.Transparent else surface
    /** The edge of what can be tapped (0.0.4): in a dark look as near to [line] as 3:1 on a card allows. [lineStrong] stays for what can't be tapped. */
    val lineTap: Color = if (light) lineStrong else clearEdge(line, text3, raised, SEEN)
    /** The same for a button on an error's card (0.0.4): still reddish, from [errorLine] towards [fail]. The light looks' own is clear enough. */
    val errorTap: Color = if (light) errorLine else clearEdge(errorLine, fail, errorBg, SEEN)
    /** An approval's edge: it has to stand out from the replies' cards, and from the edges of its own buttons (more than 55% only in Lilac). */
    val askBorder: Color = clearEdge(raised, gold, raised, 1.1f * contrast(lineTap, raised), from = 55)

    /** What an added and a removed line of a file change stand on (0.0.12). A `+` or `−` always says which it is too. */
    val added: Color = mix(codeBg, ok, 0.14f)
    val removed: Color = mix(codeBg, fail, 0.15f)

    /** How far the words an agent says on the way may fade: only as far as everything in them stays readable. */
    val fade: Float by lazy {
        fun faded(fg: Color, on: Color, a: Float) = contrast(mix(bg, fg, a), mix(bg, on, a))
        (65..100).map { it / 100f }.first { a -> a == 1f || (listOf(bg, surface, codeBg).all { faded(text3, it, a) >= READABLE } && faded(text2, surface3, a) >= READABLE) }
    }

    /** An agent's own colour as it is shown here: on a light look, the same hue, only as much darker as it needs to be. Nothing stored changes. */
    fun agent(stored: Long): Color {
        val c = Color(stored)
        if (!light) return c
        val on = listOf(bg, surface, surface3, raised, chosen)
        val hi = maxOf(c.red, c.green, c.blue); val lo = minOf(c.red, c.green, c.blue); val d = hi - lo; val l = (hi + lo) / 2
        val hue = if (d == 0f) 0f else (60 * when (hi) { c.red -> (c.green - c.blue) / d; c.green -> (c.blue - c.red) / d + 2; else -> (c.red - c.green) / d + 4 } + 360) % 360
        // Not all of its strength: a pastel's, kept whole, is glaring once it's dark. Less, and it's grey.
        val sat = if (d == 0f) 0f else (d / (1 - kotlin.math.abs(2 * l - 1))).coerceIn(0f, 1f) * 0.7f
        return if (on.all { contrast(c, it) >= READABLE }) c else (100 downTo 0).map { Color.hsl(hue, sat, l * it / 100) }.first { x -> on.all { contrast(x, it) >= READABLE } }
    }
}

const val READABLE = 4.5f
/** Not text: an edge or a sign. */
const val SEEN = 3f

fun contrast(a: Color, b: Color): Float { val x = a.luminance() + 0.05f; val y = b.luminance() + 0.05f; return maxOf(x, y) / minOf(x, y) }

/** In plain sRGB, as palettes.json and its mock-ups do it: darker keeps the proportions, so the hue. */
private fun mix(a: Color, b: Color, t: Float) =
    Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)

/** From [a] towards [b], only as far as it takes to stand out from [on] by [least]. Colours that never do give the strongest there is. */
internal fun clearEdge(a: Color, b: Color, on: Color, least: Float, from: Int = 0): Color =
    (from..100).map { mix(a, b, it / 100f) }.let { steps -> steps.firstOrNull { contrast(it, on) >= least } ?: steps.maxBy { contrast(it, on) } }

/** The eight dark looks and the two light ones. Values: docs/design/palettes/palettes.json. */
object Palettes {
    /** 1.6's colours, value for value. */
    val NightGold = Palette(
        "Night Gold", "Today's colours", false,
        bg = Color(0xFF07070D), surface = Color(0xFF0F0F18), surface2 = Color(0xFF13131D), surface3 = Color(0xFF161622), raised = Color(0xFF12121C),
        codeBg = Color(0xFF0B0B13), bubble = Color(0xFF1A1A26),
        line = Color(0xFF22222F), lineSoft = Color(0xFF1C1C28), lineCard = Color(0xFF1F1F2C), lineStrong = Color(0xFF2A2A3A), logRule = Color(0xFF24243A),
        text = Color(0xFFE8E4DC), text2 = Color(0xFFC9C5BD), text3 = Color(0xFF9A968E), heading = Color.White, note = Color(0xFFA8A49C), placeholder = Color(0xFF8F8B84),
        gold = Color(0xFFFFD700), onGold = Color(0xFF07070D), goldTint = Color(0x1AFFD700), goldBorder = Color(0xFF3A3420),
        local = Color(0xFF5EEAD4), cloud = Color(0xFFA5B4FC), ok = Color(0xFF5EEAD4), fail = Color(0xFFFB7185), amber = Color(0xFFFDBA74), grey = Color(0xFF6B6860),
        errorBg = Color(0xFF170F14), errorBorder = Color(0xFF3A1F2A), errorLine = Color(0xFF3A2A33), scrim = Color(0xA8030308),
        handle = Color(0xFF2E2E3E), chosen = Color(0xFF14141E), chosenRow = Color(0xFF171722),
        sevCritical = Color(0xFFFDA4AF) to Color(0x24FB7185), sevHigh = Color(0xFFFDBA74) to Color(0x21FDBA74),
        sevMedium = Color(0xFFFDE68A) to Color(0x1CFDE68A), sevLow = Color(0xFFC9C5BD) to Color(0x1AC9C5BD),
    )
    val Obsidian = derive("Obsidian", "true black, gold", false, "000000 0b0b0b 141414 080808 1a1a1a 232323 f2efe8 cfcbc3 9c9890 ffd700 14120a 5eead4 a5b4fc 5eead4 fb7185 160a0e 3a1620 fdba74 fda4af")
    val Graphite = derive("Graphite", "neutral grey, white", false, "121212 1a1a1a 232323 0d0d0d 2a2a2a 313131 ececec cdcdcd a0a0a0 f0f0f0 111111 5eead4 a5b4fc 7ddfb0 fb7185 211517 4a262c fdba74 fda4af")
    val Ember = derive("Ember", "warm charcoal, orange", false, "110c0a 1a1310 241a16 0c0807 2c201a 35271f f3e9e1 d8c9be a8978a ff9a62 1c0d05 6ee0cb b4bcff 7ddc9d ff7a90 220f12 4d2028 ffc98a ffb3bd")
    val Aegean = derive("Aegean", "deep navy, sky blue", false, "07101d 0d1929 142236 050c16 1a2b43 20324c e6eef8 c2d0e2 8fa3bd 6cc4ff 041423 5eead4 c4b5fd 5fe0b5 ff8296 1d1220 432236 fdc07f ffb0bc")
    val Laurel = derive("Laurel", "forest black, green", false, "07100c 0e1913 15231b 050b08 1b2c22 21352a e6efe8 c3d2c8 90a498 8ce0a4 07160d 67d5e8 b7b5ff 8ce0a4 ff8296 1d1114 432229 f5c47d ffb0bc")
    val Amethyst = derive("Amethyst", "plum black, lilac", false, "0d0914 161020 1f172c 09060f 281d39 2f2442 efe8f7 d0c5de a194b3 cda6ff 170a28 5eead4 f5a8d6 6fe0b6 ff7f93 210f1b 4a2038 fdbf80 ffb0bc")
    val Lilac = derive("Lilac", "soft charcoal, lilac", false, "121212 1e1e1e 29262e 0d0d0d 2e2a35 37333f ece9f1 cdc8d5 a29cab bb86fc 1a0a2e 5eead4 f5a8d6 6fe0b6 ff7f93 241419 4a2434 fdbf80 ffb0bc", glow = "6200ee 7c4dff bb86fc e040fb")
    val Marble = derive("Marble", "light, warm, bronze", true, "faf7f1 ffffff f1ece2 f4efe6 ece4d6 ddd4c4 1f1b14 453f34 6a6253 855600 ffffff 0b6b5f 4a4bb8 0b6b5f b3203e fdeef0 f0c4cc 8f4a00 a11a37")
    val Daylight = derive("Daylight", "light, cool, blue", true, "f5f8fc ffffff e9eff7 eef3f9 dfe8f4 d0dae8 141b26 374355 5a677b 1a5fc4 ffffff 0a6a66 6a3fb5 0a6a66 b3203e fdeef1 f0c4ce 8f4a00 a11a37")

    val dark = listOf(NightGold, Obsidian, Graphite, Ember, Aegean, Laurel, Amethyst, Lilac)
    val light = listOf(Marble, Daylight)
    val all = dark + light

    /** The approved mock-ups have 19 values each, in palettes.json's order; the others stand to them as Night Gold's do. */
    private fun derive(name: String, about: String, light: Boolean, values: String, glow: String? = null): Palette {
        fun colours(s: String) = s.split(' ').map { Color(0xFF000000 or it.toLong(16)) }
        val v = colours(values)
        val (bg, surface, high, code, bubble) = v
        val line = v[5]; val text = v[6]; val text2 = v[7]; val text3 = v[8]; val gold = v[9]
        val fail = v[14]; val amber = v[17]
        val yellow = if (light) Color(0xFF6B5200) else Color(0xFFFDE68A)
        val strong = Color((line.red + (line.red - high.red) * 0.67f).coerceIn(0f, 1f), (line.green + (line.green - high.green) * 0.67f).coerceIn(0f, 1f), (line.blue + (line.blue - high.blue) * 0.67f).coerceIn(0f, 1f))
        return Palette(
            name, about.replaceFirstChar { it.uppercase() }, light,
            bg = bg, surface = surface, surface2 = mix(surface, high, 0.57f), surface3 = high, raised = if (light) surface else mix(surface, high, 0.43f), codeBg = code, bubble = bubble,
            line = line, lineSoft = mix(high, line, 0.5f), lineCard = mix(high, line, 0.75f), lineStrong = strong, logRule = mix(line, strong, 0.5f),
            text = text, text2 = text2, text3 = text3, heading = if (light) text else Color.White, note = mix(text3, text2, 0.3f),
            placeholder = if (light) text3 else mix(text3, bg, 0.06f),
            gold = gold, onGold = v[10], goldTint = gold.copy(alpha = 0.1f), goldBorder = mix(surface, gold, if (light) 0.4f else 0.2f),
            local = v[11], cloud = v[12], ok = v[13], fail = fail, amber = amber, grey = mix(text3, bg, if (light) 0.15f else 0.3f),
            errorBg = v[15], errorBorder = v[16], errorLine = mix(v[16], text, 0.08f),
            scrim = if (light) text.copy(alpha = 0.45f) else mix(bg, Color.Black, 0.55f).copy(alpha = 0.66f),
            handle = if (light) mix(strong, text3, 0.25f) else mix(strong, text3, 0.06f), chosen = mix(surface, high, 0.71f), chosenRow = high,
            sevCritical = v[18] to fail.copy(alpha = 0.14f), sevHigh = amber to amber.copy(alpha = 0.13f),
            sevMedium = yellow to yellow.copy(alpha = 0.11f), sevLow = text2 to text2.copy(alpha = 0.1f),
            ownGlow = glow?.let(::colours),
        )
    }
}

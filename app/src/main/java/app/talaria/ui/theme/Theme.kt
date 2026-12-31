package app.talaria.ui.theme

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.R

/**
 * The colours in use now: every one is read from [palette], which is Compose state, so a screen that reads them is drawn
 * anew when it changes. Never keep one (top-level val, remember without [palette] as its key): it would be the last look's.
 */
object T {
    var palette by mutableStateOf(Palettes.NightGold)

    val bg get() = palette.bg
    val surface get() = palette.surface
    val surface2 get() = palette.surface2
    val surface3 get() = palette.surface3
    val raised get() = palette.raised
    val codeBg get() = palette.codeBg
    val bubble get() = palette.bubble
    val line get() = palette.line
    val lineSoft get() = palette.lineSoft
    val lineCard get() = palette.lineCard
    val lineStrong get() = palette.lineStrong
    val lineTap get() = palette.lineTap
    val logRule get() = palette.logRule
    val text get() = palette.text
    val text2 get() = palette.text2
    val text3 get() = palette.text3
    val heading get() = palette.heading
    val note get() = palette.note
    val placeholder get() = palette.placeholder
    val gold get() = palette.gold
    val onGold get() = palette.onGold
    val goldTint get() = palette.goldTint
    val goldBorder get() = palette.goldBorder
    val local get() = palette.local
    val cloud get() = palette.cloud
    val ok get() = palette.ok
    val fail get() = palette.fail
    val amber get() = palette.amber
    val grey get() = palette.grey
    val errorBg get() = palette.errorBg
    val errorBorder get() = palette.errorBorder
    val errorTap get() = palette.errorTap
    val scrim get() = palette.scrim
    val handle get() = palette.handle
    val chosen get() = palette.chosen
    val chosenRow get() = palette.chosenRow
    val sevCritical get() = palette.sevCritical
    val sevHigh get() = palette.sevHigh
    val sevMedium get() = palette.sevMedium
    val sevLow get() = palette.sevLow
    val glow get() = palette.glow
    val reply get() = palette.reply
    val askBorder get() = palette.askBorder
    val added get() = palette.added
    val removed get() = palette.removed

    /** Pictures, the same in every look: what is behind one full screen, words on one, and the shade under those. */
    val behindPicture = Color.Black
    val onPicture = Color.White
    val pictureShade = Color.Black.copy(alpha = 0.67f)

    /** An agent's own colour, as it is shown in this look. */
    fun agent(stored: Long) = palette.agent(stored)
    /** A site's tile in Sources. */
    val tiles get() = siteTiles.map { palette.agent(it) }
    private val siteTiles = listOf(0xFF5EEAD4, 0xFFA5B4FC, 0xFFF0B37E, 0xFFF3A6C0, 0xFF93C5FD, 0xFFC4B5FD)

    /** Colours offered for agents. The first two match the mock-up's Local / Cloud. */
    val agentPalette = listOf(
        0xFF5EEAD4, 0xFFA5B4FC, 0xFFF9A8D4, 0xFFFDBA74, 0xFF86EFAC, 0xFF93C5FD, 0xFFFDE68A, 0xFFC4B5FD,
    )

    // Radii (soft)
    val pill = RoundedCornerShape(28.dp)
    val card = RoundedCornerShape(18.dp)
    val bubbleShape = RoundedCornerShape(22.dp)
    val chip = RoundedCornerShape(999.dp)
    val small = RoundedCornerShape(12.dp)
    val row = RoundedCornerShape(14.dp)
    val code = RoundedCornerShape(10.dp)
    val sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
}

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_semibold, FontWeight.Bold),
)
val Mono = FontFamily(Font(R.font.jetbrains_mono_regular, FontWeight.Normal))


private fun typography() = Typography(
    bodyLarge = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.5.sp, color = T.text),
    bodyMedium = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 21.sp, color = T.text),
    bodySmall = TextStyle(fontFamily = Inter, fontSize = 12.sp, lineHeight = 17.sp, color = T.text3),
    titleLarge = TextStyle(fontFamily = Inter, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    titleMedium = TextStyle(fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    labelLarge = TextStyle(fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.7.sp),
)

private fun scheme(p: Palette) = (if (p.light) lightColorScheme() else darkColorScheme()).copy(
    primary = p.gold, onPrimary = p.onGold,
    secondary = p.text2, onSecondary = p.bg,
    background = p.bg, onBackground = p.text,
    surface = p.surface, onSurface = p.text,
    surfaceVariant = p.surface2, onSurfaceVariant = p.text2,
    surfaceContainer = p.surface, surfaceContainerHigh = p.raised, surfaceContainerLow = p.surface,
    surfaceTint = p.gold, outline = p.line, outlineVariant = p.lineSoft,
    error = p.fail, onError = p.bg,
)

/** How strongly selected text is marked: what is under the mark stays readable. */
const val SELECTED = 0.25f

/** [look] is the owner's choice; on System it follows the phone, also while open. */
@Composable
fun TalariaTheme(look: Look = Look(), content: @Composable () -> Unit) {
    val p = look.palette(phoneDark = isSystemInDarkTheme())
    T.palette = p // before anything below reads it
    val phone = LocalConfiguration.current
    // What Compose draws by itself (a sheet's status bar icons) asks the phone whether it's dark: here it's the look that says so.
    val asShown = remember(phone, p.light) { Configuration(phone).apply { uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or if (p.light) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES } }
    val chosenText = remember(p) { androidx.compose.foundation.text.selection.TextSelectionColors(p.gold, p.gold.copy(alpha = SELECTED)) }
    CompositionLocalProvider(LocalConfiguration provides asShown, androidx.compose.foundation.text.selection.LocalTextSelectionColors provides chosenText) {
        MaterialTheme(
            colorScheme = remember(p) { scheme(p) },
            typography = remember(p) { typography() },
            shapes = Shapes(small = T.small, medium = T.card, large = T.card),
            content = content,
        )
    }
}

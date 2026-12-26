package app.talaria.ui.theme

import android.graphics.drawable.ColorDrawable
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.toArgb
import app.talaria.R

/** Everything around the app's own drawing: the window, the phone's bars, and what the phone shows at the next start. */
fun ComponentActivity.dressWindow(look: Look, shown: Palette) {
    setTheme(if (shown.light) R.style.Theme_Talaria_Light else R.style.Theme_Talaria_Dark)
    window.setBackgroundDrawable(ColorDrawable(shown.bg.toArgb()))
    val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { !shown.light }
    enableEdgeToEdge(bars, bars)
    if (Build.VERSION.SDK_INT >= 31) splashScreen.setSplashScreenTheme(startTheme(look))
}

/** The phone keeps this one by itself, also while the app isn't running. On System it holds both looks. */
fun startTheme(look: Look): Int = when (look.mode) {
    Look.Mode.Dark -> dark[look.dark.name]!!
    Look.Mode.Light -> light[look.light.name]!!
    Look.Mode.System -> both[look.light.name to look.dark.name]!!
}

private val dark = mapOf(
    "Night Gold" to R.style.Splash_NightGold,
    "Obsidian" to R.style.Splash_Obsidian,
    "Graphite" to R.style.Splash_Graphite,
    "Ember" to R.style.Splash_Ember,
    "Aegean" to R.style.Splash_Aegean,
    "Laurel" to R.style.Splash_Laurel,
    "Amethyst" to R.style.Splash_Amethyst,
    "Lilac" to R.style.Splash_Lilac,
)
private val light = mapOf("Marble" to R.style.Splash_Marble, "Daylight" to R.style.Splash_Daylight)
private val both = mapOf(
    ("Marble" to "Night Gold") to R.style.Splash_Marble_NightGold, ("Daylight" to "Night Gold") to R.style.Splash_Daylight_NightGold,
    ("Marble" to "Obsidian") to R.style.Splash_Marble_Obsidian, ("Daylight" to "Obsidian") to R.style.Splash_Daylight_Obsidian,
    ("Marble" to "Graphite") to R.style.Splash_Marble_Graphite, ("Daylight" to "Graphite") to R.style.Splash_Daylight_Graphite,
    ("Marble" to "Ember") to R.style.Splash_Marble_Ember, ("Daylight" to "Ember") to R.style.Splash_Daylight_Ember,
    ("Marble" to "Aegean") to R.style.Splash_Marble_Aegean, ("Daylight" to "Aegean") to R.style.Splash_Daylight_Aegean,
    ("Marble" to "Laurel") to R.style.Splash_Marble_Laurel, ("Daylight" to "Laurel") to R.style.Splash_Daylight_Laurel,
    ("Marble" to "Amethyst") to R.style.Splash_Marble_Amethyst, ("Daylight" to "Amethyst") to R.style.Splash_Daylight_Amethyst,
    ("Marble" to "Lilac") to R.style.Splash_Marble_Lilac, ("Daylight" to "Lilac") to R.style.Splash_Daylight_Lilac,
)

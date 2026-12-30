package app.talaria.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** #57: from here on (a tablet, a phone on its side if wide enough) the list and the chat stand side by side. */
private const val WIDE_DP = 840

/** The widest that what is read gets on such a screen, with the margins beside it. */
internal val READING_WIDTH = 760.dp

@Composable
internal fun isWide(): Boolean = LocalConfiguration.current.screenWidthDp >= WIDE_DP

/**
 * As wide as a chat, in the middle; on a screen that isn't wide, all of it, as ever. For what scrolls, not for what scrolls it: so the
 * empty sides scroll too. [margins]: what the scrolling part itself keeps free at both sides together.
 */
@Composable
internal fun Modifier.readingWidth(margins: Dp = 0.dp): Modifier =
    if (isWide()) fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = READING_WIDTH - margins).fillMaxWidth() else this

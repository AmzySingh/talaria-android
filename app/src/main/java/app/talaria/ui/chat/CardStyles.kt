package app.talaria.ui.chat

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** How the title and the words of the cards above the message box look. */
internal val cardTitle get() = TextStyle(fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = T.text)
internal val cardBody get() = TextStyle(fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, color = T.text2)

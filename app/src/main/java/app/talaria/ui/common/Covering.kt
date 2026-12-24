package app.talaria.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf

/**
 * 1.11.0 second review: told when a full-screen view drawn from inside the chat (the table explorer) opens (true) and closes
 * (false), so the chat counts it as covering it, as a sheet: a waiting send is taken back and approval buttons wait a moment
 * after it closes. Null outside a chat.
 */
val LocalCovering = compositionLocalOf<((Boolean) -> Unit)?> { null }

/** While this is in the composition it covers the chat (see [LocalCovering]). */
@Composable
fun CoversTheChat() {
    val cover = LocalCovering.current
    DisposableEffect(cover) { cover?.invoke(true); onDispose { cover?.invoke(false) } }
}

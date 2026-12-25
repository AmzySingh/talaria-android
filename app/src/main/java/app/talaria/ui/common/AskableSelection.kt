package app.talaria.ui.common

import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier

/** #55: where selected words go on "Ask about this" (null: not offered here, e.g. outside a chat, while answering a question or with Find open). */
val LocalAsk = compositionLocalOf<((String) -> Unit)?> { null }

/** Copy the whole user message, alongside ordinary selected-text Copy. */
object CopyMessageItem

/** The "Ask about this" item's key in the selection menu (tests find the item by it). */
object AskItem

/** #117 (7): where selected words go on "Find in steps" (null: not offered, e.g. a reply whose task ran no steps). */
val LocalShowInResults = compositionLocalOf<((String) -> Unit)?> { null }

/** #118: selected text goes to a project's other agent, [to], only through its preview/edit gate. */
class PassAcross(val to: String, val go: (String) -> Unit)
val LocalPassAcross = compositionLocalOf<PassAcross?> { null }
object PassAcrossItem

/** The "Find in steps" item's key in the selection menu. */
object ResultsItem

private val siteSpaces = Regex(" *\u00A0+ *")

/**
 * Only Copy, Select all and Ask, as before Compose 1.13: it would add other apps' text actions ("Translate", "Read aloud") and
 * Android's suggestions ahead of Ask, which then went behind the menu's ⋮ on a phone, and they would hand a reply's words to
 * another app (AskAboutTest.theMenuIsCopySelectAllAskAndPinOnly).
 */
private val onlyOurs = Modifier.filterTextContextMenuComponents { it.key == TextContextMenuKeys.CopyKey || it.key == TextContextMenuKeys.SelectAllKey || it.key == AskItem || it.key == ResultsItem || it.key == app.talaria.ui.chat.PinItem || it.key == PassAcrossItem || it.key == CopyMessageItem }

/**
 * Selectable text whose menu also offers "Ask about this" (and, #117, "Find in steps"), after Compose's own Copy and Select all. The menu is still Compose's
 * (Android's own floating text menu, which places itself, follows scrolling, closes on Back and is read by TalkBack); the item
 * is added to it and reads the selected words from the selection itself, so the phone's clipboard is never touched. Asking
 * ends the selection, as Copy does. Locking clears the selection's focus, which closes the menu (AskAboutTest.lockingClosesTheMenu).
 */
@Composable
fun AskableSelection(content: @Composable () -> Unit) {
    val ask = LocalAsk.current
    val results = LocalShowInResults.current
    val pin = app.talaria.ui.chat.LocalPin.current
    val pinning by rememberUpdatedState(pin)
    val pass = LocalPassAcross.current
    val asking by rememberUpdatedState(ask)
    val showing by rememberUpdatedState(results)
    val passing by rememberUpdatedState(pass)
    val state = rememberSelectionState()
    // One text per selected paragraph, joined as Copy joins them. Choosing an item ends the selection, as Copy does.
    // The spaces that hold a site's label together are drawn, not words: one plain space. Other texts stay as they are: code can start with spaces.
    fun taken(): String = state.selectedTexts.joinToString("\n") { if ('\u00A0' in it.text) it.text.replace(siteSpaces, " ").trim() else it.text }.also { state.clear() }
    // One container either way (second review): Ask coming and going (a send waiting, then taken back) doesn't make the reply
    // anew, which would close a table explored from it.
    val menu = if (ask == null && results == null && pin == null && pass == null) onlyOurs else onlyOurs.appendTextContextMenuComponents {
        if (ask != null) item(AskItem, "Ask about this") {
            val words = taken()
            close()
            if (words.isNotBlank()) asking?.invoke(words)
        }
        // #118: right after Ask, only inside a local project (the room's own action, so it stays ahead of the phone's ⋮ overflow);
        // it opens the editable preview gate and never sends.
        if (pass != null) item(PassAcrossItem, "Send to ${pass.to}…") {
            val words = taken()
            close()
            if (words.isNotBlank()) passing?.go?.invoke(words)
        }
        if (pin != null) item(app.talaria.ui.chat.PinItem, "Save") {
            val words = taken()
            close()
            if (words.isNotBlank()) pinning?.invoke(words)
        }
        // #117 (7): after Ask, only for a reply whose task ran steps; the matching lines open in a panel.
        if (results != null) item(ResultsItem, "Find in steps") {
            val words = taken()
            close()
            if (words.isNotBlank()) showing?.invoke(words)
        }
    }
    SelectionContainer(state = state, modifier = menu, content = content)
}


/** The user's own words: selection stays native, and Copy message copies the whole body, not just the selection. */
@Composable
fun MessageSelection(onCopyMessage: () -> Unit, content: @Composable () -> Unit) {
    val copying by rememberUpdatedState(onCopyMessage)
    val state = rememberSelectionState()
    SelectionContainer(state = state, modifier = onlyOurs.appendTextContextMenuComponents {
        item(CopyMessageItem, "Copy message") {
            state.clear()
            close()
            copying()
        }
    }, content = content)
}

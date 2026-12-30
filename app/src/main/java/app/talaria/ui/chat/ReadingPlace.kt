package app.talaria.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.MutableState
import app.talaria.chat.ChatModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Where the reader is in the conversation, and what keeps it there: the list, whether it stands at its end, and which long questions were opened. */
internal class ReadingPlace(private val model: ChatModel, val list: LazyListState, val atBottom: MutableState<Boolean>, val held: Held, val under: UnderChat, private val scope: CoroutineScope) {
    /** The chat goes on by itself as a reply grows. */
    val follows = { atBottom.value || model.landing }

    // The long questions the reader opened. Its row's top is kept still as one opens; as one closes the list keeps what is under it still by itself.
    private val unfolding = HashMap<String, Unfolded>()
    fun unfolded(key: String) = unfolding.getOrPut(key) { Unfolded(model.stepOpen) { opening ->
        model.readerMoved()
        if (key.startsWith("live-")) atBottom.value = false
        if (opening) holdTop(key) else { held.times++; held.opening = null }
    } }

    fun holdTop(key: String) = scope.holdTop(held, key)

    /** To what is [down] in this row: the reader's own choice, so the chat stays there. */
    fun goTo(row: Int, down: Float) { atBottom.value = false; under.out = 0f; scope.launch { list.showPassage(row, down) } }

    /** To the newest, for good. */
    fun toLatest(immediately: Boolean) {
        model.readerMoved(); held.letGo(); atBottom.value = true
        scope.launch { if (immediately) list.scrollToItem(0) else list.animateScrollToItem(0) }
    }
}

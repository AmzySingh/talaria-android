package app.talaria.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.chat.ChatModel
import app.talaria.data.BoardPin
import app.talaria.ui.common.Toaster
import java.io.IOException
import kotlinx.coroutines.launch

/** Puts a reply, or words of one, in the saved answers: at once, on the app's scope (leaving doesn't stop it), then says so, with the offer to add details. */
internal class SavesReplies(private val graph: AppGraph, private val toaster: Toaster, private val over: MutableState<ChatOverlay?>, /** This chat is still on the screen. */ private val here: State<Boolean>) {
    /** A saved answer (its agent, the copy) whose group and reminder are being given. */
    var pinning by mutableStateOf<Pair<String, BoardPin>?>(null)
    private var offer = 0L
    fun withdrawOffer() = toaster.dismiss(offer)

    /** What saves chosen words of this turn. Null: the chat isn't there yet. */
    fun pinFor(model: ChatModel, turn: String): ((String) -> Unit)? {
        val sid = model.sessionId ?: return null
        return { words ->
            if (words.length > 20_000) toaster.explain("Choose up to 20,000 characters to save.")
            else {
                over.value = null
                save(model.agentId, BoardPin(board = "", sessionId = sid, turn = turn, text = words, savedAtMs = System.currentTimeMillis()))
            }
        }
    }

    /** Once, however often it is tapped. */
    private fun save(agentId: String, pin: BoardPin) {
        graph.scope.launch {
            val said = try {
                val there = graph.pins.save(agentId, pin, once = true)
                // The second half of a double tap finds what the first one just saved.
                val saved = pin.savedAtMs - there.savedAtMs < 5_000
                fun say(action: String? = null, onAction: (() -> Unit)? = null) =
                    if (saved) toaster.answerSaved(now = there === pin, action, onAction) else toaster.show("Already saved", action, onAction)
                // Nor in the place of an Undo that still shows, which is worth more (its own offer it does replace).
                if (!here.value || toaster.pending.let { it != null && it.id != offer }) return@launch say()
                say("Add details") { pinning = agentId to there }
                offer = toaster.pending?.id ?: 0
                return@launch
            } catch (e: IOException) { e.message } catch (e: IllegalArgumentException) { e.message }
            toaster.explain("Not saved. ${said.orEmpty()}".trim())
        }
    }
}

@Composable
internal fun rememberSavesReplies(graph: AppGraph, toaster: Toaster, over: MutableState<ChatOverlay?>, here: State<Boolean>): SavesReplies {
    val saves = remember { SavesReplies(graph, toaster, over, here) }
    // The offer goes with the chat: from elsewhere "Add details" would open nothing.
    DisposableEffect(Unit) { onDispose { saves.withdrawOffer() } }
    return saves
}

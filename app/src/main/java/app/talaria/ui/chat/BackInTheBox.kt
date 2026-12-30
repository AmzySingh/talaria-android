package app.talaria.ui.chat

import androidx.compose.runtime.MutableState
import androidx.compose.ui.focus.FocusRequester
import app.talaria.attach.Parts
import app.talaria.chat.ChatModel
import app.talaria.data.AgentConfig
import app.talaria.data.Drafts
import app.talaria.ui.common.Toaster

/** A question's words go back in the message box, to be changed or sent again by hand; and what an error's one button does, which is mostly that. */
internal class BackInTheBox(
    private val model: ChatModel, private val toaster: Toaster, private val focus: FocusRequester, private val over: MutableState<ChatOverlay?>, private val agent: AgentConfig?,
    private val onNewChat: (agentId: String, prefill: String?) -> Unit, private val onEditAgent: (String) -> Unit,
) {
    /** "Edit and ask again": a question that was answered goes back in the box. Nothing is sent, nothing is overwritten: over words already there it asks first. */
    fun again(text: String, images: Int) { if (model.draft.isBlank()) { model.draft = ""; edit(text, images) } else over.value = ChatOverlay.EditAsk(text, images) }

    fun edit(text: String, images: Int) {
        val words = if (images > 0) Parts.ownWords(text) else text
        model.draft = Drafts.joined(model.draft, words)
        if (images > 0) toaster.explain((if (words.isEmpty()) "" else "The text is in the box. ") + "What was attached isn't included.")
        runCatching { focus.requestFocus() }
    }

    /** What an error's one button does. The text is always kept: in its bubble, and in the box where it has to be sent again by hand. */
    fun fix(words: String, files: Boolean, f: Fix, again: () -> Unit) {
        val text = if (files) Parts.ownWords(words) else words
        // Accepted by the agent: the phone no longer has what was attached. Never sent again without it in silence.
        if (files && f in listOf(Fix.ChooseModel, Fix.ChangeText, Fix.NewChat)) toaster.explain("What you attached isn't included any more. Add it again if it's needed.")
        when (f) {
            Fix.Retry, Fix.SendAgain -> if (files) model.resendWithout(text) else again()
            Fix.ChooseModel -> { model.keepInBox(text); over.value = ChatOverlay.Picker }
            Fix.ChangeText -> { model.keepInBox(text); runCatching { focus.requestFocus() } }
            Fix.NewChat -> onNewChat(model.agentId, text)
            Fix.EditAgent -> agent?.let { onEditAgent(it.id) }
            Fix.Continue -> { model.continueFromHere(); runCatching { focus.requestFocus() } }
            Fix.ContinueElsewhere -> { model.continueFromHere(); over.value = ChatOverlay.Picker }
            Fix.Cancel, Fix.None -> Unit
        }
    }
}

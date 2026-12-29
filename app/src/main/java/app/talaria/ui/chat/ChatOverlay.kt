package app.talaria.ui.chat

import app.talaria.chat.ReplyDetails
import app.talaria.helpers.Helper
import app.talaria.history.FileChange
import app.talaria.run.LogItem

/** What can cover a chat, one at a time. */
internal sealed interface ChatOverlay {
    data object Picker : ChatOverlay
    data object Menu : ChatOverlay
    data object Attach : ChatOverlay
    /** The pages of a PDF above the box. */
    data class PdfPages(val key: String) : ChatOverlay
    /** "Add from Saved", from the "+" sheet. */
    data object FromSaved : ChatOverlay
    /** #110: with Find's [words]; [from]: back to the list of matches when closed. */
    data class Whole(val words: String = "", val from: ChatOverlay? = null) : ChatOverlay
    data object Related : ChatOverlay
    data object Rename : ChatOverlay
    data object Delete : ChatOverlay
    /** #117 Bird's-eye view, and Find's list of matches. */
    data object Outline : ChatOverlay
    /** #118: "Save this question"; and a saved question's form (by id; [here]: from "Add from Saved", for this box). */
    data class Reusable(val text: String, val attached: Boolean) : ChatOverlay
    data class PlaybookOpen(val id: String, val here: Boolean = false) : ChatOverlay
    /** Edit and ask again over words already in the box: asks first. */
    data class EditAsk(val text: String, val images: Int, val request: Boolean = false) : ChatOverlay
    data class FullStep(val step: LogItem.Tool, val from: ChatOverlay? = null) : ChatOverlay // From the matches, or the steps: back to them when closed
    /** READ-2: a finished task's steps; [failedOnly]: only the ones that failed. */
    data class Steps(val ask: StepsAsk, val failedOnly: Boolean) : ChatOverlay
    data class Results(val ask: ResultsAsk) : ChatOverlay
    /** #222: the chat's helpers ([step]: only that step's), and one's steps ([from]: back to the list when closed). */
    data class Helpers(val step: String? = null) : ChatOverlay
    data class HelperSteps(val helper: Helper, val from: ChatOverlay?) : ChatOverlay
    data class Details(val details: ReplyDetails) : ChatOverlay
    /** What is put to another agent, from the picker or a reply's More. Nothing goes into any box from here but by its button. */
    data class Opinion(val ask: OpinionAsk) : ChatOverlay
    /** #109: a reply's Recorded changes, and one file of them (back to the list when closed). */
    data class Changes(val changes: List<FileChange>) : ChatOverlay
    data class Change(val change: FileChange, val from: List<FileChange>) : ChatOverlay
}

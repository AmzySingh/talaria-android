package app.talaria.chat

import androidx.compose.runtime.mutableStateMapOf
import app.talaria.history.Turn
import app.talaria.ui.chat.Chapters
import app.talaria.ui.chat.eachNamed

/**
 * What the reader has opened in a chat's turns: work logs, steps, wrapped code. By turn (by task, while that is live), and it stays as they
 * left it when the turn gets another name.
 */
class OpenedInTurns {
    val logs = mutableStateMapOf<String, Boolean>()
    /** "turn/step". A step opens in its own turn only: some models count their steps from 0 again in every answer. */
    val steps = mutableStateMapOf<String, Boolean>()
    /** 1.10.0: a turn's log lists only its failed steps, by the same keys as [logs]. */
    val failedOnly = mutableStateMapOf<String, Boolean>()
    /** 1.10.0: wrapped code blocks, "turn key#place", by the same keys as [logs] ([app.talaria.markdown.CodeWraps]). */
    val wrapped = mutableStateMapOf<String, Boolean>()

    fun stepIsOpen(turn: String, step: String) = steps["$turn/$step"] == true
    fun toggleStep(turn: String, step: String) { steps["$turn/$step"] = !stepIsOpen(turn, step) }

    /** The part of a live turn's log after the row [part]; null: from its start. */
    fun logKey(task: String, part: String?) = if (part == null) task else "$task/$part"

    /** Something in the turn [key] was opened, or closed again. */
    fun knows(key: String) =
        logs[key] != null || failedOnly[key] != null || wrapped.keys.any { it.startsWith("$key#") } || steps.keys.any { it.startsWith("$key/") }

    /** The turn [old] is called [new] now. */
    fun renamed(old: String, new: String) {
        logs.remove(old)?.let { logs[new] = it }
        failedOnly.remove(old)?.let { failedOnly[new] = it }
        steps.keys.filter { it.startsWith("$old/") }.forEach { k -> steps.remove(k)?.let { steps[new + "/" + k.removePrefix("$old/")] = it } }
        wrapped.keys.filter { it.startsWith("$old#") }.forEach { k -> wrapped.remove(k)?.let { wrapped[new + "#" + k.substringAfter('#')] = it } }
    }

    /** The live turn of [task] is the turns [own] in the history now (several, if something was added to it): what was opened in it stays open. */
    fun merged(task: String, own: List<Turn>) {
        val end = own.last().key
        for (o in own) logKey(task, o.key).let { k ->
            (logs[k] ?: logs[task])?.let { logs[o.key] = it }
            (failedOnly[k] ?: failedOnly[task])?.let { failedOnly[o.key] = it } // the log stays as the owner left it, only the failed steps too
        }
        // The live log has one row for a name used twice: the first of them.
        for ((k, on) in steps.filterKeys { it.startsWith("$task/") }) {
            val id = k.removePrefix("$task/")
            val step = own.firstNotNullOfOrNull { o -> o.log.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { i -> "${o.key}/${eachNamed(o.log)[i].id}" } }
            steps[step ?: "$end/$id"] = on
        }
        // READ-5: a log being read stays as it is, its chapters open.
        own.filter { logs[it.key] == true }.forEach { o -> Chapters.of(eachNamed(o.log))?.forEach { steps["${o.key}/${it.id}"] = true } }
        wrapped.filterKeys { it.startsWith("$task#") }.forEach { (k, on) -> wrapped[end + "#" + k.substringAfter('#')] = on }
    }
}

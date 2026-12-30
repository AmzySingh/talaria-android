package app.talaria.chat

import app.talaria.api.MessageDto
import app.talaria.history.Transcript
import app.talaria.history.Turn

/**
 * The turns last made of a chat's rows. As a task ends they are asked for again and again (is its question there, what was kept of it, what is drawn now), and
 * a long chat's take a while to make. They are the same only for the very same rows: one read from the agent anew may say something else, also under its old id.
 */
class BuiltTurns {
    private class Built(val rows: List<MessageDto>, val turns: List<Turn>)

    /** One object: whoever asks from another thread finds rows and turns that belong together. */
    @Volatile private var last: Built? = null

    fun of(rows: List<MessageDto>): List<Turn> {
        last?.takeIf { sameRows(it.rows, rows) }?.let { return it.turns }
        return Transcript.turns(rows).also { last = Built(rows, it) }
    }

    private fun sameRows(a: List<MessageDto>, b: List<MessageDto>) = a === b || a.size == b.size && a.indices.all { a[it] === b[it] }
}

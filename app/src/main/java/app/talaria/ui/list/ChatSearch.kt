package app.talaria.ui.list

import java.text.Normalizer

/** The words typed to find a chat, for the list and where a share chooses one: each must be there, in any order, accents or not. */
class ChatSearch(typed: String) {
    private val words = plain(typed).split(' ').filter { it.isNotEmpty() }

    /** Every word is in one of [texts] (a title, a first message). Nothing typed finds everything. */
    fun finds(vararg texts: String): Boolean {
        if (words.isEmpty()) return true
        val all = texts.map(::plain)
        return words.all { w -> all.any { w in it } }
    }

    private companion object {
        val accents = Regex("[\\u0300-\\u036f]")
        val spaces = Regex("\\s+")
        fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(accents, "").replace(spaces, " ").lowercase()
    }
}

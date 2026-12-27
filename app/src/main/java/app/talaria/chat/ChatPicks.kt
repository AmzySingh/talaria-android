package app.talaria.chat

import app.talaria.run.ModelChoice
import kotlinx.coroutines.sync.Mutex

/**
 * What the screens of one chat have in common while it is being changed, for as long as the app runs: a pick goes on after its
 * screen is left, and the chat can be open twice. So a screen always shows what the next message goes with. Main thread only.
 */
class ChatPicks {
    /** Its name, its pin, its thinking level and Fast: one request at a time, in the order they were asked for. A picked model doesn't wait for an older one. */
    val lock = Mutex()
    /** The screen that chose its model, level or Fast last: what an older one still had waiting to go is out of date. */
    var chooser: Any? = null

    /** Picks of a model, counted, and how many the agent hasn't answered yet. */
    var count = 0
    var waiting = 0
    /** What the chat shows while some are [waiting], on every screen of it; null: not known. */
    var now: ModelChoice? = null
    /** The newest one the agent took (number [takenPick]; before any, what the chat had), to go back to if it refuses the last one. */
    var taken = ModelChoice(null, null, null)
    var takenPick = 0
    var takenKnown = true
    var takenLevel: String? = null
    /** The level was picked too, since the first of those [waiting]. */
    var levelPicked = false
    var lastRefused = false

    /** What the agent has the chat on since it last took something from this phone, and how often it did: a record asked for before that is older. */
    var has: ModelChoice? = null
    var times = 0
}

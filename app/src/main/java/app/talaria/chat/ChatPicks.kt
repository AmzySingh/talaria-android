package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.run.ModelChoice
import kotlinx.coroutines.sync.Mutex

/** A model picked in a chat, on the screen [by], that the agent hasn't answered yet. */
class Pick(val by: ChatModel, val client: HermesClient, val model: String, val provider: String?, /** Its level was picked with it, not since. */ var withLevel: Boolean, var level: String?) {
    /** Fast, as it was left when a newer one was picked. */
    var fast = false
}

/** The agent hasn't answered the last pick. [otherModel]: it is another model, not only another provider, so the agent's record can say whether it took it. [before]: the level the chat has if it didn't. */
class Unanswered(val otherModel: Boolean, val before: String?)

/**
 * What the screens of one chat have in common while it is being changed, for as long as the app runs: a pick goes on after its
 * screen is left, and the chat can be open twice. So a screen always shows what the next message goes with. Main thread only, but for [firstTurn].
 */
class ChatPicks {
    /** Its name and pin: one request at a time, in the order they were asked for. */
    val lock = Mutex()
    /**
     * Its model, level and Fast: also one at a time, so the agent ends up with the last one. When its turn comes the newest goes. One it
     * put out of date doesn't, unless the agent refuses the newer one. Nothing waits for this: a message names its model itself.
     */
    val asking = Mutex()
    /**
     * The turn of a new chat's first message to give the chat its model, before any pick made in it: what to call when that is done.
     * Null: it was in use already (its first answer was lost) and the agent has, or is being asked for, something newer. Never waits.
     * On the send's own thread: a chat that was just made has no picks, and [times] is written by who holds [asking].
     */
    fun firstTurn(): (() -> Unit)? = if (!asking.tryLock()) null else if (times > 0) { asking.unlock(); null } else ({ asking.unlock() })
    /** The screen that chose its model, level or Fast last: what an older one still had waiting to go is out of date. */
    var chooser: Any? = null

    /** The models picked that the agent hasn't answered, oldest first. The chat shows the last one. */
    val waiting = ArrayList<Pick>()
    /** What the chat shows while some are [waiting], on every screen of it; null: not known. */
    var now: ModelChoice? = null
    /** The last one the agent took (before any, what the chat had), to go back to if it refuses what is [waiting]. */
    var taken = ModelChoice(null, null, null)
    var takenKnown = true
    var takenLevel: String? = null
    /** The level was picked too, since the first of those [waiting]. */
    var levelPicked = false

    /** Picks of a level or Fast, counted, and how many of them the agent has. */
    var levels = 0
    var levelsTaken = 0

    /** What the agent has the chat on since it last took something from this phone, and how often it did: a record asked for before that is older. */
    var has: ModelChoice? = null
    var times = 0
}

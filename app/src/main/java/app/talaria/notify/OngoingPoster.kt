package app.talaria.notify

/**
 * Posts the working notice only when what it shows changes (§8): a step, "Waiting for you", the chat, Stop, app lock.
 * Streamed words change nothing it shows, so they post nothing: Android throttles a notice updated too often.
 */
class OngoingPoster(private val post: (Notifier.Working) -> Unit) {
    private var last: Notifier.Working? = null

    fun update(w: Notifier.Working) {
        val shown = w.shown()
        if (shown == last) return
        last = shown
        post(w)
    }

    /** What notices may show has changed (app lock turned on): post [w] at once if there is a notice, whatever the tasks are doing. */
    fun repost(w: Notifier.Working) {
        if (last == null) return
        last = w.shown()
        post(w)
    }

    /** Posted some other way (going foreground): the next [update] posts only if what it shows has changed. */
    fun posted(w: Notifier.Working) { last = w.shown() }
}

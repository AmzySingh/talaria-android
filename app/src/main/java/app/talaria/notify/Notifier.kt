package app.talaria.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import app.talaria.ui.theme.T
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import app.talaria.MainActivity
import app.talaria.R

/** Notification channels and the three kinds of notice (§8). Text is plain; never message bodies beyond a short preview. */
object Notifier {
    const val CH_WORKING = "working"
    const val CH_DONE = "done"
    /** What the tag of a task's Stop result starts with ([stoppedTag]): beside its chat's other notice, not in its place. */
    const val STOPPED = "stopped"
    /** The tag of a task's end while another task of its chat asks something: beside that, never in its place. One for each chat. */
    const val ENDED = "ended"
    /** OUT-10: the tag of "Denied.", which goes by itself: a place of its own, so its timer can never take a later notice (as [ASK_PREFIX]). */
    const val DENIED = "denied"
    const val DENIED_MS = 10_000L
    /** #132: the tag of a chat's "a helper finished": beside its other notice, so it never takes an approval's place. */
    const val HELPER = "helper"
    /** #222: what the tag of a helper's end starts with ([reportTag]): beside the chat's other notice, one for each step that sent helpers. */
    const val REPORT = "report"
    /** The tag of "your message wasn't sent": beside the chat's other notice, so it never hides a finished task. */
    const val UNSENT = "unsent"
    /** #159: the tag of what became of an answer, only when something newer has taken its question's place. */
    const val ANSWER = "answer"
    /** Under this Android hands over the words typed on a notice. */
    const val WORDS = "words"
    /** The tag of "Lost touch with …", one for each agent. */
    const val LOST = "lost"
    /** What a notice is about (a question, an unsent message, tasks lost sight of), so that exactly it can be taken back: [withdraw]. */
    private const val EXTRA_ABOUT = "talaria.about"
    /** What a tap on the notice about that led to: for as long as it waits, this is its notice. */
    private const val EXTRA_OVER = "talaria.over"
    /** #133: prefix for a timed approval notice's own slot, so its Android auto-timeout can never cancel a later notice for the chat. */
    const val ASK_PREFIX = "ask:"
    const val CH_ATTENTION = "attention"
    const val EXTRA_AGENT = "talaria.agent"
    const val EXTRA_SESSION = "talaria.session"
    /** 1.10.0: open the sheet of all tasks. */
    const val EXTRA_TASKS = "talaria.tasks"
    /**
     * 1.11.0: the same request has its own action, which Android's own records show (extras they don't): the emulator
     * check (supervise1100) reads it off the posted notice. It also keeps it apart from a chat's open request.
     */
    const val ACTION_TASKS = "app.talaria.action.TASKS"
    const val ONGOING_ID = 1

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_WORKING, "Tasks in progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while an agent works and Talaria keeps the connection open."
                setShowBadge(false)
            },
            NotificationChannel(CH_DONE, "Finished tasks", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a task finishes or fails."
            },
            NotificationChannel(CH_ATTENTION, "Needs you", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When an agent asks for approval or has a question."
            },
        ))
    }

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** The permission is there, and the owner hasn't turned off all of the app's notices in Android's settings. */
    fun allowed(ctx: Context): Boolean = canPost(ctx) && NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    /** This kind of notice is turned off in Android's settings: whatever is chosen in the app, none shows. */
    fun turnedOff(ctx: Context, channel: String): Boolean =
        ctx.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE

    fun openChat(ctx: Context, agentId: String?, sessionId: String?, requestCode: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (agentId != null && sessionId != null) { putExtra(EXTRA_AGENT, agentId); putExtra(EXTRA_SESSION, sessionId) }
        }
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** 1.10.0: the app, with the sheet of all tasks open (after unlocking, if the app lock is on). */
    fun openTasks(ctx: Context, requestCode: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            action = ACTION_TASKS
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_TASKS, true)
        }
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * What the working notice shows (§8): the service posts it again only when this changes, never on streamed words
     * (Android throttles updates). [text] is the agent and the step under way, or that it waits; [stop] is the one task Stop is about.
     */
    data class Working(
        val title: String,
        val text: String? = null,
        val startedAtMs: Long = 0,
        val agentId: String? = null,
        val sessionId: String? = null,
        val stop: Stop? = null,
        /** 1.10.0: several tasks: a tap opens the sheet of all of them. */
        val tasks: Boolean = false,
        /** OUT-5: a task waits for the owner: Android 16's chip at the top of the screen says so. */
        val needsYou: Boolean = false,
    ) {
        /** As it may be shown now: with app lock on, nothing about the chat, and no Stop. */
        fun shown(): Working = if (private) hidden() else this
        /** Nothing about the chat, the agent or the step. */
        internal fun hidden() = Working("Talaria is working…", startedAtMs = startedAtMs, agentId = agentId, sessionId = sessionId, tasks = tasks)
    }

    /**
     * OUT-9: all a notice says with the app lock on, and all its public version says, on a phone that hides private notices while
     * locked: no chat, agent, command or reason. A stopped task, or one whose end nobody saw, neither finished nor failed.
     */
    enum class Plain(val words: String) { NeedsYou("A task needs you"), Finished("A task finished"), Failed("A task couldn't finish"), Update("A task has an update") }

    /** Stop (or Cancel during a compression retry wait) on the working notice: about exactly this task. */
    data class Stop(val address: String, val runId: String, val chat: String, val localId: String? = null, val cancel: Boolean = false)

    /**
     * The working notice. On Android 16 it asks to be a Live Update (a chip in the status bar, at the top of the lock screen):
     * ongoing, with a title, not colourised, no style, on a channel above "min". Elsewhere the request does nothing.
     * The clock counts up from the task's start by itself: nothing posts to move it.
     */
    fun ongoing(ctx: Context, working: Working): android.app.Notification =
        working(ctx, working.shown()).setPublicVersion(working(ctx, working.hidden()).build()).build()

    private fun working(ctx: Context, w: Working): NotificationCompat.Builder =
        NotificationCompat.Builder(ctx, CH_WORKING)
            .setSmallIcon(R.drawable.ic_stat_talaria)
            .setColor(T.gold.toArgb())
            .setContentTitle(w.title)
            .apply { if (w.text != null) setContentText(w.text) }
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setRequestPromotedOngoing(true)
            .apply { if (w.needsYou) setShortCriticalText("Needs you") }
            .apply { if (w.startedAtMs > 0) setWhen(w.startedAtMs).setShowWhen(true).setUsesChronometer(true) else setShowWhen(false) }
            .setContentIntent(if (w.tasks) openTasks(ctx, 0) else openChat(ctx, w.agentId, w.sessionId, 0))
            .apply {
                val s = w.stop ?: return@apply
                // Never from a locked phone: before Android 12 the tap would be taken without unlocking, so there is no Stop/Cancel.
                if (Build.VERSION.SDK_INT >= 31 && w.agentId != null && w.sessionId != null)
                    addAction(NotificationCompat.Action.Builder(0, if (s.cancel) "Cancel" else "Stop", stopIntent(ctx, s, w.agentId, w.sessionId)).setAuthenticationRequired(true).setShowsUserInterface(false).build())
            }

    private fun stopIntent(ctx: Context, s: Stop, agentId: String, sessionId: String): PendingIntent {
        val target = s.runId.ifBlank { s.localId.orEmpty() }
        val i = Intent(ctx, StopReceiver::class.java)
            .setData(android.net.Uri.Builder().scheme("talaria-stop").authority("run").appendPath(agentId).appendPath(target).build())
            .putExtra("address", s.address).putExtra("agent", agentId).putExtra("session", sessionId).putExtra("run", s.runId).putExtra("chat", s.chat)
            .apply { s.localId?.let { putExtra("local", it) }; putExtra("cancel", s.cancel) }
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** With app lock on, or not known yet to be off, notices say only their [Plain] words, not chat titles or text. */
    @Volatile var private = false

    /**
     * The notice of one prompt: what Deny on it is about, to the letter. [about]: that notice itself. [asked]: a print of the command it
     * shows ([CommandPrints]); null from an older version of the app, and then nothing is denied.
     */
    class Deny(val address: String, val runId: String, val promptId: String, val generation: Int, val chat: String = "", val about: String? = null, val asked: String? = null)

    /**
     * #159: the notice of one question, and what an answer on it is about, to the letter: [asked] is a print of the question and
     * its choices as shown. [choices]: a button each, its words and what goes back; [typed]: also (or only) in the owner's own
     * words. [detail]: the choices in full, a line each, under the question in the notice opened out. Only [answerable] makes one that is shown.
     */
    class Answer(val address: String, val runId: String, val promptId: String, val generation: Int, val asked: Int, val about: String, val chat: String = "",
                 val choices: List<Pair<String, String>> = emptyList(), val typed: Boolean = true, val detail: String = "")

    /** #133: countdown on an approval notice; omitted when [private] is true. */
    data class Countdown(val remainingMs: Long, val estimated: Boolean)

    /** #133: a unique tag per approval prompt so an auto-dismiss timer belongs strictly to that prompt's slot. */
    fun approvalTag(promptId: String, generation: Int?): String = "$ASK_PREFIX$promptId:${generation ?: -1}"

    /** The place of one task's Stop result: two tasks in one chat have one each. */
    fun stoppedTag(localId: String?): String = if (localId == null) STOPPED else "$STOPPED:$localId"
    fun reportTag(step: String) = "$REPORT:$step"
    internal fun reportAbout(key: String) = "$REPORT|$key"
    /** What it is about: the task's end takes its place, or takes it back. */
    internal fun stopAbout(localId: String) = "stop|$localId"

    private fun idOf(agentId: String, sessionId: String?) = ("$agentId/$sessionId").hashCode() and 0x7fffffff

    private fun denyIntent(ctx: Context, d: Deny, agentId: String, sessionId: String): PendingIntent {
        val i = Intent(ctx, DenyReceiver::class.java)
            .setData(android.net.Uri.Builder().scheme("talaria-deny").authority("prompt").appendPath(agentId).appendPath(d.runId).appendPath(d.promptId).appendPath(d.generation.toString()).appendPath(d.asked.orEmpty()).build())
            .putExtra("asked", d.asked).putExtra("address", d.address).putExtra("agent", agentId).putExtra("session", sessionId).putExtra("run", d.runId).putExtra("prompt", d.promptId).putExtra("generation", d.generation).putExtra("chat", d.chat).putExtra("about", d.about)
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** [choice] null: the owner's own words, which Android puts into it: the one intent of ours that isn't fixed. It names its receiver, and what is in it already stays. */
    private fun answerIntent(ctx: Context, a: Answer, agentId: String, sessionId: String, n: Int, choice: String?): PendingIntent {
        val i = Intent(ctx, AnswerReceiver::class.java).setAction("app.talaria.action.ANSWER")
            .setData(android.net.Uri.Builder().scheme("talaria-answer").authority("question").appendPath(agentId).appendPath(a.runId).appendPath(a.promptId).appendPath(a.generation.toString())
                .appendPath(a.asked.toString()).appendPath(if (choice == null) "typed" else n.toString()).build())
            .putExtra("address", a.address).putExtra("agent", agentId).putExtra("session", sessionId).putExtra("run", a.runId).putExtra("prompt", a.promptId).putExtra("generation", a.generation)
            .putExtra("asked", a.asked).putExtra("about", a.about).putExtra("chat", a.chat).putExtra("typed", choice == null).putExtra("choice", choice.orEmpty())
        val change = if (choice != null) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_ONE_SHOT or change)
    }

    private fun answerButton(label: String, intent: PendingIntent) = NotificationCompat.Action.Builder(0, label, intent)
        .setAuthenticationRequired(true).setShowsUserInterface(false).setAllowGeneratedReplies(false) // only the owner's words, never ones the phone suggests

    /**
     * Whether an opened notice surely shows all of [text]: nobody answers a question whose end they can't see. Android cuts it after
     * some ten lines of about 40 letters, sooner beside buttons and with larger text; six of 35 is the cautious guess.
     */
    internal fun readable(ctx: Context, text: String): Boolean = lines(ctx, text) <= (6 / larger(ctx)).toInt()
    private fun larger(ctx: Context) = ctx.resources.configuration.fontScale.coerceAtLeast(1f)
    private fun lines(ctx: Context, text: String): Long {
        val line = (35 / larger(ctx)).toInt().coerceAtLeast(1)
        return text.split('\n').sumOf { l -> (l.sumOf { c -> if (c.code >= 0x1100) 2L else 1L } + line - 1).div(line).coerceAtLeast(1) }
    }

    /**
     * The one line of a closed notice that can be answered on (Android 14 shows its buttons there too): where the question, or
     * choices that aren't buttons, may not fit, it begins by saying that there is more. Opened out the notice shows it all.
     */
    private fun closedLine(ctx: Context, text: String, a: Answer) = if (lines(ctx, text) <= 1 && (a.choices.isNotEmpty() || a.detail.isEmpty())) text else "Pull down to read it all · $text"

    /**
     * One notice per chat (and [tag]); a newer one replaces the older (same id).
     * [keep]: what the chat still waits for with a notice of its own ([about]s): those stay beside this one.
     * [answer] is offered only with the phone unlocked and the app lock off, for a question that can be read whole, and never beside a Deny. [over]: takes the place of the notice about that, but of nothing else: with
     * another prompt's up it goes beside that ([ANSWER]).
     * [plain]: what may be read of it on a locked phone. [goneAfterMs]: goes by itself (only under a tag of its own).
     */
    @android.annotation.SuppressLint("MissingPermission") // checked first: canPost
    fun notice(ctx: Context, channel: String, title: String, text: String?, agentId: String, sessionId: String?, deny: Deny? = null, tag: String? = null, quiet: Boolean = false, countdown: Countdown? = null, nowMs: Long = System.currentTimeMillis(), about: String? = null, answer: Answer? = null, over: String? = null, keep: Set<String> = emptySet(),
        plain: Plain = if (channel == CH_ATTENTION) Plain.NeedsYou else Plain.Update, goneAfterMs: Long = 0) {
        if (!canPost(ctx)) return
        val offered = answer?.takeIf { !private && deny == null && sessionId != null && phoneOpen(ctx) && readable(ctx, text.orEmpty() + if (it.choices.isEmpty()) it.detail else "") }
        val id = idOf(agentId, sessionId)
        // With app lock on, the notice itself says nothing about the chat (lock-screen settings vary by phone).
        val shownTitle = if (private) plain.words else title
        val shownText = if (private) null else text
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_talaria)
            .setColor(T.gold.toArgb())
            .setContentTitle(shownTitle)
            .apply { if (!shownText.isNullOrBlank()) setContentText(if (offered != null) closedLine(ctx, shownText, offered) else shownText) }
            .setAutoCancel(true)
            // OUT-9: what a phone that hides private notices shows of it while locked. No text, no buttons, nothing to open out.
            .setPublicVersion(NotificationCompat.Builder(ctx, channel).setSmallIcon(R.drawable.ic_stat_talaria).setColor(T.gold.toArgb()).setContentTitle(plain.words).build())
            .apply { if (goneAfterMs > 0) setTimeoutAfter(goneAfterMs) }
            // #132: quiet for a while after leaving the app: in the list, without sound, buzz or pop-up. The channel is unchanged.
            .apply { if (quiet) setSilent(true) }
            // #133: Android's own countdown for an approval deadline; never shown when app lock redacts the notice.
            // Confirmed agent deadlines auto-dismiss (UI only; expiry never sends Deny); estimates are marked approximate and stay put.
            .apply {
                if (!private && countdown != null && countdown.remainingMs > 0 && nowMs <= Long.MAX_VALUE - countdown.remainingMs) {
                    setWhen(nowMs + countdown.remainingMs)
                    setShowWhen(true)
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                    if (countdown.estimated) setSubText("Estimate")
                    else setTimeoutAfter(countdown.remainingMs)
                }
            }
            .addExtras(android.os.Bundle().apply { putString(EXTRA_AGENT, agentId); if (about != null) putString(EXTRA_ABOUT, about); if (over != null) putString(EXTRA_OVER, over) }) // whose it is, also after a restart: [cancelAgent]
            .setCategory(if (channel == CH_ATTENTION) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openChat(ctx, agentId.takeIf { sessionId != null }, sessionId, id))
            // #56: opened out, the notice shows all its text (a finished reply's first ~600 characters), not one cut line.
            .apply { if (!private && !shownText.isNullOrBlank()) setStyle(NotificationCompat.BigTextStyle().bigText(shownText + offered?.detail.orEmpty())) }
            .apply {
                if (offered == null || sessionId == null) return@apply
                offered.choices.forEachIndexed { n, (label, value) -> addAction(answerButton(label, answerIntent(ctx, offered, agentId, sessionId, n, value)).build()) }
                if (offered.typed) addAction(answerButton("Reply", answerIntent(ctx, offered, agentId, sessionId, 0, null)).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .addRemoteInput(RemoteInput.Builder(WORDS).setLabel("Your answer").build()).build())
            }
            .apply {
                if (sessionId == null || deny == null) return@apply
                // Never Allow: that is decided with the whole request on screen. With app lock on, only Review.
                if (!private) {
                    // Before Android 12 the phone would take the tap without being unlocked.
                    if (Build.VERSION.SDK_INT >= 31) addAction(NotificationCompat.Action.Builder(0, "Deny", denyIntent(ctx, deny, agentId, sessionId)).setAuthenticationRequired(true).setShowsUserInterface(false).build())
                }
                addAction(0, "Review", openChat(ctx, agentId, sessionId, id))
            }
            .build()
        // A new main-slot notice (Deny result, question, done, restarted) or a newer approval replaces any prior tagged approval for this chat;
        // a tagged approval also replaces any prior main-slot notice, so one chat stacks no more than it waits for ([keep]).
        // STOPPED, ENDED, DENIED, HELPER and REPORT sit beside it.
        synchronized(posting) {
            val beside = over != null && replaced(ctx, agentId, sessionId, over)
            if (beside) withdraw(ctx, about = over)
            @Suppress("NAME_SHADOWING") val tag = if (beside) ANSWER else tag
            if (isAsk(tag)) takeAll(ctx) { at, up -> at.second == id && at.first != tag && isAsk(at.first) && ((about != null && up.about == about) || (up.about ?: up.over) !in keep) }
            runCatching { NotificationManagerCompat.from(ctx).notify(tag, id, n) }
            put.remove(tag to id); put[tag to id] = Put(agentId, about, over, !n.actions.isNullOrEmpty(), android.os.SystemClock.elapsedRealtime())
            while (put.size > 200) put.remove(put.keys.first())
        }
    }

    /** The chat's own place, or one approval's. */
    private fun isAsk(tag: String?) = tag == null || tag.startsWith(ASK_PREFIX)

    /** The chat has a notice about something else than [about]: another prompt, the next question, or its end, that came meanwhile. */
    internal fun replaced(ctx: Context, agentId: String, sessionId: String?, about: String): Boolean = runCatching {
        val id = idOf(agentId, sessionId)
        up(ctx).any { (at, n) -> at.second == id && isAsk(at.first) && n.about != about }
    }.getOrDefault(false)

    /** The chat has a notice of what came after [about] in the same task: the next it asks, or an end. */
    internal fun wentOn(ctx: Context, agentId: String, sessionId: String?, about: String): Boolean = runCatching {
        val id = idOf(agentId, sessionId); val task = about.substringBefore('|') + "|"
        up(ctx).any { (at, n) -> at.second == id && isAsk(at.first) && n.about != about && (n.about ?: n.over)?.startsWith(task) != false }
    }.getOrDefault(false)

    /** The notice about the question [about] is up and can still be answered on. */
    internal fun answerable(ctx: Context, about: String): Boolean = runCatching { up(ctx).values.any { it.about == about && it.buttons } }.getOrDefault(false)

    /** The notice about [about] is up, also one from before the app last started. */
    internal fun isUp(ctx: Context, about: String): Boolean = runCatching { up(ctx).values.any { it.about == about } }.getOrDefault(false)

    /** Between looking which notice is there and taking it back, none may be put in its place. */
    private val posting = Any()

    /**
     * What this app put where (tag and id) last. Android lists a notice only some moments after it was posted, so one taken back
     * at once has to be known from here: the list alone would leave it up for good. Only with [posting] held.
     */
    private class Put(val agentId: String?, val about: String?, val over: String?, val buttons: Boolean, val atMs: Long)
    private val put = LinkedHashMap<Pair<String?, Int>, Put>()
    private const val LISTED_MS = 5_000L

    /** The notices that are up: as Android lists them, but for a place where one was put a moment ago, which counts instead. */
    private fun up(ctx: Context): Map<Pair<String?, Int>, Put> = synchronized(posting) {
        val now = android.os.SystemClock.elapsedRealtime()
        val listed = runCatching { ctx.getSystemService(NotificationManager::class.java)?.activeNotifications }.getOrNull().orEmpty()
            .associate { n -> (n.tag to n.id) to n.notification.run { Put(extras.getString(EXTRA_AGENT), extras.getString(EXTRA_ABOUT), extras.getString(EXTRA_OVER), !actions.isNullOrEmpty(), 0) } }
        listed + put.filterValues { now - it.atMs in 0 until LISTED_MS }
    }

    /** Takes back what is in that place. Android does it in order, also for one it doesn't list yet. */
    private fun take(ctx: Context, tag: String?, id: Int): Unit = synchronized(posting) { put.remove(tag to id); runCatching { NotificationManagerCompat.from(ctx).cancel(tag, id) } }
    /** Takes back each notice that [gone] says so of: what was put there last, however long ago, and what is listed from before the app started. */
    private fun takeAll(ctx: Context, gone: (at: Pair<String?, Int>, n: Put) -> Boolean): Unit = synchronized(posting) {
        (put.filter { gone(it.key, it.value) }.keys + up(ctx).filter { gone(it.key, it.value) }.keys).forEach { (tag, id) -> take(ctx, tag, id) }
    }

    /** Takes back the notices about exactly [about], or about anything of [prefix]: never what came in their place. */
    fun withdraw(ctx: Context, about: String? = null, prefix: String? = null) =
        takeAll(ctx) { _, n -> n.about != null && (n.about == about || (prefix != null && n.about.startsWith(prefix))) }

    /** What the notices now up are about, also those posted before the app last started. */
    fun abouts(ctx: Context): Set<String> = runCatching {
        ctx.getSystemService(NotificationManager::class.java)?.activeNotifications?.mapNotNull { it.notification.extras.getString(EXTRA_ABOUT) }?.toSet()
    }.getOrNull().orEmpty()

    /** Takes back any tagged approval notices for a chat. */
    fun cancelApprovals(ctx: Context, agentId: String, sessionId: String?) {
        val chat = idOf(agentId, sessionId)
        takeAll(ctx) { (tag, id), _ -> id == chat && tag?.startsWith(ASK_PREFIX) == true }
    }

    /** Takes back every notice; the ongoing one is posted again by the service, without the titles. */
    fun cancelAll(ctx: Context): Unit = synchronized(posting) { put.clear(); runCatching { NotificationManagerCompat.from(ctx).cancelAll() } }

    /** Takes back the end said beside a question ([ENDED]): the chat's next end is about to be said in the chat's own place. */
    fun cancelEnded(ctx: Context, agentId: String, sessionId: String) = take(ctx, ENDED, idOf(agentId, sessionId))

    /**
     * #193, "Mark as read" on the list: takes back what was said of a task's end, wherever that stands. What waits for the owner stays: an approval or a
     * question ([asks]: a task of the chat may have one open), a message that wasn't sent, what a helper brought.
     */
    fun cancelFinished(ctx: Context, agentId: String, sessionId: String, asks: Boolean) {
        cancelEnded(ctx, agentId, sessionId)
        if (asks) return
        val id = idOf(agentId, sessionId)
        takeAll(ctx) { (tag, at), n -> at == id && n.about == null && (tag == null || tag.startsWith(STOPPED)) }
    }

    /** Takes back a chat's notices: its own, its tasks' Stop results, its Deny result, its helpers', an unsent message's, an answer's, and any tagged approval notice. */
    fun cancel(ctx: Context, agentId: String, sessionId: String) {
        val id = idOf(agentId, sessionId)
        cancelApprovals(ctx, agentId, sessionId)
        takeAll(ctx) { (tag, at), _ -> at == id && (tag?.startsWith(STOPPED) == true || tag?.startsWith("$REPORT:") == true) }
        for (tag in listOf(null, STOPPED, ENDED, DENIED, HELPER, UNSENT, ANSWER)) take(ctx, tag, id)
    }

    /** Takes back every notice of an agent, whenever it was posted. The working notice is the service's own. */
    fun cancelAgent(ctx: Context, agentId: String) = takeAll(ctx) { _, n -> n.agentId == agentId }
}

/** #56: a finished reply's start for its notice: up to [max] characters, blank lines dropped, cut at a word with "…". */
fun finishedPreview(text: String, max: Int = 600): String? {
    val t = text.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.joinToString("\n").trim()
    if (t.isEmpty()) return null
    if (t.length <= max) return t
    val c = app.talaria.history.StepOutput.clip(t, max) // never half a character
    val at = c.indexOfLast { it.isWhitespace() } // a space or a line's end
    return (if (at > max / 2) c.substring(0, at) else c).trimEnd() + "…"
}

/** A command on one line, short enough for a notice. */
internal fun shortened(command: String, max: Int = 160): String {
    val one = command.trim().replace(Regex("\\s+"), " ")
    return if (one.length <= max) one else app.talaria.history.StepOutput.clip(one, max - 1) + "…"
}
